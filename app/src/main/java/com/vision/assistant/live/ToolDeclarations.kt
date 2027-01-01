package com.vision.assistant.live

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Builds Gemini Live & REST functionDeclarations for all 65+ screen and direct phone-control tools.
 */
object ToolDeclarations {

    private val GROUP_CORE_SCREEN = setOf(
        "inspect_screen", "look_at_screen", "tap", "tap_xy", "swipe", "type_text",
        "scroll", "scroll_and_tap", "watch_screen", "extract_screen_text",
        "press_key", "wait", "open_app", "remember_fact", "task_done"
    )

    private val GROUP_PHONE_SYSTEM = setOf(
        "set_alarm", "set_timer", "call_contact", "set_volume", "set_flashlight",
        "open_play_store", "battery_status", "set_brightness", "set_dnd",
        "toggle_network_panel", "send_whatsapp", "send_sms", "read_notifications",
        "open_camera", "add_calendar_event", "set_voice"
    )

    private val GROUP_MEDIA_STUDIO = setOf(
        "media_control", "play_youtube_direct", "list_recent_media", "edit_photo",
        "create_collage", "edit_video", "photos_to_video", "video_edit_status",
        "share_latest_media"
    )

    private val GROUP_FILES_DOCS = setOf(
        "list_recent_docs", "read_document_summary", "analyze_gallery_photo",
        "ask_attached_file", "manage_note"
    )

    private val GROUP_CODING_GITHUB = setOf(
        "deep_think_plan", "save_project_file", "read_project_file", "list_projects",
        "preview_web_project", "export_project_zip", "github_create_repo",
        "github_push_file", "github_push_project", "github_check_status"
    )

    private val GROUP_WEB_SEARCH = setOf(
        "open_url", "web_search_summary", "get_weather"
    )

    private val GROUP_MEMORY_ROUTINE_MCP = setOf(
        "list_memories", "delete_memory", "manage_routine", "run_routine",
        "mcp_list_tools", "mcp_call_tool", "sync_cloud_rules"
    )

    private val ASYNC_CAPABLE_TOOLS = setOf(
        "inspect_screen", "look_at_screen", "tap", "swipe", "scroll_and_tap", "watch_screen",
        "open_app", "open_url", "deep_think_plan", "save_project_file", "github_create_repo",
        "github_push_file", "github_push_project", "github_check_status", "edit_photo",
        "create_collage", "edit_video", "photos_to_video", "run_routine", "mcp_call_tool",
        "web_search_summary", "read_document_summary", "analyze_gallery_photo", "ask_attached_file"
    )

    fun selectToolNamesForIntent(queryHint: String, hasAttachment: Boolean = false): Set<String>? {
        val q = queryHint.lowercase().trim()
        if (q.isEmpty() && !hasAttachment) return null

        val matched = LinkedHashSet<String>()
        var domainHits = 0

        if (hasAttachment || Regex("""\b(file|pdf|doc|document|note|notes|gallery|screenshot|attached|attach)\b""").containsMatchIn(q)) {
            matched.addAll(GROUP_FILES_DOCS)
            domainHits++
        }
        if (Regex("""\b(alarm|timer|call|phone|ring|volume|awaaz|torch|flashlight|flash|play store|install|battery|brightness|dnd|wifi|bluetooth|hotspot|whatsapp|sms|message|msg|notification|camera|calendar|voice|awaaz)\b""").containsMatchIn(q)) {
            matched.addAll(GROUP_PHONE_SYSTEM)
            domainHits++
        }
        if (Regex("""\b(song|music|play|pause|youtube|video|photo|pic|image|collage|edit|filter|trim|crop|reel|share|media|movies)\b""").containsMatchIn(q)) {
            matched.addAll(GROUP_MEDIA_STUDIO)
            domainHits++
        }
        if (Regex("""\b(code|coding|website|web|html|css|js|app|project|build|banao|github|repo|push|commit|zip|plan|think|architecture)\b""").containsMatchIn(q)) {
            matched.addAll(GROUP_CODING_GITHUB)
            domainHits++
        }
        if (Regex("""\b(search|google|weather|mausam|news|link|url|browser|chrome|website|site|kholo)\b""").containsMatchIn(q)) {
            matched.addAll(GROUP_WEB_SEARCH)
            domainHits++
        }
        if (Regex("""\b(memory|memories|yaad|bhool|forget|routine|habit|briefing|trading mode|sleep mode|mcp|cloud rules|gist)\b""").containsMatchIn(q)) {
            matched.addAll(GROUP_MEMORY_ROUTINE_MCP)
            domainHits++
        }

        if (domainHits == 0) return null
        matched.addAll(GROUP_CORE_SCREEN)
        return matched
    }

