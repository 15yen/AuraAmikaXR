package com.example.auraamikaxr.camera

import kotlin.math.abs

/**
 * Pure Kotlin dynamic Camera2 RGB camera and resolution selector.
 *
 * Strictly avoids hardcoding camera IDs (such as "0" or "1"): selection is driven exclusively by
 * `CameraCharacteristics`-derived capabilities, format support, lens facing, hardware level, and
 * capture resolution suitability for simultaneous XR 3D rendering.
 */
object CameraSelector {
    const val MAX_PREFERRED_WIDTH: Int = 1920
    const val MAX_PREFERRED_HEIGHT: Int = 1080
    private const val TARGET_ASPECT_RATIO: Double = 16.0 / 9.0

    /**
     * Evaluates a raw enumerated camera, determining its preferred still-capture format,
     * resolution, and RGB suitability score.
     */
    fun evaluate(raw: CameraDeviceInfo): CameraDeviceInfo {
        if (raw.enumerationError != null) {
            return raw.copy(
                selectedFormat = null,
                selectedResolution = null,
                selectionScore = Int.MIN_VALUE,
            )
        }

        val (format, resolution) = when {
            raw.jpegSizes.isNotEmpty() -> {
                CameraCaptureFormat.JPEG to selectCaptureResolution(raw.jpegSizes)
            }
            raw.yuv420Sizes.isNotEmpty() -> {
                CameraCaptureFormat.YUV_420_888 to selectCaptureResolution(raw.yuv420Sizes)
            }
            else -> null to null
        }

        if (format == null || resolution == null) {
            return raw.copy(
                selectedFormat = null,
                selectedResolution = null,
                selectionScore = Int.MIN_VALUE,
            )
        }

        var score = 0
        if (raw.isBackwardCompatible) {
            score += 100
        }
        score += when (format) {
            CameraCaptureFormat.JPEG -> 40
            CameraCaptureFormat.YUV_420_888 -> 20
        }

        // Prefer outward-facing RGB sensors (BACK or EXTERNAL on tethered/XR glasses) over FRONT.
        score += when (raw.lensFacing) {
            CameraLensFacing.BACK -> 30
            CameraLensFacing.EXTERNAL -> 25
            CameraLensFacing.FRONT -> 10
            CameraLensFacing.UNKNOWN -> 0
        }

        score += when (raw.hardwareLevel) {
            CameraHardwareLevel.LEVEL_3, CameraHardwareLevel.FULL -> 15
            CameraHardwareLevel.LIMITED, CameraHardwareLevel.EXTERNAL -> 10
            CameraHardwareLevel.LEGACY -> 5
            CameraHardwareLevel.UNKNOWN -> 0
        }

        return raw.copy(
            selectedFormat = format,
            selectedResolution = resolution,
            selectionScore = score,
        )
    }

    /**
     * Evaluates all discovered cameras and selects the highest-scoring capture-eligible RGB camera.
     */
    fun selectBestCamera(cameras: List<CameraDeviceInfo>): CameraDeviceInfo? {
        return cameras
            .filterNot { it.isMonochrome }
            .map { evaluate(it) }
            .filter { it.isCaptureEligible }
            .sortedWith(
                compareByDescending<CameraDeviceInfo> { it.selectionScore }
                    .thenByDescending { it.selectedResolution?.pixelCount ?: 0L }
                    .thenBy { it.id }
            )
            .firstOrNull()
    }

    /**
     * Selects a balanced still-capture resolution suitable for concurrent XR rendering:
     * picks the largest supported size within 1920x1080 (preferring aspect ratio close to 16:9),
     * or the smallest available size if all sizes exceed 1920x1080.
     */
    fun selectCaptureResolution(
        sizes: List<CameraSize>,
        maxWidth: Int = MAX_PREFERRED_WIDTH,
        maxHeight: Int = MAX_PREFERRED_HEIGHT,
    ): CameraSize? {
        val valid = sizes.filter { it.width > 0 && it.height > 0 }
        if (valid.isEmpty()) return null

        val withinCap = valid.filter { size ->
            val longSide = maxOf(size.width, size.height)
            val shortSide = minOf(size.width, size.height)
            longSide <= maxOf(maxWidth, maxHeight) && shortSide <= minOf(maxWidth, maxHeight)
        }

        return if (withinCap.isNotEmpty()) {
            withinCap.sortedWith(
                compareByDescending<CameraSize> { it.pixelCount }
                    .thenBy { aspectRatioDistance(it) }
                    .thenByDescending { it.width }
            ).first()
        } else {
            valid.sortedWith(
                compareBy<CameraSize> { it.pixelCount }
                    .thenBy { aspectRatioDistance(it) }
                    .thenBy { it.width }
            ).first()
        }
    }

    private fun aspectRatioDistance(size: CameraSize): Double {
        val longSide = maxOf(size.width, size.height).toDouble()
        val shortSide = minOf(size.width, size.height).toDouble()
        return abs((longSide / shortSide) - TARGET_ASPECT_RATIO)
    }
}
