package com.vision.assistant.tools

import android.content.Context
import com.google.gson.JsonObject
import com.vision.assistant.data.VisionConstants
import com.vision.assistant.data.VisionPreferences
import java.util.ArrayDeque
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Dispatches all 65+ tools with safety guards, 40-step budget, 3-repeat stuck check,
 * per-tool timeouts, active-Future cancellation, and a 50-entry in-memory audit log (never logging typed text or keys).
 */
class ToolDispatcher(
    context: Context,
    private val prefs: VisionPreferences,
    private val attachmentManager: AttachmentChatManager? = null,
    private val onVoiceSwitched: (String) -> Unit
) {

    data class AuditEntry(val timestampMs: Long, val tool: String, val ok: Boolean, val error: String = "")

    val screenInspector = ScreenInspector(context.applicationContext)
    private val directTools = DirectTools(context.applicationContext)
    private val extendedTools = ExtendedDeviceTools(context.applicationContext)
    private val photoTools = PhotoEditorTools(context.applicationContext)
    private val videoTools = VideoEditorTools(context.applicationContext)
    private val workspaceTools = CodeWorkspaceTools(context.applicationContext)
    private val githubTools = GitHubAgentTools(prefs, workspaceTools)
    private val smartTools = SmartBrainAndMcpTools(prefs)
    private val docVisionTools = DocAndVisionTools(context.applicationContext, prefs, photoTools)
    private val routineStore = com.vision.assistant.data.VisionRoutineStore(context.applicationContext)
    private val memoryStore = com.vision.assistant.data.VisionMemoryStore(context.applicationContext)
    private val contextManager = com.vision.assistant.data.ConversationContextManager(context.applicationContext)
    private val executor = Executors.newSingleThreadExecutor()

    private val cancelled = AtomicBoolean(false)
    private val activeFuture = AtomicReference<Future<*>?>(null)
    private var stepsUsed = 0
    private var lastActionSignature = ""
    private var repeatCount = 0
    @Volatile
    private var currentGoal = ""

    private val auditLog = ArrayDeque<AuditEntry>(MAX_AUDIT_ENTRIES)

    fun setActiveUserGoal(goal: String) {
        val cleaned = goal.trim()
        if (cleaned.isNotEmpty()) {
            currentGoal = cleaned.take(240)
        }
    }

    fun resetTaskState() {
        cancelled.set(false)
        activeFuture.getAndSet(null)?.cancel(true)
        stepsUsed = 0
        lastActionSignature = ""
        repeatCount = 0
    }

    fun cancel() {
        cancelled.set(true)
        activeFuture.getAndSet(null)?.cancel(true)
    }

    fun isPhoneTaskTool(name: String): Boolean {
        return name in setOf(
            "inspect_screen", "look_at_screen", "tap", "tap_xy", "swipe", "type_text", "scroll", "press_key", "wait",
            "scroll_and_tap", "watch_screen", "extract_screen_text",
            "open_app", "open_url", "open_play_store", "share_latest_media", "preview_web_project",
            "call_contact", "toggle_network_panel", "send_whatsapp", "send_sms",
            "open_camera", "add_calendar_event", "play_youtube_direct", "edit_photo", "create_collage",
            "edit_video", "photos_to_video", "run_routine"
        )
    }

    fun dispatch(name: String, args: JsonObject): JsonObject {
        if (cancelled.get()) {
            return recordAndReturn(name, fail("cancelled", "Stopped by user."))
        }

        if (name != "task_done" && stepsUsed >= MAX_STEPS) {
            return recordAndReturn(
                name,
                fail("step_limit", "Reached the $MAX_STEPS-step task budget. Tell the user where you stopped.")
            )
        }

        val actionSig = buildRepeatSignature(name, args)
        if (actionSig == lastActionSignature && name != "wait" && name != "inspect_screen" && name != "watch_screen" && name != "look_at_screen") {
            repeatCount++
            if (repeatCount >= 3) {
                return recordAndReturn(
                    name,
                    fail("stuck", "Repeated the same action 3 times. Try something else or ask the user.")
                )
            }
        } else {
            lastActionSignature = actionSig
            repeatCount = 1
        }

        if (name == "run_routine") {
            stepsUsed++
            return recordAndReturn(name, handleRunRoutine(args.str("name")))
        }

        if (name != "task_done") {
            stepsUsed++
        }

        val timeoutSec = timeoutForTool(name)
        val future = executor.submit(Callable { executeTool(name, args) })
        activeFuture.set(future)
        val result = try {
            future.get(timeoutSec, TimeUnit.SECONDS)
        } catch (_: CancellationException) {
            fail("cancelled", "Stopped by user.")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            fail("cancelled", "Stopped by user.")
        } catch (_: TimeoutException) {
            future.cancel(true)
            fail("timeout", "Tool '$name' timed out after $timeoutSec seconds.")
        } catch (t: Throwable) {
            fail("tool_error", t.message ?: "Tool execution failed.")
        } finally {
            activeFuture.compareAndSet(future, null)
        }

        return recordAndReturn(name, result)
    }

    private fun timeoutForTool(name: String): Long {
        return when (name) {
            "watch_screen", "scroll_and_tap", "github_create_repo", "github_push_file",
            "github_push_project", "github_check_status", "get_weather", "web_search_summary",
            "deep_think_plan", "mcp_list_tools", "mcp_call_tool", "sync_cloud_rules",
            "read_document_summary", "analyze_gallery_photo", "run_routine", "ask_attached_file" -> LONG_TOOL_TIMEOUT_SECONDS
            "tap", "tap_xy", "type_text", "swipe", "scroll", "press_key" -> SCREEN_ACTION_TIMEOUT_SECONDS
            else -> TOOL_TIMEOUT_SECONDS
        }
    }

    internal fun runRoutineByName(name: String): JsonObject = handleRunRoutine(name)

    fun getAuditSnapshot(): List<AuditEntry> = synchronized(auditLog) { auditLog.toList() }

    private fun executeTool(name: String, args: JsonObject): JsonObject {
        return when (name) {
            "inspect_screen" -> screenInspector.inspect()
            "tap" -> screenInspector.tap(
                number = args.int("number"),
                label = args.str("label"),
                mode = args.str("mode", "tap"),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "tap_xy" -> screenInspector.tapXY(
                x = args.int("x", -1),
                y = args.int("y", -1),
                mode = args.str("mode", "tap")
            )
            "swipe" -> screenInspector.swipeXY(
                x1 = args.int("x1", -1),
                y1 = args.int("y1", -1),
                x2 = args.int("x2", -1),
                y2 = args.int("y2", -1),
                durationMs = args.long("duration_ms", 320L)
            )
            "type_text" -> screenInspector.typeText(
                number = args.int("number"),
                label = args.str("label"),
                text = args.str("text"),
                submit = args.bool("submit", false),
                clearFirst = args.bool("clear_first", false)
            )
            "scroll" -> screenInspector.scroll(
                direction = args.str("direction", "down"),
                amount = args.str("amount", "step")
            )
            "press_key" -> screenInspector.pressKey(args.str("key"))
            "wait" -> screenInspector.waitAndInspect(args.long("ms", 800L))

            "open_app" -> directTools.openApp(args.str("app_name"))
            "open_url" -> directTools.openUrl(args.str("url"))
            "media_control" -> directTools.mediaControl(args.str("action"))
            "set_volume" -> directTools.setVolume(
                percent = if (args.has("percent") && !args.get("percent").isJsonNull) args.int("percent") else null,
                direction = if (args.has("direction") && !args.get("direction").isJsonNull) args.str("direction") else null
            )
            "set_flashlight" -> directTools.setFlashlight(args.bool("on", false))
            "set_alarm" -> directTools.setAlarm(
                hour = args.int("hour", -1),
                minute = args.int("minute", -1),
                label = args.str("label").ifBlank { null }
            )
            "set_timer" -> directTools.setTimer(
                seconds = args.int("seconds", -1),
                label = args.str("label").ifBlank { null }
            )
            "call_contact" -> directTools.callContact(
                name = args.str("name"),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "set_voice" -> handleSetVoice(args.str("name"))
            "battery_status" -> extendedTools.batteryStatus()
            "set_brightness" -> extendedTools.setBrightness(args.int("percent", 50))
            "set_dnd" -> extendedTools.setDnd(args.bool("on", true))
            "toggle_network_panel" -> extendedTools.toggleNetworkPanel(args.str("setting"))
            "send_whatsapp" -> extendedTools.sendWhatsapp(
                contactOrNumber = args.str("contact"),
                message = args.str("message"),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "send_sms" -> extendedTools.sendSms(
                contactOrNumber = args.str("contact"),
                message = args.str("message"),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "read_notifications" -> extendedTools.readNotifications(args.int("limit", 8))
            "open_camera" -> extendedTools.openCamera(args.str("mode", "photo"))
            "get_weather" -> extendedTools.getWeather(args.str("city", "New Delhi"))
            "web_search_summary" -> extendedTools.webSearchSummary(args.str("query"))
            "manage_note" -> extendedTools.manageNote(
                action = args.str("action"),
                title = args.str("title"),
                content = args.str("content")
            )
            "add_calendar_event" -> extendedTools.addCalendarEvent(
                title = args.str("title"),
                minutesFromNow = args.int("minutes_from_now", 60),
                description = args.str("description")
            )
            "play_youtube_direct" -> extendedTools.playYoutubeDirect(args.str("query"))
            "list_recent_media" -> photoTools.listRecentMedia(
                type = args.str("type", "photo"),
                limit = args.int("limit", 10)
            )
            "edit_photo" -> photoTools.editPhoto(
                photoIndex = args.int("photo_index", 1),
                nameQuery = args.str("name_query"),
                brightness = args.int("brightness", 0),
                contrast = args.int("contrast", 0),
                saturation = args.int("saturation", 100),
                warmth = args.int("warmth", 0),
                filter = args.str("filter", "none"),
                rotateDeg = args.int("rotate_deg", 0),
                flip = args.str("flip", "none"),
                aspectRatio = args.str("aspect_ratio", "original"),
                blurRadius = args.int("blur_radius", 0),
                vignette = args.bool("vignette", false),
                overlayText = args.str("overlay_text"),
                textColor = args.str("text_color", "white"),
                textPosition = args.str("text_position", "bottom"),
                borderPx = args.int("border_px", 0),
                borderColor = args.str("border_color", "white")
            )
            "create_collage" -> photoTools.createCollage(
                indicesCsv = args.str("indices"),
                count = args.int("count", 4),
                aspectRatio = args.str("aspect_ratio", "1:1"),
                spacingPx = args.int("spacing_px", 14),
                bgColor = args.str("bg_color", "black"),
                titleText = args.str("title_text")
            )
            "edit_video" -> videoTools.editVideo(
                indicesCsv = args.str("indices"),
                videoIndex = args.int("video_index", 1),
                nameQuery = args.str("name_query"),
                startSec = args.float("start_sec", 0f),
                endSec = args.float("end_sec", 0f),
                speed = args.float("speed", 1f),
                rotateDeg = args.int("rotate_deg", 0),
                aspectRatio = args.str("aspect_ratio", "original"),
                muteAudio = args.bool("mute_audio", false),
                musicQuery = args.str("music_query"),
                musicIndex = args.int("music_index", 0),
                overlayText = args.str("overlay_text")
            )
            "photos_to_video" -> videoTools.photosToVideo(
                indicesCsv = args.str("indices"),
                count = args.int("count", 4),
                secondsPerPhoto = args.float("seconds_per_photo", 3f),
                aspectRatio = args.str("aspect_ratio", "9:16"),
                musicQuery = args.str("music_query"),
                musicIndex = args.int("music_index", 0),
                overlayText = args.str("overlay_text")
            )
            "video_edit_status" -> videoTools.getEditStatus()
            "scroll_and_tap" -> screenInspector.scrollAndTap(
                query = args.str("query"),
                scrollAttempts = args.int("scroll_attempts", 4),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "watch_screen" -> screenInspector.watchScreen(
                timeoutSec = args.int("timeout_sec", 10),
                stopWhenTextContains = args.str("stop_when_text_contains")
            )
            "extract_screen_text" -> screenInspector.extractScreenText(
                maxChars = args.int("max_chars", 3500)
            )
            "open_play_store" -> extendedTools.openPlayStore(args.str("app_name"))
            "share_latest_media" -> extendedTools.shareLatestMedia(
                mediaType = args.str("media_type", "photo"),
                targetApp = args.str("target_app"),
                caption = args.str("caption")
            )
            "save_project_file" -> workspaceTools.saveProjectFile(
                project = args.str("project"),
                filePath = args.str("file_path"),
                content = args.str("content")
            )
            "read_project_file" -> workspaceTools.readProjectFile(
                project = args.str("project"),
                filePath = args.str("file_path")
            )
            "list_projects" -> workspaceTools.listProjects(args.str("project"))
            "preview_web_project" -> workspaceTools.previewWebProject(
                project = args.str("project"),
                entryFile = args.str("entry_file", "index.html")
            )
            "export_project_zip" -> workspaceTools.exportProjectZip(
                project = args.str("project"),
                share = args.bool("share", false)
            )
            "github_create_repo" -> githubTools.createRepo(
                name = args.str("name"),
                description = args.str("description"),
                isPrivate = args.bool("is_private", false),
                enablePages = args.bool("enable_pages", false),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "github_push_file" -> githubTools.pushFile(
                repo = args.str("repo"),
                filePath = args.str("file_path"),
                content = args.str("content"),
                commitMessage = args.str("commit_message", "Update via Vision"),
                branch = args.str("branch"),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "github_push_project" -> githubTools.pushProject(
                project = args.str("project"),
                repo = args.str("repo"),
                commitMessage = args.str("commit_message", "Deploy project via Vision"),
                branch = args.str("branch"),
                enablePages = args.bool("enable_pages", false),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "github_check_status" -> githubTools.checkStatus(args.str("repo"))
            "deep_think_plan" -> smartTools.deepThinkPlan(
                task = args.str("task"),
                contextText = args.str("context"),
                mode = args.str("mode", "pro")
            )
            "mcp_list_tools" -> smartTools.mcpListTools(args.str("server_url"))
            "mcp_call_tool" -> smartTools.mcpCallTool(
                toolName = args.str("tool_name"),
                argumentsJson = args.str("arguments_json", "{}"),
                serverUrlOverride = args.str("server_url")
            )
            "sync_cloud_rules" -> smartTools.syncCloudRules(args.str("url"))
            "manage_routine" -> handleManageRoutine(
                action = args.str("action"),
                name = args.str("name"),
                description = args.str("description"),
                stepsJson = args.str("steps_json")
            )
            "run_routine" -> handleRunRoutine(args.str("name"))
            "list_recent_docs" -> docVisionTools.listRecentDocs(args.int("limit", 12))
            "read_document_summary" -> docVisionTools.readDocumentSummary(
                docIndex = args.int("doc_index", 1),
                nameQuery = args.str("name_query"),
                question = args.str("question")
            )
            "analyze_gallery_photo" -> docVisionTools.analyzeGalleryPhoto(
                photoIndex = args.int("photo_index", 1),
                nameQuery = args.str("name_query"),
                question = args.str("question")
            )
            "list_memories" -> handleListMemories()
            "delete_memory" -> handleDeleteMemory(args.str("key_or_index"))
            "ask_attached_file" -> attachmentManager?.askAttachedFile(args.str("question"))
                ?: fail("no_attachment", "No file, photo, or video attached.")
            "remember_fact" -> {
                val key = args.str("key").trim()
                val value = args.str("value").trim()
                val category = args.str("category")
                if (key.isEmpty() || value.isEmpty()) {
                    fail("invalid_args", "Provide both key and value to remember.")
                } else {
                    val saved = memoryStore.saveMemory(key, value, category)
                    if (!saved) {
                        fail(
                            "sensitive_memory_blocked",
                            "Refused to store passwords, PINs, OTPs, CVVs, or card numbers in memory."
                        )
                    } else {
                        JsonObject().apply {
                            addProperty("ok", true)
                            addProperty("saved_key", key)
                            addProperty("saved_value", value)
                            if (category.isNotBlank()) addProperty("category", category)
                        }
                    }
                }
            }
            "task_done" -> {
                val summary = args.str("summary")
                currentGoal = ""
                contextManager.clearActiveTask()
                resetTaskState()
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("summary", summary)
                }
            }
            else -> fail("unknown_tool", "Unknown tool: $name")
        }
    }

    private fun handleManageRoutine(
        action: String,
        name: String,
        description: String,
        stepsJson: String
    ): JsonObject {
        return when (action.lowercase().trim()) {
            "create", "save", "add" -> {
                val res = routineStore.saveRoutineDetailed(name, description, stepsJson)
                if (res.ok) {
                    JsonObject().apply {
                        addProperty("ok", true)
                        addProperty("routine", name.trim().lowercase())
                        addProperty("steps_count", res.stepsCount)
                        addProperty("message", res.message)
                    }
                } else {
                    fail(res.error ?: "invalid_routine", res.message)
                }
            }
            "list" -> {
                val all = routineStore.listAll()
                val arr = com.google.gson.JsonArray()
                all.forEach { r ->
                    arr.add(JsonObject().apply {
                        addProperty("name", r.name)
                        addProperty("description", r.description)
                        addProperty("step_count", r.steps.size)
                        addProperty("built_in", r.builtIn)
                    })
                }
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("count", all.size)
                    add("routines", arr)
                }
            }
            "delete", "remove" -> {
                val removed = routineStore.deleteRoutine(name)
                if (removed) {
                    JsonObject().apply {
                        addProperty("ok", true)
                        addProperty("message", "Deleted custom routine '$name'.")
                    }
                } else {
                    fail("routine_not_found", "Custom routine '$name' not found.")
                }
            }
            else -> fail("invalid_action", "Use create, list, or delete.")
        }
    }

    private fun handleRunRoutine(name: String): JsonObject {
        val routine = routineStore.findRoutine(name)
            ?: return fail("routine_not_found", "Routine '$name' not found. Available: ${routineStore.listAll().joinToString(", ") { it.name }}")

        if (routine.steps.isEmpty()) {
            return fail("empty_routine", "Routine '${routine.name}' has no executable steps.")
        }

        val executed = ArrayList<Pair<String, JsonObject>>()
        for (step in routine.steps) {
            if (cancelled.get()) {
                executed.add(step.tool to fail("cancelled", "Routine cancelled by user."))
                break
            }
            if (step.tool == "run_routine" || step.tool == "manage_routine") {
                executed.add(step.tool to fail("invalid_routine_step", "Recursive routine step '${step.tool}' blocked."))
                break
            }
            val res = runCatching { dispatch(step.tool, step.args) }.getOrElse {
                fail("step_error", it.message ?: "Failed")
            }
            executed.add(step.tool to res)
            val stepOk = res.get("ok")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
            if (!stepOk) {
                break
            }
        }
        return evaluateRoutineSteps(routine.name, routine.description, routine.steps.size, executed)
    }

    private fun handleListMemories(): JsonObject {
        val all = memoryStore.getAllMemories()
        val arr = com.google.gson.JsonArray()
        all.forEachIndexed { idx, m ->
            arr.add(JsonObject().apply {
                addProperty("index", idx + 1)
                addProperty("category", m.category)
                addProperty("key", m.key)
                addProperty("value", m.value)
                addProperty("uses", m.useCount)
            })
        }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("count", all.size)
            add("memories", arr)
        }
    }

    private fun handleDeleteMemory(keyOrIndex: String): JsonObject {
        val removed = memoryStore.deleteMemory(keyOrIndex)
        return if (removed) {
            JsonObject().apply {
                addProperty("ok", true)
                addProperty("message", "Removed memory '$keyOrIndex'.")
            }
        } else {
            fail("memory_not_found", "No memory matched '$keyOrIndex'.")
        }
    }

    private fun handleSetVoice(rawName: String): JsonObject {
        val matched = VisionConstants.ALL_VOICES.firstOrNull {
            it.equals(rawName.trim(), ignoreCase = true)
        } ?: return fail(
            "invalid_voice",
            "Voice must be one of: ${VisionConstants.ALL_VOICES.joinToString(", ")}"
        )

        prefs.setVoice(matched)
        onVoiceSwitched(matched)
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("voice", matched)
            addProperty("message", "Voice switched to $matched.")
        }
    }

    private fun recordAndReturn(tool: String, result: JsonObject): JsonObject {
        val ok = result.get("ok")?.asBoolean ?: false
        val err = result.get("error")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        if (!ok) {
            android.util.Log.w(TAG, "Tool '$tool' failed: error=${err.ifEmpty { "unknown" }}")
        }
        synchronized(auditLog) {
            if (auditLog.size >= MAX_AUDIT_ENTRIES) {
                auditLog.removeFirst()
            }
            auditLog.addLast(AuditEntry(System.currentTimeMillis(), tool, ok, err))
        }
        if (tool != "task_done" && tool != "list_memories" && tool != "wait") {
            contextManager.updateActiveTask(
                goal = currentGoal,
                lastTool = tool,
                lastOk = ok,
                lastError = err,
                stepCount = stepsUsed
            )
        }
        return result
    }

    private fun buildRepeatSignature(name: String, args: JsonObject): String {
        // Never include typed text in any diagnostic or signature log.
        return when (name) {
            "type_text" -> "$name:${args.int("number")}:${args.str("label")}"
            else -> "$name:$args"
        }
    }

    private fun fail(error: String, hint: String): JsonObject {
        return JsonObject().apply {
            addProperty("ok", false)
            addProperty("error", error)
            addProperty("hint", hint)
        }
    }

    private fun JsonObject.str(key: String, default: String = ""): String {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else el.asString
    }

    private fun JsonObject.int(key: String, default: Int = 0): Int {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else runCatching { el.asInt }.getOrDefault(default)
    }

    private fun JsonObject.long(key: String, default: Long = 0L): Long {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else runCatching { el.asLong }.getOrDefault(default)
    }

    private fun JsonObject.float(key: String, default: Float = 0f): Float {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else runCatching { el.asString.toFloat() }.getOrElse {
            runCatching { el.asFloat }.getOrDefault(default)
        }
    }

    private fun JsonObject.bool(key: String, default: Boolean = false): Boolean {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else runCatching { el.asBoolean }.getOrDefault(default)
    }

    companion object {
        private const val TAG = "ToolDispatcher"
        private const val MAX_STEPS = 40
        private const val TOOL_TIMEOUT_SECONDS = 8L
        private const val SCREEN_ACTION_TIMEOUT_SECONDS = 16L
        private const val LONG_TOOL_TIMEOUT_SECONDS = 60L
        private const val MAX_AUDIT_ENTRIES = 50

        fun evaluateRoutineSteps(
            routineName: String,
            description: String,
            totalPlannedSteps: Int,
            executed: List<Pair<String, JsonObject>>
        ): JsonObject {
            val stepResults = com.google.gson.JsonArray()
            var completedCount = 0
            var failedCount = 0
            for ((tool, res) in executed) {
                val stepOk = res.get("ok")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
                if (stepOk) completedCount++ else failedCount++
                stepResults.add(JsonObject().apply {
                    addProperty("tool", tool)
                    addProperty("ok", stepOk)
                    add("output", res)
                })
            }
            val allSucceeded = failedCount == 0 && executed.size >= totalPlannedSteps && totalPlannedSteps > 0
            val status = when {
                allSucceeded -> "completed"
                completedCount > 0 -> "partial"
                else -> "failed"
            }
            return JsonObject().apply {
                addProperty("ok", allSucceeded)
                addProperty("status", status)
                addProperty("routine", routineName)
                addProperty("description", description)
                addProperty("total_steps", totalPlannedSteps)
                addProperty("completed_steps", completedCount)
                addProperty("failed_steps", failedCount)
                addProperty("steps_executed", executed.size)
                add("results", stepResults)
            }
        }
    }
}
