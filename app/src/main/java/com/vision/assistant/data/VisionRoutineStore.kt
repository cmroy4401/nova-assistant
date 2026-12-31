package com.vision.assistant.data

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Stores user-defined multi-step voice routines plus built-in Iron-Man presets
 * (Morning Briefing, Trading Mode, Sleep Mode).
 */
class VisionRoutineStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class RoutineStep(
        val tool: String,
        val args: JsonObject
    )

    data class RoutineDef(
        val name: String,
        val description: String,
        val steps: List<RoutineStep>,
        val builtIn: Boolean = false
    )

    fun saveRoutine(name: String, description: String, stepsJson: String): Boolean {
        val cleanName = name.trim().lowercase()
        if (cleanName.isEmpty()) return false
        val parsedSteps = parseStepsArray(stepsJson)
        if (parsedSteps.isEmpty() && description.isBlank()) return false

        val list = loadCustomRoutines().filterNot { it.name.equals(cleanName, ignoreCase = true) }.toMutableList()
        list.add(
            0,
            RoutineDef(
                name = cleanName,
                description = description.trim().ifEmpty { "Custom routine ($cleanName)" },
                steps = parsedSteps,
                builtIn = false
            )
        )
        persistCustom(list.take(MAX_ROUTINES))
        return true
    }

    fun deleteRoutine(name: String): Boolean {
        val clean = name.trim().lowercase()
        if (clean.isEmpty()) return false
        val list = loadCustomRoutines()
        val next = list.filterNot { it.name.equals(clean, ignoreCase = true) }
        if (next.size == list.size) return false
        persistCustom(next)
        return true
    }

    fun listAll(): List<RoutineDef> {
        val custom = loadCustomRoutines()
        val customNames = custom.map { it.name.lowercase() }.toSet()
        val builtins = builtInRoutines().filterNot { it.name.lowercase() in customNames }
        return custom + builtins
    }

    fun findRoutine(query: String): RoutineDef? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val all = listAll()
        return all.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: all.firstOrNull { q.contains(it.name, ignoreCase = true) || it.name.contains(q, ignoreCase = true) }
    }

    private fun loadCustomRoutines(): List<RoutineDef> {
        val raw = prefs.getString(KEY_ROUTINES, null) ?: return emptyList()
        return runCatching {
            val arr = JsonParser.parseString(raw).asJsonArray
            buildList {
                for (i in 0 until arr.size()) {
                    val obj = arr[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val name = obj.get("name")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    val desc = obj.get("description")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                    val stepsArr = obj.getAsJsonArray("steps")
                    val steps = if (stepsArr != null) parseStepsJsonArray(stepsArr) else emptyList()
                    if (name.isNotEmpty()) {
                        add(RoutineDef(name = name, description = desc, steps = steps, builtIn = false))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistCustom(list: List<RoutineDef>) {
        val arr = JsonArray()
        for (r in list) {
            arr.add(
                JsonObject().apply {
                    addProperty("name", r.name)
                    addProperty("description", r.description)
                    add("steps", JsonArray().apply {
                        for (s in r.steps) {
                            add(JsonObject().apply {
                                addProperty("tool", s.tool)
                                add("args", s.args)
                            })
                        }
                    })
                }
            )
        }
        prefs.edit().putString(KEY_ROUTINES, arr.toString()).apply()
    }

    private fun parseStepsArray(stepsJson: String): List<RoutineStep> {
        val cleaned = stepsJson.trim()
        if (cleaned.isEmpty()) return emptyList()
        return runCatching {
            val arr = JsonParser.parseString(cleaned).asJsonArray
            parseStepsJsonArray(arr)
        }.getOrDefault(emptyList())
    }

    private fun parseStepsJsonArray(arr: JsonArray): List<RoutineStep> {
        return buildList {
            for (i in 0 until minOf(arr.size(), 10)) {
                val obj = arr[i].takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val tool = obj.get("tool")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                val args = obj.get("args")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                if (tool.isNotEmpty()) {
                    add(RoutineStep(tool = tool, args = args))
                }
            }
        }
    }

    private fun builtInRoutines(): List<RoutineDef> = listOf(
        RoutineDef(
            name = "morning briefing",
            description = "Checks battery, weather, unread notifications, and saved notes.",
            steps = listOf(
                RoutineStep("battery_status", JsonObject()),
                RoutineStep("get_weather", JsonObject().apply { addProperty("city", "New Delhi") }),
                RoutineStep("read_notifications", JsonObject().apply { addProperty("limit", 5) }),
                RoutineStep("manage_note", JsonObject().apply { addProperty("action", "list") })
            ),
            builtIn = true
        ),
        RoutineDef(
            name = "trading mode",
            description = "Sets screen brightness to 80%, turns DND ON, and opens NSE market overview.",
            steps = listOf(
                RoutineStep("set_brightness", JsonObject().apply { addProperty("percent", 80) }),
                RoutineStep("set_dnd", JsonObject().apply { addProperty("on", true) }),
                RoutineStep("open_url", JsonObject().apply { addProperty("url", "https://www.nseindia.com") })
            ),
            builtIn = true
        ),
        RoutineDef(
            name = "sleep mode",
            description = "Turns DND ON, pauses media, lowers volume to 20%, and dims brightness to 15%.",
            steps = listOf(
                RoutineStep("set_dnd", JsonObject().apply { addProperty("on", true) }),
                RoutineStep("media_control", JsonObject().apply { addProperty("action", "pause") }),
                RoutineStep("set_volume", JsonObject().apply { addProperty("percent", 20) }),
                RoutineStep("set_brightness", JsonObject().apply { addProperty("percent", 15) })
            ),
            builtIn = true
        )
    )

    companion object {
        private const val PREFS_NAME = "vision_routines_store"
        private const val KEY_ROUTINES = "routines_json"
        private const val MAX_ROUTINES = 30
    }
}
