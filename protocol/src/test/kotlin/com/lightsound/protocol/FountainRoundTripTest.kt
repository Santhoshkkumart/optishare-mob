package com.lightsound.protocol

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FountainRoundTripTest {
    @Test
    fun oneMegabyteRecoversThroughLossDuplicationReorderingAndCorruption() {
        val original = ByteArray(1_000_000).also { Random(0x51A7E).nextBytes(it) }
        val header = SessionHeader.forFile(
            sessionId = 0x10203040L,
            fileName = "random-1mb.bin",
            mimeType = "application/octet-stream",
            fileBytes = original,
            symbolSize = 1024,
            fountainSeed = 0xA0B0C0D0L,
        )
        val encoder = LtFountainEncoder(original, header)
        val decoder = LtFountainDecoder(header)
        val channel = SimulatedLossyChannel(
            ChannelConfig(lossProbability = 0.10, duplicateProbability = 0.08, corruptionProbability = 0.08),
            seed = 0x4C534E44,
        )

        var nextEsi = 0L
        var transmissions = 0
        val maxTransmissions = encoder.sourceCount * 5
        while (!decoder.isComplete && transmissions < maxTransmissions) {
            val batchSize = minOf(128, maxTransmissions - transmissions)
            val outgoing = (0 until batchSize).map { encoder.encode(nextEsi++) }
            transmissions += batchSize
            val received = channel.transmit(outgoing.map { it.encode() })
            for (packet in received) {
                if (decoder.isComplete) break
                decoder.addPacket(packet)
            }
        }

        assertTrue("LT decoder did not complete after $transmissions transmissions", decoder.isComplete)
        assertArrayEquals(original, decoder.decodedFileBytes())
        val channelStats = channel.stats()
        assertTrue("expected simulated losses", channelStats.dropped > 0)
        assertTrue("expected duplicate packets", channelStats.duplicated > 0)
        assertTrue("expected corrupted packets", channelStats.corrupted > 0)
        assertTrue("expected packet reordering", channelStats.reorderedPositions > 0)
        assertTrue("corruption must be caught as CRC erasures", decoder.crcFailures > 0)
        assertTrue("duplicates must be ignored", decoder.duplicateSymbols > 0)

        val overhead = decoder.acceptedSymbols.toDouble() / encoder.sourceCount
        println(
            "Stage 1 measured fountain overhead: " +
                "${decoder.acceptedSymbols}/${encoder.sourceCount} = ${"%.4f".format(overhead)}; " +
                "transmissions=$transmissions, dropped=${channelStats.dropped}, " +
                "duplicates=${channelStats.duplicated}, corrupted=${channelStats.corrupted}, " +
                "crc_erasures=${decoder.crcFailures}, reordered_positions=${channelStats.reorderedPositions}",
        )
    }

    @Test
    fun emptyFileCompletesWithoutSymbols() {
        val header = SessionHeader.forFile(11, "empty.bin", "application/octet-stream", byteArrayOf())
        val decoder = LtFountainDecoder(header)

        assertTrue(decoder.isComplete)
        assertArrayEquals(byteArrayOf(), decoder.decodedFileBytes())
    }
}
