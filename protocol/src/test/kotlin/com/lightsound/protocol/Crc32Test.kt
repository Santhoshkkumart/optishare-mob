package com.lightsound.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class Crc32Test {
    @Test
    fun emptyInputHasZeroCrc() {
        assertEquals(0L, Crc32.calculate(byteArrayOf()))
    }

    @Test
    fun matchesIsoHdlcCheckValue() {
        assertEquals(0xCBF43926L, Crc32.calculate("123456789".encodeToByteArray()))
    }
}
