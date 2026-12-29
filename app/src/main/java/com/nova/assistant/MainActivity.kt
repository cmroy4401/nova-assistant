package com.nova.assistant

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

// Abhi ye sirf test screen hai — Batch 3 me yahi asli app screen banegi
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0D1030"))
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "👑 Nova"
            textSize = 32f
            setTextColor(Color.parseColor("#F5C542"))
            gravity = Gravity.CENTER
        }

        val sub = TextView(this).apply {
            text = "App ban raha hai…\nAgla step: asli app screen aayegi 🎙️"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 0)
        }

        root.addView(title)
        root.addView(sub)
        setContentView(root)
    }
}
