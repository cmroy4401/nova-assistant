package com.vision.assistant.tools

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vision.assistant.data.VisionPreferences
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Point 8: Dual-Brain Pro Reasoning (REST Gemini), MCP / Remote Agent Bridge,
 * and Live Cloud Rules Sync without rebuilding the APK.
 */
class SmartBrainAndMcpTools(private val prefs: VisionPreferences) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(55, TimeUnit.SECONDS)
        .build()

    fun deepThinkPlan(task: String, contextText: String = "", mode: String = "pro"): JsonObject {
        val cleanTask = task.trim()
        if (cleanTask.isEmpty()) {
            return fail("invalid_arg", "Provide the task or problem to solve deeply.")
        }
        val apiKey = prefs.getApiKey()
            ?: return fail("missing_api_key", "Gemini API key is required.")

        val modelsToTry = if (mode.equals("fast", ignoreCase = true)) {
            com.vision.assistant.data.VisionConstants.GEMINI_REST_CHAT_MODELS
        } else {
            com.vision.assistant.data.VisionConstants.GEMINI_REST_PRO_MODELS
        }

        val prompt = buildStructuredPlannerPrompt(cleanTask, contextText)

        var lastError = "Reasoning request failed."
        for (model in modelsToTry) {
            val payload = buildDeepThinkPayload(prompt, model)
            val url = "$GEMINI_REST_BASE/$model:generateContent?key=$apiKey"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            val outcome = runCatching {
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastError = "HTTP ${resp.code}: ${extractGoogleError(raw)}"
                        null
                    } else {
                        extractGeminiCandidateText(raw)
                    }
                }
            }.getOrElse {
                lastError = it.message ?: "Network error"
                null
            }
            if (!outcome.isNullOrBlank()) {
                val parsed = parseStructuredPlan(outcome)
                android.util.Log.i(
                    "SmartBrain",
                    "deepThinkPlan succeeded model=$model structured=${parsed.structuredValid} steps=${parsed.stepCount}"
                )
                return JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("model", model)
                    addProperty("structured_valid", parsed.structuredValid)
                    addProperty("step_count", parsed.stepCount)
                    if (parsed.planJson != null) add("plan", parsed.planJson)
                    addProperty("response", outcome.take(8000))
                }
            }
        }
        return fail("deep_think_failed", lastError)
    }

    fun mcpListTools(serverUrlOverride: String = ""): JsonObject {
        val rawConfig = serverUrlOverride.trim().ifEmpty { prefs.getMcpServerUrl().orEmpty() }
        if (rawConfig.isEmpty()) {
            return fail("missing_mcp_url", "Ask the user to set their MCP server URL in Settings > mcp server.")
        }
        val (url, bearer) = parseUrlAndSecret(rawConfig)

        val rpcBody = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", 1)
            addProperty("method", "tools/list")
            add("params", JsonObject())
        }
        val rpcReq = buildMcpRequest(url, bearer)
            .post(rpcBody.toString().toRequestBody(JSON_MEDIA))
            .build()

        val rpcResult = runCatching {
            client.newCall(rpcReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) parseMcpToolsList(raw) else null
            }
        }.getOrNull()

        if (rpcResult != null) return rpcResult

        // Fallback: simple REST GET <url>/tools
        val restUrl = url.trimEnd('/') + "/tools"
        val restReq = buildMcpRequest(restUrl, bearer).get().build()
        return runCatching {
            client.newCall(restReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return fail("mcp_http_${resp.code}", "MCP server returned HTTP ${resp.code}.")
                }
                parseMcpToolsList(raw) ?: JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("raw", raw.take(3000))
                }
            }
        }.getOrElse {
            fail("mcp_unreachable", it.message ?: "Could not connect to MCP server.")
        }
    }

    fun mcpCallTool(toolName: String, argumentsJson: String = "{}", serverUrlOverride: String = ""): JsonObject {
        val name = toolName.trim()
        if (name.isEmpty()) return fail("invalid_arg", "Provide MCP tool name.")
        val rawConfig = serverUrlOverride.trim().ifEmpty { prefs.getMcpServerUrl().orEmpty() }
        if (rawConfig.isEmpty()) {
            return fail("missing_mcp_url", "Ask the user to set their MCP server URL in Settings > mcp server.")
        }
        val (url, bearer) = parseUrlAndSecret(rawConfig)
        val argsObj = runCatching {
            val cleaned = argumentsJson.trim().ifEmpty { "{}" }
            JsonParser.parseString(cleaned).asJsonObject
        }.getOrElse { JsonObject() }

        val rpcBody = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", 2)
            addProperty("method", "tools/call")
            add("params", JsonObject().apply {
                addProperty("name", name)
                add("arguments", argsObj)
            })
        }

        val rpcReq = buildMcpRequest(url, bearer)
            .post(rpcBody.toString().toRequestBody(JSON_MEDIA))
            .build()

        val rpcOut = runCatching {
            client.newCall(rpcReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val text = extractMcpCallResult(raw)
                    JsonObject().apply {
                        addProperty("ok", true)
                        addProperty("tool", name)
                        addProperty("result", text.take(6000))
                    }
                } else null
            }
        }.getOrNull()

        if (rpcOut != null) return rpcOut

        // Fallback: REST POST <url>/call
        val restBody = JsonObject().apply {
            addProperty("name", name)
            add("arguments", argsObj)
        }
        val restReq = buildMcpRequest(url.trimEnd('/') + "/call", bearer)
            .post(restBody.toString().toRequestBody(JSON_MEDIA))
            .build()
        return runCatching {
            client.newCall(restReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return fail("mcp_call_http_${resp.code}", raw.take(300).ifBlank { "HTTP ${resp.code}" })
                }
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("tool", name)
                    addProperty("result", raw.take(6000))
                }
            }
        }.getOrElse {
            fail("mcp_call_failed", it.message ?: "MCP tool call failed.")
        }
    }

    fun syncCloudRules(urlOverride: String = ""): JsonObject {
        val targetUrl = urlOverride.trim().ifEmpty { prefs.getCloudRulesUrl().orEmpty() }
        if (targetUrl.isEmpty()) {
            return fail("missing_rules_url", "Ask the user to set a Cloud Rules URL (raw Gist/Markdown/JSON) in Settings > rules url.")
        }
        if (urlOverride.isNotBlank()) {
            prefs.setCloudRulesUrl(targetUrl)
        }
        val fetched = fetchRulesSync(targetUrl)
            ?: return fail("rules_fetch_failed", "Could not download rules from $targetUrl.")
        val capped = fetched.trim().take(VisionPreferences.MAX_CLOUD_RULES_CHARS)
        prefs.setCachedCloudRules(capped)
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("chars", capped.length)
            addProperty("preview", capped.take(300))
            addProperty("message", "Synced ${capped.length} chars of cloud rules. Active now and on future sessions.")
        }
    }

    private fun parseMcpToolsList(raw: String): JsonObject? {
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
        val toolsArr = root.getAsJsonObject("result")?.getAsJsonArray("tools")
            ?: root.getAsJsonArray("tools")
            ?: return null
        val simplified = JsonArray()
        for (i in 0 until minOf(toolsArr.size(), 30)) {
            val item = toolsArr[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
            simplified.add(
                JsonObject().apply {
                    addProperty("name", item.get("name")?.takeIf { !it.isJsonNull }?.asString.orEmpty())
                    addProperty(
                        "description",
                        item.get("description")?.takeIf { !it.isJsonNull }?.asString.orEmpty().take(120)
                    )
                }
            )
        }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("count", simplified.size())
            add("tools", simplified)
        }
    }

    private fun extractMcpCallResult(raw: String): String {
        val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return raw
        val resObj = obj.getAsJsonObject("result")
        val contentArr = resObj?.getAsJsonArray("content")
        if (contentArr != null && contentArr.size() > 0) {
            val texts = buildList {
                for (i in 0 until contentArr.size()) {
                    val item = contentArr[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val t = item.get("text")?.takeIf { !it.isJsonNull }?.asString
                    if (!t.isNullOrBlank()) add(t)
                }
            }
            if (texts.isNotEmpty()) return texts.joinToString("\n")
        }
        return resObj?.toString() ?: obj.toString()
    }

    private fun buildMcpRequest(url: String, bearer: String): Request.Builder {
        val b = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/event-stream")
            .header("User-Agent", "VisionAssistant/1.0")
        if (bearer.isNotEmpty()) {
            b.header("Authorization", "Bearer $bearer")
        }
        return b
    }

    private fun extractGoogleError(raw: String): String {
        return runCatching {
            JsonParser.parseString(raw).asJsonObject
                .getAsJsonObject("error")?.get("message")?.asString ?: raw.take(200)
        }.getOrDefault(raw.take(200))
    }

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }

    companion object {
        private const val GEMINI_REST_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun extractGeminiCandidateText(raw: String): String? {
            return runCatching {
                val root = JsonParser.parseString(raw).asJsonObject
                val candidates = root.getAsJsonArray("candidates") ?: return null
                if (candidates.size() == 0) return null
                val parts = candidates[0].asJsonObject
                    .getAsJsonObject("content")
                    ?.getAsJsonArray("parts") ?: return null
                val sb = StringBuilder()
                for (i in 0 until parts.size()) {
                    val p = parts[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val t = p.get("text")?.takeIf { !it.isJsonNull }?.asString
                    if (!t.isNullOrEmpty()) sb.append(t)
                }
                sb.toString().trim().ifEmpty { null }
            }.getOrNull()
        }

        private fun parseUrlAndSecret(raw: String): Pair<String, String> {
            val idx = raw.indexOf('|')
            return if (idx > 0) {
                raw.substring(0, idx).trim() to raw.substring(idx + 1).trim()
            } else {
                raw.trim() to ""
            }
        }

        fun testMcpUrlSync(rawConfig: String): String {
            val (url, bearer) = parseUrlAndSecret(rawConfig)
            if (!url.startsWith("http://") && !url.startsWith("https://")) return "invalid url"
            val client = OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()
            val rpcBody = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
            val req = Request.Builder()
                .url(url)
                .apply { if (bearer.isNotEmpty()) header("Authorization", "Bearer $bearer") }
                .header("Accept", "application/json")
                .post(rpcBody.toRequestBody(JSON_MEDIA))
                .build()
            return runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        "ok"
                    } else {
                        val restReq = Request.Builder()
                            .url(url.trimEnd('/') + "/tools")
                            .apply { if (bearer.isNotEmpty()) header("Authorization", "Bearer $bearer") }
                            .get()
                            .build()
                        client.newCall(restReq).execute().use { r2 ->
                            if (r2.isSuccessful) "ok" else "http ${resp.code}"
                        }
                    }
                }
            }.getOrElse { "failed" }
        }

        fun fetchRulesSync(rawUrl: String): String? {
            val url = rawUrl.trim()
            if (!url.startsWith("http://") && !url.startsWith("https://")) return null
            val client = OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "VisionAssistant/1.0")
                .get()
                .build()
            return runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    resp.body?.string()?.trim()?.ifEmpty { null }
                }
            }.getOrNull()
        }

        data class StructuredPlanParseResult(
            val structuredValid: Boolean,
            val stepCount: Int,
            val planJson: JsonObject?
        )

        fun buildStructuredPlannerPrompt(task: String, contextText: String = ""): String {
            return buildString {
                appendLine("You are Vision's Deep Engineering & Strategy Brain.")
                appendLine("Respond with ONE valid JSON object (no markdown commentary outside JSON) following this exact schema:")
                appendLine("{")
                appendLine("  \"goal\": \"concise overall objective\",")
                appendLine("  \"steps\": [")
                appendLine("    {")
                appendLine("      \"step_number\": 1,")
                appendLine("      \"title\": \"short action step\",")
                appendLine("      \"tool\": \"exact Vision tool name (e.g. save_project_file, inspect_screen, deep_think_plan, open_url)\",")
                appendLine("      \"expected_result\": \"what proves this step worked\",")
                appendLine("      \"failure_condition\": \"what indicates failure or fallback needed\"")
                appendLine("    }")
                appendLine("  ],")
                appendLine("  \"verification_method\": \"how to verify final task completion objectively\",")
                appendLine("  \"final_status\": \"ready_to_execute\",")
                appendLine("  \"code_or_solution\": \"optional complete code/solution ready for save_project_file\"")
                appendLine("}")
                appendLine()
                appendLine("TASK:")
                appendLine(task.trim())
                if (contextText.isNotBlank()) {
                    appendLine()
                    appendLine("CONTEXT:")
                    appendLine(contextText.trim().take(4000))
                }
            }
        }

        fun buildDeepThinkPayload(prompt: String, model: String): JsonObject {
            return JsonObject().apply {
                add("contents", JsonArray().apply {
                    add(JsonObject().apply {
                        add("parts", JsonArray().apply {
                            add(JsonObject().apply { addProperty("text", prompt) })
                        })
                    })
                })
                if (model.contains("gemini-4-hydrogen", ignoreCase = true)) {
                    add("generationConfig", JsonObject().apply {
                        add("thinkingConfig", JsonObject().apply {
                            addProperty("thinkingLevel", "HIGH")
                        })
                    })
                }
            }
        }

        fun parseStructuredPlan(rawOutput: String): StructuredPlanParseResult {
            val cleaned = rawOutput.trim()
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()

            val candidate = if (cleaned.startsWith("{")) {
                cleaned
            } else {
                val start = cleaned.indexOf('{')
                val end = cleaned.lastIndexOf('}')
                if (start in 0 until end) cleaned.substring(start, end + 1) else ""
            }
            if (candidate.isEmpty()) {
                return StructuredPlanParseResult(false, 0, null)
            }

            val obj = runCatching {
                val el = JsonParser.parseString(candidate)
                if (el.isJsonObject) el.asJsonObject else null
            }.getOrNull() ?: return StructuredPlanParseResult(false, 0, null)

            val goal = obj.get("goal")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val stepsArr = obj.get("steps")?.takeIf { it.isJsonArray }?.asJsonArray
            if (goal.isEmpty() || stepsArr == null || stepsArr.size() == 0) {
                return StructuredPlanParseResult(false, 0, obj)
            }

            var validSteps = 0
            for (i in 0 until stepsArr.size()) {
                val step = stepsArr[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val title = step.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val tool = step.get("tool")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (title.isNotEmpty() || tool.isNotEmpty()) validSteps++
            }
            return StructuredPlanParseResult(
                structuredValid = validSteps > 0,
                stepCount = validSteps,
                planJson = obj
            )
        }
    }
}
