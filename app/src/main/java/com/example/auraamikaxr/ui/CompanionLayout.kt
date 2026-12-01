package com.example.auraamikaxr.ui

import com.example.auraamikaxr.network.ServerEndpoint
import com.example.auraamikaxr.tracking.SpatialAnchorPoseCalculator
import kotlin.math.PI
import kotlin.math.tan

internal enum class WorkspaceMode(val label: String) {
    COMPANION_HUD("生活モード"), DASHBOARD("管理モード");

    companion object {
        fun restore(value: String?) = entries.firstOrNull { it.name == value } ?: COMPANION_HUD
    }
}

internal data class WorkspacePresentation(
    val spatial: Boolean,
    val hasSession: Boolean,
    val page: WorkspacePage,
    val mode: WorkspaceMode,
) {
    val avatarVisible get() = spatial && hasSession && page != WorkspacePage.Probe
    val companionVisible get() = avatarVisible && mode == WorkspaceMode.COMPANION_HUD &&
        (page == WorkspacePage.Chat || page == WorkspacePage.Vision)

    fun activeAvatarEndpoint(saved: ServerEndpoint?, resumed: Boolean, lanAllowed: Boolean): ServerEndpoint? =
        saved.takeIf { avatarVisible && resumed && lanAllowed }

    fun forwardDistanceMeters(distance: CompanionDistance): Float =
        if (companionVisible) distance.meters else SpatialAnchorPoseCalculator.DEFAULT_FORWARD_DISTANCE_METERS
}

internal enum class CompanionDistance(val label: String, val meters: Float, val preferenceValue: String) {
    NEAR("近め", 0.80f, "near"),
    STANDARD("標準", 0.90f, "standard"),
    FAR("遠め", 1.15f, "far");

    companion object {
        const val PREFERENCE_KEY = "companion_distance"
        fun restore(value: String?) = entries.firstOrNull { it.preferenceValue == value } ?: STANDARD
    }
}

internal enum class CompanionEdgePlacement(val label: String, val preferenceValue: String) {
    STANDARD("標準", "standard"),
    OUTER("端ギリギリ", "outer"),
    INSET("内側寄り", "inset");

    companion object {
        const val PREFERENCE_KEY = "companion_edge_placement"
        fun restore(value: String?, legacyInset: Boolean) =
            entries.firstOrNull { it.preferenceValue == value } ?: if (legacyInset) INSET else STANDARD
    }
}

internal enum class CompanionAvatarSize(val label: String, val width: Int, val height: Int, val preferenceValue: String) {
    SMALL("小", 320, 426, "small"),
    MEDIUM("中", 400, 530, "medium"),
    LARGE("大", 460, 610, "large");

    companion object {
        const val PREFERENCE_KEY = "companion_avatar_size"
        fun restore(value: String?) = entries.firstOrNull { it.preferenceValue == value } ?: MEDIUM
    }
}

internal data class CompanionPreferences(
    val onRight: Boolean = false,
    val edgePlacement: CompanionEdgePlacement = CompanionEdgePlacement.STANDARD,
    val captions: Boolean = true,
    val distance: CompanionDistance = CompanionDistance.STANDARD,
    val avatarSize: CompanionAvatarSize = CompanionAvatarSize.MEDIUM,
)

internal data class HudShift(val x: Float = 0f, val y: Float = 0f)

internal data class HudPanel(val width: Float, val height: Float, val x: Float, val y: Float) {
    val left get() = x - width / 2
    val right get() = x + width / 2
    val bottom get() = y - height / 2
    val top get() = y + height / 2

    fun shifted(shift: HudShift) = copy(x = x + shift.x, y = y + shift.y)

}

