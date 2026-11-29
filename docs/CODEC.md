# Stage 2 synthetic visual codec

Stage 2 implements a small, monochrome screen frame renderer and decoder in pure Kotlin/JVM.
The implementation is in `codec/`; it has no Android or image-processing library dependency.
The renderer and decoder exchange `GrayImage` values in memory.

## Frame layout

The default profile is a 40 by 40 grid. Each cell is 12 by 12 grayscale pixels, with a two-cell
quiet zone on every edge. The four corners contain 7 by 7 black-and-white finder patterns. Two
known cells provide black and white calibration references. Remaining cells carry packet bits
in row-major order, most significant bit first within each byte. Unused data cells render white.

The decoder uses a global Otsu threshold, searches near the expected corners for the finder
patterns, estimates a four-corner projective transform, and samples the center area of each data
cell. A finder score below the implementation threshold is treated as a decode failure. See
`CodecConfig.kt` and `FrameDecoder.kt` for the exact profile and checks.

## Synthetic JVM coverage

`FrameRoundTripTest` checks byte-for-byte recovery on a clean image and with a small perspective
warp, Gaussian blur, brightness change, and deterministic Gaussian noise. `CellErrorCurveTest`
prints the measured bit error count and rate for several deterministic noise levels. Run both
along with the protocol tests using:

```sh
./gradlew :protocol:test :codec:test
```

These tests exercise synthetic images only. They do not establish camera detection, display
timing, real-world alignment tolerance, or transfer performance on a phone. Real capture and
offline decoding remain later-stage work.
