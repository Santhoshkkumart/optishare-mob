package com.example.optishare

import android.content.Context
import android.media.Image
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionHandler
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

internal data class CaptureMetadata(
    val exposureTimeNs: Long?,
    val sensitivityIso: Int?,
    val focusDistanceDiopters: Float?,
    val aeState: Int?,
    val awbState: Int?,
)

/** Stores exact packed 8-bit luma samples losslessly, gzip-compressed one image per file. */
internal class LumaFrameRecorder(
    context: Context,
    cameraId: String,
    width: Int,
    height: Int,
    fpsRange: String,
) {
    private val isRecording = AtomicBoolean(true)
    private val nextIndex = AtomicInteger()
    private val savedFrames = AtomicInteger()
    private val dropped = AtomicInteger()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val runDirectory: File
    private val csvWriter: BufferedWriter
    private val ioExecutor: ThreadPoolExecutor
    private val startRealtimeNs = android.os.SystemClock.elapsedRealtimeNanos()

    val directoryPath: String get() = runDirectory.absolutePath

    init {
        val root = context.getExternalFilesDir(null) ?: context.filesDir
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        runDirectory = File(File(root, "recordings"), "run_$timestamp").apply { check(mkdirs()) }
        csvWriter = BufferedWriter(OutputStreamWriter(FileOutputStream(File(runDirectory, "frames.csv")), Charsets.UTF_8))
        csvWriter.write("frame_index,sensor_timestamp_ns,arrival_elapsed_ns,width,height,exposure_time_ns,sensitivity_iso,focus_distance_diopters,ae_state,awb_state,file\n")
        File(runDirectory, "run.properties").writeText(
            "format=packed-gray8-gzip\n" +
                "camera_id=$cameraId\nwidth=$width\nheight=$height\nfps_range=$fpsRange\n" +
                "started_elapsed_realtime_ns=$startRealtimeNs\n" +
                "notes=Lossless 8-bit luma extracted from YUV_420_888; each frame is row-major width*height bytes before gzip.\n",
        )
        val rejected = RejectedExecutionHandler { task, executor ->
            dropped.incrementAndGet()
            executor.queue.poll()
            if (!executor.isShutdown) {
                try {
                    executor.execute(task)
                } catch (_: Exception) {
                    dropped.incrementAndGet()
                }
            }
        }
        ioExecutor = ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(4),
            { runnable -> Thread(runnable, "LightSoundRawFrameWriter") },
            rejected,
        )
        Log.i("LightSound", "raw_recording_started directory=${runDirectory.absolutePath} width=$width height=$height fps_range=$fpsRange")
    }

    fun record(image: Image, arrivalElapsedNs: Long, metadata: CaptureMetadata?) {
        if (!isRecording.get()) return
        val width = image.width
        val height = image.height
        val plane = image.planes[0]
        val source = plane.buffer.duplicate()
        val start = source.position()
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val packed = ByteArray(width * height)
        for (y in 0 until height) {
            val sourceRow = start + y * rowStride
            val targetRow = y * width
            for (x in 0 until width) packed[targetRow + x] = source.get(sourceRow + x * pixelStride)
        }
        val frameIndex = nextIndex.getAndIncrement()
        val sensorTimestampNs = image.timestamp
        ioExecutor.execute {
            try {
            val fileName = "frame_${frameIndex.toString().padStart(8, '0')}.gray.gz"
            val frameFile = File(runDirectory, fileName)
            GZIPOutputStream(FileOutputStream(frameFile), 256 * 1024).use { it.write(packed) }
            val values = listOf(
                frameIndex.toString(), sensorTimestampNs.toString(), arrivalElapsedNs.toString(),
                width.toString(), height.toString(), metadata?.exposureTimeNs?.toString().orEmpty(),
                metadata?.sensitivityIso?.toString().orEmpty(), metadata?.focusDistanceDiopters?.toString().orEmpty(),
                metadata?.aeState?.toString().orEmpty(), metadata?.awbState?.toString().orEmpty(), fileName,
            )
            csvWriter.write(values.joinToString(","))
            csvWriter.newLine()
            savedFrames.incrementAndGet()
            if (frameIndex % 30 == 0) csvWriter.flush()
            if (frameIndex % 30 == 0) Log.i("LightSound", "raw_frame_saved index=$frameIndex sensor_timestamp_ns=$sensorTimestampNs bytes=${packed.size} dropped=${dropped.get()}")
            } catch (error: Exception) {
                dropped.incrementAndGet()
                Log.e("LightSound", "raw_frame_write_failed index=$frameIndex sensor_timestamp_ns=$sensorTimestampNs", error)
            }
        }
    }

    fun stop(onStopped: (String, Int, Int) -> Unit) {
        if (!isRecording.compareAndSet(true, false)) return
        ioExecutor.shutdown()
        Thread({
            val terminated = ioExecutor.awaitTermination(2, TimeUnit.MINUTES)
            if (!terminated) {
                ioExecutor.shutdownNow()
                Log.e("LightSound", "raw_recording_writer_timeout directory=${runDirectory.absolutePath}")
            }
            runCatching { csvWriter.flush(); csvWriter.close() }
            File(runDirectory, "run.properties").appendText("captured_frames=${nextIndex.get()}\nsaved_frames=${savedFrames.get()}\ndropped_writer_frames=${dropped.get()}\n")
            Log.i("LightSound", "raw_recording_stopped captured_frames=${nextIndex.get()} saved_frames=${savedFrames.get()} dropped_writer_frames=${dropped.get()} directory=${runDirectory.absolutePath}")
            mainHandler.post { onStopped(runDirectory.absolutePath, savedFrames.get(), dropped.get()) }
        }, "LightSoundRecordingFinalizer").start()
    }
}
