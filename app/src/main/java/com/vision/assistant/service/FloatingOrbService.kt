package com.vision.assistant.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.vision.assistant.MainActivity
import com.vision.assistant.ui.orb.OrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draggable floating mini HUD Reactor Orb overlay.
 * Matches Vision's main multi-color rotating HUD Reactor Orb and reacts to audioLevel.
 */
class FloatingOrbService : Service() {

    private var windowManager: WindowManager? = null
    private var orbView: MiniOrbView? = null
    private var dismissView: DismissZoneView? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var audioJob: Job? = null
    private var animJob: Job? = null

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
        val sizePx = (64 * density).toInt()

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val dismissSizePx = (64 * density).toInt()
        val dismissParams = WindowManager.LayoutParams(
            dismissSizePx,
            dismissSizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (28 * density).toInt()
        }
        val dView = DismissZoneView(this).apply { visibility = View.GONE }
        dismissView = dView
        runCatching { wm.addView(dView, dismissParams) }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (160 * density).toInt()
        }

        val view = MiniOrbView(this)
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        fun isInDismissZone(rawX: Float, rawY: Float): Boolean {
            val metrics = resources.displayMetrics
            val screenW = metrics.widthPixels
            val screenH = metrics.heightPixels
            return rawY > screenH * 0.80f && abs(rawX - screenW / 2f) < (96f * density)
        }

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
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        moved = true
                        dView.visibility = View.VISIBLE
                    }
                    params.x = initialX + dx
                    params.y = initialY + dy
                    dView.setHighlighted(isInDismissZone(event.rawX, event.rawY))
                    runCatching { wm.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dView.visibility = View.GONE
                    dView.setHighlighted(false)
                    if (!moved && event.action == MotionEvent.ACTION_UP) {
                        val openIntent = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        runCatching { startActivity(openIntent) }
                    } else if (moved && isInDismissZone(event.rawX, event.rawY)) {
                        getSharedPreferences("vision_floating_orb", Context.MODE_PRIVATE)
                            .edit().putBoolean("enabled", false).apply()
                        VisionController.getInstance(this).stopActiveSessionOnly()
                        stopSelf()
                    }
                    true
                }
                else -> false
            }
        }

        orbView = view
        runCatching { wm.addView(view, params) }

        val controller = VisionController.getInstance(this)
        stateJob = serviceScope.launch {
            controller.orbState.collectLatest { state ->
                view.setOrbState(state)
            }
        }
        audioJob = serviceScope.launch {
            controller.audioLevel.collectLatest { level ->
                view.setAudioLevel(level)
            }
        }
        animJob = serviceScope.launch {
            var lastMs = System.currentTimeMillis()
            while (isActive) {
                val now = System.currentTimeMillis()
                val dt = ((now - lastMs).coerceIn(1L, 60L)) / 1000f
                lastMs = now
                view.advanceAnimation(dt)
                delay(33L) // ~30 fps smooth HUD rotation
            }
        }
    }

    override fun onDestroy() {
        stateJob?.cancel()
        audioJob?.cancel()
        animJob?.cancel()
        serviceScope.cancel()
        orbView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        dismissView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        orbView = null
        dismissView = null
        super.onDestroy()
    }

    private class DismissZoneView(context: Context) : View(context) {
        private var highlighted = false
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 5f
            color = Color.WHITE
        }

        fun setHighlighted(active: Boolean) {
            if (highlighted != active) {
                highlighted = active
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = (minOf(width, height) / 2f) * if (highlighted) 0.94f else 0.78f
            bgPaint.color = if (highlighted) Color.argb(235, 220, 48, 64) else Color.argb(190, 20, 24, 34)
            ringPaint.color = if (highlighted) Color.parseColor("#FF7A86") else Color.argb(180, 255, 255, 255)
            canvas.drawCircle(cx, cy, r, bgPaint)
            canvas.drawCircle(cx, cy, r, ringPaint)

            val arm = r * 0.34f
            canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, crossPaint)
            canvas.drawLine(cx - arm, cy + arm, cx + arm, cy - arm, crossPaint)
        }
    }

    private class MiniOrbView(context: Context) : View(context) {
        private var currentState: OrbState = OrbState.STANDBY
        private var audioLevel: Float = 0f
        private var smoothAudio: Float = 0f
        private var elapsed: Float = 0f

        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rect = RectF()

        private val palette = intArrayOf(
            Color.parseColor("#00E5FF"), // Cyan
            Color.parseColor("#00FF9C"), // Emerald
            Color.parseColor("#A3FF00"), // Lime
            Color.parseColor("#FFD166"), // Gold
            Color.parseColor("#FF5CA8")  // Pink
        )

        fun setOrbState(state: OrbState) {
            currentState = state
        }

        fun setAudioLevel(level: Float) {
            audioLevel = level.coerceIn(0f, 1f)
        }

        fun advanceAnimation(dt: Float) {
            elapsed += dt
            smoothAudio += (audioLevel - smoothAudio) * 0.25f
            invalidate()
        }

        private fun currentAccent(): Int {
            val speed = when (currentState) {
                OrbState.STANDBY -> 0.18f
                OrbState.LISTENING -> 0.45f
                OrbState.THINKING -> 0.70f
                OrbState.SPEAKING -> 0.55f
            }
            val pos = (elapsed * speed) % palette.size
            val idx0 = pos.toInt() % palette.size
            val idx1 = (idx0 + 1) % palette.size
            val f = pos - pos.toInt()
            val c0 = palette[idx0]
            val c1 = palette[idx1]
            val r = (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * f).toInt()
            val g = (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * f).toInt()
            val b = (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * f).toInt()
            return Color.rgb(r, g, b)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val maxR = (minOf(width, height) / 2f) - 4f

            // Grow slightly when user speaks or Vision is active
            val activeBoost = if (currentState != OrbState.STANDBY) 0.08f else 0f
            val baseR = maxR * (0.82f + activeBoost + smoothAudio * 0.14f)

            val accent = currentAccent()
            val rotOuter = elapsed * (if (currentState == OrbState.THINKING) 110f else 48f)
            val rotInner = -elapsed * (if (currentState == OrbState.SPEAKING) 95f else 60f)

            // Dark translucent backing
            fillPaint.color = Color.argb(205, 8, 13, 22)
            canvas.drawCircle(cx, cy, baseR, fillPaint)

            // Outer rotating 4 HUD arcs
            val rOuter = baseR * 0.92f
            rect.set(cx - rOuter, cy - rOuter, cx + rOuter, cy + rOuter)
            arcPaint.color = accent
            arcPaint.strokeWidth = maxR * 0.085f
            for (i in 0 until 4) {
                canvas.drawArc(rect, rotOuter + i * 90f + 12f, 56f, false, arcPaint)
            }

            // Inner counter-rotating ring + white highlight arcs
            val rInner = baseR * 0.62f
            rect.set(cx - rInner, cy - rInner, cx + rInner, cy + rInner)
            arcPaint.color = Color.argb(130, Color.red(accent), Color.green(accent), Color.blue(accent))
            arcPaint.strokeWidth = maxR * 0.04f
            canvas.drawCircle(cx, cy, rInner, arcPaint)

            arcPaint.color = Color.argb(220, 255, 255, 255)
            arcPaint.strokeWidth = maxR * 0.06f
            for (i in 0 until 3) {
                canvas.drawArc(rect, rotInner + i * 120f, 44f, false, arcPaint)
            }

            // 4 orbiting energy dots
            dotPaint.color = Color.WHITE
            val orbitR = baseR * 0.78f
            for (i in 0 until 4) {
                val rad = (rotOuter * 1.3f + i * 90f) * PI / 180.0
                val dx = cx + (cos(rad) * orbitR).toFloat()
                val dy = cy + (sin(rad) * orbitR).toFloat()
                canvas.drawCircle(dx, dy, maxR * 0.045f, dotPaint)
            }

            // Glowing center core
            val coreR = baseR * (0.28f + smoothAudio * 0.14f)
            fillPaint.color = accent
            canvas.drawCircle(cx, cy, coreR, fillPaint)
            fillPaint.color = Color.argb(215, 255, 255, 255)
            canvas.drawCircle(cx, cy, coreR * 0.55f, fillPaint)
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
