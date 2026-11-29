package com.example.optishare

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.graphics.ImageFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private const val RECEIVER_TAG = "LightSound"
private val TARGET_STREAM_SIZE = Size(3840, 2160)
private const val SETTLE_TIME_MS = 1_500L

class ReceiverActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var previewView: PreviewView
    private var cameraProvider: ProcessCameraProvider? = null
    private var providerStarting = false
    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var analysisExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "LightSoundCameraAnalysis") }
    private var permissionGranted by mutableStateOf(false)
    private var receiverStatus by mutableStateOf("Opening rear camera…")
    private var activeStream by mutableStateOf("Waiting for camera stream")
    private var recording by mutableStateOf(false)
    private var streamReady by mutableStateOf(false)
    private var recordingPath by mutableStateOf<String?>(null)
    private var recordFrames = 0L
    private var recordFramesSeen = 0L
    @Volatile private var recorder: LumaFrameRecorder? = null
    private val captureMetadata = ConcurrentHashMap<Long, CaptureMetadata>()
    private var selectedCameraId: String? = null
    private var selectedCameraInfo: Camera2CameraInfo? = null
    private var selectedFpsRange = Range(30, 30)
    private var attemptSizes: List<Size> = emptyList()
    private var attemptIndex = 0
    private var lastFrameTimestampNs = 0L
    private var streamFrames = 0L
    private var settleGeneration = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        setContent {
            MaterialTheme {
                ReceiverScreen(
                    previewView = previewView,
                    permissionGranted = permissionGranted,
                    status = receiverStatus,
                    stream = activeStream,
                    recording = recording,
                    streamReady = streamReady,
                    recordingPath = recordingPath,
                    recordFrames = recordFrames,
                    onPermissionResult = ::onPermissionResult,
                    onRecordToggle = { if (recording) stopRecording() else startRecording() },
                    onBack = ::finish,
                )
            }
        }
    }

    private fun onPermissionResult(granted: Boolean) {
        permissionGranted = granted
        if (granted) startCameraProvider() else receiverStatus = "Camera permission is required to receive."
    }

    private fun startCameraProvider() {
        if (!permissionGranted || cameraProvider != null || providerStarting) return
        providerStarting = true
        receiverStatus = "Opening rear main camera…"
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                providerStarting = false
                configureCameraAndBind()
            } catch (error: Exception) {
                providerStarting = false
                receiverStatus = "Camera startup failed: ${error.message}"
                Log.e(RECEIVER_TAG, "receiver_provider_failed", error)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun configureCameraAndBind() {
        val provider = cameraProvider ?: return
        val candidates = provider.availableCameraInfos.mapNotNull { info ->
            runCatching {
                val camera2Info = Camera2CameraInfo.from(info)
                val facing = camera2Info.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                if (facing != CameraCharacteristics.LENS_FACING_BACK) return@mapNotNull null
                val id = camera2Info.cameraId
                val chars = camera2Info.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = chars?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().toList()
                if (sizes.isEmpty()) return@mapNotNull null
                val sensorPixels = camera2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                Triple(id, sizes, sensorPixels?.width?.toLong()?.times(sensorPixels.height) ?: 0L)
            }.getOrNull()
        }.sortedByDescending { it.third }
        val chosen = candidates.firstOrNull()
        if (chosen == null) {
            receiverStatus = "No rear camera supports YUV_420_888."
            Log.e(RECEIVER_TAG, "receiver_no_back_camera")
            return
        }
        selectedCameraId = chosen.first
        val info = provider.availableCameraInfos.first { Camera2CameraInfo.from(it).cameraId == chosen.first }
        val camera2Info = Camera2CameraInfo.from(info)
        selectedCameraInfo = camera2Info
        val characteristics = camera2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            .orEmpty().toList()
        selectedFpsRange = chooseFpsRange(characteristics)
        if (characteristics.isEmpty()) {
            Log.w(RECEIVER_TAG, "receiver_fps_ranges_unavailable camera_id=${chosen.first} requested=$selectedFpsRange")
        }
        val yuvSizes = chosen.second
        attemptSizes = listOf(TARGET_STREAM_SIZE, Size(1920, 1080), Size(1280, 720))
            .filter { target -> yuvSizes.any { it.width >= target.width && it.height >= target.height } }
            .distinct()
        if (attemptSizes.isEmpty()) attemptSizes = listOf(yuvSizes.maxBy { it.width.toLong() * it.height })
        attemptIndex = 0
        Log.i(RECEIVER_TAG, "receiver_camera_selected id=${chosen.first} pixel_array=${camera2Info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)} focal_lengths_mm=${camera2Info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.contentToString()} yuv_sizes=${yuvSizes.sortedByDescending { it.width.toLong() * it.height }.take(8).joinToString { "${it.width}x${it.height}" }} fps_ranges=${characteristics.joinToString()} target_fps_range=$selectedFpsRange")
        if (selectedFpsRange != Range(30, 30)) {
            Log.w(RECEIVER_TAG, "receiver_fps_fallback target=30 selected=$selectedFpsRange")
        }
        bindNextSize()
    }

    private fun bindNextSize() {
        val provider = cameraProvider ?: return
        if (attemptIndex >= attemptSizes.size) {
            receiverStatus = "CameraX could not bind preview plus YUV analysis at supported sizes."
            Log.e(RECEIVER_TAG, "receiver_all_stream_sizes_failed tried=${attemptSizes.joinToString()}")
            return
        }
        provider.unbindAll()
        val requestedSize = attemptSizes[attemptIndex]
        receiverStatus = "Starting ${requestedSize.width}×${requestedSize.height} camera stream…"
        try {
            val previewBuilder = Preview.Builder()
            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, selectedFpsRange)
                .setCaptureRequestOption(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                .setSessionCaptureCallback(captureCallback)
            val cameraCharacteristics = selectedCameraInfo
            val noiseModes = cameraCharacteristics?.getCameraCharacteristic(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: intArrayOf()
            val edgeModes = cameraCharacteristics?.getCameraCharacteristic(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
            val oisModes = cameraCharacteristics?.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()
            val eisModes = cameraCharacteristics?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: intArrayOf()
            if (CaptureRequest.NOISE_REDUCTION_MODE_OFF in noiseModes) {
                Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
            }
            if (CaptureRequest.EDGE_MODE_OFF in edgeModes) {
                Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            }
            if (CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_OFF in oisModes) {
                Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            }
            if (CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF in eisModes) {
                Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            }
            val preview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val analysisBuilder = ImageAnalysis.Builder()
                .setTargetResolution(requestedSize)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            Camera2Interop.Extender(analysisBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, selectedFpsRange)
                .setCaptureRequestOption(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            val nextAnalysis = analysisBuilder.build()
            nextAnalysis.setAnalyzer(analysisExecutor, ::analyzeImage)

            val selector = CameraSelector.Builder().addCameraFilter { infos ->
                infos.filter { Camera2CameraInfo.from(it).cameraId == selectedCameraId }
            }.build()
            val bound = provider.bindToLifecycle(this as LifecycleOwner, selector, preview, nextAnalysis)
            analysis = nextAnalysis
            camera = bound
            attemptIndex++
            receiverStatus = "Camera open. Let exposure and focus settle…"
            activeStream = "Requested ${requestedSize.width}×${requestedSize.height} at $selectedFpsRange fps range"
            val generation = ++settleGeneration
            mainHandler.postDelayed({ if (generation == settleGeneration) lockCameraAfterSettle(bound) }, SETTLE_TIME_MS)
            Log.i(RECEIVER_TAG, "receiver_stream_bound camera_id=$selectedCameraId requested_size=${requestedSize.width}x${requestedSize.height} fps_range=$selectedFpsRange attempt=$attemptIndex")
        } catch (error: Exception) {
            Log.w(RECEIVER_TAG, "receiver_stream_bind_failed size=${requestedSize.width}x${requestedSize.height}; trying fallback", error)
            attemptIndex++
            bindNextSize()
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            if (captureMetadata.size > 180) captureMetadata.clear()
            captureMetadata[timestamp] = CaptureMetadata(
                exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                sensitivityIso = result.get(CaptureResult.SENSOR_SENSITIVITY),
                focusDistanceDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE),
                aeState = result.get(CaptureResult.CONTROL_AE_STATE),
                awbState = result.get(CaptureResult.CONTROL_AWB_STATE),
            )
        }
    }

    private fun analyzeImage(image: ImageProxy) {
        try {
            val timestamp = image.imageInfo.timestamp
            if (lastFrameTimestampNs != 0L && timestamp > lastFrameTimestampNs) {
                val currentFps = 1_000_000_000.0 / (timestamp - lastFrameTimestampNs)
                streamFrames++
                if (streamFrames % 30L == 0L) {
                    Log.i(RECEIVER_TAG, "receiver_frame index=$streamFrames sensor_timestamp_ns=$timestamp interval_fps=${String.format(java.util.Locale.US, "%.2f", currentFps)} size=${image.width}x${image.height} recording=${recorder != null}")
                }
            } else {
                streamFrames = 1L
                Log.i(RECEIVER_TAG, "receiver_stream_actual_size width=${image.width} height=${image.height} target=${TARGET_STREAM_SIZE.width}x${TARGET_STREAM_SIZE.height}")
                activeAnalysisSize = Size(image.width, image.height)
                mainHandler.post {
                    streamReady = true
                    activeStream = "Actual stream ${image.width}×${image.height}; selected FPS range $selectedFpsRange"
                }
                if (image.width != TARGET_STREAM_SIZE.width || image.height != TARGET_STREAM_SIZE.height) {
                    Log.w(RECEIVER_TAG, "receiver_resolution_fallback target=${TARGET_STREAM_SIZE.width}x${TARGET_STREAM_SIZE.height} actual=${image.width}x${image.height} reason=CameraX_stream_combination_or_device_limit")
                }
            }
            lastFrameTimestampNs = timestamp
            val metadata = captureMetadata.remove(timestamp)
            recorder?.let { activeRecorder ->
                val mediaImage = image.image ?: return
                activeRecorder.record(mediaImage, SystemClock.elapsedRealtimeNanos(), metadata)
                recordFramesSeen++
                if (recordFramesSeen % 30L == 0L) mainHandler.post { recordFrames = recordFramesSeen }
            }
        } catch (error: Exception) {
            Log.e(RECEIVER_TAG, "receiver_image_processing_failed", error)
        } finally {
            image.close()
        }
    }

    private fun lockCameraAfterSettle(bound: Camera) {
        try {
            val camera2Info = Camera2CameraInfo.from(bound.cameraInfo)
            val characteristics = camera2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
            val awbAvailable = camera2Info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
            val options = CaptureRequestOptions.Builder()
            if (characteristics) options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
            if (awbAvailable) options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
            val control = Camera2CameraControl.from(bound.cameraControl)
            control.setCaptureRequestOptions(options.build())
            val point = previewView.meteringPointFactory.createPoint(previewView.width / 2f, previewView.height / 2f)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).disableAutoCancel().build()
            bound.cameraControl.startFocusAndMetering(action).addListener({
                Log.i(RECEIVER_TAG, "receiver_controls_locked ae=$characteristics awb=$awbAvailable af=true exposure_settle_ms=$SETTLE_TIME_MS")
                receiverStatus = "Camera ready. Align the sender pattern inside the outline."
            }, ContextCompat.getMainExecutor(this))
        } catch (error: Exception) {
            receiverStatus = "Camera preview active; some locks are unavailable."
            Log.w(RECEIVER_TAG, "receiver_lock_request_failed", error)
        }
    }

    private fun startRecording() {
        val cameraId = selectedCameraId ?: run {
            receiverStatus = "Wait for the camera stream before recording."
            return
        }
        val size = activeAnalysisSize ?: run {
            receiverStatus = "Waiting for the first camera frame."
            return
        }
        val active = Camera2CameraInfo.from(camera!!.cameraInfo).getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val fpsText = active.firstOrNull { it == selectedFpsRange }?.toString() ?: selectedFpsRange.toString()
        recorder = try {
            LumaFrameRecorder(this, cameraId, size.width, size.height, fpsText).also {
                recording = true
                recordingPath = it.directoryPath
                recordFrames = 0L
                recordFramesSeen = 0L
                receiverStatus = "Recording lossless luma frames with sensor timestamps…"
            }
        } catch (error: Exception) {
            receiverStatus = "Could not start recording: ${error.message}"
            Log.e(RECEIVER_TAG, "receiver_recording_start_failed", error)
            null
        }
    }

    private fun stopRecording() {
        val current = recorder ?: return
        recorder = null
        recording = false
        receiverStatus = "Flushing recorded frames and timestamps…"
        current.stop { directory, saved, dropped ->
            recordingPath = directory
            recordFrames = saved.toLong()
            receiverStatus = "Saved $saved raw camera frames. Writer dropped $dropped frames."
        }
    }

    @Volatile private var activeAnalysisSize: Size? = null

    private fun chooseFpsRange(ranges: List<Range<Int>>): Range<Int> {
        if (ranges.isEmpty()) return Range(30, 30)
        return ranges.firstOrNull { it.lower == 30 && it.upper == 30 }
            ?: ranges.filter { it.lower <= 30 && it.upper >= 30 }.minByOrNull { it.upper - it.lower }
            ?: ranges.filter { it.upper <= 30 }.maxByOrNull { it.upper }
            ?: ranges.maxBy { it.upper }
    }

    override fun onResume() {
        super.onResume()
        if (permissionGranted) startCameraProvider()
    }

    override fun onPause() {
        if (recording) stopRecording()
        cameraProvider?.unbindAll()
        cameraProvider = null
        providerStarting = false
        camera = null
        analysis = null
        selectedCameraId = null
        selectedCameraInfo = null
        activeAnalysisSize = null
        streamReady = false
        lastFrameTimestampNs = 0L
        settleGeneration++
        super.onPause()
    }

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        analysisExecutor.shutdownNow()
        super.onDestroy()
    }

    @Composable
    private fun ReceiverScreen(
        previewView: PreviewView,
        permissionGranted: Boolean,
        status: String,
        stream: String,
        recording: Boolean,
        streamReady: Boolean,
        recordingPath: String?,
        recordFrames: Long,
        onPermissionResult: (Boolean) -> Unit,
        onRecordToggle: () -> Unit,
        onBack: () -> Unit,
    ) {
        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), onPermissionResult)
        LaunchedEffect(Unit) {
            if (!permissionGranted) permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        Surface(modifier = Modifier.fillMaxSize(), color = androidx.compose.ui.graphics.Color.Black) {
            Box(modifier = Modifier.fillMaxSize()) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize(),
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val left = size.width * 0.08f
                    val top = size.height * 0.20f
                    val width = size.width * 0.84f
                    val height = size.height * 0.46f
                    drawRoundRect(
                        color = androidx.compose.ui.graphics.Color.Green,
                        topLeft = Offset(left, top),
                        size = ComposeSize(width, height),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(18f, 18f),
                        style = Stroke(width = 4f, cap = StrokeCap.Round),
                    )
                }
                Column(
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xAA000000)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Receive", style = MaterialTheme.typography.headlineSmall, color = androidx.compose.ui.graphics.Color.White)
                    Text(status, color = androidx.compose.ui.graphics.Color.White)
                    Text(stream, style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color.White)
                    Text("Stage 4 records raw camera frames only; it does not detect symbols or receive the file live.", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color.White)
                }
                Row(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xCC000000)).padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(onClick = onRecordToggle, enabled = permissionGranted && streamReady) {
                        Text(if (recording) "Stop recording" else "Record raw frames")
                    }
                    Button(onClick = onBack) { Text("Back") }
                    Column {
                        Text(if (recording) "Frames captured: $recordFrames" else "Frames saved: $recordFrames", color = androidx.compose.ui.graphics.Color.White)
                        if (recordingPath != null) Text(recordingPath, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
