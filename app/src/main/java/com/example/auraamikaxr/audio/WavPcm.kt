package com.example.auraamikaxr.audio

import kotlin.math.roundToInt

internal data class WavPcm(val sampleRate: Int, val channels: Int, val samples: ShortArray) {
    val frames: Int get() = samples.size / channels
}

/** RIFF/WAVE blocks may arrive in any order and ancillary chunks can be padded. */
internal object WavParser {
    fun parse(bytes: ByteArray): WavPcm {
        if (bytes.size < 12 || !bytes.tag(0, "RIFF") || !bytes.tag(8, "WAVE")) invalid()
        val end = bytes.u32(4) + 8
        if (end !in 12L..bytes.size.toLong()) invalid()
        var position = 12
        var format: Format? = null
        var dataStart = -1
        var dataSize = 0
        while (position + 8 <= end) {
            val size = bytes.u32(position + 4)
            val data = position + 8
            val next = data + size + (size and 1L)
            if (next > end) invalid()
            when {
                bytes.tag(position, "fmt ") && format == null -> format = readFormat(bytes, data, size)
                bytes.tag(position, "data") && dataStart == -1 -> {
                    dataStart = data
                    dataSize = size.toInt()
                }
            }
            position = next.toInt()
        }
        val fmt = format ?: invalid()
        if (position.toLong() != end || dataStart < 0 || dataSize == 0 || dataSize % fmt.frameBytes != 0) invalid()
        val samples = ShortArray(dataSize / fmt.sampleBytes)
        var offset = dataStart
        for (i in samples.indices) {
            val value = when {
                fmt.encoding == 3 -> {
                    val sample = Float.fromBits(bytes.u32(offset).toInt())
                    if (sample.isFinite()) (sample.coerceIn(-1f, 1f) * 32768f).roundToInt() else 0
                }
                fmt.sampleBytes == 1 -> (bytes.u8(offset) - 128) shl 8
                fmt.sampleBytes == 2 -> bytes.u16(offset).toShort().toInt()
                else -> bytes.u16(offset + fmt.sampleBytes - 2).toShort().toInt()
            }
            samples[i] = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            offset += fmt.sampleBytes
        }
        return WavPcm(fmt.rate, fmt.channels, samples)
    }

    private data class Format(val encoding: Int, val rate: Int, val channels: Int, val sampleBytes: Int) {
        val frameBytes: Int get() = channels * sampleBytes
    }

    private fun readFormat(bytes: ByteArray, offset: Int, size: Long): Format {
        if (size < 16) invalid()
        val tag = bytes.u16(offset)
        val encoding = if (tag == 0xFFFE) {
            // WAVE_FORMAT_EXTENSIBLE carries a 128-bit subtype GUID with PCM/float in the first word.
            if (size < 40 || bytes.u16(offset + 16) < 22 ||
                !EXTENSIBLE_GUID_TAIL.indices.all { bytes.u8(offset + 26 + it) == EXTENSIBLE_GUID_TAIL[it] }
            ) invalid()
            bytes.u16(offset + 24)
        } else tag
        val channels = bytes.u16(offset + 2)
        val rate = bytes.u32(offset + 4)
        val bits = bytes.u16(offset + 14)
        val validBits = when (encoding) {
            1 -> bits in setOf(8, 16, 24, 32)
            3 -> bits == 32
            else -> false
        }
        if (!validBits || channels !in 1..2 || rate !in 4_000L..192_000L) invalid()
        val result = Format(encoding, rate.toInt(), channels, bits / 8)
        if (bytes.u16(offset + 12) != result.frameBytes ||
            bytes.u32(offset + 8) != rate * result.frameBytes
        ) invalid()
        return result
    }

    private fun invalid(): Nothing = throw AudioFailure("invalid_wav")
    private fun ByteArray.tag(i: Int, tag: String): Boolean = tag.indices.all { u8(i + it) == tag[it].code }
    private fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xff
    private fun ByteArray.u16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
    private fun ByteArray.u32(i: Int): Long = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
    private val EXTENSIBLE_GUID_TAIL = intArrayOf(0, 0, 0, 0, 0x10, 0, 0x80, 0, 0, 0xAA, 0, 0x38, 0x9B, 0x71)
}
