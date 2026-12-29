package com.nova.assistant

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight in-memory diagnostic logger so the user can view & copy
 * exactly what worked and what failed inside the app (no heavy SDK needed).
 */
object NovaLogger {

    private const val MAX_LINES = 150
    private val lines = ArrayDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun log(tag: String, message: String) {
        val ts = timeFmt.format(Date())
        val entry = "[$ts][$tag] $message"
        if (lines.size >= MAX_LINES) lines.removeFirst()
        lines.addLast(entry)
    }

    @Synchronized
    fun getAll(): String {
        return if (lines.isEmpty()) "Abhi koi log nahi hai." else lines.joinToString("\n")
    }

    @Synchronized
    fun clear() {
        lines.clear()
    }
}
