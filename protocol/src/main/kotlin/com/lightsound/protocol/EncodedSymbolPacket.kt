package com.lightsound.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class EncodedSymbolPacket(
    val sessionId: Long,
    val esi: Long,
    val payload: ByteArray,
) {
    init {
        require(sessionId in 0..SessionHeader.U32_MAX) { "sessionId must fit u32" }
        require(esi in 0..SessionHeader.U32_MAX) { "ESI must fit u32" }
        require(payload.size in 1..SessionHeader.U16_MAX) { "payload must contain 1..65535 bytes" }
    }

    fun encode(): ByteArray {
        val output = ByteBuffer.allocate(OVERHEAD + payload.size).order(ByteOrder.BIG_ENDIAN)
        output.put(MAGIC)
        output.put(PROTOCOL_VERSION.toByte())
        output.put(TYPE_DATA_SYMBOL.toByte())
        output.putInt(sessionId.toInt())
        output.putInt(esi.toInt())
        output.put(payload)
        output.putInt(Crc32.calculate(output.array().copyOfRange(0, output.position())).toInt())
        return output.array()
    }

    override fun equals(other: Any?): Boolean = other is EncodedSymbolPacket &&
        sessionId == other.sessionId && esi == other.esi && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * (31 * sessionId.hashCode() + esi.hashCode()) + payload.contentHashCode()

    companion object {
        private const val PROTOCOL_VERSION = 1
        private const val TYPE_DATA_SYMBOL = 1
        private const val FIXED_PREFIX_SIZE = 14
        private const val CRC_SIZE = 4
        private const val OVERHEAD = FIXED_PREFIX_SIZE + CRC_SIZE
        private val MAGIC = byteArrayOf('L'.code.toByte(), 'S'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())

        fun decode(packet: ByteArray, expectedSessionId: Long, expectedSymbolSize: Int): EncodedSymbolPacket {
            if (expectedSymbolSize !in 1..SessionHeader.U16_MAX || packet.size != OVERHEAD + expectedSymbolSize) {
                throw PacketFormatException(PacketError.BAD_LENGTH)
            }
            val input = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
            for (expected in MAGIC) {
                if (input.get() != expected) throw PacketFormatException(PacketError.BAD_MAGIC)
            }
            if ((input.get().toInt() and 0xFF) != PROTOCOL_VERSION) {
                throw PacketFormatException(PacketError.UNSUPPORTED_VERSION)
            }
            if ((input.get().toInt() and 0xFF) != TYPE_DATA_SYMBOL) {
                throw PacketFormatException(PacketError.WRONG_PACKET_TYPE)
            }
            val sessionId = input.int.toLong() and SessionHeader.U32_MAX
            val esi = input.int.toLong() and SessionHeader.U32_MAX
            if (sessionId != expectedSessionId) throw PacketFormatException(PacketError.WRONG_SESSION)
            val payload = ByteArray(expectedSymbolSize)
            input.get(payload)
            val expectedCrc = input.int.toLong() and SessionHeader.U32_MAX
            val actualCrc = Crc32.calculate(packet.copyOfRange(0, packet.size - CRC_SIZE))
            if (expectedCrc != actualCrc) throw PacketFormatException(PacketError.BAD_CRC)
            return EncodedSymbolPacket(sessionId, esi, payload)
        }
    }
}
