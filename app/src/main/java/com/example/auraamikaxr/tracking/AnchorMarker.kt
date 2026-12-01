package com.example.auraamikaxr.tracking

import android.graphics.Color
import android.view.Gravity
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.PanelEntity
import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger

/** A visible target for testing whether SceneCore content stays at the world anchor. */
@Composable
internal fun AnchorMarker(session: Session, target: SpatialParentTarget, logger: DiagnosticLogger) {
    DisposableEffect(session, target) {
        val offset = Vector3(0.55f, 0.30f, 0f)
        var marker: PanelEntity? = null
        val placement = when (target) {
            is SpatialParentTarget.WorldAnchor -> Triple(target.anchorSpace, Pose(offset), "空間固定")
            is SpatialParentTarget.FallbackActivitySpace -> Triple(
                target.activitySpace,
                Pose(target.basePose.translation + offset, target.basePose.rotation),
                "ActivitySpace",
            )
            SpatialParentTarget.None -> null
        }
        if (placement != null) {
            val (parent, pose, label) = placement
            try {
                val view = TextView(session.context).apply {
                    text = label
                    gravity = Gravity.CENTER
                    textSize = 18f
                    setTextColor(Color.WHITE)
                    setBackgroundColor(0xFF15475A.toInt())
                }
                marker = PanelEntity.create(
                    session, view, FloatSize2d(0.20f, 0.065f), "AuraAmikaXRAnchorMarker", pose, parent,
                )
                logger.info(DiagnosticCategory.TRACKING, "ANCHOR_MARKER_ATTACHED", label)
            } catch (error: RuntimeException) {
                logger.warn(DiagnosticCategory.TRACKING, "ANCHOR_MARKER_FAILED", label, error)
            }
        }
        onDispose {
            try {
                marker?.parent = null
            } catch (error: RuntimeException) {
                logger.warn(DiagnosticCategory.TRACKING, "ANCHOR_MARKER_DETACH_FAILED", "Session ended", error)
            }
        }
    }
}
