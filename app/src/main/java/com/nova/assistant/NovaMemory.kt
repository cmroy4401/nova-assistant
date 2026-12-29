package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object NovaMemory {

    private const val PREFS_NAME = "nova_memory_prefs"
    private const val KEY_FACTS = "user_facts"
    private const val KEY_RECENT_TURNS = "recent_turns"

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        cachedFacts = try {
            val arr = JSONArray(prefs.getString(KEY_FACTS, "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.toMutableList()
        } catch (_: Exception) { mutableListOf() }

        cachedTurns = try {
            val arr = JSONArray(prefs.getString(KEY_RECENT_TURNS, "[]") ?: "[]")
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                obj.optString("role") to obj.optString("text")
            }.toMutableList()
        } catch (_: Exception) { mutableListOf() }
    }

    private var cachedFacts: MutableList<String> = mutableListOf()
    private var cachedTurns: MutableList<Pair<String, String>> = mutableListOf()

    fun addFact(context: Context, fact: String) {
        val clean = fact.trim()
        if (clean.isEmpty() || cachedFacts.contains(clean)) return
        cachedFacts.add(clean)
        if (cachedFacts.size > 20) cachedFacts.removeAt(0)
        val arr = JSONArray().apply { cachedFacts.forEach { put(it) } }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_FACTS, arr.toString()).apply()
    }

    fun recordTurn(context: Context, role: String, text: String) {
        val clean = text.trim().take(240)
        if (clean.isEmpty()) return
        cachedTurns.add(role to clean)
        if (cachedTurns.size > 10) cachedTurns.removeAt(0)
        val arr = JSONArray().apply {
            cachedTurns.forEach { (r, t) ->
                put(JSONObject().put("role", r).put("text", t))
            }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_RECENT_TURNS, arr.toString()).apply()
    }

    fun buildMemoryContext(): String {
        val sb = StringBuilder()
        if (cachedFacts.isNotEmpty()) {
            sb.append("Saved User Facts:\n")
            cachedFacts.forEach { sb.append("- $it\n") }
        }
        if (cachedTurns.isNotEmpty()) {
            sb.append("Recent Conversation:\n")
            cachedTurns.takeLast(6).forEach { (r, t) ->
                sb.append("$r: $t\n")
            }
        }
        return sb.toString().trim()
    }

    fun clearAll(context: Context) {
        cachedFacts.clear()
        cachedTurns.clear()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
