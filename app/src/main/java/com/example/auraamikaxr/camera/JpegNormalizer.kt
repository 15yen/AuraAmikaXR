package com.example.auraamikaxr.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

internal data class NormalizedJpeg(
    val bytes: ByteArray,
    val size: CameraSize,
    val trimmedBytes: Int,
    val recompressed: Boolean,
    val discardedNonZeroTrailer: Boolean,
)

internal class JpegNormalizationException(val stage: String) : Exception()

internal fun interface JpegResizer {
    fun fit(bytes: ByteArray, size: CameraSize): ByteArray?
}

internal class JpegNormalizer(private val resizer: JpegResizer) {
    fun normalize(
        source: ByteArray,
        fitForAutoVision: Boolean = false,
        allowCameraTrailer: Boolean = false,
    ): NormalizedJpeg {
        val original = jpegExtent(source) ?: throw JpegNormalizationException("source_structure")
        val hasTrailer = source.indexOfLast { it != 0.toByte() } >= original.end
        if (hasTrailer && !allowCameraTrailer) throw JpegNormalizationException("source_trailer")
        val trimmed = if (original.end == source.size) source else source.copyOf(original.end)
        if (!fitForAutoVision && isWithinBudget(original.end, original.size)) {
            return NormalizedJpeg(trimmed, original.size, original.end, false, hasTrailer)
        }
        if (original.size.pixelCount > 4096L * 4096) throw JpegNormalizationException("source_dimensions")

        val resized = resizer.fit(trimmed, original.size) ?: throw JpegNormalizationException("reencode")
        val output = jpegExtent(resized)?.takeIf { it.end == resized.size }
            ?: throw JpegNormalizationException("encoded_structure")
        if (!isWithinBudget(resized.size, output.size) || output.size.width > 640 || output.size.height > 480) {
            throw JpegNormalizationException("encoded_limits")
        }
        return NormalizedJpeg(resized, output.size, original.end, true, hasTrailer)
    }

    private fun isWithinBudget(length: Int, size: CameraSize): Boolean =
        length < LIMIT_BYTES && size.pixelCount <= 4096L * 4096

    private data class JpegExtent(val size: CameraSize, val end: Int)

    // Walk the codestream from SOI. Camera2 may expose the full allocation instead of the
    // payload length. Ignore nested EXIF markers and cut at the first structural EOI.
    private fun jpegExtent(bytes: ByteArray): JpegExtent? {
        val end = bytes.size
        if (end < 4 || bytes.u(0) != 0xFF || bytes.u(1) != 0xD8) return null

        var position = 2
        var size: CameraSize? = null
        var inScan = false
        var sawScan = false
        while (position < end) {
            if (inScan) {
                while (position < end && bytes.u(position) != 0xFF) position++
            }
            if (position >= end || bytes.u(position++) != 0xFF) return null
            while (position < end && bytes.u(position) == 0xFF) position++
            if (position >= end) return null
            val marker = bytes.u(position++)
            if (inScan && (marker == 0 || marker in 0xD0..0xD7)) continue
            if (marker == 0xD9) return size?.takeIf { sawScan }?.let { JpegExtent(it, position) }
            if (marker == 0 || marker == 0xD8 || marker in 0xD0..0xD7 || position + 2 > end) return null
            val length = bytes.u16(position)
            if (length < 2 || length > end - position) return null
            if (marker in 0xC0..0xCF && marker !in NON_FRAME_MARKERS) {
                if (length < 8) return null
                val height = bytes.u16(position + 3)
                val width = bytes.u16(position + 5)
                if (width == 0 || height == 0) return null
                size = CameraSize(width, height)
            }
            inScan = marker == 0xDA
            if (inScan) {
                if (size == null || length < 6) return null
                sawScan = true
            }
            position += length
        }
        return null
    }

    private fun ByteArray.u(index: Int): Int = this[index].toInt() and 0xFF
    private fun ByteArray.u16(index: Int): Int = (u(index) shl 8) or u(index + 1)

    companion object {
        const val LIMIT_BYTES = 2 * 1024 * 1024
        private val NON_FRAME_MARKERS = setOf(0xC4, 0xC8, 0xCC)
    }
}

internal object AndroidJpegResizer : JpegResizer {
    override fun fit(bytes: ByteArray, size: CameraSize): ByteArray? {
        val (width, height) = fitVisionSize(size)
        val options = BitmapFactory.Options().apply {
            val ratio = minOf(size.width / width, size.height / height)
            inSampleSize = Integer.highestOneBit(ratio.coerceAtLeast(1))
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        try {
            val fitted = Bitmap.createScaledBitmap(bitmap, width, height, true)
            try {
                return ByteArrayOutputStream().use { output ->
                    if (fitted.compress(Bitmap.CompressFormat.JPEG, 75, output)) output.toByteArray() else null
                }
            } finally {
                if (fitted !== bitmap) fitted.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }
}

internal fun fitVisionSize(size: CameraSize): CameraSize {
    val scale = minOf(1.0, 640.0 / size.width, 480.0 / size.height)
    return CameraSize(
        (size.width * scale).roundToInt().coerceAtLeast(1),
        (size.height * scale).roundToInt().coerceAtLeast(1),
    )
}
