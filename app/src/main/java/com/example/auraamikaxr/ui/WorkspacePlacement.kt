package com.example.auraamikaxr.ui

import com.example.auraamikaxr.tracking.SpatialAnchorPoseCalculator

internal enum class WorkspacePlacement(val logMode: String) {
    World("WORLD_ANCHORED"),
    Follow("FOLLOW"),
    ViewSnapshot("FALLBACK_VIEW_SNAPSHOT"),
    ActivitySpace("FALLBACK_ACTIVITY_SPACE"),
}

internal data class WorkspacePlacementStatus(val followRequested: Boolean, val actual: WorkspacePlacement) {
    val requestLabel get() = if (followRequested) "FOLLOW" else "WORLD_ANCHORED"
    val followActive get() = actual == WorkspacePlacement.Follow
    val icon get() = if (followActive) PanelIcon.Follow else PanelIcon.Anchor
    val label get() = when {
        followActive -> "視界追従: ON"
        actual == WorkspacePlacement.World -> "視界追従: OFF"
        followRequested -> "視界追従を待機中"
        else -> "空間固定を待機中"
    }
    val hint get() = when {
        followActive -> "空間固定に切り替える"
        followRequested && actual == WorkspacePlacement.World -> "空間固定中。トラッキング待ちの追従を取り消す"
        followRequested -> "トラッキング待ちの仮配置。追従を取り消す"
        actual == WorkspacePlacement.World -> "空間固定中。視界追従に切り替える"
        else -> "アンカー未確立のため仮配置中。視界追従に切り替える"
    }
}

internal fun resolveWorkspacePlacement(
    followRequested: Boolean,
    viewTracking: Boolean,
    anchorAvailable: Boolean,
): WorkspacePlacement = when {
    followRequested && viewTracking -> WorkspacePlacement.Follow
    anchorAvailable -> WorkspacePlacement.World
    viewTracking -> WorkspacePlacement.ViewSnapshot
    else -> WorkspacePlacement.ActivitySpace
}

internal object WorkspacePanelLayout {
    const val AVATAR_WIDTH_DP = 480
    const val AVATAR_HEIGHT_DP = 700
    const val AVATAR_MAX_WIDTH_DP = 520
    const val AVATAR_MAX_HEIGHT_DP = 720
    const val DASHBOARD_HEIGHT_DP = 740
    const val VISION_WIDTH_DP = 404
    const val PANEL_GAP_DP = 44
    const val TEXT_SCALE = 1.18f
    private const val DASHBOARD_EXPANDED_WIDTH_DP = 1080
    private const val DASHBOARD_COLLAPSED_WIDTH_DP = 640
    private const val FULL_WIDTH_DP = AVATAR_WIDTH_DP + PANEL_GAP_DP + DASHBOARD_EXPANDED_WIDTH_DP
    const val DASHBOARD_RIGHT_DP = FULL_WIDTH_DP / 2
    const val AVATAR_CENTER_DP = -DASHBOARD_RIGHT_DP + AVATAR_WIDTH_DP / 2
    const val AVATAR_CENTER_Y_DP = (DASHBOARD_HEIGHT_DP - AVATAR_HEIGHT_DP) / 2
    const val MAX_WIDTH_DP = FULL_WIDTH_DP + (AVATAR_MAX_WIDTH_DP - AVATAR_WIDTH_DP)
    const val MAX_HEIGHT_DP = 800

    fun dashboardWidthDp(visionVisible: Boolean): Int =
        if (visionVisible) DASHBOARD_EXPANDED_WIDTH_DP else DASHBOARD_COLLAPSED_WIDTH_DP

    fun dashboardCenterDp(width: Int): Int = DASHBOARD_RIGHT_DP - width / 2

    // The common anchor's +Z axis faces the viewer. Keep its pose and move only the children.
    fun childDepthOffsetMeters(forwardDistanceMeters: Float): Float =
        SpatialAnchorPoseCalculator.DEFAULT_FORWARD_DISTANCE_METERS - forwardDistanceMeters

    // XR Compose rc01 adds a 0.5 m local offset for FollowTarget.view.
    fun viewDepthOffsetMeters(rootScale: Float): Float =
        0.5f - SpatialAnchorPoseCalculator.DEFAULT_FORWARD_DISTANCE_METERS / rootScale
}
