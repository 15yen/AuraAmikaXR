package com.example.auraamikaxr.ui

import androidx.xr.compose.subspace.layout.SpatialMoveEvent
import androidx.xr.compose.subspace.layout.SpatialMoveEventType
import androidx.xr.compose.unit.IntVolumeSize
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelMoveDiagnosticsTest {
    @Test
    fun logsStartAndEndWithConstantScaleAndChangedPoseForBothModes() {
        for ((placement, panel) in listOf(WorkspacePlacement.World to "avatar", WorkspacePlacement.Follow to "dashboard")) {
            val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink)
            val move = PanelMoveDiagnostics(panel, logger)
            move.onMove(placement, event(SpatialMoveEventType.Start, z = -1000f))
            move.onMove(placement, event(SpatialMoveEventType.Moving, z = -985f))
            move.onMove(placement, event(SpatialMoveEventType.Moving, z = -960f))
            move.onMove(placement, event(SpatialMoveEventType.End, z = -950f))

            val records = logger.entries.value
            assertEquals(listOf("WORKSPACE_MOVE_START", "WORKSPACE_MOVE_END"), records.map { it.event })
            assertTrue(records.all { "panel=$panel, mode=${placement.logMode}, scale=1.0000, size_px=640x930x0" in it.details })
            assertTrue("pose_parent_px=(0.0,0.0,-1000.0)" in records.first().details)
            assertTrue("pose_parent_px=(0.0,0.0,-950.0)" in records.last().details)
            assertTrue("first_dz_px=15.0, max_scale_delta=0.0000" in records.last().details)
        }
    }

    @Test
    fun reportsTransientScalePeakEvenIfScaleReturnsToStartAndResetsForNextGesture() {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink)
        val move = PanelMoveDiagnostics("avatar", logger)
        val placement = WorkspacePlacement.World
        move.onMove(placement, event(SpatialMoveEventType.Start))
        move.onMove(placement, event(SpatialMoveEventType.Moving, scale = 1.4f))
        move.onMove(placement, event(SpatialMoveEventType.End))
        assertTrue("max_scale_delta=0.4000" in logger.entries.value.last().details)

        move.onMove(placement, event(SpatialMoveEventType.Start))
        move.onMove(placement, event(SpatialMoveEventType.End))
        assertTrue("first_dz_px=unknown, max_scale_delta=0.0000" in logger.entries.value.last().details)
    }

    private fun event(type: SpatialMoveEventType, z: Float = 0f, scale: Float = 1f): SpatialMoveEvent {
        val pose = Pose(translation = Vector3(0f, 0f, z))
        return SpatialMoveEvent(type, pose, pose, scale, scale, IntVolumeSize(640, 930, 0))
    }
}
