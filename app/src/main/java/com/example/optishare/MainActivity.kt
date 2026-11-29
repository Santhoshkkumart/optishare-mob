package com.example.optishare

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LOG_TAG = "LightSound"
private const val PROBE_FILE_NAME = "capability-probe.txt"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialReport = runCapabilityProbe(this)

        setContent {
            var report by remember { mutableStateOf(initialReport) }
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("LightSound", style = MaterialTheme.typography.headlineMedium)
                        Text("Stage 0 · Device capability probe", style = MaterialTheme.typography.titleMedium)
                        Text("This reads camera and display capabilities. It does not open the camera.")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                startActivity(Intent(this@MainActivity, SenderActivity::class.java))
                            }) {
                                Text("Stage 3 sender")
                            }
                            Button(onClick = {
                                startActivity(Intent(this@MainActivity, ReceiverActivity::class.java))
                            }) {
                                Text("Stage 4 receiver")
                            }
                            Button(onClick = { report = runCapabilityProbe(this@MainActivity) }) {
                                Text("Run probe again")
                            }
                        }
                        Text("Saved to: ${File(filesDir, PROBE_FILE_NAME).absolutePath}")
                        Text(report, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun runCapabilityProbe(context: Context): String {
    val generatedAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())
    val lines = mutableListOf(
        "LightSound capability probe",
        "generated_at=$generatedAt",
        "device=${Build.MANUFACTURER} ${Build.MODEL}",
        "android_release=${Build.VERSION.RELEASE}",
        "sdk_int=${Build.VERSION.SDK_INT}",
        "display_note=Display type (OLED/LCD) is not reliably exposed by Android; record it manually.",
    )

    try {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraIds = manager.cameraIdList
        lines += "camera_count=${cameraIds.size}"
        cameraIds.forEach { id ->
            val characteristics = manager.getCameraCharacteristics(id)
            val facing = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                else -> "UNKNOWN"
            }
            val hardware = hardwareLevelName(characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL))
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val yuvSizes = map?.getOutputSizes(android.graphics.ImageFormat.YUV_420_888).orEmpty()
            val sizes = yuvSizes
                .sortedByDescending { it.width.toLong() * it.height }
                .joinToString { "${it.width}x${it.height}" }
            val has4k = yuvSizes.any { it.width >= 3840 && it.height >= 2160 }
            val fpsRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                .orEmpty().joinToString { "${it.lower}-${it.upper}" }
            lines += ""
            lines += "camera[$id].facing=$facing"
            lines += "camera[$id].hardware_level=$hardware"
            lines += "camera[$id].focal_lengths_mm=${characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()}"
            lines += "camera[$id].sensor_size_mm=${characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)}"
            lines += "camera[$id].yuv_420_888_sizes=$sizes"
            lines += "camera[$id].has_4k_yuv_size=$has4k"
            lines += "camera[$id].ae_fps_ranges=$fpsRanges"
            lines += "camera[$id].manual_sensor=${characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true}"
            lines += "camera[$id].ae_lock=${characteristics.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE)}"
            lines += "camera[$id].awb_lock=${characteristics.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)}"
            lines += "camera[$id].min_focus_distance_diopters=${characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)}"
            lines += "camera[$id].noise_reduction_modes=${characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.joinToString()}"
            lines += "camera[$id].edge_modes=${characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.joinToString()}"
            lines += "camera[$id].optical_stabilization_modes=${characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.joinToString()}"
        }
    } catch (error: Exception) {
        lines += "camera_probe_error=${error.javaClass.simpleName}: ${error.message}"
        Log.e(LOG_TAG, "Camera capability probe failed", error)
    }

    lines += ""
    lines += "display_modes=" + getDisplayModes(context).joinToString("; ")
    val result = lines.joinToString("\n")
    return try {
        File(context.filesDir, PROBE_FILE_NAME).writeText(result + "\n")
        Log.i(LOG_TAG, "Capability probe saved to ${File(context.filesDir, PROBE_FILE_NAME).absolutePath}")
        Log.i(LOG_TAG, "Capability probe result: ${result.replace('\n', ' ')}")
        result
    } catch (error: Exception) {
        Log.e(LOG_TAG, "Could not save capability probe", error)
        "$result\n\nSave error: ${error.message}"
    }
}

@Suppress("DEPRECATION")
private fun getDisplayModes(context: Context): List<String> {
    val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.display
    } else {
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
    }
    return display?.supportedModes?.map { mode ->
        "${mode.physicalWidth}x${mode.physicalHeight}@${mode.refreshRate}Hz"
    }.orEmpty()
}

private fun hardwareLevelName(level: Int?): String = when (level) {
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
    else -> "UNKNOWN($level)"
}
