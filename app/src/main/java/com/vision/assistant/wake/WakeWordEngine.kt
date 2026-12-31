package com.vision.assistant.wake

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.google.gson.JsonParser
import com.vision.assistant.data.VisionConstants
import org.vosk.Model
import org.vosk.Recognizer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline wake-word listener using Vosk constrained grammar on a custom 16 kHz AudioRecord.
 * Must be stopped synchronously via stopSync() before starting a Gemini Live session.
 */
class WakeWordEngine(private val context: Context) {

    private val running = AtomicBoolean(false)
    private val lock = Any()

    private var recordThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var recognizer: Recognizer? = null

    fun start(onWakeDetected: () -> Unit, onError: (String) -> Unit): Boolean {
        synchronized(lock) {
            if (running.get()) return true

            val model: Model = try {
                VoskModelLoader.loadOrGet(context)
            } catch (_: Throwable) {
                onError("wake model failed")
                return false
            }

            val grammar = """["hey vision","ok vision","vision","[unk]"]"""
            val rec = try {
                Recognizer(model, SAMPLE_RATE.toFloat(), grammar)
            } catch (_: Throwable) {
                onError("wake init failed")
                return false
            }

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                runCatching { rec.close() }
                onError("mic unavailable")
                return false
            }
            val bufferSize = maxOf(minBuf, READ_BYTES * 4)

            val record = openAndStartRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferSize)
                ?: openAndStartRecord(MediaRecorder.AudioSource.MIC, bufferSize)

            if (record == null) {
                runCatching { rec.close() }
                onError("wake mic failed")
                return false
            }

            recognizer = rec
            audioRecord = record
            running.set(true)

            val thread = Thread({
                val buffer = ByteArray(READ_BYTES)
                val ringSize = SAMPLE_RATE * 3 / 2 // 1.5 seconds at 16 kHz
                val ringBuffer = ShortArray(ringSize)
                var ringPos = 0
                var ringFilled = 0
                val voiceManager = VoiceProfileManager(context)
                while (running.get()) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read <= 0) {
                        if (running.get()) Thread.sleep(10)
                        continue
                    }
                    // Append incoming PCM samples into the rolling 1.5s ring buffer
                    val sampleCount = read / 2
                    for (i in 0 until sampleCount) {
                        val lo = buffer[i * 2].toInt() and 0xFF
                        val hi = buffer[i * 2 + 1].toInt()
                        ringBuffer[ringPos] = ((hi shl 8) or lo).toShort()
                        ringPos = (ringPos + 1) % ringSize
                        if (ringFilled < ringSize) ringFilled++
                    }
                    // Ignore partialResult completely; only fire on finalized exact matches.
                    if (rec.acceptWaveForm(buffer, read)) {
                        val text = extractText(rec.result)
                        if (text in VisionConstants.WAKE_PHRASES) {
                            val recent = ShortArray(ringFilled) { idx ->
                                val src = if (ringFilled < ringSize) idx else (ringPos + idx) % ringSize
                                ringBuffer[src]
                            }
                            if (voiceManager.isVoiceMatch(recent)) {
                                running.set(false)
                                onWakeDetected()
                                break
                            }
                        }
                    }
                }
            }, "VisionWakeWord")
            recordThread = thread
            thread.start()
            return true
        }
    }

    /**
     * Synchronously stops and releases AudioRecord and closes Recognizer before returning.
     */
    fun stopSync() {
        val threadToJoin: Thread?
        synchronized(lock) {
            running.set(false)
            runCatching { audioRecord?.stop() }
            threadToJoin = recordThread
            recordThread = null
        }

        if (threadToJoin != null && threadToJoin != Thread.currentThread()) {
            runCatching { threadToJoin.join(1000) }
        }

        synchronized(lock) {
            runCatching { audioRecord?.release() }
            audioRecord = null
            runCatching { recognizer?.close() }
            recognizer = null
        }
    }

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    private fun openAndStartRecord(source: Int, bufferSize: Int): AudioRecord? {
        val candidate = runCatching {
            AudioRecord(
                source,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        }.getOrNull() ?: return null

        if (candidate.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { candidate.release() }
            return null
        }

        val started = runCatching {
            candidate.startRecording()
            candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING
        }.getOrDefault(false)

        if (!started) {
            runCatching { candidate.stop() }
            runCatching { candidate.release() }
            return null
        }
        return candidate
    }

    private fun extractText(jsonResult: String?): String {
        if (jsonResult.isNullOrBlank()) return ""
        return runCatching {
            JsonParser.parseString(jsonResult).asJsonObject
                .get("text")?.asString?.trim()?.lowercase().orEmpty()
        }.getOrDefault("")
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val READ_BYTES = 3200 // 100 ms @ 16 kHz mono 16-bit
    }
}
