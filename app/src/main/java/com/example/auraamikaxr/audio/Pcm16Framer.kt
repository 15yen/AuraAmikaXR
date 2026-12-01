package com.example.auraamikaxr.audio

import kotlin.math.sqrt

/** Streaming mono resampling. Carries the interpolation position and the partial frame across reads. */
internal class Pcm16Framer(private val sourceRate: Int) {
    init { require(sourceRate > 0) }
    private val frame = ByteArray(FRAME_BYTES)
    private var slot = 0
    private var previous: Short? = null
    private var untilOutput = 0L

    fun push(samples: ShortArray, count: Int, emit: (ByteArray) -> Unit) {
        require(count in 0..samples.size)
        for (index in 0 until count) {
            val sample = samples[index]
            val prior = previous
            if (sourceRate == SAMPLE_RATE || prior == null) {
                append(sample, emit)
                untilOutput = sourceRate.toLong()
            } else {
                while (untilOutput <= SAMPLE_RATE) {
                    val interpolated = prior.toInt() + (sample.toInt() - prior) * untilOutput / SAMPLE_RATE
                    append(interpolated.toShort(), emit)
                    untilOutput += sourceRate
                }
                untilOutput -= SAMPLE_RATE
            }
            previous = sample
        }
    }

    /** An explicit mic stop pads the last partial frame before the JSON stop event. */
    fun finish(emit: (ByteArray) -> Unit) {
        if (slot == 0) return
        frame.fill(0, slot)
        emit(frame.copyOf())
        slot = 0
    }

    private fun append(sample: Short, emit: (ByteArray) -> Unit) {
        frame[slot++] = sample.toByte()
        frame[slot++] = (sample.toInt() shr 8).toByte()
        if (slot == FRAME_BYTES) {
            emit(frame.copyOf())
            slot = 0
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_BYTES = 1_024
    }
}

internal fun normalizedRms(samples: ShortArray, start: Int, end: Int): Float {
    require(start in 0..end && end <= samples.size)
    if (start == end) return 0f
    var squareSum = 0.0
    for (i in start until end) {
        val normalized = samples[i] / 32768.0
        squareSum += normalized * normalized
    }
    return sqrt(squareSum / (end - start)).toFloat().coerceIn(0f, 1f)
}
