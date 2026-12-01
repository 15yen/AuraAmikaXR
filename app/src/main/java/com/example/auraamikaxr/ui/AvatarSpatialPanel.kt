package com.example.auraamikaxr.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.xr.arcore.Anchor
import androidx.xr.compose.platform.LocalSession
import androidx.xr.compose.spatial.ExperimentalFollowingSubspaceApi
import androidx.xr.compose.spatial.Subspace
import androidx.xr.compose.subspace.SpatialBox
import androidx.xr.compose.subspace.SpatialBoxScope
import androidx.xr.compose.subspace.SpatialPanel
import androidx.xr.compose.subspace.SubspaceComposable
import androidx.xr.compose.subspace.animation.follow.FollowMode
import androidx.xr.compose.subspace.animation.follow.FollowTarget
import androidx.xr.compose.subspace.draw.scale
import androidx.xr.compose.subspace.layout.MovePolicy
import androidx.xr.compose.subspace.layout.SubspaceModifier
import androidx.xr.compose.subspace.layout.height
import androidx.xr.compose.subspace.layout.movable
import androidx.xr.compose.subspace.layout.offset
import androidx.xr.compose.subspace.layout.requiredSizeIn
import androidx.xr.compose.subspace.layout.resizable
import androidx.xr.compose.subspace.layout.width
import androidx.xr.compose.unit.DpVolumeSize
import androidx.xr.scenecore.Space
import androidx.xr.scenecore.scene
import com.example.auraamikaxr.avatar.WebViewHost
import com.example.auraamikaxr.avatar.WebViewSlot
import com.example.auraamikaxr.tracking.SpatialAnchorPoseCalculator

@OptIn(ExperimentalFollowingSubspaceApi::class)
@Composable
internal fun WorkspaceSubspace(
    placement: WorkspacePlacement,
    anchor: Anchor?,
    recenterRevision: Int,
    forwardDistanceMeters: Float,
    content: @Composable @SubspaceComposable SpatialBoxScope.() -> Unit,
) {
    val target = when (placement) {
        WorkspacePlacement.World -> anchor?.let { FollowTarget.anchor(it, FollowMode.tight()) }
        WorkspacePlacement.Follow -> FollowTarget.view(FollowMode.tight())
        WorkspacePlacement.ViewSnapshot -> FollowTarget.view(FollowMode.snap())
        WorkspacePlacement.ActivitySpace -> null
    }
    val bounds = SubspaceModifier.requiredSizeIn(
        maxWidth = WorkspacePanelLayout.MAX_WIDTH_DP.dp,
        maxHeight = WorkspacePanelLayout.MAX_HEIGHT_DP.dp,
    )
    val scene = LocalSession.current?.scene ?: return
    val density = LocalDensity.current
    val childZ = with(density) {
        scene.virtualPixelDensity.convertMetersToPixels(
            WorkspacePanelLayout.childDepthOffsetMeters(forwardDistanceMeters),
        ).toDp()
    }
    // Keep this group present in both modes so a depth change only updates layout.
    val panels: @Composable @SubspaceComposable SpatialBoxScope.() -> Unit = {
        SpatialBox(modifier = SubspaceModifier.offset(z = childZ), content = content)
    }
    key(recenterRevision) {
        when {
            target == null -> Subspace(modifier = bounds, content = panels)
            placement == WorkspacePlacement.World -> Subspace(follow = target, modifier = bounds, content = panels)
            else -> {
                // The view-following root applies the system's recommended scale.
                val rootScale = runCatching { scene.keyEntity?.getScale(Space.ACTIVITY) }.getOrNull()
                    ?.takeIf { it.isFinite() && it > 0f } ?: 1f
                val z = WorkspacePanelLayout.viewDepthOffsetMeters(rootScale)
                val y = SpatialAnchorPoseCalculator.DEFAULT_VERTICAL_OFFSET_METERS / rootScale
                val shifted = with(density) {
                    bounds.offset(
                        y = scene.virtualPixelDensity.convertMetersToPixels(y).toDp(),
                        z = scene.virtualPixelDensity.convertMetersToPixels(z).toDp(),
                    )
                }
                Subspace(follow = target, modifier = shifted) {
                    SpatialBox(modifier = SubspaceModifier.scale(1f / rootScale), content = panels)
                }
            }
        }
    }
}

@Composable
@SubspaceComposable
internal fun AvatarSpatialPanel(
    slot: WebViewSlot,
    movePolicy: MovePolicy,
    hudPanel: HudPanel?,
    onSizeChanged: (IntSize) -> Unit,
) {
    val panel = hudPanel ?: HudPanel(
        WorkspacePanelLayout.AVATAR_WIDTH_DP.toFloat(), WorkspacePanelLayout.AVATAR_HEIGHT_DP.toFloat(),
        WorkspacePanelLayout.AVATAR_CENTER_DP.toFloat(), WorkspacePanelLayout.AVATAR_CENTER_Y_DP.toFloat(),
    )
    // rc01 retains the system-resized dimensions when merely disabled. Remove that modifier
    // in the HUD so a previous dashboard resize cannot override the compact measurements.
    val resize = if (hudPanel == null) {
        SubspaceModifier.resizable(
            minimumSize = DpVolumeSize(300.dp, 420.dp, 0.dp),
            maximumSize = DpVolumeSize(
                WorkspacePanelLayout.AVATAR_MAX_WIDTH_DP.dp, WorkspacePanelLayout.AVATAR_MAX_HEIGHT_DP.dp, 0.dp,
            ),
            maintainAspectRatio = true,
        )
    } else SubspaceModifier
    SpatialPanel(
        SubspaceModifier.offset(x = panel.x.dp, y = panel.y.dp)
            .then(resize)
            .width(panel.width.dp)
            .height(panel.height.dp)
            .movable(movePolicy = movePolicy),
    ) {
        WebViewHost(slot, Modifier.fillMaxSize().onSizeChanged(onSizeChanged))
    }
}
