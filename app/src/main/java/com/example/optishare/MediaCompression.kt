package com.example.optishare

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.ByteArrayOutputStream
import java.io.File

internal data class PreparedMedia(
    val bytes: ByteArray,
    val fileName: String,
    val mimeType: String,
    val appliedPresetId: Int,
)

internal data class CompressionPreset(
    val id: Int,
    val title: String,
    val photoQuality: Int,
    val photoMaxDimension: Int,
    val videoMaxHeight: Int,
    val videoBitrate: Int,
) {
    companion object {
        val values = listOf(
            CompressionPreset(1, "Visually lossless", 94, 4096, Int.MAX_VALUE, 20_000_000),
            CompressionPreset(2, "Balanced", 82, 1920, 1080, 5_000_000),
            CompressionPreset(3, "Fast", 68, 1280, 720, 2_500_000),
            CompressionPreset(0, "Original", 100, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE),
        )

        fun fromId(id: Int): CompressionPreset = values.first { it.id == id }
    }
}

internal object PhotoReencoder {
    fun encode(bytes: ByteArray, fileName: String, mimeType: String, preset: CompressionPreset): PreparedMedia {
        if (preset.id == 0) return PreparedMedia(bytes, fileName, mimeType, 0)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "selected image could not be decoded" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > preset.photoMaxDimension * 2) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: throw IllegalArgumentException("selected image could not be decoded")
        val scaled = if (maxOf(bitmap.width, bitmap.height) > preset.photoMaxDimension) {
            val factor = preset.photoMaxDimension.toFloat() / maxOf(bitmap.width, bitmap.height)
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).toInt().coerceAtLeast(1), (bitmap.height * factor).toInt().coerceAtLeast(1), true)
        } else bitmap
        val output = ByteArrayOutputStream()
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        check(scaled.compress(format, preset.photoQuality, output)) { "Android image encoder failed" }
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        val encoded = output.toByteArray()
        val changed = encoded.size < bytes.size
        return if (changed) {
            PreparedMedia(encoded, fileName.substringBeforeLast('.', fileName) + ".webp", "image/webp", preset.id)
        } else {
            PreparedMedia(bytes, fileName, mimeType, 0)
        }
    }
}

internal data class VideoExport(
    val transformer: Transformer,
    val outputFile: File,
)

internal object VideoReencoder {
    fun start(
        context: Context,
        uri: Uri,
        preset: CompressionPreset,
        outputFile: File,
        onComplete: (File) -> Unit,
        onProgress: (Int) -> Unit,
        onError: (Throwable) -> Unit,
    ): VideoExport {
        outputFile.delete()
        val retriever = android.media.MediaMetadataRetriever()
        val sourceHeight = try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: preset.videoMaxHeight
        } finally {
            retriever.release()
        }
        val targetHeight = minOf(sourceHeight, preset.videoMaxHeight).coerceAtLeast(144)
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(preset.videoBitrate).build())
            .build()
        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(targetHeight))))
            .build()
        val progressHandler = Handler(Looper.getMainLooper())
        lateinit var transformer: Transformer
        val progressHolder = ProgressHolder()
        val progressPoll = object : Runnable {
            override fun run() {
                val state = transformer.getProgress(progressHolder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(progressHolder.progress)
                if (state != Transformer.PROGRESS_STATE_NOT_STARTED && state != Transformer.PROGRESS_STATE_UNAVAILABLE) {
                    progressHandler.postDelayed(this, 300L)
                }
            }
        }
        transformer = Transformer.Builder(context)
            .setEncoderFactory(encoderFactory)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    progressHandler.removeCallbacks(progressPoll)
                    Log.i("LightSound", "video_reencode_complete bytes=${outputFile.length()} video_frames=${exportResult.videoFrameCount}")
                    onComplete(outputFile)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    progressHandler.removeCallbacks(progressPoll)
                    Log.e("LightSound", "video_reencode_failed code=${exportException.errorCodeName}", exportException)
                    onError(exportException)
                }
            })
            .build()
        transformer.start(editedItem, outputFile.absolutePath)
        progressHandler.post(progressPoll)
        Log.i("LightSound", "video_reencode_started preset=${preset.title} output_height=$targetHeight bitrate=${preset.videoBitrate}")
        return VideoExport(transformer, outputFile)
    }
}
