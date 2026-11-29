package com.lightsound.codec

import com.lightsound.protocol.EncodedSymbolPacket
import java.util.Random
import org.junit.Assert.assertTrue
import org.junit.Test

class CellErrorCurveTest {
    @Test
    fun printsMeasuredCellErrorRateAsSyntheticNoiseIncreases() {
        val config = CodecConfig(columns = 40, rows = 40, cellPixels = 12)
        val payload = ByteArray(48).also { Random(42).nextBytes(it) }
        val packet = EncodedSymbolPacket(8, 9, payload).encode()
        val rendered = FrameRenderer.render(packet, config)

        for (noise in listOf(0.0, 32.0, 64.0, 96.0, 128.0)) {
            val captured = SyntheticImageTransforms.addGaussianNoise(
                SyntheticImageTransforms.gaussianBlur(rendered.image, sigma = 0.6),
                standardDeviation = noise,
                seed = 9000L + noise.toLong(),
            )
            val decoded = FrameDecoder.decode(captured, packet.size, config)
            val errors = rendered.expectedDataBits.indices.count { rendered.expectedDataBits[it] != decoded.sampledDataBits[it] }
            val errorRate = errors.toDouble() / rendered.expectedDataBits.size
            println("Stage 2 cell error curve: noise_sigma=$noise, errors=$errors/${rendered.expectedDataBits.size}, rate=${"%.6f".format(errorRate)}")
            assertTrue("noise=$noise produced invalid error rate", errorRate in 0.0..1.0)
        }
    }
}
