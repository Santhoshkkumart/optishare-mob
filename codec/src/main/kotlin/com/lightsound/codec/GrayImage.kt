package com.lightsound.codec

/** Single-channel 8-bit grayscale image backed by row-major pixels. */
class GrayImage(
    val width: Int,
    val height: Int,
    pixels: ByteArray,
) {
    private val data = pixels.copyOf()

    init {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(width.toLong() * height == pixels.size.toLong()) { "pixel count does not match image dimensions" }
    }

    fun pixel(x: Int, y: Int): Int {
        require(x in 0 until width && y in 0 until height)
        return data[y * width + x].toInt() and 0xFF
    }

    fun pixels(): ByteArray = data.copyOf()

    internal fun setPixel(x: Int, y: Int, value: Int) {
        data[y * width + x] = value.coerceIn(0, 255).toByte()
    }

    internal fun sampleBilinear(x: Double, y: Double, outside: Int = 255): Double {
        if (x < 0.0 || y < 0.0 || x > width - 1.0 || y > height - 1.0) return outside.toDouble()
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = minOf(width - 1, x0 + 1)
        val y1 = minOf(height - 1, y0 + 1)
        val dx = x - x0
        val dy = y - y0
        val top = pixel(x0, y0) * (1.0 - dx) + pixel(x1, y0) * dx
        val bottom = pixel(x0, y1) * (1.0 - dx) + pixel(x1, y1) * dx
        return top * (1.0 - dy) + bottom * dy
    }

    companion object {
        fun filled(width: Int, height: Int, value: Int): GrayImage {
            require(width > 0 && height > 0)
            require(width.toLong() * height <= Int.MAX_VALUE)
            return GrayImage(width, height, ByteArray(width * height) { value.coerceIn(0, 255).toByte() })
        }
    }
}
