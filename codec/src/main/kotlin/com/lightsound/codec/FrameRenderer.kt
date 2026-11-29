package com.lightsound.codec

data class RenderedFrame(
    val image: GrayImage,
    val dataCells: List<GridCell>,
    val expectedDataBits: BooleanArray,
)

/** Renders a one-bit-per-cell frame with four corner finders and black/white references. */
object FrameRenderer {
    private val finder = arrayOf(
        "1111111",
        "1000001",
        "1011101",
        "1011101",
        "1011101",
        "1000001",
        "1111111",
    )

    fun render(payload: ByteArray, config: CodecConfig = CodecConfig()): RenderedFrame {
        val cells = dataCells(config)
        val requiredBits = payload.size.toLong() * 8L
        require(requiredBits <= cells.size.toLong()) {
            "payload needs $requiredBits data cells but the frame has ${cells.size}"
        }

        val image = GrayImage.filled(config.imageWidth, config.imageHeight, WHITE)
        val q = config.quietZoneCells
        drawFinder(image, q, q, config)
        drawFinder(image, config.columns - q - CodecConfig.FINDER_SIZE, q, config)
        drawFinder(image, q, config.rows - q - CodecConfig.FINDER_SIZE, config)
        drawFinder(
            image,
            config.columns - q - CodecConfig.FINDER_SIZE,
            config.rows - q - CodecConfig.FINDER_SIZE,
            config,
        )

        val references = calibrationCells(config)
        drawCell(image, references[0], config, BLACK)
        drawCell(image, references[1], config, WHITE)

        val bits = BooleanArray(cells.size)
        for (bitIndex in 0 until requiredBits.toInt()) {
            val value = (payload[bitIndex ushr 3].toInt() ushr (7 - (bitIndex and 7))) and 1
            bits[bitIndex] = value != 0
        }
        cells.forEachIndexed { index, cell -> drawCell(image, cell, config, if (bits[index]) BLACK else WHITE) }
        return RenderedFrame(image, cells, bits)
    }

    fun dataCells(config: CodecConfig): List<GridCell> {
        val q = config.quietZoneCells
        val finderSize = CodecConfig.FINDER_SIZE
        val finderOrigins = listOf(
            GridCell(q, q),
            GridCell(config.columns - q - finderSize, q),
            GridCell(q, config.rows - q - finderSize),
            GridCell(config.columns - q - finderSize, config.rows - q - finderSize),
        )
        val references = calibrationCells(config).toSet()
        return buildList {
            for (row in q until config.rows - q) {
                for (column in q until config.columns - q) {
                    val insideFinder = finderOrigins.any { origin ->
                        column in origin.column until origin.column + finderSize &&
                            row in origin.row until origin.row + finderSize
                    }
                    val cell = GridCell(column, row)
                    if (!insideFinder && cell !in references) add(cell)
                }
            }
        }
    }

    fun calibrationCells(config: CodecConfig): List<GridCell> {
        val center = config.columns / 2
        return listOf(
            GridCell(center - 1, config.quietZoneCells + 1),
            GridCell(center, config.quietZoneCells + 1),
        )
    }

    private fun drawFinder(image: GrayImage, column: Int, row: Int, config: CodecConfig) {
        finder.forEachIndexed { y, line ->
            line.forEachIndexed { x, bit -> drawCell(image, GridCell(column + x, row + y), config, if (bit == '1') BLACK else WHITE) }
        }
    }

    private fun drawCell(image: GrayImage, cell: GridCell, config: CodecConfig, value: Int) {
        val xStart = cell.column * config.cellPixels
        val yStart = cell.row * config.cellPixels
        for (y in yStart until yStart + config.cellPixels) {
            for (x in xStart until xStart + config.cellPixels) image.setPixel(x, y, value)
        }
    }

    private const val BLACK = 0
    private const val WHITE = 255
}
