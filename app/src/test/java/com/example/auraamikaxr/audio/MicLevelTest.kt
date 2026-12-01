package com.example.auraamikaxr.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class MicLevelTest {
    @Test
    fun measuresSignedLittleEndianPcmWithoutModifyingTheFrame() {
        val samples = byteArrayOf(0, 0x40, 0, 0xc0.toByte())
        assertEquals(0.5f, pcm16Level(samples), 0f)
        assertEquals(0f, pcm16Level(byteArrayOf(0, 0)), 0f)
        assertEquals(0f, pcm16Level(byteArrayOf(0)), 0f)
        assertEquals(1f, pcm16Level(byteArrayOf(0, 0x80.toByte())), 0f)
        assertEquals(listOf(0, 0x40, 0, -64), samples.map(Byte::toInt))
    }
}
