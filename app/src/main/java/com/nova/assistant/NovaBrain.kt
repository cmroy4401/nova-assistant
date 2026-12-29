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

    // Pehle Qwen model try karega, agar 400 aaye to turant FreeAI ke auto/chat:free par chala jayega
    private val qwenAndFallbackModels = listOf(
        "qwen/qwen3.5-flash:free",
        "qwen/qwen3-vl-plus:free",
        "auto/chat:free"
    )

    var apiKey: String = ""

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun decideNextAction(
        userGoal: String,
        screenElements: String
    ): JSONObject = withContext(Dispatchers.IO) {

        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext JSONObject()
                .put("action", "ERROR")
                .put("reply", "⚠️ Pehle upar FreeAI API Key daalkar Save dabayein.")
        }

        val systemPrompt = """
            Tum Nova ho, ek autonomous Android phone agent. Tumhe user ka goal pura karne ke liye mobile screen chalani hai.
            Screen par dikh rahe buttons aur text ko padho aur sirf VALID JSON me agla ek step batao.
            
            Available actions:
            1. {"action": "CLICK", "text": "Button ka exact text", "x": 500, "y": 800, "reason": "Kyu click kar rahe ho"}
            2. {"action": "TYPE", "text": "Jo likhna hai", "target": "Input box ka naam", "reason": "Kyu type kar rahe ho"}
            3. {"action": "SCROLL_DOWN", "reason": "Niche dekhne ke liye"}
            4. {"action": "OPEN_APP", "package": "com.android.chrome", "reason": "App kholne ke liye"}
            5. {"action": "DONE", "reply": "Hinglish me user ko batao ki kaam pura ho gaya ya normal sawal ka jawab do"}
            
            Rules:
            - Agar koi Ad popup dikhe to 'Skip' ya 'Close' par CLICK karo.
            - Agar user ne sirf normal baat puchi hai (jaise hello ya koi sawal), to seedha "DONE" action ke "reply" me jawab do.
            - Sirf JSON return karo, koi extra text nahi.
        """.trimIndent()

        val userMessage = "User Goal: $userGoal\nCurrent Screen UI Elements:\n$screenElements"
        var lastErrorMsg = "Unknown error"

        for (modelName in qwenAndFallbackModels) {
            val jsonBody = JSONObject().apply {
                put("model", modelName)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userMessage))
                })
                put("temperature", 0.2)
            }

            val request = Request.Builder()
                .url(FREEAI_API_URL)
                .addHeader("Authorization", "Bearer $cleanKey")
                .addHeader("Content-Type", "application/json")
                .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string() ?: "{}"
                    if (!response.isSuccessful) {
                        lastErrorMsg = "Error ${response.code} ($modelName): $bodyStr"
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

                    // JSON extract karna chahe AI ne extra text likha ho
                    val startIdx = rawContent.indexOf("{")
                    val endIdx = rawContent.lastIndexOf("}")
                    val jsonStr = if (startIdx != -1 && endIdx != -1 && endIdx > startIdx) {
                        rawContent.substring(startIdx, endIdx + 1)
                    } else {
                        """{"action":"DONE","reply":"${rawContent.replace("\"", "'")}"}"""
                    }

                    val actionJson = JSONObject(jsonStr)
                    if (actionJson.optString("action") == "DONE") {
                        val originalReply = actionJson.optString("reply", "Kaam pura ho gaya.")
                        actionJson.put("reply", "$originalReply\n\n⚡ Model: $actualModelUsed")
                    }
                    return@withContext actionJson
                }
            } catch (e: Exception) {
                lastErrorMsg = "Network/Parse Error: ${e.message}"
            }
        }

        return@withContext JSONObject()
            .put("action", "ERROR")
            .put("reply", lastErrorMsg.take(200))
    }
}
