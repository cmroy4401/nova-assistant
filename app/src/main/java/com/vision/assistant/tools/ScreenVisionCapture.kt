package com.vision.assistant.tools

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.gson.JsonObject
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.vision.assistant.service.VisionAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Captures HD (1080px / 82%) live screenshots with:
 * 1) On-device ML Kit Devanagari + Latin OCR text + normalized (x, y) centers
 * 2) Set-of-Mark (SoM) colored bounding boxes & [index] badges for interactive elements
 * 3) Subtle 0..1000 coordinate grid lines & axis ticks for exact tap_xy targeting.
 */
object ScreenVisionCapture {

    private const val TAG = "ScreenVisionCapture"

    data class CaptureResult(
        val ok: Boolean,
        val jpegBytes: ByteArray? = null,
        val imageWidth: Int = 0,
        val imageHeight: Int = 0,
        val ocrLines: String = "",
        val ocrCount: Int = 0,
        val appName: String = "",
        val elementCount: Int = 0,
        val error: String = "",
        val errorDetail: String = ""
    )

    private val recognizer by lazy {
        TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }

    fun shouldAutoAttachVision(toolName: String, result: JsonObject): Boolean {
        val screenTools = setOf("inspect_screen", "tap", "tap_xy", "type_text", "scroll", "swipe", "scroll_and_tap")
        if (toolName !in screenTools) return false
        val err = result.get("error")?.asString.orEmpty()
        if (err == "blocked_app" || err == "accessibility_disabled" || err == "cancelled") return false
        val ok = result.get("ok")?.asBoolean ?: false
        if (!ok) return true
        val changed = result.get("screen_changed")?.asBoolean ?: true
        if (toolName != "inspect_screen" && !changed) return true
        val elemCount = result.get("element_count")?.asInt ?: 99
        return elemCount < 4
    }

    internal fun isValidJpegBytes(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < 100) return false
        return (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
    }

    suspend fun capture(screenInspector: ScreenInspector): CaptureResult {
        val service = VisionAccessibilityService.instance
        if (service == null) {
            Log.w(TAG, "Screenshot skipped: accessibility service not connected")
            return CaptureResult(
                ok = false,
                error = "accessibility_disabled",
                errorDetail = "VisionAccessibilityService is disconnected."
            )
        }

        val overlayInfo = withContext(Dispatchers.IO) {
            screenInspector.captureOverlayInfo()
        }
        if (overlayInfo.blocked) {
            Log.i(TAG, "Screenshot skipped: foreground app is blocked")
            return CaptureResult(
                ok = false,
                error = "blocked_app",
                errorDetail = "Sensitive financial or credential app is blocked."
            )
        }

        val detailed = withTimeoutOrNull(4_500L) {
            suspendCancellableCoroutine<VisionAccessibilityService.ScreenshotBitmapResult> { cont ->
                service.takeScreenshotBitmapDetailed(maxWidth = 1080) { res ->
                    if (cont.isActive) {
                        cont.resume(res)
                    } else {
                        res.bitmap?.recycle()
                    }
                }
            }
        }
        if (detailed == null) {
            Log.w(TAG, "Screenshot timed out after 4500ms")
            return CaptureResult(
                ok = false,
                error = "screenshot_timeout",
                errorDetail = "Timed out waiting for Android takeScreenshot callback."
            )
        }

        val rawBitmap = detailed.bitmap
        if (rawBitmap == null || rawBitmap.isRecycled || rawBitmap.width <= 0 || rawBitmap.height <= 0) {
            rawBitmap?.recycle()
            val detail = detailed.errorMessage.ifBlank { "Screenshot bitmap unavailable." }
            Log.w(TAG, "Screenshot unavailable (code=${detailed.errorCode}): $detail")
            return CaptureResult(
                ok = false,
                error = "screenshot_failed",
                errorDetail = detail
            )
        }

        return withContext(Dispatchers.Default) {
            try {
                val imgW = rawBitmap.width
                val imgH = rawBitmap.height

                // 1. Run offline OCR BEFORE drawing Set-of-Mark overlays so boxes never obscure text.
                val (ocrText, ocrCount) = runOfflineOcr(rawBitmap)

                // 2. Draw 0..1000 coordinate grid + Set-of-Mark numbered bounding boxes.
                drawSetOfMarkAndGrid(
                    bitmap = rawBitmap,
                    elements = overlayInfo.snapshot?.elements.orEmpty(),
                    rawScreenW = overlayInfo.screenW,
                    rawScreenH = overlayInfo.screenH
                )

                // 3. Compress crisp HD JPEG (82% quality) and validate payload.
                val baos = ByteArrayOutputStream()
                val compressed = rawBitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
                val bytes = baos.toByteArray()
                if (!compressed || !isValidJpegBytes(bytes)) {
                    Log.w(TAG, "Invalid encoded JPEG screenshot (compressed=$compressed size=${bytes.size})")
                    return@withContext CaptureResult(
                        ok = false,
                        imageWidth = imgW,
                        imageHeight = imgH,
                        error = "screenshot_encode_failed",
                        errorDetail = "JPEG compression produced invalid bytes (${bytes.size} bytes)."
                    )
                }

                Log.d(
                    TAG,
                    "Captured screenshot ${imgW}x${imgH} bytes=${bytes.size} elements=${overlayInfo.snapshot?.elements?.size ?: 0} ocr=$ocrCount"
                )
                CaptureResult(
                    ok = true,
                    jpegBytes = bytes,
                    imageWidth = imgW,
                    imageHeight = imgH,
                    ocrLines = ocrText,
                    ocrCount = ocrCount,
                    appName = overlayInfo.snapshot?.appName.orEmpty(),
                    elementCount = overlayInfo.snapshot?.elements?.size ?: 0
                )
            } finally {
                if (!rawBitmap.isRecycled) {
                    rawBitmap.recycle()
                }
            }
        }
    }

