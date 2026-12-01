# AGENTS.md

This repository is **LightSound**: Android (Kotlin) file transfer between two phones using the
sender's screen and the receiver's rear camera (screen-to-camera communication).

## Before you do anything
1. Read `LIGHTSOUND_SPEC.md` completely. It is the source of truth for decisions, architecture,
   stages, pass/fail criteria and references.
2. Read the papers in its Section 15 as far as you can access them (at least [R1] RescQR and
   [R2] Smooth Codes). Say which ones you could not read.

## Non-negotiable rules
- Work **one stage at a time** (Section 10 of the spec). Do not build later stages early.
- Do not change locked decisions (Section 2). Ask about open decisions (Section 3).
- Never claim something works unless it ran on a real device or in a test. Say what is untested.
- Keep `:protocol` and `:codec` pure Kotlin (no Android imports) with JVM unit tests.
- Log heavily and record raw camera data with timestamps for offline debugging.
- Explain choices in plain language; the owner is a student who reviews the work.

## After every stage, reply with
**What changed / How to run it / How to verify it / How to debug it / Known limitations.**
Keep `docs/RUNNING.md` and `docs/DEBUGGING.md` up to date (contents defined in Section 12).

## Build and test (fill in exact commands once the Gradle project exists)
- Install on device: `./gradlew :app:installDebug`
- JVM tests: `./gradlew :protocol:test :codec:test`
- Logs: `adb logcat -s LightSound`
