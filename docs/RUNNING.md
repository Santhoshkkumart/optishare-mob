# Running LightSound

This guide covers the Stage 0 Android app and capability probe, the Stage 1 protocol JVM
library, the Stage 2 synthetic visual codec, and the Stage 3 sender.

## Prerequisites

- Android Studio (current stable) with Android SDK Platform 37 and Platform Tools installed.
- JDK bundled with Android Studio (or a recent JDK supported by the Gradle wrapper).
- A physical Android phone for the Stage 0 pass criterion. The emulator can build and launch
  the screen, but it cannot validate a screen-to-camera link.
- Enable Developer options and USB debugging on the phone. Approve the computer's RSA prompt.

The current project is configured for minimum Android API 26. This follows the existing
project setting and the spec's suggested default; API 26+ is confirmed. The exact test phones
still need to be recorded before validating their camera/display capability.

## Open and sync

1. Open this repository folder in Android Studio.
2. Select **Trust Project** if prompted, then allow Gradle sync to finish.
3. If prompted, install Android SDK Platform 37 and Android SDK Build-Tools using SDK Manager.

## Build and install

From PowerShell in the repository root:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
adb devices
.\gradlew.bat :app:installDebug
adb shell am start -n com.example.optishare/.MainActivity
```

If Android Studio is installed elsewhere, set `JAVA_HOME` to its bundled `jbr` directory (or
choose that JDK under **Settings > Build, Execution, Deployment > Build Tools > Gradle**).

From macOS/Linux or Android Studio's terminal:

```sh
adb devices
./gradlew :app:installDebug
adb shell am start -n com.example.optishare/.MainActivity
```

You can also choose the `app` run configuration and press **Run** in Android Studio.
When launched, the app enumerates camera metadata and supported display modes, writes the
report to its private files directory, and shows the report on screen. It does not open the
camera.

## Wireless debugging

On Android 11+, enable **Wireless debugging** in Developer options. On the computer:

```sh
adb pair PHONE_IP:PAIRING_PORT
adb connect PHONE_IP:CONNECT_PORT
adb devices
```

Use the pairing address/port and pairing code shown on the phone for `adb pair`; then use the
main IP/port shown on the Wireless debugging screen for `adb connect`. Ports can differ.

## JVM tests

`:protocol` has Stage 1 session-header and symbol packets, CRC32, an LT fountain encoder/decoder,
and a simulated lossy channel. Its JVM tests include a deterministic 1 MB round-trip. `:codec`
renders and decodes synthetic black-and-white cell grids in pure Kotlin/JVM, with tests for clean
round trips, image distortion, and measured cell errors under increasing synthetic noise. Run:

```sh
./gradlew :protocol:test :codec:test
```

On Windows, use `.\gradlew.bat :protocol:test :codec:test`.

The 1 MB test prints its measured fountain overhead. The codec test prints cell error rates for
its synthetic noise levels. These are JVM simulation results, not phone measurements. The
default synthetic frame uses 40 by 40 cells with 12 pixels per cell; see `docs/CODEC.md` for the
grid layout and current test coverage.

## Offline decoder

The `tools/` offline decoder for recorded camera data is a later deliverable and is not present
yet, so there is no command for decoding real captures. Stage 2 tests create and decode images in
memory only.

## Physical setup and probe check

Stage 0 only checks device capabilities; no optical transfer exists yet. Install and open the
app on the intended receiver phone, confirm the phone model/Android version and camera/display
entries appear, then pull the report:

```sh
adb shell run-as com.example.optishare cat files/capability-probe.txt
```

The current probe lists camera facing, focal length and sensor size, hardware level,
YUV_420_888 output sizes, advertised AE FPS ranges, manual sensor support, AE/AWB lock
availability, minimum focus distance, noise-reduction/edge/stabilization modes, and display
modes. A 4K size and a 30 fps range listed independently do not prove the camera can stream
4K at 30 fps simultaneously; that needs a capture test on the physical phone. Record
OLED/LCD display type manually because Android does not reliably expose it.

When transfer stages are ready, use two phones and a rigid jig to hold the receiver's rear
main camera roughly 10–20 cm from the sender screen without touching it. Fix the orientation,
align the screen center, use steady lighting, set sender brightness high, and record both phone
models, distance, orientation, and lighting for each run.

## Stage 3 sender

From the probe screen, choose **Stage 3 sender**. Select a photo or video, choose **Original**,
**Visually lossless**, **Balanced**, or **Fast**, and set a display rate from 5 to 15 fps. The
first start displays a photosensitivity warning. Photo presets use Android's WebP encoder. Video
presets use AndroidX Media3 Transformer with Android media codecs to write H.264/AAC MP4; the
exported file is used only when it is smaller than the source. The original file remains intact.
The carousel repeats the session header every ten frames and sends new fountain symbols between
headers. Stop it manually because the one-way sender receives no completion signal.

Use a physical phone and Android Studio's **Run** button for visual and timing verification; do
not use an emulator result as a display-timing measurement. While the carousel runs, the screen
stays awake at full brightness in immersive portrait mode. The UI shows the symbol batch loop and
elapsed time, vibrates while the carousel runs, and beeps when it is stopped. In Logcat, filter
`LightSound` and inspect `display_frame` records. Check measured
intervals against the requested rate, then report the observed spread as jitter.

Input and compressed output are currently limited to 30 MiB. The video path uses AndroidX Media3
Transformer and Effect artifacts (version 1.11.1, Apache-2.0). See the [official Transformer
guide](https://developer.android.com/media/media3/transformer) and the [AndroidX Media license](https://github.com/androidx/media/blob/release/LICENSE).
