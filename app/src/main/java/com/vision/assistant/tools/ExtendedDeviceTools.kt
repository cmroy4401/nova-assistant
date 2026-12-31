package com.vision.assistant.tools

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vision.assistant.data.VisionNotesStore
import com.vision.assistant.service.VisionNotificationListenerService
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Extended Phase 1 device, communication, productivity, and live web tools.
 */
class ExtendedDeviceTools(private val context: Context) {

    private val appContext = context.applicationContext
    private val notesStore = VisionNotesStore(appContext)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    fun batteryStatus(): JsonObject {
        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val pct = if (level >= 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeStorageGb = (stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0))

        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val freeRamMb = memInfo.availMem / (1024L * 1024L)

        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("battery_percent", pct)
            addProperty("charging", charging)
            addProperty("free_storage_gb", String.format(Locale.US, "%.1f", freeStorageGb))
            addProperty("free_ram_mb", freeRamMb)
        }
    }

    fun setBrightness(percent: Int): JsonObject {
        val clamped = percent.coerceIn(1, 100)
        if (!Settings.System.canWrite(appContext)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${appContext.packageName}")
            ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            runCatching { appContext.startActivity(intent) }
            return fail(
                "permission_required",
                "Opened Modify System Settings screen so the user can allow brightness control for Vision."
            )
        }
        return runCatching {
            val cr = appContext.contentResolver
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val value = ((clamped / 100f) * 255f).toInt().coerceIn(5, 255)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, value)
            ok("Screen brightness set to $clamped%")
        }.getOrElse {
            fail("brightness_failed", it.message ?: "Could not set brightness.")
        }
    }

    fun setDnd(enabled: Boolean): JsonObject {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { appContext.startActivity(intent) }
            return fail(
                "permission_required",
                "Opened Do Not Disturb access settings so the user can enable permission for Vision."
            )
        }
        return runCatching {
            nm.setInterruptionFilter(
                if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
            ok(if (enabled) "Do Not Disturb enabled" else "Do Not Disturb disabled")
        }.getOrElse {
            fail("dnd_failed", it.message ?: "Could not change Do Not Disturb.")
        }
    }

    fun toggleNetworkPanel(setting: String): JsonObject {
        val action = when (setting.lowercase().trim()) {
            "wifi", "wi-fi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            "internet", "mobile_data", "data" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            } else {
                Settings.ACTION_WIRELESS_SETTINGS
            }
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            else -> return fail("invalid_setting", "Use wifi, bluetooth, or mobile_data.")
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return runCatching {
            appContext.startActivity(intent)
            ok("Opened $setting panel. Use inspect_screen and tap to switch it on or off.")
        }.getOrElse {
            fail("panel_failed", it.message ?: "Could not open $setting settings.")
        }
    }

    fun sendWhatsapp(contactOrNumber: String, message: String, userConfirmed: Boolean): JsonObject {
        val target = contactOrNumber.trim()
        val body = message.trim()
        if (target.isEmpty() || body.isEmpty()) {
            return fail("invalid_arg", "Both contact/number and message are required.")
        }
        if (!userConfirmed) {
            return fail(
                "needs_confirmation",
                "Ask the user to confirm sending WhatsApp message '$body' to $target before passing user_confirmed=true."
            )
        }
        val rawNumber = resolveNumberIfPossible(target)
            ?: return fail("contact_not_found", "Could not find a phone number for '$target'.")

        var digits = rawNumber.filter { it.isDigit() }
        if (digits.length == 10) {
            digits = "91$digits"
        }
        val encoded = URLEncoder.encode(body, "UTF-8")
        val uri = Uri.parse("https://wa.me/$digits?text=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage("com.whatsapp")
        }
        return runCatching {
            appContext.startActivity(intent)
            ok("Opened WhatsApp chat for $target with message pre-filled. Tap Send on screen to deliver.")
        }.recoverCatching {
            val fallback = Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            appContext.startActivity(fallback)
            ok("Opened WhatsApp link for $target.")
        }.getOrElse {
            fail("whatsapp_failed", it.message ?: "Could not open WhatsApp.")
        }
    }

    fun sendSms(contactOrNumber: String, message: String, userConfirmed: Boolean): JsonObject {
        val target = contactOrNumber.trim()
        val body = message.trim()
        if (target.isEmpty() || body.isEmpty()) {
            return fail("invalid_arg", "Both contact/number and message are required.")
        }
        if (!userConfirmed) {
            return fail(
                "needs_confirmation",
                "Ask the user to confirm sending SMS '$body' to $target before passing user_confirmed=true."
            )
        }
        val rawNumber = resolveNumberIfPossible(target)
            ?: return fail("contact_not_found", "Could not find a phone number for '$target'.")

        val granted = runBlocking {
            PermissionProxyActivity.ensurePermissions(appContext, arrayOf(Manifest.permission.SEND_SMS))
        }
        if (granted && ContextCompat.checkSelfPermission(appContext, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            return runCatching {
                val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    appContext.getSystemService(SmsManager::class.java)
                        ?: @Suppress("DEPRECATION") SmsManager.getDefault()
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                smsManager.sendTextMessage(rawNumber, null, body, null, null)
                ok("SMS sent to $target ($rawNumber).")
            }.getOrElse {
                fail("sms_failed", it.message ?: "Could not send SMS.")
            }
        }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$rawNumber")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("sms_body", body)
        }
        return runCatching {
            appContext.startActivity(intent)
            ok("Opened SMS app with message ready for $target.")
        }.getOrElse {
            fail("sms_failed", it.message ?: "Could not open SMS app.")
        }
    }

    fun readNotifications(limit: Int): JsonObject {
        if (!VisionNotificationListenerService.isEnabled(appContext)) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { appContext.startActivity(intent) }
            return fail(
                "permission_required",
                "Opened Notification Access settings so the user can enable Vision to read incoming notifications."
            )
        }
        val items = VisionNotificationListenerService.getRecent(limit.coerceIn(1, 15))
        val fmt = SimpleDateFormat("h:mm a", Locale.US)
        val arr = JsonArray()
        for (item in items) {
            arr.add(
                JsonObject().apply {
                    addProperty("app", item.appName)
                    addProperty("title", item.title)
                    addProperty("text", item.text)
                    addProperty("time", fmt.format(Date(item.timestampMs)))
                }
            )
        }
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("count", items.size)
            add("notifications", arr)
        }
    }

    fun openCamera(mode: String): JsonObject {
        val action = if (mode.equals("video", ignoreCase = true)) {
            MediaStore.INTENT_ACTION_VIDEO_CAMERA
        } else {
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
        }
        val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return runCatching {
            appContext.startActivity(intent)
            ok("Camera opened in $mode mode.")
        }.getOrElse {
            fail("camera_failed", it.message ?: "Could not open camera.")
        }
    }

    fun getWeather(city: String): JsonObject {
        val targetCity = city.trim().ifEmpty { "New Delhi" }
        return runCatching {
            val encoded = URLEncoder.encode(targetCity, "UTF-8")
            val geoReq = Request.Builder()
                .url("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json")
                .build()
            val geoBody = httpClient.newCall(geoReq).execute().use { resp ->
                if (!resp.isSuccessful) return fail("weather_failed", "Geocoding HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val geoJson = JsonParser.parseString(geoBody).asJsonObject
            val results = geoJson.getAsJsonArray("results")
            if (results == null || results.size() == 0) {
                return fail("city_not_found", "Could not find weather for '$targetCity'.")
            }
            val first = results[0].asJsonObject
            val lat = first.get("latitude").asDouble
            val lon = first.get("longitude").asDouble
            val resolvedName = first.get("name")?.asString ?: targetCity
            val country = first.get("country")?.asString.orEmpty()

            val weatherUrl = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto"
            val wBody = httpClient.newCall(Request.Builder().url(weatherUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) return fail("weather_failed", "Forecast HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val wJson = JsonParser.parseString(wBody).asJsonObject
            val cur = wJson.getAsJsonObject("current")
            val daily = wJson.getAsJsonObject("daily")
            val temp = cur.get("temperature_2m")?.asDouble ?: 0.0
            val feels = cur.get("apparent_temperature")?.asDouble ?: temp
            val humidity = cur.get("relative_humidity_2m")?.asInt ?: 0
            val wind = cur.get("wind_speed_10m")?.asDouble ?: 0.0
            val code = cur.get("weather_code")?.asInt ?: 0
            val maxT = daily.getAsJsonArray("temperature_2m_max")?.get(0)?.asDouble
            val minT = daily.getAsJsonArray("temperature_2m_min")?.get(0)?.asDouble
            val rainProb = daily.getAsJsonArray("precipitation_probability_max")?.get(0)?.asInt

            JsonObject().apply {
                addProperty("ok", true)
                addProperty("city", if (country.isNotEmpty()) "$resolvedName, $country" else resolvedName)
                addProperty("condition", weatherCodeLabel(code))
                addProperty("temp_c", temp)
                addProperty("feels_like_c", feels)
                addProperty("humidity_percent", humidity)
                addProperty("wind_kmh", wind)
                if (maxT != null) addProperty("today_max_c", maxT)
                if (minT != null) addProperty("today_min_c", minT)
                if (rainProb != null) addProperty("rain_chance_percent", rainProb)
            }
        }.getOrElse {
            fail("weather_failed", it.message ?: "Weather lookup failed.")
        }
    }

    fun webSearchSummary(query: String): JsonObject {
        val q = query.trim()
        if (q.isEmpty()) return fail("invalid_arg", "Query is required.")
        return runCatching {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val ddgReq = Request.Builder()
                .url("https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1")
                .header("User-Agent", "VisionAssistant/1.0")
                .build()
            val ddgBody = httpClient.newCall(ddgReq).execute().use { it.body?.string().orEmpty() }
            val ddgObj = runCatching { JsonParser.parseString(ddgBody).asJsonObject }.getOrNull()
            val abstractText = ddgObj?.get("AbstractText")?.asString.orEmpty().trim()
            val heading = ddgObj?.get("Heading")?.asString.orEmpty().trim()
            val related = buildList {
                val arr = ddgObj?.getAsJsonArray("RelatedTopics")
                if (arr != null) {
                    for (i in 0 until minOf(arr.size(), 4)) {
                        val el = arr[i]
                        if (el.isJsonObject) {
                            val textEl = el.asJsonObject.get("Text")
                            val t = if (textEl != null && !textEl.isJsonNull) textEl.asString.trim() else ""
                            if (t.isNotEmpty()) add(t)
                        }
                    }
                }
            }
            if (abstractText.isNotEmpty() || related.isNotEmpty()) {
                return JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("source", "DuckDuckGo")
                    addProperty("heading", heading.ifEmpty { q })
                    addProperty("summary", abstractText.ifEmpty { related.joinToString(" | ") })
                }
            }
            // Fallback: Wikipedia summary
            val wikiTitle = URLEncoder.encode(q.replace(' ', '_'), "UTF-8")
            val wikiReq = Request.Builder()
                .url("https://en.wikipedia.org/api/rest_v1/page/summary/$wikiTitle")
                .header("User-Agent", "VisionAssistant/1.0")
                .build()
            val wikiRes = httpClient.newCall(wikiReq).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
            if (wikiRes.isNotEmpty()) {
                val wObj = JsonParser.parseString(wikiRes).asJsonObject
                val extract = wObj.get("extract")?.asString.orEmpty().trim()
                if (extract.isNotEmpty()) {
                    return JsonObject().apply {
                        addProperty("ok", true)
                        addProperty("source", "Wikipedia")
                        addProperty("heading", wObj.get("title")?.asString ?: q)
                        addProperty("summary", extract.take(600))
                    }
                }
            }
            fail("no_instant_answer", "No instant summary found for '$q'. Use open_url with Google search instead.")
        }.getOrElse {
            fail("search_failed", it.message ?: "Web search summary failed.")
        }
    }

    fun manageNote(action: String, title: String, content: String): JsonObject {
        return when (action.lowercase().trim()) {
            "create", "save", "add" -> {
                if (content.isBlank() && title.isBlank()) {
                    return fail("invalid_arg", "Provide note title or content.")
                }
                val saved = notesStore.saveNote(title, content.ifBlank { title })
                ok("Saved note '${saved.title}'.")
            }
            "list", "read", "get" -> {
                val all = notesStore.getAll()
                val arr = JsonArray()
                all.forEachIndexed { idx, n ->
                    arr.add(
                        JsonObject().apply {
                            addProperty("index", idx + 1)
                            addProperty("title", n.title)
                            addProperty("content", n.content)
                        }
                    )
                }
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("count", all.size)
                    add("notes", arr)
                }
            }
            "delete", "remove" -> {
                val removed = notesStore.deleteNote(title.ifBlank { content })
                if (removed) ok("Note deleted.") else fail("note_not_found", "Matching note not found.")
            }
            else -> fail("invalid_action", "Use create, list, or delete.")
        }
    }

    fun addCalendarEvent(title: String, minutesFromNow: Int, description: String): JsonObject {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return fail("invalid_arg", "Event title is required.")
        val startMs = System.currentTimeMillis() + minutesFromNow.coerceAtLeast(1) * 60_000L
        val endMs = startMs + 60 * 60_000L
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(CalendarContract.Events.TITLE, cleanTitle)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            if (description.isNotBlank()) {
                putExtra(CalendarContract.Events.DESCRIPTION, description.trim())
            }
        }
        return runCatching {
            appContext.startActivity(intent)
            ok("Opened Calendar event '$cleanTitle'.")
        }.getOrElse {
            fail("calendar_failed", it.message ?: "Could not open Calendar.")
        }
    }

    fun playYoutubeDirect(query: String): JsonObject {
        val q = query.trim()
        if (q.isEmpty()) return fail("invalid_arg", "Search query is required.")
        val ytSearch = Intent(Intent.ACTION_SEARCH).apply {
            setPackage("com.google.android.youtube")
            putExtra("query", q)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(ytSearch)
            ok("Opened YouTube search for '$q'.")
        }.recoverCatching {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded"))
                .apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            appContext.startActivity(web)
            ok("Opened YouTube results for '$q'.")
        }.getOrElse {
            fail("youtube_failed", it.message ?: "Could not open YouTube.")
        }
    }

    fun openPlayStore(appName: String): JsonObject {
        val q = appName.trim()
        if (q.isEmpty()) return fail("invalid_arg", "App name is required.")
        val encoded = URLEncoder.encode(q, "UTF-8")
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$encoded&c=apps")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(marketIntent)
            ok("Opened Play Store search for '$q'. Use inspect_screen or scroll_and_tap to select the app.")
        }.recoverCatching {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=$encoded&c=apps"))
                .apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            appContext.startActivity(webIntent)
            ok("Opened Play Store web search for '$q'.")
        }.getOrElse {
            fail("playstore_failed", it.message ?: "Could not open Play Store.")
        }
    }

    fun shareLatestMedia(mediaType: String, targetApp: String, caption: String): JsonObject {
        val kind = mediaType.lowercase().trim().ifEmpty { "photo" }
        val photoTools = PhotoEditorTools(appContext)
        val uriAndMime: Pair<Uri, String>? = when (kind) {
            "video" -> {
                if (!photoTools.ensureMediaPermissions(forVideo = true)) {
                    return fail("permission_denied", "Gallery video permission was denied.")
                }
                val list = photoTools.queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 20, isVideo = true)
                val pick = list.firstOrNull { it.name.startsWith("Vision_", ignoreCase = true) } ?: list.firstOrNull()
                pick?.let { it.uri to "video/mp4" }
            }
            "zip", "project_zip", "project" -> {
                val exportDir = File(appContext.cacheDir, "exports")
                val latestZip = exportDir.listFiles { f -> f.isFile && f.name.endsWith(".zip", ignoreCase = true) }
                    ?.maxByOrNull { it.lastModified() }
                latestZip?.let {
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", it) to "application/zip"
                }
            }
            else -> {
                if (!photoTools.ensureMediaPermissions(forVideo = false)) {
                    return fail("permission_denied", "Gallery photo permission was denied.")
                }
                val list = photoTools.queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 20, isVideo = false)
                val pick = list.firstOrNull { it.name.startsWith("Vision_", ignoreCase = true) } ?: list.firstOrNull()
                pick?.let { it.uri to "image/jpeg" }
            }
        }

        if (uriAndMime == null) {
            return fail("media_not_found", "No recent $kind found to share.")
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = uriAndMime.second
            putExtra(Intent.EXTRA_STREAM, uriAndMime.first)
            if (caption.isNotBlank()) {
                putExtra(Intent.EXTRA_TEXT, caption.trim())
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            when (targetApp.lowercase().trim()) {
                "whatsapp" -> setPackage("com.whatsapp")
                "gmail", "email" -> setPackage("com.google.android.gm")
                "telegram" -> setPackage("org.telegram.messenger")
            }
        }

        return runCatching {
            if (targetApp.isNotBlank()) {
                appContext.startActivity(shareIntent)
            } else {
                val chooser = Intent.createChooser(shareIntent, "Share via Vision").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(chooser)
            }
            ok("Opened share screen for latest $kind.")
        }.recoverCatching {
            shareIntent.setPackage(null)
            val chooser = Intent.createChooser(shareIntent, "Share via Vision").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(chooser)
            ok("Opened share sheet for latest $kind.")
        }.getOrElse {
            fail("share_failed", it.message ?: "Could not open share dialog.")
        }
    }

    private fun resolveNumberIfPossible(query: String): String? {
        if (query.any(Char::isDigit) && query.count(Char::isDigit) >= 6) {
            return query
        }
        val granted = runBlocking {
            PermissionProxyActivity.ensurePermissions(appContext, arrayOf(Manifest.permission.READ_CONTACTS))
        }
        if (!granted) return null
        val cursor = appContext.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$query%"),
            null
        ) ?: return null
        cursor.use { c ->
            while (c.moveToNext()) {
                val num = c.getString(0)?.trim()
                if (!num.isNullOrBlank()) return num
            }
        }
        return null
    }

    private fun weatherCodeLabel(code: Int): String = when (code) {
        0 -> "Clear sky"
        1, 2, 3 -> "Partly cloudy"
        45, 48 -> "Foggy"
        51, 53, 55 -> "Drizzle"
        61, 63, 65 -> "Rain"
        71, 73, 75 -> "Snow"
        80, 81, 82 -> "Rain showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Mixed weather"
    }

    private fun ok(message: String): JsonObject = JsonObject().apply {
        addProperty("ok", true)
        addProperty("message", message)
    }

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }
}
