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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class FloatingOrbService : Service() {

    companion object {
        var currentBubbleText: String = ""
        var currentReplyText: String = ""
        var isListeningNow: Boolean = false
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
            currentBubbleText = ""
            currentReplyText = reply
            instance?.postUpdate()
            instance?.scheduleReplyAutoHide()
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var edgeGlowView: EdgeGlowView
    private lateinit var containerLayout: LinearLayout
    private lateinit var orbView: TextView
    private lateinit var statusBubble: TextView
    private lateinit var replyCard: LinearLayout
    private lateinit var replyTextView: TextView
    private lateinit var params: WindowManager.LayoutParams
    private val handler = Handler(Looper.getMainLooper())

    private val autoHideReplyRunnable = Runnable {
        currentReplyText = ""
        updateOrbAndBubble()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun postUpdate() {
        handler.post { updateOrbAndBubble() }
    }

    private fun scheduleReplyAutoHide() {
        handler.removeCallbacks(autoHideReplyRunnable)
        handler.postDelayed(autoHideReplyRunnable, 7000L)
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

        // 1. Fullscreen glowing edge border (non-touchable)
        edgeGlowView = EdgeGlowView(this).apply {
            visibility = View.GONE
        }
        val glowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(edgeGlowView, glowParams)

        // 2. Floating orb + live status bubble + reply card
        containerLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        orbView = TextView(this).apply {
            text = "N."
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F8FAFC"))
            background = createOrbDrawable(isLocked = false, isListening = false)
            elevation = dp(6).toFloat()
            val size = dp(52)
            layoutParams = LinearLayout.LayoutParams(size, size)
        }

        statusBubble = TextView(this).apply {
            text = ""
            textSize = 13f
            maxWidth = dp(240)
            setTextColor(Color.parseColor("#0D1030"))
            setPadding(dp(12), dp(7), dp(12), dp(7))
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFFDF5"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(2), Color.parseColor("#F5C542"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dp(8), 0, 0, 0)
            }
        }

        topRow.addView(orbView)
        topRow.addView(statusBubble)

        replyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFFFFF"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#E0E0E0"))
            }
            elevation = dp(6).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                dp(250),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, dp(8), 0, 0)
            }
        }

        replyTextView = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#1A1F4D"))
        }

        val openChatBtn = Button(this).apply {
            text = "Open chat"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.parseColor("#0D1030"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5C542"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36)
            ).apply {
                setMargins(0, dp(8), 0, 0)
            }
            setOnClickListener {
                currentReplyText = ""
                updateOrbAndBubble()
                openMainActivity()
            }
        }

        replyCard.addView(replyTextView)
        replyCard.addView(openChatBtn)

        containerLayout.addView(topRow)
        containerLayout.addView(replyCard)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(110)
        }

        setupDragAndTouch()
        windowManager.addView(containerLayout, params)
        updateOrbAndBubble()
    }

    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun createOrbDrawable(isLocked: Boolean, isListening: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            when {
                isLocked -> {
                    setColor(Color.parseColor("#334155"))
                    setStroke(dp(3), Color.parseColor("#94A3B8"))
                }
                isListening -> {
                    setColor(Color.parseColor("#1E1B4B"))
                    setStroke(dp(3), Color.parseColor("#22D3EE"))
                }
                else -> {
                    setColor(Color.parseColor("#111526"))
                    setStroke(dp(3), Color.parseColor("#6366F1"))
                }
            }
        }
    }

    private fun updateOrbAndBubble() {
        val locked = NovaAccessibilityService.isGreyLocked
        val activeTask = NovaAccessibilityService.isTaskRunning

        if (locked) {
            edgeGlowView.stopGlow()
            orbView.text = "🔒"
            orbView.background = createOrbDrawable(isLocked = true, isListening = false)
            statusBubble.visibility = View.GONE
            replyCard.visibility = View.GONE
            return
        }

        if (isListeningNow || activeTask) {
            edgeGlowView.startGlow()
        } else {
            edgeGlowView.stopGlow()
        }

        orbView.text = if (isListeningNow) "●" else "N."
        orbView.setTextColor(Color.parseColor(if (isListeningNow) "#22D3EE" else "#F8FAFC"))
        orbView.background = createOrbDrawable(isLocked = false, isListening = isListeningNow)

        when {
            currentBubbleText.isNotEmpty() -> {
                statusBubble.text = currentBubbleText
                statusBubble.visibility = View.VISIBLE
                replyCard.visibility = View.GONE
            }
            isListeningNow -> {
                statusBubble.text = "Listening..."
                statusBubble.visibility = View.VISIBLE
                replyCard.visibility = View.GONE
            }
            else -> {
                statusBubble.visibility = View.GONE
            }
        }

        if (currentReplyText.isNotEmpty() && !isListeningNow && !activeTask) {
            replyTextView.text = currentReplyText
            replyCard.visibility = View.VISIBLE
        } else if (isListeningNow || activeTask) {
            replyCard.visibility = View.GONE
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
                    if (params.y > screenHeight - dp(96)) {
                        Toast.makeText(this, "Nova band ho gaya", Toast.LENGTH_SHORT).show()
                        stopService(Intent(this, NovaForegroundService::class.java))
                        stopSelf()
                    } else if (Math.abs(event.rawX - initialTouchX) < 10 && Math.abs(event.rawY - initialTouchY) < 10) {
                        openMainActivity()
                    }
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        if (::edgeGlowView.isInitialized) {
            edgeGlowView.stopGlow()
            try {
                windowManager.removeView(edgeGlowView)
            } catch (_: Exception) {}
        }
        if (::containerLayout.isInitialized) {
            try {
                windowManager.removeView(containerLayout)
            } catch (_: Exception) {}
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
