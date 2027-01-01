package com.vision.assistant.data

import android.content.Context
import org.json.JSONObject

/**
 * Unifies recent conversation history, older-turn summaries, and active multi-step task
 * recovery across both Live Voice sessions and Text Chat turns.
 */
class ConversationContextManager(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class ActiveTaskSnapshot(
        val goal: String,
        val lastTool: String,
        val lastOk: Boolean,
        val lastError: String = "",
        val stepCount: Int = 0,
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    @Volatile
    private var cachedSnapshot: ActiveTaskSnapshot? = loadSnapshot()

    fun updateActiveTask(
        goal: String,
        lastTool: String,
        lastOk: Boolean,
        lastError: String = "",
        stepCount: Int = 0
    ) {
        val next = ActiveTaskSnapshot(
            goal = goal.trim().take(240),
            lastTool = lastTool.trim(),
            lastOk = lastOk,
            lastError = lastError.trim().take(180),
            stepCount = stepCount,
            updatedAtMs = System.currentTimeMillis()
        )
        cachedSnapshot = next
        saveSnapshot(next)
    }

    fun clearActiveTask() {
        cachedSnapshot = null
        prefs.edit().remove(KEY_TASK_SNAPSHOT).apply()
    }

    fun getActiveTask(nowMs: Long = System.currentTimeMillis()): ActiveTaskSnapshot? {
        val snap = cachedSnapshot ?: return null
        if (nowMs - snap.updatedAtMs > TASK_STALE_MS) return null
        return snap
    }

    fun buildSessionHistoryContext(
        chatHistoryStore: ChatHistoryStore,
        maxRecent: Int = DEFAULT_RECENT_VOICE_TURNS
    ): String {
        return formatRecentHistory(chatHistoryStore.getAll(), maxRecent = maxRecent)
    }

    fun buildRecoveryContext(isReconnect: Boolean, nowMs: Long = System.currentTimeMillis()): String {
        val snap = getActiveTask(nowMs) ?: return ""
        return formatRecoveryBlock(snap, isReconnect = isReconnect)
    }

    private fun loadSnapshot(): ActiveTaskSnapshot? {
        val raw = prefs.getString(KEY_TASK_SNAPSHOT, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val tool = obj.optString("tool").trim()
            if (tool.isEmpty()) return null
            ActiveTaskSnapshot(
                goal = obj.optString("goal").trim(),
                lastTool = tool,
                lastOk = obj.optBoolean("ok", true),
                lastError = obj.optString("err").trim(),
                stepCount = obj.optInt("steps", 0),
                updatedAtMs = obj.optLong("ts", 0L)
            )
        }.getOrNull()
    }

    private fun saveSnapshot(snap: ActiveTaskSnapshot) {
        val raw = JSONObject().apply {
            put("goal", snap.goal)
            put("tool", snap.lastTool)
            put("ok", snap.lastOk)
            put("err", snap.lastError)
            put("steps", snap.stepCount)
            put("ts", snap.updatedAtMs)
        }.toString()
        prefs.edit().putString(KEY_TASK_SNAPSHOT, raw).apply()
    }

    companion object {
        private const val PREFS_NAME = "vision_conversation_context"
        private const val KEY_TASK_SNAPSHOT = "active_task_snapshot"
        private const val TASK_STALE_MS = 10 * 60 * 1000L
        const val DEFAULT_RECENT_VOICE_TURNS = 10

        fun formatRecentHistory(
            messages: List<ChatHistoryStore.StoredMessage>,
            maxRecent: Int = DEFAULT_RECENT_VOICE_TURNS,
            maxCharsPerTurn: Int = 450
        ): String {
            val valid = messages.filter { it.text.isNotBlank() }
            if (valid.isEmpty()) return ""

            val olderCount = (valid.size - maxRecent).coerceAtLeast(0)
            val olderSummary = if (olderCount > 0) {
                valid.take(olderCount)
                    .takeLast(6)
                    .joinToString(" | ") { m ->
                        val who = if (m.isUser) "U" else "V"
                        "$who: ${m.text.replace('\n', ' ').trim().take(90)}"
                    }.take(550)
            } else ""

            val recent = valid.takeLast(maxRecent)
            return buildString {
                if (olderSummary.isNotEmpty()) {
                    appendLine("Earlier session summary ($olderCount older messages): $olderSummary")
                }
                appendLine("Recent conversation turns (latest last — continue seamlessly from here):")
                for (m in recent) {
                    val speaker = if (m.isUser) "User" else "Vision"
                    val clean = m.text.replace(Regex("\\s+"), " ").trim().take(maxCharsPerTurn)
                    appendLine("- $speaker: $clean")
                }
            }.trim()
        }

        fun formatRecoveryBlock(snapshot: ActiveTaskSnapshot?, isReconnect: Boolean): String {
            if (snapshot == null || snapshot.lastTool.isBlank()) return ""
            return buildString {
                if (isReconnect) {
                    appendLine("SESSION RECONNECTED MID-CONVERSATION:")
                    appendLine("- Do NOT greet from scratch or repeat actions already completed before reconnect.")
                } else {
                    appendLine("RECENT ACTIVE TASK CONTEXT:")
                }
                if (snapshot.goal.isNotBlank()) {
                    appendLine("- Last user request: ${snapshot.goal}")
                }
                appendLine(
                    "- Last executed tool: ${snapshot.lastTool} (steps_used=${snapshot.stepCount}, ok=${snapshot.lastOk}" +
                        (if (snapshot.lastError.isNotBlank()) ", error=${snapshot.lastError}" else "") + ")"
                )
            }.trim()
        }
    }
}
