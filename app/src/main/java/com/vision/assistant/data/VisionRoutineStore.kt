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

    data class RoutineSaveResult(
        val ok: Boolean,
        val error: String? = null,
        val message: String,
        val stepsCount: Int = 0
    )

    fun saveRoutine(name: String, description: String, stepsJson: String): Boolean {
        return saveRoutineDetailed(name, description, stepsJson).ok
    }

    fun saveRoutineDetailed(name: String, description: String, stepsJson: String): RoutineSaveResult {
        val cleanName = name.trim().lowercase()
        if (cleanName.isEmpty()) {
            return RoutineSaveResult(false, "invalid_routine_name", "Routine name cannot be empty.")
        }
        val (parsedSteps, errorMsg) = validateRoutineSteps(stepsJson)
        if (errorMsg != null) {
            return RoutineSaveResult(false, "invalid_routine_steps", errorMsg)
        }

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
        return RoutineSaveResult(
            ok = true,
            message = "Saved routine '$cleanName' with ${parsedSteps.size} step(s).",
            stepsCount = parsedSteps.size
        )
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
                    val steps = if (stepsArr != null) parseStepsJsonArrayStrict(stepsArr).first else emptyList()
                    if (name.isNotEmpty() && steps.isNotEmpty()) {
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
        const val MAX_ROUTINE_STEPS = 10

        fun validateRoutineSteps(stepsJson: String): Pair<List<RoutineStep>, String?> {
            val cleaned = stepsJson.trim()
            if (cleaned.isEmpty()) {
                return emptyList<RoutineStep>() to "Routine steps cannot be empty. Provide a JSON array of 1 to $MAX_ROUTINE_STEPS steps."
            }
            val arr = runCatching {
                val parsed = JsonParser.parseString(cleaned)
                if (!parsed.isJsonArray) null else parsed.asJsonArray
            }.getOrNull() ?: return emptyList<RoutineStep>() to "steps_json must be a valid JSON array."

            if (arr.size() > MAX_ROUTINE_STEPS) {
                return emptyList<RoutineStep>() to "Routine has ${arr.size()} steps; maximum allowed is $MAX_ROUTINE_STEPS steps."
            }
            return parseStepsJsonArrayStrict(arr)
        }

        private fun parseStepsJsonArrayStrict(arr: JsonArray): Pair<List<RoutineStep>, String?> {
            val steps = ArrayList<RoutineStep>()
            for (i in 0 until arr.size()) {
                val obj = arr[i].takeIf { it.isJsonObject }?.asJsonObject
                    ?: return emptyList<RoutineStep>() to "Step ${i + 1} must be a JSON object with 'tool' and optional 'args'."
                val tool = obj.get("tool")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                if (tool.isEmpty()) {
                    return emptyList<RoutineStep>() to "Step ${i + 1} is missing a valid 'tool' name."
                }
                if (tool == "run_routine" || tool == "manage_routine") {
                    return emptyList<RoutineStep>() to "Step ${i + 1} cannot invoke '$tool' inside a routine."
                }
                val argsEl = obj.get("args")
                if (argsEl != null && !argsEl.isJsonNull && !argsEl.isJsonObject) {
                    return emptyList<RoutineStep>() to "Step ${i + 1} 'args' must be a JSON object."
                }
                val args = argsEl?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()
                steps.add(RoutineStep(tool = tool, args = args))
            }
            if (steps.isEmpty()) {
                return emptyList<RoutineStep>() to "Routine must include at least 1 valid step."
            }
            return steps to null
        }
    }
}
