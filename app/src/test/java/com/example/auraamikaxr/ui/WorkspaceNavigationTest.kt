package com.example.auraamikaxr.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceNavigationTest {
    @Test
    fun fullSpaceVisionPaneAppearsOnlyInChatAndKeepsPreferenceAcrossSettings() {
        val start = WorkspaceNavigation()
        assertTrue(start.showsVisionPane(true))
        assertEquals(WorkspacePage.Chat, start.operationsPage(true))
        val hidden = start.toggleVision()
        assertFalse(hidden.showsVisionPane(true))
        assertEquals(WorkspacePage.Chat, hidden.operationsPage(true))
        val settings = start.copy(page = WorkspacePage.Settings)
        assertFalse(settings.showsVisionPane(true))
        assertFalse(settings.canCapture(true))
        assertEquals(settings, settings.toggleVision())
        assertTrue(settings.copy(page = WorkspacePage.Chat).showsVisionPane(true))
        assertFalse(hidden.copy(page = WorkspacePage.Settings).copy(page = WorkspacePage.Chat).showsVisionPane(true))
    }

    @Test
    fun homeVisionIsASeparateDestinationAndKeepsChatInFullSpace() {
        val state = WorkspaceNavigation(WorkspacePage.Vision, visionVisible = false)
        assertEquals(WorkspacePage.Vision, state.operationsPage(false))
        assertTrue(state.canCapture(false))
        assertEquals(WorkspacePage.Chat, state.operationsPage(true))
        assertTrue(state.showsVisionPane(true))
        assertFalse(state.toggleVision().showsVisionPane(true))
        assertEquals(WorkspaceNavigation(WorkspacePage.Chat, visionVisible = true), state.enterFullSpace())
    }

    @Test
    fun probeKeepsVisionUnavailableAndRestoresPanelPreferenceWhenClosed() {
        val state = WorkspaceNavigation(WorkspacePage.Probe)
        assertTrue(state.probeActive)
        assertFalse(state.canCapture(true))
        assertFalse(state.canCapture(false))
        assertTrue(state.copy(page = WorkspacePage.Chat).showsVisionPane(true))
    }

    @Test
    fun visionCountdownIsBoundedAndEndsOnClose() {
        assertEquals(0L, visionRemainingMs(null, 45_000))
        assertEquals(27_499L, visionRemainingMs(60_000, 32_501))
        assertEquals(30_000L, visionRemainingMs(60_000, 29_000))
        assertEquals(0L, visionRemainingMs(60_000, 60_001))
    }
}
