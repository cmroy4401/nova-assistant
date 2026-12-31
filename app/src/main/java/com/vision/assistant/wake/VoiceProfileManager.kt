package com.vision.assistant.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight offline speaker enrollment & verification manager for Vision's "My Voice Lock".
 * Computes a normalized 16-band spectral energy + zero-crossing-rate profile from PCM audio
 * (16 kHz mono 16-bit) and stores the averaged voiceprint locally in SharedPreferences.
 */
class VoiceProfileManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    val sampleCount: Int
        get() = prefs.getInt(KEY_SAMPLE_COUNT, 0)

    val isEnrolled: Boolean
        get() = sampleCount >= MIN_SAMPLES && loadProfile() != null

    /**
     * Records [RECORD_DURATION_MS] of mono 16 kHz PCM audio and adds its feature vector
     * to the saved user voice profile. Returns true if a clear voice sample was captured.
     */
    @SuppressLint("MissingPermission")
    suspend fun recordAndEnrollSample(): Boolean = withContext(Dispatchers.IO) {
        val totalSamples = (SAMPLE_RATE * RECORD_DURATION_MS) / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE / 4)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
        } catch (_: Throwable) {
            return@withContext false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return@withContext false
        }

        val captured = ShortArray(totalSamples)
        var offset = 0
        try {
            recorder.startRecording()
            while (offset < totalSamples) {
                val read = recorder.read(captured, offset, (totalSamples - offset).coerceAtMost(2048))
                if (read > 0) {
                    offset += read
                } else {
                    break
                }
            }
        } catch (_: Throwable) {
            return@withContext false
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }

        if (offset < SAMPLE_RATE / 2) return@withContext false
        val trimmed = if (offset < captured.size) captured.copyOf(offset) else captured
        return@withContext addSample(trimmed)
    }

    /**
     * Adds a PCM sample to the enrolled profile by averaging its feature vector with prior samples.
     */
    fun addSample(samples: ShortArray): Boolean {
        val vector = SherpaSpeakerVerifier.extractEmbedding(appContext, samples)
            ?: extractFeatures(samples)
            ?: return false
        val prevCount = sampleCount
        val prevProfile = loadProfile()

        val merged = if (prevProfile != null && prevCount > 0 && prevProfile.size == vector.size) {
            FloatArray(vector.size) { i ->
                (prevProfile[i] * prevCount + vector[i]) / (prevCount + 1)
            }
        } else {
            vector
        }

        val newCount = prevCount + 1
        saveProfile(merged, newCount)
        if (newCount >= MIN_SAMPLES) {
            isEnabled = true
        }
        return true
    }

    /**
     * Returns true if Voice Lock is disabled/not enrolled, or if [samples] match the enrolled voice.
     */
    fun isVoiceMatch(samples: ShortArray, threshold: Float = MATCH_THRESHOLD): Boolean {
        if (!isEnabled || !isEnrolled) return true
        val saved = loadProfile() ?: return true
        val neural = SherpaSpeakerVerifier.extractEmbedding(appContext, samples)
        val candidate = if (neural != null && neural.size == saved.size) {
            neural
        } else {
            extractFeatures(samples)
        } ?: return false
        if (candidate.size != saved.size) return true
        val effectiveThreshold = if (neural != null && neural.size == saved.size) NEURAL_THRESHOLD else threshold
        return cosineSimilarity(saved, candidate) >= effectiveThreshold
    }

    fun reset() {
        prefs.edit().clear().apply()
    }

    private fun saveProfile(profile: FloatArray, count: Int) {
        val serialized = profile.joinToString(",") { "%.6f".format(it) }
        prefs.edit()
            .putString(KEY_PROFILE, serialized)
            .putInt(KEY_SAMPLE_COUNT, count)
            .apply()
    }

    private fun loadProfile(): FloatArray? {
        val raw = prefs.getString(KEY_PROFILE, null) ?: return null
        val parts = raw.split(",")
        if (parts.size < FEATURE_DIM) return null
        return try {
            FloatArray(parts.size) { i -> parts[i].toFloat() }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Extracts a 16-dimensional normalized spectral + ZCR feature vector using
     * frame-averaged Goertzel/DFT band energies across speech frequencies (120 Hz – 4000 Hz).
     */
    private fun extractFeatures(samples: ShortArray): FloatArray? {
        if (samples.size < FRAME_SIZE) return null

        // Check minimum energy so silence isn't enrolled
        var sumSq = 0.0
        for (s in samples) {
            val v = s / 32768.0
            sumSq += v * v
        }
        val rms = sqrt(sumSq / samples.size)
        if (rms < 0.008) return null

        val features = FloatArray(FEATURE_DIM)
        val bandCount = FEATURE_DIM - 1
        var frames = 0
        var totalZcr = 0.0

        var start = 0
        while (start + FRAME_SIZE <= samples.size) {
            // Compute frame energy
            var frameSq = 0.0
            var zcr = 0
            for (i in 0 until FRAME_SIZE) {
                val cur = samples[start + i]
                val v = cur / 32768.0
                frameSq += v * v
                if (i > 0) {
                    val prev = samples[start + i - 1]
                    if ((cur >= 0 && prev < 0) || (cur < 0 && prev >= 0)) {
                        zcr++
                    }
                }
            }
            val frameRms = sqrt(frameSq / FRAME_SIZE)
            if (frameRms >= rms * 0.45) {
                totalZcr += zcr.toDouble() / FRAME_SIZE
                for (b in 0 until bandCount) {
                    val freq = 120.0 + b * 250.0
                    val omega = 2.0 * PI * freq / SAMPLE_RATE
                    var re = 0.0
                    var im = 0.0
                    for (i in 0 until FRAME_SIZE) {
                        val w = 0.54 - 0.46 * cos(2.0 * PI * i / (FRAME_SIZE - 1))
                        val x = (samples[start + i] / 32768.0) * w
                        val angle = omega * i
                        re += x * cos(angle)
                        im -= x * sin(angle)
                    }
                    val mag = sqrt(re * re + im * im)
                    features[b] += log10(1.0 + mag).toFloat()
                }
                frames++
            }
            start += FRAME_SIZE
        }

        if (frames == 0) return null
        for (b in 0 until bandCount) {
            features[b] /= frames.toFloat()
        }
        features[bandCount] = (totalZcr / frames).toFloat()

        // L2 normalize
        var normSq = 0f
        for (v in features) normSq += v * v
        val norm = sqrt(normSq)
        if (norm < 1e-6f) return null
        for (i in features.indices) features[i] /= norm
        return features
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom < 1e-6f) 0f else dot / denom
    }

    companion object {
        private const val PREFS_NAME = "vision_voice_lock"
        private const val KEY_ENABLED = "voice_lock_enabled"
        private const val KEY_PROFILE = "voice_lock_profile"
        private const val KEY_SAMPLE_COUNT = "voice_lock_sample_count"

        private const val SAMPLE_RATE = 16_000
        private const val RECORD_DURATION_MS = 2_000
        private const val FRAME_SIZE = 512
        private const val FEATURE_DIM = 16
        const val MIN_SAMPLES = 3
        private const val MATCH_THRESHOLD = 0.78f
        private const val NEURAL_THRESHOLD = 0.55f
    }
}
