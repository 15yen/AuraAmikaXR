package com.example.auraamikaxr.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspacePlacementTest {
    @Test
    fun toolbarShowsTheActualModeAndFollowsToggleAndAnchorReadiness() {
        fun status(requested: Boolean, anchorReady: Boolean, viewTracking: Boolean = true) =
            WorkspacePlacementStatus(requested, resolveWorkspacePlacement(requested, viewTracking, anchorReady))

        val following = status(requested = true, anchorReady = true)
        assertEquals("視界追従: ON", following.label)
        assertEquals(PanelIcon.Follow, following.icon)
        assertTrue(following.followActive)
        assertEquals("FOLLOW", following.requestLabel)

        val anchorPending = status(requested = !following.followRequested, anchorReady = false)
        assertEquals(WorkspacePlacement.ViewSnapshot, anchorPending.actual)
        assertEquals("空間固定を待機中", anchorPending.label)
        assertEquals(PanelIcon.Anchor, anchorPending.icon)
        assertEquals("WORLD_ANCHORED", anchorPending.requestLabel)
        assertFalse(anchorPending.followActive)

        val anchored = status(requested = anchorPending.followRequested, anchorReady = true)
        assertEquals("視界追従: OFF", anchored.label)
        assertEquals(PanelIcon.Anchor, anchored.icon)
        assertFalse(anchored.followActive)
        assertEquals(following, status(requested = !anchored.followRequested, anchorReady = true))
        val trackingLost = status(requested = true, anchorReady = true, viewTracking = false)
        assertEquals("視界追従: OFF", trackingLost.label)
        assertFalse(trackingLost.followActive)
    }

    @Test
    fun bothPanelsUseWorldAnchorWhenWorldModeIsSelected() {
        assertEquals(WorkspacePlacement.World, resolveWorkspacePlacement(
            followRequested = false, viewTracking = true, anchorAvailable = true,
        ))
        assertEquals(WorkspacePlacement.World, resolveWorkspacePlacement(
            followRequested = false, viewTracking = false, anchorAvailable = true,
        ))
    }

    @Test
    fun bothPanelsFollowOnlyWithAnExplicitSelectionAndViewTracking() {
        assertEquals(WorkspacePlacement.Follow, resolveWorkspacePlacement(
            followRequested = true, viewTracking = true, anchorAvailable = true,
        ))
        assertEquals(WorkspacePlacement.World, resolveWorkspacePlacement(
            followRequested = true, viewTracking = false, anchorAvailable = true,
        ))
        assertEquals(WorkspacePlacement.ActivitySpace, resolveWorkspacePlacement(
            followRequested = true, viewTracking = false, anchorAvailable = false,
        ))
        assertEquals(WorkspacePlacement.ViewSnapshot, resolveWorkspacePlacement(
            followRequested = false, viewTracking = true, anchorAvailable = false,
        ))
    }

    @Test
    fun panelPairIsCenteredWithVisionOpenAndChatStaysOnTheRightWhenVisionCloses() {
        val avatarLeft = WorkspacePanelLayout.AVATAR_CENTER_DP - WorkspacePanelLayout.AVATAR_WIDTH_DP / 2
        val avatarRight = WorkspacePanelLayout.AVATAR_CENTER_DP + WorkspacePanelLayout.AVATAR_WIDTH_DP / 2
        val openWidth = WorkspacePanelLayout.dashboardWidthDp(visionVisible = true)
        val closedWidth = WorkspacePanelLayout.dashboardWidthDp(visionVisible = false)
        val openCenter = WorkspacePanelLayout.dashboardCenterDp(openWidth)
        val closedCenter = WorkspacePanelLayout.dashboardCenterDp(closedWidth)
        assertEquals(-avatarLeft, openCenter + openWidth / 2)
        assertEquals(openCenter + openWidth / 2, closedCenter + closedWidth / 2)
        assertEquals(WorkspacePanelLayout.PANEL_GAP_DP, openCenter - openWidth / 2 - avatarRight)
        val resizedAvatarRight = WorkspacePanelLayout.AVATAR_CENTER_DP + WorkspacePanelLayout.AVATAR_MAX_WIDTH_DP / 2
        assertTrue(openCenter - openWidth / 2 > resizedAvatarRight)
        val avatarTop = WorkspacePanelLayout.AVATAR_CENTER_Y_DP + WorkspacePanelLayout.AVATAR_HEIGHT_DP / 2
        assertEquals(WorkspacePanelLayout.DASHBOARD_HEIGHT_DP / 2, avatarTop)
    }

    @Test
    fun viewFollowAndSnapshotCompensateForSdkOffsetAndRootScale() {
        for (scale in listOf(0.75f, 1f, 1.3f)) {
            val offset = WorkspacePanelLayout.viewDepthOffsetMeters(scale)
            assertEquals(-1.25f, (offset - 0.5f) * scale, 1e-4f)
        }
    }
}
