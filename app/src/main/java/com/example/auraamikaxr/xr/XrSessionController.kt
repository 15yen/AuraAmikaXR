package com.example.auraamikaxr.xr

import androidx.xr.runtime.Session
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.SpatialVisibility
import androidx.xr.scenecore.scene
import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import java.util.function.Consumer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Thin abstraction over SceneCore space-mode requests so [XrSessionController] can be tested on
 * the local JVM without Android XR runtime natives.
 */
interface XrSpaceGateway {
    fun requestFullSpace()
    fun requestHomeSpace()
}

private class SceneCoreSpaceGateway(
    private val session: Session,
) : XrSpaceGateway {
    override fun requestFullSpace() {
        session.scene.requestFullSpace()
    }

    override fun requestHomeSpace() {
        session.scene.requestHomeSpace()
    }
}

/**
 * Coordinates Full Space lifecycle management and diagnostic state tracking.
 *
 * Design notes verified against Jetpack XR runtime 1.0.0 / scenecore 1.0.0 / compose 1.0.0-rc01:
 * - [Session] automatically binds to its [androidx.lifecycle.LifecycleOwner] for resume/pause/destroy.
 * - Compose XR's internal `SessionSpatialConfiguration` owns the single-slot
 *   `scene.setSpaceChangedListener`, so this controller intentionally does NOT overwrite it and
 *   instead uses multi-listener `addSpatialCapabilitiesChangedListener` and
 *   `addSpatialVisibilityChangedListener`.
 */
