package com.vision.assistant.live

import android.content.Context
import android.os.SystemClock
import com.google.gson.JsonObject
import com.vision.assistant.audio.AudioSessionRouter
import com.vision.assistant.audio.ChimePlayer
import com.vision.assistant.audio.MicRecorder
import com.vision.assistant.audio.PcmPlayer
import com.vision.assistant.data.VisionPreferences
import com.vision.assistant.tools.ToolDispatcher
import com.vision.assistant.ui.orb.OrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages one live Gemini voice conversation, audio routing, tool loop, 10s silence timeout,
 * voice-switch reconnection, and up to 2 transient reconnect retries.
 */
class LiveVoiceSession(
    private val context: Context,
    private val prefs: VisionPreferences,
    private val toolDispatcher: ToolDispatcher,
    private val attachmentManager: com.vision.assistant.tools.AttachmentChatManager? = null,
    private val onStateChanged: (OrbState) -> Unit,
    private val onAudioLevel: (Float) -> Unit,
    private val onPhoneTaskRunning: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onSessionFinished: () -> Unit
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioRouter = AudioSessionRouter(context)
    private val micRecorder = MicRecorder()
    private val pcmPlayer = PcmPlayer(
        onLevel = { level ->
            if (currentState == OrbState.SPEAKING) {
                onAudioLevel(level)
            }
        },
        onPlaybackStateChanged = { playing ->
            if (playing) {
                markActivity()
                updateState(OrbState.SPEAKING)
            } else if (currentState == OrbState.SPEAKING && !toolRunning.get()) {
                markActivity()
                updateState(OrbState.LISTENING)
            }
        }
    )

    private val active = AtomicBoolean(false)
    private val toolRunning = AtomicBoolean(false)
    private val pendingVoiceReconnect = AtomicBoolean(false)
    private val greetedThisSession = AtomicBoolean(false)

    private val contextManager = com.vision.assistant.data.ConversationContextManager(context)
    private val chatHistoryStore = com.vision.assistant.data.ChatHistoryStore(context)

    @Volatile
    private var currentState: OrbState = OrbState.LISTENING
    @Volatile
    private var lastActivityMs: Long = SystemClock.elapsedRealtime()
    @Volatile
    private var reconnectCount = 0
    @Volatile
    private var setupCompleted = false
    @Volatile
    private var lastPlaybackActiveMs = 0L
    @Volatile
    private var currentLiveModel = com.vision.assistant.data.VisionConstants.GEMINI_MODEL
    @Volatile
    private var sessionDeepThinking = true
    @Volatile
    private var activeResumptionHandle: String? = null
    @Volatile
    private var modelInteractionStatus = "IDLE"
    @Volatile
    private var lastUserQueryHint = ""

    private var client: GeminiLiveClient? = null
    private var silenceWatchJob: Job? = null

    fun start() {
        if (!active.compareAndSet(false, true)) return
        greetedThisSession.set(false)
        reconnectCount = 0
        currentLiveModel = com.vision.assistant.data.VisionConstants.GEMINI_MODEL
        sessionDeepThinking = prefs.isDeepThinkingEnabled()
        activeResumptionHandle = null
        modelInteractionStatus = "IDLE"
        val apiKey = prefs.getApiKey()
        if (apiKey.isNullOrBlank()) {
            onError("add your api key in settings")
            stopInternal(notify = true)
            return
        }

        toolDispatcher.resetTaskState()
        audioRouter.acquire()
        pcmPlayer.start()
        updateState(OrbState.LISTENING)
        markActivity()

        val voiceManager = com.vision.assistant.wake.VoiceProfileManager(context)
        val ringSize = 16_000 // 1 second at 16 kHz
        val ringBuffer = ShortArray(ringSize)
        var ringPos = 0
        var ringFilled = 0
        var lastCheckMs = 0L
        var lastMatchMs = System.currentTimeMillis()

        val micStarted = micRecorder.start(
            onChunk = { pcm ->
                if (!active.get() || !setupCompleted) return@start
                val now = System.currentTimeMillis()
                if (pcmPlayer.isPlaying()) {
                    lastPlaybackActiveMs = now
                    return@start
                }
                if (now - lastPlaybackActiveMs < ECHO_TAIL_GUARD_MS) {
                    return@start
                }
                if (voiceManager.isEnabled && voiceManager.isEnrolled) {
                    val sampleCount = pcm.size / 2
                    for (i in 0 until sampleCount) {
                        val lo = pcm[i * 2].toInt() and 0xFF
                        val hi = pcm[i * 2 + 1].toInt()
                        ringBuffer[ringPos] = ((hi shl 8) or lo).toShort()
                        ringPos = (ringPos + 1) % ringSize
                        if (ringFilled < ringSize) ringFilled++
                    }
                    if (ringFilled >= 8_000 && now - lastCheckMs >= VOICE_CHECK_INTERVAL_MS) {
                        lastCheckMs = now
                        val recent = ShortArray(ringFilled) { idx ->
                            val src = if (ringFilled < ringSize) idx else (ringPos + idx) % ringSize
                            ringBuffer[src]
                        }
                        if (voiceManager.isVoiceMatch(recent)) {
                            lastMatchMs = now
                        }
                    }
                    if (now - lastMatchMs > VOICE_LOCK_HOLD_MS) {
                        return@start
                    }
                }
                client?.sendAudioChunk(pcm)
            },
            onLevel = { level ->
                val speaking = pcmPlayer.isPlaying() ||
                    (System.currentTimeMillis() - lastPlaybackActiveMs < ECHO_TAIL_GUARD_MS)
                if (!speaking && level > SPEECH_ACTIVITY_THRESHOLD) {
                    markActivity()
                }
                if (currentState == OrbState.LISTENING) {
                    onAudioLevel(level)
                }
            },
            onError = { err ->
                onError(err)
                stopInternal(notify = true)
            }
        )

        if (!micStarted) {
            stopInternal(notify = true)
            return
        }

        connectSocket(apiKey)
        startSilenceWatchdog()
    }

    fun stop() {
        toolDispatcher.cancel()
        stopInternal(notify = true)
    }

    fun requestVoiceReconnect() {
        pendingVoiceReconnect.set(true)
    }

    private fun connectSocket(apiKey: String, isReconnect: Boolean = false) {
        if (!active.get()) return
        setupCompleted = false
        val newClient = GeminiLiveClient()
        client = newClient

        val queryHint = lastUserQueryHint.ifBlank {
            chatHistoryStore.getAll().lastOrNull { it.isUser }?.text.orEmpty()
        }
        val memoryContext = com.vision.assistant.data.VisionMemoryStore(context).formatForPrompt(queryHint)
        val historyContext = contextManager.buildSessionHistoryContext(chatHistoryStore)
        val recoveryContext = contextManager.buildRecoveryContext(isReconnect = isReconnect)
        val cloudRules = prefs.getCachedCloudRules()
        val rulesUrl = prefs.getCloudRulesUrl()
        if (!rulesUrl.isNullOrBlank()) {
            scope.launch {
                val fresh = com.vision.assistant.tools.SmartBrainAndMcpTools.fetchRulesSync(rulesUrl)
                if (!fresh.isNullOrBlank()) {
                    prefs.setCachedCloudRules(fresh)
                }
            }
        }
        val attSummary = attachmentManager?.currentAttachment
            ?.let { "${it.name} (${it.formattedSize()}, ${it.mimeType})" }
            .orEmpty()
        val prompt = PromptBuilder.build(
            userName = prefs.getUserName(),
            language = prefs.getLanguage(),
            memoryContext = memoryContext,
            cloudRules = cloudRules,
            activeAttachmentSummary = attSummary,
            conversationHistoryContext = historyContext,
            recoveryContext = recoveryContext
        )

        newClient.connect(
            apiKey = apiKey,
            voiceName = prefs.getVoice(),
            systemInstruction = prompt,
            includeTools = true,
            model = currentLiveModel,
            resumptionHandle = if (isReconnect) activeResumptionHandle else null,
            enableDeepThinking = sessionDeepThinking,
            listener = object : GeminiLiveClient.Listener {
                override fun onSetupComplete() {
                    setupCompleted = true
                    reconnectCount = 0
                    modelInteractionStatus = "IDLE"
                    markActivity()
                    val firstConnect = greetedThisSession.compareAndSet(false, true)
                    if (firstConnect) {
                        ChimePlayer.playConnectChime()
                    }
                    if (!pcmPlayer.isPlaying() && !toolRunning.get()) {
                        updateState(OrbState.LISTENING)
                    }
                    if (firstConnect) {
                        newClient.sendClientUserText("Hey Vision")
                    }
                }

                override fun onAudioChunk(pcmBytes: ByteArray) {
                    if (!active.get()) return
                    markActivity()
                    pcmPlayer.enqueue(pcmBytes)
                }

                override fun onInterrupted() {
                    markActivity()
                    modelInteractionStatus = "IDLE"
                    pcmPlayer.interrupt()
                    if (pendingVoiceReconnect.getAndSet(false)) {
                        reconnectQuietly()
                        return
                    }
                    if (!toolRunning.get()) {
                        updateState(OrbState.LISTENING)
                    }
                }

                override fun onInteractionStatusChanged(status: String) {
                    if (!active.get()) return
                    modelInteractionStatus = status
                    markActivity()
                    when (status) {
                        "IN_PROGRESS" -> if (!pcmPlayer.isPlaying()) {
                            updateState(OrbState.THINKING)
                        }
                        "IDLE" -> if (!toolRunning.get() && !pcmPlayer.isPlaying()) {
                            updateState(OrbState.LISTENING)
                        }
                    }
                }

                override fun onSessionResumptionUpdate(newHandle: String, resumable: Boolean) {
                    if (resumable && newHandle.isNotBlank()) {
                        activeResumptionHandle = newHandle
                    } else if (!resumable) {
                        activeResumptionHandle = null
                    }
                }

                override fun onTurnComplete() {
                    markActivity()
                    if (pendingVoiceReconnect.getAndSet(false)) {
                        scope.launch {
                            pcmPlayer.awaitDrain(6_000L)
                            if (active.get()) reconnectQuietly()
                        }
                    } else if (modelInteractionStatus == "IDLE" && !toolRunning.get() && !pcmPlayer.isPlaying()) {
                        updateState(OrbState.LISTENING)
                    }
                }

                override fun onInputTranscription(text: String) {
                    markActivity()
                    lastUserQueryHint = text
                    toolDispatcher.setActiveUserGoal(text)
                    toolDispatcher.resetTaskState()
                    com.vision.assistant.service.VisionController.getInstance(context)
                        .recordUserTranscript(text)
                    val lower = text.trim().lowercase()
                    if (SLEEP_PHRASES.any { lower.contains(it) }) {
                        stop()
                    }
                }

                override fun onOutputTranscription(text: String) {
                    markActivity()
                    com.vision.assistant.service.VisionController.getInstance(context)
                        .recordVisionTranscript(text)
                }

                override fun onToolCalls(calls: List<GeminiLiveClient.FunctionCallItem>) {
                    handleToolCalls(calls)
                }

                override fun onGoAway() {
                    if (active.get()) reconnectQuietly()
                }

                override fun onClosed(code: Int, reason: String) {
                    if (!active.get()) return
                    if (!setupCompleted &&
                        code != 1000 &&
                        currentLiveModel == com.vision.assistant.data.VisionConstants.GEMINI_MODEL
                    ) {
                        if (sessionDeepThinking) {
                            android.util.Log.w(
                                "LiveVoiceSession",
                                "Setup closed (code=$code) with HIGH thinking; retrying MINIMAL on gemini-4-live"
                            )
                            sessionDeepThinking = false
                            activeResumptionHandle = null
                            connectSocket(apiKey, isReconnect = false)
                            return
                        }
                        android.util.Log.w(
                            "LiveVoiceSession",
                            "Primary model closed before setup (code=$code); switching to fallback"
                        )
                        currentLiveModel = com.vision.assistant.data.VisionConstants.GEMINI_LIVE_FALLBACK_MODEL
                        activeResumptionHandle = null
                        connectSocket(apiKey, isReconnect = false)
                        return
                    }
                    if (code != 1000 && code != 1001) {
                        val note = if (reason.isNotBlank()) "ws $code ${reason.take(20)}" else "ws $code"
                        onError(note.lowercase())
                    }
                    stopInternal(notify = true)
                }

                override fun onFailure(errorSummary: String, isTransient: Boolean) {
                    if (!active.get()) return
                    if (!setupCompleted &&
                        currentLiveModel == com.vision.assistant.data.VisionConstants.GEMINI_MODEL
                    ) {
                        if (sessionDeepThinking) {
                            android.util.Log.w(
                                "LiveVoiceSession",
                                "Setup failed ($errorSummary) with HIGH thinking; retrying MINIMAL on gemini-4-live"
                            )
                            sessionDeepThinking = false
                            activeResumptionHandle = null
                            scope.launch {
                                delay(200L)
                                if (active.get()) connectSocket(apiKey, isReconnect = false)
                            }
                            return
                        }
                        android.util.Log.w(
                            "LiveVoiceSession",
                            "Primary model setup failed ($errorSummary); switching to fallback"
                        )
                        currentLiveModel = com.vision.assistant.data.VisionConstants.GEMINI_LIVE_FALLBACK_MODEL
                        activeResumptionHandle = null
                        scope.launch {
                            delay(250L)
                            if (active.get()) connectSocket(apiKey, isReconnect = false)
                        }
                        return
                    }
                    if (isTransient && reconnectCount < MAX_RECONNECTS) {
                        reconnectCount++
                        scope.launch {
                            delay(350L)
                            if (active.get()) reconnectQuietly()
                        }
                    } else {
                        onError(errorSummary)
                        stopInternal(notify = true)
                    }
                }
            }
        )
    }

    private fun handleToolCalls(calls: List<GeminiLiveClient.FunctionCallItem>) {
        scope.launch {
            toolRunning.set(true)
            markActivity()
            updateState(OrbState.THINKING)

            val hasPhoneTask = calls.any { toolDispatcher.isPhoneTaskTool(it.name) }
            if (hasPhoneTask) {
                onPhoneTaskRunning(true)
            }

            val responses = ArrayList<Pair<GeminiLiveClient.FunctionCallItem, JsonObject>>(calls.size)
            var sentScreenshotInBatch = false
            try {
                for (call in calls) {
                    if (!active.get()) break
                    val result = if (call.name == "look_at_screen") {
                        val shot = captureAndSendScreenshot()
                        if (shot.get("image_sent_verified")?.asBoolean == true) {
                            sentScreenshotInBatch = true
                        }
                        shot
                    } else {
                        val res = toolDispatcher.dispatch(call.name, call.args)
                        if (com.vision.assistant.tools.ScreenVisionCapture.shouldAutoAttachVision(call.name, res)) {
                            val shot = captureAndSendScreenshot()
                            if (shot.get("ok")?.asBoolean == true && shot.get("image_sent_verified")?.asBoolean == true) {
                                sentScreenshotInBatch = true
                                res.addProperty("vision_attached", true)
                                res.addProperty("image_sent_verified", true)
                                val ocr = shot.get("ocr_text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                                if (ocr.isNotBlank()) res.addProperty("ocr_text", ocr)
                            } else {
                                res.addProperty("vision_attached", false)
                                val err = shot.get("error")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                                if (err.isNotBlank()) res.addProperty("vision_error", err)
                            }
                        }
                        res
                    }
                    responses.add(call to result)
                    markActivity()
                }
            } finally {
                toolRunning.set(false)
                if (hasPhoneTask) {
                    onPhoneTaskRunning(false)
                }
            }

            if (active.get() && responses.isNotEmpty()) {
                // Allow realtimeInput.video frame to register in Gemini Live before toolResponse triggers speech.
                if (sentScreenshotInBatch) {
                    delay(260L)
                }
                val respSent = client?.sendToolResponses(responses) ?: false
                if (!respSent) {
                    android.util.Log.w("LiveVoiceSession", "Failed to deliver toolResponse over WebSocket")
                }
                if (!pcmPlayer.isPlaying()) {
                    updateState(OrbState.LISTENING)
                }
            }
        }
    }

    private suspend fun captureAndSendScreenshot(): JsonObject {
        val cap = com.vision.assistant.tools.ScreenVisionCapture.capture(toolDispatcher.screenInspector)
        val bytes = cap.jpegBytes
        if (!cap.ok || bytes == null || bytes.isEmpty()) {
            return JsonObject().apply {
                addProperty("ok", false)
                addProperty("image_sent_verified", false)
                addProperty("error", cap.error.ifBlank { "screenshot_failed" })
                if (cap.errorDetail.isNotBlank()) addProperty("detail", cap.errorDetail)
            }
        }
        val ws = client
        val sent = ws?.sendImageChunk(bytes) == true
        if (!sent) {
            return JsonObject().apply {
                addProperty("ok", false)
                addProperty("image_sent_verified", false)
                addProperty("error", "image_send_failed")
                addProperty(
                    "detail",
                    "Screenshot was captured (${cap.imageWidth}x${cap.imageHeight}), but WebSocket transmission failed. Do not describe the screen from memory."
                )
            }
        }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("image_sent_verified", true)
            addProperty("image_width", cap.imageWidth)
            addProperty("image_height", cap.imageHeight)
            addProperty("image_bytes", bytes.size)
            if (cap.appName.isNotBlank()) addProperty("app", cap.appName)
            addProperty("element_count", cap.elementCount)
            if (cap.ocrLines.isNotBlank()) addProperty("ocr_text", cap.ocrLines)
            addProperty(
                "message",
                "Fresh live screenshot (${cap.imageWidth}x${cap.imageHeight}, ${bytes.size} bytes) transmitted via realtimeInput.video. Analyze this newest frame and ocr_text before answering; never describe an earlier screen."
            )
        }
    }

    private fun reconnectQuietly() {
        val apiKey = prefs.getApiKey() ?: return
        client?.close(1000, "reconnect")
        client = null
        if (active.get()) {
            connectSocket(apiKey, isReconnect = true)
        }
    }

    private fun startSilenceWatchdog() {
        silenceWatchJob?.cancel()
        silenceWatchJob = scope.launch {
            while (isActive && active.get()) {
                delay(500L)
                val idleMs = SystemClock.elapsedRealtime() - lastActivityMs
                val busy = pcmPlayer.isPlaying() || toolRunning.get() || modelInteractionStatus == "IN_PROGRESS"
                if (!busy && idleMs >= SILENCE_TIMEOUT_MS) {
                    stopInternal(notify = true)
                    break
                }
            }
        }
    }

    private fun stopInternal(notify: Boolean) {
        if (!active.getAndSet(false)) return
        silenceWatchJob?.cancel()
        silenceWatchJob = null
        runCatching { client?.close(1000, "session_end") }
        client = null
        micRecorder.stop()
        pcmPlayer.stop()
        audioRouter.release()
        onPhoneTaskRunning(false)
        onAudioLevel(0f)
        if (notify) {
            onSessionFinished()
        }
    }

    private fun markActivity() {
        lastActivityMs = SystemClock.elapsedRealtime()
    }

    private fun updateState(newState: OrbState) {
        currentState = newState
        onStateChanged(newState)
    }

    companion object {
        private const val SILENCE_TIMEOUT_MS = 300_000L
        private const val ECHO_TAIL_GUARD_MS = 350L
        private const val VOICE_CHECK_INTERVAL_MS = 600L
        private const val VOICE_LOCK_HOLD_MS = 1_500L
        private const val SPEECH_ACTIVITY_THRESHOLD = 0.06f
        private const val MAX_RECONNECTS = 2
        private val SLEEP_PHRASES = listOf(
            "vision off",
            "vision band",
            "band ho jao",
            "band ho ja",
            "so jao",
            "sleep vision",
            "go to standby",
            "stop listening",
            "नोवा ऑफ",
            "नोवा बंद",
            "बंद हो जाओ",
            "बंद हो जा",
            "सो जाओ"
        )
    }
}
