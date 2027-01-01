package com.vision.assistant.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.vision.assistant.data.VisionPreferences
import com.vision.assistant.live.LiveVoiceSession
import com.vision.assistant.tools.ToolDispatcher
import com.vision.assistant.ui.orb.OrbState
import com.vision.assistant.wake.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Serializes all microphone transitions so only WakeWordEngine OR LiveVoiceSession owns the mic.
 */
class VisionController private constructor(context: Context) {

    private val appContext = context.applicationContext
    val prefs = VisionPreferences(appContext)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val micExecutor = Executors.newSingleThreadExecutor()

    private val wakeWordEngine = WakeWordEngine(appContext)
    val attachmentManager = com.vision.assistant.tools.AttachmentChatManager(appContext, prefs)
    private val offlineHandler = com.vision.assistant.tools.OfflineCommandHandler(appContext)
    private val toolDispatcher = ToolDispatcher(
        context = appContext,
        prefs = prefs,
        attachmentManager = attachmentManager,
        onVoiceSwitched = {
            activeSession?.requestVoiceReconnect()
        }
    )

    private val _orbState = MutableStateFlow(OrbState.STANDBY)
    val orbState: StateFlow<OrbState> = _orbState.asStateFlow()

    data class ChatBubble(val isUser: Boolean, val text: String, val timestamp: Long = System.currentTimeMillis())

    private val chatHistoryStore by lazy { com.vision.assistant.data.ChatHistoryStore(appContext) }
    private val memoryStore by lazy { com.vision.assistant.data.VisionMemoryStore(appContext) }

    private val _lastUserTranscript = MutableStateFlow("")
    val lastUserTranscript: StateFlow<String> = _lastUserTranscript.asStateFlow()

    private val _chatBubbles = MutableStateFlow(
        chatHistoryStore.getAll().map { ChatBubble(it.isUser, it.text, it.timestamp) }
    )
    val chatBubbles: StateFlow<List<ChatBubble>> = _chatBubbles.asStateFlow()

    private val _activeAttachment = MutableStateFlow<com.vision.assistant.tools.AttachmentChatManager.AttachedFile?>(null)
    val activeAttachment: StateFlow<com.vision.assistant.tools.AttachmentChatManager.AttachedFile?> = _activeAttachment.asStateFlow()

    private val _chatBusy = MutableStateFlow(false)
    val chatBusy: StateFlow<Boolean> = _chatBusy.asStateFlow()

    private val _attachmentStatus = MutableStateFlow<String?>(null)
    val attachmentStatus: StateFlow<String?> = _attachmentStatus.asStateFlow()

    fun attachChatFile(uri: android.net.Uri) {
        scope.launch(Dispatchers.IO) {
            _chatBusy.value = true
            _attachmentStatus.value = "preparing / uploading file..."
            val res = attachmentManager.prepareAttachment(uri)
            res.onSuccess { att ->
                _activeAttachment.value = att
                _attachmentStatus.value = "${att.categoryLabel()}: ${att.name} (${att.formattedSize()})"
            }.onFailure { err ->
                val msg = err.message ?: "Could not attach file."
                _attachmentStatus.value = msg
                showTransientError(msg)
            }
            _chatBusy.value = false
        }
    }

    fun clearChatAttachment() {
        attachmentManager.clearAttachment()
        _activeAttachment.value = null
        _attachmentStatus.value = null
    }

    fun sendChatMessage(rawText: String) {
        val text = rawText.trim()
        val att = _activeAttachment.value
        if (text.isEmpty() && att == null) return
        if (_chatBusy.value) return

        val displayUser = buildString {
            if (att != null) {
                append("[${att.categoryLabel()}: ${att.name} (${att.formattedSize()})]")
                if (text.isNotEmpty()) append(" ")
            }
            append(text)
        }
        _lastUserTranscript.value = displayUser
        appendBubble(isUser = true, chunk = displayUser)

        scope.launch(Dispatchers.IO) {
            _chatBusy.value = true
            try {
                if (!offlineHandler.isNetworkAvailable()) {
                    val (handled, offReply) = offlineHandler.tryHandleOfflineCommand(text, speakReply = false)
                    val msg = if (handled) {
                        offReply
                    } else {
                        "Internet band hai. Offline me torch, battery, alarm, timer, volume, brightness, DND ya open app chalenge."
                    }
                    appendBubble(isUser = false, chunk = msg)
                } else {
                    toolDispatcher.setActiveUserGoal(text)
                    val history = _chatBubbles.value.dropLast(1).map { it.isUser to it.text }
                    val res = attachmentManager.sendTextChatTurn(text, history, toolDispatcher)
                    _activeAttachment.value = attachmentManager.currentAttachment
                    val reply = if (res.get("ok")?.asBoolean == true) {
                        res.get("reply")?.asString.orEmpty().ifBlank { "Done." }
                    } else {
                        res.get("hint")?.asString ?: res.get("error")?.asString ?: "Could not send message."
                    }
                    appendBubble(isUser = false, chunk = reply)
                }
            } catch (t: Throwable) {
                appendBubble(isUser = false, chunk = t.message ?: "Error processing request.")
            } finally {
                _chatBusy.value = false
            }
        }
    }

