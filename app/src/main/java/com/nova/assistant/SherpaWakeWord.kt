package com.nova.assistant

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 24x7 offline wake-word detector ("Hey Nova" / "Nova") powered by sherpa-onnx.
 * Zero restarts, zero API key, runs completely on-device.
 */
class SherpaWakeWord(
    private val context: Context,
    private val onWakeWordDetected: (String) -> Unit
) {

    private var kws: KeywordSpotter? = null
    private var audioRecord: AudioRecord? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running.get()) return true
        return try {
            val modelDir = "sherpa-onnx"
            val transducer = OnlineTransducerModelConfig(
                encoder = "$modelDir/encoder.int8.onnx",
                decoder = "$modelDir/decoder.onnx",
                joiner = "$modelDir/joiner.int8.onnx"
            )
            val modelConfig = OnlineModelConfig(
                transducer = transducer,
                tokens = "$modelDir/tokens.txt",
                modelType = "zipformer2",
                numThreads = 2,
                debug = false
            )
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = modelConfig,
                keywordsFile = "$modelDir/keywords.txt",
                keywordsScore = 1.5f,
                keywordsThreshold = 0.25f
            )

            kws = KeywordSpotter(assetManager = context.assets, config = config)
            NovaLogger.log("SHERPA", "KeywordSpotter initialized OK")

            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf.coerceAtLeast(3200) * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                NovaLogger.log("SHERPA", "AudioRecord init failed")
                return false
            }

            audioRecord = recorder
            running.set(true)
            recorder.startRecording()

            workerThread = Thread {
                val stream = kws?.createStream() ?: return@Thread
                val shortBuf = ShortArray(1600) // 100ms at 16kHz
                val floatBuf = FloatArray(1600)
                while (running.get()) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read > 0) {
                        for (i in 0 until read) {
                            floatBuf[i] = shortBuf[i] / 32768.0f
                        }
                        stream.acceptWaveform(floatBuf.copyOf(read), sampleRate)
                        while (kws?.isReady(stream) == true) {
                            kws?.decode(stream)
                            val result = kws?.getResult(stream)?.keyword ?: ""
                            if (result.isNotBlank()) {
                                NovaLogger.log("SHERPA", "Detected keyword: $result")
                                kws?.reset(stream)
                                onWakeWordDetected(result)
                            }
                        }
                    }
                }
                stream.release()
            }.also { it.start() }

            true
        } catch (e: Exception) {
            NovaLogger.log("SHERPA", "Start error: ${e.message}")
            stop()
            false
        }
    }

    fun stop() {
        running.set(false)
        try {
            audioRecord?.stop()
        } catch (_: Exception) {}
        try {
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
        workerThread = null
        try {
            kws?.release()
        } catch (_: Exception) {}
        kws = null
    }
}
