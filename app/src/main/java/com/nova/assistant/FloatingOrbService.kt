package com.nova.assistant

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class FloatingOrbService : Service() {

    companion object {
        var currentBubbleText: String = ""
        var currentReplyText: String = ""
        var isListeningNow: Boolean = false
        var isSpeakingNow: Boolean = false
        private var instance: FloatingOrbService? = null

        fun notifyStateChanged() {
            instance?.postUpdate()
        }

        fun updateBubble(text: String) {
            currentBubbleText = text
            currentReplyText = ""
            instance?.postUpdate()
        }

        fun showReplyCard(reply: String) {
            val short = reply.replace("\n", " ").trim().take(60)
            currentBubbleText = if (short.isNotEmpty()) short else ""
            currentReplyText = ""
            instance?.postUpdate()
            instance?.scheduleBubbleAutoClear()
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var pillLayout: LinearLayout
    private lateinit var orbContainer: FrameLayout
    private lateinit var orbLabel: TextView
    private lateinit var orbWaveView: OrbWaveView
    private lateinit var statusText: TextView
    private lateinit var closeBtn: TextView
    private lateinit var params: WindowManager.LayoutParams
    private val handler = Handler(Looper.getMainLooper())

    private val autoClearRunnable = Runnable {
        currentBubbleText = ""
        currentReplyText = ""
        updateNotchPill()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun postUpdate() {
        handler.post { updateNotchPill() }
    }

    private fun scheduleBubbleAutoClear() {
        handler.removeCallbacks(autoClearRunnable)
        handler.postDelayed(autoClearRunnable, 3500L)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Sleek compact Top Notch Pill (Video 2 style)
        pillLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(5), dp(10), dp(5))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60D0B07"))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#3B311D"))
            }
        }

        val badgeSize = dp(34)
        orbContainer = FrameLayout(this).apply {
            background = createBadgeDrawable(isLocked = false, isActive = false)
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize)
        }

        orbLabel = TextView(this).apply {
            text = "N."
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F5B942"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        orbWaveView = OrbWaveView(this).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                dp(22),
                dp(20),
                Gravity.CENTER
            )
        }

        orbContainer.addView(orbLabel)
        orbContainer.addView(orbWaveView)

        statusText = TextView(this).apply {
            text = ""
            textSize = 12f
            maxWidth = dp(200)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#F8F3E6"))
            setPadding(dp(8), 0, dp(8), 0)
            visibility = View.GONE
        }

        closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#A89E88"))
            val size = dp(24)
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E1A12"))
            }
            visibility = View.GONE
            setOnClickListener {
                Toast.makeText(this@FloatingOrbService, "Nova band ho gaya", Toast.LENGTH_SHORT).show()
                stopService(Intent(this@FloatingOrbService, NovaForegroundService::class.java))
                stopSelf()
            }
        }

        pillLayout.addView(orbContainer)
        pillLayout.addView(statusText)
        pillLayout.addView(closeBtn)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(42)
        }

        setupDragAndTouch()
        windowManager.addView(pillLayout, params)
        updateNotchPill()
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun createBadgeDrawable(isLocked: Boolean, isActive: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            when {
                isLocked -> {
                    setColor(Color.parseColor("#2E2C28"))
                    setStroke(dp(2), Color.parseColor("#94A3B8"))
                }
                isActive -> {
                    setColor(Color.parseColor("#241C0C"))
                    setStroke(dp(2), Color.parseColor("#F5B942"))
                }
                else -> {
                    setColor(Color.parseColor("#17130C"))
                    setStroke(dp(2), Color.parseColor("#8A6A28"))
                }
            }
        }
    }

    private fun updateNotchPill() {
        val locked = NovaAccessibilityService.isGreyLocked
        val activeTask = NovaAccessibilityService.isTaskRunning
        val showWave = isListeningNow || isSpeakingNow

        if (locked) {
            orbWaveView.stopWave()
            orbLabel.visibility = View.VISIBLE
            orbLabel.text = "🔒"
            orbContainer.background = createBadgeDrawable(isLocked = true, isActive = false)
            statusText.text = "Locked"
            statusText.visibility = View.VISIBLE
            closeBtn.visibility = View.GONE
            return
        }

        orbContainer.background = createBadgeDrawable(isLocked = false, isActive = showWave || activeTask)
        if (showWave) {
            orbLabel.visibility = View.GONE
            orbWaveView.startWave()
        } else {
            orbWaveView.stopWave()
            orbLabel.visibility = View.VISIBLE
            orbLabel.text = "N."
        }

        val displayMsg = when {
            currentBubbleText.isNotEmpty() -> currentBubbleText
            isListeningNow -> "Listening... say a task"
            isSpeakingNow -> "Speaking..."
            activeTask -> "Working..."
            else -> ""
        }

        if (displayMsg.isNotEmpty()) {
            statusText.text = displayMsg
            statusText.visibility = View.VISIBLE
            closeBtn.visibility = View.VISIBLE
        } else {
            statusText.visibility = View.GONE
            closeBtn.visibility = View.GONE
        }
    }

    private fun setupDragAndTouch() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        orbContainer.setOnTouchListener { _, event ->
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
                    windowManager.updateViewLayout(pillLayout, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val screenHeight = resources.displayMetrics.heightPixels
                    if (params.y > screenHeight - dp(96)) {
                        Toast.makeText(this, "Nova band ho gaya", Toast.LENGTH_SHORT).show()
                        stopService(Intent(this, NovaForegroundService::class.java))
                        stopSelf()
                    } else if (Math.abs(event.rawX - initialTouchX) < 10 && Math.abs(event.rawY - initialTouchY) < 10) {
                        if (NovaForegroundService.isRunning) {
                            NovaForegroundService.triggerListenNow()
                        } else {
                            openMainActivity()
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        instance = null
        isSpeakingNow = false
        handler.removeCallbacksAndMessages(null)
        if (::orbWaveView.isInitialized) {
            orbWaveView.stopWave()
        }
        if (::pillLayout.isInitialized) {
            try {
                windowManager.removeView(pillLayout)
            } catch (_: Exception) {}
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
