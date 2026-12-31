package com.vision.assistant.tools

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.google.gson.JsonObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full on-device Video Editor powered by Android Media3 Transformer.
 * Supports trim/cut, multi-clip merge, photo-to-video slideshow, speed, rotate,
 * aspect-ratio crop (9:16, 16:9, 1:1, 4:5), mute/music mix, and text overlay.
 * Exports directly to Gallery (Movies/Vision).
 */
@OptIn(UnstableApi::class)
class VideoEditorTools(private val context: Context) {

    private val appContext = context.applicationContext
    private val photoTools = PhotoEditorTools(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var activeTransformer: Transformer? = null
    @Volatile
    private var statusState: String = "idle" // idle, exporting, done, error
    @Volatile
    private var lastOutputFile: String = ""
    @Volatile
    private var lastOutputUri: String = ""
    @Volatile
    private var lastErrorMsg: String = ""

    fun getEditStatus(): JsonObject {
        return JsonObject().apply {
            addProperty("ok", statusState != "error")
            addProperty("status", statusState)
            if (lastOutputFile.isNotEmpty()) addProperty("saved_file", lastOutputFile)
            if (lastOutputUri.isNotEmpty()) addProperty("saved_uri", lastOutputUri)
            if (lastErrorMsg.isNotEmpty()) addProperty("error_detail", lastErrorMsg)
        }
    }

    fun editVideo(
        indicesCsv: String,
        videoIndex: Int,
        nameQuery: String,
        startSec: Float,
        endSec: Float,
        speed: Float,
        rotateDeg: Int,
        aspectRatio: String,
        muteAudio: Boolean,
        musicQuery: String,
        musicIndex: Int,
        overlayText: String
    ): JsonObject {
        if (!photoTools.ensureMediaPermissions(forVideo = true)) {
            return fail("permission_denied", "Video/audio gallery permission was denied.")
        }
        val videos = photoTools.queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 30, isVideo = true)
        if (videos.isEmpty()) {
            return fail("no_videos", "No videos found in Gallery.")
        }

        val picked = if (indicesCsv.isNotBlank()) {
            indicesCsv.split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it in 1..videos.size }
                .map { videos[it - 1] }
        } else if (nameQuery.isNotBlank()) {
            listOfNotNull(videos.firstOrNull { it.name.contains(nameQuery.trim(), ignoreCase = true) })
        } else {
            val idx = (videoIndex.coerceAtLeast(1) - 1).coerceIn(0, videos.lastIndex)
            listOf(videos[idx])
        }

        if (picked.isEmpty()) {
            return fail("video_not_found", "Matching video not found in Gallery.")
        }

        val videoEffects = buildVideoEffects(rotateDeg, aspectRatio, speed, overlayText)
        val audioProcessors = buildAudioProcessors(speed)

        val clampedSpeed = speed.coerceIn(0.25f, 4.0f)
        val clipItems = picked.mapIndexed { idx, entry ->
            val mediaBuilder = MediaItem.Builder().setUri(entry.uri)
            if (idx == 0 && (startSec > 0f || endSec > startSec)) {
                val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                if (startSec > 0f) clipBuilder.setStartPositionMs((startSec * 1000f).toLong())
                if (endSec > startSec) clipBuilder.setEndPositionMs((endSec * 1000f).toLong())
                mediaBuilder.setClippingConfiguration(clipBuilder.build())
            }
            EditedMediaItem.Builder(mediaBuilder.build())
                .setRemoveAudio(muteAudio || musicQuery.isNotBlank() || musicIndex > 0)
                .setEffects(Effects(audioProcessors, videoEffects))
                .build()
        }

        val videoSeq = EditedMediaItemSequence(clipItems)
        val sequences = mutableListOf(videoSeq)

