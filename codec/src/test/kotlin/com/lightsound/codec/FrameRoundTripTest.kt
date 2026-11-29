package com.lightsound.codec

import com.lightsound.protocol.EncodedSymbolPacket
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRoundTripTest {
    private val config = CodecConfig(columns = 40, rows = 40, cellPixels = 12)

    @Test
    fun blackAndWhiteFrameRoundTripsAtConservativeCellSize() {
        val packet = encodedPacket()
        val rendered = FrameRenderer.render(packet, config)

        val decoded = FrameDecoder.decode(rendered.image, packet.size, config)

        assertArrayEquals(packet, decoded.payload)
        assertEqualsZeroCellErrors(rendered, decoded)
        assertTrue("calibration cells should remain distinguishable", decoded.averageCellContrast > 200.0)
        println("Stage 2 clean frame: ${rendered.dataCells.size} data cells, cell_error_rate=0.000000")
    }

    @Test
    fun roundTripsWithBlurNoiseBrightnessChangeAndSlightPerspective() {
        val packet = encodedPacket()
        val rendered = FrameRenderer.render(packet, config)
        val width = rendered.image.width.toDouble()
        val height = rendered.image.height.toDouble()
        val captured = SyntheticImageTransforms.perspectiveWarp(
            image = rendered.image,
            topLeft = PointD(5.0, 7.0),
            topRight = PointD(width - 8.0, 3.0),
            bottomRight = PointD(width - 4.0, height - 8.0),
            bottomLeft = PointD(9.0, height - 4.0),
        ).let { SyntheticImageTransforms.gaussianBlur(it, sigma = 0.8) }
            .let { SyntheticImageTransforms.brightness(it, scale = 0.72, offset = 35.0) }
            .let { SyntheticImageTransforms.addGaussianNoise(it, standardDeviation = 8.0, seed = 2026) }

        val decoded = FrameDecoder.decode(captured, packet.size, config)

        assertArrayEquals(packet, decoded.payload)
        assertEqualsZeroCellErrors(rendered, decoded)
        assertTrue("finder detection score too low: ${decoded.averageFinderScore}", decoded.averageFinderScore >= 0.72)
    }

    private fun encodedPacket(): ByteArray {
        val payload = ByteArray(48).also { Random(0xC0DEC).nextBytes(it) }
        return EncodedSymbolPacket(sessionId = 0x10203040L, esi = 0x55667788L, payload = payload).encode()
    }

    private fun assertEqualsZeroCellErrors(expected: RenderedFrame, actual: FrameDecodeResult) {
        val errors = expected.expectedDataBits.indices.count { expected.expectedDataBits[it] != actual.sampledDataBits[it] }
        assertTrue("expected zero cell errors but observed $errors", errors == 0)
    }
}
