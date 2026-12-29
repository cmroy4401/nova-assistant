package com.nova.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator

class EdgeGlowView(context: Context) : View(context) {

    private val strokeWidthPx = 10f * context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }

    private val colors = intArrayOf(
        Color.parseColor("#FF2E93"),
        Color.parseColor("#FF9F1C"),
        Color.parseColor("#F5C542"),
        Color.parseColor("#00E5FF"),
        Color.parseColor("#7C4DFF"),
        Color.parseColor("#FF2E93")
    )

    private var shader: LinearGradient? = null
    private val matrix = Matrix()
    private var angle = 0f

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            angle = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), colors, null, Shader.TileMode.CLAMP)
            paint.shader = shader
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = shader ?: return
        matrix.setRotate(angle, width / 2f, height / 2f)
        s.setLocalMatrix(matrix)
        val half = strokeWidthPx / 2f
        val corner = 24f * resources.displayMetrics.density
        canvas.drawRoundRect(half, half, width - half, height - half, corner, corner, paint)
    }

    fun startGlow() {
        visibility = VISIBLE
        if (!animator.isStarted) animator.start()
    }

    fun stopGlow() {
        if (animator.isStarted) animator.cancel()
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