        if (musicQuery.isNotBlank() || musicIndex > 0) {
            val music = resolveAudio(musicIndex, musicQuery)
            if (music != null) {
                val totalVideoMs = estimateTotalClipDurationMs(picked, startSec, endSec, clampedSpeed)
                val musicMediaBuilder = MediaItem.Builder().setUri(music.uri)
                if (totalVideoMs > 0L) {
                    musicMediaBuilder.setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionMs(totalVideoMs)
                            .build()
                    )
                }
                val musicItem = EditedMediaItem.Builder(musicMediaBuilder.build())
                    .setRemoveVideo(true)
                    .build()
                sequences.add(EditedMediaItemSequence(listOf(musicItem)))
            }
        }

        val composition = Composition.Builder(sequences).build()
        val outName = "Vision_Video_${timestampTag()}.mp4"
        return startExport(composition, outName, "Export started for ${picked.size} clip(s).")
    }

    fun photosToVideo(
        indicesCsv: String,
        count: Int,
        secondsPerPhoto: Float,
        aspectRatio: String,
        musicQuery: String,
        musicIndex: Int,
        overlayText: String
    ): JsonObject {
        if (!photoTools.ensureMediaPermissions(forVideo = true)) {
            return fail("permission_denied", "Gallery permission was denied.")
        }
        val photos = photoTools.queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 30, isVideo = false)
        if (photos.isEmpty()) {
            return fail("no_photos", "No photos found in Gallery.")
        }

        val picked = if (indicesCsv.isNotBlank()) {
            indicesCsv.split(",")
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it in 1..photos.size }
                .map { photos[it - 1] }
                .take(10)
        } else {
            photos.take(count.coerceIn(1, minOf(10, photos.size)))
        }

        if (picked.isEmpty()) {
            return fail("photo_not_found", "Matching photos not found.")
        }

        val durationUs = (secondsPerPhoto.coerceIn(1f, 10f) * 1_000_000f).toLong()
        val videoEffects = buildVideoEffects(0, aspectRatio, 1f, overlayText)

        val photoItems = picked.map { entry ->
            val mime = appContext.contentResolver.getType(entry.uri) ?: "image/jpeg"
            val mediaItem = MediaItem.Builder()
                .setUri(entry.uri)
                .setMimeType(mime)
                .build()
            EditedMediaItem.Builder(mediaItem)
                .setDurationUs(durationUs)
                .setFrameRate(30)
                .setEffects(Effects(emptyList(), videoEffects))
                .build()
        }
        val sequences = mutableListOf(EditedMediaItemSequence(photoItems))

        if (musicQuery.isNotBlank() || musicIndex > 0) {
            val music = resolveAudio(musicIndex, musicQuery)
            if (music != null) {
                val totalReelMs = (picked.size * durationUs) / 1000L
                val musicMedia = MediaItem.Builder()
                    .setUri(music.uri)
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionMs(totalReelMs)
                            .build()
                    )
                    .build()
                val musicItem = EditedMediaItem.Builder(musicMedia)
                    .setRemoveVideo(true)
                    .build()
                sequences.add(EditedMediaItemSequence(listOf(musicItem)))
            }
        }

        val composition = Composition.Builder(sequences).build()
        val outName = "Vision_Reel_${timestampTag()}.mp4"
        return startExport(composition, outName, "Creating video slideshow from ${picked.size} photos.")
    }

    private fun startExport(composition: Composition, outName: String, startMsg: String): JsonObject {
        val tempFile = File(appContext.cacheDir, outName)
        if (tempFile.exists()) tempFile.delete()

        statusState = "exporting"
        lastOutputFile = outName
        lastOutputUri = ""
        lastErrorMsg = ""

        mainHandler.post {
            runCatching { activeTransformer?.cancel() }
            val transformer = Transformer.Builder(appContext)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        Thread {
                            val savedUri = saveVideoToGallery(tempFile, outName)
                            tempFile.delete()
                            if (savedUri != null) {
                                lastOutputUri = savedUri.toString()
                                statusState = "done"
                            } else {
                                lastErrorMsg = "Could not move video to Gallery."
                                statusState = "error"
                            }
                        }.start()
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        tempFile.delete()
                        lastErrorMsg = exportException.message ?: "Video export failed."
                        statusState = "error"
                    }
                })
                .build()
            activeTransformer = transformer
            transformer.start(composition, tempFile.absolutePath)
        }

        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("status", "exporting")
            addProperty("out_file", outName)
            addProperty("message", "$startMsg Exporting in background as $outName — wait a few seconds or call video_edit_status to check when it finishes saving to Movies/Vision.")
        }
    }

    private fun estimateTotalClipDurationMs(
        picked: List<PhotoEditorTools.MediaEntry>,
        startSec: Float,
        endSec: Float,
        speed: Float
    ): Long {
        var total = 0L
        picked.forEachIndexed { idx, entry ->
            var clipDur = if (entry.durationMs > 0L) entry.durationMs else queryDurationViaRetriever(entry.uri)
            if (clipDur <= 0L) return 0L
            if (idx == 0 && (startSec > 0f || endSec > startSec)) {
                val startMs = (startSec.coerceAtLeast(0f) * 1000f).toLong()
                val endMs = if (endSec > startSec) minOf((endSec * 1000f).toLong(), clipDur) else clipDur
                clipDur = (endMs - startMs).coerceAtLeast(500L)
            }
            total += (clipDur / speed).toLong()
        }
        return total.coerceAtLeast(500L)
    }

    private fun queryDurationViaRetriever(uri: Uri): Long {
        val mmr = MediaMetadataRetriever()
        return runCatching {
            mmr.setDataSource(appContext, uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }.getOrDefault(0L).also {
            runCatching { mmr.release() }
        }
    }

    private fun buildVideoEffects(
        rotateDeg: Int,
        aspectRatio: String,
        speed: Float,
        overlayText: String
    ): List<Effect> {
        val list = mutableListOf<Effect>()
        if (rotateDeg % 360 != 0) {
            list.add(
                ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees((rotateDeg % 360).toFloat())
                    .build()
            )
        }
        val ratio = when (aspectRatio.lowercase().trim()) {
            "9:16", "reel", "story" -> 9f / 16f
            "16:9", "youtube" -> 16f / 9f
            "1:1", "square" -> 1f
            "4:5", "portrait" -> 4f / 5f
            else -> 0f
        }
        if (ratio > 0f) {
            list.add(Presentation.createForAspectRatio(ratio, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP))
        }
        val clampedSpeed = speed.coerceIn(0.25f, 4.0f)
        if (kotlin.math.abs(clampedSpeed - 1f) > 0.05f) {
            list.add(SpeedChangeEffect(clampedSpeed))
        }
        val cleanText = overlayText.trim()
        if (cleanText.isNotEmpty()) {
            val spanned = SpannableString(cleanText.take(60)).apply {
                setSpan(ForegroundColorSpan(Color.WHITE), 0, length, 0)
            }
            list.add(OverlayEffect(ImmutableList.of(TextOverlay.createStaticTextOverlay(spanned))))
        }
        return list
    }

    private fun buildAudioProcessors(speed: Float): List<AudioProcessor> {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        if (kotlin.math.abs(clamped - 1f) <= 0.05f) return emptyList()
        val sonic = SonicAudioProcessor()
        sonic.setSpeed(clamped)
        return listOf(sonic)
    }

    private fun resolveAudio(index: Int, query: String): PhotoEditorTools.MediaEntry? {
        val songs = photoTools.queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 30, isVideo = true)
        if (songs.isEmpty()) return null
        if (query.isNotBlank()) {
            val m = songs.firstOrNull { it.name.contains(query.trim(), ignoreCase = true) }
            if (m != null) return m
        }
        val safeIdx = (index.coerceAtLeast(1) - 1).coerceIn(0, songs.lastIndex)
        return songs[safeIdx]
    }

    private fun saveVideoToGallery(srcFile: File, displayName: String): Uri? {
        if (!srcFile.exists()) return null
        val cr = appContext.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Vision")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            return runCatching {
                FileInputStream(srcFile).use { input ->
                    cr.openOutputStream(uri)?.use { out -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                cr.update(uri, values, null, null)
                uri
            }.getOrNull()
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Vision")
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, displayName)
            return runCatching {
                FileInputStream(srcFile).use { input ->
                    FileOutputStream(outFile).use { out -> input.copyTo(out) }
                }
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DATA, outFile.absolutePath)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                }
                cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: Uri.fromFile(outFile)
            }.getOrNull()
        }
    }

    private fun timestampTag(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun fail(error: String, hint: String): JsonObject = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", error)
        addProperty("hint", hint)
    }
}
