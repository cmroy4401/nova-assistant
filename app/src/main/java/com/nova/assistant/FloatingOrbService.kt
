package com.nova.assistant

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast

class FloatingOrbService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var orbView: TextView
    private lateinit var params: WindowManager.LayoutParams
    private val handler = Handler(Looper.getMainLooper())

    private val statusChecker = object : Runnable {
        override fun run() {
            updateOrbAppearance()
            handler.postDelayed(this, 800)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        orbView = TextView(this).apply {
            text = "👑"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0D1030"))
            background = createOrbDrawable(isLocked = false)
            elevation = 16f
        }

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            150,
            150,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 50
            y = 300
        }

        setupDragAndTouch()
        windowManager.addView(orbView, params)
        handler.post(statusChecker)
    }

    private fun createOrbDrawable(isLocked: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (isLocked) {
                setColor(Color.parseColor("#6E737B"))
                setStroke(6, Color.parseColor("#B0B5BD"))
            } else {
                setColor(Color.parseColor("#F5C542"))
                setStroke(6, Color.parseColor("#FFF0A5"))
            }
        }
    }

    private fun updateOrbAppearance() {
        if (NovaAccessibilityService.isGreyLocked) {
            orbView.text = "🔒"
            orbView.background = createOrbDrawable(isLocked = true)
        } else {
            orbView.text = "👑"
            orbView.background = createOrbDrawable(isLocked = false)
        }
    }

    private fun setupDragAndTouch() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        orbView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(orbView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val screenHeight = resources.displayMetrics.heightPixels
                    if (params.y > screenHeight - 250) {
                        Toast.makeText(this, "Nova band ho gaya", Toast.LENGTH_SHORT).show()
                        stopService(Intent(this, NovaForegroundService::class.java))
                        stopSelf()
                    } else if (Math.abs(event.rawX - initialTouchX) < 10 && Math.abs(event.rawY - initialTouchY) < 10) {
                        val intent = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(intent)
                    }
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(statusChecker)
        if (::orbView.isInitialized) {
            windowManager.removeView(orbView)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
