package com.example.auraamikaxr.tracking

import androidx.xr.arcore.Anchor
import androidx.xr.arcore.AnchorCreateResourcesExhausted
import androidx.xr.arcore.AnchorCreateSuccess
import androidx.xr.arcore.AnchorCreateTrackingUnavailable
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureCalibrationRequired
import androidx.xr.runtime.SessionConfigureLibraryNotLinked
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.SessionConfigureUnknownError
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.AnchorSpace
import androidx.xr.scenecore.Entity
import androidx.xr.scenecore.scene
import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Pure math helpers for spatial anchor placement.
 */
object SpatialAnchorPoseCalculator {
    const val DEFAULT_FORWARD_DISTANCE_METERS: Float = 1.25f
    const val DEFAULT_VERTICAL_OFFSET_METERS: Float = -0.12f

    /**
     * Computes an upright world [Pose] located in front of [devicePose] whose local **+Z** axis
     * (standard glTF 2.0 forward direction) points horizontally toward the user.
     */
    fun computeAnchorPoseInFrontOfDevice(
        devicePose: Pose,
        distanceMeters: Float = DEFAULT_FORWARD_DISTANCE_METERS,
        verticalOffsetMeters: Float = DEFAULT_VERTICAL_OFFSET_METERS,
    ): Pose {
        val rawForward = devicePose.forward
        val horizontalForward = Vector3(rawForward.x, 0f, rawForward.z).let { candidate ->
            if (candidate.lengthSquared < 1e-4f) Vector3.Forward else candidate.toNormalized()
        }

        val anchorPosition = Vector3(
            x = devicePose.translation.x + horizontalForward.x * distanceMeters,
            y = devicePose.translation.y + verticalOffsetMeters,
            z = devicePose.translation.z + horizontalForward.z * distanceMeters,
        )

        val toUserHorizontal = Vector3(
            x = devicePose.translation.x - anchorPosition.x,
            y = 0f,
            z = devicePose.translation.z - anchorPosition.z,
        ).let { candidate ->
            if (candidate.lengthSquared < 1e-4f) Vector3.Backward else candidate.toNormalized()
        }

        // Quaternion.fromLookTowards aligns local +Z (glTF 2.0 front) with target direction.
        val rotation = Quaternion.fromLookTowards(toUserHorizontal, Vector3.Up)
        return Pose(anchorPosition, rotation)
    }

    /**
     * Base pose used when falling back to [androidx.xr.scenecore.ActivitySpace].
     * Identity rotation keeps local +Z pointing toward the user at origin looking along -Z.
     */
    fun defaultFallbackBasePose(
        distanceMeters: Float = DEFAULT_FORWARD_DISTANCE_METERS,
        verticalOffsetMeters: Float = DEFAULT_VERTICAL_OFFSET_METERS,
    ): Pose {
        return Pose(
            translation = Vector3(0f, verticalOffsetMeters, -distanceMeters),
            rotation = Quaternion.Identity,
        )
    }

    fun formatPoseSummary(pose: Pose): String {
        val t = pose.translation
        return String.format(
            Locale.US,
            "pos=(%.2f, %.2f, %.2f)m",
            t.x,
            t.y,
            t.z,
        )
    }
}

/**
 * Active SceneCore parent and pose for spatial content.
 */
sealed interface SpatialParentTarget {
    data object None : SpatialParentTarget

    data class WorldAnchor(
        val anchorSpace: AnchorSpace,
        val placementId: Long,
        val anchor: Anchor? = null,
    ) : SpatialParentTarget

    data class FallbackActivitySpace(
        val activitySpace: Entity,
        val basePose: Pose,
        val placementId: Long,
    ) : SpatialParentTarget
}

/**
 * Testable outcomes for configuring ARCore device tracking.
 */
internal sealed interface DeviceTrackingConfigureOutcome {
    data object Success : DeviceTrackingConfigureOutcome
    data class PermissionDenied(val reason: String) : DeviceTrackingConfigureOutcome
    data class Unsupported(val reason: String) : DeviceTrackingConfigureOutcome
    data class Failed(val reason: String, val throwable: Throwable? = null) :
        DeviceTrackingConfigureOutcome
}

