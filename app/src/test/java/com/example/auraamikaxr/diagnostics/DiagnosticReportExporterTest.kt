package com.example.auraamikaxr.diagnostics

import com.example.auraamikaxr.camera.CameraSize
import com.example.auraamikaxr.network.VisionStatus
import com.example.auraamikaxr.tracking.SpatialPlacementMode
import com.example.auraamikaxr.tracking.SpatialTrackingUiState
import com.example.auraamikaxr.vision.CaptureSummary
import com.example.auraamikaxr.vision.VisionPhase
import com.example.auraamikaxr.vision.VisionState
import com.example.auraamikaxr.xr.XrSessionStatus
import com.example.auraamikaxr.xr.XrSessionUiState
import com.example.auraamikaxr.xr.XrSpaceMode
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticReportExporterTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun reportIncludesSpatialSnapshotAndStructuredLogs() {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink, clockMillis = { 0L })
        logger.info(DiagnosticCategory.NETWORK, "HEALTH_OK", "GET /health HTTP 200")
        val report = DiagnosticReportExporter.format(
            XrSessionUiState(sessionStatus = XrSessionStatus.ACTIVE, spaceMode = XrSpaceMode.FULL_SPACE),
            SpatialTrackingUiState(placementMode = SpatialPlacementMode.WORLD_ANCHORED),
            logger.entries.value, Instant.EPOCH, ZoneOffset.UTC,
        )

        assertTrue(report.contains("Active / Full Space"))
        assertTrue(report.contains("WORLD_ANCHORED"))
        assertTrue(report.contains("00:00:00.000 I/AuraAmikaXR [NETWORK][HEALTH_OK] GET /health HTTP 200"))
    }

    @Test
    fun sharingOmitsHostPathAndModelEvenForEntriesWithRawDetails() {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink)
        logger.info(DiagnosticCategory.WEBVIEW, "EXTERNAL_RESOURCE_BLOCKED", "host=private.example")
        logger.warn(DiagnosticCategory.WEBVIEW, "HTTP_ERROR",
            "HTTP 404 · mainFrame=false · path=/avatar_models/private-model/texture.png",
            IllegalStateException("private.example"))
        logger.info(DiagnosticCategory.AVATAR, "AVATAR_MODEL_READY", "model=private-model, motions=12, emotions=3")
        val report = DiagnosticReportExporter.format(XrSessionUiState(), SpatialTrackingUiState(), logger.entries.value)
        assertTrue(report.contains("external_host"))
        assertTrue(report.contains("HTTP 404 · mainFrame=false"))
        assertTrue(report.contains("motions=12, emotions=3"))
        assertFalse(report.contains("private"))
        assertFalse(report.contains("texture.png"))
    }

    @Test
    fun savesDistinctReportsInDiagnosticsSubdirectory() {
        val first = DiagnosticReportExporter.save(temp.root, "日本語のログ")
        val second = DiagnosticReportExporter.save(temp.root, "別のログ")

        assertEquals(temp.root.resolve("diagnostics"), first.parentFile)
        assertNotEquals(first, second)
        assertEquals("日本語のログ", first.readText(Charsets.UTF_8))
        assertEquals("別のログ", second.readText(Charsets.UTF_8))
    }

    @Test
    fun exportsVisionMetadataWithoutTheDescription() {
        val vision = VisionState(
            permissionGranted = true,
            active = true,
            phase = VisionPhase.Described,
            capture = CaptureSummary("rgb", CameraSize(1920, 1080), CameraSize(640, 360), "JPEG",
                3_145_728, 334_534, 17_000, 82, false, true),
            status = VisionStatus(true, true, 1, "private caption", 0.5),
        )
        val report = DiagnosticReportExporter.format(XrSessionUiState(), SpatialTrackingUiState(), emptyList(), vision = vision)
        assertTrue(report.contains("id=rgb · 1920x1080 · JPEG · 82 ms"))
        assertTrue(report.contains("original=3145728 B · trimmed=334534 B · normalized=17000 B (640x360)"))
        assertTrue(report.contains("feed_connected=true · camera_clients=1"))
        assertFalse(report.contains("private caption"))
    }
}
