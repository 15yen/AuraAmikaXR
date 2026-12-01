package com.example.auraamikaxr.tracking

import androidx.xr.runtime.manifest.HEAD_TRACKING
import androidx.xr.runtime.manifest.SCENE_UNDERSTANDING_COARSE

/**
 * Runtime permission snapshot required for ARCore for Jetpack XR tracking & anchoring.
 */
data class XrPermissionState(
    val headTrackingGranted: Boolean = false,
    val sceneUnderstandingGranted: Boolean = false,
    val hasRequestedOnce: Boolean = false,
) {
    val allGranted: Boolean
        get() = headTrackingGranted && sceneUnderstandingGranted

    fun missingPermissions(): List<String> = buildList {
        if (!headTrackingGranted) add(HEAD_TRACKING)
        if (!sceneUnderstandingGranted) add(SCENE_UNDERSTANDING_COARSE)
    }

    fun formatSummary(): String {
        val head = if (headTrackingGranted) "GRANTED" else "DENIED"
        val scene = if (sceneUnderstandingGranted) "GRANTED" else "DENIED"
        return "HEAD_TRACKING=$head, SCENE_UNDERSTANDING_COARSE=$scene"
    }

    companion object {
        val REQUIRED_PERMISSIONS: Array<String> = arrayOf(
            HEAD_TRACKING,
            SCENE_UNDERSTANDING_COARSE,
        )
    }
}

/**
 * Outcome of [androidx.xr.runtime.Session.configure] for ARCore device tracking.
 */
enum class ArCoreConfigStatus(val label: String) {
    NOT_CONFIGURED("Not Configured"),
    CONFIGURED("Configured (SPATIAL)"),
    PERMISSION_REQUIRED("Permission Required"),
    UNSUPPORTED("Unsupported"),
    FAILED("Failed"),
}

/**
 * Current anchoring and placement mode.
 */
enum class SpatialPlacementMode(val label: String) {
    UNPLACED("UNPLACED"),
    WORLD_ANCHORED("WORLD_ANCHORED"),
    FALLBACK_ACTIVITY_SPACE("FALLBACK_ACTIVITY_SPACE"),
}

/**
 * Consolidated immutable UI & diagnostic state for ARCore spatial tracking.
 */
data class SpatialTrackingUiState(
    val permissions: XrPermissionState = XrPermissionState(),
    val arCoreConfigStatus: ArCoreConfigStatus = ArCoreConfigStatus.NOT_CONFIGURED,
    val arCoreConfigDetail: String = "XR Session 接続・権限確認待ち",
    val deviceTrackingState: String = "UNINITIALIZED",
    val devicePoseSummary: String = "N/A",
    val anchorTrackingState: String = "NONE",
    val anchorSpaceState: String = "NONE",
    val placementMode: SpatialPlacementMode = SpatialPlacementMode.UNPLACED,
    val placementDetail: String = "未配置（Full Space 有効化待ち）",
    val anchorAttemptCount: Int = 0,
    val lastError: String? = null,
)
