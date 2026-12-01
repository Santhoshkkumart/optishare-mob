# LightSound — Project Specification and Agent Instructions

> **Agent: read this entire file before writing any code.** Then read the papers listed in
> Section 15 as far as you can access them (at minimum [R1] RescQR and [R2] Smooth Codes).
> If you cannot access a reference, say so. Do not pretend to have read it.

Date of this spec: 2026-11-29. Owner: Santhosh (B.Tech CSE student, full-stack background,
new to Android native and signal processing).

---

## 0. Rules for the agent (how to work on this project)

1. **Read first, then plan.** Before coding, write a short plan (files, modules, the stage
   you are starting) and wait for the owner to confirm if anything is unclear.
2. **Work stage by stage** (Section 10). Finish and verify one stage before starting the next.
   Do not build later stages early. Do not add features that are not in this spec.
3. **Never invent results.** Numbers in this file are *estimates from published papers or
   back-of-envelope math*, not measurements on our phones. Do not claim something works
   until it has been run on a real device or in a test. State what you could not test.
4. **Do not silently change locked decisions** (Section 2). If you think one is wrong,
   explain why and ask.
5. **Open decisions** (Section 3) must be asked, not guessed.
6. **Keep the code testable.** Protocol and codec logic must be plain Kotlin with no Android
   imports, so it runs in JVM unit tests. Android code only moves pixels and bytes.
7. **Log everything useful** and **record raw data** (camera frames, timestamps) so decoders
   can be debugged offline without re-running the physical experiment.
8. **After every stage, deliver this exact block** in your reply:
   - **What changed** (files, in plain words)
   - **How to run it** (exact steps and commands)
   - **How to verify it** (what the owner should see; pass/fail criteria from Section 10)
   - **How to debug it** (what to log, which tool, what to check first when it fails)
   - **Known limitations / not tested**
9. **Maintain `docs/RUNNING.md` and `docs/DEBUGGING.md`** in the repo and update them every
   stage (Section 12 says what they must contain).
10. **Explain design choices in plain language.** The owner is a student who is learning and
    reviewing. Keep explanations short and concrete. Prefer clear code over clever code.
11. **Small, focused commits** with clear messages. Say why when adding a dependency.
12. **Safety:** the app shows rapidly flashing, high-contrast patterns. Show a
    photosensitivity warning before the first transmission (Section 8).
13. **Respect copyright/licensing** of any library you pull in; mention its license.

---

## 1. Project summary

**LightSound** transfers files (photos and short videos, target under 30 MB) directly between
two Android phones **using only the screen of the sender and the camera of the receiver**
(screen-to-camera communication, SCC). No Wi-Fi, Bluetooth, NFC or internet is used for the
data path.

Original concept: use two channels at once (optical + acoustic). After research, the acoustic
channel was judged too slow to matter for speed (see Section 5 and 14) and is **paused**.
The architecture keeps a `Channel` abstraction so acoustic can return later.

Goal: a **working, reliable, short-range transfer** and an honest **measurement** of its real
speed across devices. Goal is *not* to beat Quick Share / AirDrop.

Why this is feasible: the published systems below reached hundreds of kbps up to about
1 Mbps on phones, which makes 1–10 MB files practical (minutes), and 30 MB a stretch goal.

---

## 2. Locked decisions

| Topic | Decision |
|---|---|
| Platform | Native Android, **Kotlin**, **Android Studio** |
| UI | Jetpack Compose, very simple (Section 8) |
| Direction | **One-way** transfer: sender screen → receiver camera |
| Receiver camera | **Rear main camera**, **4K (3840x2160) at 30 fps** target |
| Fallback | If a phone cannot deliver 4K/30 to the app, fall back (e.g. 1080p) and log it clearly |
| Acoustic channel | **Paused.** Do not build it. Keep the `Channel` interface so it can be added |
| Physical setup | Receiver rear camera held at a **fixed distance (about 10–20 cm)** from the sender screen using a rigid jig. Camera is **not** touching the screen (cannot focus, tiny field of view, moiré, scratches) |
| Reliability | **Rateless / fountain-style erasure code** across frames + per-symbol CRC. No retransmission, no feedback path in v1 |
| Playback | **Carousel**: sender loops the encoded frames forever; receiver can start at any time and stops when it has enough symbols |
| Compression | Lossy re-encode on the sender before transmission, user-selectable presets (Section 9). Compress once from the original |
| Mixed frames | v1 avoids them (display fps ≤ half of camera fps). Later stages add mixture separation (Section 6.5) |
| Language of docs | English, concise |

