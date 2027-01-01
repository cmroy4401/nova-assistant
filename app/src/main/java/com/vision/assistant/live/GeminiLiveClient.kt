package com.vision.assistant.live

import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vision.assistant.data.VisionConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit

/**
 * Low-latency OkHttp WebSocket client for the Gemini Live BidiGenerateContent API.
 */
class GeminiLiveClient(
    private val okHttpClient: OkHttpClient = defaultClient()
) {

    data class FunctionCallItem(val id: String, val name: String, val args: JsonObject)

    interface Listener {
        fun onSetupComplete()
        fun onAudioChunk(pcmBytes: ByteArray)
        fun onInterrupted()
        fun onTurnComplete()
        fun onInputTranscription(text: String)
        fun onOutputTranscription(text: String) {}
        fun onInteractionStatusChanged(status: String) {}
        fun onSessionResumptionUpdate(newHandle: String, resumable: Boolean) {}
        fun onToolCalls(calls: List<FunctionCallItem>)
        fun onGoAway()
        fun onClosed(code: Int, reason: String)
        fun onFailure(errorSummary: String, isTransient: Boolean)
    }

    private val gson = Gson()
    private var webSocket: WebSocket? = null
    private val socketOpen = java.util.concurrent.atomic.AtomicBoolean(false)

    fun isSocketConnected(): Boolean = socketOpen.get() && webSocket != null

    fun connect(
        apiKey: String,
        voiceName: String,
        systemInstruction: String,
        includeTools: Boolean,
        model: String = VisionConstants.GEMINI_MODEL,
        resumptionHandle: String? = null,
        enableDeepThinking: Boolean = false,
        listener: Listener
    ) {
        val url = "${VisionConstants.GEMINI_WS_ENDPOINT}?key=$apiKey"
        val request = Request.Builder().url(url).build()

        socketOpen.set(false)
        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                socketOpen.set(true)
                val setupPayload = buildSetupPayload(
                    voiceName = voiceName,
                    systemInstructionText = systemInstruction,
                    includeTools = includeTools,
                    model = model,
                    resumptionHandle = resumptionHandle,
                    enableDeepThinking = enableDeepThinking
                )
                val sent = ws.send(gson.toJson(setupPayload))
                if (!sent) {
                    android.util.Log.w(TAG, "Failed to queue setup payload on WebSocket open")
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleJsonMessage(text, listener)
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                // Gemini Live sends UTF-8 JSON inside binary WebSocket frames.
                handleJsonMessage(bytes.utf8(), listener)
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                socketOpen.set(false)
                ws.close(code, reason)
                listener.onClosed(code, reason)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                socketOpen.set(false)
                listener.onClosed(code, reason)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                socketOpen.set(false)
                val httpCode = response?.code
                val msg = when {
                    httpCode != null -> "http $httpCode"
                    !t.message.isNullOrBlank() -> t.message!!.take(32).lowercase()
                    else -> "socket failed"
                }
                val isTransient = httpCode == null || httpCode >= 500 || httpCode == 429
                android.util.Log.w(TAG, "WebSocket failure: $msg (transient=$isTransient)")
                listener.onFailure(msg, isTransient)
            }
        })
    }

    fun sendAudioChunk(pcmBytes: ByteArray): Boolean {
        val ws = webSocket
        if (!socketOpen.get() || ws == null || pcmBytes.isEmpty()) return false
        val b64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val audio = JsonObject().apply {
            addProperty("mimeType", "audio/pcm;rate=16000")
            addProperty("data", b64)
        }
        val realtimeInput = JsonObject().apply {
            add("audio", audio)
        }
        val root = JsonObject().apply {
            add("realtimeInput", realtimeInput)
        }
        return ws.send(gson.toJson(root))
    }

    fun sendImageChunk(jpegBytes: ByteArray): Boolean {
        val ws = webSocket
        if (!socketOpen.get() || ws == null) {
            android.util.Log.w(TAG, "sendImageChunk rejected: WebSocket is not open")
            return false
        }
        if (!com.vision.assistant.tools.ScreenVisionCapture.isValidJpegBytes(jpegBytes)) {
            android.util.Log.w(TAG, "sendImageChunk rejected: invalid JPEG bytes (size=${jpegBytes.size})")
            return false
        }
        val root = buildRealtimeImagePayload(jpegBytes)
        val sent = ws.send(gson.toJson(root))
        if (!sent) {
            android.util.Log.w(TAG, "sendImageChunk failed: WebSocket send returned false (bytes=${jpegBytes.size})")
        } else {
            android.util.Log.d(TAG, "sendImageChunk queued ${jpegBytes.size} bytes via realtimeInput.video")
        }
        return sent
    }

    fun sendClientUserText(text: String): Boolean {
        val ws = webSocket
        if (!socketOpen.get() || ws == null) return false
        val part = JsonObject().apply { addProperty("text", text) }
        val parts = JsonArray().apply { add(part) }
        val turn = JsonObject().apply {
            addProperty("role", "user")
            add("parts", parts)
        }
        val turns = JsonArray().apply { add(turn) }
        val clientContent = JsonObject().apply {
            add("turns", turns)
            addProperty("turnComplete", true)
        }
        val root = JsonObject().apply {
            add("clientContent", clientContent)
        }
        return ws.send(gson.toJson(root))
    }

    fun sendToolResponses(responses: List<Pair<FunctionCallItem, JsonObject>>): Boolean {
        val ws = webSocket
        if (!socketOpen.get() || ws == null) {
            android.util.Log.w(TAG, "sendToolResponses rejected: WebSocket is not open")
            return false
        }
        val root = buildToolResponsesPayload(responses)
        val sent = ws.send(gson.toJson(root))
        if (!sent) {
            android.util.Log.w(TAG, "sendToolResponses failed: WebSocket send returned false")
        }
        return sent
    }

    fun close(code: Int = 1000, reason: String = "done") {
        socketOpen.set(false)
        val ws = webSocket
        webSocket = null
        ws?.close(code, reason)
    }

    internal fun handleJsonMessage(raw: String, listener: Listener) {
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return

        if (root.has("setupComplete")) {
            listener.onSetupComplete()
        }

        if (root.has("sessionResumptionUpdate")) {
            val sru = root.getAsJsonObject("sessionResumptionUpdate")
            val newHandle = sru.get("newHandle")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val resumable = sru.get("resumable")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
            if (newHandle.isNotBlank() || !resumable) {
                listener.onSessionResumptionUpdate(newHandle, resumable)
            }
        }

        val rootStatus = root.get("interactionStatus")?.takeIf { !it.isJsonNull }?.asString
        if (!rootStatus.isNullOrBlank()) {
            listener.onInteractionStatusChanged(rootStatus.trim().uppercase())
        }

        if (root.has("goAway")) {
            listener.onGoAway()
        }

        if (root.has("toolCall")) {
            val calls = parseToolCalls(root.getAsJsonObject("toolCall"))
            if (calls.isNotEmpty()) {
                listener.onToolCalls(calls)
            }
        }

        if (root.has("serverContent")) {
            val sc = root.getAsJsonObject("serverContent")
            val scStatus = sc.get("interactionStatus")?.takeIf { !it.isJsonNull }?.asString
            if (!scStatus.isNullOrBlank()) {
                listener.onInteractionStatusChanged(scStatus.trim().uppercase())
            }
            if (sc.has("interrupted") && sc.get("interrupted").asBoolean) {
                listener.onInterrupted()
            }
            if (sc.has("inputTranscription")) {
                val txt = sc.getAsJsonObject("inputTranscription").get("text")?.asString.orEmpty()
                if (txt.isNotBlank()) {
                    listener.onInputTranscription(txt)
                }
            }
            if (sc.has("outputTranscription")) {
                val txt = sc.getAsJsonObject("outputTranscription").get("text")?.asString.orEmpty()
                if (txt.isNotBlank()) {
                    listener.onOutputTranscription(txt)
                }
            }
            if (sc.has("modelTurn")) {
                val modelTurn = sc.getAsJsonObject("modelTurn")
                val parts = modelTurn.getAsJsonArray("parts")
                if (parts != null) {
                    for (el in parts) {
                        val partObj = el.asJsonObject
                        if (partObj.has("inlineData")) {
                            val inline = partObj.getAsJsonObject("inlineData")
                            val mime = inline.get("mimeType")?.asString.orEmpty()
                            val data = inline.get("data")?.asString.orEmpty()
                            if (mime.startsWith("audio/pcm") && data.isNotEmpty()) {
                                val decoded = Base64.decode(data, Base64.DEFAULT)
                                listener.onAudioChunk(decoded)
                            }
                        }
                    }
                }
            }
            if (sc.has("turnComplete") && sc.get("turnComplete").asBoolean) {
                listener.onTurnComplete()
            }
        }
    }

    private fun parseToolCalls(toolCall: JsonObject): List<FunctionCallItem> {
        val arr = toolCall.getAsJsonArray("functionCalls") ?: return emptyList()
        val result = ArrayList<FunctionCallItem>(arr.size())
        for (el in arr) {
            val obj = el.asJsonObject
            val id = obj.get("id")?.asString.orEmpty()
            val name = obj.get("name")?.asString.orEmpty()
            val args = obj.getAsJsonObject("args") ?: JsonObject()
            if (name.isNotEmpty()) {
                result.add(FunctionCallItem(id, name, args))
            }
        }
        return result
    }

    companion object {
        private const val TAG = "GeminiLiveClient"

        internal fun buildSetupPayload(
            voiceName: String,
            systemInstructionText: String,
            includeTools: Boolean,
            model: String = VisionConstants.GEMINI_MODEL,
            resumptionHandle: String? = null,
            enableDeepThinking: Boolean = false
        ): JsonObject {
            val prebuilt = JsonObject().apply { addProperty("voiceName", voiceName) }
            val voiceConfig = JsonObject().apply { add("prebuiltVoiceConfig", prebuilt) }
            val speechConfig = JsonObject().apply { add("voiceConfig", voiceConfig) }
            val modalities = JsonArray().apply { add("AUDIO") }
            val isGemini4Live = model.contains("gemini-4-live", ignoreCase = true)

            val generationConfig = JsonObject().apply {
                add("responseModalities", modalities)
                add("speechConfig", speechConfig)
                if (isGemini4Live) {
                    add("thinkingConfig", JsonObject().apply {
                        addProperty("thinkingLevel", if (enableDeepThinking) "HIGH" else "MINIMAL")
                    })
                }
            }

            val setup = JsonObject().apply {
                addProperty("model", model)
                add("generationConfig", generationConfig)
                if (systemInstructionText.isNotBlank()) {
                    val sysParts = JsonArray().apply {
                        add(JsonObject().apply { addProperty("text", systemInstructionText) })
                    }
                    add("systemInstruction", JsonObject().apply { add("parts", sysParts) })
                }
                val vad = JsonObject().apply {
                    addProperty("disabled", false)
                    addProperty("silenceDurationMs", 600)
                }
                add("realtimeInputConfig", JsonObject().apply {
                    add("automaticActivityDetection", vad)
                })
                add("sessionResumption", JsonObject().apply {
                    if (!resumptionHandle.isNullOrBlank()) {
                        addProperty("handle", resumptionHandle)
                    }
                })
                add("inputAudioTranscription", JsonObject())
                add("outputAudioTranscription", JsonObject())
                if (includeTools) {
                    val toolEntry = JsonObject().apply {
                        add(
                            "functionDeclarations",
                            ToolDeclarations.buildFunctionDeclarations(
                                nonBlockingAsync = isGemini4Live && enableDeepThinking
                            )
                        )
                    }
                    add("tools", JsonArray().apply { add(toolEntry) })
                }
            }

            return JsonObject().apply { add("setup", setup) }
        }

        internal fun buildRealtimeImagePayload(jpegBytes: ByteArray): JsonObject {
            val b64 = java.util.Base64.getEncoder().encodeToString(jpegBytes)
            val video = JsonObject().apply {
                addProperty("mimeType", "image/jpeg")
                addProperty("data", b64)
            }
            val realtimeInput = JsonObject().apply {
                add("video", video)
            }
            return JsonObject().apply {
                add("realtimeInput", realtimeInput)
            }
        }

        internal fun buildToolResponsesPayload(responses: List<Pair<FunctionCallItem, JsonObject>>): JsonObject {
            val list = JsonArray()
            for ((call, resultObj) in responses) {
                val item = JsonObject().apply {
                    if (call.id.isNotEmpty()) addProperty("id", call.id)
                    addProperty("name", call.name)
                    add("response", JsonObject().apply { add("result", resultObj) })
                }
                list.add(item)
            }
            val toolResponse = JsonObject().apply {
                add("functionResponses", list)
            }
            return JsonObject().apply {
                add("toolResponse", toolResponse)
            }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        suspend fun testConnection(apiKey: String): Boolean {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) return false
            val result = CompletableDeferred<Boolean>()
            val client = GeminiLiveClient()
            client.connect(
                apiKey = trimmed,
                voiceName = VisionConstants.DEFAULT_VOICE,
                systemInstruction = "",
                includeTools = false,
                listener = object : Listener {
                    override fun onSetupComplete() {
                        result.complete(true)
                    }
                    override fun onAudioChunk(pcmBytes: ByteArray) {}
                    override fun onInterrupted() {}
                    override fun onTurnComplete() {}
                    override fun onInputTranscription(text: String) {}
                    override fun onToolCalls(calls: List<FunctionCallItem>) {}
                    override fun onGoAway() {}
                    override fun onClosed(code: Int, reason: String) {
                        result.complete(false)
                    }
                    override fun onFailure(errorSummary: String, isTransient: Boolean) {
                        result.complete(false)
                    }
                }
            )
            val ok = withTimeoutOrNull(9_000L) { result.await() } ?: false
            client.close()
            return ok
        }
    }
}