    fun runRoutineDirect(name: String): com.google.gson.JsonObject = toolDispatcher.runRoutineByName(name)

    fun recordUserTranscript(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        _lastUserTranscript.value = cleaned
        appendBubble(isUser = true, chunk = cleaned)
    }

    fun recordVisionTranscript(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (cleaned.startsWith("Thinking Process:", ignoreCase = true) ||
            cleaned.contains("**Analyze the user's request", ignoreCase = true) ||
            cleaned.contains("**Review the tool history", ignoreCase = true) ||
            cleaned.contains("**Draft the Hinglish response", ignoreCase = true)
        ) return
        appendBubble(isUser = false, chunk = cleaned)
    }

    fun clearChatHistory() {
        chatHistoryStore.clear()
        _chatBubbles.value = emptyList()
        _lastUserTranscript.value = ""
    }

    private fun appendBubble(isUser: Boolean, chunk: String) {
        val now = System.currentTimeMillis()
        val current = _chatBubbles.value.toMutableList()
        if (current.isNotEmpty() && current.last().isUser == isUser) {
            val prev = current.last()
            val merged = if (prev.text.endsWith(" ") || chunk.startsWith(".") || chunk.startsWith(",")) {
                "${prev.text}$chunk"
            } else {
                "${prev.text} $chunk"
            }
            current[current.lastIndex] = ChatBubble(isUser = isUser, text = merged.trim(), timestamp = prev.timestamp)
        } else {
            current.add(ChatBubble(isUser = isUser, text = chunk, timestamp = now))
        }
        val capped = current.takeLast(200)
        _chatBubbles.value = capped
        chatHistoryStore.saveAll(
            capped.map { com.vision.assistant.data.ChatHistoryStore.StoredMessage(it.isUser, it.text, it.timestamp) }
        )
    }

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _transientError = MutableStateFlow<String?>(null)
    val transientError: StateFlow<String?> = _transientError.asStateFlow()

    private val _phoneTaskRunning = MutableStateFlow(false)
    val phoneTaskRunning: StateFlow<Boolean> = _phoneTaskRunning.asStateFlow()

    @Volatile
    private var activeSession: LiveVoiceSession? = null
    private var errorClearJob: Job? = null

    fun syncWakeWordServiceState() {
        val shouldRun = prefs.isWakeWordEnabled() && hasRecordAudioPermission()
        if (shouldRun) {
            val intent = Intent(appContext, VisionForegroundService::class.java)
            ContextCompat.startForegroundService(appContext, intent)
            ensureWakeListeningIfStandby()
        } else {
            stopWakeWordOnly()
            if (activeSession == null) {
                appContext.stopService(Intent(appContext, VisionForegroundService::class.java))
            }
        }
    }

    fun ensureWakeListeningIfStandby() {
        micExecutor.execute {
            if (activeSession != null) return@execute
            if (!prefs.isWakeWordEnabled() || !hasRecordAudioPermission()) {
                wakeWordEngine.stopSync()
                return@execute
            }
            if (!wakeWordEngine.isRunning()) {
                wakeWordEngine.start(
                    onWakeDetected = { onWakePhraseDetected() },
                    onError = { err -> showTransientError(err) }
                )
            }
        }
    }

    fun stopWakeWordOnly() {
        micExecutor.execute {
            wakeWordEngine.stopSync()
        }
    }

