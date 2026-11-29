package com.lightsound.protocol

import java.security.MessageDigest
import java.util.ArrayDeque
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sqrt

/** Pure Kotlin LT encoder. Each ESI deterministically selects source symbols. */
class LtFountainEncoder(
    private val fileBytes: ByteArray,
    val header: SessionHeader,
) {
    private val sourceSymbols: Array<ByteArray>
    private val selection: LtSymbolSelection

    init {
        require(header.fountainCodeId == SessionHeader.LT_CODE_ID) { "unsupported fountain code ID" }
        require(header.codeParameterVersion == SessionHeader.CODE_PARAMETER_VERSION) { "unsupported LT parameter version" }
        require(fileBytes.size.toLong() == header.fileSize) { "file size does not match header" }
        require(header.sourceCount <= Int.MAX_VALUE) { "too many source symbols for this JVM implementation" }
        val expectedCount = if (fileBytes.isEmpty()) 0 else
            ((fileBytes.size.toLong() + header.symbolSize - 1) / header.symbolSize).toInt()
        require(expectedCount.toLong() == header.sourceCount) { "source count does not match file size" }
        require(expectedCount.toLong() * header.symbolSize <= Int.MAX_VALUE) {
            "padded file exceeds this JVM implementation's byte-array limit"
        }
        sourceSymbols = Array(expectedCount) { index ->
            ByteArray(header.symbolSize).also { symbol ->
                val offset = index * header.symbolSize
                val count = minOf(header.symbolSize, fileBytes.size - offset)
                if (count > 0) fileBytes.copyInto(symbol, 0, offset, offset + count)
            }
        }
        selection = LtSymbolSelection(expectedCount, header.sessionId, header.fountainSeed)
    }

    val sourceCount: Int get() = sourceSymbols.size

    fun encode(esi: Long): EncodedSymbolPacket {
        require(sourceSymbols.isNotEmpty()) { "an empty file has no data symbols" }
        require(esi in 0..SessionHeader.U32_MAX) { "ESI must fit u32" }
        val selected = selection.indicesFor(esi)
        val payload = ByteArray(header.symbolSize)
        for (sourceIndex in selected) xorInto(payload, sourceSymbols[sourceIndex])
        return EncodedSymbolPacket(header.sessionId, esi, payload)
    }
}

enum class SymbolReception {
    ACCEPTED,
    DUPLICATE,
    CRC_FAILED,
    REJECTED,
}

/** Stateful peeling decoder for a single session. Bad-CRC packets are erasures. */
class LtFountainDecoder(val header: SessionHeader) {
    private class Equation(
        val esi: Long,
        val value: ByteArray,
        val unknown: MutableSet<Int>,
        var active: Boolean = true,
    )

    private val sourceCount = header.sourceCount.toInt().also {
        require(header.fountainCodeId == SessionHeader.LT_CODE_ID) { "unsupported fountain code ID" }
        require(header.codeParameterVersion == SessionHeader.CODE_PARAMETER_VERSION) { "unsupported LT parameter version" }
        require(header.sourceCount <= Int.MAX_VALUE) { "too many source symbols for this JVM implementation" }
    }

    init {
        require(header.fileSize <= Int.MAX_VALUE.toLong()) { "file exceeds this JVM implementation's byte-array limit" }
        require(sourceCount.toLong() * header.symbolSize <= Int.MAX_VALUE) {
            "padded file exceeds this JVM implementation's byte-array limit"
        }
    }

    private val selection = LtSymbolSelection(sourceCount, header.sessionId, header.fountainSeed)
    private val sourceSymbols = arrayOfNulls<ByteArray>(sourceCount)
    private val equationsBySource = Array(sourceCount) { mutableListOf<Equation>() }
    private val pending = ArrayDeque<Equation>()
    private val seenEsis = HashSet<Long>()

    var acceptedSymbols: Int = 0
        private set
    var duplicateSymbols: Int = 0
        private set
    var crcFailures: Int = 0
        private set
    var rejectedPackets: Int = 0
        private set

    val isComplete: Boolean get() = sourceSymbols.all { it != null }

    fun addPacket(packetBytes: ByteArray): SymbolReception {
        val packet = try {
            EncodedSymbolPacket.decode(packetBytes, header.sessionId, header.symbolSize)
        } catch (error: PacketFormatException) {
            if (error.error == PacketError.BAD_CRC) {
                crcFailures++
                return SymbolReception.CRC_FAILED
            }
            rejectedPackets++
            return SymbolReception.REJECTED
        }
        if (!seenEsis.add(packet.esi)) {
            duplicateSymbols++
            return SymbolReception.DUPLICATE
        }
        acceptedSymbols++
        if (sourceCount == 0) return SymbolReception.ACCEPTED

        val unknown = linkedSetOf<Int>()
        val reduced = packet.payload.copyOf()
        for (sourceIndex in selection.indicesFor(packet.esi)) {
            val known = sourceSymbols[sourceIndex]
            if (known == null) {
                unknown += sourceIndex
            } else {
                xorInto(reduced, known)
            }
        }
        if (unknown.isEmpty()) {
            if (reduced.any { it.toInt() != 0 }) rejectedPackets++
            return SymbolReception.ACCEPTED
        }

        val equation = Equation(packet.esi, reduced, unknown)
        for (sourceIndex in unknown) equationsBySource[sourceIndex] += equation
        if (unknown.size == 1) pending.addLast(equation)
        peel()
        return SymbolReception.ACCEPTED
    }