    fun buildFunctionDeclarationsForIntent(
        queryHint: String,
        hasAttachment: Boolean = false,
        nonBlockingAsync: Boolean = false
    ): JsonArray {
        val allowed = selectToolNamesForIntent(queryHint, hasAttachment)
        val raw = buildBaseDeclarations()
        val out = JsonArray()
        for (i in 0 until raw.size()) {
            val obj = raw[i].asJsonObject
            val toolName = obj.get("name")?.asString.orEmpty()
            if (allowed == null || toolName in allowed) {
                if (nonBlockingAsync && toolName in ASYNC_CAPABLE_TOOLS) {
                    obj.addProperty("behavior", "NON_BLOCKING")
                }
                out.add(obj)
            }
        }
        return out
    }

    fun buildFunctionDeclarations(nonBlockingAsync: Boolean = false): JsonArray {
        return buildFunctionDeclarationsForIntent("", hasAttachment = false, nonBlockingAsync = nonBlockingAsync)
    }

    private fun buildBaseDeclarations(): JsonArray {
        return JsonArray().apply {
            add(decl("inspect_screen", "Inspect up to 100 labeled interactive elements on the current screen, including normalized xy=(x,y) centers and viewId hints."))
            add(decl("look_at_screen", "Take a live HD Set-of-Mark visual screenshot (1080p, 0..1000 coordinate grid, numbered [index] element boxes, and offline Hindi/English OCR text with xy coordinates) so you can see icons, photos, sliders, and exact tap spots."))

            add(
                decl(
                    "tap",
                    "Tap or long-press an element from the latest inspect_screen list.",
                    props = mapOf(
                        "number" to prop("integer", "1-based element number from inspect_screen"),
                        "label" to prop("string", "Exact element label from inspect_screen"),
                        "mode" to prop("string", "tap or long_press", listOf("tap", "long_press")),
                        "user_confirmed" to prop("boolean", "True only after user confirms a risky action")
                    ),
                    required = listOf("number", "label")
                )
            )

            add(
                decl(
                    "tap_xy",
                    "Tap or long-press an exact visual point (x, y) seen in look_at_screen when an icon, button, or canvas item has no text label.",
                    props = mapOf(
                        "x" to prop("integer", "Horizontal position from 0 (left edge) to 1000 (right edge)"),
                        "y" to prop("integer", "Vertical position from 0 (top edge) to 1000 (bottom edge)"),
                        "mode" to prop("string", "tap or long_press", listOf("tap", "long_press"))
                    ),
                    required = listOf("x", "y")
                )
            )

            add(
                decl(
                    "swipe",
                    "Drag or swipe from (x1, y1) to (x2, y2) in normalized 0..1000 screen coordinates (useful for sliders, notifications, or photo/video editing).",
                    props = mapOf(
                        "x1" to prop("integer", "Start X (0..1000)"),
                        "y1" to prop("integer", "Start Y (0..1000)"),
                        "x2" to prop("integer", "End X (0..1000)"),
                        "y2" to prop("integer", "End Y (0..1000)"),
                        "duration_ms" to prop("integer", "Swipe duration in ms (100..1500, default 320)")
                    ),
                    required = listOf("x1", "y1", "x2", "y2")
                )
            )

            add(
                decl(
                    "type_text",
                    "Type text into an editable field from the latest inspect_screen list.",
                    props = mapOf(
                        "number" to prop("integer", "1-based element number"),
                        "label" to prop("string", "Exact element label"),
                        "text" to prop("string", "Text to type"),
                        "submit" to prop("boolean", "Whether to submit/enter after typing"),
                        "clear_first" to prop("boolean", "Whether to clear existing text first")
                    ),
                    required = listOf("number", "label", "text")
                )
            )

            add(
                decl(
                    "scroll",
                    "Scroll the current screen.",
                    props = mapOf(
                        "direction" to prop("string", "Scroll direction", listOf("down", "up", "left", "right")),
                        "amount" to prop("string", "step or page", listOf("step", "page"))
                    ),
                    required = listOf("direction")
                )
            )

            add(
                decl(
                    "press_key",
                    "Press a global navigation or IME key.",
                    props = mapOf(
                        "key" to prop("string", "Key name", listOf("back", "home", "recents", "notifications", "enter"))
                    ),
                    required = listOf("key")
                )
            )

            add(
                decl(
                    "wait",
                    "Wait briefly for a loading screen to settle and inspect it again.",
                    props = mapOf(
                        "ms" to prop("integer", "Milliseconds to wait (200..2500)")
                    ),
                    required = listOf("ms")
                )
            )

            add(
                decl(
                    "open_app",
                    "Launch an installed app by name.",
                    props = mapOf("app_name" to prop("string", "Display name of the app")),
                    required = listOf("app_name")
                )
            )

            add(
                decl(
                    "open_url",
                    "Open a web URL directly in the browser or target app.",
                    props = mapOf("url" to prop("string", "HTTP or HTTPS URL")),
                    required = listOf("url")
                )
            )

            add(
                decl(
                    "media_control",
                    "Control active media playback.",
                    props = mapOf(
                        "action" to prop(
                            "string",
                            "Media action",
                            listOf("play", "pause", "play_pause", "next", "previous", "stop")
                        )
                    ),
                    required = listOf("action")
                )
            )

            add(
                decl(
                    "set_volume",
                    "Set or adjust media volume.",
                    props = mapOf(
                        "percent" to prop("integer", "Target volume 0..100"),
                        "direction" to prop("string", "up, down, mute, or unmute")
                    )
                )
            )

            add(
                decl(
                    "set_flashlight",
                    "Turn the device flashlight on or off.",
                    props = mapOf("on" to prop("boolean", "True for on, false for off")),
                    required = listOf("on")
                )
            )

            add(
                decl(
                    "set_alarm",
                    "Set an alarm using the clock app.",
                    props = mapOf(
                        "hour" to prop("integer", "Hour 0..23"),
                        "minute" to prop("integer", "Minute 0..59"),
                        "label" to prop("string", "Optional alarm label")
                    ),
                    required = listOf("hour", "minute")
                )
            )

            add(
                decl(
                    "set_timer",
                    "Start a countdown timer.",
                    props = mapOf(
                        "seconds" to prop("integer", "Duration in seconds"),
                        "label" to prop("string", "Optional timer label")
                    ),
                    required = listOf("seconds")
                )
            )

            add(
                decl(
                    "call_contact",
                    "Call a contact by name or phone number.",
                    props = mapOf(
                        "name" to prop("string", "Contact name or phone number"),
                        "user_confirmed" to prop("boolean", "True after user confirms an uncalled contact")
                    ),
                    required = listOf("name")
                )
            )

            add(
                decl(
                    "set_voice",
                    "Switch Vision's voice to one of the 8 built-in voices.",
                    props = mapOf(
                        "name" to prop(
                            "string",
                            "Voice name",
                            listOf("Aoede", "Charon", "Kore", "Fenrir", "Puck", "Leda", "Orus", "Zephyr")
                        )
                    ),
                    required = listOf("name")
                )
            )

            add(decl("battery_status", "Check battery %, charging status, free storage GB, and free RAM MB."))

            add(
                decl(
                    "set_brightness",
                    "Set screen brightness percentage (1..100).",
                    props = mapOf("percent" to prop("integer", "Brightness percent 1..100")),
                    required = listOf("percent")
                )
            )

            add(
                decl(
                    "set_dnd",
                    "Turn Do Not Disturb / Silent mode on or off.",
                    props = mapOf("on" to prop("boolean", "True for DND on, false for off")),
                    required = listOf("on")
                )
            )

            add(
                decl(
                    "toggle_network_panel",
                    "Open quick Android settings panel for WiFi, Bluetooth, or Mobile Data so you can toggle it.",
                    props = mapOf("setting" to prop("string", "Network setting", listOf("wifi", "bluetooth", "mobile_data"))),
                    required = listOf("setting")
                )
            )

            add(
                decl(
                    "send_whatsapp",
                    "Prepare a WhatsApp message to a contact or phone number. Ask confirmation before passing user_confirmed=true.",
                    props = mapOf(
                        "contact" to prop("string", "Contact name or phone number"),
                        "message" to prop("string", "Message text"),
                        "user_confirmed" to prop("boolean", "True only after user confirms sending")
                    ),
                    required = listOf("contact", "message")
                )
            )

            add(
                decl(
                    "send_sms",
                    "Send an SMS text message to a contact or phone number. Ask confirmation before passing user_confirmed=true.",
                    props = mapOf(
                        "contact" to prop("string", "Contact name or phone number"),
                        "message" to prop("string", "SMS text"),
                        "user_confirmed" to prop("boolean", "True only after user confirms sending")
                    ),
                    required = listOf("contact", "message")
                )
            )

            add(
                decl(
                    "read_notifications",
                    "Read recent incoming phone notifications (WhatsApp, Gmail, SMS, etc.).",
                    props = mapOf("limit" to prop("integer", "Number of notifications 1..15"))
                )
            )

            add(
                decl(
                    "open_camera",
                    "Open the device camera in photo or video mode.",
                    props = mapOf("mode" to prop("string", "photo or video", listOf("photo", "video")))
                )
            )

            add(
                decl(
                    "get_weather",
                    "Get live current weather, rain chance, and min/max temperature for a city.",
                    props = mapOf("city" to prop("string", "City name (e.g. Delhi, Mumbai)"))
                )
            )

            add(
                decl(
                    "web_search_summary",
                    "Search the web/Wikipedia and return a concise factual summary immediately without opening a browser.",
                    props = mapOf("query" to prop("string", "Search query")) ,
                    required = listOf("query")
                )
            )

            add(
                decl(
                    "manage_note",
                    "Create, list, or delete persistent voice notes.",
                    props = mapOf(
                        "action" to prop("string", "create, list, or delete", listOf("create", "list", "delete")),
                        "title" to prop("string", "Note title"),
                        "content" to prop("string", "Note body text")
                    ),
                    required = listOf("action")
                )
            )

            add(
                decl(
                    "add_calendar_event",
                    "Create a calendar event or reminder.",
                    props = mapOf(
                        "title" to prop("string", "Event title"),
                        "minutes_from_now" to prop("integer", "Minutes from now to schedule (default 60)"),
                        "description" to prop("string", "Optional details")
                    ),
                    required = listOf("title")
                )
            )

            add(
                decl(
                    "play_youtube_direct",
                    "Search and open a video or song directly in the YouTube app.",
                    props = mapOf("query" to prop("string", "Video or song search query")),
                    required = listOf("query")
                )
            )

            add(
                decl(
                    "list_recent_media",
                    "List recent photos, videos, or music files in the phone Gallery with 1-based index numbers.",
                    props = mapOf(
                        "type" to prop("string", "photo, video, or audio", listOf("photo", "video", "audio")),
                        "limit" to prop("integer", "How many items to return (1..20)")
                    )
                )
            )

            add(
                decl(
                    "edit_photo",
                    "Full on-device photo editor: adjust brightness/contrast/saturation/warmth, apply filters (bw, vintage, warm, cool, vivid, cinema), crop aspect_ratio, rotate/flip, blur, vignette, border, and overlay text, saving to Gallery (Pictures/Vision).",
                    props = mapOf(
                        "photo_index" to prop("integer", "1-based index from list_recent_media (default 1 = latest photo)"),
                        "name_query" to prop("string", "Optional partial filename"),
                        "brightness" to prop("integer", "-100..100 (default 0)"),
                        "contrast" to prop("integer", "-100..100 (default 0)"),
                        "saturation" to prop("integer", "0..200 (default 100)"),
                        "warmth" to prop("integer", "-100..100 (default 0)"),
                        "filter" to prop("string", "Filter preset", listOf("none", "bw", "vintage", "warm", "cool", "vivid", "cinema")),
                        "rotate_deg" to prop("integer", "0, 90, 180, or 270"),
                        "flip" to prop("string", "none, horizontal, or vertical", listOf("none", "horizontal", "vertical")),
                        "aspect_ratio" to prop("string", "Crop ratio", listOf("original", "1:1", "4:5", "9:16", "16:9")),
                        "blur_radius" to prop("integer", "Blur strength 0..25"),
                        "vignette" to prop("boolean", "Add dark edge vignette"),
                        "overlay_text" to prop("string", "Optional text to draw on the photo"),
                        "text_color" to prop("string", "white, black, gold, cyan, red"),
                        "text_position" to prop("string", "top, center, or bottom", listOf("top", "center", "bottom")),
                        "border_px" to prop("integer", "Optional border thickness 0..80"),
                        "border_color" to prop("string", "white, black, gold, dark")
                    )
                )
            )

            add(
                decl(
                    "create_collage",
                    "Create a grid collage of 2 to 6 Gallery photos and save directly to Gallery (Pictures/Vision).",
                    props = mapOf(
                        "indices" to prop("string", "Comma-separated photo indices (e.g. '1,2,3,4'). Leave blank to use latest photos."),
                        "count" to prop("integer", "Number of latest photos 2..6 (default 4)"),
                        "aspect_ratio" to prop("string", "1:1, 4:5, 9:16, or 16:9", listOf("1:1", "4:5", "9:16", "16:9")),
                        "spacing_px" to prop("integer", "Gap between photos 0..48 (default 14)"),
                        "bg_color" to prop("string", "black, white, dark, gold, cyan"),
                        "title_text" to prop("string", "Optional header text on collage")
                    )
                )
            )

            add(
                decl(
                    "edit_video",
                    "Full on-device Media3 video editor: trim (start_sec..end_sec), merge multiple clips (indices), speed (0.25..4.0), rotate, crop aspect_ratio (9:16 Reel, 16:9, 1:1, 4:5), mute_audio, mix background music, and overlay_text, exporting MP4 to Gallery (Movies/Vision).",
                    props = mapOf(
                        "indices" to prop("string", "Comma-separated video indices to merge (e.g. '1,2')"),
                        "video_index" to prop("integer", "1-based video index (default 1 = latest video)"),
                        "name_query" to prop("string", "Optional partial video filename"),
                        "start_sec" to prop("integer", "Trim start in seconds (default 0)"),
                        "end_sec" to prop("integer", "Trim end in seconds (0 = full end)"),
                        "speed" to prop("string", "Playback speed e.g. '0.5', '1.0', '1.5', '2.0'"),
                        "rotate_deg" to prop("integer", "0, 90, 180, or 270"),
                        "aspect_ratio" to prop("string", "original, 9:16, 16:9, 1:1, 4:5", listOf("original", "9:16", "16:9", "1:1", "4:5")),
                        "mute_audio" to prop("boolean", "True to remove original audio"),
                        "music_query" to prop("string", "Optional song/audio name to mix as background music"),
                        "music_index" to prop("integer", "Optional 1-based audio index from list_recent_media('audio')"),
                        "overlay_text" to prop("string", "Optional text watermark/title on video")
                    )
                )
            )

            add(
                decl(
                    "photos_to_video",
                    "Create an MP4 slideshow/Reel video from 1..10 Gallery photos with optional background music and text overlay, saved to Movies/Vision.",
                    props = mapOf(
                        "indices" to prop("string", "Comma-separated photo indices (e.g. '1,2,3')"),
                        "count" to prop("integer", "Number of latest photos 1..10 (default 4)"),
                        "seconds_per_photo" to prop("integer", "Seconds per photo 1..10 (default 3)"),
                        "aspect_ratio" to prop("string", "9:16, 16:9, 1:1, 4:5", listOf("9:16", "16:9", "1:1", "4:5")),
                        "music_query" to prop("string", "Optional background song name"),
                        "music_index" to prop("integer", "Optional 1-based audio index"),
                        "overlay_text" to prop("string", "Optional title text")
                    )
                )
            )

            add(decl("video_edit_status", "Check status (exporting, done, error) and saved Gallery URI of the latest edit_video or photos_to_video export."))

            add(
                decl(
                    "scroll_and_tap",
                    "Find an item on screen by partial text/label, scroll down automatically if not visible yet, and tap it once found.",
                    props = mapOf(
                        "query" to prop("string", "Visible text or button label to find and tap"),
                        "scroll_attempts" to prop("integer", "Max scroll-down steps 0..8 (default 4)"),
                        "user_confirmed" to prop("boolean", "True only if user explicitly confirmed risky tap like Install/Download/Send")
                    ),
                    required = listOf("query")
                )
            )

            add(
                decl(
                    "watch_screen",
                    "Wait and watch the screen until loading finishes or target text appears (ideal for ChatGPT/Lovable replies, downloads, or page loads).",
                    props = mapOf(
                        "timeout_sec" to prop("integer", "Max seconds to watch 2..22 (default 10)"),
                        "stop_when_text_contains" to prop("string", "Optional text to stop watching as soon as it appears on screen")
                    )
                )
            )

            add(
                decl(
                    "extract_screen_text",
                    "Read all visible text from the active screen in reading order (useful for long ChatGPT replies, articles, movie lists, or errors).",
                    props = mapOf(
                        "max_chars" to prop("integer", "Max characters to return 500..6000 (default 3500)")
                    )
                )
            )

            add(
                decl(
                    "open_play_store",
                    "Open Google Play Store directly on search results for an app.",
                    props = mapOf("app_name" to prop("string", "App name to search in Play Store")),
                    required = listOf("app_name")
                )
            )

            add(
                decl(
                    "share_latest_media",
                    "Share the latest photo/collage, edited video, or exported project ZIP to WhatsApp, Gmail, Telegram, or Android share sheet.",
                    props = mapOf(
                        "media_type" to prop("string", "photo, video, or project_zip", listOf("photo", "video", "project_zip")),
                        "target_app" to prop("string", "Optional target app: whatsapp, gmail, telegram, or empty for chooser"),
                        "caption" to prop("string", "Optional message caption")
                    )
                )
            )

            add(
                decl(
                    "save_project_file",
                    "Write or update a code/website file (HTML, CSS, JS, Python, Kotlin, JSON, etc.) in a local Vision project workspace.",
                    props = mapOf(
                        "project" to prop("string", "Project folder slug (e.g. stock-dashboard)"),
                        "file_path" to prop("string", "Relative file path (e.g. index.html, style.css, app.js)"),
                        "content" to prop("string", "Complete file contents")
                    ),
                    required = listOf("project", "file_path", "content")
                )
            )

            add(
                decl(
                    "read_project_file",
                    "Read an existing file from a local Vision project workspace.",
                    props = mapOf(
                        "project" to prop("string", "Project folder name"),
                        "file_path" to prop("string", "Relative file path")
                    ),
                    required = listOf("project", "file_path")
                )
            )

            add(
                decl(
                    "list_projects",
                    "List all saved Vision code/web projects, or list files inside a specific project.",
                    props = mapOf("project" to prop("string", "Optional project name to list its files"))
                )
            )

            add(
                decl(
                    "preview_web_project",
                    "Start a local HTTP preview server and open a saved Vision web project directly in Chrome.",
                    props = mapOf(
                        "project" to prop("string", "Project folder name"),
                        "entry_file" to prop("string", "Entry HTML file (default index.html)")
                    ),
                    required = listOf("project")
                )
            )

            add(
                decl(
                    "export_project_zip",
                    "Pack a Vision project into a .zip saved in Downloads/Vision and optionally open the share sheet.",
                    props = mapOf(
                        "project" to prop("string", "Project folder name"),
                        "share" to prop("boolean", "True to also open Android share dialog")
                    ),
                    required = listOf("project")
                )
            )

            add(
                decl(
                    "github_create_repo",
                    "Create a new GitHub repository using the user's saved GitHub token (optionally enabling GitHub Pages). Requires user_confirmed=true after asking the user.",
                    props = mapOf(
                        "name" to prop("string", "Repository name"),
                        "description" to prop("string", "Optional short description"),
                        "is_private" to prop("boolean", "True for private repo, false for public"),
                        "enable_pages" to prop("boolean", "True to enable GitHub Pages on default branch"),
                        "user_confirmed" to prop("boolean", "True ONLY after user explicitly confirms creating this repo")
                    ),
                    required = listOf("name")
                )
            )

            add(
                decl(
                    "github_push_file",
                    "Create or update a single file directly in a GitHub repository. Requires user_confirmed=true after asking the user.",
                    props = mapOf(
                        "repo" to prop("string", "Repository name or owner/repo"),
                        "file_path" to prop("string", "Target path inside repository (e.g. index.html)"),
                        "content" to prop("string", "File contents"),
                        "commit_message" to prop("string", "Commit message"),
                        "branch" to prop("string", "Optional branch name"),
                        "user_confirmed" to prop("boolean", "True ONLY after user explicitly confirms pushing to GitHub")
                    ),
                    required = listOf("repo", "file_path", "content")
                )
            )

            add(
                decl(
                    "github_push_project",
                    "Push all files from a local Vision project workspace to a GitHub repository and optionally turn on GitHub Pages. Requires user_confirmed=true after asking the user.",
                    props = mapOf(
                        "project" to prop("string", "Local Vision project name"),
                        "repo" to prop("string", "Target GitHub repo name or owner/repo"),
                        "commit_message" to prop("string", "Commit message"),
                        "branch" to prop("string", "Optional branch name"),
                        "enable_pages" to prop("boolean", "True to enable GitHub Pages after pushing"),
                        "user_confirmed" to prop("boolean", "True ONLY after user explicitly confirms pushing project to GitHub")
                    ),
                    required = listOf("project", "repo")
                )
            )

            add(
                decl(
                    "github_check_status",
                    "Check GitHub Actions workflow runs and GitHub Pages live URL/status for a repository.",
                    props = mapOf("repo" to prop("string", "Repository name or owner/repo")),
                    required = listOf("repo")
                )
            )

            add(
                decl(
                    "deep_think_plan",
                    "Use Gemini Pro Deep Reasoning Brain for complex coding architecture, multi-file website generation, debugging, or strategy planning.",
                    props = mapOf(
                        "task" to prop("string", "Detailed coding, architecture, or planning task"),
                        "context" to prop("string", "Optional context, errors, or existing code"),
                        "mode" to prop("string", "pro (deepest) or fast", listOf("pro", "fast"))
                    ),
                    required = listOf("task")
                )
            )

            add(
                decl(
                    "mcp_list_tools",
                    "List available remote tools on the user's configured MCP / HTTP agent server.",
                    props = mapOf("server_url" to prop("string", "Optional MCP server URL override"))
                )
            )

            add(
                decl(
                    "mcp_call_tool",
                    "Invoke a remote tool on the user's configured MCP / HTTP agent server.",
                    props = mapOf(
                        "tool_name" to prop("string", "Exact MCP tool name"),
                        "arguments_json" to prop("string", "JSON object string of arguments (e.g. '{\"cmd\":\"ls\"}')"),
                        "server_url" to prop("string", "Optional MCP server URL override")
                    ),
                    required = listOf("tool_name")
                )
            )

            add(
                decl(
                    "sync_cloud_rules",
                    "Fetch and apply live behavior rules/instructions from the user's configured Cloud Rules URL (or pass a new raw URL) without updating the app.",
                    props = mapOf("url" to prop("string", "Optional raw Gist/Markdown/JSON URL to fetch and save"))
                )
            )

            add(
                decl(
                    "manage_routine",
                    "Create, list, or delete multi-step voice routines (including built-in Morning Briefing, Trading Mode, Sleep Mode).",
                    props = mapOf(
                        "action" to prop("string", "create, list, or delete", listOf("create", "list", "delete")),
                        "name" to prop("string", "Routine name (e.g. gym mode)"),
                        "description" to prop("string", "What this routine should do"),
                        "steps_json" to prop("string", "Optional JSON array of steps [{\"tool\":\"set_dnd\",\"args\":{\"on\":true}}]")
                    ),
                    required = listOf("action")
                )
            )

            add(
                decl(
                    "run_routine",
                    "Execute a saved or built-in multi-step routine by name (e.g. morning briefing, trading mode, sleep mode).",
                    props = mapOf("name" to prop("string", "Routine name to run")),
                    required = listOf("name")
                )
            )

            add(
                decl(
                    "list_recent_docs",
                    "List recent PDF, TXT, MD, CSV, and JSON documents accessible on the device.",
                    props = mapOf("limit" to prop("integer", "Max documents to list 1..25 (default 12)"))
                )
            )

            add(
                decl(
                    "read_document_summary",
                    "Read a PDF (using on-device PdfRenderer + Vision) or text document and summarize or answer a question about it.",
                    props = mapOf(
                        "doc_index" to prop("integer", "1-based index from list_recent_docs (default 1)"),
                        "name_query" to prop("string", "Partial filename to match"),
                        "question" to prop("string", "Specific question or leave empty for summary")
                    )
                )
            )

            add(
                decl(
                    "analyze_gallery_photo",
                    "Inspect and answer questions about an existing Gallery photo or screenshot (errors, text, charts, objects) using Gemini Vision.",
                    props = mapOf(
                        "photo_index" to prop("integer", "1-based index from list_recent_media('photo') (default 1)"),
                        "name_query" to prop("string", "Optional filename search"),
                        "question" to prop("string", "Question about the photo or screenshot")
                    )
                )
            )

            add(
                decl(
                    "list_memories",
                    "List all saved persistent facts, preferences, and rules from Vision Memory.",
                    props = emptyMap()
                )
            )

            add(
                decl(
                    "delete_memory",
                    "Delete a saved memory entry by its key name or 1-based index.",
                    props = mapOf("key_or_index" to prop("string", "Memory key or 1-based index")),
                    required = listOf("key_or_index")
                )
            )

            add(
                decl(
                    "ask_attached_file",
                    "Inspect and answer questions about the file, photo, or video (up to 100 MB) the user currently attached in Chat.",
                    props = mapOf("question" to prop("string", "What to inspect, read, summarize, or answer about the attached file")),
                    required = listOf("question")
                )
            )

            add(
                decl(
                    "remember_fact",
                    "Save a lasting fact, preference, instruction, ongoing project, or routine rule the user told you (never save passwords/PINs/OTPs).",
                    props = mapOf(
                        "key" to prop("string", "Short topic key (e.g. favourite_editor, user_goal)"),
                        "value" to prop("string", "Concise fact or rule to remember"),
                        "category" to prop(
                            "string",
                            "Memory category",
                            listOf("preference", "instruction", "project", "fact", "routine")
                        )
                    ),
                    required = listOf("key", "value")
                )
            )

            add(
                decl(
                    "task_done",
                    "Mark the multi-step phone task complete and reset the step budget.",
                    props = mapOf("summary" to prop("string", "Short plain-English summary")),
                    required = listOf("summary")
                )
            )
        }
    }

    private fun decl(
        name: String,
        description: String,
        props: Map<String, JsonObject> = emptyMap(),
        required: List<String> = emptyList()
    ): JsonObject {
        return JsonObject().apply {
            addProperty("name", name)
            addProperty("description", description)
            if (props.isNotEmpty()) {
                val params = JsonObject().apply {
                    addProperty("type", "object")
                    val propObj = JsonObject()
                    for ((k, v) in props) propObj.add(k, v)
                    add("properties", propObj)
                    if (required.isNotEmpty()) {
                        val reqArr = JsonArray()
                        required.forEach { reqArr.add(it) }
                        add("required", reqArr)
                    }
                }
                add("parameters", params)
            }
        }
    }

    private fun prop(
        type: String,
        description: String,
        enumValues: List<String>? = null
    ): JsonObject {
        return JsonObject().apply {
            addProperty("type", type)
            addProperty("description", description)
            if (!enumValues.isNullOrEmpty()) {
                val arr = JsonArray()
                enumValues.forEach { arr.add(it) }
                add("enum", arr)
            }
        }
    }
}