    fun toggleManualSession() {
        micExecutor.execute {
            val running = activeSession
            if (running != null) {
                running.stop()
                return@execute
            }
            if (!hasRecordAudioPermission()) {
                showTransientError("mic permission needed")
                return@execute
            }
            if (!offlineHandler.isNetworkAvailable()) {
                wakeWordEngine.stopSync()
                runOfflineVoiceTurnLocked()
                return@execute
            }
            if (prefs.getApiKey().isNullOrBlank()) {
                showTransientError("add your api key in settings")
                return@execute
            }
            wakeWordEngine.stopSync()
            startLiveSessionInternal()
        }
    }

    fun cancelActiveTask() {
        toolDispatcher.cancel()
        _phoneTaskRunning.value = false
        VisionForegroundService.updateNotificationState(appContext, taskRunning = false)
    }

    fun stopActiveSessionOnly() {
        micExecutor.execute {
            activeSession?.stop()
        }
    }

    fun stopAll() {
        micExecutor.execute {
            activeSession?.stop()
            activeSession = null
            wakeWordEngine.stopSync()
            offlineHandler.stopSpeaking()
            _orbState.value = OrbState.STANDBY
            _audioLevel.value = 0f
            _phoneTaskRunning.value = false
        }
    }

    private fun onWakePhraseDetected() {
        micExecutor.execute {
            wakeWordEngine.stopSync()
            if (!offlineHandler.isNetworkAvailable()) {
                runOfflineVoiceTurnLocked()
                return@execute
            }
            if (prefs.getApiKey().isNullOrBlank()) {
                showTransientError("add your api key in settings")
                if (prefs.isWakeWordEnabled() && hasRecordAudioPermission()) {
                    wakeWordEngine.start(
                        onWakeDetected = { onWakePhraseDetected() },
                        onError = { err -> showTransientError(err) }
                    )
                }
                return@execute
            }
            startLiveSessionInternal()
        }
    }

    private fun runOfflineVoiceTurnLocked() {
        offlineHandler.captureAndRunOfflineVoice(
            onStateChanged = { state -> _orbState.value = state },
            onAudioLevel = { level -> _audioLevel.value = level },
            onTranscript = { userText, visionReply ->
                if (userText.isNotBlank()) recordUserTranscript(userText)
                if (visionReply.isNotBlank()) recordVisionTranscript(visionReply)
            }
        )
        if (prefs.isWakeWordEnabled() && hasRecordAudioPermission()) {
            wakeWordEngine.start(
                onWakeDetected = { onWakePhraseDetected() },
                onError = { err -> showTransientError(err) }
            )
        }
    }

    private fun startLiveSessionInternal() {
        if (activeSession != null) return
        val session = LiveVoiceSession(
            context = appContext,
            prefs = prefs,
            toolDispatcher = toolDispatcher,
            attachmentManager = attachmentManager,
            onStateChanged = { state -> _orbState.value = state },
            onAudioLevel = { level -> _audioLevel.value = level },
            onPhoneTaskRunning = { running ->
                _phoneTaskRunning.value = running
                if (prefs.isWakeWordEnabled()) {
                    VisionForegroundService.updateNotificationState(appContext, taskRunning = running)
                }
            },
            onError = { err -> showTransientError(err) },
            onSessionFinished = { handleSessionFinished() }
        )
        activeSession = session
        session.start()
    }

    private fun handleSessionFinished() {
        micExecutor.execute {
            activeSession = null
            _orbState.value = OrbState.STANDBY
            _audioLevel.value = 0f
            _phoneTaskRunning.value = false
            if (prefs.isWakeWordEnabled() && hasRecordAudioPermission()) {
                VisionForegroundService.updateNotificationState(appContext, taskRunning = false)
                wakeWordEngine.start(
                    onWakeDetected = { onWakePhraseDetected() },
                    onError = { err -> showTransientError(err) }
                )
            }
        }
    }

    private fun showTransientError(message: String) {
        scope.launch {
            errorClearJob?.cancel()
            _transientError.value = message.lowercase()
            errorClearJob = launch {
                delay(4_500L)
                _transientError.value = null
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        @Volatile
        private var instance: VisionController? = null

        fun getInstance(context: Context): VisionController {
            return instance ?: synchronized(this) {
                instance ?: VisionController(context.applicationContext).also { instance = it }
            }
        }
    }
}