class XrSessionController(
    private val logger: DiagnosticLogger,
) {
    private val _uiState = MutableStateFlow(XrSessionUiState())
    val uiState: StateFlow<XrSessionUiState> = _uiState.asStateFlow()

    private var attachedSession: Session? = null
    private var spaceGateway: XrSpaceGateway? = null
    private var capabilitiesListener: Consumer<Set<SpatialCapability>>? = null
    private var visibilityListener: Consumer<SpatialVisibility>? = null

    fun onActivityLifecycleEvent(newState: ActivityLifecycleState, detail: String = "") {
        val previous = _uiState.value.activityLifecycleState
        val eventName = "ON_${newState.label}"
        val nextSessionStatus = deriveSessionStatus(
            hasSession = spaceGateway != null,
            hasXrSpatialFeature = _uiState.value.hasXrSpatialFeature,
            lifecycleState = newState,
        )

        _uiState.update { current ->
            current.copy(
                activityLifecycleState = newState,
                lifecycleTransitionCount = current.lifecycleTransitionCount + 1,
                lastLifecycleEvent = eventName,
                sessionStatus = nextSessionStatus,
                sessionDetail = describeSessionStatus(
                    status = nextSessionStatus,
                    hasXrSpatialFeature = current.hasXrSpatialFeature,
                ),
            )
        }

        val suffix = if (detail.isNotBlank()) " ($detail)" else ""
        logger.info(
            category = DiagnosticCategory.LIFECYCLE,
            event = eventName,
            details = "${previous.label} -> ${newState.label}, session=${nextSessionStatus.label}$suffix",
        )

        when (newState) {
            ActivityLifecycleState.RESUMED -> {
                ensureDesiredSpaceModeIfEligible(trigger = "onResume")
            }
            ActivityLifecycleState.DESTROYED -> {
                detachSessionInternal(reason = "activity_destroyed")
            }
            else -> Unit
        }
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        val previous = _uiState.value.hasWindowFocus
        if (previous == hasFocus) return

        _uiState.update { it.copy(hasWindowFocus = hasFocus) }
        logger.debug(
            category = DiagnosticCategory.LIFECYCLE,
            event = "WINDOW_FOCUS_CHANGED",
            details = "hasFocus=$hasFocus",
        )

        if (hasFocus) {
            ensureDesiredSpaceModeIfEligible(trigger = "onWindowFocusChanged")
        }
    }

    /**
     * Attaches or updates the Compose-managed Jetpack XR [Session].
     */
    fun attachSession(session: Session?, hasXrSpatialFeature: Boolean) {
        if (attachedSession === session && _uiState.value.hasXrSpatialFeature == hasXrSpatialFeature) {
            return
        }

        detachSessionInternal(reason = "rebind")

        if (session == null) {
            val status = deriveSessionStatus(
                hasSession = false,
                hasXrSpatialFeature = hasXrSpatialFeature,
                lifecycleState = _uiState.value.activityLifecycleState,
            )
            _uiState.update { current ->
                current.copy(
                    hasXrSpatialFeature = hasXrSpatialFeature,
                    sessionStatus = status,
                    sessionDetail = describeSessionStatus(status, hasXrSpatialFeature),
                    spaceMode = XrSpaceMode.UNAVAILABLE,
                    capabilities = SpatialCapabilitySummary(),
                    spatialVisibility = "UNKNOWN",
                    canSwitchSpace = false,
                )
            }
            logger.info(
                category = DiagnosticCategory.XR_SESSION,
                event = if (hasXrSpatialFeature) "SESSION_PENDING" else "SESSION_UNAVAILABLE",
                details = "hasXrSpatialFeature=$hasXrSpatialFeature, status=${status.label}",
            )
            return
        }

        try {
            val scene = session.scene
            val initialCaps = SpatialCapabilitySummary.fromCapabilities(scene.spatialCapabilities)
            val capListener = Consumer<Set<SpatialCapability>> { updated ->
                onCapabilitiesUpdated(SpatialCapabilitySummary.fromCapabilities(updated))
            }
            val visListener = Consumer<SpatialVisibility> { visibility ->
                onSpatialVisibilityUpdated(visibility.toString())
            }

            scene.addSpatialCapabilitiesChangedListener(capListener)
            scene.addSpatialVisibilityChangedListener(visListener)

            attachedSession = session
            capabilitiesListener = capListener
            visibilityListener = visListener

            attachGatewayInternal(
                gateway = SceneCoreSpaceGateway(session),
                initialCapabilities = initialCaps,
                hasXrSpatialFeature = hasXrSpatialFeature,
            )
        } catch (t: Throwable) {
            detachSessionInternal(reason = "attach_failed")
            _uiState.update { current ->
                current.copy(
                    hasXrSpatialFeature = hasXrSpatialFeature,
                    sessionStatus = XrSessionStatus.UNAVAILABLE,
                    sessionDetail = "Session アタッチ失敗: ${t::class.java.simpleName}",
                    spaceMode = XrSpaceMode.UNAVAILABLE,
                    canSwitchSpace = false,
                )
            }
            logger.error(
                category = DiagnosticCategory.XR_SESSION,
                event = "SESSION_ATTACH_ERROR",
                details = "Failed to inspect or subscribe to SceneCore Scene",
                throwable = t,
            )
        }
    }

    internal fun attachGatewayForTesting(
        gateway: XrSpaceGateway,
        initialCapabilities: SpatialCapabilitySummary,
        hasXrSpatialFeature: Boolean = true,
    ) {
        detachSessionInternal(reason = "test_rebind")
        attachGatewayInternal(
            gateway = gateway,
            initialCapabilities = initialCapabilities,
            hasXrSpatialFeature = hasXrSpatialFeature,
        )
    }

    internal fun onCapabilitiesUpdated(summary: SpatialCapabilitySummary) {
        val previous = _uiState.value
        val nextSpaceMode = deriveSpaceMode(hasSession = spaceGateway != null, capabilities = summary)
        _uiState.update { current ->
            current.copy(
                capabilities = summary,
                spaceMode = nextSpaceMode,
            )
        }

        if (previous.spaceMode != nextSpaceMode || previous.capabilities != summary) {
            logger.info(
                category = DiagnosticCategory.XR_SESSION,
                event = "CAPABILITIES_CHANGED",
                details = "space=${previous.spaceMode.label} -> ${nextSpaceMode.label}, caps=[${summary.formatActiveList()}]",
            )
        }
    }

    internal fun onSpatialVisibilityUpdated(visibilityLabel: String) {
        val previous = _uiState.value.spatialVisibility
        if (previous == visibilityLabel) return

        _uiState.update { it.copy(spatialVisibility = visibilityLabel) }
        logger.debug(
            category = DiagnosticCategory.XR_SESSION,
            event = "SPATIAL_VISIBILITY_CHANGED",
            details = "$previous -> $visibilityLabel",
        )
    }

    /**
     * Explicit user action to enter Full Space (also sets desired mode so Full Space is maintained).
     */
    fun requestFullSpace(reason: String = "manual_user_request") {
        _uiState.update { it.copy(desiredSpaceMode = XrSpaceMode.FULL_SPACE) }
        val gateway = spaceGateway
        if (gateway == null) {
            logger.warn(
                category = DiagnosticCategory.XR_SESSION,
                event = "REQUEST_FULL_SPACE_SKIPPED",
                details = "reason=$reason, session unavailable",
            )
            return
        }
        try {
            logger.info(
                category = DiagnosticCategory.XR_SESSION,
                event = "REQUEST_FULL_SPACE",
                details = "reason=$reason, currentSpace=${_uiState.value.spaceMode.label}, hasFocus=${_uiState.value.hasWindowFocus}",
            )
            gateway.requestFullSpace()
        } catch (t: Throwable) {
            logger.error(
                category = DiagnosticCategory.XR_SESSION,
                event = "REQUEST_FULL_SPACE_FAILED",
                details = "reason=$reason",
                throwable = t,
            )
        }
    }

    /**
     * Explicit user action to switch to Home Space (updates desired mode so the controller does
     * not immediately force the app back into Full Space).
     */
    fun requestHomeSpace(reason: String = "manual_user_request") {
        _uiState.update { it.copy(desiredSpaceMode = XrSpaceMode.HOME_SPACE) }
        val gateway = spaceGateway
        if (gateway == null) {
            logger.warn(
                category = DiagnosticCategory.XR_SESSION,
                event = "REQUEST_HOME_SPACE_SKIPPED",
                details = "reason=$reason, session unavailable",
            )
            return
        }
        try {
            logger.info(
                category = DiagnosticCategory.XR_SESSION,
                event = "REQUEST_HOME_SPACE",
                details = "reason=$reason, currentSpace=${_uiState.value.spaceMode.label}, hasFocus=${_uiState.value.hasWindowFocus}",
            )
            gateway.requestHomeSpace()
        } catch (t: Throwable) {
            logger.error(
                category = DiagnosticCategory.XR_SESSION,
                event = "REQUEST_HOME_SPACE_FAILED",
                details = "reason=$reason",
                throwable = t,
            )
        }
    }

    fun release() {
        detachSessionInternal(reason = "controller_release")
    }

    private fun attachGatewayInternal(
        gateway: XrSpaceGateway,
        initialCapabilities: SpatialCapabilitySummary,
        hasXrSpatialFeature: Boolean,
    ) {
        spaceGateway = gateway
        val lifecycleState = _uiState.value.activityLifecycleState
        val status = deriveSessionStatus(
            hasSession = true,
            hasXrSpatialFeature = hasXrSpatialFeature,
            lifecycleState = lifecycleState,
        )
        val spaceMode = deriveSpaceMode(hasSession = true, capabilities = initialCapabilities)

        _uiState.update { current ->
            current.copy(
                hasXrSpatialFeature = hasXrSpatialFeature,
                sessionStatus = status,
                sessionDetail = describeSessionStatus(status, hasXrSpatialFeature),
                spaceMode = spaceMode,
                capabilities = initialCapabilities,
                canSwitchSpace = true,
            )
        }

        logger.info(
            category = DiagnosticCategory.XR_SESSION,
            event = "SESSION_ATTACHED",
            details = "status=${status.label}, space=${spaceMode.label}, caps=[${initialCapabilities.formatActiveList()}]",
        )

        ensureDesiredSpaceModeIfEligible(trigger = "session_attached")
    }

    private fun ensureDesiredSpaceModeIfEligible(trigger: String) {
        val state = _uiState.value
        if (spaceGateway == null) return
        if (state.desiredSpaceMode != XrSpaceMode.FULL_SPACE) return
        if (state.spaceMode == XrSpaceMode.FULL_SPACE) return
        if (state.activityLifecycleState != ActivityLifecycleState.RESUMED) return
        if (!state.hasWindowFocus) {
            logger.debug(
                category = DiagnosticCategory.XR_SESSION,
                event = "AUTO_FULL_SPACE_DEFERRED",
                details = "trigger=$trigger, waiting for window focus",
            )
            return
        }

        requestFullSpace(reason = "auto_maintain_$trigger")
    }

    private fun detachSessionInternal(reason: String) {
        val session = attachedSession
        if (session != null) {
            try {
                capabilitiesListener?.let { session.scene.removeSpatialCapabilitiesChangedListener(it) }
                visibilityListener?.let { session.scene.removeSpatialVisibilityChangedListener(it) }
            } catch (t: Throwable) {
                logger.warn(
                    category = DiagnosticCategory.XR_SESSION,
                    event = "SESSION_DETACH_WARNING",
                    details = "reason=$reason, listener cleanup threw exception",
                    throwable = t,
                )
            }
            logger.info(
                category = DiagnosticCategory.XR_SESSION,
                event = "SESSION_DETACHED",
                details = "reason=$reason",
            )
        }
        attachedSession = null
        spaceGateway = null
        capabilitiesListener = null
        visibilityListener = null
    }

    private fun deriveSessionStatus(
        hasSession: Boolean,
        hasXrSpatialFeature: Boolean,
        lifecycleState: ActivityLifecycleState,
    ): XrSessionStatus {
        return when {
            lifecycleState == ActivityLifecycleState.DESTROYED -> XrSessionStatus.DESTROYED
            !hasXrSpatialFeature && !hasSession -> XrSessionStatus.UNAVAILABLE
            !hasSession -> XrSessionStatus.INITIALIZING
            lifecycleState == ActivityLifecycleState.PAUSED ||
                lifecycleState == ActivityLifecycleState.STOPPED -> XrSessionStatus.PAUSED
            else -> XrSessionStatus.ACTIVE
        }
    }

    private fun deriveSpaceMode(
        hasSession: Boolean,
        capabilities: SpatialCapabilitySummary,
    ): XrSpaceMode {
        if (!hasSession) return XrSpaceMode.UNAVAILABLE
        return if (capabilities.spatialUi) XrSpaceMode.FULL_SPACE else XrSpaceMode.HOME_SPACE
    }

    private fun describeSessionStatus(
        status: XrSessionStatus,
        hasXrSpatialFeature: Boolean,
    ): String {
        return when (status) {
            XrSessionStatus.INITIALIZING -> "XR Spatial 機能あり・Session 初期化待機中"
            XrSessionStatus.ACTIVE -> "XR Session 稼働中（Activity ライフサイクル連動）"
            XrSessionStatus.PAUSED -> "Activity 一時停止に伴い XR Session 一時停止中"
            XrSessionStatus.UNAVAILABLE -> if (hasXrSpatialFeature) {
                "XR Session を取得できません（フォールバック表示）"
            } else {
                "非 XR 環境または XR Spatial 機能未検出（2D フォールバック）"
            }
            XrSessionStatus.DESTROYED -> "Activity 破棄に伴い XR Session 解放済み"
        }
    }
}