---

## 3. Open decisions (ask the owner; do not guess)

1. Minimum Android version (suggest API 26 / Android 8.0; confirm against test phones).
2. Which exact test phones (model, Android version, display type OLED/LCD) are available,
   and whether the front camera or rear cameras support 4K/30 YUV to the app.
3. Fountain code choice: existing library vs own implementation (LT or random linear code).
   Evaluate licenses and size first, then ask.
4. Whether to use OpenCV (Android SDK) or hand-written pixel code for the decoder.
5. Photo/video encoder availability on test phones (WebP / HEIC / AVIF / H.265).
6. Final byte-level packet layout (agent proposes in `docs/PROTOCOL.md`, owner approves).

---

## 4. Research findings (what the literature says)

Reference tags like [R1] are listed in Section 15. Facts below come from the papers or search
summaries read during planning. Items marked *(unverified)* are from general knowledge.

### 4.1 Carousel plus decode-from-any-subset (one-way works)
- [R1] RescQR plays a sequence of barcodes in a repeating loop. A receiver can join at any
  time and keep decoding until everything has arrived. The sender **shuffles the starting
  frame each loop** so the same frames do not fail every time.
- [R2] Smooth Codes encodes the message so that **any sufficiently large subset of frames**
  recovers it, regardless of which arrive or in what order (`Y = G · D`, random encoding
  matrix G, each frame is one row). This is the fountain/rateless idea.
- [R1] names **RaptorQ** [R10] and **Reed–Solomon** as standard error-correction options.

### 4.2 Frame border with ID and color references
- [R1] RescQR surrounds each code with a **border of squares**. Even squares are a
  **reference color** cycling R, G, B every frame. Odd squares encode the **frame ID in
  black/white** using **Gray code plus Reed–Solomon parity** (e.g. 120 ID bits and 40 parity
  bits for a QR version 15 layout). The receiver may join at any frame ID.
- [R2] Smooth Codes uses a **tracking bar**: one anchor block (same color every frame) and
  one tagged block per frame, so the receiver can estimate how much each original frame
  contributes to a mixed captured frame.
- [R1] If a frame ID is misread, try ID ± small deviation, then use neighbouring frame IDs;
  if all fails, discard that frame.

### 4.3 Why mixed frames happen and how to handle them
- Cause [R1]: **rolling shutter** (camera reads rows at different times) plus **screen refresh
  line-by-line** produces captured frames made of two or more displayed frames. **LCD**
  response time makes blurred bands larger than **OLED**.
- Orientation matters [R1]: the screen refreshes vertically and the camera rolling shutter
  scans horizontally, so holding the phone vertically gives *inclined* mixture bands and
  horizontally gives *horizontal* bands. LightSync [R3] assumes rows share the same mixture
  pattern and fails when they do not. **Fix one orientation in the jig and test both.**
- Old approaches [R6][R7] lower the display rate to **half the camera rate** to guarantee a
  clean frame; this wastes sender capacity.
- [R3] LightSync: in-frame color tracking plus a linear erasure code across frames; works at
  any transmit/receive rates as long as receive rate ≥ half the transmit rate; limited to
  black/white (per [R1] related work).
- [R2] Smooth Codes: mixed frames stay useful because a mixed frame is a **weighted sum** of
  encoded frames; track weights with the tracking bar.
- [R1] RescQR: border color references let the receiver **separate a mixed frame into
  regions** (frame i, frame i+1, blurred band). A **Viterbi-based inference** recovers modules
  inside the blurred band, using border squares as a measure of transition speed. Recovered
  bits are placed into a **"data cube"** across frames/rounds; parity verifies them.
- [R2] warns phone cameras can **change frame rate automatically with lighting**, so never
  assume a constant 30 fps. Use real frame timestamps.

### 4.4 Reliability layers
- [R4] RDCode: a **packet–frame–block** structure with error correction at three levels
  (within blocks, between blocks, between frames); reported at least 2x COBRA's rate with
  about 10% error rate.
