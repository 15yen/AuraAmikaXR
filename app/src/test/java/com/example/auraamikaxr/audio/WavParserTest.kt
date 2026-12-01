package com.example.auraamikaxr.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WavParserTest {
    @Test
    fun readsDynamicRateStereoAndPaddedAncillaryChunks() {
        val samples = shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE, -256, 256)
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            samples.forEach { putShort(it) }
        }.array()
        val wave = wav(block("JUNK", byteArrayOf(1, 2, 3)), block("data", data), block("fmt ", format(48_000, 2, 16)))
        val result = WavParser.parse(wave)
        assertEquals(48_000, result.sampleRate)
        assertEquals(2, result.channels)
        assertEquals(2, result.frames)
        assertArrayEquals(samples, result.samples)
    }

    @Test
    fun convertsUnsignedPcm8AndFloat32WithClipping() {
        val bytes = byteArrayOf(0, 128.toByte(), 255.toByte())
        val pcm = WavParser.parse(wav(block("fmt ", format(22_050, 1, 8)), block("data", bytes)))
        assertArrayEquals(shortArrayOf(Short.MIN_VALUE, 0, 32512), pcm.samples)
        val floats = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(0.5f); putFloat(-1.5f); putFloat(1.5f); putFloat(Float.NaN)
        }.array()
        val floatPcm = WavParser.parse(wav(block("fmt ", format(24_000, 1, 32, 3)), block("data", floats)))
        assertArrayEquals(shortArrayOf(16384, Short.MIN_VALUE, Short.MAX_VALUE, 0), floatPcm.samples)
    }

    @Test
    fun rejectsTruncatedUnsupportedOrPartialFrames() {
        val header = block("fmt ", format(44_100, 2, 16))
        val valid = wav(header, block("data", ByteArray(4)))
        for (invalid in listOf(
            ByteArray(20), valid.copyOf(valid.size - 1), wav(header, block("data", ByteArray(3))),
            wav(block("fmt ", format(48_000, 1, 16, 6)), block("data", ByteArray(2))),
        )) {
            assertEquals("invalid_wav", assertThrows(AudioFailure::class.java) { WavParser.parse(invalid) }.code)
        }
    }

    private fun format(rate: Int, channels: Int, bits: Int, encoding: Int = 1): ByteArray {
        val frameBytes = channels * bits / 8
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(encoding.toShort())
            putShort(channels.toShort())
            putInt(rate)
            putInt(frameBytes * rate)
            putShort(frameBytes.toShort())
            putShort(bits.toShort())
        }.array()
    }

    private fun block(tag: String, data: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(tag.toByteArray(Charsets.US_ASCII))
        write(le(data.size))
        write(data)
        if (data.size % 2 == 1) write(0)
    }.toByteArray()

    private fun wav(vararg blocks: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write("RIFF".toByteArray(Charsets.US_ASCII))
        write(le(4 + blocks.sumOf { it.size }))
        write("WAVE".toByteArray(Charsets.US_ASCII))
        blocks.forEach { write(it) }
    }.toByteArray()

    private fun le(n: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
}
