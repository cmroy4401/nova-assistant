package com.vision.assistant.tools

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.vision.assistant.data.VisionPreferences
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Point 9: PDF/Document Reader (Android PdfRenderer + Gemini multimodal) and
 * Gallery Photo / Screenshot Q&A (explicitly without live camera vision).
 */
class DocAndVisionTools(
    private val context: Context,
    private val prefs: VisionPreferences,
    private val photoTools: PhotoEditorTools
) {

    private val appContext = context.applicationContext
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .build()

    data class DocEntry(
        val index: Int,
        val uri: Uri,
        val name: String,
        val ext: String,
        val sizeBytes: Long
    )

    fun listRecentDocs(limit: Int = 12): JsonObject {
        val docs = queryRecentDocs(limit.coerceIn(1, 25))
        val arr = JsonArray()
        for (d in docs) {
            arr.add(
                JsonObject().apply {
                    addProperty("index", d.index)
                    addProperty("name", d.name)
                    addProperty("type", d.ext)
                    addProperty("size_kb", (d.sizeBytes / 1024L).coerceAtLeast(1L))
                }
            )
        }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("count", docs.size)
            add("documents", arr)
            if (docs.isEmpty()) {
                addProperty("hint", "No readable PDF or text documents visible via MediaStore.")
            }
        }
    }

    fun readDocumentSummary(docIndex: Int = 1, nameQuery: String = "", question: String = ""): JsonObject {
        val docs = queryRecentDocs(25)
        if (docs.isEmpty()) {
            return fail("no_documents", "No PDF or text documents found in Downloads/MediaStore.")
        }
        val target = if (nameQuery.isNotBlank()) {
            docs.firstOrNull { it.name.contains(nameQuery.trim(), ignoreCase = true) }
        } else {
            null
        } ?: docs[(docIndex.coerceAtLeast(1) - 1).coerceIn(0, docs.lastIndex)]

        val q = question.trim().ifEmpty {
            "Summarize this document clearly in short bullet points. Extract key numbers, dates, or action items."
        }

        if (target.ext == "pdf") {
            return analyzePdfDocument(target, q)
        }

        val textContent = runCatching {
            appContext.contentResolver.openInputStream(target.uri)?.use { stream ->
                stream.bufferedReader(Charsets.UTF_8).readText()
            }.orEmpty()
        }.getOrElse {
            return fail("read_failed", it.message ?: "Could not read '${target.name}'.")
        }

        if (textContent.isBlank()) {
            return fail("empty_document", "'${target.name}' is empty or unreadable.")
        }

        val apiKey = prefs.getApiKey()
        if (!apiKey.isNullOrBlank() && textContent.length > 1800) {
            val answer = callGeminiText(
                apiKey = apiKey,
                prompt = "Document: ${target.name}\nUser question: $q\n\nContent:\n${textContent.take(15_000)}"
            )
            if (!answer.isNullOrBlank()) {
                return JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("document", target.name)
                    addProperty("summary", answer.take(4000))
                }
            }
        }

        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("document", target.name)
            addProperty("truncated", textContent.length > 4000)
            addProperty("content", textContent.take(4000))
        }
    }

    fun analyzeGalleryPhoto(photoIndex: Int = 1, nameQuery: String = "", question: String = ""): JsonObject {
        if (!photoTools.ensureMediaPermissions(forVideo = false)) {
            return fail("permission_denied", "Photo gallery permission was denied.")
        }
        val photos = photoTools.queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 40, isVideo = false)
        if (photos.isEmpty()) {
            return fail("no_photos", "No photos found in Gallery.")
        }
        val target = if (nameQuery.isNotBlank()) {
            photos.firstOrNull { it.name.contains(nameQuery.trim(), ignoreCase = true) }
        } else {
            null
        } ?: photos[(photoIndex.coerceAtLeast(1) - 1).coerceIn(0, photos.lastIndex)]

        val apiKey = prefs.getApiKey()
            ?: return fail("missing_api_key", "Gemini API key is required for image analysis.")

        val bmp = photoTools.decodeOrientedBitmap(target.uri, maxDim = 1280)
            ?: return fail("decode_failed", "Could not load '${target.name}'.")

        val jpegBytes = try {
            ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                out.toByteArray()
            }
        } finally {
            bmp.recycle()
        }

        val q = question.trim().ifEmpty {
            "Describe what is in this image or screenshot, read any visible text/errors/numbers, and answer helpfully."
        }
        val answer = callGeminiVision(apiKey, listOf(jpegBytes), q)
            ?: return fail("vision_failed", "Could not analyze '${target.name}'.")

        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("photo", target.name)
            addProperty("analysis", answer.take(4000))
        }
    }

    private fun analyzePdfDocument(doc: DocEntry, question: String): JsonObject {
        val apiKey = prefs.getApiKey()
            ?: return fail("missing_api_key", "Gemini API key is required to read PDF pages.")

        val pfd = runCatching {
            appContext.contentResolver.openFileDescriptor(doc.uri, "r")
        }.getOrNull() ?: return fail("pdf_open_failed", "Could not open '${doc.name}'.")

        val pageJpegs = ArrayList<ByteArray>(4)
        var totalPages = 0
        try {
            PdfRenderer(pfd).use { renderer ->
                totalPages = renderer.pageCount
                val pagesToRead = minOf(renderer.pageCount, MAX_PDF_PAGES)
                for (idx in 0 until pagesToRead) {
                    val page = renderer.openPage(idx)
                    try {
                        val scale = (1024f / page.width.coerceAtLeast(1)).coerceIn(0.5f, 2.0f)
                        val w = (page.width * scale).toInt().coerceAtLeast(100)
                        val h = (page.height * scale).toInt().coerceAtLeast(100)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bmp).drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            ByteArrayOutputStream().use { baos ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos)
                                pageJpegs.add(baos.toByteArray())
                            }
                        } finally {
                            bmp.recycle()
                        }
                    } finally {
                        page.close()
                    }
                }
            }
        } catch (t: Throwable) {
            return fail("pdf_render_failed", t.message ?: "Failed to render PDF pages.")
        } finally {
            runCatching { pfd.close() }
        }

        if (pageJpegs.isEmpty()) {
            return fail("empty_pdf", "'${doc.name}' has 0 readable pages.")
        }

        val answer = callGeminiVision(
            apiKey = apiKey,
            jpegs = pageJpegs,
            prompt = "PDF document '${doc.name}' (showing ${pageJpegs.size} of $totalPages pages).\nQuestion: $question"
        ) ?: return fail("pdf_analyze_failed", "Could not analyze '${doc.name}'.")

        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("document", doc.name)
            addProperty("total_pages", totalPages)
            addProperty("pages_read", pageJpegs.size)
            addProperty("summary", answer.take(4000))
        }
    }

    private fun queryRecentDocs(limit: Int): List<DocEntry> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            photoTools.ensureMediaPermissions(forVideo = false)
        }
        val uris = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            }
            add(MediaStore.Files.getContentUri("external"))
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED
        )
        val allowedExt = setOf("pdf", "txt", "md", "csv", "json", "log")
        val seenNames = HashSet<String>()
        val result = ArrayList<DocEntry>(limit)

        for (collection in uris) {
            if (result.size >= limit) break
            runCatching {
                appContext.contentResolver.query(
                    collection,
                    projection,
                    null,
                    null,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                )?.use { c ->
                    while (c.moveToNext() && result.size < limit) {
                        val id = c.getLong(0)
                        val name = c.getString(1)?.trim().orEmpty()
                        val size = c.getLong(2)
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext in allowedExt && seenNames.add(name.lowercase())) {
                            result.add(
                                DocEntry(
                                    index = result.size + 1,
                                    uri = ContentUris.withAppendedId(collection, id),
                                    name = name,
                                    ext = ext,
                                    sizeBytes = size
                                )
                            )
                        }
                    }
                }
            }
        }
        return result
    }

    private fun callGeminiText(apiKey: String, prompt: String): String? {
        val payload = JsonObject().apply {
            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply { addProperty("text", prompt) })
                    })
                })
            })
        }
        return executeGeminiRest(apiKey, payload)
    }

    private fun callGeminiVision(apiKey: String, jpegs: List<ByteArray>, prompt: String): String? {
        val parts = JsonArray()
        for (bytes in jpegs) {
            parts.add(JsonObject().apply {
                add("inlineData", JsonObject().apply {
                    addProperty("mimeType", "image/jpeg")
                    addProperty("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                })
            })
        }
        parts.add(JsonObject().apply { addProperty("text", prompt) })

        val payload = JsonObject().apply {
            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    add("parts", parts)
                })
            })
        }
        return executeGeminiRest(apiKey, payload)
    }

    private fun executeGeminiRest(apiKey: String, payload: JsonObject): String? {
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        for (model in com.vision.assistant.data.VisionConstants.GEMINI_REST_CHAT_MODELS) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                .post(body)
                .build()
            val text = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    SmartBrainAndMcpTools.extractGeminiCandidateText(resp.body?.string().orEmpty())
                }
            }.getOrNull()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }

    companion object {
        private const val MAX_PDF_PAGES = 4
    }
}
