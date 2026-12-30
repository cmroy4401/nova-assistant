package com.jarvis.assistant.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight persistent local memory store for Nova.
 * Remembers user preferences, facts, and recent task context across app restarts.
 */
class NovaMemoryStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class MemoryEntry(
        val key: String,
        val value: String,
        val timestamp: Long
    )

    fun saveMemory(key: String, value: String) {
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        if (cleanKey.isEmpty() || cleanValue.isEmpty()) return

        val entries = getAllMemories().toMutableList()
        entries.removeAll { it.key.equals(cleanKey, ignoreCase = true) }
        entries.add(0, MemoryEntry(cleanKey, cleanValue, System.currentTimeMillis()))

        val capped = entries.take(MAX_ENTRIES)
        val arr = JSONArray()
        for (e in capped) {
            arr.put(
                JSONObject().apply {
                    put("key", e.key)
                    put("value", e.value)
                    put("ts", e.timestamp)
                }
            )
        }
        prefs.edit().putString(KEY_MEMORIES, arr.toString()).apply()
    }

    fun getAllMemories(): List<MemoryEntry> {
        val raw = prefs.getString(KEY_MEMORIES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val k = obj.optString("key").trim()
                    val v = obj.optString("value").trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        add(MemoryEntry(k, v, obj.optLong("ts", 0L)))
                    }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun formatForPrompt(): String {
        val memories = getAllMemories()
        if (memories.isEmpty()) return ""
        return buildString {
            appendLine("Saved user memory:")
            for (entry in memories.take(20)) {
                appendLine("- ${entry.key}: ${entry.value}")
            }
        }.trim()
    }

    fun clear() {
        prefs.edit().remove(KEY_MEMORIES).apply()
    }

    companion object {
        private const val PREFS_NAME = "nova_persistent_memory"
        private const val KEY_MEMORIES = "memories_json"
        private const val MAX_ENTRIES = 50
    }
}
