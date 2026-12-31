package com.vision.assistant.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Accessibility service backing ScreenInspector and screen-control tools on a dedicated HandlerThread.
 */
class VisionAccessibilityService : AccessibilityService() {

    private var handlerThread: HandlerThread? = null
    private var serviceHandler: Handler? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (handlerThread?.isAlive != true) {
            val thread = HandlerThread("VisionAccessibilityThread").apply { start() }
            handlerThread = thread
            serviceHandler = Handler(thread.looper)
        }
        connectedAtMs.set(System.currentTimeMillis())
        instance = this
        Log.i(TAG, "Accessibility service connected (hasActiveWindow=${hasActiveWindow()})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen state is inspected on demand via rootInActiveWindow.
    }

    override fun onInterrupt() {
        interruptCount.incrementAndGet()
        Log.w(TAG, "Accessibility service interrupted (count=${interruptCount.get()})")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        markDisconnected("unbind")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        markDisconnected("destroy")
    }

    private fun markDisconnected(reason: String) {
        if (instance === this) {
            instance = null
        }
        disconnectedAtMs.set(System.currentTimeMillis())
        handlerThread?.quitSafely()
        handlerThread = null
        serviceHandler = null
        Log.w(TAG, "Accessibility service disconnected ($reason)")
    }

    fun getInspectorHandler(): Handler? = serviceHandler

    fun hasActiveWindow(): Boolean {
        return runCatching {
            rootInActiveWindow != null || windows.isNotEmpty()
        }.getOrDefault(false)
    }

    data class ScreenshotBitmapResult(
        val bitmap: Bitmap?,
        val errorCode: Int? = null,
        val errorMessage: String = ""
    )

