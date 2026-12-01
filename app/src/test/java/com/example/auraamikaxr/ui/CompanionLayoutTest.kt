package com.example.auraamikaxr.ui

import com.example.auraamikaxr.avatar.StageResource
import com.example.auraamikaxr.network.ServerEndpoint
import kotlin.math.PI
import kotlin.math.atan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionLayoutTest {
    @Test
    fun avatarLoadsOnlyWithASavedOriginAndAnActiveVisibleStage() {
        val configured = ServerEndpoint.parse("https://amika.example:8443", false)
        for (mode in WorkspaceMode.entries) {
            val screen = WorkspacePresentation(true, true, WorkspacePage.Chat, mode)
            assertNull(screen.activeAvatarEndpoint(null, resumed = true, lanAllowed = true))
            assertSame(configured, screen.activeAvatarEndpoint(configured, resumed = true, lanAllowed = true))
            assertNull(screen.activeAvatarEndpoint(configured, resumed = false, lanAllowed = true))
            assertNull(screen.activeAvatarEndpoint(configured, resumed = true, lanAllowed = false))
            assertNull(screen.copy(page = WorkspacePage.Probe).activeAvatarEndpoint(configured, true, true))
            assertNull(screen.copy(spatial = false).activeAvatarEndpoint(configured, true, true))
        }
    }

    @Test
    fun defaultLayoutMatchesTheCornerDesignAndPillExpandsDownward() {
        val layout = CompanionLayout(CompanionPreferences())
        assertPanel(HudPanel(400f, 530f, -659.3f, 33.0f), layout.avatar)
        assertPanel(HudPanel(620f, 250f, -121.3f, -155.9f), layout.caption)
        assertPanel(HudPanel(260f, 56f, 0f, 555.6f), layout.compactPill)
        assertPanel(HudPanel(560f, 106f, 0f, 530.6f), layout.expandedPill)
        assertEquals(layout.compactPill.top, layout.expandedPill.top, 0.01f)
        assertEquals(36f, layout.expandedPill.height - layout.controlsHeight, 0.01f)
        assertTrue(layout.eyeY(layout.caption.top) < 0)
        assertTrue(layout.caption.left > layout.avatar.right)
        checkBounds(layout, HudShift())
    }

    @Test
    fun outerAndInsetPresetsKeepAmikaLargeAndLimitThePillToTheCalibratedHeight() {
        val outer = CompanionLayout(CompanionPreferences(edgePlacement = CompanionEdgePlacement.OUTER))
        assertPanel(HudPanel(400f, 530f, -728.0f, -25.6f), outer.avatar)
        assertEquals(12.8, angle(outer.eyeY(outer.compactPill.top), outer.depthDp), 0.001)
        assertEquals(11.6, angle(outer.eyeY(outer.expandedPill.top), outer.depthDp), 0.001)

        val savedInset = CompanionEdgePlacement.restore(null, legacyInset = true)
        val inset = CompanionLayout(CompanionPreferences(edgePlacement = savedInset))
        assertPanel(HudPanel(400f, 530f, -592.7f, 90.6f), inset.avatar)
        assertEquals(10.9, angle(inset.eyeY(inset.compactPill.top), inset.depthDp), 0.001)
        checkBounds(inset, HudShift())
    }

    @Test
    fun sizePreferenceRoundTripsAndLargeInsetReservesTheCentralGap() {
        assertEquals(CompanionAvatarSize.MEDIUM, CompanionAvatarSize.restore(null))
        assertEquals(CompanionAvatarSize.MEDIUM, CompanionAvatarSize.restore("retired"))
        for ((size, dimensions) in CompanionAvatarSize.entries.zip(listOf(320 to 426, 400 to 530, 460 to 610))) {
            val restored = CompanionAvatarSize.restore(size.preferenceValue)
            assertEquals(size, restored)
            val layout = CompanionLayout(CompanionPreferences(edgePlacement = CompanionEdgePlacement.INSET, avatarSize = restored))
            assertEquals(dimensions.first.toFloat(), layout.avatar.width, 0.001f)
            assertEquals(dimensions.second.toFloat(), layout.avatar.height, 0.001f)
            checkBounds(layout, HudShift())
        }
    }

    @Test
    fun shortCaptionsStayCompactAndLongOnesExtendDownBeforeEnteringTheCenter() {
        val layout = CompanionLayout(CompanionPreferences())
        val short = layout.captionAtHeight(54f, HudShift())
        val full = layout.captionAtHeight(999f, HudShift())
        assertEquals(54f, short.height, 0.001f)
        assertEquals(-15.0, angle(layout.eyeY(short.bottom), layout.depthDp), 0.001)
        assertEquals(250f, full.height, 0.001f)
        assertEquals(-8.6, angle(layout.eyeY(full.top), layout.depthDp), 0.001)
        assertTrue(full.bottom < short.bottom)
        assertEquals(layout.caption, full)
    }

    @Test
    fun allDistancesAndEdgePresetsKeepCentralVisionOpenEvenWhenDragging() {
        for (distance in CompanionDistance.entries) {
            for (placement in CompanionEdgePlacement.entries) for (size in CompanionAvatarSize.entries) {
                val settings = CompanionPreferences(edgePlacement = placement, distance = distance, avatarSize = size)
                val left = CompanionLayout(settings)
                val right = CompanionLayout(settings.copy(onRight = true))
                assertEquals(left.avatar.x, -right.avatar.x, 0.01f)
                assertEquals(left.caption.x, -right.caption.x, 0.01f)
                val lowDensity = CompanionLayout(settings, 950f)
                val denseDisplay = CompanionLayout(settings, 2450f)
                for (layout in listOf(left, right, lowDensity, denseDisplay)) {
                    checkBounds(layout, HudShift())
                    val resting = layout.clamp(HudShift())
                    assertEquals(0f, resting.x, 0.001f)
                    assertEquals(0f, resting.y, 0.001f)
                    for (shift in listOf(HudShift(-10_000f, 10_000f), HudShift(10_000f, -10_000f))) {
                        val clamped = layout.clamp(shift)
                        checkBounds(layout, clamped)
                        assertEquals(
                            layout.caption.x - layout.avatar.x,
                            layout.caption.shifted(clamped).x - layout.avatar.shifted(clamped).x, 0.001f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun distanceScalesBothPanelSizeAndOffsetsInEyeSpace() {
        for (placement in CompanionEdgePlacement.entries) {
            val preferences = CompanionPreferences(edgePlacement = placement)
            val reference = CompanionLayout(preferences)
            val referencePanels = listOf(reference.avatar, reference.caption, reference.compactPill, reference.expandedPill)
            for (distance in listOf(CompanionDistance.NEAR, CompanionDistance.FAR)) {
                val eye = CompanionLayout(preferences.copy(distance = distance))
                val scaledPanels = listOf(eye.avatar, eye.caption, eye.compactPill, eye.expandedPill)
                for ((before, after) in referencePanels.zip(scaledPanels)) {
                    assertEquals(angle(before.left, reference.depthDp), angle(after.left, eye.depthDp), 0.001)
                    assertEquals(angle(before.right, reference.depthDp), angle(after.right, eye.depthDp), 0.001)
                    assertEquals(angle(reference.eyeY(before.bottom), reference.depthDp), angle(eye.eyeY(after.bottom), eye.depthDp), 0.001)
                    assertEquals(angle(reference.eyeY(before.top), reference.depthDp), angle(eye.eyeY(after.top), eye.depthDp), 0.001)
                }
            }
        }
    }

    @Test
    fun denseAuraDisplayKeepsDesignSizesAndProjectsTheOuterEdges() {
        val reference = CompanionLayout(CompanionPreferences())
        val aura = CompanionLayout(CompanionPreferences(), 2450f)
        assertEquals(400f, aura.avatar.width, 0.01f)
        assertEquals(530f, aura.avatar.height, 0.01f)
        assertEquals(620f, aura.caption.width, 0.01f)
        assertEquals(56f, aura.compactPill.height, 0.01f)
        assertEquals(angle(reference.avatar.left, reference.depthDp), angle(aura.avatar.left, aura.depthDp), 0.001)
        assertEquals(angle(reference.eyeY(reference.avatar.bottom), reference.depthDp),
            angle(aura.eyeY(aura.avatar.bottom), aura.depthDp), 0.001)
        assertEquals(angle(reference.eyeY(reference.compactPill.top), reference.depthDp),
            angle(aura.eyeY(aura.compactPill.top), aura.depthDp), 0.001)
        checkBounds(aura, HudShift())
    }

    @Test
    fun edgePreferenceRoundTripsAndPreservesLegacyInset() {
        assertEquals(CompanionEdgePlacement.STANDARD, CompanionEdgePlacement.restore(null, legacyInset = false))
        assertEquals(CompanionEdgePlacement.INSET, CompanionEdgePlacement.restore(null, legacyInset = true))
        for (placement in CompanionEdgePlacement.entries) {
            assertEquals(placement, CompanionEdgePlacement.restore(placement.preferenceValue, legacyInset = true))
        }
    }

    @Test
    fun savedDistanceRoundTripsAndOnlyTheHudMovesTowardTheViewer() {
        val hud = WorkspacePresentation(true, true, WorkspacePage.Chat, WorkspaceMode.COMPANION_HUD)
        val dashboard = hud.copy(mode = WorkspaceMode.DASHBOARD)
        assertEquals(CompanionDistance.STANDARD, CompanionDistance.restore(null))
        assertEquals(CompanionDistance.STANDARD, CompanionDistance.restore("unknown"))
        for (distance in CompanionDistance.entries) {
            val restored = CompanionDistance.restore(distance.preferenceValue)
            assertEquals(distance, restored)
            assertEquals(distance.meters, hud.forwardDistanceMeters(restored), 0.001f)
            assertEquals(1.25f - distance.meters,
                WorkspacePanelLayout.childDepthOffsetMeters(hud.forwardDistanceMeters(restored)), 0.001f)
            assertEquals(1.25f, dashboard.forwardDistanceMeters(restored), 0.001f)
            assertEquals(0f, WorkspacePanelLayout.childDepthOffsetMeters(dashboard.forwardDistanceMeters(restored)), 0.001f)
            assertEquals(1.25f, hud.copy(spatial = false).forwardDistanceMeters(restored), 0.001f)
        }
    }

    @Test
    fun stageResourceIsReusedAcrossModeAndHostChangesAndHomeRetainsDashboard() {
        assertEquals(WorkspaceMode.COMPANION_HUD, WorkspaceMode.restore(null))
        assertEquals(WorkspaceMode.DASHBOARD, WorkspaceMode.restore("DASHBOARD"))
        var presentation = WorkspacePresentation(true, true, WorkspacePage.Chat, WorkspaceMode.COMPANION_HUD)
        val slot = StageResource<Unit, Any>()
        var created = 0
        slot.open { created++; Any() }
        assertTrue(presentation.companionVisible)
        val original = slot.mount(Unit)
        repeat(3) {
            for (mode in WorkspaceMode.entries) {
                presentation = presentation.copy(mode = mode)
                assertTrue(presentation.avatarVisible)
                assertEquals(mode == WorkspaceMode.COMPANION_HUD, presentation.companionVisible)
                assertSame(original, slot.mount(Unit))
            }
        }
        assertEquals(1, created)
        assertFalse(presentation.copy(page = WorkspacePage.Probe).avatarVisible)
        assertFalse(presentation.copy(spatial = false).avatarVisible)
        assertFalse(presentation.copy(spatial = false).companionVisible)
        assertSame(original, slot.close())
    }

    @Test
    fun hoverAndTapExpandWhileAttentionOnlyRaisesOpacity() {
        assertEquals(HudPillPresentation(false, 0.60f, 0.92f), HudPillPresentation.resolve(false, false, false))
        assertEquals(HudPillPresentation(true, 0.94f, 1f), HudPillPresentation.resolve(true, false, false))
        assertEquals(HudPillPresentation(true, 0.94f, 1f), HudPillPresentation.resolve(false, true, false))
        assertEquals(HudPillPresentation(false, 0.88f, 0.95f), HudPillPresentation.resolve(false, false, true))
    }

    private fun assertPanel(expected: HudPanel, actual: HudPanel) {
        assertEquals(expected.width, actual.width, 0.001f)
        assertEquals(expected.height, actual.height, 0.001f)
        assertEquals(expected.x, actual.x, 0.08f)
        assertEquals(expected.y, actual.y, 0.08f)
    }

    private fun checkBounds(layout: CompanionLayout, shift: HudShift) {
        for (panel in listOf(layout.avatar, layout.caption, layout.compactPill, layout.expandedPill)) {
            val actual = panel.shifted(shift)
            assertTrue(angle(actual.left, layout.depthDp) >= -31.7 && angle(actual.right, layout.depthDp) <= 31.7)
            assertTrue(angle(layout.eyeY(actual.bottom), layout.depthDp) >= -18.2)
            assertTrue(angle(layout.eyeY(actual.top), layout.depthDp) <= 18.2)
        }
        val avatar = layout.avatar.shifted(shift)
        assertTrue(angle(avatar.right, layout.depthDp) < -12.5 || angle(avatar.left, layout.depthDp) > 12.5)
        val caption = layout.caption.shifted(shift)
        assertTrue(caption.left > avatar.right || caption.right < avatar.left)
        assertTrue(angle(layout.eyeY(layout.caption.shifted(shift).top), layout.depthDp) < -8.5)
        assertTrue(angle(layout.eyeY(layout.compactPill.shifted(shift).bottom), layout.depthDp) > 9.0)
        assertTrue(angle(layout.eyeY(layout.expandedPill.shifted(shift).top), layout.depthDp) <= 11.601)
        assertTrue(layout.expandedPill.top <= layout.compactPill.top + 0.001f)
    }

    private fun angle(dp: Float, depth: Float): Double = atan(dp.toDouble() / depth) * 180 / PI
}
