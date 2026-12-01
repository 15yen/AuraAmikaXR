package com.example.auraamikaxr.tracking

import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Entity
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialTrackingControllerTest {

    private class FakeSpatialTrackingGateway(
        var configureOutcome: DeviceTrackingConfigureOutcome = DeviceTrackingConfigureOutcome.Success,
        var anchorOutcome: WorldAnchorCreateOutcome = WorldAnchorCreateOutcome.TrackingUnavailable(
            "fake tracking unavailable"
        ),
    ) : SpatialTrackingGateway {
        var configureCalls: Int = 0
        var anchorCreateCalls: Int = 0
        var lastAnchorPose: Pose? = null

        override fun configureDeviceTracking(): DeviceTrackingConfigureOutcome {
            configureCalls++
            return configureOutcome
        }

        override fun createWorldAnchor(pose: Pose): WorldAnchorCreateOutcome {
            anchorCreateCalls++
            lastAnchorPose = pose
            return anchorOutcome
        }

        override fun getActivitySpaceEntity(): Entity? = null
    }

    @Test
    fun anchorPoseInFrontOfDefaultHeadAlignsGltfPlusZTowardUser() {
        val devicePose = Pose(
            translation = Vector3(0f, 1.5f, 0f),
            rotation = Quaternion.Identity, // Facing -Z
        )

        val anchorPose = SpatialAnchorPoseCalculator.computeAnchorPoseInFrontOfDevice(devicePose)

        assertEquals(0f, anchorPose.translation.x, 1e-4f)
        assertEquals(1.38f, anchorPose.translation.y, 1e-4f)
        assertEquals(-1.25f, anchorPose.translation.z, 1e-4f)

        // glTF 2.0 front (+Z) must point back toward the user (+Z in world space).
        val gltfFrontWorld = anchorPose.rotation * Vector3(0f, 0f, 1f)
        assertEquals(0f, gltfFrontWorld.x, 1e-4f)
        assertEquals(0f, gltfFrontWorld.y, 1e-4f)
        assertEquals(1f, gltfFrontWorld.z, 1e-4f)

        // Local +Y remains upright.
        val upWorld = anchorPose.rotation * Vector3(0f, 1f, 0f)
        assertEquals(0f, upWorld.x, 1e-4f)
        assertEquals(1f, upWorld.y, 1e-4f)
        assertEquals(0f, upWorld.z, 1e-4f)
    }

    @Test
    fun anchorPoseInFrontOfRotatedAndPitchedHeadStaysHorizontalAndFacesUser() {
        // Turn -90 deg around Y (facing +X) and pitch upward by 30 deg.
        val rotatedHead = Pose(
            translation = Vector3(2.0f, 1.6f, -1.0f),
            rotation = Quaternion.fromEulerAngles(30f, -90f, 0f),
        )

        val anchorPose = SpatialAnchorPoseCalculator.computeAnchorPoseInFrontOfDevice(rotatedHead)

        // Placed 1.25m along +X and -0.12m along Y from head translation.
        assertEquals(3.25f, anchorPose.translation.x, 1e-3f)
        assertEquals(1.48f, anchorPose.translation.y, 1e-3f)
        assertEquals(-1.0f, anchorPose.translation.z, 1e-3f)

        // glTF 2.0 front (+Z) must point horizontally back toward user (-X in world space).
        val gltfFrontWorld = anchorPose.rotation * Vector3(0f, 0f, 1f)
        assertEquals(-1f, gltfFrontWorld.x, 1e-3f)
        assertEquals(0f, gltfFrontWorld.y, 1e-3f)
        assertEquals(0f, gltfFrontWorld.z, 1e-3f)

        val upWorld = anchorPose.rotation * Vector3(0f, 1f, 0f)
        assertEquals(0f, upWorld.x, 1e-3f)
        assertEquals(1f, upWorld.y, 1e-3f)
        assertEquals(0f, upWorld.z, 1e-3f)
    }

    @Test
    fun permissionDeniedMovesToPermissionRequiredAndActivitySpaceFallback() {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink, clockMillis = { 1763870000000L })
        val controller = SpatialTrackingController(logger, mainDispatcher = Dispatchers.Unconfined)
        val gateway = FakeSpatialTrackingGateway()

        controller.onPermissionsUpdated(
            headTrackingGranted = false,
            sceneUnderstandingGranted = false,
            hasRequestedOnce = true,
        )
        controller.attachGatewayForTesting(gateway)
        controller.onSpatial3dCapabilityChanged(true)

        val state = controller.uiState.value
        assertEquals(0, gateway.configureCalls)
        assertEquals(0, gateway.anchorCreateCalls)
        assertEquals(ArCoreConfigStatus.PERMISSION_REQUIRED, state.arCoreConfigStatus)
        assertEquals(SpatialPlacementMode.FALLBACK_ACTIVITY_SPACE, state.placementMode)
        assertNotNull(state.lastError)
        assertTrue(state.lastError!!.contains("SCENE_UNDERSTANDING_COARSE"))

        controller.release()
    }

    @Test
    fun anchorCreateFailureDuringRecenterFallsBackToActivitySpaceAndRecordsError() {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink, clockMillis = { 1763870000000L })
        val controller = SpatialTrackingController(logger, mainDispatcher = Dispatchers.Unconfined)
        val gateway = FakeSpatialTrackingGateway(
            configureOutcome = DeviceTrackingConfigureOutcome.Success,
            anchorOutcome = WorldAnchorCreateOutcome.TrackingUnavailable("tracking not ready"),
        )

        controller.onPermissionsUpdated(
            headTrackingGranted = true,
            sceneUnderstandingGranted = true,
            hasRequestedOnce = true,
        )
        controller.attachGatewayForTesting(gateway)
        controller.onSpatial3dCapabilityChanged(true)
        controller.onDeviceStateSampleForTesting("TRACKING", Pose.Identity)

        val stateAfterAuto = controller.uiState.value
        assertEquals(1, gateway.configureCalls)
        assertEquals(1, gateway.anchorCreateCalls)
        assertEquals(SpatialPlacementMode.FALLBACK_ACTIVITY_SPACE, stateAfterAuto.placementMode)
        assertEquals("tracking not ready", stateAfterAuto.lastError)

        // Manual recenter retries Anchor.create and falls back cleanly on Failed outcome too.
        gateway.anchorOutcome = WorldAnchorCreateOutcome.Failed("native anchor failure")
        controller.placeOrRecenterInFrontOfUser(reason = "manual_recenter")

        val stateAfterManual = controller.uiState.value
        assertEquals(2, gateway.anchorCreateCalls)
        assertEquals(2, stateAfterManual.anchorAttemptCount)
        assertEquals(SpatialPlacementMode.FALLBACK_ACTIVITY_SPACE, stateAfterManual.placementMode)
        assertEquals("native anchor failure", stateAfterManual.lastError)

        controller.release()
    }

    @Test
    fun successfulAnchorCreationEstablishesWorldAnchoredMode() {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink, clockMillis = { 1763870000000L })
        val controller = SpatialTrackingController(logger, mainDispatcher = Dispatchers.Unconfined)
        val gateway = FakeSpatialTrackingGateway(
            configureOutcome = DeviceTrackingConfigureOutcome.Success,
            anchorOutcome = WorldAnchorCreateOutcome.Success(
                anchor = null,
                anchorSpace = null,
                initialAnchorTrackingState = "TRACKING",
                initialAnchorSpaceState = "ANCHORED",
            ),
        )

        controller.onPermissionsUpdated(
            headTrackingGranted = true,
            sceneUnderstandingGranted = true,
            hasRequestedOnce = true,
        )
        controller.attachGatewayForTesting(gateway)
        controller.onSpatial3dCapabilityChanged(true)
        controller.onDeviceStateSampleForTesting("TRACKING", Pose(Vector3(0f, 1.5f, 0f), Quaternion.Identity))

        val state = controller.uiState.value
        assertEquals(SpatialPlacementMode.WORLD_ANCHORED, state.placementMode)
        assertEquals("TRACKING", state.anchorTrackingState)
        assertEquals("ANCHORED", state.anchorSpaceState)
        assertNull(state.lastError)
        assertNotNull(gateway.lastAnchorPose)

        controller.release()
    }

    @Test
    fun repeatedSameTrackingStateDoesNotSpamStateChangeLogs() {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink, clockMillis = { 1763870000000L })
        val controller = SpatialTrackingController(logger, mainDispatcher = Dispatchers.Unconfined)
        val gateway = FakeSpatialTrackingGateway()

        controller.onPermissionsUpdated(headTrackingGranted = true, sceneUnderstandingGranted = false)
        controller.attachGatewayForTesting(gateway)

        controller.onDeviceStateSampleForTesting("PAUSED", Pose(Vector3(0f, 0f, 0f), Quaternion.Identity))
        controller.onDeviceStateSampleForTesting("PAUSED", Pose(Vector3(0.05f, 0f, 0f), Quaternion.Identity))
        controller.onDeviceStateSampleForTesting("PAUSED", Pose(Vector3(0.10f, 0f, 0f), Quaternion.Identity))
        controller.onDeviceStateSampleForTesting("TRACKING", Pose(Vector3(0.15f, 0f, 0f), Quaternion.Identity))
        controller.onDeviceStateSampleForTesting("TRACKING", Pose(Vector3(0.20f, 0f, 0f), Quaternion.Identity))

        val trackingChangeLogs = logger.entries.value.filter { it.event == "DEVICE_TRACKING_STATE_CHANGED" }
        assertEquals(2, trackingChangeLogs.size)
        assertTrue(trackingChangeLogs[0].details.startsWith("NONE -> PAUSED"))
        assertTrue(trackingChangeLogs[1].details.startsWith("PAUSED -> TRACKING"))

        controller.release()
    }
}