internal class CompanionLayout(
    settings: CompanionPreferences,
    measuredDpPerMeter: Float = REFERENCE_DP_PER_METER,
) {
    private val dpPerMeter = measuredDpPerMeter.takeIf { it.isFinite() && it > 0 } ?: REFERENCE_DP_PER_METER
    private val distanceRatio = settings.distance.meters / CompanionDistance.STANDARD.meters
    private val densityRatio = dpPerMeter / REFERENCE_DP_PER_METER
    // Dense XR viewports use the physical angular projection for placement without enlarging the UI.
    private val sizeScale = distanceRatio * minOf(1f, densityRatio)
    val captionScale get() = sizeScale
    private val side = if (settings.onRight) 1 else -1
    private val anchorY = SpatialAnchorPoseCalculator.DEFAULT_VERTICAL_OFFSET_METERS * dpPerMeter
    val depthDp = settings.distance.meters * dpPerMeter

    private val geometry = when (settings.edgePlacement) {
        CompanionEdgePlacement.STANDARD -> EdgeGeometry(26.5, -15.0, -15.0, 11.6)
        CompanionEdgePlacement.OUTER -> EdgeGeometry(28.3, -16.8, -16.8, 12.8)
        // At 10.4°, a 56 dp pill would reach below +9° at the reference distance.
        CompanionEdgePlacement.INSET -> EdgeGeometry(24.7, -13.2, -15.0, 10.9)
    }
    private val avatarWidthDp = settings.avatarSize.width * sizeScale
    private val clearCenter = atAngle(12.6)
    private val avatarOuterEdge = maxOf(atAngle(geometry.avatarOuter), clearCenter + avatarWidthDp)
    val avatar = bottomPanel(settings.avatarSize.width, settings.avatarSize.height,
        side * (avatarOuterEdge - avatarWidthDp / 2), geometry.avatarBottom)
    private val captionRestingBottom = atAngle(geometry.captionBottom) - anchorY
    val caption = bottomPanel(620, 250,
        avatar.x - side * (avatar.width / 2 + (28 + 620 / 2) * sizeScale), geometry.captionBottom).let {
        it.copy(y = minOf(it.y, atAngle(-8.6) - anchorY - it.height / 2))
    }
    val compactPill = topPill(260, 56, geometry.pillTop)
    // The overlay grows down. Outer mode's resting pill can sit higher than the expanded controls.
    val expandedPill = topPill(560, 70 + 36, minOf(geometry.pillTop, 11.6))
    val controlsHeight = 70 * sizeScale
    private val panels = listOf(avatar, caption, compactPill, expandedPill)

    fun eyeY(localY: Float) = localY + anchorY

    fun captionAtHeight(height: Float, shift: HudShift): HudPanel {
        val actualHeight = height.coerceAtMost(caption.height)
        return caption.copy(height = actualHeight,
            y = minOf(captionRestingBottom + actualHeight / 2, caption.top - actualHeight / 2)).shifted(shift)
    }

    fun clamp(shift: HudShift): HudShift {
        val xLimit = atAngle(31.55)
        val yLimit = atAngle(18.05)
        val leftLimit = -xLimit - panels.minOf { it.left }
        val rightLimit = xLimit - panels.maxOf { it.right }
        val minX = if (side > 0) maxOf(leftLimit, clearCenter - avatar.left) else leftLimit
        val maxX = if (side < 0) minOf(rightLimit, -clearCenter - avatar.right) else rightLimit
        val minY = maxOf(
            -yLimit - eyeY(panels.minOf { it.bottom }),
            atAngle(9.05) - eyeY(compactPill.bottom),
        )
        // Moving up would raise the pill above this preset's calibrated upper edge.
        return HudShift(shift.x.coerceIn(minX, maxX), shift.y.coerceIn(minY, 0f))
    }

    private fun bottomPanel(width: Int, height: Int, x: Float, bottom: Double) =
        HudPanel(width * sizeScale, height * sizeScale, x, atAngle(bottom) - anchorY + height * sizeScale / 2)

    private fun topPill(width: Int, height: Int, top: Double) =
        HudPanel(width * sizeScale, height * sizeScale, 0f, atAngle(top) - anchorY - height * sizeScale / 2)

    private fun atAngle(degrees: Double) = depthDp * tan(degrees * PI / 180).toFloat()

    private data class EdgeGeometry(
        val avatarOuter: Double,
        val avatarBottom: Double,
        val captionBottom: Double,
        val pillTop: Double,
    )

    companion object {
        const val REFERENCE_DP_PER_METER = 1915f
    }
}

internal data class HudPillPresentation(val expanded: Boolean, val backgroundAlpha: Float, val contentAlpha: Float) {
    companion object {
        fun resolve(hovered: Boolean, tapped: Boolean, attention: Boolean): HudPillPresentation =
            when {
                hovered || tapped -> HudPillPresentation(true, 0.94f, 1f)
                attention -> HudPillPresentation(false, 0.88f, 0.95f)
                else -> HudPillPresentation(false, 0.60f, 0.92f)
            }
    }
}
