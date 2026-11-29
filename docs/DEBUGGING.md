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
- Stage 1 protocol and Stage 2 codec tests run on the JVM and report through Gradle test output,
  not Android Logcat. The protocol round-trip prints valid-symbol overhead and channel
  impairment counts. Codec tests print synthetic image cell-error counts.

## Android Studio debugger

For the Stage 0 probe, open `app/src/main/java/com/example/optishare/MainActivity.kt`, set a
breakpoint in `runCapabilityProbe`, select the `app` configuration, and choose **Debug**. The
probe runs at app startup; inspect `lines` before it is saved.

For Stage 1, open `protocol/src/test/kotlin/com/lightsound/protocol/FountainRoundTripTest.kt`
or `SessionHeaderTest.kt` and use Android Studio's gutter Debug action. Useful breakpoints are
`SessionHeader.decode`, `EncodedSymbolPacket.decode`, `Crc32.calculate`, and
`LtFountainDecoder.addPacket` / `peel`.

For Stage 2, debug `codec/src/test/kotlin/com/lightsound/codec/FrameRoundTripTest.kt` or
`CellErrorCurveTest.kt`. Useful breakpoints are `FrameRenderer.render`, `FrameDecoder.decode`,
`FrameDecoder.locateFinder`, `Homography.map`, and the functions in
`SyntheticImageTransforms`. The tests generate all images in memory; they do not use camera data.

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
artifacts will be added with the receiver recording stage. Stages 1 and 2 have no camera data;
Stage 2 synthetic images are not saved as files by the tests.

## Lab debug overlay

Lab mode and the overlay are later-stage work. The intended overlay will show detected screen
corners, grid, classified cells, and per-frame ID plus clean/mixed state. It is not available
in the app yet. The Stage 2 decoder exposes sampled bits and finder confidence to JVM tests only.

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
| Synthetic codec test cannot locate a finder | Image distortion exceeds the current synthetic search range | Reproduce with `FrameRoundTripTest`; inspect the transform parameters and finder scores |
| Synthetic cell errors increase with noise | The cell sampler has less contrast at that noise level | Compare the printed error rate and sampled bits in `CellErrorCurveTest` |
| Real screen not detected / frame ID errors / mixed frames | Camera capture and real-frame localization are not implemented | Stage 2 exercises synthetic images only |
| Color misclassification / low goodput | Color rendering and end-to-end transfer are not implemented | These are not measurable in Stage 2 |
| Thermal throttling | Long high-load camera processing | Not measurable in Stage 0; later record device temperature/performance during runs |
| Refresh rate not fixed | System adaptive refresh | Stage 0 only lists modes; later verify measured display intervals |

## Performance profiling

Use Android Studio **View > Tool Windows > Profiler**, select the connected app process, and
inspect CPU and memory while running the probe. Stage 2's decoder runs in JVM tests and is not
connected to the app or camera, so its processing time is not a phone performance measurement.
The later receiver target is about 33 ms per frame at 30 fps; profile after the camera ROI
decoder exists and count dropped frames as well as average time.