- [R5] RainBar: **progressive code-locator detection** and **robust color recognition** for
  blur and varying conditions.
- [R6] COBRA: color barcode designed for low-complexity processing and blur resilience.
- [R7] PixNet: 2D OFDM symbols for LCD-camera links (pioneering, less relevant for us).

### 4.5 Distance, color and environment [R1]
- Color (RGB, 3 bits/cell) works only at close range; **beyond about 80 cm only black/white
  delivered goodput**. Our 10–20 cm is well inside the color-friendly range.
- Brighter screens give more accurate color recognition.
- With their method, ambient light had little effect on goodput.
- Auto-configuration by distance: close (<50 cm) used RGB, 12.5% error correction, QR v15;
  far (≥110 cm) used B/W, 25% error correction, QR v7. We use a **fixed jig**, so we
  calibrate cell size and colors from a test pattern instead.

### 4.6 Android implementation hints from [R1]
- CameraX with a **non-blocking** pipeline: always keep the newest image, process the
  previous one; **thread pool** and **shadow buffering**.
- **Disable auto-exposure** during capture; adjust light threshold.
- Many phones deliver **YUV420**; converting YUV to RGB is expensive (they used OpenCV).
- Sender used ZXing for QR generation and played frames as a video (FFmpeg).

### 4.7 Reported speeds (context, not promises)
- [R6] COBRA: 225 kbps at 800x480 (as listed in [R9], a secondary source).
- [R5] RainBar: 956 kbps at 1080p (as listed in [R9], secondary; verify in the paper).
- [R1] RescQR: 804 kbps raw, about 402 kbps goodput with plain QR, display 31 fps, capture 60 fps
  at 1080p, 50 cm.
- [R8] AirCode: about 1069 kbps with 5% BER (hidden/invisible variant, monitors and phones).
- [R9] TETRIS (student poster): 311 kbps with 4 colors and 90% accuracy at 15 cm on a
  tripod, 12 MP camera, 10% error rate.

### 4.8 Novelty note
Dual-channel screen+audio already exists in [R8] (audio as the control channel). Most
published SCC results use older phones at 480p–1080p. We did not find results for modern
4K rear-camera receivers, but the search was not exhaustive; **do not claim novelty without
checking the literature further.**

---

## 5. Performance expectations (estimates only)

Raw rate ≈ cells per frame × bits per cell × unique frames per second.
Goodput ≈ raw × efficiency (markers, headers, lost/mixed frames, fountain overhead; assume
roughly 50–85% depending on how aggressive).

- **Clean-frame rule:** display fps must be **≤ half the capture fps** to guarantee clean
  frames. At 4K/30 capture this means **15 fps of unique frames** in v1. Earlier planning
  numbers that assumed 30 unique frames/s (about 1.4 Mbps) are only reachable with
  **mixture separation (Stage 6)**. Expect about half in the simple version.
- Rough planning ranges: first prototype 20–150 kbps; tuned 200–700 kbps; stretch goal ~1 Mbps.
- Acoustic would add roughly 1–15 kbps at best (about 1–2% of optical); hence paused.
- Transfer time = file bits / goodput. Example at 100 kbps: 1 MB ≈ 80 s, 10 MB ≈ 13 min.
  At 400 kbps: 10 MB ≈ 3.3 min, 30 MB ≈ 10 min. **Report measured numbers only.**

---

## 6. Architecture

### 6.1 Modules (Gradle)
- `:protocol` — pure Kotlin/JVM. File splitting, session header, symbol format, CRC32,
  fountain encoder/decoder, simulated lossy channel for tests.
- `:codec` — pure Kotlin/JVM where possible. Renders a symbol/frame into a cell grid image
  (array of pixels), and decodes a captured image into symbols. Contains border parsing,
  grid sampling, color classification, calibration. No Android imports.
- `:app` — Android (Compose UI, CameraX/Camera2 capture, display playback, file I/O,
  compression, logging, Lab mode).
- `tools/` — offline decoder harness (JVM) that reads recorded frames (PNG sequence or video
  frames extracted with ffmpeg) and runs the same `:codec` decoder, printing metrics.

### 6.2 Pipeline