    private fun runOfflineOcr(bitmap: Bitmap): Pair<String, Int> {
        return runCatching {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(recognizer.process(image), 1_800L, TimeUnit.MILLISECONDS)
            val w = bitmap.width.coerceAtLeast(1)
            val h = bitmap.height.coerceAtLeast(1)
            val lines = ArrayList<String>(40)
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    if (lines.size >= 40) break
                    val clean = line.text.replace('\n', ' ').replace(Regex("""\s+"""), " ").trim()
                    if (clean.length < 2) continue
                    val box = line.boundingBox ?: continue
                    val cx = (box.centerX() * 1000f / w).toInt().coerceIn(0, 1000)
                    val cy = (box.centerY() * 1000f / h).toInt().coerceIn(0, 1000)
                    lines.add("\"${clean.take(70)}\" @ ($cx,$cy)")
                }
                if (lines.size >= 40) break
            }
            lines.joinToString("\n") to lines.size
        }.getOrElse { t ->
            Log.w(TAG, "Offline OCR failed: ${t.javaClass.simpleName}")
            "" to 0
        }
    }

    private fun drawSetOfMarkAndGrid(
        bitmap: Bitmap,
        elements: List<ScreenInspector.InspectedElement>,
        rawScreenW: Int,
        rawScreenH: Int
    ) {
        val canvas = Canvas(bitmap)
        val bmpW = bitmap.width.toFloat().coerceAtLeast(1f)
        val bmpH = bitmap.height.toFloat().coerceAtLeast(1f)
        val scaleX = bmpW / rawScreenW.coerceAtLeast(1).toFloat()
        val scaleY = bmpH / rawScreenH.coerceAtLeast(1).toFloat()

        // Subtle 0..1000 grid at 200, 400, 600, 800
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(55, 0, 229, 255)
            strokeWidth = 1.5f
            style = Paint.Style.STROKE
        }
        val gridTextBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 10, 14, 24)
            style = Paint.Style.FILL
        }
        val gridTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 0, 229, 255)
            textSize = (bmpW * 0.020f).coerceIn(16f, 24f)
            typeface = Typeface.MONOSPACE
        }

        for (t in intArrayOf(200, 400, 600, 800)) {
            val gx = t / 1000f * bmpW
            val gy = t / 1000f * bmpH
            canvas.drawLine(gx, 0f, gx, bmpH, gridPaint)
            canvas.drawLine(0f, gy, bmpW, gy, gridPaint)

            val label = t.toString()
            canvas.drawRect(gx + 2f, 4f, gx + 48f, 28f, gridTextBg)
            canvas.drawText(label, gx + 4f, 23f, gridTextPaint)

            canvas.drawRect(4f, gy - 20f, 50f, gy + 4f, gridTextBg)
            canvas.drawText(label, 6f, gy - 2f, gridTextPaint)
        }

        // Set-of-Mark boxes for interactive elements
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (bmpW * 0.0026f).coerceIn(2.2f, 4f)
        }
        val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = (bmpW * 0.021f).coerceIn(18f, 26f)
            typeface = Typeface.DEFAULT_BOLD
        }

        val interactive = elements.filter {
            it.isClickable || it.isEditable || it.isCheckable
        }.take(80)

        for (el in interactive) {
            val left = (el.bounds.left * scaleX).coerceIn(0f, bmpW - 2f)
            val top = (el.bounds.top * scaleY).coerceIn(0f, bmpH - 2f)
            val right = (el.bounds.right * scaleX).coerceIn(left + 2f, bmpW)
            val bottom = (el.bounds.bottom * scaleY).coerceIn(top + 2f, bmpH)
            if (right - left < 6f || bottom - top < 6f) continue

            val color = when {
                el.isEditable -> Color.argb(220, 76, 217, 100)   // Green for inputs
                el.isCheckable -> Color.argb(220, 255, 193, 7)   // Amber for toggles
                else -> Color.argb(215, 0, 229, 255)             // Cyan for buttons/links
            }
            boxPaint.color = color
            badgeBgPaint.color = color

            val rect = RectF(left, top, right, bottom)
            canvas.drawRoundRect(rect, 6f, 6f, boxPaint)

            val badgeText = el.index.toString()
            val textW = badgeTextPaint.measureText(badgeText)
            val padX = 6f
            val badgeW = textW + padX * 2f
            val badgeH = badgeTextPaint.textSize + 6f
            val bx = left.coerceAtMost((bmpW - badgeW).coerceAtLeast(0f))
            val by = if (top >= badgeH) top - badgeH else top
            canvas.drawRoundRect(RectF(bx, by, bx + badgeW, by + badgeH), 4f, 4f, badgeBgPaint)
            canvas.drawText(badgeText, bx + padX, by + badgeH - 5f, badgeTextPaint)
        }
    }
}
