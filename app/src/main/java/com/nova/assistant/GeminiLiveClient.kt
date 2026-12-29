package com.nova.assistant

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real-time bidirectional voice client for Google Gemini Live API (WebSocket).
 * Streams 16kHz PCM mic audio up and plays back 24kHz PCM Gemini audio instantly.
 */
object GeminiLiveClient {

    private const val LIVE_WS_BASE =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val LIVE_MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025"

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var recordThread: Thread? = null
    private val isActive = AtomicBoolean(false)

    var onStatus: ((String) -> Unit)? = null

    fun isRunning(): Boolean = isActive.get()

    fun start(apiKey: String) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            onStatus?.invoke("⚠ Pehle Gemini API Key save karein.")
            return
        }
        if (isActive.getAndSet(true)) return

        val url = "$LIVE_WS_BASE?key=$cleanKey"
        val request = Request.Builder().url(url).build()
        NovaLogger.log("LIVE", "Connecting to $LIVE_MODEL")
        onStatus?.invoke("Live voice connect ho raha hai...")

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                NovaLogger.log("LIVE", "WebSocket OPEN (${response.code})")
                sendSetup(ws)
                initAudioPlayback()
                startMicStreaming(ws)
                FloatingOrbService.isListeningNow = true
                FloatingOrbService.updateBubble("Live Voice Active")
                onStatus?.invoke("⚡ Gemini Live active hai — seedha baat karein!")
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleServerMessage(text)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val msg = t.message ?: "Connection failed"
                NovaLogger.log("LIVE", "FAILURE code=${response?.code}: $msg")
                onStatus?.invoke("⚠ Live error: $msg")
                stop()
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                NovaLogger.log("LIVE", "CLOSED code=$code reason=$reason")
                if (isActive.get()) {
                    onStatus?.invoke("Live voice band hua ($code: $reason)")
                    stop()
                }
            }
        })
    }

    fun stop() {
        isActive.set(false)
        FloatingOrbService.isListeningNow = false
        FloatingOrbService.isSpeakingNow = false
        FloatingOrbService.updateBubble("")
        try {
            webSocket?.close(1000, "User stopped")
        } catch (_: Exception) {}
        webSocket = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {}
        try {
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
        try {
            audioTrack?.stop()
        } catch (_: Exception) {}
        try {
            audioTrack?.release()
        } catch (_: Exception) {}
        audioTrack = null
        recordThread = null
    }

    private fun sendSetup(ws: WebSocket) {
        val setup = JSONObject().put(
            "setup", JSONObject()
                .put("model", LIVE_MODEL)
                .put(
                    "generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                )
                .put(
                    "systemInstruction", JSONObject().put(
                        "parts", JSONArray().put(
                            JSONObject().put(
                                "text",
                                "Tum Nova ho — friendly, fast aur smart Hinglish voice assistant. " +
                                    "Har baat ka natural aur chhota jawab do. 'Sir' mat bolo."
                            )
                        )
                    )
                )
        )
        ws.send(setup.toString())
    }

    private fun initAudioPlayback() {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf.coerceAtLeast(8192) * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrack?.play()
    }

    @SuppressLint("MissingPermission")
    private fun startMicStreaming(ws: WebSocket) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onStatus?.invoke("⚠ Mic start nahi hua.")
            return
        }
        audioRecord = recorder
        recorder.startRecording()

        recordThread = Thread {
            val buffer = ByteArray(minBuf)
            while (isActive.get()) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                    val chunk = JSONObject().put(
                        "realtimeInput", JSONObject().put(
                            "mediaChunks", JSONArray().put(
                                JSONObject()
                                    .put("mimeType", "audio/pcm;rate=16000")
                                    .put("data", b64)
                            )
                        )
                    )
                    ws.send(chunk.toString())
                }
            }
        }.also { it.start() }
    }

    private fun handleServerMessage(jsonStr: String) {
        try {
            val obj = JSONObject(jsonStr)
            val serverContent = obj.optJSONObject("serverContent") ?: return
            val modelTurn = serverContent.optJSONObject("modelTurn") ?: return
            val parts = modelTurn.optJSONArray("parts") ?: return

            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val inlineData = part.optJSONObject("inlineData") ?: continue
                val mime = inlineData.optString("mimeType", "")
                if (mime.startsWith("audio/pcm")) {
                    val b64 = inlineData.optString("data", "")
                    if (b64.isNotEmpty()) {
                        val pcm = Base64.decode(b64, Base64.DEFAULT)
                        if (!FloatingOrbService.isSpeakingNow) {
                            FloatingOrbService.isSpeakingNow = true
                            FloatingOrbService.notifyStateChanged()
                        }
                        audioTrack?.write(pcm, 0, pcm.size)
                    }
                }
            }

            if (serverContent.optBoolean("turnComplete", false)) {
                FloatingOrbService.isSpeakingNow = false
                FloatingOrbService.notifyStateChanged()
            }
        } catch (_: Exception) {}
    }
}
