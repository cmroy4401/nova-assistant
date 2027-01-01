package com.vision.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.vision.assistant.tools.BlockedApps
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent encrypted local memory store for Vision (up to 500 entries) with
 * category tagging, credential blocking, and query-relevance + frequency retrieval.
 */
class VisionMemoryStore(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        createEncryptedOrFallbackPrefs(appContext)
    }

    data class MemoryEntry(
        val key: String,
        val value: String,
        val timestamp: Long,
        val useCount: Int = 1,
        val lastUsed: Long = timestamp,
        val category: String = CATEGORY_FACT
    )

    fun saveMemory(key: String, value: String, category: String = ""): Boolean {
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        if (cleanKey.isEmpty() || cleanValue.isEmpty()) return false
        if (isSensitiveMemory(cleanKey, cleanValue)) return false

        val resolvedCategory = normalizeCategory(category).ifEmpty { inferCategory(cleanKey, cleanValue) }
        val now = System.currentTimeMillis()
        val entries = getAllMemories().toMutableList()
        val existingIdx = findExactOrConflictingIndex(entries, cleanKey, cleanValue, resolvedCategory)

        if (existingIdx >= 0) {
            val prev = entries.removeAt(existingIdx)
            entries.add(
                0,
                MemoryEntry(
                    key = cleanKey,
                    value = cleanValue,
                    timestamp = prev.timestamp,
                    useCount = prev.useCount + 1,
                    lastUsed = now,
                    category = resolvedCategory
                )
            )
        } else {
            if (entries.size >= MAX_ENTRIES) {
                val evictIdx = entries.indices.minWithOrNull(
                    compareBy<Int>({ entries[it].useCount }, { entries[it].lastUsed })
                )
                if (evictIdx != null) {
                    entries.removeAt(evictIdx)
                }
            }
            entries.add(0, MemoryEntry(cleanKey, cleanValue, now, useCount = 1, lastUsed = now, category = resolvedCategory))
        }

        persist(entries)
        return true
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
        migrateLegacyPlaintextIfPresent()
        val raw = prefs.getString(KEY_MEMORIES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val k = obj.optString("key").trim()
                    val v = obj.optString("value").trim()
                    if (k.isNotEmpty() && v.isNotEmpty() && !isSensitiveMemory(k, v)) {
                        val ts = obj.optLong("ts", 0L)
                        val cat = normalizeCategory(obj.optString("cat")).ifEmpty { inferCategory(k, v) }
                        add(
                            MemoryEntry(
                                key = k,
                                value = v,
                                timestamp = ts,
                                useCount = obj.optInt("uses", 1).coerceAtLeast(1),
                                lastUsed = obj.optLong("lastUsed", ts),
                                category = cat
                            )
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun formatForPrompt(queryHint: String = ""): String {
        val selected = selectRelevantMemories(getAllMemories(), queryHint, PROMPT_MEMORY_LIMIT)
        return formatEntriesForPrompt(selected)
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
        runCatching {
            appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
        }
    }

    private fun migrateLegacyPlaintextIfPresent() {
        val legacy = appContext.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        val rawLegacy = legacy.getString(KEY_MEMORIES, null)
        if (!rawLegacy.isNullOrBlank()) {
            if (prefs.getString(KEY_MEMORIES, null).isNullOrBlank()) {
                prefs.edit().putString(KEY_MEMORIES, rawLegacy).apply()
            }
            legacy.edit().remove(KEY_MEMORIES).apply()
        }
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
                    put("cat", e.category)
                }
            )
        }
        prefs.edit().putString(KEY_MEMORIES, arr.toString()).apply()
    }

    companion object {
        private const val LEGACY_PREFS_NAME = "vision_persistent_memory"
        private const val ENCRYPTED_PREFS_NAME = "vision_persistent_memory_enc"
        private const val KEY_MEMORIES = "memories_json"
        private const val MAX_ENTRIES = 500
        private const val PROMPT_MEMORY_LIMIT = 20
        private const val EMBEDDING_DIMS = 96

        const val CATEGORY_PREFERENCE = "preference"
        const val CATEGORY_INSTRUCTION = "instruction"
        const val CATEGORY_PROJECT = "project"
        const val CATEGORY_FACT = "fact"
        const val CATEGORY_ROUTINE = "routine"

        private val VALID_CATEGORIES = setOf(
            CATEGORY_PREFERENCE,
            CATEGORY_INSTRUCTION,
            CATEGORY_PROJECT,
            CATEGORY_FACT,
            CATEGORY_ROUTINE
        )

        private val KEY_BOILERPLATE_TOKENS = setOf(
            "favourite", "favorite", "preferred", "prefer", "user", "my", "custom", "rule", "app", "setting"
        )

        private val SECRET_KEY_HINTS = listOf(
            "password", "passcode", "pin", "cvv", "cvc", "otp",
            "secret", "api_key", "apikey", "private key", "bank account", "atm pin"
        )

        private fun createEncryptedOrFallbackPrefs(appContext: Context): SharedPreferences {
            return runCatching {
                val masterKey = MasterKey.Builder(appContext)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    appContext,
                    ENCRYPTED_PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            }.getOrElse {
                appContext.getSharedPreferences(ENCRYPTED_PREFS_NAME, Context.MODE_PRIVATE)
            }
        }

        fun normalizeCategory(raw: String): String {
            val cleaned = raw.trim().lowercase()
            return if (cleaned in VALID_CATEGORIES) cleaned else ""
        }

        fun inferCategory(key: String, value: String): String {
            val combined = "${key.lowercase()} ${value.lowercase()}"
            return when {
                combined.contains("rule") || combined.contains("always") || combined.contains("hamesha") ||
                    combined.contains("never") || combined.contains("kabhi mat") || combined.contains("instruction") ->
                    CATEGORY_INSTRUCTION
                combined.contains("routine") || combined.contains("morning") || combined.contains("trading mode") ||
                    combined.contains("sleep mode") ->
                    CATEGORY_ROUTINE
                combined.contains("project") || combined.contains("repo") || combined.contains("github") ||
                    combined.contains("website") || combined.contains("app build") ->
                    CATEGORY_PROJECT
                combined.contains("prefer") || combined.contains("pasand") || combined.contains("favorite") ||
                    combined.contains("favourite") || combined.contains("voice") || combined.contains("language") ->
                    CATEGORY_PREFERENCE
                else -> CATEGORY_FACT
            }
        }

        fun isSensitiveMemory(key: String, value: String): Boolean {
            val lowerKey = key.lowercase()
            if (SECRET_KEY_HINTS.any { lowerKey.contains(it) }) return true
            return BlockedApps.isSensitiveTextInput(
                isPasswordNode = false,
                nodeLabel = key,
                textToType = value
            )
        }

        fun extractTopicTokens(rawKey: String): Set<String> {
            return rawKey.lowercase()
                .split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 2 && it !in KEY_BOILERPLATE_TOKENS }
                .toSet()
        }

        fun findExactOrConflictingIndex(
            entries: List<MemoryEntry>,
            cleanKey: String,
            cleanValue: String,
            category: String
        ): Int {
            val exact = entries.indexOfFirst { it.key.equals(cleanKey, ignoreCase = true) }
            if (exact >= 0) return exact

            val newTokens = extractTopicTokens(cleanKey)
            if (newTokens.isEmpty()) return -1

            for (i in entries.indices) {
                val e = entries[i]
                if (e.category != category && category != CATEGORY_PREFERENCE) continue
                val existingTokens = extractTopicTokens(e.key)
                if (existingTokens.isEmpty()) continue
                val overlap = newTokens.intersect(existingTokens).size
                val union = newTokens.union(existingTokens).size
                val jaccard = overlap.toDouble() / union.toDouble()
                if (jaccard >= 0.65) {
                    return i
                }
                if (e.category == category && computeVectorSimilarity(cleanKey, e.key) >= 0.80 && overlap >= 1) {
                    return i
                }
                if (cleanValue.equals(e.value, ignoreCase = true) && overlap >= 1) {
                    return i
                }
            }
            return -1
        }

        fun mergeMemoryEntryList(
            existing: List<MemoryEntry>,
            key: String,
            value: String,
            category: String = "",
            nowMs: Long = System.currentTimeMillis()
        ): List<MemoryEntry> {
            val cleanKey = key.trim()
            val cleanValue = value.trim()
            if (cleanKey.isEmpty() || cleanValue.isEmpty() || isSensitiveMemory(cleanKey, cleanValue)) {
                return existing
            }
            val resolvedCategory = normalizeCategory(category).ifEmpty { inferCategory(cleanKey, cleanValue) }
            val next = existing.toMutableList()
            val idx = findExactOrConflictingIndex(next, cleanKey, cleanValue, resolvedCategory)
            if (idx >= 0) {
                val prev = next.removeAt(idx)
                next.add(
                    0,
                    MemoryEntry(
                        key = cleanKey,
                        value = cleanValue,
                        timestamp = prev.timestamp,
                        useCount = prev.useCount + 1,
                        lastUsed = nowMs,
                        category = resolvedCategory
                    )
                )
            } else {
                next.add(0, MemoryEntry(cleanKey, cleanValue, nowMs, useCount = 1, lastUsed = nowMs, category = resolvedCategory))
            }
            return next
        }

        fun computeVectorSimilarity(textA: String, textB: String): Double {
            val a = textA.lowercase().trim()
            val b = textB.lowercase().trim()
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val va = embedTextVector(a)
            val vb = embedTextVector(b)
            var dot = 0.0
            var normA = 0.0
            var normB = 0.0
            for (i in 0 until EMBEDDING_DIMS) {
                dot += va[i] * vb[i]
                normA += va[i] * va[i]
                normB += vb[i] * vb[i]
            }
            if (normA <= 0.0 || normB <= 0.0) return 0.0
            return dot / (kotlin.math.sqrt(normA) * kotlin.math.sqrt(normB))
        }

        private fun embedTextVector(text: String): DoubleArray {
            val vec = DoubleArray(EMBEDDING_DIMS)
            val tokens = text.split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
            for (tok in tokens) {
                val h = (tok.hashCode() and 0x7FFFFFFF) % EMBEDDING_DIMS
                vec[h] += 2.0
                if (tok.length >= 3) {
                    for (i in 0..tok.length - 3) {
                        val triHash = (tok.substring(i, i + 3).hashCode() and 0x7FFFFFFF) % EMBEDDING_DIMS
                        vec[triHash] += 1.0
                    }
                }
            }
            return vec
        }

        fun selectRelevantMemories(
            entries: List<MemoryEntry>,
            queryHint: String,
            limit: Int = PROMPT_MEMORY_LIMIT
        ): List<MemoryEntry> {
            if (entries.isEmpty() || limit <= 0) return emptyList()
            val queryTokens = queryHint.lowercase()
                .split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 3 }
                .distinct()

            return entries.sortedWith(
                compareByDescending<MemoryEntry> { entry ->
                    val hay = "${entry.key} ${entry.value} ${entry.category}".lowercase()
                    val overlapScore = queryTokens.count { token -> hay.contains(token) } * 45
                    val vectorScore = if (queryHint.isNotBlank()) {
                        (computeVectorSimilarity(queryHint, hay) * 120.0).toInt()
                    } else 0
                    val categoryBoost = when (entry.category) {
                        CATEGORY_INSTRUCTION -> 30
                        CATEGORY_PREFERENCE -> 20
                        CATEGORY_PROJECT -> 15
                        else -> 0
                    }
                    overlapScore + vectorScore + categoryBoost + entry.useCount.coerceAtMost(25)
                }.thenByDescending { it.lastUsed }
            ).take(limit)
        }

        fun formatEntriesForPrompt(entries: List<MemoryEntry>): String {
            if (entries.isEmpty()) return ""
            return buildString {
                appendLine("Saved user memory (retrieved by semantic relevance & priority):")
                for (entry in entries) {
                    appendLine("- [${entry.category}] ${entry.key}: ${entry.value}")
                }
            }.trim()
        }
    }
}
