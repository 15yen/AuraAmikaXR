package com.example.auraamikaxr.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CameraSelectorTest {

    @Test
    fun selectsRgbOutwardCameraOverMonochromeTrackingAndFrontCamerasWithoutHardcodedIds() {
        val slamMonoCamera = CameraDeviceInfo(
            id = "cam_slam_left",
            lensFacing = CameraLensFacing.BACK,
            hardwareLevel = CameraHardwareLevel.FULL,
            isBackwardCompatible = true,
            isMonochrome = true,
            jpegSizes = listOf(CameraSize(640, 480)),
        )
        val frontRgbCamera = CameraDeviceInfo(
            id = "cam_user_front",
            lensFacing = CameraLensFacing.FRONT,
            hardwareLevel = CameraHardwareLevel.FULL,
            isBackwardCompatible = true,
            isMonochrome = false,
            jpegSizes = listOf(CameraSize(1280, 720)),
        )
        val externalRgbCamera = CameraDeviceInfo(
            id = "aura_rgb_ext_42",
            lensFacing = CameraLensFacing.EXTERNAL,
            hardwareLevel = CameraHardwareLevel.LIMITED,
            isBackwardCompatible = true,
            isMonochrome = false,
            jpegSizes = listOf(CameraSize(1280, 720), CameraSize(1920, 1080)),
        )
        val depthOnlyCamera = CameraDeviceInfo(
            id = "cam_depth_0",
            lensFacing = CameraLensFacing.BACK,
            hardwareLevel = CameraHardwareLevel.LIMITED,
            isBackwardCompatible = false,
            supportsDepthOutput = true,
            jpegSizes = emptyList(),
            yuv420Sizes = emptyList(),
        )

        val selected = CameraSelector.selectBestCamera(
            listOf(slamMonoCamera, frontRgbCamera, externalRgbCamera, depthOnlyCamera),
        )

        assertNotNull(selected)
        assertEquals("aura_rgb_ext_42", selected!!.id)
        assertEquals(CameraCaptureFormat.JPEG, selected.selectedFormat)
        assertEquals(CameraSize(1920, 1080), selected.selectedResolution)
        assertFalse(CameraSelector.evaluate(depthOnlyCamera).isCaptureEligible)
    }

    @Test
    fun prefersJpegOverYuvOnlyAndFallsBackToYuvWhenJpegUnavailable() {
        val yuvOnlyBack = CameraDeviceInfo(
            id = "cam_yuv_back",
            lensFacing = CameraLensFacing.BACK,
            hardwareLevel = CameraHardwareLevel.FULL,
            isBackwardCompatible = true,
            isMonochrome = false,
            jpegSizes = emptyList(),
            yuv420Sizes = listOf(CameraSize(1280, 720)),
        )
        val jpegBack = CameraDeviceInfo(
            id = "cam_jpeg_back",
            lensFacing = CameraLensFacing.BACK,
            hardwareLevel = CameraHardwareLevel.LIMITED,
            isBackwardCompatible = true,
            isMonochrome = false,
            jpegSizes = listOf(CameraSize(1280, 720)),
            yuv420Sizes = listOf(CameraSize(1280, 720)),
        )

        assertEquals("cam_jpeg_back", CameraSelector.selectBestCamera(listOf(yuvOnlyBack, jpegBack))?.id)

        val fallback = CameraSelector.selectBestCamera(listOf(yuvOnlyBack))
        assertNotNull(fallback)
        assertEquals("cam_yuv_back", fallback!!.id)
        assertEquals(CameraCaptureFormat.YUV_420_888, fallback.selectedFormat)
        assertEquals(CameraSize(1280, 720), fallback.selectedResolution)
    }

    @Test
    fun resolutionSelectionRespects1080pCapAndFallsBackToSmallestWhenAllExceedCap() {
        val mixedSizes = listOf(
            CameraSize(640, 480),
            CameraSize(1280, 720),
            CameraSize(1920, 1080),
            CameraSize(4032, 3024),
        )
        assertEquals(
            CameraSize(1920, 1080),
            CameraSelector.selectCaptureResolution(mixedSizes),
        )

        val oversizedOnly = listOf(
            CameraSize(4032, 3024),
            CameraSize(2560, 1440),
            CameraSize(3840, 2160),
        )
        assertEquals(
            CameraSize(2560, 1440),
            CameraSelector.selectCaptureResolution(oversizedOnly),
        )

        assertNull(CameraSelector.selectCaptureResolution(emptyList()))
    }

    @Test
    fun returnsNullWhenNoEligibleCameraExists() {
        val errored = CameraDeviceInfo(
            id = "broken_cam",
            lensFacing = CameraLensFacing.BACK,
            hardwareLevel = CameraHardwareLevel.UNKNOWN,
            enumerationError = "CameraAccessException",
        )
        assertNull(CameraSelector.selectBestCamera(listOf(errored)))
        assertNull(CameraSelector.selectBestCamera(emptyList()))
    }
}
