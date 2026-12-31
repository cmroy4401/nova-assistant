package com.vision.assistant.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight persistent local memory store for Vision with smart LRU + frequency eviction.
 * Keeps up to 50 entries. When full, the least-used and oldest unused entry is automatically
 * evicted to make room for frequently used facts/commands.
 */
class VisionMemoryStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class MemoryEntry(
        val key: String,
        val value: String,
        val timestamp: Long,
        val useCount: Int = 1,
        val lastUsed: Long = timestamp
    )

    fun saveMemory(key: String, value: String) {
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        if (cleanKey.isEmpty() || cleanValue.isEmpty()) return

        val now = System.currentTimeMillis()
        val entries = getAllMemories().toMutableList()
        val existingIdx = entries.indexOfFirst { it.key.equals(cleanKey, ignoreCase = true) }

        if (existingIdx >= 0) {
            val prev = entries.removeAt(existingIdx)
            entries.add(
                0,
                MemoryEntry(
                    key = cleanKey,
                    value = cleanValue,
                    timestamp = prev.timestamp,
                    useCount = prev.useCount + 1,
                    lastUsed = now
                )
            )
        } else {
            if (entries.size >= MAX_ENTRIES) {
                // Evict least-used entry; break ties by oldest lastUsed timestamp
                val evictIdx = entries.indices.minWithOrNull(
                    compareBy<Int>({ entries[it].useCount }, { entries[it].lastUsed })
                )
                if (evictIdx != null) {
                    entries.removeAt(evictIdx)
                }
            }
            entries.add(0, MemoryEntry(cleanKey, cleanValue, now, useCount = 1, lastUsed = now))
        }

        persist(entries)
    }

    fun markUsed(key: String) {
        val entries = getAllMemories().toMutableList()
        val idx = entries.indexOfFirst { it.key.equals(key.trim(), ignoreCase = true) }
        if (idx < 0) return
        val e = entries[idx]
        entries[idx] = e.copy(useCount = e.useCount + 1, lastUsed = System.currentTimeMillis())
        persist(entries)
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
                        val ts = obj.optLong("ts", 0L)
                        add(
                            MemoryEntry(
                                key = k,
                                value = v,
                                timestamp = ts,
                                useCount = obj.optInt("uses", 1).coerceAtLeast(1),
                                lastUsed = obj.optLong("lastUsed", ts)
                            )
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun formatForPrompt(): String {
        val memories = getAllMemories()
            .sortedWith(compareByDescending<MemoryEntry> { it.useCount }.thenByDescending { it.lastUsed })
        if (memories.isEmpty()) return ""
        return buildString {
            appendLine("Saved user memory:")
            for (entry in memories.take(20)) {
                appendLine("- ${entry.key}: ${entry.value}")
            }
        }.trim()
    }

    fun deleteMemory(keyOrIndex: String): Boolean {
        val q = keyOrIndex.trim()
        if (q.isEmpty()) return false
        val entries = getAllMemories().toMutableList()
        val idx = q.toIntOrNull()?.let { it - 1 }
        val removed = if (idx != null && idx in entries.indices) {
            entries.removeAt(idx)
            true
        } else {
            entries.removeAll { it.key.equals(q, ignoreCase = true) || it.key.contains(q, ignoreCase = true) }
        }
        if (removed) persist(entries)
        return removed
    }

    fun clear() {
        prefs.edit().remove(KEY_MEMORIES).apply()
    }

    private fun persist(entries: List<MemoryEntry>) {
        val arr = JSONArray()
        for (e in entries.take(MAX_ENTRIES)) {
            arr.put(
                JSONObject().apply {
                    put("key", e.key)
                    put("value", e.value)
                    put("ts", e.timestamp)
                    put("uses", e.useCount)
                    put("lastUsed", e.lastUsed)
                }
            )
        }
        prefs.edit().putString(KEY_MEMORIES, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "vision_persistent_memory"
        private const val KEY_MEMORIES = "memories_json"
        private const val MAX_ENTRIES = 500
    }
}
