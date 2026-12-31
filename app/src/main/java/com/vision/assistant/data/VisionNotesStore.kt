package com.vision.assistant.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local persistent notes store for Vision's create/read/delete note tools.
 */
class VisionNotesStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class NoteItem(
        val title: String,
        val content: String,
        val updatedAt: Long
    )

    fun saveNote(title: String, content: String): NoteItem {
        val cleanTitle = title.trim().ifEmpty { "Note ${getAll().size + 1}" }
        val cleanContent = content.trim()
        val now = System.currentTimeMillis()
        val list = getAll().toMutableList()
        list.removeAll { it.title.equals(cleanTitle, ignoreCase = true) }
        val item = NoteItem(cleanTitle, cleanContent, now)
        list.add(0, item)
        persist(list.take(MAX_NOTES))
        return item
    }

    fun deleteNote(titleOrIndex: String): Boolean {
        val q = titleOrIndex.trim()
        if (q.isEmpty()) return false
        val list = getAll().toMutableList()
        val idx = q.toIntOrNull()?.let { it - 1 }
        val removed = if (idx != null && idx in list.indices) {
            list.removeAt(idx)
            true
        } else {
            list.removeAll { it.title.equals(q, ignoreCase = true) || it.title.contains(q, ignoreCase = true) }
        }
        if (removed) persist(list)
        return removed
    }

    fun getAll(): List<NoteItem> {
        val raw = prefs.getString(KEY_NOTES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val t = obj.optString("t").trim()
                    val c = obj.optString("c").trim()
                    if (t.isNotEmpty() || c.isNotEmpty()) {
                        add(NoteItem(t, c, obj.optLong("ts", 0L)))
                    }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun persist(notes: List<NoteItem>) {
        val arr = JSONArray()
        for (n in notes) {
            arr.put(
                JSONObject().apply {
                    put("t", n.title)
                    put("c", n.content)
                    put("ts", n.updatedAt)
                }
            )
        }
        prefs.edit().putString(KEY_NOTES, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "vision_notes_store"
        private const val KEY_NOTES = "notes_json"
        private const val MAX_NOTES = 100
    }
}
