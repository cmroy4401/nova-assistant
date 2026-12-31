package com.vision.assistant.tools

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full on-device Photo Editor & Multi-Photo Collage engine.
 * Reads directly from Android MediaStore and exports edited results to Gallery (Pictures/Vision).
 */
class PhotoEditorTools(private val context: Context) {

    private val appContext = context.applicationContext

    data class MediaEntry(
        val index: Int,
        val id: Long,
        val uri: Uri,
        val name: String,
        val durationMs: Long,
        val dateAddedSec: Long
    )

    fun listRecentMedia(type: String, limit: Int): JsonObject {
        if (!ensureMediaPermissions(forVideo = type.lowercase() in setOf("video", "audio", "all"))) {
            return fail("permission_denied", "Gallery/media permission was denied.")
        }
        val cap = limit.coerceIn(1, 20)
        val kind = type.lowercase().trim().ifEmpty { "photo" }
        val entries = when (kind) {
            "video" -> queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cap, isVideo = true)
            "audio", "music" -> queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cap, isVideo = true)
            else -> queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cap, isVideo = false)
        }
        val arr = JsonArray()
        for (e in entries) {
            arr.add(
                JsonObject().apply {
                    addProperty("index", e.index)
                    addProperty("name", e.name)
                    if (e.durationMs > 0L) addProperty("duration_sec", e.durationMs / 1000)
                }
            )
        }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("type", kind)
            addProperty("count", entries.size)
            add("items", arr)
        }
    }

    fun editPhoto(
        photoIndex: Int,
        nameQuery: String,
        brightness: Int,
        contrast: Int,
        saturation: Int,
        warmth: Int,
        filter: String,
        rotateDeg: Int,
        flip: String,
        aspectRatio: String,
        blurRadius: Int,
        vignette: Boolean,
        overlayText: String,
        textColor: String,
        textPosition: String,
        borderPx: Int,
        borderColor: String
    ): JsonObject {
        if (!ensureMediaPermissions(forVideo = false)) {
            return fail("permission_denied", "Photo gallery permission was denied.")
        }
        val target = resolvePhoto(photoIndex, nameQuery)
            ?: return fail("photo_not_found", "No matching photo found in Gallery.")

        val decoded = decodeOrientedBitmap(target.uri, maxDim = 2048)
            ?: return fail("decode_failed", "Could not decode '${target.name}'.")

        return runCatching {
            var bmp = applyGeometry(decoded, rotateDeg, flip, aspectRatio)
            if (bmp !== decoded) decoded.recycle()

            if (blurRadius > 0) {
                val blurred = fastBlur(bmp, blurRadius.coerceIn(1, 25))
                if (blurred !== bmp) bmp.recycle()
                bmp = blurred
            }

            val styled = applyColorAndFilter(
                bmp,
                brightness.coerceIn(-100, 100),
                contrast.coerceIn(-100, 100),
                saturation.coerceIn(0, 200),
                warmth.coerceIn(-100, 100),
                filter.lowercase().trim()
            )
            if (styled !== bmp) bmp.recycle()
            bmp = styled

            if (vignette || overlayText.isNotBlank() || borderPx > 0) {
                val decorated = applyDecorations(
                    bmp,
                    vignette = vignette,
                    overlayText = overlayText.trim(),
                    textColor = textColor.lowercase().trim(),
                    textPosition = textPosition.lowercase().trim(),
                    borderPx = borderPx.coerceIn(0, 100),
                    borderColor = borderColor.lowercase().trim()
                )
                if (decorated !== bmp) bmp.recycle()
                bmp = decorated
            }

            val outName = "Vision_Edit_${timestampTag()}.jpg"
            val savedUri = saveBitmapToGallery(bmp, outName)
            bmp.recycle()
            if (savedUri == null) {
                return fail("save_failed", "Edited photo could not be saved to Gallery.")
            }
            JsonObject().apply {
                addProperty("ok", true)
                addProperty("source", target.name)
                addProperty("saved_file", outName)
                addProperty("saved_uri", savedUri.toString())
                addProperty("message", "Edited photo saved to Gallery as $outName (Pictures/Vision).")
            }
        }.getOrElse {
            fail("edit_failed", it.message ?: "Photo edit failed.")
        }
    }

    fun createCollage(
        indicesCsv: String,
        count: Int,
        aspectRatio: String,
        spacingPx: Int,
        bgColor: String,
        titleText: String
    ): JsonObject {
        if (!ensureMediaPermissions(forVideo = false)) {
            return fail("permission_denied", "Photo gallery permission was denied.")
        }
        val allPhotos = queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 30, isVideo = false)
        if (allPhotos.size < 2) {
            return fail("not_enough_photos", "Need at least 2 photos in Gallery to create a collage.")
        }

        val pickedIndices = indicesCsv.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..allPhotos.size }
            .take(6)

        val selected = if (pickedIndices.size >= 2) {
            pickedIndices.map { allPhotos[it - 1] }
        } else {
            allPhotos.take(count.coerceIn(2, minOf(6, allPhotos.size)))
        }

        val (outW, outH) = when (aspectRatio.lowercase().trim()) {
            "9:16", "reel", "story" -> 1080 to 1920
            "16:9", "youtube" -> 1920 to 1080
            "4:5", "portrait" -> 1080 to 1350
            else -> 1440 to 1440
        }

        return runCatching {
            val canvasBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(canvasBmp)
            canvas.drawColor(parseColor(bgColor, Color.BLACK))

            val gap = spacingPx.coerceIn(0, 48).toFloat()
            val headerSpace = if (titleText.isNotBlank()) 110f else 0f
            val cells = computeCollageGrid(selected.size, outW.toFloat(), outH.toFloat() - headerSpace, gap, headerSpace)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            selected.forEachIndexed { idx, entry ->
                val rect = cells.getOrNull(idx) ?: return@forEachIndexed
                val photoBmp = decodeOrientedBitmap(entry.uri, maxDim = 1280) ?: return@forEachIndexed
                drawCenterCrop(canvas, photoBmp, rect, paint)
                photoBmp.recycle()
            }

            if (titleText.isNotBlank()) {
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (bgColor.equals("white", ignoreCase = true)) Color.BLACK else Color.WHITE
                    textSize = 46f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText(titleText.trim().take(40), outW / 2f, 72f, textPaint)
            }

            val outName = "Vision_Collage_${timestampTag()}.jpg"
            val savedUri = saveBitmapToGallery(canvasBmp, outName)
            canvasBmp.recycle()
            if (savedUri == null) {
                return fail("save_failed", "Could not save collage to Gallery.")
            }
            JsonObject().apply {
                addProperty("ok", true)
                addProperty("photos_used", selected.size)
                addProperty("saved_file", outName)
                addProperty("saved_uri", savedUri.toString())
                addProperty("message", "Collage with ${selected.size} photos saved to Gallery as $outName (Pictures/Vision).")
            }
        }.getOrElse {
            fail("collage_failed", it.message ?: "Collage creation failed.")
        }
    }

    internal fun ensureMediaPermissions(forVideo: Boolean): Boolean {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (forVideo) {
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
            } else {
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            }
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(appContext, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return true
        return runBlocking {
            PermissionProxyActivity.ensurePermissions(appContext, missing.toTypedArray())
        }
    }

    internal fun queryMedia(contentUri: Uri, limit: Int, isVideo: Boolean): List<MediaEntry> {
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATE_ADDED)
            if (isVideo) add(MediaStore.MediaColumns.DURATION)
        }.toTypedArray()

        val result = ArrayList<MediaEntry>(limit)
        runCatching {
            appContext.contentResolver.query(
                contentUri,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { c ->
                var idx = 1
                while (c.moveToNext() && result.size < limit) {
                    val id = c.getLong(0)
                    val name = c.getString(1) ?: "item_$id"
                    val dateAdded = c.getLong(2)
                    val dur = if (isVideo) c.getLong(3) else 0L
                    result.add(
                        MediaEntry(
                            index = idx++,
                            id = id,
                            uri = ContentUris.withAppendedId(contentUri, id),
                            name = name,
                            durationMs = dur,
                            dateAddedSec = dateAdded
                        )
                    )
                }
            }
        }
        return result
    }

    private fun resolvePhoto(index: Int, nameQuery: String): MediaEntry? {
        val list = queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 40, isVideo = false)
        if (list.isEmpty()) return null
        if (nameQuery.isNotBlank()) {
            val matched = list.firstOrNull { it.name.contains(nameQuery.trim(), ignoreCase = true) }
            if (matched != null) return matched
        }
        val safeIdx = (index.coerceAtLeast(1) - 1).coerceIn(0, list.lastIndex)
        return list[safeIdx]
    }

    internal fun decodeOrientedBitmap(uri: Uri, maxDim: Int): Bitmap? {
        val cr = appContext.contentResolver
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxDim * 2 || boundsOpts.outHeight / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val raw = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) } ?: return null

        val orientation = runCatching {
            cr.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL) ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
        }
        val scale = maxDim.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1)
        if (scale < 1f) matrix.postScale(scale, scale)

        if (matrix.isIdentity) return raw
        val transformed = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (transformed !== raw) raw.recycle()
        return transformed
    }

    private fun applyGeometry(src: Bitmap, rotateDeg: Int, flip: String, aspectRatio: String): Bitmap {
        var working = src
        val m = Matrix()
        if (rotateDeg % 360 != 0) m.postRotate((rotateDeg % 360).toFloat())
        when (flip.lowercase().trim()) {
            "horizontal", "h" -> m.postScale(-1f, 1f)
            "vertical", "v" -> m.postScale(1f, -1f)
        }
        if (!m.isIdentity) {
            val rotated = Bitmap.createBitmap(working, 0, 0, working.width, working.height, m, true)
            working = rotated
        }

        val targetRatio = when (aspectRatio.lowercase().trim()) {
            "1:1", "square" -> 1f
            "4:5", "portrait" -> 4f / 5f
            "9:16", "reel", "story" -> 9f / 16f
            "16:9", "youtube" -> 16f / 9f
            else -> return working
        }

        val curW = working.width.toFloat()
        val curH = working.height.toFloat()
        val curRatio = curW / curH
        val cropW: Int
        val cropH: Int
        if (curRatio > targetRatio) {
            cropH = working.height
            cropW = (curH * targetRatio).toInt().coerceAtLeast(1)
        } else {
            cropW = working.width
            cropH = (curW / targetRatio).toInt().coerceAtLeast(1)
        }
        val x = ((working.width - cropW) / 2).coerceAtLeast(0)
        val y = ((working.height - cropH) / 2).coerceAtLeast(0)
        val cropped = Bitmap.createBitmap(working, x, y, cropW, cropH)
        if (working !== src && working !== cropped) working.recycle()
        return cropped
    }

    private fun applyColorAndFilter(
        src: Bitmap,
        brightness: Int,
        contrast: Int,
        saturation: Int,
        warmth: Int,
        filter: String
    ): Bitmap {
        val cm = ColorMatrix()

        // Filter preset first
        when (filter) {
            "bw", "grayscale", "mono" -> cm.setSaturation(0f)
            "vintage", "sepia" -> {
                val sepia = ColorMatrix(
                    floatArrayOf(
                        0.393f, 0.769f, 0.189f, 0f, 0f,
                        0.349f, 0.686f, 0.168f, 0f, 0f,
                        0.272f, 0.534f, 0.131f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(sepia)
            }
            "warm" -> cm.postConcat(warmthMatrix(35))
            "cool" -> cm.postConcat(warmthMatrix(-35))
            "vivid" -> {
                val sat = ColorMatrix().apply { setSaturation(1.45f) }
                cm.postConcat(sat)
                cm.postConcat(contrastBrightnessMatrix(15, 5))
            }
            "cinema", "cinematic" -> {
                val sat = ColorMatrix().apply { setSaturation(0.85f) }
                cm.postConcat(sat)
                cm.postConcat(contrastBrightnessMatrix(22, -6))
            }
        }

        if (saturation != 100 && filter != "bw") {
            val s = ColorMatrix().apply { setSaturation(saturation / 100f) }
            cm.postConcat(s)
        }
        if (warmth != 0) {
            cm.postConcat(warmthMatrix(warmth))
        }
        if (brightness != 0 || contrast != 0) {
            cm.postConcat(contrastBrightnessMatrix(contrast, brightness))
        }

        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun warmthMatrix(warmth: Int): ColorMatrix {
        val delta = (warmth / 100f) * 32f
        return ColorMatrix(
            floatArrayOf(
                1f, 0f, 0f, 0f, delta,
                0f, 1f, 0f, 0f, delta * 0.25f,
                0f, 0f, 1f, 0f, -delta,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    private fun contrastBrightnessMatrix(contrast: Int, brightness: Int): ColorMatrix {
        val scale = ((contrast + 100f) / 100f).coerceIn(0.2f, 2.2f)
        val translate = (-0.5f * scale + 0.5f) * 255f + (brightness * 1.4f)
        return ColorMatrix(
            floatArrayOf(
                scale, 0f, 0f, 0f, translate,
                0f, scale, 0f, 0f, translate,
                0f, 0f, scale, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    private fun fastBlur(src: Bitmap, radius: Int): Bitmap {
        val factor = (1f + radius * 0.6f).coerceIn(1.5f, 16f)
        val sw = (src.width / factor).toInt().coerceAtLeast(8)
        val sh = (src.height / factor).toInt().coerceAtLeast(8)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val up = Bitmap.createScaledBitmap(small, src.width, src.height, true)
        if (small !== up) small.recycle()
        return up
    }

    private fun applyDecorations(
        src: Bitmap,
        vignette: Boolean,
        overlayText: String,
        textColor: String,
        textPosition: String,
        borderPx: Int,
        borderColor: String
    ): Bitmap {
        val outW = src.width + borderPx * 2
        val outH = src.height + borderPx * 2
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (borderPx > 0) {
            canvas.drawColor(parseColor(borderColor, Color.WHITE))
        }
        canvas.drawBitmap(src, borderPx.toFloat(), borderPx.toFloat(), null)

        if (vignette) {
            val cx = outW / 2f
            val cy = outH / 2f
            val r = maxOf(outW, outH) * 0.72f
            val vPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    cx, cy, r,
                    intArrayOf(Color.TRANSPARENT, Color.argb(40, 0, 0, 0), Color.argb(175, 0, 0, 0)),
                    floatArrayOf(0.45f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), vPaint)
        }

        if (overlayText.isNotEmpty()) {
            val fontSize = (minOf(outW, outH) * 0.065f).coerceIn(28f, 120f)
            val tPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = parseColor(textColor, Color.WHITE)
                textSize = fontSize
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(8f, 0f, 3f, Color.argb(180, 0, 0, 0))
            }
            val y = when (textPosition) {
                "top" -> borderPx + fontSize * 1.4f
                "center", "middle" -> outH / 2f + fontSize * 0.35f
                else -> outH - borderPx - fontSize * 0.75f
            }
            canvas.drawText(overlayText.take(60), outW / 2f, y, tPaint)
        }
        return out
    }

    private fun computeCollageGrid(count: Int, w: Float, h: Float, gap: Float, topOffset: Float): List<RectF> {
        val rects = ArrayList<RectF>(count)
        when (count) {
            2 -> {
                val cellH = (h - gap * 3) / 2f
                rects.add(RectF(gap, topOffset + gap, w - gap, topOffset + gap + cellH))
                rects.add(RectF(gap, topOffset + gap * 2 + cellH, w - gap, topOffset + h - gap))
            }
            3 -> {
                val topH = (h - gap * 3) * 0.55f
                val botW = (w - gap * 3) / 2f
                rects.add(RectF(gap, topOffset + gap, w - gap, topOffset + gap + topH))
                rects.add(RectF(gap, topOffset + gap * 2 + topH, gap + botW, topOffset + h - gap))
                rects.add(RectF(gap * 2 + botW, topOffset + gap * 2 + topH, w - gap, topOffset + h - gap))
            }
            4 -> {
                val cellW = (w - gap * 3) / 2f
                val cellH = (h - gap * 3) / 2f
                for (row in 0..1) {
                    for (col in 0..1) {
                        val l = gap + col * (cellW + gap)
                        val t = topOffset + gap + row * (cellH + gap)
                        rects.add(RectF(l, t, l + cellW, t + cellH))
                    }
                }
            }
            else -> {
                val cols = 2
                val rows = (count + 1) / 2
                val cellW = (w - gap * (cols + 1)) / cols
                val cellH = (h - gap * (rows + 1)) / rows
                for (i in 0 until count) {
                    val r = i / cols
                    val c = i % cols
                    val l = gap + c * (cellW + gap)
                    val t = topOffset + gap + r * (cellH + gap)
                    rects.add(RectF(l, t, l + cellW, t + cellH))
                }
            }
        }
        return rects
    }

    private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap, dst: RectF, paint: Paint) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val dstRatio = dst.width() / dst.height()
        val srcRatio = bw / bh
        val srcRect = if (srcRatio > dstRatio) {
            val cw = (bh * dstRatio).toInt()
            val x = ((bmp.width - cw) / 2).coerceAtLeast(0)
            Rect(x, 0, x + cw, bmp.height)
        } else {
            val ch = (bw / dstRatio).toInt()
            val y = ((bmp.height - ch) / 2).coerceAtLeast(0)
            Rect(0, y, bmp.width, y + ch)
        }
        canvas.drawBitmap(bmp, srcRect, dst, paint)
    }

    private fun saveBitmapToGallery(bmp: Bitmap, displayName: String): Uri? {
        val cr = appContext.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Vision")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            return runCatching {
                cr.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                cr.update(uri, values, null, null)
                uri
            }.getOrNull()
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Vision")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, displayName)
            return runCatching {
                FileOutputStream(file).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, out) }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DATA, file.absolutePath)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                }
                cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: Uri.fromFile(file)
            }.getOrNull()
        }
    }

    private fun parseColor(name: String, defaultColor: Int): Int = when (name.lowercase().trim()) {
        "white" -> Color.WHITE
        "black" -> Color.BLACK
        "gold", "yellow" -> Color.parseColor("#FFD166")
        "cyan", "blue" -> Color.parseColor("#00E5FF")
        "red" -> Color.parseColor("#FF4D5A")
        "green" -> Color.parseColor("#00FF9C")
        "dark" -> Color.parseColor("#0C1118")
        else -> defaultColor
    }

    private fun timestampTag(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }
}
