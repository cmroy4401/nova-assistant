package com.vision.assistant.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local persistent chat history store for Vision (max 200 messages).
 * Survives app restarts so users can review or copy the full conversation for debugging.
 */
class ChatHistoryStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class StoredMessage(
        val isUser: Boolean,
        val text: String,
        val timestamp: Long
    )

    fun saveAll(messages: List<StoredMessage>) {
        val capped = messages.takeLast(MAX_MESSAGES)
        val arr = JSONArray()
        for (m in capped) {
            arr.put(
                JSONObject().apply {
                    put("u", m.isUser)
                    put("t", m.text)
                    put("ts", m.timestamp)
                }
            )
        }
        prefs.edit().putString(KEY_MESSAGES, arr.toString()).apply()
    }

    fun getAll(): List<StoredMessage> {
        val raw = prefs.getString(KEY_MESSAGES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("t").trim()
                    if (text.isNotEmpty()) {
                        add(
                            StoredMessage(
                                isUser = obj.optBoolean("u", false),
                                text = text,
                                timestamp = obj.optLong("ts", 0L)
                            )
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun formatForCopy(): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        return getAll().joinToString("\n") { m ->
            val who = if (m.isUser) "YOU" else "VISION"
            val time = if (m.timestamp > 0L) "[${fmt.format(Date(m.timestamp))}] " else ""
            "$time$who: ${m.text}"
        }
    }

    fun clear() {
        prefs.edit().remove(KEY_MESSAGES).apply()
    }

    companion object {
        private const val PREFS_NAME = "vision_chat_history"
        private const val KEY_MESSAGES = "chat_messages_json"
        private const val MAX_MESSAGES = 200
    }
}
