package com.vision.assistant.tools

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.speech.tts.TextToSpeech
import com.google.gson.JsonParser
import com.vision.assistant.ui.orb.OrbState
import com.vision.assistant.wake.VoskModelLoader
import org.vosk.Recognizer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Point 2 Offline Mode: Executes common phone commands completely offline (no internet)
 * using Vosk open-vocabulary speech recognition and Android TextToSpeech.
 */
class OfflineCommandHandler(private val context: Context) {

    private val appContext = context.applicationContext
    private val directTools = DirectTools(appContext)
    private val extendedTools = ExtendedDeviceTools(appContext)

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    private val ttsLock = Any()

    fun isNetworkAvailable(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        ensureTtsInitialized()
        if (ttsReady) {
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "vision_offline_${System.currentTimeMillis()}")
        }
    }

    fun stopSpeaking() {
        runCatching { tts?.stop() }
    }

    fun tryHandleOfflineCommand(rawInput: String, speakReply: Boolean): Pair<Boolean, String> {
        val text = rawInput.trim()
        val lower = text.lowercase(Locale.US)
        if (lower.isEmpty()) {
            return false to ""
        }

        val reply: String? = when {
            // 1. Flashlight / Torch
            Regex("""\b(torch|flashlight|flash|light)\b""").containsMatchIn(lower) &&
                Regex("""\b(on|chalu|jalao|start|karo)\b""").containsMatchIn(lower) &&
                !Regex("""\b(off|band|bujhao)\b""").containsMatchIn(lower) -> {
                val res = directTools.setFlashlight(true)
                if (res.get("ok")?.asBoolean == true) "Flashlight on kar diya hai." else res.get("hint")?.asString
            }

            Regex("""\b(torch|flashlight|flash|light)\b""").containsMatchIn(lower) &&
                Regex("""\b(off|band|bujhao|stop)\b""").containsMatchIn(lower) -> {
                val res = directTools.setFlashlight(false)
                if (res.get("ok")?.asBoolean == true) "Flashlight band kar diya hai." else res.get("hint")?.asString
            }

            // 2. Battery / Storage / RAM
            Regex("""\b(battery|charge|charging|storage|ram)\b""").containsMatchIn(lower) -> {
                val b = extendedTools.batteryStatus()
                val pct = b.get("battery_percent")?.asInt ?: -1
                val chg = if (b.get("charging")?.asBoolean == true) "charging par hai" else "charging par nahi hai"
                val storage = b.get("free_storage_gb")?.asString ?: "?"
                val ram = b.get("free_ram_mb")?.asLong ?: 0L
                "Battery $pct% hai ($chg). Free storage $storage GB aur free RAM $ram MB hai."
            }

            // 3. Do Not Disturb
            Regex("""\b(dnd|do not disturb)\b""").containsMatchIn(lower) &&
                Regex("""\b(off|band|disable)\b""").containsMatchIn(lower) -> {
                val res = extendedTools.setDnd(false)
                if (res.get("ok")?.asBoolean == true) "Do Not Disturb off kar diya hai." else res.get("hint")?.asString
            }

            Regex("""\b(dnd|do not disturb)\b""").containsMatchIn(lower) -> {
                val res = extendedTools.setDnd(true)
                if (res.get("ok")?.asBoolean == true) "Do Not Disturb on kar diya hai." else res.get("hint")?.asString
            }

            // 4. Brightness
            lower.contains("brightness") -> {
                val num = Regex("""(\d{1,3})""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
                val pct = when {
                    num != null -> num.coerceIn(1, 100)
                    Regex("""\b(full|max|high|zyada)\b""").containsMatchIn(lower) -> 95
                    Regex("""\b(low|min|kam|dim)\b""").containsMatchIn(lower) -> 15
                    Regex("""\b(half|medium|mid|50)\b""").containsMatchIn(lower) -> 50
                    else -> 60
                }
                val res = extendedTools.setBrightness(pct)
                if (res.get("ok")?.asBoolean == true) "Brightness $pct% par set kar diya hai." else res.get("hint")?.asString
            }

            // 5. Volume
            Regex("""\b(mute|silent)\b""").containsMatchIn(lower) && !lower.contains("unmute") -> {
                directTools.setVolume(null, "mute")
                "Volume mute kar diya hai."
            }

            lower.contains("unmute") -> {
                directTools.setVolume(null, "unmute")
                "Volume unmute kar diya hai."
            }

            lower.contains("volume") -> {
                val num = Regex("""(\d{1,3})""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
                when {
                    num != null -> {
                        val p = num.coerceIn(0, 100)
                        directTools.setVolume(p, null)
                        "Volume $p% kar diya hai."
                    }
                    Regex("""\b(up|high|full|badhao|increase)\b""").containsMatchIn(lower) -> {
                        val r = directTools.setVolume(null, "up")
                        r.get("message")?.asString ?: "Volume badha diya hai."
                    }
                    Regex("""\b(down|low|kam|decrease)\b""").containsMatchIn(lower) -> {
                        val r = directTools.setVolume(null, "down")
                        r.get("message")?.asString ?: "Volume kam kar diya hai."
                    }
                    else -> null
                }
            }

            // 6. Media controls
            Regex("""\b(pause|stop music|gaana band|music band)\b""").containsMatchIn(lower) -> {
                directTools.mediaControl("pause")
                "Media pause kar diya hai."
            }

            Regex("""\b(play music|resume music|gaana chalu|music chalu)\b""").containsMatchIn(lower) -> {
                directTools.mediaControl("play")
                "Media play kar diya hai."
            }

            Regex("""\b(next song|next track|skip song|agla gaana)\b""").containsMatchIn(lower) -> {
                directTools.mediaControl("next")
                "Next track play kar diya hai."
            }

            Regex("""\b(previous song|previous track|pichla gaana)\b""").containsMatchIn(lower) -> {
                directTools.mediaControl("previous")
                "Previous track par aa gaya hoon."
            }

            // 7. Timer
            lower.contains("timer") -> {
                val m = Regex("""(\d+)\s*(h|hr|hour|hours|ghanta|m|min|minute|minutes|s|sec|second|seconds)?""").find(lower)
                val valNum = m?.groupValues?.get(1)?.toIntOrNull()
                if (valNum != null && valNum > 0) {
                    val unit = m.groupValues.getOrElse(2) { "" }
                    val sec = when {
                        unit.startsWith("h") || unit.startsWith("gh") -> valNum * 3600
                        unit.startsWith("s") -> valNum
                        else -> valNum * 60
                    }
                    val res = directTools.setTimer(sec, "Vision Timer")
                    if (res.get("ok")?.asBoolean == true) "$valNum ${unit.ifBlank { "minute" }} ka timer set kar diya hai."
                    else res.get("hint")?.asString
                } else null
            }

            // 8. Alarm
            lower.contains("alarm") -> {
                val m = Regex("""(\d{1,2})(?::(\d{2}))?\s*(am|pm)?""").find(lower)
                val rawH = m?.groupValues?.get(1)?.toIntOrNull()
                val min = (m?.groupValues?.get(2)?.toIntOrNull() ?: 0).coerceIn(0, 59)
                val ampm = m?.groupValues?.getOrElse(3) { "" }.orEmpty()
                if (rawH != null && rawH in 0..23) {
                    var h = rawH
                    if (ampm == "pm" && h in 1..11) h += 12
                    if (ampm == "am" && h == 12) h = 0
                    val res = directTools.setAlarm(h, min, "Vision Alarm")
                    if (res.get("ok")?.asBoolean == true) "Alarm %02d:%02d ke liye set kar diya hai.".format(h, min)
                    else res.get("hint")?.asString
                } else null
            }

            // 9. Camera
            Regex("""\bcamera\b""").containsMatchIn(lower) -> {
                val mode = if (lower.contains("video")) "video" else "photo"
                val res = extendedTools.openCamera(mode)
                if (res.get("ok")?.asBoolean == true) "Camera khol diya hai." else res.get("hint")?.asString
            }

            // 10. Notes read
            Regex("""\b(note|notes)\b""").containsMatchIn(lower) &&
                Regex("""\b(list|read|show|padho|dikhao|batao)\b""").containsMatchIn(lower) -> {
                val res = extendedTools.manageNote("list", "", "")
                val count = res.get("count")?.asInt ?: 0
                if (count == 0) {
                    "Abhi koi saved note nahi hai."
                } else {
                    val notes = res.getAsJsonArray("notes")
                    val firstTitle = notes?.get(0)?.asJsonObject?.get("title")?.asString.orEmpty()
                    "$count notes saved hain. Latest note: $firstTitle."
                }
            }

            // 11. Open App ("open chrome" or "whatsapp kholo")
            Regex("""^(?:open|launch|start|kholo)\s+(.+)$""").containsMatchIn(lower) -> {
                val app = Regex("""^(?:open|launch|start|kholo)\s+(.+)$""").find(lower)!!.groupValues[1].trim()
                val res = directTools.openApp(app)
                if (res.get("ok")?.asBoolean == true) "$app open kar diya hai." else "Offline me '$app' app nahi mila."
            }

            Regex("""^(.+?)\s+(?:kholo|open karo|chalu karo)$""").containsMatchIn(lower) -> {
                val app = Regex("""^(.+?)\s+(?:kholo|open karo|chalu karo)$""").find(lower)!!.groupValues[1].trim()
                val res = directTools.openApp(app)
                if (res.get("ok")?.asBoolean == true) "$app open kar diya hai." else "Offline me '$app' app nahi mila."
            }

            // 12. Call contact ("call mummy")
            Regex("""^(?:call|dial|phone lagao)\s+(.+)$""").containsMatchIn(lower) -> {
                val target = Regex("""^(?:call|dial|phone lagao)\s+(.+)$""").find(lower)!!.groupValues[1].trim()
                val res = directTools.callContact(target, userConfirmed = false)
                when {
                    res.get("ok")?.asBoolean == true -> "$target ko call laga raha hoon."
                    res.get("error")?.asString == "needs_confirmation" -> "Pehli baar $target ko call karne ke liye online confirmation chahiye."
                    else -> res.get("hint")?.asString ?: "$target contact nahi mila."
                }
            }

            else -> null
        }

        return if (reply != null) {
            if (speakReply) speak(reply)
            true to reply
        } else {
            false to ""
        }
    }

    /**
     * Captures a single offline voice command (~4.5s max) using Vosk open vocabulary,
     * executes it locally, and speaks the confirmation via TTS.
     */
    @SuppressLint("MissingPermission")
    fun captureAndRunOfflineVoice(
        onStateChanged: (OrbState) -> Unit,
        onAudioLevel: (Float) -> Unit,
        onTranscript: (userText: String, visionReply: String) -> Unit
    ) {
        onStateChanged(OrbState.LISTENING)
        ensureTtsInitialized()

        val model = runCatching { VoskModelLoader.loadOrGet(appContext) }.getOrNull()
        if (model == null) {
            val msg = "Offline mode me basic commands ready hain, par voice model load nahi ho paya."
            speak(msg)
            onTranscript("", msg)
            onAudioLevel(0f)
            onStateChanged(OrbState.STANDBY)
            return
        }

        val rec = runCatching { Recognizer(model, SAMPLE_RATE.toFloat()) }.getOrNull()
        if (rec == null) {
            onAudioLevel(0f)
            onStateChanged(OrbState.STANDBY)
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(READ_BYTES * 4)

        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        }.getOrNull()

        if (record == null) {
            runCatching { rec.close() }
            onAudioLevel(0f)
            onStateChanged(OrbState.STANDBY)
            return
        }

        var spokenText = ""
        try {
            record.startRecording()
            val buf = ByteArray(READ_BYTES)
            val deadline = System.currentTimeMillis() + 4_500L
            while (System.currentTimeMillis() < deadline) {
                val read = record.read(buf, 0, buf.size)
                if (read <= 0) continue
                onAudioLevel(computeLevel(buf, read))
                if (rec.acceptWaveForm(buf, read)) {
                    val parsed = extractVoskText(rec.result)
                    if (parsed.isNotEmpty()) {
                        spokenText = parsed
                        break
                    }
                }
            }
            if (spokenText.isEmpty()) {
                spokenText = extractVoskText(rec.finalResult)
            }
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { rec.close() }
            onAudioLevel(0f)
        }

        if (spokenText.isBlank()) {
            val msg = "Internet band hai. Offline mode me torch, battery, volume, brightness, alarm, timer ya open app bol sakte hain."
            speak(msg)
            onTranscript("", msg)
            onStateChanged(OrbState.STANDBY)
            return
        }

        onStateChanged(OrbState.THINKING)
        val (handled, reply) = tryHandleOfflineCommand(spokenText, speakReply = true)
        val finalReply = if (handled) {
            reply
        } else {
            val fallback = "Internet off hai — '$spokenText' ke liye net chahiye. Offline me torch, battery, alarm, timer, brightness, volume ya app open kar sakta hoon."
            speak(fallback)
            fallback
        }
        onTranscript(spokenText, finalReply)
        onStateChanged(OrbState.STANDBY)
    }

    private fun ensureTtsInitialized() {
        if (ttsReady && tts != null) return
        synchronized(ttsLock) {
            if (ttsReady && tts != null) return
            val latch = CountDownLatch(1)
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val hiRes = tts?.setLanguage(Locale("hi", "IN"))
                    if (hiRes == TextToSpeech.LANG_MISSING_DATA || hiRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.setLanguage(Locale.US)
                    }
                    ttsReady = true
                }
                latch.countDown()
            }
            latch.await(1500L, TimeUnit.MILLISECONDS)
        }
    }

    private fun extractVoskText(jsonResult: String?): String {
        if (jsonResult.isNullOrBlank()) return ""
        return runCatching {
            JsonParser.parseString(jsonResult).asJsonObject
                .get("text")?.asString?.trim().orEmpty()
        }.getOrDefault("")
    }

    private fun computeLevel(buf: ByteArray, bytesRead: Int): Float {
        var sumSq = 0.0
        val count = bytesRead / 2
        if (count <= 0) return 0f
        for (i in 0 until count) {
            val lo = buf[i * 2].toInt() and 0xFF
            val hi = buf[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toFloat() / 32768f
            sumSq += sample * sample
        }
        val rms = sqrt(sumSq / count).toFloat()
        return (rms * 4.5f).coerceIn(0f, 1f)
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val READ_BYTES = 3200
    }
}