```
SENDER:  file -> compress -> split into K source symbols -> fountain encoder (endless symbols)
         -> frame builder (header frames + data frames, each with border/ID/refs)
         -> carousel player (loop, shuffled start) -> fullscreen display

RECEIVER: camera frames (timestamped) -> screen/grid locate -> border parse (ID, color refs)
          -> mixed-frame check -> cell classify -> symbol bytes + CRC32 -> fountain decoder
          -> when decodable: reassemble -> verify hash -> save file
```

### 6.3 `Channel` interface (keep it small)
A channel sends a stream of opaque packets and receives packets with per-packet metadata
(timestamp, quality). Optical is the only implementation now. This leaves room for an acoustic
channel or a feedback channel later without touching `:protocol`.

### 6.4 Packet and frame format (DRAFT — agent proposes final layout in `docs/PROTOCOL.md`)
- **Session header frame (type 0)**, repeated every N frames in the carousel so late joiners
  can start: protocol version, session ID (32-bit), file name, MIME type, file size,
  hash of the file (SHA-256 or a truncated form), fountain parameters (K, symbol size,
  seed/generator info), grid configuration (columns, rows, bits per cell, border layout),
  compression preset ID, CRC32.
- **Data frame (type 1):** frame ID in the border (**Gray-coded + Reed–Solomon parity**, per
  [R1]), reference color squares in the border (cycling R,G,B per frame), and payload cells
  carrying one or more **fountain symbols**. Each symbol has: symbol ID (or seed), length,
  payload, **CRC32**. A symbol that fails CRC is treated as an **erasure** (dropped), never
  repaired by guessing.
- **Calibration cells:** known black, white and reference colors inside every frame so the
  decoder can normalize per frame.
- **Finder/corner markers** so the decoder can locate and de-skew the grid. Keep them small
  to save capacity.
- Cell size, bits per cell and fps come from a **config profile** carried in the header, so
  the receiver adapts without hard-coded values.

### 6.5 Decoder staging (do NOT jump ahead)
- **v1 (Stage 4–5):** display ≤ 15 fps, capture 30 fps. Reject any frame whose border ID or
  reference colors look inconsistent. Only clean frames feed the fountain decoder.
- **v2 (Stage 6):** display 30 fps with **border-based mixture separation** per [R1]
  (region split using border reference colors, assign frame IDs per region).
- **v3 (optional, later):** Viterbi recovery of blurred bands per [R1]; 60 fps modes.

### 6.6 Cell encoding ladder (speed levers)
Start conservative and climb only after measuring the error curve:
1. B/W, large cells (e.g. 12–16 camera pixels per cell), 15 fps.
2. B/W, smaller cells (down toward about 6–8 camera pixels per cell).
3. 4 gray levels or 4 colors (2 bits/cell), then 8 colors (3 bits/cell) with reference cells.
4. Display 30 fps with mixture separation.
Choose the "knee" where errors start rising fast, using Lab mode data (Section 11).

---

## 7. Android implementation notes

### 7.1 Receiver camera (applied automatically when "Receive" opens)
- Use **CameraX** `ImageAnalysis` with `STRATEGY_KEEP_ONLY_LATEST` (non-blocking) and **Camera2
  interop** to set controls. If CameraX cannot deliver 4K YUV at 30 fps on a device, use
  **Camera2** with an `ImageReader` directly. Decide based on the capability probe (Stage 0).
- Rear main camera, target 3840x2160, YUV_420_888, FPS range (30,30).
- Let auto-exposure/white-balance/focus **settle on the bright code for 1–2 s**, then **lock**
  AE, AWB and AF (e.g. `CONTROL_AE_LOCK`, `CONTROL_AWB_LOCK`, manual focus distance for the
  jig distance). Prefer a **short exposure** to reduce blur (manual sensor exposure time and
  ISO if the device supports it).
- Turn off optical/electronic stabilization, flash, aggressive noise reduction and edge
  enhancement where the API allows.
- Use the **frame timestamps** from the sensor, not a nominal fps (cameras may change fps).
- **Capability probe** (build first): list rear cameras, supported YUV sizes and FPS ranges,
  hardware level (LEGACY/LIMITED/FULL/LEVEL_3), manual sensor and post-processing support,
  min focus distance, and display refresh modes. Save to a log and a text file.
