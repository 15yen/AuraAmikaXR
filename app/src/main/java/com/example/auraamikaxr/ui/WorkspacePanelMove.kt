package com.example.auraamikaxr.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.xr.compose.subspace.layout.MovePolicy
import androidx.xr.compose.subspace.layout.SpatialMoveEvent
import androidx.xr.compose.subspace.layout.SpatialMoveEventType
import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun rememberPanelMovePolicy(
    panel: String,
    placement: WorkspacePlacement,
    logger: DiagnosticLogger,
): MovePolicy {
    val currentPlacement = rememberUpdatedState(placement)
    return remember(panel, logger) {
        val diagnostics = PanelMoveDiagnostics(panel, logger)
        MovePolicy.system(scaleWithDistance = false) { event ->
            diagnostics.onMove(currentPlacement.value, event)
        }
    }
}

/** Only Amika carries the HUD move handle. The shared translation moves all three panels. */
@Composable
internal fun rememberCompanionMovePolicy(
    layout: CompanionLayout,
    shift: HudShift,
    onShift: (HudShift) -> Unit,
): MovePolicy {
    val currentLayout = rememberUpdatedState(layout)
    val currentShift = rememberUpdatedState(shift)
    val update = rememberUpdatedState(onShift)
    val density = rememberUpdatedState(LocalDensity.current.density)
    return remember {
        var start: HudShift? = null
        var origin = HudShift()
        MovePolicy.custom(scaleWithDistance = false) { event ->
            val point = HudShift(event.pose.translation.x / density.value, event.pose.translation.y / density.value)
            if (!point.x.isFinite() || !point.y.isFinite()) return@custom
            if (event.type == SpatialMoveEventType.Start) {
                start = point
                origin = currentShift.value
            } else {
                start?.let {
                    update.value(currentLayout.value.clamp(HudShift(origin.x + point.x - it.x, origin.y + point.y - it.y)))
                }
                if (event.type == SpatialMoveEventType.End) start = null
            }
        }
    }
}

/** Observes the system-owned move without writing pose, scale, or layout state. */
internal class PanelMoveDiagnostics(private val panel: String, private val logger: DiagnosticLogger) {
    private var start: SpatialMoveEvent? = null
    private var firstMotionZ: Float? = null
    private var maxScaleDelta = 0f

    fun onMove(placement: WorkspacePlacement, event: SpatialMoveEvent) {
        when (event.type) {
            SpatialMoveEventType.Start -> {
                start = event
                firstMotionZ = null
                maxScaleDelta = 0f
                log("WORKSPACE_MOVE_START", placement, event)
            }
            SpatialMoveEventType.Moving -> {
                val initial = start ?: return
                if (firstMotionZ == null) firstMotionZ = event.pose.translation.z - initial.pose.translation.z
                maxScaleDelta = maxOf(maxScaleDelta, abs(event.scale - initial.scale))
            }
            SpatialMoveEventType.End -> {
                val initial = start
                val peak = initial?.let { maxOf(maxScaleDelta, abs(event.scale - it.scale)) }
                val summary = ", first_dz_px=${firstMotionZ?.let { "%.1f".format(Locale.US, it) } ?: "unknown"}" +
                    ", max_scale_delta=${peak?.let { "%.4f".format(Locale.US, it) } ?: "unknown"}"
                log("WORKSPACE_MOVE_END", placement, event, summary)
                start = null
                firstMotionZ = null
            }
        }
    }

    private fun log(action: String, placement: WorkspacePlacement, event: SpatialMoveEvent, summary: String = "") {
        val p = event.pose.translation
        val q = event.pose.rotation
        val size = event.size
        val details = String.format(
            Locale.US,
            "panel=%s, mode=%s, scale=%.4f, size_px=%dx%dx%d, pose_parent_px=(%.1f,%.1f,%.1f), " +
                "rotation_xyzw=(%.3f,%.3f,%.3f,%.3f)",
            panel, placement.logMode, event.scale, size.width, size.height, size.depth, p.x, p.y, p.z, q.x, q.y, q.z, q.w,
        )
        logger.info(DiagnosticCategory.XR_SESSION, action, details + summary)
    }
}
