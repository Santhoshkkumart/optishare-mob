# Debugging LightSound

## Logcat

Android app logs use the single tag `LightSound`.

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
- `sender_file_loaded` reports the picked file name, MIME type, and input size.
- `photo_reencode_complete` and `video_reencode_complete` report before/after size and selected
  versus applied preset. If output is not smaller, the original is used (applied preset ID 0).
- `video_compression_progress` reports Media3 export progress; `video_reencode_failed` reports
  a platform decoder, encoder, or container error.
- `carousel_started` reports session, requested FPS, symbol size, and applied preset.
- `display_frame` records each visible frame interval and requested FPS. Compare the intervals
  with `1000 / requested_fps` to check timing and jitter.
- `share_feedback_vibration_started` and `share_feedback_complete_beep` mark the sender's
  in-progress and stopped feedback. A system vibration or notification-audio policy may suppress
  either effect.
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

For Stage 3, open `app/src/main/java/com/example/optishare/SenderActivity.kt` and
`MediaCompression.kt`. Set breakpoints in `loadSelectedFile`, `PhotoReencoder.encode`,
`VideoReencoder.start`, `beginCarousel`, `SenderCarousel.packetForFrame`, and `renderPacket`.
Run the `app` configuration on a phone from Android Studio and use `adb logcat -s LightSound`.
The `display_frame` intervals are sender timing evidence; refresh mode or device load can change
the measured rate from the selected rate.

For Stage 4, open `app/src/main/java/com/example/optishare/ReceiverActivity.kt` and
`LumaFrameRecorder.kt`. Useful breakpoints are `configureCameraAndBind`, `bindNextSize`,
`lockCameraAfterSettle`, `analyzeImage`, `LumaFrameRecorder.record`, and `stop`. Logs include
`receiver_camera_selected`, `receiver_stream_bound`, `receiver_stream_actual_size`,
`receiver_resolution_fallback`, `receiver_frame`, and `raw_recording_stopped`. The CSV sensor
timestamp comes from the image; `arrival_elapsed_ns` records when analysis received it. Capture
metadata is matched by sensor timestamp and may be blank when no corresponding result arrives.

To debug offline decoding, open
`codec/src/main/kotlin/com/lightsound/codec/OfflineRecordingDecoder.kt` and set breakpoints in
`readFrameRows`, `readGrayFrame`, `resizeRoi`, `FrameDecoder.decode`, and
`LtFountainDecoder.addPacket`. A completed decode must print `file_hash=OK`; build success alone
does not validate decoding from a real recording.

## Recording and pulling data

The capability report is saved at:

```text
/data/data/com.example.optishare/files/capability-probe.txt
```

Read it over ADB without changing permissions:

```sh
adb shell run-as com.example.optishare cat files/capability-probe.txt
```

Stage 4 recordings are saved in app-specific external storage, normally:

```text
/sdcard/Android/data/com.example.optishare/files/recordings/run_YYYYMMDD_HHMMSS_SSS/
```

If unavailable, the app uses its private `files/recordings` directory. Each frame is gzip
compressed packed 8-bit luma; `frames.csv` maps filenames to sensor timestamps, elapsed arrival
time, dimensions, and available exposure/focus/AE/AWB metadata. `run.properties` records camera
ID, requested size/FPS range, and writer drop count. Pull a recording with:

```sh
adb pull /sdcard/Android/data/com.example.optishare/files/recordings ./recordings
```

Keep captures short because full-resolution luma uses substantial storage. A nonzero
`dropped_writer_frames` means the writer could not keep up; frame indexes may have gaps. The
offline decoder currently needs a manually supplied ROI and does not locate or de-skew the
screen automatically or decode in real time.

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
| Receiver preview is black | Permission denied, camera in use, or camera startup/bind failed | Check `receiver_provider_failed`, `receiver_stream_bind_failed`, and camera permission |
| Receiver preview is smaller than 4K | CameraX stream combination or device limit | Check `receiver_resolution_fallback` and actual stream dimensions |
| Exposure/focus does not settle or lock | Device lacks AE/AWB lock or metering failed | Check `receiver_controls_locked` or `receiver_lock_request_failed`; inspect saved metadata when available |
| Recording has gaps or stops early | Writer backlog, low storage, or app lifecycle interruption | Check `dropped_writer_frames`, recorder errors, and available storage; shorten capture |
| CSV references missing frame files | Writer failed after queueing or recording was interrupted | Compare `.gray.gz` files with CSV rows and inspect recording stop logs |
| Offline decoder cannot find corner finders | ROI includes surroundings, cuts off corners, or wrong profile | Tighten `--roi` to code edges and match columns, rows, and cell-pixels |
| Offline decode has many frame failures | Blur, perspective, transition frames, small code, or wrong ROI | Fix alignment/light, use 15 fps display, and inspect failed frame indexes |
| Offline decoder does not finish | Too few symbols, missing header, dropped frames, or short recording | Record longer with session headers repeating and check CSV frame count/gaps |
| Offline decode fails protocol/hash validation | Corrupt payload or incompatible sender profile | Keep the capture and verify it came from the matching Stage 3 build/profile |
| FPS drifts on sender | Adaptive refresh or system mode changes | Compare reported display modes; actual presentation intervals are later-stage logging |
| Photo compression fails | Unsupported/corrupt image or insufficient memory | Check `file_reencode_failed`; retry Original or select a smaller image |
| Video compression fails | Platform extractor/decoder/encoder does not support the source | Check `video_reencode_failed`; try Original or another preset |
| Compression output is larger | Source was already efficient or the preset did not reduce enough | The app sends the unchanged original; compare selected/applied preset logs |
| Display type is unknown | Android does not reliably report OLED/LCD | Record the panel type manually |
| Probe file missing | App data cleared or write failed | Run the probe again and check the save error in the UI/log |
| Synthetic codec test cannot locate a finder | Image distortion exceeds the current synthetic search range | Reproduce with `FrameRoundTripTest`; inspect the transform parameters and finder scores |
| Synthetic cell errors increase with noise | The cell sampler has less contrast at that noise level | Compare the printed error rate and sampled bits in `CellErrorCurveTest` |
| Camera FPS differs during capture | Device does not support fixed 30 FPS, lighting, or load | Inspect `receiver_fps_fallback` and `receiver_frame` sensor timestamp intervals |
| Real screen not decoded / frame ID or mixed-frame errors | Automatic screen localization, mixed-frame rejection, and live decode are not implemented | Use Stage 4's manual ROI offline harness; Stage 5 adds live decode |
| Color misclassification / low goodput | Current system uses the Stage 3 B/W frame and does not decode live | Stage 4 offline decode uses B/W and manual ROI; color and goodput experiments are later work |
| Thermal throttling | Long high-load camera recording or sender operation | Record phone model, temperature/performance, and short-run behavior; no cross-device results yet |
| Refresh rate not fixed | System adaptive refresh | Stage 3 logs measured sender intervals; compare `display_frame` against requested FPS |

## Performance profiling

Use Android Studio **View > Tool Windows > Profiler**, select the connected app process, and
inspect CPU and memory during file compression and carousel rendering. Stage 2's decoder runs in
JVM tests and is not connected to the app or camera, so its processing time is not a phone
performance measurement.
The later receiver target is about 33 ms per frame at 30 fps; profile after the camera ROI
decoder exists and count dropped frames as well as average time.