- Decode budget: about 33 ms per frame at 30 fps for an 8.3 MP image. Strategy: work on luma
  first, find the screen once, then **crop/ROI** and process only the code area; keep heavy
  work off the main thread; use a thread pool. Optimize (NDK/OpenCV) only after correctness
  is proven offline.

### 7.2 Sender display
- Immersive full-screen, **max brightness**, **keep screen on**, locked orientation, no system
  bars, no notifications or overlays if possible.
- Request a fixed refresh rate where the device allows it (via display mode APIs). Detect and
  **warn** if the system uses adaptive refresh (variable 30–120 Hz) or battery saver, since
  that breaks frame timing. **Log actual frame presentation intervals.**
- Prefer **OLED** senders (smaller blurred bands) [R1]; record the display type in all logs.
- Render frames from precomputed bitmaps or a simple custom drawing surface; avoid UI-toolkit
  animation overhead on the transmit screen.

### 7.3 Threading and performance
- Kotlin coroutines for pipelines; dedicated dispatcher for decode; bounded queues; drop
  oldest frames when behind and **count drops**.
- Avoid allocations per frame (reuse buffers).

### 7.4 Storage and permissions
- Use the system file/photo picker (no broad storage permission). Save received files with
  MediaStore. Camera permission only. No network permission needed (do not add one).

---

## 8. App UI specification (keep it simple)

**Home:** two large buttons: **Send** and **Receive**. A first-run **photosensitivity
warning** (flashing patterns) must be accepted once.

**Send:**
1. Tap Send, the system picker opens (photos and videos).
2. A small card shows file name, size and **estimated transfer time**, and a small
   **Quality** chip (Section 9; default = visually lossless).
3. One **Start** button. Compression runs with progress.
4. Transmit screen: full-screen code, max brightness, **tap to stop**. Show only loop count
   and elapsed time (the sender cannot know receiver progress in one-way mode).

**Receive:**
1. Tap Receive, the **camera opens immediately** with the settings from Section 7.1 applied.
2. Show an alignment outline and a status line: *Looking for screen -> Locked -> Receiving 42%*.
3. Decoding starts automatically when the code is detected. Show a progress ring (symbols
   received vs needed) and live goodput.
4. **Done:** hash check result, preview, **Save**, and basic stats (time, average speed).

**Lab mode (hidden; long-press the app title):** test patterns, config picker (cell size,
colors, fps, error-correction level), raw video + per-frame log recording, CSV export,
capability probe viewer. This is where research data comes from. Keep it out of the main UI.

---

## 9. Compression (applied on the sender, before transmission)

Goal: smaller file with no *visible* quality loss where possible; offer stronger presets.

Facts from research:
- Already-compressed photos/videos barely shrink with lossless tools; gains come from a
  **lossy re-encode** with a better codec.
- AVIF usually wins when compression is aggressive, but the gap shrinks versus a well-tuned
  MozJPEG [R13]. Among modern video codecs, VVC/AV1 are slightly ahead of H.265 in one
  comparison [R13]. Video-based codecs suffer from repeated re-encoding ("generation loss")
  [R13], so **compress once, from the original, and never re-compress**.
- Commonly cited ranges *(unverified, from general knowledge)*: AVIF/WebP roughly 25–50%
  smaller than JPEG; HEVC roughly 40–50% lower bitrate than H.264 at similar quality.
- Realistic expectation: truly invisible loss gives about **2x**; 5–10x needs visible loss
  (lower resolution/bitrate).

Presets (names for the UI chip):
| Preset | Idea | Size vs original (target) |
|---|---|---|
| Visually lossless | same resolution, better codec | about 0.5x |
| Balanced | slightly lower quality or 1080p | about 0.2–0.3x |
| Fast | 720p or lower bitrate | about 0.1x |

Implementation hints (verify availability on test phones, Open Decision 5):
- Photos: start with platform lossy WebP/JPEG; evaluate AVIF/HEIC if a reliable on-device
  encoder exists. Videos: `MediaCodec` H.265 (HEVC) with bitrate presets.
- Never modify the original file. Show **before/after size** and estimated transfer time.
- The receiver stores the compressed file as received (standard viewable formats); it does
  not need to "decompress". Check HEVC/AVIF playback support on test phones.
