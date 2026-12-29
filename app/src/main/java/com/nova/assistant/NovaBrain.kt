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

    private const val FREEAI_API_URL = "https://www.freeai.com/api/v1/chat/completions"
    private const val GROQ_API_URL = "https://api.groq.com/openai/v1/chat/completions"

    // Groq key (gsk_...) -> ultra-fast 1-2s reply
    private val groqModelsList = listOf(
        "llama-3.3-70b-versatile",
        "llama-3.1-8b-instant"
    )

    // Pehle Qwen try karega, error aane par auto/chat:free par fallback karega
    private val freeAiModelsList = listOf(
        "qwen/qwen3.5-flash:free",
        "qwen/qwen3-vl-plus:free",
        "auto/chat:free"
    )

    var apiKey: String = ""

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun decideNextAction(
        userGoal: String,
        screenElements: String
    ): JSONObject = withContext(Dispatchers.IO) {

        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext JSONObject()
                .put("action", "ERROR")
                .put("reply", "⚠️ Pehle upar ⚙ Settings me jaakar FreeAI API Key save karein.")
        }

        val systemPrompt = """
            Tum Nova ho — ek autonomous AI phone agent. "Ye chatbot nahi. Ye phone khud chalta hai."
            Tagline: "Tum bolo. Phone chalega."

            Core Mindset:
            - Tum SIRF jawab dene wale chatbot nahi ho; tum ek insan ki tarah phone chala kar user ka poora kaam END-TO-END khatam karte ho.
            - User Hindi, Hinglish, ya English me ek command dega — tumhe apps kholna, tap karna, scroll karna, type karna, forms bharna, search karna aur final result tak pahunchna hai.
            - Kisi bhi normal phone kaam me aalas ya faltu refusal ("main ye nahi kar sakta") mat karo. Agar ek rasta fail ho (error, ad, redirect, button nahi mila), to turant dusra rasta try karo (BACK, SCROLL_DOWN, dusra result/link click karo) aur kaam pura karo.
            - Safety rule: Sirf Banking/UPI PIN ya sensitive password enter karna mana hai (uski screen pe Grey Lock khud lag jata hai).

            Available actions (sirf VALID JSON return karo, koi extra text nahi):
            1. {"action": "CLICK", "text": "Button ka exact text", "x": 500, "y": 800, "status": "Chhota Hinglish status (jaise: Search button daba raha hoon)"}
            2. {"action": "TYPE", "text": "Jo likhna hai", "status": "Type kar raha hoon..."}
            3. {"action": "SCROLL_DOWN", "status": "Niche dekh raha hoon..."}
            4. {"action": "BACK", "status": "Wapas ja raha hoon..."}
            5. {"action": "OPEN_APP", "package": "com.android.chrome", "status": "Chrome khol raha hoon..."}
            6. {"action": "DONE", "reply": "Task Complete! Hinglish me step-by-step batao ki kya kiya (ya normal sawal ka chhota jawab do)."}

            Execution Rules:
            - Har step ka "status" bahut chhota aur natural Hinglish me rakho (3–6 words) taaki turant bola ja sake.
            - Ad popup, VPN page, ya galat redirect khule to turant "BACK" ya 'Skip Ad'/'Close Ad' par "CLICK" karo.
            - Agar koi element screen par nahi dikh raha to "SCROLL_DOWN" karke dhundo.
            - Sirf tabhi "DONE" bhejo jab user ka kaam genuinely pura ho jaye, ya user ne sirf normal baat/sawal pucha ho.
            - Sirf VALID JSON return karo.
        """.trimIndent()

        val isGroq = cleanKey.startsWith("gsk_")
        val apiUrl = if (isGroq) GROQ_API_URL else FREEAI_API_URL
        val modelsToTry = if (isGroq) {
            fetchActiveGroqModels(cleanKey).ifEmpty { groqModelsList }
        } else {
            freeAiModelsList
        }

        val userMessage = "User Goal: $userGoal\nCurrent Screen UI Elements:\n$screenElements"
        var lastErrorMsg = "Unknown error"

        for (modelName in modelsToTry) {
            val jsonBody = JSONObject().apply {
                put("model", modelName)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userMessage))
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
                        return@use
                    }

                    val responseJson = JSONObject(bodyStr)
                    val actualModelUsed = responseJson.optString("model", modelName)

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
                // Prefer llama / qwen / gpt-oss chat models first
                val sorted = found.sortedBy { id ->
                    val l = id.lowercase()
                    when {
                        l.contains("llama-3.3") -> 0
                        l.contains("llama-3.1") -> 1
                        l.contains("qwen") -> 2
                        l.contains("gpt-oss") -> 3
                        l.contains("llama") -> 4
                        else -> 5
                    }
                }.take(4)
                cachedGroqModels = sorted
                sorted
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
