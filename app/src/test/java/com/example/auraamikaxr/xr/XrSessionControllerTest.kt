package com.example.auraamikaxr.xr

import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XrSessionControllerTest {

    private class FakeSpaceGateway : XrSpaceGateway {
        var fullSpaceRequests: Int = 0
        var homeSpaceRequests: Int = 0

        override fun requestFullSpace() {
            fullSpaceRequests += 1
        }

        override fun requestHomeSpace() {
            homeSpaceRequests += 1
        }
    }

    private fun createController(): XrSessionController {
        val logger = DiagnosticLogger(
            sink = NoOpDiagnosticLogSink,
            clockMillis = { 1763870000000L },
        )
        return XrSessionController(logger)
    }

    @Test
    fun requestsFullSpaceAutomaticallyOnceResumedAndFocused() {
        val controller = createController()
        val gateway = FakeSpaceGateway()

        controller.onActivityLifecycleEvent(ActivityLifecycleState.CREATED)
        controller.onActivityLifecycleEvent(ActivityLifecycleState.STARTED)
        controller.onActivityLifecycleEvent(ActivityLifecycleState.RESUMED)

        // Attach while in Home Space before window focus arrives -> deferred.
        controller.attachGatewayForTesting(
            gateway = gateway,
            initialCapabilities = SpatialCapabilitySummary(spatialUi = false),
        )
        assertEquals(0, gateway.fullSpaceRequests)
        assertEquals(XrSpaceMode.HOME_SPACE, controller.uiState.value.spaceMode)

        // Window focus arrives -> controller requests Full Space automatically.
        controller.onWindowFocusChanged(true)
        assertEquals(1, gateway.fullSpaceRequests)

        // System grants SPATIAL_UI capability -> space mode updates to Full Space.
        controller.onCapabilitiesUpdated(
            SpatialCapabilitySummary(spatialUi = true, content3d = true)
        )
        assertEquals(XrSpaceMode.FULL_SPACE, controller.uiState.value.spaceMode)
        assertTrue(controller.uiState.value.capabilities.content3d)
    }

    @Test
    fun respectsManualHomeSpaceAcrossPauseAndResume() {
        val controller = createController()
        val gateway = FakeSpaceGateway()

        controller.onActivityLifecycleEvent(ActivityLifecycleState.RESUMED)
        controller.onWindowFocusChanged(true)
        controller.attachGatewayForTesting(
            gateway = gateway,
            initialCapabilities = SpatialCapabilitySummary(spatialUi = true),
        )
        assertEquals(0, gateway.fullSpaceRequests)

        // User manually switches to Home Space.
        controller.requestHomeSpace()
        assertEquals(1, gateway.homeSpaceRequests)
        assertEquals(XrSpaceMode.HOME_SPACE, controller.uiState.value.desiredSpaceMode)
        controller.onCapabilitiesUpdated(SpatialCapabilitySummary(spatialUi = false))

        // Pause and resume must NOT override user's Home Space choice.
        controller.onActivityLifecycleEvent(ActivityLifecycleState.PAUSED)
        assertEquals(XrSessionStatus.PAUSED, controller.uiState.value.sessionStatus)

        controller.onActivityLifecycleEvent(ActivityLifecycleState.RESUMED)
        assertEquals(XrSessionStatus.ACTIVE, controller.uiState.value.sessionStatus)
        assertEquals(0, gateway.fullSpaceRequests)

        // User explicitly requests Full Space again.
        controller.requestFullSpace()
        assertEquals(1, gateway.fullSpaceRequests)
        assertEquals(XrSpaceMode.FULL_SPACE, controller.uiState.value.desiredSpaceMode)
    }

    @Test
    fun tracksUnavailableAndDestroyedSessionStates() {
        val controller = createController()

        controller.onActivityLifecycleEvent(ActivityLifecycleState.CREATED)
        controller.attachSession(session = null, hasXrSpatialFeature = false)
        assertEquals(XrSessionStatus.UNAVAILABLE, controller.uiState.value.sessionStatus)
        assertEquals(XrSpaceMode.UNAVAILABLE, controller.uiState.value.spaceMode)
        assertFalse(controller.uiState.value.canSwitchSpace)

        controller.onActivityLifecycleEvent(ActivityLifecycleState.DESTROYED)
        assertEquals(XrSessionStatus.DESTROYED, controller.uiState.value.sessionStatus)
    }
}
