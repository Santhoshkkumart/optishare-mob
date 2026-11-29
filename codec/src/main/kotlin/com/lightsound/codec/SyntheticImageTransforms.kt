package com.lightsound.codec

import java.util.Random
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max

/** Deterministic synthetic camera effects used by Stage 2 JVM tests and offline experiments. */
object SyntheticImageTransforms {
    fun brightness(image: GrayImage, scale: Double, offset: Double): GrayImage {
        require(scale >= 0.0)
        val result = GrayImage.filled(image.width, image.height, 255)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                result.setPixel(x, y, (image.pixel(x, y) * scale + offset).toInt())
            }
        }
        return result
    }

    fun addGaussianNoise(image: GrayImage, standardDeviation: Double, seed: Long): GrayImage {
        require(standardDeviation >= 0.0)
        val random = Random(seed)
        val result = GrayImage.filled(image.width, image.height, 255)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val noise = if (standardDeviation == 0.0) 0.0 else random.nextGaussian() * standardDeviation
                result.setPixel(x, y, (image.pixel(x, y) + noise).toInt())
            }
        }
        return result
    }

    fun gaussianBlur(image: GrayImage, sigma: Double): GrayImage {
        require(sigma >= 0.0)
        if (sigma == 0.0) return GrayImage(image.width, image.height, image.pixels())
        val radius = max(1, ceil(3.0 * sigma).toInt())
        val kernel = DoubleArray(radius * 2 + 1)
        var kernelSum = 0.0
        for (offset in -radius..radius) {
            val weight = exp(-(offset * offset) / (2.0 * sigma * sigma))
            kernel[offset + radius] = weight
            kernelSum += weight
        }
        for (index in kernel.indices) kernel[index] /= kernelSum

        val horizontal = DoubleArray(image.width * image.height)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                var value = 0.0
                for (offset in -radius..radius) {
                    val sampleX = (x + offset).coerceIn(0, image.width - 1)
                    value += image.pixel(sampleX, y) * kernel[offset + radius]
                }
                horizontal[y * image.width + x] = value
            }
        }

        val result = GrayImage.filled(image.width, image.height, 255)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                var value = 0.0
                for (offset in -radius..radius) {
                    val sampleY = (y + offset).coerceIn(0, image.height - 1)
                    value += horizontal[sampleY * image.width + x] * kernel[offset + radius]
                }
                result.setPixel(x, y, value.toInt())
            }
        }
        return result
    }

    /** Warps the image into the same-size canvas using destination outer corners in TL,TR,BR,BL order. */
    fun perspectiveWarp(
        image: GrayImage,
        topLeft: PointD,
        topRight: PointD,
        bottomRight: PointD,
        bottomLeft: PointD,
        background: Int = 255,
    ): GrayImage {
        val sourceCorners = listOf(
            PointD(0.0, 0.0),
            PointD(image.width.toDouble(), 0.0),
            PointD(image.width.toDouble(), image.height.toDouble()),
            PointD(0.0, image.height.toDouble()),
        )
        val destinationCorners = listOf(topLeft, topRight, bottomRight, bottomLeft)
        val destinationToSource = Homography.fromFourPoints(destinationCorners, sourceCorners)
        val result = GrayImage.filled(image.width, image.height, background)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val sourceBoundaryPoint = destinationToSource.map(PointD(x + 0.5, y + 0.5))
                val pixel = image.sampleBilinear(sourceBoundaryPoint.x - 0.5, sourceBoundaryPoint.y - 0.5, background)
                result.setPixel(x, y, pixel.toInt())
            }
        }
        return result
    }
}