/**
 * Testable outcomes for creating a world anchor.
 */
internal sealed interface WorldAnchorCreateOutcome {
    data class Success(
        val anchor: Anchor?,
        val anchorSpace: AnchorSpace?,
        val initialAnchorTrackingState: String,
        val initialAnchorSpaceState: String,
    ) : WorldAnchorCreateOutcome

    data class TrackingUnavailable(val reason: String) : WorldAnchorCreateOutcome
    data class ResourcesExhausted(val reason: String) : WorldAnchorCreateOutcome
    data class PermissionDenied(val reason: String) : WorldAnchorCreateOutcome
    data class Failed(val reason: String, val throwable: Throwable? = null) :
        WorldAnchorCreateOutcome
}

/**
 * Thin runtime abstraction enabling JVM unit testing of [SpatialTrackingController] without
 * native OpenXR / ARCore binaries.
 */
internal interface SpatialTrackingGateway {
    fun configureDeviceTracking(): DeviceTrackingConfigureOutcome
    fun createWorldAnchor(pose: Pose): WorldAnchorCreateOutcome
    fun getActivitySpaceEntity(): Entity?
}

private class JetpackXrSpatialTrackingGateway(
    private val session: Session,
) : SpatialTrackingGateway {

    override fun configureDeviceTracking(): DeviceTrackingConfigureOutcome {
        return try {
            val newConfig = Config.Builder(session.config)
                .setDeviceTracking(DeviceTrackingMode.SPATIAL)
                .build()
            when (val result = session.configure(newConfig)) {
                is SessionConfigureSuccess -> DeviceTrackingConfigureOutcome.Success
                is SessionConfigureCalibrationRequired -> DeviceTrackingConfigureOutcome.Failed(
                    "Calibration required: ${result.calibrationType}"
                )
                is SessionConfigureLibraryNotLinked -> DeviceTrackingConfigureOutcome.Failed(
                    "Library not linked: ${result.libraryName}"
                )
                is SessionConfigureUnknownError -> DeviceTrackingConfigureOutcome.Failed(
                    "Unknown error: ${result.errorMessage}"
                )
                else -> DeviceTrackingConfigureOutcome.Failed(
                    "Unexpected configure result: ${result::class.java.simpleName}"
                )
            }
        } catch (e: SecurityException) {
            DeviceTrackingConfigureOutcome.PermissionDenied(
                e.message ?: "HEAD_TRACKING permission required"
            )
        } catch (e: UnsupportedOperationException) {
            DeviceTrackingConfigureOutcome.Unsupported(
                e.message ?: "DeviceTrackingMode.SPATIAL unsupported"
            )
        } catch (t: Throwable) {
            DeviceTrackingConfigureOutcome.Failed(
                "${t::class.java.simpleName}: ${t.message ?: "(no message)"}",
                t,
            )
        }
    }

    override fun createWorldAnchor(pose: Pose): WorldAnchorCreateOutcome {
        return try {
            when (val result = Anchor.create(session, pose)) {
                is AnchorCreateSuccess -> {
                    val anchor = result.anchor
                    // IMPORTANT (SceneCore 1.0.0): AnchorSpace is a parentless SpaceEntity.
                    // Never set anchorSpace.parent, setPose, or setScale (throws UnsupportedOperationException).
                    val anchorSpace = AnchorSpace.create(session, anchor)
                    WorldAnchorCreateOutcome.Success(
                        anchor = anchor,
                        anchorSpace = anchorSpace,
                        initialAnchorTrackingState = formatTrackingState(anchor.state.value.trackingState),
                        initialAnchorSpaceState = anchorSpace.state.toString(),
                    )
                }
                is AnchorCreateTrackingUnavailable -> WorldAnchorCreateOutcome.TrackingUnavailable(
                    "ARCore tracking unavailable while creating anchor"
                )
                is AnchorCreateResourcesExhausted -> WorldAnchorCreateOutcome.ResourcesExhausted(
                    "ARCore anchor resources exhausted"
                )
                else -> WorldAnchorCreateOutcome.Failed(
                    "Unexpected AnchorResult: ${result::class.java.simpleName}"
                )
            }
        } catch (e: SecurityException) {
            WorldAnchorCreateOutcome.PermissionDenied(
                e.message ?: "SCENE_UNDERSTANDING_COARSE permission required"
            )
        } catch (t: Throwable) {
            WorldAnchorCreateOutcome.Failed(
                "${t::class.java.simpleName}: ${t.message ?: "(no message)"}",
                t,
            )
        }
    }

    override fun getActivitySpaceEntity(): Entity? {
        return try {
            session.scene.activitySpace
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Manages ARCore for Jetpack XR session configuration, 6DoF [ArDevice] state monitoring,
 * world anchoring via [Anchor] + [AnchorSpace], and defensive fallback to [androidx.xr.scenecore.ActivitySpace].
 */
class SpatialTrackingController(
    private val logger: DiagnosticLogger,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val placementCounter = AtomicLong(1L)

    private val _uiState = MutableStateFlow(SpatialTrackingUiState())
    val uiState: StateFlow<SpatialTrackingUiState> = _uiState.asStateFlow()

    private val _parentTarget = MutableStateFlow<SpatialParentTarget>(SpatialParentTarget.None)
    val parentTarget: StateFlow<SpatialParentTarget> = _parentTarget.asStateFlow()

    private var attachedSession: Session? = null
    private var gateway: SpatialTrackingGateway? = null
    private var isContent3dEnabled: Boolean = false

    // Strong references MUST be retained while anchored so AnchorSpace is not GC'd.
    private var activeAnchor: Anchor? = null
    private var activeAnchorSpace: AnchorSpace? = null
    private var anchorSpaceStateListener: Consumer<AnchorSpace.State>? = null

    private var deviceMonitorJob: Job? = null
    private var anchorMonitorJob: Job? = null

    private var lastDeviceTrackingState: String? = null
    private var lastAnchorTrackingState: String? = null
    private var lastAnchorSpaceState: String? = null
    private var lastLoggedPoseTranslation: Vector3? = null
    private var latestDevicePose: Pose? = null
    private var isDeviceCurrentlyTracking: Boolean = false
    private var hasAttemptedAutoUpgradeToWorldAnchor: Boolean = false

    fun onPermissionsUpdated(
        headTrackingGranted: Boolean,
        sceneUnderstandingGranted: Boolean,
        hasRequestedOnce: Boolean = _uiState.value.permissions.hasRequestedOnce,
    ) {
        val nextPermissions = XrPermissionState(
            headTrackingGranted = headTrackingGranted,
            sceneUnderstandingGranted = sceneUnderstandingGranted,
            hasRequestedOnce = hasRequestedOnce,
        )
        val previous = _uiState.value.permissions
        _uiState.update { it.copy(permissions = nextPermissions) }

        if (previous != nextPermissions) {
            logger.info(
                category = DiagnosticCategory.TRACKING,
                event = "PERMISSIONS_UPDATED",
                details = "${nextPermissions.formatSummary()}, requested=$hasRequestedOnce",
            )
        }

        if (gateway != null) {
            configureArCoreIfPossible(trigger = "permissions_updated")
            if (isContent3dEnabled) {
                val currentMode = _uiState.value.placementMode
                if (currentMode == SpatialPlacementMode.UNPLACED) {
                    placeOrRecenterInFrontOfUser(reason = "permissions_updated")
                } else if (
                    currentMode == SpatialPlacementMode.FALLBACK_ACTIVITY_SPACE &&
                    nextPermissions.sceneUnderstandingGranted &&
                    isDeviceCurrentlyTracking
                ) {
                    placeOrRecenterInFrontOfUser(reason = "permissions_granted_upgrade")
                }
            }
        }
    }

    fun attachSession(session: Session?) {
        if (attachedSession === session) return

        detachRuntimeResources(reason = "session_rebind")
        attachedSession = session
        hasAttemptedAutoUpgradeToWorldAnchor = false

        if (session == null) {
            gateway = null
            _parentTarget.value = SpatialParentTarget.None
            _uiState.update { current ->
                current.copy(
                    arCoreConfigStatus = ArCoreConfigStatus.NOT_CONFIGURED,
                    arCoreConfigDetail = "XR Session 未接続",
                    deviceTrackingState = "UNAVAILABLE",
                    devicePoseSummary = "N/A",
                    anchorTrackingState = "NONE",
                    anchorSpaceState = "NONE",
                    placementMode = SpatialPlacementMode.UNPLACED,
                    placementDetail = "XR Session 未接続のため未配置",
                )
            }
            return
        }

        gateway = JetpackXrSpatialTrackingGateway(session)
        configureArCoreIfPossible(trigger = "session_attached")
        if (isContent3dEnabled) {
            placeOrRecenterInFrontOfUser(reason = "session_attached")
        }
    }

    internal fun attachGatewayForTesting(testGateway: SpatialTrackingGateway) {
        detachRuntimeResources(reason = "test_rebind")
        attachedSession = null
        gateway = testGateway
        hasAttemptedAutoUpgradeToWorldAnchor = false
        configureArCoreIfPossible(trigger = "test_attached")
    }

    fun onSpatial3dCapabilityChanged(content3dEnabled: Boolean) {
        if (isContent3dEnabled == content3dEnabled) return
        isContent3dEnabled = content3dEnabled
        logger.debug(
            category = DiagnosticCategory.TRACKING,
            event = "CONTENT_3D_CAPABILITY_CHANGED",
            details = "content3dEnabled=$content3dEnabled, placementMode=${_uiState.value.placementMode.label}",
        )
        if (content3dEnabled && gateway != null &&
            (_uiState.value.placementMode == SpatialPlacementMode.UNPLACED || isDeviceCurrentlyTracking)
        ) {
            placeOrRecenterInFrontOfUser(reason = "entered_full_space")
        }
    }

    /**
     * Places or re-centers spatial content in front of the user.
     * Always falls back to ActivitySpace if world anchoring cannot be completed so content can stay visible.
     */
    fun placeOrRecenterInFrontOfUser(reason: String = "manual_recenter") {
        val currentGateway = gateway
        if (currentGateway == null) {
            logger.warn(
                category = DiagnosticCategory.TRACKING,
                event = "PLACE_SKIPPED",
                details = "reason=$reason, session unavailable",
            )
            return
        }

        val permissions = _uiState.value.permissions
        if (!permissions.sceneUnderstandingGranted) {
            applyActivitySpaceFallback(
                currentGateway = currentGateway,
                reason = reason,
                fallbackReason = "SCENE_UNDERSTANDING_COARSE 権限未付与のため ActivitySpace へフォールバック",
                errorSummary = "Permission missing: SCENE_UNDERSTANDING_COARSE",
            )
            return
        }

        val devicePose = latestDevicePose
        if (!isDeviceCurrentlyTracking || devicePose == null) {
            // Retry once when device tracking returns, including after a manual mode change.
            hasAttemptedAutoUpgradeToWorldAnchor = false
            applyActivitySpaceFallback(
                currentGateway = currentGateway,
                reason = reason,
                fallbackReason = "ArDevice 未トラッキング (${_uiState.value.deviceTrackingState}) のため ActivitySpace へフォールバック",
                errorSummary = null,
            )
            return
        }

        hasAttemptedAutoUpgradeToWorldAnchor = true
        val targetWorldPose = SpatialAnchorPoseCalculator.computeAnchorPoseInFrontOfDevice(devicePose)
        val attemptNumber = _uiState.value.anchorAttemptCount + 1
        _uiState.update { it.copy(anchorAttemptCount = attemptNumber) }

        logger.info(
            category = DiagnosticCategory.TRACKING,
            event = "ANCHOR_CREATE_ATTEMPT",
            details = "attempt=#$attemptNumber, reason=$reason, " +
                "forward_m=${SpatialAnchorPoseCalculator.DEFAULT_FORWARD_DISTANCE_METERS}, " +
                "target=${SpatialAnchorPoseCalculator.formatPoseSummary(targetWorldPose)}",
        )

        when (val outcome = currentGateway.createWorldAnchor(targetWorldPose)) {
            is WorldAnchorCreateOutcome.Success -> {
                val previousAnchor = activeAnchor
                val previousAnchorSpace = activeAnchorSpace
                val previousListener = anchorSpaceStateListener

                anchorMonitorJob?.cancel()
                anchorMonitorJob = null

                activeAnchor = outcome.anchor
                activeAnchorSpace = outcome.anchorSpace
                lastAnchorTrackingState = outcome.initialAnchorTrackingState
                lastAnchorSpaceState = outcome.initialAnchorSpaceState

                val placementId = placementCounter.getAndIncrement()
                if (outcome.anchorSpace != null) {
                    val listener = Consumer<AnchorSpace.State> { state ->
                        onAnchorSpaceStateChanged(state.toString())
                    }
                    anchorSpaceStateListener = listener
                    try {
                        outcome.anchorSpace.addStateChangedListener(listener)
                    } catch (t: Throwable) {
                        logger.warn(
                            category = DiagnosticCategory.TRACKING,
                            event = "ANCHOR_SPACE_LISTENER_FAILED",
                            details = "Failed to register AnchorSpace state listener",
                            throwable = t,
                        )
                    }
                    _parentTarget.value = SpatialParentTarget.WorldAnchor(
                        anchorSpace = outcome.anchorSpace,
                        placementId = placementId,
                        anchor = outcome.anchor,
                    )
                }

                if (outcome.anchor != null) {
                    startAnchorMonitoring(outcome.anchor)
                }

                // Detach previous anchor only after publishing the new anchor target.
                cleanupAnchorInstance(previousAnchor, previousAnchorSpace, previousListener)

                _uiState.update { current ->
                    current.copy(
                        placementMode = SpatialPlacementMode.WORLD_ANCHORED,
                        placementDetail = "ARCore AnchorSpace で空間固定中 (${SpatialAnchorPoseCalculator.formatPoseSummary(targetWorldPose)})",
                        anchorTrackingState = outcome.initialAnchorTrackingState,
                        anchorSpaceState = outcome.initialAnchorSpaceState,
                        lastError = null,
                    )
                }
                logger.info(
                    category = DiagnosticCategory.TRACKING,
                    event = "WORLD_ANCHOR_ESTABLISHED",
                    details = "attempt=#$attemptNumber, reason=$reason, anchorTracking=${outcome.initialAnchorTrackingState}, anchorSpace=${outcome.initialAnchorSpaceState}",
                )
            }
            is WorldAnchorCreateOutcome.TrackingUnavailable -> {
                applyActivitySpaceFallback(
                    currentGateway = currentGateway,
                    reason = reason,
                    fallbackReason = "Anchor.create が TrackingUnavailable のため ActivitySpace へフォールバック",
                    errorSummary = outcome.reason,
                )
            }
            is WorldAnchorCreateOutcome.ResourcesExhausted -> {
                applyActivitySpaceFallback(
                    currentGateway = currentGateway,
                    reason = reason,
                    fallbackReason = "Anchor リソース上限のため ActivitySpace へフォールバック",
                    errorSummary = outcome.reason,
                )
            }
            is WorldAnchorCreateOutcome.PermissionDenied -> {
                applyActivitySpaceFallback(
                    currentGateway = currentGateway,
                    reason = reason,
                    fallbackReason = "Anchor 権限エラーのため ActivitySpace へフォールバック",
                    errorSummary = outcome.reason,
                )
            }
            is WorldAnchorCreateOutcome.Failed -> {
                logger.error(
                    category = DiagnosticCategory.TRACKING,
                    event = "ANCHOR_CREATE_FAILED",
                    details = "reason=$reason, detail=${outcome.reason}",
                    throwable = outcome.throwable,
                )
                applyActivitySpaceFallback(
                    currentGateway = currentGateway,
                    reason = reason,
                    fallbackReason = "Anchor 生成失敗のため ActivitySpace へフォールバック",
                    errorSummary = outcome.reason,
                )
            }
        }
    }

    internal fun onDeviceStateSampleForTesting(trackingStateLabel: String, devicePose: Pose) {
        handleDeviceStateUpdate(
            trackingStateLabel = trackingStateLabel,
            isTracking = trackingStateLabel == "TRACKING",
            devicePose = devicePose,
        )
    }

    fun release() {
        detachRuntimeResources(reason = "controller_release")
        gateway = null
        attachedSession = null
        _parentTarget.value = SpatialParentTarget.None
        scope.cancel()
    }

    private fun configureArCoreIfPossible(trigger: String) {
        val currentGateway = gateway ?: return
        val permissions = _uiState.value.permissions

        if (!permissions.headTrackingGranted) {
            _uiState.update { current ->
                current.copy(
                    arCoreConfigStatus = ArCoreConfigStatus.PERMISSION_REQUIRED,
                    arCoreConfigDetail = "HEAD_TRACKING 権限未付与（6DoF ArDevice 未有効）",
                    deviceTrackingState = "PERMISSION_REQUIRED",
                )
            }
            logger.warn(
                category = DiagnosticCategory.TRACKING,
                event = "ARCORE_CONFIG_WAITING_PERMISSION",
                details = "trigger=$trigger, missing=HEAD_TRACKING",
            )
            return
        }

        if (_uiState.value.arCoreConfigStatus == ArCoreConfigStatus.CONFIGURED) {
            return
        }

        when (val outcome = currentGateway.configureDeviceTracking()) {
            is DeviceTrackingConfigureOutcome.Success -> {
                _uiState.update { current ->
                    current.copy(
                        arCoreConfigStatus = ArCoreConfigStatus.CONFIGURED,
                        arCoreConfigDetail = "DeviceTrackingMode.SPATIAL 有効化完了",
                        deviceTrackingState = "WAITING_FOR_TRACKING",
                        lastError = null,
                    )
                }
                logger.info(
                    category = DiagnosticCategory.TRACKING,
                    event = "ARCORE_CONFIGURED",
                    details = "trigger=$trigger, deviceTracking=SPATIAL",
                )
                attachedSession?.let { startDeviceMonitoring(it) }
            }
            is DeviceTrackingConfigureOutcome.PermissionDenied -> {
                _uiState.update { current ->
                    current.copy(
                        arCoreConfigStatus = ArCoreConfigStatus.PERMISSION_REQUIRED,
                        arCoreConfigDetail = "権限エラー: ${outcome.reason}",
                        deviceTrackingState = "PERMISSION_REQUIRED",
                        lastError = outcome.reason,
                    )
                }
                logger.warn(
                    category = DiagnosticCategory.TRACKING,
                    event = "ARCORE_CONFIG_PERMISSION_DENIED",
                    details = "trigger=$trigger, reason=${outcome.reason}",
                )
            }
            is DeviceTrackingConfigureOutcome.Unsupported -> {
                _uiState.update { current ->
                    current.copy(
                        arCoreConfigStatus = ArCoreConfigStatus.UNSUPPORTED,
                        arCoreConfigDetail = "端末未対応: ${outcome.reason}",
                        deviceTrackingState = "UNSUPPORTED",
                        lastError = outcome.reason,
                    )
                }
                logger.warn(
                    category = DiagnosticCategory.TRACKING,
                    event = "ARCORE_CONFIG_UNSUPPORTED",
                    details = "trigger=$trigger, reason=${outcome.reason}",
                )
            }
            is DeviceTrackingConfigureOutcome.Failed -> {
                _uiState.update { current ->
                    current.copy(
                        arCoreConfigStatus = ArCoreConfigStatus.FAILED,
                        arCoreConfigDetail = "設定失敗: ${outcome.reason}",
                        deviceTrackingState = "ERROR",
                        lastError = outcome.reason,
                    )
                }
                logger.error(
                    category = DiagnosticCategory.TRACKING,
                    event = "ARCORE_CONFIG_FAILED",
                    details = "trigger=$trigger, reason=${outcome.reason}",
                    throwable = outcome.throwable,
                )
            }
        }
    }

    private fun startDeviceMonitoring(session: Session) {
        deviceMonitorJob?.cancel()
        deviceMonitorJob = scope.launch {
            try {
                val arDevice = ArDevice.getInstance(session)
                arDevice.state.collect { state ->
                    val label = formatTrackingState(state.trackingState)
                    handleDeviceStateUpdate(
                        trackingStateLabel = label,
                        isTracking = state.trackingState == TrackingState.TRACKING,
                        devicePose = state.devicePose,
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                logger.error(
                    category = DiagnosticCategory.TRACKING,
                    event = "AR_DEVICE_MONITOR_FAILED",
                    details = "Failed to observe ArDevice.state",
                    throwable = t,
                )
                _uiState.update { current ->
                    current.copy(
                        deviceTrackingState = "ERROR",
                        lastError = "ArDevice 監視失敗: ${t::class.java.simpleName}",
                    )
                }
            }
        }
    }

    private fun handleDeviceStateUpdate(
        trackingStateLabel: String,
        isTracking: Boolean,
        devicePose: Pose,
    ) {
        latestDevicePose = devicePose
        isDeviceCurrentlyTracking = isTracking

        val stateChanged = lastDeviceTrackingState != trackingStateLabel
        if (stateChanged) {
            val previous = lastDeviceTrackingState ?: "NONE"
            lastDeviceTrackingState = trackingStateLabel
            logger.info(
                category = DiagnosticCategory.TRACKING,
                event = "DEVICE_TRACKING_STATE_CHANGED",
                details = "$previous -> $trackingStateLabel, ${SpatialAnchorPoseCalculator.formatPoseSummary(devicePose)}",
            )
        }

        val shouldUpdatePoseText = stateChanged || hasPoseMovedEnough(
            previous = lastLoggedPoseTranslation,
            current = devicePose.translation,
        )
        if (shouldUpdatePoseText) {
            lastLoggedPoseTranslation = devicePose.translation
            _uiState.update { current ->
                current.copy(
                    deviceTrackingState = trackingStateLabel,
                    devicePoseSummary = SpatialAnchorPoseCalculator.formatPoseSummary(devicePose),
                )
            }
        }

        // Automatically upgrade once from ActivitySpace fallback to World Anchor when tracking starts.
        if (
            isTracking &&
            isContent3dEnabled &&
            !hasAttemptedAutoUpgradeToWorldAnchor &&
            _uiState.value.permissions.sceneUnderstandingGranted &&
            _uiState.value.placementMode != SpatialPlacementMode.WORLD_ANCHORED
        ) {
            hasAttemptedAutoUpgradeToWorldAnchor = true
            placeOrRecenterInFrontOfUser(reason = "auto_upgrade_on_tracking")
        }
    }

    private fun startAnchorMonitoring(anchor: Anchor) {
        anchorMonitorJob?.cancel()
        anchorMonitorJob = scope.launch {
            anchor.state.collect { state ->
                val label = formatTrackingState(state.trackingState)
                if (lastAnchorTrackingState != label) {
                    val previous = lastAnchorTrackingState ?: "NONE"
                    lastAnchorTrackingState = label
                    _uiState.update { it.copy(anchorTrackingState = label) }
                    logger.info(
                        category = DiagnosticCategory.TRACKING,
                        event = "ANCHOR_TRACKING_STATE_CHANGED",
                        details = "$previous -> $label",
                    )
                }
            }
        }
    }

    private fun onAnchorSpaceStateChanged(stateLabel: String) {
        if (lastAnchorSpaceState == stateLabel) return
        val previous = lastAnchorSpaceState ?: "NONE"
        lastAnchorSpaceState = stateLabel
        _uiState.update { it.copy(anchorSpaceState = stateLabel) }
        logger.info(
            category = DiagnosticCategory.TRACKING,
            event = "ANCHOR_SPACE_STATE_CHANGED",
            details = "$previous -> $stateLabel",
        )
    }

    private fun applyActivitySpaceFallback(
        currentGateway: SpatialTrackingGateway,
        reason: String,
        fallbackReason: String,
        errorSummary: String?,
    ) {
        // Release any stale anchor before switching to ActivitySpace fallback.
        cleanupActiveAnchor()

        val activitySpace = currentGateway.getActivitySpaceEntity()
        if (activitySpace != null) {
            _parentTarget.value = SpatialParentTarget.FallbackActivitySpace(
                activitySpace = activitySpace,
                basePose = SpatialAnchorPoseCalculator.defaultFallbackBasePose(),
                placementId = placementCounter.getAndIncrement(),
            )
        } else {
            _parentTarget.value = SpatialParentTarget.None
        }

        _uiState.update { current ->
            current.copy(
                placementMode = SpatialPlacementMode.FALLBACK_ACTIVITY_SPACE,
                placementDetail = fallbackReason,
                anchorTrackingState = "NONE",
                anchorSpaceState = "FALLBACK",
                lastError = errorSummary,
            )
        }

        val errSuffix = if (errorSummary.isNullOrBlank()) "" else ", error=$errorSummary"
        logger.warn(
            category = DiagnosticCategory.TRACKING,
            event = "PLACEMENT_FALLBACK_ACTIVITY_SPACE",
            details = "reason=$reason, detail=$fallbackReason$errSuffix",
        )
    }

    private fun detachRuntimeResources(reason: String) {
        deviceMonitorJob?.cancel()
        deviceMonitorJob = null
        cleanupActiveAnchor()
        lastDeviceTrackingState = null
        lastAnchorTrackingState = null
        lastAnchorSpaceState = null
        lastLoggedPoseTranslation = null
        latestDevicePose = null
        isDeviceCurrentlyTracking = false
        logger.debug(
            category = DiagnosticCategory.TRACKING,
            event = "TRACKING_RESOURCES_RELEASED",
            details = "reason=$reason",
        )
    }

    private fun cleanupActiveAnchor() {
        anchorMonitorJob?.cancel()
        anchorMonitorJob = null
        cleanupAnchorInstance(activeAnchor, activeAnchorSpace, anchorSpaceStateListener)
        activeAnchor = null
        activeAnchorSpace = null
        anchorSpaceStateListener = null
    }

    private fun cleanupAnchorInstance(
        anchor: Anchor?,
        anchorSpace: AnchorSpace?,
        listener: Consumer<AnchorSpace.State>?,
    ) {
        if (anchorSpace != null && listener != null) {
            try {
                anchorSpace.removeStateChangedListener(listener)
            } catch (_: Throwable) {
                // AnchorSpace may already be disposed during session teardown.
            }
        }
        if (anchor != null) {
            try {
                anchor.detach()
            } catch (_: Throwable) {
                // Ignore if already detached or session destroyed.
            }
        }
    }

    private fun hasPoseMovedEnough(previous: Vector3?, current: Vector3): Boolean {
        if (previous == null) return true
        return abs(previous.x - current.x) >= 0.02f ||
            abs(previous.y - current.y) >= 0.02f ||
            abs(previous.z - current.z) >= 0.02f
    }
}

internal fun formatTrackingState(state: TrackingState): String = when (state) {
    TrackingState.TRACKING -> "TRACKING"
    TrackingState.PAUSED -> "PAUSED"
    TrackingState.STOPPED -> "STOPPED"
    else -> state.toString()
}
