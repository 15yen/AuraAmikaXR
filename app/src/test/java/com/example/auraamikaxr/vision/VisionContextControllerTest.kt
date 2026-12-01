package com.example.auraamikaxr.vision

import com.example.auraamikaxr.camera.CameraShot
import com.example.auraamikaxr.camera.CameraCaptureException
import com.example.auraamikaxr.camera.CameraSize
import com.example.auraamikaxr.camera.JpegNormalizer
import com.example.auraamikaxr.camera.StillCamera
import com.example.auraamikaxr.camera.jpegFixture
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import com.example.auraamikaxr.network.ServerEndpoint
import com.example.auraamikaxr.network.VisionFeed
import com.example.auraamikaxr.network.VisionStatus
import com.example.auraamikaxr.network.VisionTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VisionContextControllerTest {
    @Test
    fun captureSendsTrimmedJpegAndPollsDescriptionUntilThirtySecondTimeout() = runTest {
        val fixture = fixture()
        val (controller, _, network) = fixture
        controller.capture(endpoint)
        runCurrent()

        assertEquals(VisionPhase.Described, controller.state.value.phase)
        assertEquals("scene", controller.state.value.status?.description)
        assertEquals(1, network.feed.sent)
        assertArrayEquals(jpegFixture(), network.feed.frames.first())
        assertEquals(3 * 1024 * 1024, controller.state.value.capture?.originalBytes)
        assertEquals(jpegFixture().size, controller.state.value.capture?.sentBytes)
        assertEquals("rgb-dynamic", controller.state.value.capture?.cameraId)

        advanceTimeBy(1_749)
        assertEquals(1, network.feed.sent)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, network.feed.sent)
        assertTrue(network.polls >= 2)

        advanceTimeBy(28_250)
        runCurrent()
        assertTrue(network.feed.closed)
        assertEquals(VisionPhase.Idle, controller.state.value.phase)
        assertEquals("", controller.state.value.status?.description)
        val calls = network.polls
        advanceTimeBy(2_000)
        assertEquals(calls, network.polls)
    }

    @Test
    fun pauseAndDestroyReleaseCameraAndCancelPendingHttpAndFeed() = runTest {
        val (controller, camera, network) = fixture()
        network.pollBlock = { awaitCancellation() }
        controller.setKeepWarm(true)
        controller.capture(endpoint)
        runCurrent()
        assertEquals(listOf(true), camera.warmArguments)
        assertEquals(VisionPhase.Waiting, controller.state.value.phase)
        controller.pause()
        assertTrue(network.feed.closed)
        runCurrent()
        assertEquals(1, network.cancelledPolls)
        assertEquals(1, camera.closes)
        controller.destroy()
        runCurrent()
        assertEquals(1, camera.releases)
    }

    @Test
    fun manualCloseAndRevokedPermissionStopTheWindow() = runTest {
        val (controller, camera, network) = fixture()
        controller.capture(endpoint)
        runCurrent()
        controller.close()
        assertTrue(network.feed.closed)
        runCurrent()
        assertFalse(controller.state.value.active)
        controller.capture(endpoint)
        runCurrent()
        assertTrue(controller.state.value.active)
        controller.updatePermission(false)
        runCurrent()
        assertTrue(network.feed.closed)
        assertEquals(VisionPhase.Error, controller.state.value.phase)
        assertEquals(2, camera.closes)
    }

    @Test
    fun deniedCameraDoesNotOpenHardwareOrNetwork() = runTest {
        val (controller, camera, network) = fixture(permission = false)
        controller.capture(endpoint)
        runCurrent()
        assertEquals(VisionPhase.Error, controller.state.value.phase)
        assertFalse(controller.state.value.active)
        assertTrue(camera.warmArguments.isEmpty())
        assertEquals(0, network.openCount)
        assertEquals(0, network.polls)
    }

    @Test
    fun detectsRevocationBeforeOfferingAnotherFrame() = runTest {
        var permission = true
        val (controller, _, network) = fixture(hasPermission = { permission })
        controller.capture(endpoint)
        runCurrent()
        assertEquals(1, network.feed.sent)
        permission = false
        advanceTimeBy(1_750)
        runCurrent()
        assertTrue(network.feed.closed)
        assertEquals(1, network.feed.sent)
        assertFalse(controller.state.value.permissionGranted)
    }

    @Test
    fun disabledVlmClosesFeedAndFeedDisconnectionCanRecover() = runTest {
        val (controller, _, network) = fixture()
        network.current = VisionStatus(true, false, 1, "stale", 0.1)
        controller.capture(endpoint)
        runCurrent()
        assertEquals(VisionPhase.Error, controller.state.value.phase)
        assertEquals("", controller.state.value.status?.description)
        assertTrue(controller.state.value.active)
        network.current = VisionStatus(true, true, 1, "fresh", 0.2)
        advanceTimeBy(900)
        runCurrent()
        assertEquals(VisionPhase.Described, controller.state.value.phase)
        network.current = VisionStatus(false, null, 1, "", null)
        advanceTimeBy(900)
        runCurrent()
        assertEquals(VisionPhase.Error, controller.state.value.phase)
        assertFalse(controller.state.value.active)
        assertTrue(network.feed.closed)
    }

    @Test
    fun waitsForQuestionHandoffAndClosesEvenWithoutIt() = runTest {
        val (controller, _, network) = fixture()
        val handoff = MutableStateFlow(false)
        controller.capture(endpoint)
        runCurrent()
        controller.afterQuestion(handoff)
        runCurrent()
        advanceTimeBy(2_000)
        assertFalse(network.feed.closed)
        assertTrue(controller.state.value.awaitingHandoff)

        handoff.value = true
        runCurrent()
        assertTrue(network.feed.closed)
        assertFalse(controller.state.value.awaitingHandoff)

        controller.capture(endpoint)
        runCurrent()
        handoff.value = false
        controller.afterQuestion(handoff)
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(network.feed.closed)
        assertFalse(controller.state.value.active)
    }

    @Test
    fun autoOptInWaitsForDialogAndKeepsOneFeedThroughQuestionsThenReturnsToManual() = runTest {
        val (controller, camera, network) = fixture()
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        assertEquals(0, network.openCount)
        controller.setDialogEndpoint(null)
        controller.setAutoEnabled(true)
        runCurrent()
        assertTrue(controller.state.value.autoEnabled)
        assertFalse(controller.state.value.autoActive)
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        assertTrue(controller.state.value.autoActive)
        assertEquals(listOf(true), camera.warmArguments)
        assertTrue(checkNotNull(controller.state.value.capture).recompressed)
        val autoFeed = network.feed
        controller.afterQuestion(MutableStateFlow(true))
        advanceTimeBy(1_749)
        assertEquals(1, autoFeed.sent)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, autoFeed.sent)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(1, network.openCount)
        assertFalse(autoFeed.closed)
        assertFalse(controller.state.value.awaitingHandoff)
        controller.setAutoEnabled(false)
        assertTrue(autoFeed.closed)
        assertFalse(controller.state.value.autoActive)
        controller.capture(endpoint)
        runCurrent()
        assertEquals(false, camera.warmArguments.last())
        assertFalse(checkNotNull(controller.state.value.capture).recompressed)
        controller.afterQuestion(MutableStateFlow(true))
        runCurrent()
        assertTrue(network.feed.closed)
    }

    @Test
    fun disconnectPauseAndPermissionLossStopAutoCapturePollAndFeed() = runTest {
        var permission = true
        val (controller, camera, network) = fixture(hasPermission = { permission })
        network.pollBlock = { awaitCancellation() }
        controller.setAutoEnabled(true)
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        controller.setDialogEndpoint(null)
        assertTrue(network.feed.closed)
        runCurrent()
        assertEquals(1, network.cancelledPolls)
        assertEquals(1, camera.closes)
        advanceTimeBy(2_000)
        assertEquals(1, camera.warmArguments.size)
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        assertEquals(2, network.openCount)
        controller.pause()
        assertTrue(network.feed.closed)
        controller.setDialogEndpoint(null)
        controller.setDialogEndpoint(endpoint)
        advanceTimeBy(2_000)
        assertEquals(2, network.openCount)
        controller.resume(true)
        runCurrent()
        assertEquals(3, network.openCount)
        camera.captureDelayMs = 1_000
        advanceTimeBy(1_750)
        runCurrent()
        assertEquals(1, camera.inFlight)
        permission = false
        controller.updatePermission(false)
        assertTrue(network.feed.closed)
        runCurrent()
        assertEquals(0, camera.inFlight)
        assertEquals(3, network.cancelledPolls)
        assertEquals(3, camera.closes)
        assertTrue(controller.state.value.autoEnabled)
        assertFalse(controller.state.value.autoActive)
    }

    @Test
    fun speechIsThrottledAndManualTapsCoalesceWhileCapturing() = runTest {
        val (controller, camera, network) = fixture()
        controller.setAutoEnabled(true)
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        advanceTimeBy(799)
        controller.onSpeechStart()
        runCurrent()
        assertEquals(1, network.feed.sent)
        advanceTimeBy(1)
        camera.captureDelayMs = 250
        controller.onSpeechStart()
        runCurrent()
        assertEquals(2, camera.warmArguments.size)
        assertEquals(1, camera.inFlight)
        controller.onSpeechStart()
        repeat(10) { controller.capture(endpoint) }
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, camera.maxConcurrent)
        assertEquals(3, network.feed.sent)
        assertEquals(1, network.openCount)
        advanceTimeBy(1_750)
        runCurrent()
        advanceTimeBy(250)
        runCurrent()
        assertEquals(4, network.feed.sent)
        assertTrue(controller.state.value.autoActive)
        assertEquals(1, camera.maxConcurrent)
        controller.stopSharing()
        assertFalse(controller.state.value.autoEnabled)
        assertTrue(network.feed.closed)
    }

    @Test
    fun blockedSocketSendsOnlyTheLatestFrameWhenTheQueueDrains() = runTest {
        val (controller, camera, network) = fixture()
        network.blockOnOpen = true
        controller.setAutoEnabled(true)
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        advanceTimeBy(3_500)
        runCurrent()
        assertEquals(3, camera.warmArguments.size)
        assertEquals(0, network.feed.sent)
        assertEquals(null, controller.state.value.capture)
        assertTrue(network.feed.blockedOffers > 0)
        network.feed.busy = false
        advanceTimeBy(150)
        runCurrent()
        assertEquals(1, network.openCount)
        assertEquals(1, network.feed.sent)
        assertArrayEquals(camera.jpeg(3), network.feed.frames.single())
        controller.stopSharing()
    }

    @Test
    fun automaticVisionSendsTwelveFramesIncludingReusedCameraBuffers() = runTest {
        val wireJpeg = jpegFixture(640, 360)
        val (controller, camera, network) = fixture(normalizer = JpegNormalizer { _, _ -> wireJpeg })
        camera.addTrailerFromAttempt = 4
        controller.setDialogEndpoint(endpoint)
        controller.setAutoEnabled(true)
        runCurrent()
        advanceTimeBy(11 * 1_750)
        runCurrent()

        assertTrue(controller.state.value.autoActive)
        assertEquals(1, network.openCount)
        assertEquals(12, network.feed.sent)
        assertEquals(1, camera.maxConcurrent)
        assertTrue(camera.warmArguments.all { it })
        assertEquals(0, camera.closes)
        val summary = checkNotNull(controller.state.value.capture)
        assertEquals(CameraSize(28, 16), summary.sourceSize)
        assertEquals(CameraSize(640, 360), summary.sentSize)
        assertEquals(wireJpeg.size, summary.sentBytes)
        assertArrayEquals(wireJpeg, network.feed.frames.last())
        controller.stopSharing()
    }

    @Test
    fun retriesJpegAndCaptureFailuresOnSameSocketAndResetsFailureStreakAfterSuccess() = runTest {
        val (controller, camera, network, logger) = fixture()
        camera.failedAttempts += setOf(2, 5)
        camera.malformedAttempts += setOf(3, 6, 7)
        controller.setAutoEnabled(true)
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        advanceTimeBy(1_750)
        runCurrent()
        assertEquals(1, network.feed.sent)
        assertTrue(controller.state.value.autoActive)

        advanceTimeBy(700)
        runCurrent()
        assertEquals(2, network.feed.sent)
        assertEquals(2, camera.closes)
        advanceTimeBy(1_750 + 1_050)
        runCurrent()

        assertTrue(controller.state.value.autoActive)
        assertEquals(1, network.openCount)
        assertEquals(3, network.feed.sent)
        assertEquals(5, camera.closes)
        assertEquals(1, camera.maxConcurrent)
        assertEquals(2, logger.entries.value.count { it.event == "VISION_AUTO_CAPTURE_RECOVERED" })
        assertTrue(logger.entries.value.any {
            it.event == "JPEG_NORMALIZATION_FAILED" && "stage=source_structure" in it.details
        })
        controller.stopSharing()
    }

    @Test
    fun fourthConsecutiveFailureClosesFeedAndExplicitManualRetryStillStartsAuto() = runTest {
        val (controller, camera, network) = fixture()
        camera.failedAttempts += setOf(1, 2, 3, 4)
        controller.setAutoEnabled(true)
        controller.setDialogEndpoint(endpoint)
        runCurrent()
        advanceTimeBy(700)
        runCurrent()
        assertEquals(3, camera.warmArguments.size)
        assertTrue(controller.state.value.autoActive)
        assertFalse(network.feed.closed)
        advanceTimeBy(350)
        runCurrent()
        assertEquals(4, camera.warmArguments.size)
        assertTrue(network.feed.closed)
        assertTrue(controller.state.value.autoEnabled)
        assertFalse(controller.state.value.autoActive)
        assertEquals(VisionPhase.Error, controller.state.value.phase)
        controller.updatePermission(true)
        runCurrent()
        assertEquals(1, network.openCount)
        controller.capture(endpoint)
        runCurrent()
        advanceTimeBy(1_750)
        runCurrent()
        assertEquals(2, network.openCount)
        assertEquals(2, network.feed.sent)
        assertTrue(controller.state.value.autoActive)
        controller.stopSharing()
    }

    private fun TestScope.fixture(
        permission: Boolean = true,
        hasPermission: () -> Boolean = { permission },
        normalizer: JpegNormalizer = JpegNormalizer { bytes, _ -> bytes },
    ): Fixture {
        val camera = FakeCamera()
        val network = FakeNetwork()
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink)
        val controller = VisionContextController(
            camera, normalizer, network,
            backgroundScope, StandardTestDispatcher(testScheduler),
            logger,
            hasPermission,
            nowMs = { testScheduler.currentTime },
        )
        controller.resume(permission)
        return Fixture(controller, camera, network, logger)
    }

    private data class Fixture(
        val controller: VisionContextController,
        val camera: FakeCamera,
        val network: FakeNetwork,
        val logger: DiagnosticLogger,
    )

    private class FakeCamera : StillCamera {
        val warmArguments = mutableListOf<Boolean>()
        var closes = 0
        var releases = 0
        var captureDelayMs = 0L
        var inFlight = 0
        var maxConcurrent = 0
        var addTrailerFromAttempt = Int.MAX_VALUE
        val failedAttempts = mutableSetOf<Int>()
        val malformedAttempts = mutableSetOf<Int>()

        override suspend fun capture(keepWarm: Boolean, reportSelection: Boolean): CameraShot {
            warmArguments += keepWarm
            inFlight++
            maxConcurrent = maxOf(maxConcurrent, inFlight)
            try {
                delay(captureDelayMs)
                val attempt = warmArguments.size
                if (attempt in failedAttempts) throw CameraCaptureException("capture", "Fake Camera2 failure")
                val jpegBytes = when {
                    attempt in malformedAttempts -> ByteArray(10)
                    reportSelection -> jpegFixture()
                    else -> jpeg(attempt)
                }
                val buffer = jpegBytes.copyOf(3 * 1024 * 1024)
                if (attempt >= addTrailerFromAttempt) buffer[buffer.lastIndex - 1] = 42
                return CameraShot("rgb-dynamic", CameraSize(28, 16), "JPEG", buffer, 80, false)
            } finally {
                inFlight--
            }
        }

        fun jpeg(index: Int): ByteArray {
            val bytes = jpegFixture()
            val marker = byteArrayOf(0xFF.toByte(), 0xED.toByte(), 0, 3, index.toByte())
            return bytes.copyOfRange(0, 2) + marker + bytes.copyOfRange(2, bytes.size)
        }
        override suspend fun close() { closes++ }
        override suspend fun release() { releases++ }
    }

    private class FakeNetwork : VisionTransport {
        var feed = FakeFeed()
        var blockOnOpen = false
        var openCount = 0
        var polls = 0
        var cancelledPolls = 0
        var pollBlock: (suspend () -> VisionStatus)? = null
        var current = VisionStatus(true, true, 1, "scene", 0.1)
        override suspend fun openCamera(endpoint: ServerEndpoint): VisionFeed {
            openCount++
            feed = FakeFeed().also { it.busy = blockOnOpen }
            return feed
        }
        override suspend fun status(endpoint: ServerEndpoint): VisionStatus {
            polls++
            return try {
                pollBlock?.invoke() ?: current
            } finally {
                if (pollBlock != null) cancelledPolls++
            }
        }
    }

    private class FakeFeed : VisionFeed {
        val frames = mutableListOf<ByteArray>()
        val sent: Int get() = frames.size
        var busy = false
        var blockedOffers = 0
        var closed = false
        override fun offerFrame(jpeg: ByteArray): Boolean {
            check(!closed)
            if (busy) {
                blockedOffers++
                return false
            }
            frames += jpeg
            return true
        }
        override fun close() { closed = true }
    }

    private companion object {
        val endpoint = ServerEndpoint.parse("http://10.0.0.10:8080", allowLanHttp = true)
    }
}
