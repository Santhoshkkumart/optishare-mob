package com.lightsound.protocol

import java.util.zip.CRC32

/** CRC-32/ISO-HDLC, returned as an unsigned value in the range 0..0xFFFFFFFF. */
object Crc32 {
    fun calculate(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }
}
