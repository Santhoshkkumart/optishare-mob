package com.lightsound.codec

data class CodecConfig(
    val columns: Int = 40,
    val rows: Int = 40,
    val cellPixels: Int = 12,
    val quietZoneCells: Int = 2,
) {
    val imageWidth: Int get() = columns * cellPixels
    val imageHeight: Int get() = rows * cellPixels

    init {
        require(columns >= quietZoneCells * 2 + FINDER_SIZE * 2 + 2) { "not enough grid columns" }
        require(rows >= quietZoneCells * 2 + FINDER_SIZE * 2 + 2) { "not enough grid rows" }
        require(cellPixels >= 8) { "Stage 2 conservative cells must be at least 8 pixels" }
        require(quietZoneCells >= 1)
        require(columns.toLong() * cellPixels <= Int.MAX_VALUE && rows.toLong() * cellPixels <= Int.MAX_VALUE) {
            "rendered frame dimensions exceed the JVM image limit"
        }
        require(columns.toLong() * cellPixels * rows * cellPixels <= Int.MAX_VALUE) { "rendered frame is too large" }
    }

    companion object {
        const val FINDER_SIZE = 7
        const val CALIBRATION_CELLS = 2
    }
}

data class GridCell(val column: Int, val row: Int)

data class PointD(val x: Double, val y: Double)

class FrameDecodeException(message: String) : IllegalArgumentException(message)