    /**
     * Captures a live ARGB_8888 software Bitmap with explicit error-code diagnostics.
     * Caller owns and must recycle any non-null [ScreenshotBitmapResult.bitmap].
     */
    fun takeScreenshotBitmapDetailed(
        maxWidth: Int = 1080,
        onResult: (ScreenshotBitmapResult) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            recordScreenshotFailure(-1, "Android 11+ (API 30) required for Accessibility screenshot.")
            onResult(ScreenshotBitmapResult(null, -1, "Android 11+ required for Accessibility screenshot."))
            return
        }
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val bmp = runCatching {
                            val hwBuffer = result.hardwareBuffer
                            val colorSpace = result.colorSpace
                            val raw = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                            hwBuffer.close()
                            if (raw == null) return@runCatching null
                            val soft = raw.copy(Bitmap.Config.ARGB_8888, true)
                            raw.recycle()
                            if (soft == null) return@runCatching null
                            if (soft.width > maxWidth && maxWidth > 0) {
                                val targetH = (soft.height.toFloat() * maxWidth / soft.width).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(soft, maxWidth, targetH, true).also {
                                    if (it !== soft) soft.recycle()
                                }
                            } else {
                                soft
                            }
                        }.getOrElse { t ->
                            Log.w(TAG, "Screenshot bitmap decode failed: ${t.javaClass.simpleName}")
                            null
                        }
                        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                            screenshotSuccessCount.incrementAndGet()
                            lastScreenshotErrorCode = null
                            lastScreenshotErrorMessage = ""
                            onResult(ScreenshotBitmapResult(bmp))
                        } else {
                            bmp?.recycle()
                            recordScreenshotFailure(-2, "Captured screenshot bitmap was empty or unreadable.")
                            onResult(ScreenshotBitmapResult(null, -2, "Captured screenshot bitmap was empty."))
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        val msg = mapScreenshotErrorCode(errorCode)
                        recordScreenshotFailure(errorCode, msg)
                        onResult(ScreenshotBitmapResult(null, errorCode, msg))
                    }
                }
            )
        } catch (t: Throwable) {
            val msg = "takeScreenshot threw ${t.javaClass.simpleName}"
            recordScreenshotFailure(-3, msg)
            onResult(ScreenshotBitmapResult(null, -3, msg))
        }
    }

    /**
     * Captures a live ARGB_8888 software Bitmap of the default display on Android 11+ (API 30+),
     * scaled to [maxWidth], and returns it via [onResult]. Caller should recycle the bitmap.
     */
    fun takeScreenshotBitmap(
        maxWidth: Int = 1080,
        onResult: (Bitmap?) -> Unit
    ) {
        takeScreenshotBitmapDetailed(maxWidth = maxWidth) { res ->
            onResult(res.bitmap)
        }
    }

    /**
     * Captures a live screenshot of the default display on Android 11+ (API 30+),
     * scales it down to [maxWidth], compresses it to JPEG, and returns the bytes via [onResult].
     */
    fun takeScreenshotJpeg(
        maxWidth: Int = 1080,
        quality: Int = 82,
        onResult: (ByteArray?) -> Unit
    ) {
        takeScreenshotBitmapDetailed(maxWidth = maxWidth) { res ->
            val bmp = res.bitmap
            if (bmp == null) {
                onResult(null)
                return@takeScreenshotBitmapDetailed
            }
            val bytes = runCatching {
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                baos.toByteArray()
            }.getOrNull()
            bmp.recycle()
            onResult(bytes)
        }
    }

    data class ServiceDiagnostics(
        val connected: Boolean,
        val settingEnabled: Boolean,
        val hasActiveWindow: Boolean,
        val connectedAtMs: Long,
        val disconnectedAtMs: Long,
        val interruptCount: Int,
        val screenshotSuccessCount: Int,
        val screenshotFailureCount: Int,
        val lastScreenshotErrorCode: Int?,
        val lastScreenshotErrorMessage: String
    ) {
        fun summary(): String {
            return "connected=$connected, settingEnabled=$settingEnabled, activeWindow=$hasActiveWindow, " +
                "screenshotsOk=$screenshotSuccessCount, screenshotsFail=$screenshotFailureCount" +
                if (lastScreenshotErrorMessage.isNotEmpty()) ", lastErr=$lastScreenshotErrorMessage" else ""
        }
    }

    companion object {
        private const val TAG = "VisionAccessibility"

        @Volatile
        var instance: VisionAccessibilityService? = null
            private set

        private val connectedAtMs = AtomicLong(0L)
        private val disconnectedAtMs = AtomicLong(0L)
        private val interruptCount = AtomicInteger(0)
        private val screenshotSuccessCount = AtomicInteger(0)
        private val screenshotFailureCount = AtomicInteger(0)

        @Volatile
        private var lastScreenshotErrorCode: Int? = null

        @Volatile
        private var lastScreenshotErrorMessage: String = ""

        private fun recordScreenshotFailure(code: Int, msg: String) {
            screenshotFailureCount.incrementAndGet()
            lastScreenshotErrorCode = code
            lastScreenshotErrorMessage = msg
            Log.w(TAG, "Screenshot capture failed (code=$code): $msg")
        }

        internal fun mapScreenshotErrorCode(errorCode: Int): String {
            return when (errorCode) {
                ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "Android internal screenshot error (code=$errorCode)"
                ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "No accessibility screenshot access (code=$errorCode)"
                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Screenshot rate limit hit; retry shortly (code=$errorCode)"
                ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "Invalid target display for screenshot (code=$errorCode)"
                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "Screen is protected by FLAG_SECURE / sensitive window (code=$errorCode)"
                else -> "Screenshot failed with Android errorCode=$errorCode"
            }
        }

        fun getDiagnostics(context: Context): ServiceDiagnostics {
            val svc = instance
            return ServiceDiagnostics(
                connected = svc != null,
                settingEnabled = isSettingEnabled(context),
                hasActiveWindow = svc?.hasActiveWindow() == true,
                connectedAtMs = connectedAtMs.get(),
                disconnectedAtMs = disconnectedAtMs.get(),
                interruptCount = interruptCount.get(),
                screenshotSuccessCount = screenshotSuccessCount.get(),
                screenshotFailureCount = screenshotFailureCount.get(),
                lastScreenshotErrorCode = lastScreenshotErrorCode,
                lastScreenshotErrorMessage = lastScreenshotErrorMessage
            )
        }

        fun isSettingEnabled(context: Context): Boolean {
            val expected = ComponentName(context, VisionAccessibilityService::class.java).flattenToString()
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }

        fun isEnabled(context: Context): Boolean {
            return instance != null || isSettingEnabled(context)
        }
    }
}
