package com.vision.assistant.tools

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vision.assistant.data.VisionPreferences
import com.vision.assistant.live.PromptBuilder
import com.vision.assistant.live.ToolDeclarations
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Handles any-type file/photo/video attachments up to 100 MB via streaming Gemini Files API upload,
 * focused multi-turn Text Chat with full Vision tool calling, and `ask_attached_file` for voice sessions.
 */
class AttachmentChatManager(
    private val context: Context,
    private val prefs: VisionPreferences
) {

    private val appContext = context.applicationContext

    private val uploadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val chatClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    data class AttachedFile(
        val id: String,
        val uriString: String,
        val name: String,
        val mimeType: String,
        val geminiMimeType: String,
        val sizeBytes: Long,
        val geminiFileUri: String? = null,
        val geminiResourceName: String? = null,
        val localTextExtract: String? = null,
        val statusNote: String = "ready"
    ) {
        fun formattedSize(): String {
            return when {
                sizeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
                sizeBytes >= 1024L -> String.format(Locale.US, "%.0f KB", sizeBytes / 1024.0)
                else -> "$sizeBytes B"
            }
        }

        fun categoryLabel(): String = when {
            mimeType.startsWith("video/") -> "VIDEO"
            mimeType.startsWith("image/") -> "PHOTO"
            mimeType.startsWith("audio/") -> "AUDIO"
            mimeType == "application/pdf" -> "PDF"
            else -> "FILE"
        }
    }

    @Volatile
    var currentAttachment: AttachedFile? = null
        private set

    fun clearAttachment() {
        currentAttachment = null
    }

    fun prepareAttachment(uri: Uri): Result<AttachedFile> {
        val (rawName, queriedSize) = queryDisplayNameAndSize(uri)
        val sizeBytes = if (queriedSize > 0L) queriedSize else measureStreamSizeCapped(uri)
        if (sizeBytes < 0L) {
            return Result.failure(IllegalArgumentException("File could not be read."))
        }
        if (sizeBytes > MAX_FILE_BYTES) {
            return Result.failure(IllegalArgumentException("File is larger than 100 MB limit."))
        }

        val mime = resolveMimeType(uri, rawName)
        val ext = rawName.substringAfterLast('.', "").lowercase()

        var localText: String? = null
        if (isTextLike(mime, ext) && sizeBytes <= 512_000L) {
            localText = readUtf8Bounded(uri, 120_000)
        } else if (ext in setOf("zip", "apk", "docx", "xlsx", "pptx") || mime == "application/zip") {
            localText = inspectZipContents(uri, ext)
        }

        val geminiMime = normalizeGeminiMime(mime, ext)
        var geminiUri: String? = null
        var geminiResName: String? = null
        var statusNote = "ready"

        val apiKey = prefs.getApiKey()
        if (!apiKey.isNullOrBlank() && geminiMime != null) {
            val uploaded = uploadViaResumableFilesApi(apiKey, uri, rawName, geminiMime, sizeBytes)
            if (uploaded != null) {
                geminiUri = uploaded.first
                geminiResName = uploaded.second
                statusNote = "uploaded to gemini"
            } else if (localText == null) {
                statusNote = "metadata only (upload failed)"
            }
        } else if (localText == null) {
            localText = buildBinaryFallbackSummary(uri, rawName, mime, sizeBytes)
        }

        val item = AttachedFile(
            id = UUID.randomUUID().toString(),
            uriString = uri.toString(),
            name = rawName,
            mimeType = mime,
            geminiMimeType = geminiMime ?: mime,
            sizeBytes = sizeBytes,
            geminiFileUri = geminiUri,
            geminiResourceName = geminiResName,
            localTextExtract = localText,
            statusNote = statusNote
        )
        currentAttachment = item
        return Result.success(item)
    }

    fun askAttachedFile(question: String): JsonObject {
        val att = currentAttachment
            ?: return fail("no_attachment", "No file, photo, or video is currently attached in Chat.")
        val apiKey = prefs.getApiKey()
            ?: return fail("missing_api_key", "Gemini API key is required.")
        val q = question.trim().ifEmpty {
            "Analyze this attached file (${att.name}, ${att.formattedSize()}) in detail and summarize everything important in it."
        }

        val activeAtt = ensureUploadedIfNeeded(apiKey, att)
        val parts = buildAttachmentParts(activeAtt, q)
        val payload = JsonObject().apply {
            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("role", "user")
                    add("parts", parts)
                })
            })
        }

        val text = executeGenerateContentTextOnly(apiKey, payload)
            ?: return fail("analysis_failed", "Could not analyze '${activeAtt.name}'.")

        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("file_name", activeAtt.name)
            addProperty("size", activeAtt.formattedSize())
            addProperty("answer", text.take(5000))
        }
    }

    fun sendTextChatTurn(
        userMessage: String,
        recentHistory: List<Pair<Boolean, String>>,
        toolDispatcher: ToolDispatcher
    ): JsonObject {
        val apiKey = prefs.getApiKey()
            ?: return fail("missing_api_key", "Please save your Gemini API key in Tools.")

        val att = currentAttachment?.let { ensureUploadedIfNeeded(apiKey, it) }
        val cleanMsg = userMessage.trim().ifEmpty {
            if (att != null) "Analyze this attached ${att.categoryLabel().lowercase()}: ${att.name}" else ""
        }
        if (cleanMsg.isEmpty()) return fail("empty_message", "Type a message or attach a file.")

        val memoryContext = com.vision.assistant.data.VisionMemoryStore(appContext).formatForPrompt(cleanMsg)
        val cloudRules = prefs.getCachedCloudRules()
        val olderSummary = if (recentHistory.size > 8) {
            val olderMsgs = recentHistory.dropLast(8).map {
                com.vision.assistant.data.ChatHistoryStore.StoredMessage(it.first, it.second, 0L)
            }
            com.vision.assistant.data.ConversationContextManager.formatRecentHistory(olderMsgs, maxRecent = 4)
        } else ""
        val recovery = com.vision.assistant.data.ConversationContextManager(appContext)
            .buildRecoveryContext(isReconnect = false)
        val basePrompt = PromptBuilder.build(
            userName = prefs.getUserName(),
            language = prefs.getLanguage(),
            memoryContext = memoryContext,
            cloudRules = cloudRules,
            activeAttachmentSummary = att?.let { "${it.name} (${it.formattedSize()}, ${it.mimeType})" }.orEmpty(),
            conversationHistoryContext = olderSummary,
            recoveryContext = recovery,
            isTextChat = true
        )
        val systemPrompt = if (att != null) {
            "$basePrompt\n\nTEXT CHAT FILE FOCUS\nThe user attached '${att.name}' (${att.formattedSize()}, ${att.mimeType}). Focus specifically on THIS file/photo/video when answering. You can also call Vision tools if they ask for an action."
        } else {
            basePrompt
        }

        val contents = JsonArray()
        for ((isUser, text) in recentHistory.takeLast(8)) {
            if (text.isBlank()) continue
            contents.add(JsonObject().apply {
                addProperty("role", if (isUser) "user" else "model")
                add("parts", JsonArray().apply {
                    add(JsonObject().apply { addProperty("text", text.take(1500)) })
                })
            })
        }

        val userParts = if (att != null) buildAttachmentParts(att, cleanMsg) else JsonArray().apply {
            add(JsonObject().apply { addProperty("text", cleanMsg) })
        }
        contents.add(JsonObject().apply {
            addProperty("role", "user")
            add("parts", userParts)
        })

        val toolsArr = JsonArray().apply {
            add(JsonObject().apply {
                add(
                    "functionDeclarations",
                    ToolDeclarations.buildFunctionDeclarationsForIntent(
                        queryHint = cleanMsg,
                        hasAttachment = (att != null)
                    )
                )
            })
        }

        toolDispatcher.resetTaskState()
        val executedTools = ArrayList<String>()
        var lastToolName: String? = null
        for (round in 0 until MAX_TEXT_TOOL_ROUNDS) {
            var respJson: JsonObject? = null
            var lastErr = "Request failed."
            var lastCode = 0
            for (model in com.vision.assistant.data.VisionConstants.GEMINI_REST_CHAT_MODELS) {
                val payload = JsonObject().apply {
                    add("systemInstruction", JsonObject().apply {
                        add("parts", JsonArray().apply {
                            add(JsonObject().apply { addProperty("text", systemPrompt) })
                        })
                    })
                    add("contents", contents)
                    add("tools", toolsArr)
                    if (model.contains("gemini-4-hydrogen", ignoreCase = true)) {
                        add("generationConfig", JsonObject().apply {
                            add("thinkingConfig", JsonObject().apply {
                                addProperty("thinkingLevel", "HIGH")
                            })
                        })
                    }
                }
                val body = payload.toString().toRequestBody(JSON_MEDIA)
                val req = Request.Builder()
                    .url("$GEMINI_REST_BASE/$model:generateContent?key=$apiKey")
                    .post(body)
                    .build()
                val attempt = runCatching {
                    chatClient.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            JsonParser.parseString(raw).asJsonObject
                        } else {
                            lastCode = resp.code
                            lastErr = extractError(raw, "HTTP ${resp.code}")
                            null
                        }
                    }
                }.getOrElse {
                    lastErr = it.message ?: "Network error"
                    null
                }
                if (attempt != null) {
                    respJson = attempt
                    break
                }
            }
            if (respJson == null) {
                return fail(if (lastCode > 0) "gemini_http_$lastCode" else "network_error", lastErr)
            }

            val candidateContent = respJson.getAsJsonArray("candidates")
                ?.takeIf { it.size() > 0 }
                ?.get(0)?.asJsonObject
                ?.getAsJsonObject("content")
                ?: return fail("empty_reply", "Vision did not return a response.")

            contents.add(candidateContent)
            val parts = candidateContent.getAsJsonArray("parts") ?: JsonArray()

            val fnCalls = ArrayList<Pair<String, JsonObject>>()
            val textChunks = ArrayList<String>()
            for (i in 0 until parts.size()) {
                val p = parts[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val fc = p.getAsJsonObject("functionCall")
                if (fc != null) {
                    val fnName = fc.get("name")?.asString.orEmpty()
                    val fnArgs = fc.getAsJsonObject("args") ?: JsonObject()
                    if (fnName.isNotEmpty()) fnCalls.add(fnName to fnArgs)
                }
                val t = p.get("text")?.takeIf { !it.isJsonNull }?.asString
                if (!t.isNullOrBlank()) textChunks.add(t)
            }

            if (fnCalls.isEmpty()) {
                val reply = textChunks.joinToString("\n").trim()
                return JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("reply", reply.ifEmpty { "Done." })
                }
            }

            val fnRespParts = JsonArray()
            var pendingScreenshotBytes: ByteArray? = null
            var pendingOcrHint = ""
            for ((fnName, fnArgs) in fnCalls) {
                lastToolName = fnName
                executedTools.add(fnName)
                val toolResult = when (fnName) {
                    "ask_attached_file" -> {
                        val q = fnArgs.get("question")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        askAttachedFile(q)
                    }
                    "look_at_screen" -> {
                        val cap = kotlinx.coroutines.runBlocking {
                            ScreenVisionCapture.capture(toolDispatcher.screenInspector)
                        }
                        if (cap.ok && cap.jpegBytes != null && cap.jpegBytes.isNotEmpty()) {
                            pendingScreenshotBytes = cap.jpegBytes
                            pendingOcrHint = cap.ocrLines
                            JsonObject().apply {
                                addProperty("ok", true)
                                addProperty("image_sent_verified", true)
                                addProperty("image_width", cap.imageWidth)
                                addProperty("image_height", cap.imageHeight)
                                addProperty("image_bytes", cap.jpegBytes.size)
                                if (cap.appName.isNotBlank()) addProperty("app", cap.appName)
                                addProperty("element_count", cap.elementCount)
                                if (cap.ocrLines.isNotBlank()) addProperty("ocr_text", cap.ocrLines)
                                addProperty(
                                    "message",
                                    "Live HD Set-of-Mark screenshot attached (${cap.imageWidth}x${cap.imageHeight}, ${cap.jpegBytes.size} bytes) with 0..1000 coordinate grid and [number] boxes. Analyze this newest screenshot before describing."
                                )
                            }
                        } else {
                            fail(
                                cap.error.ifBlank { "screenshot_failed" },
                                cap.errorDetail.ifBlank { "Could not capture live screenshot." }
                            )
                        }
                    }
                    else -> {
                        val res = toolDispatcher.dispatch(fnName, fnArgs)
                        if (ScreenVisionCapture.shouldAutoAttachVision(fnName, res)) {
                            val cap = kotlinx.coroutines.runBlocking {
                                ScreenVisionCapture.capture(toolDispatcher.screenInspector)
                            }
                            if (cap.ok && cap.jpegBytes != null && cap.jpegBytes.isNotEmpty()) {
                                pendingScreenshotBytes = cap.jpegBytes
                                pendingOcrHint = cap.ocrLines
                                res.addProperty("vision_attached", true)
                                res.addProperty("image_sent_verified", true)
                                res.addProperty("image_width", cap.imageWidth)
                                res.addProperty("image_height", cap.imageHeight)
                                if (cap.ocrLines.isNotBlank()) res.addProperty("ocr_text", cap.ocrLines)
                            } else {
                                res.addProperty("vision_attached", false)
                                res.addProperty("vision_error", cap.error.ifBlank { "screenshot_failed" })
                            }
                        }
                        res
                    }
                }
                fnRespParts.add(JsonObject().apply {
                    add("functionResponse", JsonObject().apply {
                        addProperty("name", fnName)
                        add("response", JsonObject().apply { add("result", toolResult) })
                    })
                })
            }
            if (pendingScreenshotBytes != null) {
                val b64 = android.util.Base64.encodeToString(pendingScreenshotBytes, android.util.Base64.NO_WRAP)
                fnRespParts.add(JsonObject().apply {
                    addProperty(
                        "text",
                        "Live HD annotated phone screenshot attached (0..1000 grid + [number] boxes)." +
                            if (pendingOcrHint.isNotBlank()) "\nOCR text:\n$pendingOcrHint" else ""
                    )
                })
                fnRespParts.add(JsonObject().apply {
                    add("inlineData", JsonObject().apply {
                        addProperty("mimeType", "image/jpeg")
                        addProperty("data", b64)
                    })
                })
            }
            contents.add(JsonObject().apply {
                addProperty("role", "user")
                add("parts", fnRespParts)
            })
        }

        return buildExhaustedLoopResult(lastToolName, executedTools)
    }

    private fun ensureUploadedIfNeeded(apiKey: String, att: AttachedFile): AttachedFile {
        if (!att.geminiFileUri.isNullOrBlank() || normalizeGeminiMime(att.mimeType, att.name.substringAfterLast('.', "").lowercase()) == null) {
            return att
        }
        val uri = runCatching { Uri.parse(att.uriString) }.getOrNull() ?: return att
        val geminiMime = normalizeGeminiMime(att.mimeType, att.name.substringAfterLast('.', "").lowercase()) ?: return att
        val uploaded = uploadViaResumableFilesApi(apiKey, uri, att.name, geminiMime, att.sizeBytes) ?: return att
        val updated = att.copy(
            geminiFileUri = uploaded.first,
            geminiResourceName = uploaded.second,
            statusNote = "uploaded to gemini"
        )
        currentAttachment = updated
        return updated
    }

    private fun buildAttachmentParts(att: AttachedFile, textPrompt: String): JsonArray {
        val parts = JsonArray()
        if (!att.geminiFileUri.isNullOrBlank()) {
            parts.add(JsonObject().apply {
                add("fileData", JsonObject().apply {
                    addProperty("mimeType", att.geminiMimeType)
                    addProperty("fileUri", att.geminiFileUri)
                })
            })
        }
        val fullText = buildString {
            appendLine("[Attached ${att.categoryLabel()}: ${att.name} (${att.formattedSize()}, ${att.mimeType})]")
            val rawExtract = att.localTextExtract
            if (!rawExtract.isNullOrBlank()) {
                val selected = selectRelevantChunks(rawExtract, textPrompt, MAX_PROMPT_EXTRACT_CHARS)
                val isPartial = selected.length < rawExtract.length && att.geminiFileUri.isNullOrBlank()
                appendLine("Extracted contents / metadata:")
                appendLine(selected)
                if (isPartial) {
                    appendLine()
                    appendLine(
                        "[PARTIAL EXTRACT: Showing ${selected.length} of ${rawExtract.length} extracted chars matched to your query. Do NOT claim the full file was analyzed; tell the user only this portion was inspected.]"
                    )
                }
                appendLine()
            }
            append(textPrompt)
        }
        parts.add(JsonObject().apply { addProperty("text", fullText) })
        return parts
    }

    private fun uploadViaResumableFilesApi(
        apiKey: String,
        uri: Uri,
        displayName: String,
        mimeType: String,
        sizeBytes: Long
    ): Pair<String, String>? {
        val metaObj = JsonObject().apply {
            add("file", JsonObject().apply { addProperty("display_name", displayName.take(120)) })
        }
        val startReq = Request.Builder()
            .url("https://generativelanguage.googleapis.com/upload/v1beta/files?key=$apiKey")
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", sizeBytes.toString())
            .header("X-Goog-Upload-Header-Content-Type", mimeType)
            .post(metaObj.toString().toRequestBody(JSON_MEDIA))
            .build()

        val uploadUrl = runCatching {
            uploadClient.newCall(startReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.header("X-Goog-Upload-URL") ?: resp.header("x-goog-upload-url")
            }
        }.getOrNull() ?: return null

        val streamingBody = object : RequestBody() {
            override fun contentType() = mimeType.toMediaTypeOrNull()
            override fun contentLength() = if (sizeBytes > 0L) sizeBytes else -1L
            override fun writeTo(sink: BufferedSink) {
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(65_536)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        sink.write(buf, 0, read)
                    }
                } ?: throw IOException("Unable to read attached file.")
            }
        }

        val uploadReq = Request.Builder()
            .url(uploadUrl)
            .header("X-Goog-Upload-Offset", "0")
            .header("X-Goog-Upload-Command", "upload, finalize")
            .put(streamingBody)
            .build()

        val fileObj = runCatching {
            uploadClient.newCall(uploadReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return null
                JsonParser.parseString(raw).asJsonObject.getAsJsonObject("file")
            }
        }.getOrNull() ?: return null

        val fileUri = fileObj.get("uri")?.takeIf { !it.isJsonNull }?.asString ?: return null
        val resourceName = fileObj.get("name")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        var state = fileObj.get("state")?.takeIf { !it.isJsonNull }?.asString ?: "ACTIVE"

        if (state == "PROCESSING" && resourceName.isNotEmpty()) {
            val deadline = System.currentTimeMillis() + 60_000L
            while (System.currentTimeMillis() < deadline && state == "PROCESSING") {
                Thread.sleep(1_500L)
                val checkReq = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/$resourceName?key=$apiKey")
                    .get()
                    .build()
                val nextState = runCatching {
                    chatClient.newCall(checkReq).execute().use { r ->
                        if (!r.isSuccessful) return@use state
                        JsonParser.parseString(r.body?.string().orEmpty()).asJsonObject
                            .get("state")?.takeIf { !it.isJsonNull }?.asString ?: state
                    }
                }.getOrDefault(state)
                state = nextState
            }
        }
        return if (state == "FAILED") null else (fileUri to resourceName)
    }

    private fun executeGenerateContentTextOnly(apiKey: String, payload: JsonObject): String? {
        val body = payload.toString().toRequestBody(JSON_MEDIA)
        for (model in com.vision.assistant.data.VisionConstants.GEMINI_REST_CHAT_MODELS) {
            val req = Request.Builder()
                .url("$GEMINI_REST_BASE/$model:generateContent?key=$apiKey")
                .post(body)
                .build()
            val text = runCatching {
                chatClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    SmartBrainAndMcpTools.extractGeminiCandidateText(resp.body?.string().orEmpty())
                }
            }.getOrNull()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "attached_file"
        var size = -1L
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val idxName = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val idxSize = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idxName >= 0) {
                        val n = c.getString(idxName)?.trim()
                        if (!n.isNullOrEmpty()) name = n
                    }
                    if (idxSize >= 0 && !c.isNull(idxSize)) {
                        size = c.getLong(idxSize)
                    }
                }
            }
        }
        return name to size
    }

    private fun measureStreamSizeCapped(uri: Uri): Long {
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(32_768)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_FILE_BYTES) return@use total
                }
                total
            } ?: -1L
        }.getOrDefault(-1L)
    }

    private fun resolveMimeType(uri: Uri, name: String): String {
        val resolverType = appContext.contentResolver.getType(uri)?.trim().orEmpty()
        if (resolverType.isNotEmpty() && resolverType != "application/octet-stream") {
            return resolverType
        }
        return when (name.substringAfterLast('.', "").lowercase()) {
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "pdf" -> "application/pdf"
            "txt", "log", "md", "kt", "java", "py", "js", "ts", "css", "xml", "yaml", "yml", "sh" -> "text/plain"
            "html", "htm" -> "text/html"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "zip", "apk" -> "application/zip"
            else -> resolverType.ifEmpty { "application/octet-stream" }
        }
    }

    private fun isTextLike(mime: String, ext: String): Boolean {
        return mime.startsWith("text/") || ext in setOf(
            "txt", "md", "csv", "json", "xml", "html", "htm", "css", "js", "ts",
            "py", "kt", "java", "c", "cpp", "h", "log", "yaml", "yml", "gradle", "kts", "sh"
        )
    }

    private fun normalizeGeminiMime(mime: String, ext: String): String? {
        return when {
            mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/") -> mime
            mime == "application/pdf" -> "application/pdf"
            mime == "text/csv" || ext == "csv" -> "text/csv"
            mime == "application/json" || ext == "json" -> "text/plain"
            isTextLike(mime, ext) -> "text/plain"
            else -> null
        }
    }

    private fun readUtf8Bounded(uri: Uri, maxChars: Int): String {
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (total < maxChars * 2) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                    total += r
                }
                out.toString(Charsets.UTF_8.name()).take(maxChars)
            }.orEmpty()
        }.getOrDefault("")
    }

    private fun inspectZipContents(uri: Uri, ext: String): String {
        val sb = StringBuilder()
        var count = 0
        var docxText = ""
        runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    while (count < 120) {
                        val entry = zis.nextEntry ?: break
                        count++
                        sb.appendLine("- ${entry.name} (${entry.size} bytes)")
                        if (ext == "docx" && entry.name == "word/document.xml") {
                            val xml = zis.readBytes().toString(Charsets.UTF_8)
                            docxText = xml.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(20_000)
                        }
                        zis.closeEntry()
                    }
                }
            }
        }
        return buildString {
            if (docxText.isNotEmpty()) {
                appendLine("Document text:")
                appendLine(docxText)
                appendLine()
            }
            appendLine("Archive contents ($count entries shown):")
            append(sb.toString())
        }.take(25_000)
    }

    private fun buildBinaryFallbackSummary(uri: Uri, name: String, mime: String, sizeBytes: Long): String {
        val preview = runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(4096)
                val r = input.read(buf)
                if (r > 0) {
                    val printable = buf.copyOf(r).map { b ->
                        val c = b.toInt() and 0xFF
                        if (c in 32..126 || c == 10 || c == 13) c.toChar() else '.'
                    }.joinToString("")
                    printable.replace(Regex("\\.{4,}"), " ... ").take(1000)
                } else ""
            }.orEmpty()
        }.getOrDefault("")
        return "File name: $name\nMIME: $mime\nSize: $sizeBytes bytes\nHeader/strings preview:\n$preview"
    }

    private fun extractError(raw: String, fallback: String): String {
        return runCatching {
            JsonParser.parseString(raw).asJsonObject
                .getAsJsonObject("error")?.get("message")?.asString ?: fallback
        }.getOrDefault(fallback)
    }

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }

    companion object {
        const val MAX_FILE_BYTES = 100L * 1024L * 1024L // 100 MB
        private const val MAX_TEXT_TOOL_ROUNDS = 6
        const val MAX_PROMPT_EXTRACT_CHARS = 25_000
        private const val CHUNK_SIZE_CHARS = 5_000
        private const val GEMINI_REST_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun buildExhaustedLoopResult(lastTool: String?, executedTools: List<String>): JsonObject {
            return JsonObject().apply {
                addProperty("ok", false)
                addProperty("partial", true)
                addProperty("error", "max_tool_rounds_reached")
                if (!lastTool.isNullOrBlank()) addProperty("last_tool", lastTool)
                addProperty("rounds_used", MAX_TEXT_TOOL_ROUNDS)
                addProperty("tools_run", executedTools.size)
                addProperty(
                    "reply",
                    "Task stopped after $MAX_TEXT_TOOL_ROUNDS AI steps (last tool: ${lastTool ?: "none"}) without a final answer. Tell me if you want me to continue."
                )
            }
        }

        fun selectRelevantChunks(fullText: String, query: String, maxChars: Int = MAX_PROMPT_EXTRACT_CHARS): String {
            if (fullText.length <= maxChars) return fullText
            if (maxChars <= 0) return ""

            val chunks = ArrayList<Pair<Int, String>>()
            var pos = 0
            var idx = 0
            while (pos < fullText.length) {
                val end = minOf(fullText.length, pos + CHUNK_SIZE_CHARS)
                chunks.add(idx to fullText.substring(pos, end))
                pos = end
                idx++
            }
            if (chunks.isEmpty()) return ""

            val queryTokens = query.lowercase()
                .split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 3 }
                .distinct()

            val scored = chunks.map { (chunkIdx, body) ->
                val lower = body.lowercase()
                val hits = if (queryTokens.isEmpty()) 0 else queryTokens.count { lower.contains(it) }
                Triple(chunkIdx, hits, body)
            }

            // Always include the opening chunk (overview/headers), then highest keyword-matching chunks in original order.
            val selectedIndices = linkedSetOf(0)
            var used = chunks[0].second.length
            val remaining = scored.drop(1)
                .sortedWith(compareByDescending<Triple<Int, Int, String>> { it.second }.thenBy { it.first })

            for ((chunkIdx, _, body) in remaining) {
                if (used + body.length + 32 > maxChars) continue
                selectedIndices.add(chunkIdx)
                used += body.length + 32
            }

            return selectedIndices.sorted().joinToString("\n... [chunk gap] ...\n") { i ->
                chunks[i].second
            }.take(maxChars)
        }
    }
}
