package com.nova.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

object VoiceProfile {

    private const val PREFS_NAME = "nova_voice_profile"
    private const val KEY_ENROLLED = "enrolled"
    private const val KEY_ZCR = "zcr"
    private const val KEY_RMS = "rms"
    private const val KEY_ONLY_MY_VOICE = "only_my_voice"
    private const val KEY_EAGLE_ACCESS_KEY = "picovoice_access_key"

    fun getEagleAccessKey(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_EAGLE_ACCESS_KEY, "") ?: ""
    }

    fun setEagleAccessKey(context: Context, key: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_EAGLE_ACCESS_KEY, key.trim()).apply()
    }

    fun isEagleKeyConfigured(context: Context): Boolean {
        return getEagleAccessKey(context).isNotEmpty()
    }

    fun isEnrolled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENROLLED, false)
    }

    fun isOnlyMyVoiceEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ONLY_MY_VOICE, false)
    }

    fun setOnlyMyVoiceEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ONLY_MY_VOICE, enabled).apply()
    }

    fun clearProfile(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().apply()
    }

    /**
     * Records 3 seconds of voice via AudioRecord and saves a lightweight vocal profile
     * (Zero-Crossing Rate + RMS energy). Note: For strong biometric security, plug in
     * Picovoice Eagle with an AccessKey in a future update.
     */
    @SuppressLint("MissingPermission")
    suspend fun enrollVoice(context: Context, durationMs: Long = 3000L): Result<String> =
        withContext(Dispatchers.IO) {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                return@withContext Result.failure(IllegalStateException("AudioRecord unavailable"))
            }

            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            } catch (e: Exception) {
                return@withContext Result.failure(e)
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@withContext Result.failure(IllegalStateException("Mic init failed"))
            }

            val buffer = ShortArray(minBuf)
            var sumSq = 0.0
            var totalSamples = 0L
            var zeroCrossings = 0L
            var prevSample: Short = 0
            val start = System.currentTimeMillis()

            try {
                recorder.startRecording()
                while (System.currentTimeMillis() - start < durationMs) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        for (i in 0 until read) {
                            val s = buffer[i]
                            sumSq += (s.toDouble() * s.toDouble())
                            if ((prevSample >= 0 && s < 0) || (prevSample < 0 && s >= 0)) {
                                zeroCrossings++
                            }
                            prevSample = s
                        }
                        totalSamples += read
                    }
                }
            } finally {
                try {
                    recorder.stop()
                } catch (_: Exception) {}
                recorder.release()
            }

            if (totalSamples < 1000) {
                return@withContext Result.failure(IllegalStateException("Aawaz record nahi hui, phir try karein."))
            }

            val rms = sqrt(sumSq / totalSamples)
            val zcr = zeroCrossings.toDouble() / totalSamples

            if (rms < 120.0) {
                return@withContext Result.failure(IllegalStateException("Aawaz bahut dheemi thi. Thoda zor se bolein."))
            }

            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_ENROLLED, true)
                .putFloat(KEY_RMS, rms.toFloat())
                .putFloat(KEY_ZCR, zcr.toFloat())
                .putBoolean(KEY_ONLY_MY_VOICE, true)
                .apply()

            Result.success("Voice profile saved! (Basic local fingerprint)")
        }

    fun getStatusSummary(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val eagleTag = if (isEagleKeyConfigured(context)) " | Eagle Key Set" else ""
        if (!prefs.getBoolean(KEY_ENROLLED, false)) return "Not enrolled$eagleTag"
        val zcr = prefs.getFloat(KEY_ZCR, 0f)
        val rms = prefs.getFloat(KEY_RMS, 0f)
        return "Enrolled (zcr=${"%.3f".format(abs(zcr))}, rms=${rms.toInt()})$eagleTag"
    }
}