- Optional later idea: send a **small preview first**, refinement after.

---

## 10. Stages and pass/fail criteria

| Stage | Deliverable | Pass criteria |
|---|---|---|
| **0** | Repo scaffold, Gradle modules, logging infra, **device capability probe screen**, `docs/RUNNING.md`, `docs/DEBUGGING.md` | App installs and runs on a real phone; probe output saved; instructions verified by following them from scratch |
| **1** | `:protocol` — session header, symbol format, CRC32, fountain encoder/decoder, simulated lossy channel, JVM tests | Tests green. Random 1 MB file round-trips with simulated loss, duplication, reordering and corruption (CRC-failed symbols = erasures). Report measured overhead factor |
| **2** | `:codec` — frame renderer + offline decoder on **synthetic images** with simulated blur, noise, slight perspective, brightness change | B/W round-trip 100% at conservative settings; metrics printed (cell error rate vs noise) |
| **3** | Sender app: file pick, compression presets, full-screen carousel, configurable display fps, timing log | Plays reliably; **measured frame intervals** logged and match requested fps (report jitter); screen stays on/bright |
| **4** | Receiver: camera setup with locks, **raw recording with per-frame timestamps** (video or frames + CSV), **offline decode** of real recordings via `tools/` | A real recording of the sender screen decodes offline; file hash matches at conservative config (B/W, large cells, 15 fps) |
| **5** | Real-time decode in app, progress UI, save, hash verify | End-to-end small file (about 100 KB) hash-matches in **10 consecutive runs**; log goodput and frame stats |
| **6** | Speed-up: smaller cells, bits/cell ladder, color calibration, 30 fps display with mixture separation | Goodput-vs-error curve measured per config; document the knee; do not report untested configs as working |
| **7** | Compression presets integrated, large files (1–30 MB), stability/thermal/battery logs | 1 MB, 5 MB, 10 MB files complete; 30 MB attempted and result reported honestly |
| **8** | Lab mode experiments and CSV export; evaluation across phones | Results table per phone (Section 11) |
| **Later** | Viterbi blur recovery, 60 fps modes, adaptive config, optional acoustic/feedback channel | Only on request |

---

## 11. Testing, logging and evaluation

### 11.1 Metrics to log per run
Goodput (useful bits / total time), raw throughput, cell error rate, symbol CRC-failure rate,
frames: clean / mixed / dropped / discarded (bad ID), time to first valid symbol, time to
complete, fountain overhead (received symbols / K), average decode ms per frame, camera
actual fps (from timestamps), display actual fps, device model, Android version, display
type (OLED/LCD), brightness, distance, ambient lux (if measured), orientation, config
profile (cell size, bits/cell, colors, display fps), compression preset, file size, result
(hash OK or not).

### 11.2 CSV (Lab mode export), one row per run
`timestamp,sender_model,receiver_model,display_type,brightness,distance_cm,orientation,lux,profile,cell_px,bits_per_cell,display_fps,capture_fps,file_bytes,preset,duration_s,goodput_kbps,raw_kbps,cell_err_rate,symbol_crc_fail_rate,frames_clean,frames_mixed,frames_dropped,overhead,hash_ok`

### 11.3 Experiments (for the report)
- Cell size x bits/cell x display fps grid; plot **goodput vs error** and pick the knee.
- Orientation (vertical vs horizontal hold); OLED vs LCD senders; distance sweep within
  the jig range; brightness sweep; dark vs lit room.
- Cross-device matrix (at least 2–3 phone models).
- Compare presets: transfer time vs quality.

### 11.4 Tests
- JVM unit tests for `:protocol` and `:codec` (loss, duplication, reorder, corruption, blur,
  noise, perspective, brightness).
- Offline harness regression: keep a few short real recordings in `testdata/` (small) and
  check they decode.
- Instrumented/Manual tests listed per stage.

---

## 12. Running and debugging (agent must write this into the repo and explain it)

### 12.1 Tooling (confirmed: use Android Studio)
- **Android Studio** (current stable), Android SDK, a recent JDK as bundled by Android Studio.
- **Physical phones are required.** The emulator cannot test a real screen-to-camera link.
  Use two phones (sender + receiver). A computer monitor can act as the sender for early
  receiver tests.
