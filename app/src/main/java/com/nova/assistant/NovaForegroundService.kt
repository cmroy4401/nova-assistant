package com.nova.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import java.util.Locale

class NovaForegroundService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val CHANNEL_ID = "nova_voice_channel"
        const val ACTION_STOP = "com.nova.assistant.STOP_NOVA"
        var isRunning = false
        var isMicActuallyListening = false
        var onVoiceCommandReceived: ((String, String) -> Unit)? = null
        var onServiceStatus: ((String) -> Unit)? = null
        private var instance: NovaForegroundService? = null

        fun triggerListenNow() {
            instance?.forceListenNow()
        }
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isAwakeForCommand = false
    private var followUpUntilMs = 0L
    private var hasAnnouncedOnline = false
    private var isTtsSpeaking = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun forceListenNow() {
        mainHandler.post {
            if (NovaAccessibilityService.isGreyLocked) return@post
            try {
                tts?.stop()
            } catch (_: Exception) {}
            isTtsSpeaking = false
            isAwakeForCommand = true
            followUpUntilMs = System.currentTimeMillis() + 20_000L
            FloatingOrbService.isListeningNow = true
            FloatingOrbService.updateBubble("Listening...")
            try {
                speechRecognizer?.cancel()
            } catch (_: Exception) {}
            startListening()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        isRunning = true
        createNotificationChannel()
        startForeground(101, buildNotification("Nova sun raha hai — 'Hey Nova' bolein"))
        tts = TextToSpeech(this, this)
        initSpeechRecognizer()
        NovaAccessibilityService.onStepStatus = { status ->
            speak(status)
        }
        NovaAccessibilityService.onGreyLockChanged = { locked ->
            mainHandler.post {
                if (locked) {
                    isAwakeForCommand = false
                    followUpUntilMs = 0L
                    FloatingOrbService.isListeningNow = false
                    FloatingOrbService.updateBubble("")
                    try {
                        speechRecognizer?.cancel()
                    } catch (_: Exception) {}
                } else if (isRunning) {
                    scheduleRestartListening(800)
                }
            }
        }
        scheduleRestartListening(500)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("hi", "IN")
            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isTtsSpeaking = true
                    FloatingOrbService.isSpeakingNow = true
                    FloatingOrbService.notifyStateChanged()
                    mainHandler.post {
                        try {
                            speechRecognizer?.cancel()
                        } catch (_: Exception) {}
                    }
                }
                override fun onDone(utteranceId: String?) {
                    isTtsSpeaking = false
                    FloatingOrbService.isSpeakingNow = false
                    FloatingOrbService.notifyStateChanged()
                    if (isRunning && !NovaAccessibilityService.isGreyLocked && !NovaAccessibilityService.isTaskRunning) {
                        scheduleRestartListening(800)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isTtsSpeaking = false
                    FloatingOrbService.isSpeakingNow = false
                    FloatingOrbService.notifyStateChanged()
                    if (isRunning && !NovaAccessibilityService.isGreyLocked && !NovaAccessibilityService.isTaskRunning) {
                        scheduleRestartListening(800)
                    }
                }
            })
        }
    }

    fun speak(text: String) {
        val cleanText = text
            .replace(Regex("(?m)^.*Model:.*$"), "")
            .replace("⚡", "")
            .replace("🔒", "")
            .replace("⚠️", "")
            .replace("⚠", "")
            .trim()
        if (cleanText.isBlank()) return
        isTtsSpeaking = true
        mainHandler.removeCallbacksAndMessages(null)
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
        tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, "nova_reply_${System.currentTimeMillis()}")
    }

    private fun initSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            onServiceStatus?.invoke("⚠️ Is phone me Speech Recognition available nahi hai.")
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isMicActuallyListening = true
                if (!hasAnnouncedOnline) {
                    hasAnnouncedOnline = true
                    onServiceStatus?.invoke("Online hoon! Mic active hai — 'Hey Nova' bolein ya orb tap karein.")
                }
                if (isAwakeForCommand) {
                    FloatingOrbService.isListeningNow = true
                    FloatingOrbService.notifyStateChanged()
                }
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isMicActuallyListening = false
                FloatingOrbService.isListeningNow = false
                FloatingOrbService.notifyStateChanged()
            }

            override fun onError(error: Int) {
                isMicActuallyListening = false
                FloatingOrbService.isListeningNow = false
                FloatingOrbService.notifyStateChanged()
                if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    NovaLogger.log("MIC", "onError code=$error")
                }
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    onServiceStatus?.invoke("⚠️ Mic permission missing hai.")
                    return
                }
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                    try {
                        speechRecognizer?.destroy()
                    } catch (_: Exception) {}
                    speechRecognizer = null
                    initSpeechRecognizer()
                }
                if (isRunning && !NovaAccessibilityService.isGreyLocked) {
                    val delay = if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 400L else 1000L
                    scheduleRestartListening(delay)
                }
            }

            override fun onResults(results: Bundle?) {
                FloatingOrbService.isListeningNow = false
                if (isTtsSpeaking) {
                    return
                }
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spokenText = matches?.firstOrNull()?.lowercase()?.trim() ?: ""
                if (spokenText.isNotEmpty()) {
                    NovaLogger.log("MIC", "heard='$spokenText'")
                }

                if (NovaAccessibilityService.isGreyLocked) {
                    FloatingOrbService.notifyStateChanged()
                    scheduleRestartListening(1500)
                    return
                }

                if (spokenText.contains("nova band ho jao") ||
                    spokenText.contains("stop nova") ||
                    spokenText.contains("नोवा बंद हो जाओ")
                ) {
                    speak("Theek hai, Nova band ho raha hai.")
                    stopSelf()
                    return
                }

                val isStopFollowUp = spokenText == "bas" || spokenText == "बस" ||
                    spokenText == "ok bas" || spokenText == "ruko" || spokenText == "chup"
                if (isStopFollowUp && (isAwakeForCommand || System.currentTimeMillis() < followUpUntilMs)) {
                    isAwakeForCommand = false
                    followUpUntilMs = 0L
                    FloatingOrbService.updateBubble("")
                    speak("Theek hai.")
                    if (isRunning) scheduleRestartListening(500)
                    return
                }

                if (spokenText.length < 2) {
                    FloatingOrbService.notifyStateChanged()
                    if (isRunning) scheduleRestartListening(350)
                    return
                }

                val wakeWords = listOf(
                    "hey nova", "हे नोवा", "हे नवा", "हेलो नया", "हेलो नोवा",
                    "hey lenovo", "le nova", "lenovo", "noba", "नोबा",
                    "nova", "नोवा", "nava", "noah", "noha"
                )
                val matchedWake = wakeWords.firstOrNull { spokenText.contains(it) }
                val inFollowUpWindow = isAwakeForCommand || System.currentTimeMillis() < followUpUntilMs

                if (spokenText == "hey" || spokenText == "hi nova" || spokenText == "hello nova") {
                    isAwakeForCommand = true
                    followUpUntilMs = System.currentTimeMillis() + 20_000L
                    FloatingOrbService.isListeningNow = true
                    FloatingOrbService.notifyStateChanged()
                    speak("Ji, boliye?")
                    if (isRunning) scheduleRestartListening(400)
                    return
                }

                val directActionKeywords = listOf(
                    "kholo", "खोलो", "open ", "search", "सर्च", "chalao", "चलाओ",
                    "play ", "scroll", "back", "home", "bhejo", "भेजो"
                )
                val isDirectCommand = directActionKeywords.any { spokenText.contains(it) }

                if (matchedWake != null) {
                    var cleanCommand = spokenText
                    wakeWords.forEach { cleanCommand = cleanCommand.replace(it, "") }
                    cleanCommand = cleanCommand.trim()
                    if (cleanCommand.isNotEmpty()) {
                        FloatingOrbService.updateBubble(cleanCommand)
                        processCommand(cleanCommand)
                    } else {
                        isAwakeForCommand = true
                        followUpUntilMs = System.currentTimeMillis() + 20_000L
                        FloatingOrbService.isListeningNow = true
                        FloatingOrbService.notifyStateChanged()
                        speak("Ji, boliye?")
                    }
                } else if ((inFollowUpWindow || isDirectCommand) && spokenText.isNotEmpty()) {
                    isAwakeForCommand = false
                    followUpUntilMs = 0L
                    FloatingOrbService.updateBubble(spokenText)
                    processCommand(spokenText)
                } else {
                    NovaLogger.log("MIC", "ignored (no wake word): '$spokenText'")
                    FloatingOrbService.notifyStateChanged()
                }

                if (isRunning) scheduleRestartListening(350)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!partial.isNullOrBlank()) {
                    FloatingOrbService.updateBubble(partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun scheduleRestartListening(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (isRunning && !isTtsSpeaking && !NovaAccessibilityService.isGreyLocked && !NovaAccessibilityService.isTaskRunning) {
                startListening()
            } else if (isRunning) {
                scheduleRestartListening(1200)
            }
        }, delayMs)
    }

    private fun processCommand(command: String) {
        val service = NovaAccessibilityService.instance
        if (service != null) {
            FloatingOrbService.updateBubble(command)
            service.executeUserGoal(command) { reply ->
                onVoiceCommandReceived?.invoke(command, reply)
                isAwakeForCommand = true
                followUpUntilMs = System.currentTimeMillis() + 20_000L
                speak(reply)
            }
        } else {
            isAwakeForCommand = false
            followUpUntilMs = 0L
            FloatingOrbService.isListeningNow = false
            FloatingOrbService.updateBubble("")
            speak("Pehle Nova ki Accessibility permission on karein.")
        }
    }

    private fun startListening() {
        if (isTtsSpeaking) return
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            scheduleRestartListening(1500)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Nova Voice Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val stopIntent = Intent(this, NovaForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("👑 Nova Active")
            .setContentText(statusText)
            .setSmallIcon(R.mipmap.ic_launcher)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Band Karein", stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        NovaAccessibilityService.onStepStatus = null
        NovaAccessibilityService.onGreyLockChanged = null
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.destroy()
        tts?.shutdown()
        stopService(Intent(this, FloatingOrbService::class.java))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
