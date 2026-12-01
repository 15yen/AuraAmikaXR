package com.example.auraamikaxr.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Pcm16FramerTest {
    @Test
    fun preservesSignedLittleEndianAndPadsOnlyOnExplicitFinish() {
        val framer = Pcm16Framer(16_000)
        val frames = mutableListOf<ByteArray>()
        framer.push(ShortArray(511) { -2 }, 511, frames::add)
        assertTrue(frames.isEmpty())
        framer.push(shortArrayOf(0x1234, -256), 2, frames::add)
        assertEquals(1, frames.size)
        assertEquals(1024, frames.single().size)
        assertArrayEquals(byteArrayOf(-2, -1), frames.single().copyOfRange(0, 2))
        assertArrayEquals(byteArrayOf(0x34, 0x12), frames.single().copyOfRange(1022, 1024))
        framer.finish(frames::add)
        assertArrayEquals(ByteArray(1024).also { it[1] = -1 }, frames[1])
        framer.finish(frames::add)
        assertEquals(2, frames.size)
    }

    @Test
    fun resamples48kAndCarries441kInterpolationAcrossReads() {
        val samples = ShortArray(1536) { it.toShort() }
        val exact = frame(48_000, samples)
        assertEquals(1, exact.size)
        val decoded = ByteBuffer.wrap(exact.single()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertEquals(1533.toShort(), decoded[511])

        val long = ShortArray(4410) { (it * 3 - 18000).toShort() }
        val whole = frame(44_100, long)
        val split = frame(44_100, long.copyOfRange(0, 1401), long.copyOfRange(1401, long.size))
        assertEquals(4, whole.size)
        whole.zip(split).forEach { (a, b) -> assertArrayEquals(a, b) }
        val last = ByteBuffer.wrap(whole.last()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        assertTrue(last[63] != 0.toShort())
        assertEquals(0.toShort(), last[64])
    }

    @Test
    fun computesRmsOverAudibleSamples() {
        val samples = shortArrayOf(Short.MIN_VALUE, 0, 16384, -16384)
        assertEquals(0f, normalizedRms(samples, 1, 2), 0f)
        assertEquals(0.5f, normalizedRms(samples, 2, 4), 0f)
        assertEquals(1f, normalizedRms(samples, 0, 1), 0f)
        assertEquals(0f, normalizedRms(samples, 4, 4), 0f)
    }

    private fun frame(rate: Int, vararg reads: ShortArray): List<ByteArray> {
        val framer = Pcm16Framer(rate)
        val frames = mutableListOf<ByteArray>()
        reads.forEach { framer.push(it, it.size, frames::add) }
        framer.finish(frames::add)
        return frames
    }
}