- Enable **Developer options** and **USB debugging** (or **Wireless debugging**, Android 11+).
- The agent may run `./gradlew` and `adb` in the terminal, but installing on the phone and
  physically setting up the jig is done by the owner.

### 12.2 `docs/RUNNING.md` must contain (step by step, copy-paste commands)
1. Prerequisites and install steps (Android Studio, SDK, device setup).
2. How to open the project and sync Gradle.
3. How to run on a device from Android Studio (Run button) **and** from the terminal:
   `./gradlew :app:installDebug`, `adb devices`, launch command.
4. Wireless debugging pairing (`adb pair`, `adb connect`) as an alternative to USB.
5. How to run JVM tests: `./gradlew :protocol:test :codec:test`.
6. How to run the offline decoder tool on a recording (exact command and expected output).
7. How to set up the physical jig and test protocol (distance, orientation, lighting).

### 12.3 `docs/DEBUGGING.md` must contain
1. **Logcat**: a single log tag prefix (e.g. `LightSound/...`), the filter command
   (`adb logcat -s LightSound`), and what each log line means.
2. **Android Studio debugger**: where to put breakpoints for decode, how to attach, and how
   to debug the offline decoder in the IDE with a recorded frame (this is the fastest loop).
3. **Recording and pulling data**: where raw recordings and CSVs are saved on the phone and
   how to copy them (`adb pull ...`).
4. **Debug overlay** in Lab mode: draw detected screen corners, grid, classified cells and
   per-frame ID/clean/mixed state on the preview.
5. **Troubleshooting table**: symptom -> likely cause -> check. At minimum: no screen
   detected, frame ID errors, many mixed frames, color misclassification, low goodput,
   camera not 4K/30, fps drifting, thermal throttling, display refresh not fixed.
6. How to profile CPU per frame (Android Studio Profiler) and what ms budget to expect.

### 12.4 Per-stage reply block
Repeat the Section 0 item 8 block at the end of every stage. If something was not run on a
device, say so explicitly.

---

## 13. Physical setup (jig and procedure)

- Rigid jig (stack, 3D print, or box) holding the receiver rear camera at a fixed distance,
  roughly 10–20 cm. As a rough estimate a main camera with about a 70 degree field of view
  needs about 11 cm to fit a 15 cm tall phone screen; **measure on the real phones**.
- Align the camera over the sender screen center; fix **orientation** (test both).
- Dim, steady room light; no direct glare; cover the gap with a short tube/box if useful.
- Sender: max brightness, OLED preferred, fixed refresh rate.
- Record in logs: distance, orientation, lighting, phones used.

---

## 14. Out of scope / paused

- **Acoustic channel (paused).** Findings: near-ultrasonic works about 18–20 kHz (hardware
  rolls off above about 20 kHz; 17–19 kHz was usable on iPhone 7/8 in [R12]); commercial
  data-over-sound is about 10–100 bps, occasionally up to 200 bps [R12]; research systems
  with equalization reach more, but acoustic stays about 1–2% of optical speed. Possible
  future roles: control/feedback channel (as in [R8]) or small extra data lane.
- Bluetooth/Wi-Fi/NFC assistance (not used).
- Hidden/invisible embedding (InFrame++, HiLight, AirCode-style) — different problem.
- iOS support, multi-receiver broadcast, encryption (could be added later; note the optical
  link is line-of-sight but not private from observers).

---

## 15. References

Primary (read these):
- **[R1] RescQR** — H. Han, K. Xie, T. Wang, X. Zhu, Y. Zhao, F. Xu. "RescQR: Enabling Reliable
  Data Recovery in Screen-Camera Communication System." IEEE Transactions on Mobile Computing,
  vol. 23, no. 5, May 2024. DOI 10.1109/TMC.2023.3277212.
  https://hhannuaa.github.io/papers/tmc2024_hhan.pdf
- **[R2] Smooth Codes** — Q. Pu, W. Hu. "Smooth Transmission over Unsynchronized VLC Links."
  CoNEXT Student Workshop 2012.
  https://conferences.sigcomm.org/co-next/2012/eproceedings/student/p51.pdf
