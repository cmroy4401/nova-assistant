package com.nova.assistant

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

class OrbWaveView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5B942")
        style = Paint.Style.FILL
    }

    private var phase = 0f
    private val barCount = 5

    private val animator = ValueAnimator.ofFloat(0f, (Math.PI * 2).toFloat()).apply {
        duration = 900L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val totalSlots = barCount * 2 - 1
        val barWidth = w / (totalSlots + 2f)
        val gap = barWidth
        val startX = (w - (barCount * barWidth + (barCount - 1) * gap)) / 2f
        val centerY = h / 2f
        val maxBarH = h * 0.62f
        val minBarH = h * 0.16f
        val radius = barWidth / 2f

        for (i in 0 until barCount) {
            val wave = (sin(phase + i * 0.9f) + 1f) / 2f
            val barH = minBarH + (maxBarH - minBarH) * wave
            val left = startX + i * (barWidth + gap)
            val top = centerY - barH / 2f
            canvas.drawRoundRect(left, top, left + barWidth, top + barH, radius, radius, paint)
        }
    }

    fun startWave() {
        visibility = VISIBLE
        if (!animator.isStarted) animator.start()
    }

    fun stopWave() {
        if (animator.isStarted) animator.cancel()
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
