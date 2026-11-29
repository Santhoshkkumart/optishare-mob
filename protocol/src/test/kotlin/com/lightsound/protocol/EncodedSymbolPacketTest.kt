package com.lightsound.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EncodedSymbolPacketTest {
    @Test
    fun symbolRoundTrips() {
        val packet = EncodedSymbolPacket(0xFEDCBA98L, 0xABCD1234L, ByteArray(32) { it.toByte() })

        val decoded = EncodedSymbolPacket.decode(packet.encode(), packet.sessionId, packet.payload.size)

        assertEquals(packet.sessionId, decoded.sessionId)
        assertEquals(packet.esi, decoded.esi)
        assertArrayEquals(packet.payload, decoded.payload)
    }

    @Test
    fun corruptedPayloadFailsCrc() {
        val encoded = EncodedSymbolPacket(3, 7, ByteArray(16) { 0x5A }).encode()
        encoded[14] = (encoded[14].toInt() xor 0x40).toByte()

        val error = assertThrows(PacketFormatException::class.java) {
            EncodedSymbolPacket.decode(encoded, expectedSessionId = 3, expectedSymbolSize = 16)
        }

        assertEquals(PacketError.BAD_CRC, error.error)
    }

    @Test
    fun rejectsDifferentSession() {
        val encoded = EncodedSymbolPacket(3, 7, ByteArray(16)).encode()

        val error = assertThrows(PacketFormatException::class.java) {
            EncodedSymbolPacket.decode(encoded, expectedSessionId = 4, expectedSymbolSize = 16)
        }

        assertEquals(PacketError.WRONG_SESSION, error.error)
    }
}
