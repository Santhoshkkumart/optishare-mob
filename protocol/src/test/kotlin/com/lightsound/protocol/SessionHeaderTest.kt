package com.lightsound.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SessionHeaderTest {
    @Test
    fun headerRoundTripsWithUtf8NameAndAllFields() {
        val bytes = "LightSound test payload".encodeToByteArray()
        val original = SessionHeader.forFile(
            sessionId = 0xF0E1D2C3L,
            fileName = "नमूना.bin",
            mimeType = "application/octet-stream",
            fileBytes = bytes,
            symbolSize = 7,
            fountainSeed = 0xA1B2C3D4L,
        ).copy(gridColumns = 40, gridRows = 30, bitsPerCell = 1, borderLayoutId = 2)

        val decoded = SessionHeader.decode(original.encode())

        assertEquals(original, decoded)
        assertArrayEquals(original.sha256, decoded.sha256)
    }

    @Test
    fun rejectsBadCrc() {
        val packet = SessionHeader.forFile(1, "photo.jpg", "image/jpeg", byteArrayOf(1, 2, 3)).encode()
        packet[20] = (packet[20].toInt() xor 1).toByte()

        val error = assertThrows(PacketFormatException::class.java) { SessionHeader.decode(packet) }

        assertEquals(PacketError.BAD_CRC, error.error)
    }

    @Test
    fun rejectsBadDeclaredLength() {
        val packet = SessionHeader.forFile(1, "photo.jpg", "image/jpeg", byteArrayOf(1, 2, 3)).encode()
        packet[7] = (packet[7].toInt() + 1).toByte()

        assertThrows(PacketFormatException::class.java) { SessionHeader.decode(packet) }
    }

    @Test
    fun rejectsPathComponentsInFileName() {
        assertThrows(IllegalArgumentException::class.java) {
            SessionHeader.forFile(1, "../photo.jpg", "image/jpeg", byteArrayOf(1))
        }
    }

    @Test
    fun representsEmptyFileWithoutDataSymbols() {
        val header = SessionHeader.forFile(9, "empty.bin", "application/octet-stream", byteArrayOf())

        assertEquals(0L, header.sourceCount)
        assertEquals(header, SessionHeader.decode(header.encode()))
    }
}
