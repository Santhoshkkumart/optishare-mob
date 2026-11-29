package com.lightsound.protocol

import java.util.Random

data class ChannelConfig(
    val lossProbability: Double = 0.10,
    val duplicateProbability: Double = 0.05,
    val corruptionProbability: Double = 0.05,
) {
    init {
        require(lossProbability in 0.0..1.0)
        require(duplicateProbability in 0.0..1.0)
        require(corruptionProbability in 0.0..1.0)
    }
}

data class ChannelStats(
    val transmitted: Long,
    val dropped: Long,
    val duplicated: Long,
    val corrupted: Long,
    val reorderedPositions: Long,
    val delivered: Long,
)

/** Deterministic packet impairment for JVM tests; corruption leaves the original CRC intact. */
class SimulatedLossyChannel(
    private val config: ChannelConfig = ChannelConfig(),
    seed: Long = 1,
) {
    private val random = Random(seed)
    private var transmitted = 0L
    private var dropped = 0L
    private var duplicated = 0L
    private var corrupted = 0L
    private var reorderedPositions = 0L
    private var delivered = 0L

    fun transmit(packets: List<ByteArray>): List<ByteArray> {
        transmitted += packets.size
        val output = mutableListOf<ByteArray>()
        for (packet in packets) {
            if (random.nextDouble() < config.lossProbability) {
                dropped++
                continue
            }
            val received = packet.copyOf()
            if (received.size > SYMBOL_PAYLOAD_OFFSET + CRC_SIZE && random.nextDouble() < config.corruptionProbability) {
                val index = SYMBOL_PAYLOAD_OFFSET + random.nextInt(received.size - SYMBOL_PAYLOAD_OFFSET - CRC_SIZE)
                received[index] = (received[index].toInt() xor (1 shl random.nextInt(8))).toByte()
                corrupted++
            }
            output += received
            if (random.nextDouble() < config.duplicateProbability) {
                output += received.copyOf()
                duplicated++
            }
        }

        val beforeShuffle = output.toList()
        for (index in output.lastIndex downTo 1) {
            val otherIndex = random.nextInt(index + 1)
            val temporary = output[index]
            output[index] = output[otherIndex]
            output[otherIndex] = temporary
        }
        reorderedPositions += output.indices.count { output[it] !== beforeShuffle[it] }
        delivered += output.size
        return output
    }

    fun stats(): ChannelStats = ChannelStats(transmitted, dropped, duplicated, corrupted, reorderedPositions, delivered)

    private companion object {
        const val SYMBOL_PAYLOAD_OFFSET = 14
        const val CRC_SIZE = 4
    }
}
