package com.example.optishare

import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.lightsound.codec.CodecConfig
import com.lightsound.codec.FrameRenderer
import com.lightsound.protocol.EncodedSymbolPacket
import com.lightsound.protocol.LtFountainEncoder
import com.lightsound.protocol.SessionHeader
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private const val SENDER_LOG_TAG = "LightSound"
private const val MAX_INPUT_BYTES = 30 * 1024 * 1024
private const val SYMBOL_SIZE = 100
private const val HEADER_EVERY_FRAMES = 10
private val senderConfig = CodecConfig(columns = 44, rows = 44, cellPixels = 12)

class SenderActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var renderExecutor: ExecutorService? = null
    private var renderGeneration = 0
    private var nextEsi = 0L
    private var playback: SenderCarousel? = null
    private var isPlaying = false
    private var requestedFps = 15
    private var senderBrightnessPercent by mutableIntStateOf(70)
    private var currentFrameId = 0L
    private var lastPresentedNanos = 0L
    private var elapsedSeconds by mutableStateOf(0L)
    private var loopCount by mutableStateOf(0L)
    private var sessionStartNanos = 0L
    private var frameBitmap by mutableStateOf<Bitmap?>(null)
    private var selectedName by mutableStateOf<String?>(null)
    private var selectedMime by mutableStateOf<String?>(null)
    private var selectedSize by mutableStateOf<Long?>(null)
    private var selectedBytes: ByteArray? = null
    private var selectedUri: android.net.Uri? = null
    private var status by mutableStateOf("Choose a photo or video to prepare a Stage 3 carousel.")
    private var presetId by mutableStateOf(1)
    private var isPreparing by mutableStateOf(false)
    private var requestedPresetId = 1
    private var pendingVideoExport: VideoExport? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                SenderScreen(
                    name = selectedName,
                    mime = selectedMime,
                    size = selectedSize,
                    status = status,
                    playing = isPlaying,
                    preparing = isPreparing,
                    frameBitmap = frameBitmap,
                    loopCount = loopCount,
                    elapsedSeconds = elapsedSeconds,
                    presetId = presetId,
                    onPresetChange = { presetId = it },
                    brightnessPercent = senderBrightnessPercent,
                    onBrightnessChange = { senderBrightnessPercent = it },
                    onFileChosen = ::loadSelectedFile,
                    onStartRequest = { fps, preset -> showPhotosensitivityWarning(fps, preset) },
                    onStop = ::stopCarousel,
                    onBack = ::finish,
                )
            }
        }
    }

    private fun loadSelectedFile(uri: android.net.Uri) {
        stopCarousel()
        selectedUri = uri
        status = "Reading selected file…"
        Thread({
            try {
                val metadata = contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) null else {
                        val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        (if (nameIndex >= 0) cursor.getString(nameIndex) else null) to
                            (if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null)
                    }
                }
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.size().toLong() + count > MAX_INPUT_BYTES) {
                            throw IllegalArgumentException("Stage 3 currently supports files up to 30 MiB")
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: throw IllegalArgumentException("Could not open the selected file")
                val name = safeFileName(metadata?.first ?: "shared-file")
                val mime = contentResolver.getType(uri)?.takeIf(::isPrintableAsciiMime) ?: "application/octet-stream"
                require(bytes.isNotEmpty()) { "empty files cannot be sent" }
                mainHandler.post {
                    selectedName = name
                    selectedMime = mime
                    selectedSize = metadata?.second ?: bytes.size.toLong()
                    selectedBytes = bytes
                    status = "Original loaded. Choose a preset and start compression."
                    Log.i(SENDER_LOG_TAG, "sender_file_loaded name=$name mime=$mime bytes=${bytes.size}")
                }
            } catch (error: Exception) {
                mainHandler.post {
                    status = "Could not prepare file: ${error.message}"
                    Log.e(SENDER_LOG_TAG, "sender_file_load_failed", error)
                }
            }
        }, "LightSoundFileReader").start()
    }

    private fun showPhotosensitivityWarning(fps: Int, preset: Int) {
        requestedFps = fps
        requestedPresetId = preset
        // Dialog is rendered in Compose; the preference is checked by the callback below.
        if (getSharedPreferences("lightsound", MODE_PRIVATE).getBoolean("flash_warning_accepted", false)) {
            prepareAndStartCarousel(fps, preset)
        } else {
            warningRequested = true
        }
    }

    private var warningRequested by mutableStateOf(false)

    private fun acceptPhotosensitivityWarning() {
        getSharedPreferences("lightsound", MODE_PRIVATE).edit()
            .putBoolean("flash_warning_accepted", true).apply()
        warningRequested = false
        prepareAndStartCarousel(requestedFps, requestedPresetId)
    }

    private fun prepareAndStartCarousel(fps: Int, presetId: Int) {
        val original = selectedBytes ?: return
        val uri = selectedUri ?: return
        val name = selectedName ?: return
        val mime = selectedMime ?: "application/octet-stream"
        stopCarousel()
        requestedFps = fps
        requestedPresetId = presetId
        isPreparing = true
        status = "Applying ${CompressionPreset.fromId(presetId).title} preset…"
        val generation = renderGeneration
        if (mime.startsWith("image/")) {
            Thread({
                try {
                    val prepared = PhotoReencoder.encode(original, name, mime, CompressionPreset.fromId(presetId))
                    mainHandler.post {
                        if (generation == renderGeneration && isPreparing) {
                            selectedSize = original.size.toLong()
                            status = "Photo preset complete: ${original.size} → ${prepared.bytes.size} bytes."
                            Log.i(SENDER_LOG_TAG, "photo_reencode_complete original_bytes=${original.size} output_bytes=${prepared.bytes.size} selected_preset=$presetId applied_preset=${prepared.appliedPresetId}")
                            beginCarousel(prepared, fps, generation)
                        }
                    }
                } catch (error: Exception) {
                    reportPreparationFailure(error, generation)
                }
            }, "LightSoundPhotoEncoder").start()
        } else if (mime.startsWith("video/")) {
            val output = java.io.File(cacheDir, "lightsound-stage3-${SystemClock.elapsedRealtime()}.mp4")
            try {
                pendingVideoExport = VideoReencoder.start(
                    this, uri, CompressionPreset.fromId(presetId), output,
                    onComplete = { file ->
                        Thread({
                            try {
                                if (file.length() > MAX_INPUT_BYTES) throw IllegalArgumentException("compressed video exceeds the 30 MiB Stage 3 limit")
                                val encoded = file.readBytes()
                                val prepared = if (encoded.size < original.size && encoded.size <= MAX_INPUT_BYTES) {
                                    PreparedMedia(encoded, name.substringBeforeLast('.', name) + ".mp4", "video/mp4", presetId)
                                } else {
                                    PreparedMedia(original, name, mime, 0)
                                }
                                file.delete()
                                mainHandler.post {
                                    if (generation == renderGeneration && isPreparing) {
                                        status = "Video preset complete: ${original.size} → ${prepared.bytes.size} bytes."
                                        Log.i(SENDER_LOG_TAG, "video_reencode_complete original_bytes=${original.size} output_bytes=${prepared.bytes.size} selected_preset=$presetId applied_preset=${prepared.appliedPresetId}")
                                        beginCarousel(prepared, fps, generation)
                                    }
                                }
                            } catch (error: Exception) {
                                file.delete()
                                reportPreparationFailure(error, generation)
                            }
                        }, "LightSoundVideoReader").start()
                    },
                    onProgress = { percent ->
                        status = "Compressing video… $percent%"
                        Log.i(SENDER_LOG_TAG, "video_compression_progress percent=$percent")
                    },
                    onError = { error -> reportPreparationFailure(error, generation) },
                )
            } catch (error: Exception) {
                reportPreparationFailure(error, generation)
            }
        } else {
            reportPreparationFailure(IllegalArgumentException("Choose a photo or video"), generation)
        }
    }

    private fun reportPreparationFailure(error: Throwable, generation: Int) {
        mainHandler.post {
            if (generation == renderGeneration) {
                isPreparing = false
                status = "Compression failed: ${error.message}"
                Log.e(SENDER_LOG_TAG, "file_reencode_failed", error)
            }
        }
    }

    private fun beginCarousel(prepared: PreparedMedia, fps: Int, generation: Int) {
        val bytes = prepared.bytes
        val name = prepared.fileName
        val mime = prepared.mimeType
        isPreparing = false
        isPlaying = true
        status = if (prepared.appliedPresetId == 0) {
            "Transmitting selected original file; the receiver cannot signal completion. Tap Stop to end."
        } else {
            "Transmitting compressed file; the receiver cannot signal completion. Tap Stop to end."
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val brightness = (senderBrightnessPercent / 100f).coerceIn(0.3f, 1f)
        window.attributes = window.attributes.apply { screenBrightness = brightness }
        setSenderImmersive(true)
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "LightSoundFrameRenderer") }
        renderExecutor = executor
        executor.execute {
            try {
                val sessionId = SecureRandom().nextInt().toLong() and SessionHeader.U32_MAX
                val seed = SecureRandom().nextInt().toLong() and SessionHeader.U32_MAX
                val header = SessionHeader(
                    sessionId = sessionId,
                    fileSize = bytes.size.toLong(),
                    symbolSize = SYMBOL_SIZE,
                    sourceCount = if (bytes.isEmpty()) 0L else (bytes.size.toLong() + SYMBOL_SIZE - 1) / SYMBOL_SIZE,
                    fountainCodeId = SessionHeader.LT_CODE_ID,
                    codeParameterVersion = SessionHeader.CODE_PARAMETER_VERSION,
                    fountainSeed = seed,
                    compressionPresetId = prepared.appliedPresetId,
                    gridColumns = senderConfig.columns,
                    gridRows = senderConfig.rows,
                    bitsPerCell = 1,
                    borderLayoutId = 1,
                    fileName = name,
                    mimeType = mime,
                    sha256 = MessageDigest.getInstance("SHA-256").digest(bytes),
                )
                // Fail early with a readable error when the encoded metadata is too large for a frame.
                FrameRenderer.render(header.encode(), senderConfig)
                val encoder = if (bytes.isEmpty()) null else LtFountainEncoder(bytes, header)
                val carousel = SenderCarousel(header.encode(), encoder, sessionId)
                mainHandler.post {
                    if (generation != renderGeneration || !isPlaying) return@post
                    playback = carousel
                    nextEsi = 0L
                    currentFrameId = 0L
                    lastPresentedNanos = 0L
                    loopCount = 0L
                    elapsedSeconds = 0L
                    sessionStartNanos = SystemClock.elapsedRealtimeNanos()
                    status = if (prepared.appliedPresetId == 0) {
                        "Transmitting selected original file; the receiver cannot signal completion. Tap Stop to end."
                    } else {
                        "Transmitting compressed file; the receiver cannot signal completion. Tap Stop to end."
                    }
                    startShareVibration()
                    Log.i(SENDER_LOG_TAG, "carousel_started session=$sessionId fps=$fps brightness_percent=$senderBrightnessPercent symbol_size=$SYMBOL_SIZE preset_selected=$requestedPresetId preset_applied=${prepared.appliedPresetId} file_bytes=${bytes.size}")
                    updateElapsed(generation)
                    renderNext(generation)
                }
            } catch (error: Exception) {
                mainHandler.post {
                    if (generation == renderGeneration) {
                        stopCarousel()
                        status = "Could not start carousel: ${error.message}"
                        Log.e(SENDER_LOG_TAG, "carousel_start_failed", error)
                    }
                }
            }
        }
    }

    private fun renderNext(generation: Int) {
        val executor = renderExecutor ?: return
        val carousel = playback ?: return
        executor.execute {
            try {
                val frameId = currentFrameId++
                val packet = carousel.packetForFrame(frameId, nextEsi).also {
                    if (frameId % HEADER_EVERY_FRAMES != 0L) nextEsi++
                }
                val bitmap = renderPacket(packet)
                mainHandler.post {
                    if (generation != renderGeneration || !isPlaying) return@post
                    frameBitmap = bitmap
                    loopCount = nextEsi / (carousel.sourceCount.coerceAtLeast(1).toLong())
                    Choreographer.getInstance().postFrameCallback { frameTimeNanos ->
                        if (generation != renderGeneration || !isPlaying) return@postFrameCallback
                        if (lastPresentedNanos != 0L) {
                            val intervalMs = (frameTimeNanos - lastPresentedNanos) / 1_000_000.0
                            Log.i(SENDER_LOG_TAG, "display_frame session=${carousel.sessionId} frame=$frameId interval_ms=${"%.3f".format(java.util.Locale.US, intervalMs)} requested_fps=$requestedFps")
                        } else {
                            Log.i(SENDER_LOG_TAG, "display_frame session=${carousel.sessionId} frame=$frameId first=true requested_fps=$requestedFps")
                        }
                        lastPresentedNanos = frameTimeNanos
                    }
                    val delayMs = (1_000L / requestedFps).coerceAtLeast(1L)
                    mainHandler.postDelayed({ renderNext(generation) }, delayMs)
                }
            } catch (error: Exception) {
                mainHandler.post {
                    if (generation == renderGeneration) {
                        stopCarousel()
                        status = "Carousel stopped: ${error.message}"
                        Log.e(SENDER_LOG_TAG, "carousel_render_failed", error)
                    }
                }
            }
        }
    }

    private fun renderPacket(packet: ByteArray): Bitmap {
        val rendered = FrameRenderer.render(packet, senderConfig).image
        val pixels = IntArray(rendered.width * rendered.height)
        val gray = rendered.pixels()
        for (index in pixels.indices) {
            val value = gray[index].toInt() and 0xFF
            pixels[index] = (0xFF shl 24) or (value shl 16) or (value shl 8) or value
        }
        return Bitmap.createBitmap(rendered.width, rendered.height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, rendered.width, 0, 0, rendered.width, rendered.height)
        }
    }

    private fun stopCarousel() {
        val wasPlaying = isPlaying
        renderGeneration++
        isPreparing = false
        isPlaying = false
        pendingVideoExport?.transformer?.cancel()
        pendingVideoExport?.outputFile?.delete()
        pendingVideoExport = null
        playback = null
        renderExecutor?.shutdownNow()
        renderExecutor = null
        mainHandler.removeCallbacksAndMessages(null)
        frameBitmap = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        setSenderImmersive(false)
        stopShareVibration()
        if (wasPlaying) playShareCompleteBeep()
        if (selectedBytes != null) status = "Carousel stopped. Selected original file remains ready."
    }

    @Suppress("DEPRECATION")
    private fun startShareVibration() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator?.hasVibrator() == true) {
            vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 500L, 1_500L), 0))
            Log.i(SENDER_LOG_TAG, "share_feedback_vibration_started")
        }
    }

    @Suppress("DEPRECATION")
    private fun stopShareVibration() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }
        vibrator?.cancel()
    }

    private fun playShareCompleteBeep() {
        val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
        tone.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
        mainHandler.postDelayed({ tone.release() }, 300L)
        Log.i(SENDER_LOG_TAG, "share_feedback_complete_beep")
    }

    private fun updateElapsed(generation: Int) {
        mainHandler.postDelayed({
            if (generation != renderGeneration || !isPlaying) return@postDelayed
            elapsedSeconds = (SystemClock.elapsedRealtimeNanos() - sessionStartNanos) / 1_000_000_000L
            updateElapsed(generation)
        }, 1_000L)
    }

    @Suppress("DEPRECATION")
    private fun setSenderImmersive(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                if (enabled) {
                    controller.hide(WindowInsets.Type.systemBars())
                    controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    controller.show(WindowInsets.Type.systemBars())
                }
            }
        } else {
            window.decorView.systemUiVisibility = if (enabled) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else 0
        }
    }

    override fun onStop() {
        if (isPlaying || isPreparing) stopCarousel()
        super.onStop()
    }

    @Composable
    private fun SenderScreen(
        name: String?, mime: String?, size: Long?, status: String, playing: Boolean, preparing: Boolean,
        frameBitmap: Bitmap?, loopCount: Long, elapsedSeconds: Long, presetId: Int,
        onPresetChange: (Int) -> Unit,
        brightnessPercent: Int,
        onBrightnessChange: (Int) -> Unit,
        onFileChosen: (android.net.Uri) -> Unit,
        onStartRequest: (Int, Int) -> Unit,
        onStop: () -> Unit,
        onBack: () -> Unit,
    ) {
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onFileChosen(uri)
        }
        var fps by remember { mutableFloatStateOf(15f) }
        Surface(modifier = Modifier.fillMaxSize(), color = if (playing) androidx.compose.ui.graphics.Color.Black else MaterialTheme.colorScheme.background) {
            if (playing) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceEvenly,
                ) {
                    if (frameBitmap != null) {
                        Image(
                            bitmap = frameBitmap.asImageBitmap(),
                            contentDescription = "LightSound transfer frame",
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentScale = ContentScale.Fit,
                            filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
                        )
                    }
                    Text("Loop $loopCount • ${elapsedSeconds}s", color = androidx.compose.ui.graphics.Color.White)
                    Button(onClick = onStop) { Text("Stop") }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Send a file", style = MaterialTheme.typography.headlineMedium)
                    Text("Select a photo or video and choose a compression preset. The original file is kept unchanged.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { picker.launch(arrayOf("image/*", "video/*")) }, enabled = !playing) {
                            Text("Choose photo or video")
                        }
                        TextButton(onClick = onBack) { Text("Back") }
                    }
                    if (name != null) {
                        Text("File: $name")
                        Text("Type: ${mime ?: "unknown"} • Size: ${size ?: 0L} bytes")
                        Text("Estimated time at current settings: ${estimateSeconds(size ?: 0L, fps.toInt())} s (rough estimate)")
                    }
                    Text("Compression preset")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompressionPreset.values.forEach { preset ->
                            TextButton(onClick = { onPresetChange(preset.id) }, enabled = !playing && !preparing) {
                                Text(if (presetId == preset.id) "✓ ${preset.title}" else preset.title)
                            }
                        }
                    }
                    Text("Display rate: ${fps.toInt()} fps (Stage 3 conservative range: 5–15 fps)")
                    Slider(value = fps, onValueChange = { fps = it }, valueRange = 5f..15f, steps = 9)
                    Text("Screen brightness: $brightnessPercent% (lower it if the receiver preview looks washed out)")
                    Slider(
                        value = brightnessPercent.toFloat(),
                        onValueChange = { onBrightnessChange((it / 5f).toInt() * 5) },
                        valueRange = 30f..100f,
                        steps = 13,
                    )
                    Text(status, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { onStartRequest(fps.toInt(), presetId) }, enabled = name != null && !playing && !preparing) {
                        Text(if (preparing) "Preparing…" else "Compress and start")
                    }
                    Text("The one-way sender cannot tell when the receiver has enough data. Stop the carousel manually.")
                }
            }
        }
        if (warningRequested) {
            AlertDialog(
                onDismissRequest = { warningRequested = false },
                title = { Text("Photosensitivity warning") },
                text = { Text("LightSound displays rapidly changing, high-contrast patterns. Do not use it if you may be affected by flashing images. Stop if you feel unwell.") },
                confirmButton = {
                    TextButton(onClick = ::acceptPhotosensitivityWarning) { Text("I understand; continue") }
                },
                dismissButton = {
                    TextButton(onClick = { warningRequested = false }) { Text("Cancel") }
                },
            )
        }
    }

    private fun estimateSeconds(bytes: Long, fps: Int): Long =
        if (bytes <= 0L || fps <= 0) 0L else (bytes * 8.0 / (SYMBOL_SIZE * 8.0 * fps * 0.75)).toLong().coerceAtLeast(1L)

    private fun safeFileName(name: String): String = name.substringAfterLast('/').substringAfterLast('\\')
        .filter { it != '\u0000' }.ifBlank { "shared-file" }.take(200)

    private fun isPrintableAsciiMime(value: String): Boolean = value.isNotEmpty() && value.length <= 127 && value.all { it.code in 0x20..0x7E }

}

private class SenderCarousel(
    private val headerPacket: ByteArray,
    private val encoder: LtFountainEncoder?,
    val sessionId: Long,
) {
    val sourceCount: Int get() = encoder?.sourceCount ?: 1

    fun packetForFrame(frameId: Long, esi: Long): ByteArray =
        if (frameId % HEADER_EVERY_FRAMES == 0L || encoder == null) headerPacket
        else EncodedSymbolPacket(sessionId, esi, encoder.encode(esi).payload).encode()
}