    fun decodedFileBytes(): ByteArray {
        check(isComplete) { "not enough independent symbols to recover the file" }
        val padded = ByteArray(sourceCount * header.symbolSize)
        sourceSymbols.forEachIndexed { index, symbol ->
            symbol!!.copyInto(padded, index * header.symbolSize)
        }
        val bytes = padded.copyOf(header.fileSize.toInt())
        val actualHash = MessageDigest.getInstance("SHA-256").digest(bytes)
        check(MessageDigest.isEqual(actualHash, header.sha256)) { "reassembled file SHA-256 does not match header" }
        return bytes
    }

    private fun peel() {
        while (pending.isNotEmpty()) {
            val equation = pending.removeFirst()
            if (!equation.active || equation.unknown.size != 1) continue
            val sourceIndex = equation.unknown.first()
            equation.active = false
            val existing = sourceSymbols[sourceIndex]
            if (existing != null) {
                if (!existing.contentEquals(equation.value)) rejectedPackets++
                continue
            }

            val recovered = equation.value
            sourceSymbols[sourceIndex] = recovered
            for (dependent in equationsBySource[sourceIndex]) {
                if (!dependent.active || !dependent.unknown.remove(sourceIndex)) continue
                xorInto(dependent.value, recovered)
                if (dependent.unknown.size == 1) pending.addLast(dependent)
                if (dependent.unknown.isEmpty()) {
                    dependent.active = false
                    if (dependent.value.any { it.toInt() != 0 }) rejectedPackets++
                }
            }
        }
    }
}

private class LtSymbolSelection(
    private val sourceCount: Int,
    private val sessionId: Long,
    private val fountainSeed: Long,
) {
    private val cumulativeDegreeWeights: DoubleArray = buildCumulativeWeights(sourceCount)

    fun indicesFor(esi: Long): IntArray {
        require(esi in 0..SessionHeader.U32_MAX) { "ESI must fit u32" }
        if (sourceCount == 0) return IntArray(0)
        if (sourceCount == 1) return intArrayOf(0)
        val random = SplitMix64(
            fountainSeed xor (sessionId * 0x9E3779B97F4A7C15UL.toLong()) xor
                ((esi + 1L) * 0xD1B54A32D192ED03UL.toLong()),
        )
        val degree = chooseDegree(random.nextUnitDouble())
        val selected = LinkedHashSet<Int>(degree)
        while (selected.size < degree) selected += random.nextInt(sourceCount)
        return selected.toIntArray()
    }

    private fun chooseDegree(value: Double): Int {
        var low = 1
        var high = sourceCount
        while (low < high) {
            val middle = (low + high) ushr 1
            if (value < cumulativeDegreeWeights[middle]) high = middle else low = middle + 1
        }
        return low
    }

    private fun buildCumulativeWeights(k: Int): DoubleArray {
        if (k == 0) return doubleArrayOf(0.0)
        val weights = DoubleArray(k + 1)
        if (k == 1) {
            weights[1] = 1.0
            return weights
        }

        // Robust soliton distribution with fixed, versioned parameters c=0.03 and delta=0.05.
        val c = 0.03
        val delta = 0.05
        val r = c * ln(k / delta) * sqrt(k.toDouble())
        val pivot = floor(k / r).toInt().coerceAtLeast(1)
        var total = 0.0
        for (degree in 1..k) {
            val rho = if (degree == 1) 1.0 / k else 1.0 / (degree * (degree - 1.0))
            val tau = when {
                degree < pivot -> r / (degree * k)
                degree == pivot -> r * ln(r / delta) / k
                else -> 0.0
            }
            weights[degree] = rho + tau
            total += weights[degree]
        }

        var cumulative = 0.0
        for (degree in 1..k) {
            cumulative += weights[degree] / total
            weights[degree] = cumulative
        }
        weights[k] = 1.0
        return weights
    }
}

private class SplitMix64(seed: Long) {
    private var state = seed

    fun nextLong(): Long {
        state += 0x9E3779B97F4A7C15UL.toLong()
        var value = state
        value = (value xor (value ushr 30)) * 0xBF58476D1CE4E5B9UL.toLong()
        value = (value xor (value ushr 27)) * 0x94D049BB133111EBUL.toLong()
        return value xor (value ushr 31)
    }

    fun nextInt(bound: Int): Int {
        require(bound > 0)
        return ((nextLong().ushr(1) % bound.toLong()).toInt())
    }

    fun nextUnitDouble(): Double = (nextLong().ushr(11).toDouble()) * (1.0 / (1L shl 53).toDouble())
}

private fun xorInto(destination: ByteArray, source: ByteArray) {
    require(destination.size == source.size)
    for (index in destination.indices) destination[index] = (destination[index].toInt() xor source[index].toInt()).toByte()
}
