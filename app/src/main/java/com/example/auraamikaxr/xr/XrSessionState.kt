package com.example.auraamikaxr.xr

import androidx.xr.scenecore.SpatialCapability

/**
 * High-level status of the Jetpack XR [androidx.xr.runtime.Session].
 */
enum class XrSessionStatus(val label: String) {
    INITIALIZING("Initializing"),
    ACTIVE("Active"),
    PAUSED("Paused"),
    UNAVAILABLE("Unavailable"),
    DESTROYED("Destroyed"),
}

/**
 * Current or desired Android XR space mode.
 */
enum class XrSpaceMode(val label: String) {
    FULL_SPACE("Full Space"),
    HOME_SPACE("Home Space"),
    UNAVAILABLE("Unavailable"),
}

/**
 * Tracked Activity lifecycle state for XR diagnostics.
 */
enum class ActivityLifecycleState(val label: String) {
    INITIALIZED("INITIALIZED"),
    CREATED("CREATED"),
    STARTED("STARTED"),
    RESUMED("RESUMED"),
    PAUSED("PAUSED"),
    STOPPED("STOPPED"),
    DESTROYED("DESTROYED"),
}

/**
 * Immutable snapshot of SceneCore [SpatialCapability] flags.
 */
data class SpatialCapabilitySummary(
    val spatialUi: Boolean = false,
    val content3d: Boolean = false,
    val passthroughControl: Boolean = false,
    val appEnvironment: Boolean = false,
    val spatialAudio: Boolean = false,
    val embedActivity: Boolean = false,
) {
    fun formatActiveList(): String {
        val active = buildList {
            if (spatialUi) add("SPATIAL_UI")
            if (content3d) add("SPATIAL_3D_CONTENT")
            if (passthroughControl) add("PASSTHROUGH_CONTROL")
            if (appEnvironment) add("APP_ENVIRONMENT")
            if (spatialAudio) add("SPATIAL_AUDIO")
            if (embedActivity) add("EMBED_ACTIVITY")
        }
        return if (active.isEmpty()) "NONE" else active.joinToString(", ")
    }

    companion object {
        fun fromCapabilities(capabilities: Set<SpatialCapability>): SpatialCapabilitySummary {
            return SpatialCapabilitySummary(
                spatialUi = capabilities.contains(SpatialCapability.SPATIAL_UI),
                content3d = capabilities.contains(SpatialCapability.SPATIAL_3D_CONTENT),
                passthroughControl = capabilities.contains(SpatialCapability.PASSTHROUGH_CONTROL),
                appEnvironment = capabilities.contains(SpatialCapability.APP_ENVIRONMENT),
                spatialAudio = capabilities.contains(SpatialCapability.SPATIAL_AUDIO),
                embedActivity = capabilities.contains(SpatialCapability.EMBED_ACTIVITY),
            )
        }
    }
}

/**
 * Consolidated immutable UI state for XR Session and Activity lifecycle monitoring.
 */
data class XrSessionUiState(
    val hasXrSpatialFeature: Boolean = false,
    val sessionStatus: XrSessionStatus = XrSessionStatus.INITIALIZING,
    val sessionDetail: String = "XR Session の初期化待機中",
    val spaceMode: XrSpaceMode = XrSpaceMode.UNAVAILABLE,
    val desiredSpaceMode: XrSpaceMode = XrSpaceMode.FULL_SPACE,
    val capabilities: SpatialCapabilitySummary = SpatialCapabilitySummary(),
    val spatialVisibility: String = "UNKNOWN",
    val activityLifecycleState: ActivityLifecycleState = ActivityLifecycleState.INITIALIZED,
    val hasWindowFocus: Boolean = false,
    val lifecycleTransitionCount: Int = 0,
    val lastLifecycleEvent: String = "NONE",
    val canSwitchSpace: Boolean = false,
)
