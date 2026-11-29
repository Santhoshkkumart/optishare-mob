package com.lightsound.codec

data class FrameDecodeResult(
    val payload: ByteArray,
    val sampledDataBits: BooleanArray,
    val finderScores: List<Double>,
    val threshold: Int,
    val blackReference: Double,
    val whiteReference: Double,
) {
    val averageFinderScore: Double get() = finderScores.average()
    val averageCellContrast: Double get() = whiteReference - blackReference
}

/** Decoder for the Stage 2 monochrome synthetic frame layout. */
object FrameDecoder {
    private val finder = arrayOf(
        "1111111",
        "1000001",
        "1011101",
        "1011101",
        "1011101",
        "1000001",
        "1111111",
    )

    fun decode(image: GrayImage, payloadSizeBytes: Int, config: CodecConfig = CodecConfig()): FrameDecodeResult {
        require(payloadSizeBytes >= 0)
        require(image.width == config.imageWidth && image.height == config.imageHeight) {
            "image dimensions do not match the selected frame profile"
        }
        val dataCells = FrameRenderer.dataCells(config)
        require(payloadSizeBytes.toLong() * 8 <= dataCells.size) { "payload does not fit the selected frame profile" }

        val threshold = otsuThreshold(image)
        val q = config.quietZoneCells
        val size = CodecConfig.FINDER_SIZE
        val origins = listOf(
            GridCell(q, q),
            GridCell(config.columns - q - size, q),
            GridCell(q, config.rows - q - size),
            GridCell(config.columns - q - size, config.rows - q - size),
        )
        val matches = origins.map { locateFinder(image, it, threshold, config) }
        if (matches.any { it.score < MIN_FINDER_SCORE }) {
            throw FrameDecodeException("corner finder was not reliable (scores=${matches.map { it.score }})")
        }

        val sourcePoints = origins.map { PointD(it.column.toDouble(), it.row.toDouble()) }
        val destinationPoints = matches.map { PointD(it.x, it.y) }
        val homography = try {
            Homography.fromFourPoints(sourcePoints, destinationPoints)
        } catch (error: IllegalArgumentException) {
            throw FrameDecodeException("could not fit frame perspective: ${error.message}")
        }

        val sampledBits = BooleanArray(dataCells.size)
        dataCells.forEachIndexed { index, cell ->
            val center = homography.map(PointD(cell.column + 0.5, cell.row + 0.5))
            val intensity = sampleCellCenter(image, center)
            sampledBits[index] = intensity <= threshold
        }

        val payload = ByteArray(payloadSizeBytes)
        val payloadBitCount = payloadSizeBytes * 8
        for (bitIndex in 0 until payloadBitCount) {
            if (sampledBits[bitIndex]) {
                val byteIndex = bitIndex ushr 3
                payload[byteIndex] = (payload[byteIndex].toInt() or (1 shl (7 - (bitIndex and 7)))).toByte()
            }
        }

        val references = FrameRenderer.calibrationCells(config)
        val black = sampleCellCenter(image, homography.map(PointD(references[0].column + 0.5, references[0].row + 0.5)))
        val white = sampleCellCenter(image, homography.map(PointD(references[1].column + 0.5, references[1].row + 0.5)))
        return FrameDecodeResult(payload, sampledBits, matches.map { it.score }, threshold, black, white)
    }

    private data class FinderMatch(val x: Double, val y: Double, val scale: Double, val score: Double)

    private fun locateFinder(image: GrayImage, origin: GridCell, threshold: Int, config: CodecConfig): FinderMatch {
        val nominalX = origin.column * config.cellPixels
        val nominalY = origin.row * config.cellPixels
        val radius = maxOf(config.cellPixels * 2, minOf(image.width, image.height) / 12)
        val scales = doubleArrayOf(0.80, 0.90, 1.0, 1.10, 1.20)
        var best = FinderMatch(nominalX.toDouble(), nominalY.toDouble(), config.cellPixels.toDouble(), -1.0)

        fun consider(x: Int, y: Int, scale: Double) {
            if (x < 0 || y < 0 || x + CodecConfig.FINDER_SIZE * scale >= image.width ||
                y + CodecConfig.FINDER_SIZE * scale >= image.height
            ) return
            var matches = 0
            var total = 0
            for (cellY in 0 until CodecConfig.FINDER_SIZE) {
                for (cellX in 0 until CodecConfig.FINDER_SIZE) {
                    val px = x + (cellX + 0.5) * scale - 0.5
                    val py = y + (cellY + 0.5) * scale - 0.5
                    val dark = image.sampleBilinear(px, py) <= threshold
                    if (dark == (finder[cellY][cellX] == '1')) matches++
                    total++
                }
            }
            val score = matches.toDouble() / total
            val distance = kotlin.math.abs(x - nominalX) + kotlin.math.abs(y - nominalY)
            val bestDistance = kotlin.math.abs(best.x - nominalX) + kotlin.math.abs(best.y - nominalY)
            if (score > best.score || (score == best.score && distance < bestDistance)) {
                best = FinderMatch(x.toDouble(), y.toDouble(), scale, score)
            }
        }

        val coarseStartX = maxOf(0, nominalX - radius)
        val coarseEndX = minOf(image.width - 1, nominalX + radius)
        val coarseStartY = maxOf(0, nominalY - radius)
        val coarseEndY = minOf(image.height - 1, nominalY + radius)
        for (y in coarseStartY..coarseEndY step 2) {
            for (x in coarseStartX..coarseEndX step 2) {
                for (scaleFactor in scales) consider(x, y, config.cellPixels * scaleFactor)
            }
        }
        val centerX = best.x.toInt()
        val centerY = best.y.toInt()
        for (y in maxOf(0, centerY - 2)..minOf(image.height - 1, centerY + 2)) {
            for (x in maxOf(0, centerX - 2)..minOf(image.width - 1, centerX + 2)) {
                for (scaleFactor in doubleArrayOf(0.95, 1.0, 1.05)) consider(x, y, config.cellPixels * scaleFactor)
            }
        }
        return best
    }

    private fun sampleCellCenter(image: GrayImage, center: PointD): Double {
        var total = 0.0
        var samples = 0
        for (dy in -1..1) {
            for (dx in -1..1) {
                total += image.sampleBilinear(center.x - 0.5 + dx, center.y - 0.5 + dy)
                samples++
            }
        }
        return total / samples
    }

    private fun otsuThreshold(image: GrayImage): Int {
        val histogram = LongArray(256)
        val pixels = image.pixels()
        pixels.forEach { histogram[it.toInt() and 0xFF]++ }
        val total = pixels.size.toLong()
        var sum = 0.0
        for (value in histogram.indices) sum += value * histogram[value]
        var backgroundWeight = 0L
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var bestThreshold = 127
        for (threshold in histogram.indices) {
            backgroundWeight += histogram[threshold]
            if (backgroundWeight == 0L) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0L) break
            backgroundSum += threshold * histogram[threshold]
            val meanBackground = backgroundSum / backgroundWeight
            val meanForeground = (sum - backgroundSum) / foregroundWeight
            val difference = meanBackground - meanForeground
            val betweenVariance = backgroundWeight.toDouble() * foregroundWeight * difference * difference
            if (betweenVariance > bestVariance) {
                bestVariance = betweenVariance
                bestThreshold = threshold
            }
        }
        return bestThreshold
    }

    private const val MIN_FINDER_SCORE = 0.72
}
