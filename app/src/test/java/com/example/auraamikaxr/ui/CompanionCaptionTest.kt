package com.example.auraamikaxr.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import com.example.auraamikaxr.dialog.DialogReply
import com.example.auraamikaxr.dialog.DialogTurn
import com.example.auraamikaxr.dialog.TurnProgress
import com.example.auraamikaxr.network.ReplyLayer
import com.example.auraamikaxr.ui.theme.ReplyCardColors
import com.example.auraamikaxr.ui.theme.replyCardColors
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CompanionCaptionTest {
    @Test
    fun singleLayerRepliesUseTheirMatchingDashboardPalette() = runTest {
        val palette = darkColorScheme(
            surfaceContainer = Color(0xFF202938), outlineVariant = Color(0xFF415168),
            secondaryContainer = Color(0xFF302740), secondary = Color(0xFFCFBEFA),
        )
        val surfaceColors = ReplyCardColors(palette.surfaceContainer, palette.outlineVariant, palette.onSurface)
        val deepColors = ReplyCardColors(palette.secondaryContainer, palette.secondary.copy(alpha = 0.42f), palette.onSecondaryContainer)
        val caption = CompanionCaption(backgroundScope)
        val surface = turn(1, "表層のみ")
        caption.update(listOf(surface), voiceOutput = true, playbackBusy = false, partial = "")
        assertEquals(CompanionCaptionEntry("表層のみ", ReplyLayer.Surface), caption.state.value.entries.single())
        assertEquals(surfaceColors, palette.replyCardColors(caption.state.value.entries.single().layer))

        val deep = turn(2, "", "深層のみ")
        caption.update(listOf(surface, deep), voiceOutput = true, playbackBusy = false, partial = "")
        assertEquals(CompanionCaptionEntry("深層のみ", ReplyLayer.Deep), caption.state.value.entries.single())
        assertEquals(deepColors, palette.replyCardColors(caption.state.value.entries.single().layer))
    }

    @Test
    fun stripsTagsFromBothLayersAndDeduplicatesIdenticalParagraphs() {
        val first = turn(1, "【Laugh】おかえり。【笑顔】", "【Nod】一緒に行こう。")
        val surface = CompanionCaptionEntry("おかえり。", ReplyLayer.Surface)
        val deep = CompanionCaptionEntry("一緒に行こう。", ReplyLayer.Deep)
        assertEquals(listOf(surface, deep), CompanionReply.from(first)?.entries)
        assertEquals(listOf(surface), CompanionReply.from(first.copy(deep = DialogReply("【Joy】おかえり。")))?.entries)
        assertEquals("【Laugh】おかえり。【笑顔】", first.surface.text)
        assertEquals(null, CompanionReply.from(turn(1, "【Laugh】", "【Nod】")))
        assertEquals(listOf(CompanionCaptionEntry("こんにちは", ReplyLayer.Surface)), CompanionReply.from(turn(2, "こんにちは【Lau"))?.entries)
    }

    @Test
    fun preservesLongFullTextAndAppendsDeepWithoutJumpingIntoANewWindow() = runTest {
        val caption = CompanionCaption(backgroundScope)
        val surface = (1..9).joinToString("\n") { "第一部の行 $it" }
        val first = turn(1, surface).copy(progress = TurnProgress.Streaming)
        caption.update(listOf(first), voiceOutput = false, playbackBusy = false, partial = "")
        val original = caption.state.value
        assertEquals(listOf(CompanionCaptionEntry(surface, ReplyLayer.Surface)), original.entries)
        advanceTimeBy(12_000)
        runCurrent()
        assertTrue(caption.state.value.visible)

        val deep = (1..8).joinToString("\n") { "続きの行 $it" }
        val done = first.copy(deep = DialogReply("【Nod】$deep", final = true), progress = TurnProgress.Complete)
        caption.update(listOf(done), voiceOutput = false, playbackBusy = false, partial = "")
        assertEquals(
            listOf(CompanionCaptionEntry(surface, ReplyLayer.Surface), CompanionCaptionEntry(deep, ReplyLayer.Deep)),
            caption.state.value.entries,
        )
        assertEquals(original.window, caption.state.value.window)
        assertNotEquals(original.revision, caption.state.value.revision)
        caption.updateReadingPosition(original.revision, true)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(caption.state.value.visible)
        caption.updateReadingPosition(caption.state.value.revision, true)
        advanceTimeBy(3_999)
        runCurrent()
        assertTrue(caption.state.value.visible)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(caption.state.value.fadingOut)
        advanceTimeBy(200)
        runCurrent()
        assertTrue(caption.state.value.entries.isEmpty())
    }

    @Test
    fun waitsForTextGenerationReadingAndPlaybackIncludingUserScrollingAwayFromEnd() = runTest {
        val caption = CompanionCaption(backgroundScope)
        val composing = turn(1, "応答").copy(progress = TurnProgress.Streaming)
        caption.update(listOf(composing), voiceOutput = true, playbackBusy = false, partial = "")
        val revision = caption.state.value.revision
        caption.updateReadingPosition(revision, true)
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(caption.state.value.visible)
        val done = composing.copy(progress = TurnProgress.Complete)
        caption.update(listOf(done), voiceOutput = true, playbackBusy = true, partial = "")
        advanceTimeBy(12_000)
        runCurrent()
        assertTrue(caption.state.value.visible)
        caption.update(listOf(done), voiceOutput = true, playbackBusy = false, partial = "")
        advanceTimeBy(3_000)
        caption.updateReadingPosition(revision, false)
        advanceTimeBy(12_000)
        runCurrent()
        assertTrue(caption.state.value.visible)
        caption.updateReadingPosition(revision, true)
        advanceTimeBy(3_499)
        runCurrent()
        assertTrue(caption.state.value.visible)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(caption.state.value.fadingOut)
    }

    @Test
    fun joinsConsecutiveRepliesDuringFadeAndClearsWhenTheNewUserTurnStartsReplying() = runTest {
        val caption = CompanionCaption(backgroundScope)
        val first = turn(1, "一件目")
        caption.update(listOf(first), voiceOutput = true, playbackBusy = false, partial = "")
        caption.updateReadingPosition(caption.state.value.revision, true)
        advanceTimeBy(3_600)
        runCurrent()
        assertTrue(caption.state.value.fadingOut)
        val proactive = turn(2, "二件目").copy(userText = null, proactive = true)
        caption.update(listOf(first, proactive), voiceOutput = true, playbackBusy = false, partial = "")
        assertEquals(listOf("一件目", "二件目"), caption.state.value.entries.map(CompanionCaptionEntry::text))
        assertFalse(caption.state.value.fadingOut)
        val oldWindow = caption.state.value.window

        val committed = turn(3, "").copy(progress = TurnProgress.Streaming)
        caption.update(listOf(first, proactive, committed), voiceOutput = true, playbackBusy = false, partial = "")
        assertEquals(listOf("一件目", "二件目"), caption.state.value.entries.map(CompanionCaptionEntry::text))
        val reply = committed.copy(surface = DialogReply("次の応答"))
        caption.update(listOf(first, proactive, reply), voiceOutput = true, playbackBusy = false, partial = "")
        assertEquals(listOf(CompanionCaptionEntry("次の応答", ReplyLayer.Surface)), caption.state.value.entries)
        assertNotEquals(oldWindow, caption.state.value.window)
    }

    @Test
    fun clearedRepliesDoNotReappearOnUnrelatedPlaybackOrPartialChanges() = runTest {
        val caption = CompanionCaption(backgroundScope)
        val done = turn(1, "応答")
        caption.update(listOf(done), voiceOutput = true, playbackBusy = false, partial = "")
        caption.updateReadingPosition(caption.state.value.revision, true)
        advanceTimeBy(3_700)
        runCurrent()
        assertTrue(caption.state.value.entries.isEmpty())
        caption.update(listOf(done), voiceOutput = true, playbackBusy = true, partial = "仮認識")
        assertTrue(caption.state.value.entries.isEmpty())
        assertTrue(caption.state.value.visible)
        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(caption.state.value.visible)
        val next = turn(2, "次の応答").copy(userText = null, proactive = true)
        caption.update(listOf(done, next), voiceOutput = false, playbackBusy = false, partial = "")
        assertEquals(listOf(CompanionCaptionEntry("次の応答", ReplyLayer.Surface)), caption.state.value.entries)
    }

    private fun turn(key: Long, surface: String, deep: String = "") = DialogTurn(
        key, connectionId = 1, turnId = "turn-$key", userText = "発話",
        progress = TurnProgress.Complete, surface = DialogReply(surface), deep = DialogReply(deep),
    )
}
