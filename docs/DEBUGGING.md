# Debugging LightSound

## Logcat

Stage 0 uses the single Android log tag `LightSound`.

```sh
adb logcat -s LightSound
```

- `Capability probe saved ...` means the text report was written in app-private storage.
- `Capability probe result ...` is the same report flattened into one log line.
- Each `camera[ID]` line reports the facing, lens metadata, supported YUV sizes, frame-rate
  ranges, and camera controls; match rear camera IDs to physical lenses on the phone.
- `Camera capability probe failed ...` means camera metadata could not be read; the report
  includes the exception type and message.
- `Could not save capability probe ...` means device metadata was collected, but writing the
  file failed.
- Stage 1 protocol tests run on the JVM and report through Gradle test output, not Android
  Logcat. The round-trip test prints valid-symbol overhead and channel impairment counts.

## Android Studio debugger

For the Stage 0 probe, open `app/src/main/java/com/example/optishare/MainActivity.kt`, set a
breakpoint in `runCapabilityProbe`, select the `app` configuration, and choose **Debug**. The
probe runs at app startup; inspect `lines` before it is saved.

For Stage 1, open `protocol/src/test/kotlin/com/lightsound/protocol/FountainRoundTripTest.kt`
or `SessionHeaderTest.kt` and use Android Studio's gutter Debug action. Useful breakpoints are
`SessionHeader.decode`, `EncodedSymbolPacket.decode`, `Crc32.calculate`, and
`LtFountainDecoder.addPacket` / `peel`. No screen-image decoder or recorded-frame workflow
exists yet; those belong to later stages.

## Recording and pulling data

Stage 0 does not capture camera frames. Its capability report is saved at:

```text
/data/data/com.example.optishare/files/capability-probe.txt
```

Read it over ADB without changing permissions:

```sh
adb shell run-as com.example.optishare cat files/capability-probe.txt
```

Raw camera frame recording, timestamps, CSV export, and `adb pull` instructions for those
artifacts will be added with the receiver recording stage. Stage 1 has no camera data.

## Lab debug overlay

Lab mode and the overlay are later-stage work. The intended overlay will show detected screen
corners, grid, classified cells, and per-frame ID plus clean/mixed state. It is not available
in Stage 0.

## Troubleshooting

| Symptom | Likely cause | Check first |
|---|---|---|
| No camera entries | Camera service failed or device exposes no camera metadata | Read the `camera_probe_error` line and `adb logcat -s LightSound` |
| Camera doesn't show 4K YUV | That camera does not advertise the requested YUV size | Check each camera's `yuv_420_888_sizes` in the report |
| 4K listed but 30 fps absent | Device advertises size/rate separately or has no matching mode | Compare YUV sizes and AE FPS ranges; Stage 0 does not prove a combined 4K/30 stream |
| Camera FPS differs during capture | Automatic frame-rate selection or lighting changes | Stage 0 reports advertised ranges only; actual timestamped capture is later work |
| FPS drifts on sender | Adaptive refresh or system mode changes | Compare reported display modes; actual presentation intervals are later-stage logging |
| Display type is unknown | Android does not reliably report OLED/LCD | Record the panel type manually |
| Probe file missing | App data cleared or write failed | Run the probe again and check the save error in the UI/log |
| No screen detected / frame ID errors / mixed frames | Decoder is not implemented yet | These are not Stage 0 behaviors; later check alignment, exposure, IDs, and timestamps |
| Color misclassification / low goodput | Decoder and transfer are not implemented yet | These are not measurable until later stages |
| Thermal throttling | Long high-load camera processing | Not measurable in Stage 0; later record device temperature/performance during runs |
| Refresh rate not fixed | System adaptive refresh | Stage 0 only lists modes; later verify measured display intervals |

## Performance profiling

Use Android Studio **View > Tool Windows > Profiler**, select the connected app process, and
inspect CPU and memory while running the probe. Stage 0 and Stage 1 do not process camera
frames, so there is no per-frame decode budget to measure. The later receiver target is about
33 ms per frame at
30 fps; profile after the ROI decoder exists and count dropped frames as well as average time.
