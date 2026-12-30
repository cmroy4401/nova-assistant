package com.jarvis.assistant.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.ui.orb.OrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Lightweight draggable floating mini Nova Orb overlay.
 * Shows Nova's live state color over other apps and opens Nova on tap.
 */
class FloatingOrbService : Service() {

    private var windowManager: WindowManager? = null
    private var orbView: MiniOrbView? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (orbView == null) {
            setupOverlay()
        }
        return START_STICKY
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupOverlay() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val sizePx = (52 * density).toInt()

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (20 * density).toInt()
            y = (160 * density).toInt()
        }

        val view = MiniOrbView(this)
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    params.x = initialX + dx
                    params.y = initialY + dy
                    runCatching { wm.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val openIntent = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        runCatching { startActivity(openIntent) }
                    } else {
                        val screenH = resources.displayMetrics.heightPixels
                        if (event.rawY > screenH * 0.85f) {
                            getSharedPreferences("nova_floating_orb", Context.MODE_PRIVATE)
                                .edit().putBoolean("enabled", false).apply()
                            stopSelf()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        orbView = view
        runCatching { wm.addView(view, params) }

        val controller = JarvisController.getInstance(this)
        stateJob = serviceScope.launch {
            controller.orbState.collectLatest { state ->
                view.setOrbState(state)
            }
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        serviceScope.cancel()
        orbView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        orbView = null
        super.onDestroy()
    }

    private class MiniOrbView(context: Context) : View(context) {
        private var currentState: OrbState = OrbState.STANDBY
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        fun setOrbState(state: OrbState) {
            currentState = state
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) - 4f

            val accent = when (currentState) {
                OrbState.STANDBY -> Color.parseColor("#00E5FF")
                OrbState.LISTENING -> Color.parseColor("#00FF9C")
                OrbState.THINKING -> Color.parseColor("#FFD166")
                OrbState.SPEAKING -> Color.parseColor("#FF5CA8")
            }

            fillPaint.color = Color.argb(215, 10, 16, 26)
            canvas.drawCircle(cx, cy, r, fillPaint)

            ringPaint.color = accent
            ringPaint.strokeWidth = 5f
            canvas.drawCircle(cx, cy, r - 2f, ringPaint)

            ringPaint.color = Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent))
            ringPaint.strokeWidth = 2f
            canvas.drawCircle(cx, cy, r * 0.68f, ringPaint)

            textPaint.textSize = r * 0.85f
            textPaint.color = accent
            val yPos = cy - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText("N", cx, yPos, textPaint)
        }
    }

    companion object {
        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOrbService::class.java)
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingOrbService::class.java)
            runCatching { context.stopService(intent) }
        }
    }
}
