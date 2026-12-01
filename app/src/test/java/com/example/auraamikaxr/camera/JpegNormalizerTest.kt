package com.example.auraamikaxr.camera

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegNormalizerTest {
    private val trimOnly = JpegNormalizer { _, _ -> error("Unexpected recompression") }

    @Test
    fun trimsAThreeMebibyteCameraBufferToItsRealEnd() {
        val jpeg = jpegFixture()
        val padded = jpeg.copyOf(3 * 1024 * 1024)
        val result = checkNotNull(trimOnly.normalize(padded))
        assertArrayEquals(jpeg, result.bytes)
        assertEquals(jpeg.size, result.trimmedBytes)
        assertFalse(result.recompressed)
        assertEquals(0, padded.last().toInt())
    }

    @Test
    fun ignoresEoiInsideLengthDelimitedMetadata() {
        val jpeg = jpegFixture()
        val withMetadata = jpeg.copyOfRange(0, 2) + appSegment(byteArrayOf(1, 0xFF.toByte(), 0xD9.toByte())) +
            jpeg.copyOfRange(2, jpeg.size)
        assertArrayEquals(withMetadata, checkNotNull(trimOnly.normalize(withMetadata.copyOf(withMetadata.size + 7))).bytes)
        val truncated = withMetadata.copyOfRange(0, 9).copyOf(1_000)
        assertRejected("source_structure") { trimOnly.normalize(truncated) }
    }

    @Test
    fun rejectsBrokenMarkersTrailingJunkAndTruncatedImages() {
        val jpeg = jpegFixture()
        val noSoi = jpeg.copyOf().apply { this[1] = 0 }
        val noEoi = jpeg.copyOf(jpeg.size - 2)
        val noImage = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        assertRejected("source_structure") { trimOnly.normalize(ByteArray(100)) }
        assertRejected("source_structure") { trimOnly.normalize(noSoi) }
        assertRejected("source_structure") { trimOnly.normalize(noEoi) }
        assertRejected("source_structure") { trimOnly.normalize(noImage) }
        assertRejected("source_trailer") { trimOnly.normalize(jpeg + byteArrayOf(4, 0xFF.toByte(), 0xD9.toByte())) }
    }

    @Test
    fun recompressesAtAndAboveTwoMebibytesAndValidatesReplacement() {
        val jpeg = jpegFixture()
        val output = ByteArrayOutputStream()
        output.write(jpeg.copyOfRange(0, 2))
        var remainder = JpegNormalizer.LIMIT_BYTES - jpeg.size
        while (remainder > 0) {
            val take = minOf(remainder, 60_000)
            output.write(appSegment(ByteArray(take - 4)))
            remainder -= take
        }
        output.write(jpeg.copyOfRange(2, jpeg.size))
        val exactLimit = output.toByteArray()
        assertEquals(JpegNormalizer.LIMIT_BYTES, exactLimit.size)
        val normalizer = JpegNormalizer { input, dimensions ->
            assertEquals(JpegNormalizer.LIMIT_BYTES, input.size)
            assertEquals(CameraSize(28, 16), dimensions)
            jpeg
        }
        val result = checkNotNull(normalizer.normalize(exactLimit.copyOf(exactLimit.size + 2)))
        assertTrue(result.recompressed)
        assertEquals(exactLimit.size, result.trimmedBytes)
        assertArrayEquals(jpeg, result.bytes)
        val oversized = exactLimit.copyOfRange(0, 2) + appSegment(ByteArray(10)) +
            exactLimit.copyOfRange(2, exactLimit.size)
        assertTrue(checkNotNull(JpegNormalizer { _, _ -> jpeg }.normalize(oversized)).recompressed)
        assertRejected("encoded_limits") { JpegNormalizer { _, _ -> exactLimit }.normalize(oversized) }
        assertRejected("encoded_structure") { JpegNormalizer { _, _ -> ByteArray(16) }.normalize(oversized) }
    }

    private fun appSegment(payload: ByteArray): ByteArray {
        val length = payload.size + 2
        return byteArrayOf(0xFF.toByte(), 0xED.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    @Test
    fun autoVisionFitsLandscapeAndPortraitWithoutUpscaling() {
        assertEquals(CameraSize(640, 360), fitVisionSize(CameraSize(1920, 1080)))
        assertEquals(CameraSize(270, 480), fitVisionSize(CameraSize(1080, 1920)))
        assertEquals(CameraSize(640, 480), fitVisionSize(CameraSize(1280, 960)))
        assertEquals(CameraSize(320, 240), fitVisionSize(CameraSize(320, 240)))
    }

    @Test
    fun autoVisionAlwaysResizesEvenBelowTheByteLimitAndRejectsOversizedOutput() {
        val original = jpegFixture(1920, 1080)
        val resized = jpegFixture(640, 360)
        val normalizer = JpegNormalizer { bytes, size ->
            assertArrayEquals(original, bytes)
            assertEquals(CameraSize(1920, 1080), size)
            resized
        }
        assertFalse(checkNotNull(normalizer.normalize(original)).recompressed)
        val result = checkNotNull(normalizer.normalize(original.copyOf(original.size + 8), fitForAutoVision = true))
        assertTrue(result.recompressed)
        assertArrayEquals(resized, result.bytes)
        assertRejected("encoded_limits") { JpegNormalizer { _, _ -> original }.normalize(original, fitForAutoVision = true) }
    }

    @Test
    fun nativeCameraBufferDiscardsNonZeroRemainderAtTheStructuralEoi() {
        val jpeg = jpegFixture()
        val cameraJpeg = jpeg.copyOfRange(0, 2) + appSegment(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) +
            jpeg.copyOfRange(2, jpeg.size)
        val reusedBuffer = cameraJpeg.copyOf(3 * 1024 * 1024).apply {
            this[cameraJpeg.size + 31] = 4
            this[cameraJpeg.size + 32] = 0xFF.toByte()
            this[cameraJpeg.size + 33] = 0xD9.toByte()
            this[lastIndex - 10] = 5
        }
        val result = trimOnly.normalize(reusedBuffer, allowCameraTrailer = true)
        assertEquals(cameraJpeg.size, result.trimmedBytes)
        assertTrue(result.discardedNonZeroTrailer)
        assertArrayEquals(cameraJpeg, result.bytes)
        assertRejected("source_structure") {
            trimOnly.normalize(cameraJpeg.copyOf(cameraJpeg.size - 2).copyOf(3 * 1024 * 1024), allowCameraTrailer = true)
        }
    }

    @Test
    fun acceptsSmallSixFortyByFourEightyOutputAndValidatesItsExactEnd() {
        val small = jpegFixture(640, 480)
        assertTrue(small.size < 17 * 1024)
        val normalizer = JpegNormalizer { _, _ -> small }
        val result = normalizer.normalize(jpegFixture(), fitForAutoVision = true)
        assertEquals(CameraSize(640, 480), result.size)
        assertArrayEquals(small, result.bytes)
        assertRejected("encoded_structure") {
            JpegNormalizer { _, _ -> small.copyOf(small.size + 1) }.normalize(small, fitForAutoVision = true)
        }
        assertRejected("reencode") {
            JpegNormalizer { _, _ -> null }.normalize(small, fitForAutoVision = true)
        }
    }

    private fun assertRejected(expectedStage: String, block: () -> Unit) {
        assertEquals(expectedStage, assertThrows(JpegNormalizationException::class.java, block).stage)
    }
}

internal fun jpegFixture(width: Int = 28, height: Int = 16): ByteArray = ByteArrayOutputStream().use {
    check(ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "jpg", it))
    it.toByteArray()
}
