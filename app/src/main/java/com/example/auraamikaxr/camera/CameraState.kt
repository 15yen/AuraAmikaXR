package com.example.auraamikaxr.camera

enum class CameraLensFacing(val label: String) {
    BACK("BACK"),
    FRONT("FRONT"),
    EXTERNAL("EXTERNAL"),
    UNKNOWN("UNKNOWN"),
}

enum class CameraHardwareLevel(val label: String) {
    LEVEL_3("LEVEL_3"),
    FULL("FULL"),
    LIMITED("LIMITED"),
    EXTERNAL("EXTERNAL"),
    LEGACY("LEGACY"),
    UNKNOWN("UNKNOWN"),
}

enum class CameraCaptureFormat(val label: String) {
    JPEG("JPEG"),
    YUV_420_888("YUV_420_888"),
}

/**
 * Pure Kotlin width/height value type to avoid Android framework dependencies in JVM unit tests.
 */
data class CameraSize(
    val width: Int,
    val height: Int,
) {
    val pixelCount: Long
        get() = width.toLong() * height.toLong()

    val label: String
        get() = "${width}x${height}"
}

/**
 * Structured metadata for a single camera dynamically enumerated via Camera2 `CameraManager`.
 */
data class CameraDeviceInfo(
    val id: String,
    val lensFacing: CameraLensFacing,
    val hardwareLevel: CameraHardwareLevel,
    val sensorOrientation: Int = 0,
    val isBackwardCompatible: Boolean = true,
    val isMonochrome: Boolean = false,
    val supportsDepthOutput: Boolean = false,
    val jpegSizes: List<CameraSize> = emptyList(),
    val yuv420Sizes: List<CameraSize> = emptyList(),
    val selectedFormat: CameraCaptureFormat? = null,
    val selectedResolution: CameraSize? = null,
    val selectionScore: Int = Int.MIN_VALUE,
    val enumerationError: String? = null,
) {
    val supportsJpeg: Boolean
        get() = jpegSizes.isNotEmpty()

    val supportsYuv420: Boolean
        get() = yuv420Sizes.isNotEmpty()

    val isCaptureEligible: Boolean
        get() = enumerationError == null && (supportsJpeg || supportsYuv420) && selectedFormat != null && selectedResolution != null

    fun supportedFormatsSummary(): String {
        val formats = buildList {
            if (supportsJpeg) add("JPEG(${jpegSizes.size})")
            if (supportsYuv420) add("YUV_420_888(${yuv420Sizes.size})")
        }
        return if (formats.isEmpty()) "NONE" else formats.joinToString(", ")
    }

    fun formatDiagnosticLine(): String {
        val colorTag = if (isMonochrome) "MONO" else "RGB"
        val res = selectedResolution?.label ?: "N/A"
        val fmt = selectedFormat?.label ?: "NONE"
        val err = enumerationError?.let { ", error=$it" }.orEmpty()
        return "id=$id, facing=${lensFacing.label}, hw=${hardwareLevel.label}, sensor=$colorTag, backward=$isBackwardCompatible, formats=[${supportedFormatsSummary()}], selected=$fmt@$res, score=$selectionScore$err"
    }
}
