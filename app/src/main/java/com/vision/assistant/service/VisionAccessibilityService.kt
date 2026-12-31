package com.vision.assistant.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service backing ScreenInspector and screen-control tools on a dedicated HandlerThread.
 */
class VisionAccessibilityService : AccessibilityService() {

    private var handlerThread: HandlerThread? = null
    private var serviceHandler: Handler? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val thread = HandlerThread("VisionAccessibilityThread").apply { start() }
        handlerThread = thread
        serviceHandler = Handler(thread.looper)
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen state is inspected on demand via rootInActiveWindow.
    }

    override fun onInterrupt() {
        // Nothing ongoing to interrupt.
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        handlerThread?.quitSafely()
        handlerThread = null
        serviceHandler = null
    }

    fun getInspectorHandler(): Handler? = serviceHandler

    /**
     * Captures a live screenshot of the default display on Android 11+ (API 30+),
     * scales it down to [maxWidth], compresses it to JPEG, and returns the bytes via [onResult].
     */
    fun takeScreenshotJpeg(
        maxWidth: Int = 720,
        quality: Int = 60,
        onResult: (ByteArray?) -> Unit
    ) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val bytes = runCatching {
                            val hwBuffer = result.hardwareBuffer
                            val colorSpace = result.colorSpace
                            val raw = android.graphics.Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                            hwBuffer.close()
                            if (raw == null) return@runCatching null
                            val soft = raw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            raw.recycle()
                            val scaled = if (soft.width > maxWidth && maxWidth > 0) {
                                val targetH = (soft.height.toFloat() * maxWidth / soft.width).toInt().coerceAtLeast(1)
                                android.graphics.Bitmap.createScaledBitmap(soft, maxWidth, targetH, true).also {
                                    if (it !== soft) soft.recycle()
                                }
                            } else {
                                soft
                            }
                            val baos = java.io.ByteArrayOutputStream()
                            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, baos)
                            scaled.recycle()
                            baos.toByteArray()
                        }.getOrNull()
                        onResult(bytes)
                    }

                    override fun onFailure(errorCode: Int) {
                        onResult(null)
                    }
                }
            )
        } catch (_: Throwable) {
            onResult(null)
        }
    }

    companion object {
        @Volatile
        var instance: VisionAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(context, VisionAccessibilityService::class.java).flattenToString()
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
