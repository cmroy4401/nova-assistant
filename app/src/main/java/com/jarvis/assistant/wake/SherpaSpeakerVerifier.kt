package com.jarvis.assistant.wake

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Wrapper around sherpa-onnx SpeakerEmbeddingExtractor (wespeaker_en_voxceleb_CAM++.onnx).
 * Uses reflection so it compiles cleanly even when the AAR is downloaded only at CI build time.
 * Falls back gracefully (returns null) if the native model or AAR is unavailable.
 */
object SherpaSpeakerVerifier {

    private const val MODEL_ASSET_NAME = "speaker_model.onnx"
    private const val SAMPLE_RATE = 16_000

    @Volatile
    private var extractorInstance: Any? = null

    @Volatile
    private var initAttempted = false

    fun isAvailable(context: Context): Boolean {
        return getOrInitExtractor(context) != null
    }

    /**
     * Extracts a neural speaker embedding from 16 kHz mono 16-bit PCM samples.
     * Returns null if sherpa-onnx or speaker_model.onnx is not available.
     */
    fun extractEmbedding(context: Context, samples: ShortArray): FloatArray? {
        if (samples.size < SAMPLE_RATE / 4) return null
        val extractor = getOrInitExtractor(context) ?: return null
        return try {
            val createStreamMethod = extractor.javaClass.getMethod("createStream")
            val stream = createStreamMethod.invoke(extractor) ?: return null

            val floatSamples = FloatArray(samples.size) { i -> samples[i] / 32768.0f }
            val acceptWaveformMethod = stream.javaClass.getMethod(
                "acceptWaveform",
                FloatArray::class.java,
                Int::class.javaPrimitiveType
            )
            acceptWaveformMethod.invoke(stream, floatSamples, SAMPLE_RATE)

            val inputFinishedMethod = stream.javaClass.getMethod("inputFinished")
            inputFinishedMethod.invoke(stream)

            val isReadyMethod = extractor.javaClass.getMethod("isReady", stream.javaClass)
            val ready = isReadyMethod.invoke(extractor, stream) as? Boolean ?: false
            if (!ready) return null

            val computeMethod = extractor.javaClass.getMethod("compute", stream.javaClass)
            val embedding = computeMethod.invoke(extractor, stream) as? FloatArray
            runCatching { stream.javaClass.getMethod("release").invoke(stream) }
            embedding
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrInitExtractor(context: Context): Any? {
        extractorInstance?.let { return it }
        if (initAttempted) return null
        synchronized(this) {
            extractorInstance?.let { return it }
            if (initAttempted) return null
            initAttempted = true
            return try {
                val modelFile = ensureModelCopied(context) ?: return null
                val configCls = Class.forName("com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig")
                val config = configCls.getDeclaredConstructor().newInstance()
                runCatching {
                    configCls.getMethod("setModel", String::class.java).invoke(config, modelFile.absolutePath)
                }.onFailure {
                    configCls.getField("model").set(config, modelFile.absolutePath)
                }
                runCatching {
                    configCls.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(config, 2)
                }
                val extractorCls = Class.forName("com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor")
                val ctor = extractorCls.getDeclaredConstructor(
                    android.content.res.AssetManager::class.java,
                    configCls
                )
                val instance = ctor.newInstance(null, config)
                extractorInstance = instance
                instance
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun ensureModelCopied(context: Context): File? {
        val outFile = File(context.filesDir, MODEL_ASSET_NAME)
        if (outFile.exists() && outFile.length() > 1_000_000L) {
            return outFile
        }
        return try {
            context.assets.open(MODEL_ASSET_NAME).use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            if (outFile.exists() && outFile.length() > 1_000_000L) outFile else null
        } catch (_: Throwable) {
            null
        }
    }
}
