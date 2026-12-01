package com.example.auraamikaxr.camera

import java.nio.ByteBuffer

/**
 * Pure Kotlin YUV_420_888 plane packer that outputs tightly-packed NV21 (`Y` followed by
 * interleaved `V, U`) bytes while respecting arbitrary `rowStride` and `pixelStride` values.
 *
 * Used as a fallback when a Camera2 device supports `ImageFormat.YUV_420_888` but not direct
 * `ImageFormat.JPEG` output.
 */
object YuvToNv21Converter {

    fun extractPlaneBytes(buffer: ByteBuffer): ByteArray {
        val duplicate = buffer.duplicate()
        duplicate.rewind()
        val bytes = ByteArray(duplicate.remaining())
        duplicate.get(bytes)
        return bytes
    }

    fun packYuv420888ToNv21(
        width: Int,
        height: Int,
        yBytes: ByteArray,
        yRowStride: Int,
        yPixelStride: Int,
        uBytes: ByteArray,
        uRowStride: Int,
        uPixelStride: Int,
        vBytes: ByteArray,
        vRowStride: Int,
        vPixelStride: Int,
    ): ByteArray {
        require(width > 0 && height > 0) { "Invalid image dimensions: ${width}x${height}" }
        require(yRowStride >= width && yPixelStride >= 1) {
            "Invalid Y strides: row=$yRowStride, pixel=$yPixelStride"
        }
        require(uPixelStride >= 1 && vPixelStride >= 1) {
            "Invalid chroma pixel strides: u=$uPixelStride, v=$vPixelStride"
        }

        val ySize = width * height
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val nv21 = ByteArray(ySize + chromaWidth * chromaHeight * 2)

        // Copy Y plane
        var dstIndex = 0
        for (row in 0 until height) {
            val rowOffset = row * yRowStride
            if (yPixelStride == 1 && rowOffset + width <= yBytes.size) {
                System.arraycopy(yBytes, rowOffset, nv21, dstIndex, width)
                dstIndex += width
            } else {
                for (col in 0 until width) {
                    val srcIndex = rowOffset + col * yPixelStride
                    nv21[dstIndex++] = if (srcIndex < yBytes.size) yBytes[srcIndex] else 0
                }
            }
        }

        // Interleave V and U planes (NV21 order: V then U)
        for (row in 0 until chromaHeight) {
            val vRowOffset = row * vRowStride
            val uRowOffset = row * uRowStride
            for (col in 0 until chromaWidth) {
                val vIndex = vRowOffset + col * vPixelStride
                val uIndex = uRowOffset + col * uPixelStride
                nv21[dstIndex++] = if (vIndex < vBytes.size) vBytes[vIndex] else 128.toByte()
                nv21[dstIndex++] = if (uIndex < uBytes.size) uBytes[uIndex] else 128.toByte()
            }
        }

        return nv21
    }
}
