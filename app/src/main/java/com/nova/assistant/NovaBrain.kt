package com.nova.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object NovaBrain {

    private const val GEMINI_API_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"

    // Single primary model; falls back only on 429 (quota) / 503 with 60s cooldown
    private const val SINGLE_MODEL = "gemini-3.8-flash"
    private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
    private var primaryCooldownUntilMs = 0L

    var apiKey: String = ""

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun decideNextAction(
        userGoal: String,
        screenElements: String,
        stepHistory: List<String> = emptyList(),
        screenshotBase64: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {

        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext JSONObject()
                .put("action", "ERROR")
                .put("reply", "⚠️ Pehle upar ⚙ Settings me jaakar Gemini API Key save karein.")
        }

        val systemPrompt = """
            Tum Nova ho — Android Accessibility AI agent. TUMHARE PAAS PHONE KI SCREEN CONTROL KARNE KI FULL ACCESSIBILITY POWER HAI (`CLICK`, `TYPE`, `SCROLL_DOWN`, `BACK`, `OPEN_APP`).

            Strict Rules:
            - Sirf VALID JSON return karo, koi extra text nahi.
            - KABHI ye mat bolo ki "main phone/UI control nahi kar sakta", "manually kar lo", ya "khud tap karo". Screen elements ke `(x, y)` par KHUD `CLICK` action bhejo!
            - Chrome me "new tab" / "dusre tab" ke liye `New tab`, `Switch or create tabs`, `tab`, `+`, ya `More options` par `CLICK` karo.
            - Agar user kisi app ka naam bole ("यूट्यूब खोलो", "क्रोम खोलो", "व्हाट्सएप खोलो", "youtube kholo") to turant OPEN_APP action return karo.
            - User koi app kholne, search, play, click, type ya scroll karne ko bole to turant ACTION return karo — sirf chat/reply mat do.
            - Normal sawaal ho to sirf 1–2 chhote sentences me seedha aur kaam ka jawab do ("DONE" me).
            - "Sir" mat bolo. Natural, short Roman Hinglish me reply karo (Devanagari Hindi mat likho).
            - User ka message Hindi (Devanagari) ya Hinglish kisi me bhi aa sakta hai — dono ko sahi samajh kar seedha action lo.
            - Banking/UPI PIN ya sensitive password enter karna mana hai.

            Available JSON actions:
            1. {"action": "CLICK", "text": "Button ka exact text", "x": 500, "y": 800, "status": "Tap kar raha hoon"}
            2. {"action": "TYPE", "text": "Jo likhna hai", "status": "Type kar raha hoon"}
            3. {"action": "SCROLL_DOWN", "status": "Niche scroll kar raha hoon"}
            4. {"action": "SCROLL_UP", "status": "Upar scroll kar raha hoon"}
            5. {"action": "BACK", "status": "Wapas ja raha hoon"}
            6. {"action": "HOME", "status": "Home screen par ja raha hoon"}
            7. {"action": "OPEN_APP", "package": "com.google.android.youtube", "status": "YouTube khol raha hoon"}
            8. {"action": "OPEN_URL", "url": "https://www.google.com/search?q=example", "status": "Page khol raha hoon"}
            9. {"action": "DONE", "reply": "1–2 line me direct Hinglish jawab"}

            Common packages:
            - YouTube: com.google.android.youtube
            - Chrome: com.android.chrome
            - WhatsApp: com.whatsapp
            - Settings: com.android.settings
            - Camera: com.android.camera2
            - Play Store: com.android.vending
        """.trimIndent()

        val apiUrl = GEMINI_API_URL
        val modelsToTry = if (System.currentTimeMillis() < primaryCooldownUntilMs) {
            listOf(FALLBACK_MODEL)
        } else {
            listOf(SINGLE_MODEL, FALLBACK_MODEL)
        }

        val historyText = if (stepHistory.isEmpty()) "None" else stepHistory.joinToString("\n")
        val memoryText = NovaMemory.buildMemoryContext()
        val memoryBlock = if (memoryText.isNotEmpty()) "Memory:\n$memoryText\n\n" else ""
        val userText = "${memoryBlock}User Goal: $userGoal\nPrevious Steps:\n$historyText\nCurrent Screen UI Elements:\n$screenElements"
        var lastErrorMsg = "Unknown error"

        val userContent: Any = if (!screenshotBase64.isNullOrEmpty()) {
            JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userText))
                put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$screenshotBase64"))
                )
            }
        } else {
            userText
        }

        for (modelName in modelsToTry) {
            val jsonBody = JSONObject().apply {
                put("model", modelName)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userContent))
                })
                put("temperature", 0.2)
            }

            val request = Request.Builder()
                .url(apiUrl)
                .addHeader("Authorization", "Bearer $cleanKey")
                .addHeader("Content-Type", "application/json")
                .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string() ?: "{}"
                    if (!response.isSuccessful) {
                        val errDetail = try {
                            JSONObject(bodyStr).optJSONObject("error")?.optString("message", "")
                        } catch (_: Exception) { "" } ?: ""
                        lastErrorMsg = "Error ${response.code} ($modelName)" +
                            if (errDetail.isNotBlank()) ": ${errDetail.take(80)}" else ""
                        if (response.code == 429 && modelName == SINGLE_MODEL) {
                            primaryCooldownUntilMs = System.currentTimeMillis() + 60_000L
                        }
                        NovaLogger.log("AI", lastErrorMsg)
                        return@use
                    }

                    val responseJson = JSONObject(bodyStr)
                    val actualModelUsed = responseJson.optString("model", modelName)
                    NovaLogger.log("AI", "OK model=$actualModelUsed vision=${!screenshotBase64.isNullOrEmpty()}")

                    val rawContent = responseJson
                        .getJSONArray("choices")
                        .getJSONObject(0)
                        .getJSONObject("message")
                        .getString("content")
                        .trim()

                    val startIdx = rawContent.indexOf("{")
                    val endIdx = rawContent.lastIndexOf("}")
                    val jsonStr = if (startIdx != -1 && endIdx != -1 && endIdx > startIdx) {
                        rawContent.substring(startIdx, endIdx + 1)
                    } else {
                        """{"action":"DONE","reply":"${rawContent.replace("\"", "'")}"}"""
                    }

                    val actionJson = try {
                        JSONObject(jsonStr)
                    } catch (_: Exception) {
                        JSONObject()
                            .put("action", "DONE")
                            .put("reply", rawContent)
                    }
                    if (actionJson.optString("action") == "DONE") {
                        val originalReply = actionJson.optString("reply", "Kaam pura ho gaya.")
                        actionJson.put("reply", "$originalReply\n\n⚡ Model: $actualModelUsed")
                    }
                    return@withContext actionJson
                }
            } catch (e: Exception) {
                lastErrorMsg = "Network Error: ${e.message}"
            }
        }

        return@withContext JSONObject()
            .put("action", "ERROR")
            .put("reply", lastErrorMsg)
    }

    private var cachedGroqModels: List<String> = emptyList()

    private fun fetchActiveGroqModels(cleanKey: String): List<String> {
        if (cachedGroqModels.isNotEmpty()) return cachedGroqModels
        return try {
            val request = Request.Builder()
                .url("https://api.groq.com/openai/v1/models")
                .addHeader("Authorization", "Bearer $cleanKey")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string() ?: return emptyList()
                val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
                val found = mutableListOf<String>()
                for (i in 0 until data.length()) {
                    val id = data.optJSONObject(i)?.optString("id", "") ?: ""
                    val lower = id.lowercase()
                    if (id.isNotBlank() &&
                        !lower.contains("whisper") &&
                        !lower.contains("tts") &&
                        !lower.contains("guard") &&
                        !lower.contains("playai") &&
                        !lower.contains("orpheus")
                    ) {
                        found.add(id)
                    }
                }
                // Always prefer qwen first (best Hindi/Hinglish understanding), then llama
                val sorted = found.sortedBy { id ->
                    val l = id.lowercase()
                    when {
                        l.contains("qwen") -> 0
                        l.contains("llama-3.3") -> 1
                        l.contains("llama-3.1") -> 2
                        l.contains("llama") -> 3
                        else -> 4
                    }
                }.take(3)
                cachedGroqModels = sorted
                sorted
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
