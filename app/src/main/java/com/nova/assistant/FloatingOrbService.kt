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
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class FloatingOrbService : Service() {

    companion object {
        var currentBubbleText: String = ""
        var isListeningNow: Boolean = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var containerLayout: LinearLayout
    private lateinit var orbView: TextView
    private lateinit var statusBubble: TextView
    private lateinit var params: WindowManager.LayoutParams
    private val handler = Handler(Looper.getMainLooper())

    private val statusChecker = object : Runnable {
        override fun run() {
            updateOrbAndBubble()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        containerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        orbView = TextView(this).apply {
            text = "👑"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0D1030"))
            background = createOrbDrawable(isLocked = false, isListening = false)
            elevation = 16f
            layoutParams = LinearLayout.LayoutParams(145, 145)
        }

        // Video jaisa live status bubble
        statusBubble = TextView(this).apply {
            text = ""
            textSize = 13f
            setTextColor(Color.parseColor("#0D1030"))
            setPadding(24, 14, 24, 14)
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFFDF5"))
                cornerRadius = 36f
                setStroke(3, Color.parseColor("#F5C542"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(14, 0, 0, 0)
            }
        }

        containerLayout.addView(orbView)
        containerLayout.addView(statusBubble)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 280
        }

        setupDragAndTouch()
        windowManager.addView(containerLayout, params)
        handler.post(statusChecker)
    }

    private fun createOrbDrawable(isLocked: Boolean, isListening: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            when {
                isLocked -> {
                    setColor(Color.parseColor("#6E737B"))
                    setStroke(6, Color.parseColor("#B0B5BD"))
                }
                isListening -> {
                    setColor(Color.parseColor("#FFD700"))
                    setStroke(10, Color.parseColor("#FF5252"))
                }
                else -> {
                    setColor(Color.parseColor("#F5C542"))
                    setStroke(6, Color.parseColor("#FFF0A5"))
                }
            }
        }
    }

    private fun updateOrbAndBubble() {
        if (NovaAccessibilityService.isGreyLocked) {
            orbView.text = "🔒"
            orbView.background = createOrbDrawable(isLocked = true, isListening = false)
            statusBubble.visibility = View.GONE
            return
        }

        orbView.text = if (isListeningNow) "🎙️" else "👑"
        orbView.background = createOrbDrawable(isLocked = false, isListening = isListeningNow)

        if (currentBubbleText.isNotEmpty()) {
            statusBubble.text = currentBubbleText
            statusBubble.visibility = View.VISIBLE
        } else if (isListeningNow) {
            statusBubble.text = "Listening..."
            statusBubble.visibility = View.VISIBLE
        } else {
            statusBubble.visibility = View.GONE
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
                    windowManager.updateViewLayout(containerLayout, params)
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
        if (::containerLayout.isInitialized) {
            windowManager.removeView(containerLayout)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