- **[R3] LightSync** — W. Hu, H. Gu, Q. Pu. "LightSync: Unsynchronized Visual Communication over
  Screen-Camera Links." MobiCom 2013. https://doi.org/10.1145/2500423.2500437
- **[R4] RDCode** — A. Wang, S. Ma, C. Hu, J. Huai, C. Peng, G. Shen. "Enhancing Reliability to
  Boost the Throughput over Screen-Camera Links." MobiCom 2014.
  https://doi.org/10.1145/2639108.2639135
- **[R5] RainBar** — Q. Wang, M. Zhou, K. Ren, T. Lei, J. Li, Z. Wang. "Rain Bar: Robust
  Application-Driven Visual Communication Using Color Barcodes." ICDCS 2015.
  https://doi.org/10.1109/ICDCS.2015.61
- **[R6] COBRA** — T. Hao, R. Zhou, G. Xing. "COBRA: Color Barcode Streaming for Smartphone
  Systems." MobiSys 2012. (find via ACM Digital Library)
- **[R7] PixNet** — S. D. Perli, N. Ahmed, D. Katabi. "PixNet: Interference-Free Wireless Links
  Using LCD-Camera Pairs." MobiCom 2010. (cited in [R1]; find via ACM Digital Library)

Context:
- **[R8] AirCode** — K. Qian et al. "AirCode: Hidden Screen-Camera Communication on an Invisible
  and Inaudible Dual Channel." NSDI 2021.
  https://www.usenix.org/conference/nsdi21/presentation/qian
  (PDF: https://usenix.org/system/files/nsdi21-qian-kun.pdf)
- **[R9] TETRIS poster** (student project, secondary source for comparison tables; verify
  numbers in the original papers):
  https://site.nyit.edu/files/engineering/SOECS_REU2017_PosterPresentation_Tetris.pdf
- **[R10] RaptorQ** — IETF RFC 6330. https://www.rfc-editor.org/rfc/rfc6330.html
- **[R11] ZXing** (QR library used in [R1]). https://github.com/ZXing

Acoustic (paused channel):
- **[R12]** F. Putz et al. "Evaluating Acoustic Data Transmission Schemes for Ad-Hoc Communication
  Between Nearby Smart Devices." ACM Trans. Internet of Things, 2026. https://arxiv.org/pdf/2602.02249
  G. Tabak, X. E. Lin, A. C. Singer. "High Data Rate Near-Ultrasonic Communication with Consumer
  Devices." https://arxiv.org/pdf/2103.11261
  SonicPACT (ultrasonic ranging, phone frequency response measurements).
  https://arxiv.org/pdf/2012.04770

Compression:
- **[R13]** MDN, "Image formats, codecs, compression tools":
  https://developer.mozilla.org/en-US/blog/image-formats-Codecs-compression-tools
  Springer, comparison of image compression using modern codecs (2025):
  https://link.springer.com/article/10.1007/s11760-025-04579-6
  Cloudinary, "Contemplating codec comparisons":
  https://cloudinary.com/blog/contemplating-codec-comparisons

Further reading named in [R1] related work (not read during planning): SoftLight, MegaLight,
ERSCC, Styrofoam, MMCode, ShiftCode, RainBar+.

Android platform documentation (CameraX, Camera2, `ImageAnalysis`, `ImageReader`,
`CameraCharacteristics`, `MediaCodec`, MediaStore, display modes): use the official Android
developer documentation and verify API levels for each device you target.

---

## 16. Glossary

- **SCC:** screen-camera communication.
- **Goodput:** useful file bits delivered per second (excludes overhead, duplicates, errors).
- **Raw throughput:** all bits per second including overhead.
- **Cell:** one colored square in the data grid (carries 1–3 bits).
- **Mixed / composite frame:** a captured frame made of parts of two or more displayed frames.
- **Rolling shutter:** sensor reads rows at different times.
- **Fountain / rateless code:** an endless stream of encoded symbols where any sufficient
  subset reconstructs the data.
- **Erasure:** a symbol known to be lost or corrupted (detected via CRC), simply discarded.
- **Carousel:** the sender loops the frame sequence so the receiver can join at any time.
- **Knee:** the config where error rate starts rising quickly as speed is pushed.





one ui idea after sending files should do a beep and till it sends or recives it should vibrate till the end of the share
