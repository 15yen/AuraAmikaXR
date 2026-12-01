package com.example.auraamikaxr.avatar

import com.example.auraamikaxr.audio.ClipId
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarControllerTest {
    private val avatar = AvatarController(DiagnosticLogger(sink = NoOpDiagnosticLogSink))

    @Test
    fun listensThenUsesActualSurfaceAndDeepPlaybackWithThinkingInBetween() {
        assertEquals(AvatarFrame(), avatar.state.value)
        avatar.microphone(true)
        assertEquals(AvatarPhase.Listening, avatar.state.value.phase)
        avatar.recognition(true)
        avatar.begin("turn")
        avatar.surfaceDone("turn", "say+think", "casual_neutral", false)
        assertEquals(AvatarFrame(AvatarPhase.Surface, "casual_neutral"), avatar.state.value)
        val first = ClipId("turn-0", 0)
        val last = ClipId("turn-1", 1)
        val deep = ClipId("turn-2", 2)
        avatar.queued(first, "surface", "polite_smile", surfaceLast = false)
        avatar.queued(last, "surface", "casual_happy", surfaceLast = true)
        avatar.started(first)
        assertEquals(AvatarFrame(AvatarPhase.Surface, "polite_smile", speaking = true), avatar.state.value)
        avatar.retired(first)
        assertEquals(AvatarPhase.Surface, avatar.state.value.phase)
        avatar.started(last)
        avatar.retired(last)
        assertEquals(AvatarPhase.Thinking, avatar.state.value.phase)
        avatar.deepDone("turn", "casual_surprise", willSpeak = true)
        avatar.end("turn")
        assertEquals(AvatarPhase.Thinking, avatar.state.value.phase)
        avatar.queued(deep, "deep", "casual_surprise", surfaceLast = false)
        avatar.started(deep)
        assertEquals(AvatarFrame(AvatarPhase.Deep, "casual_surprise", speaking = true), avatar.state.value)
        avatar.retired(deep)
        assertEquals(AvatarPhase.Listening, avatar.state.value.phase)
        avatar.microphone(false)
        assertEquals(AvatarFrame(), avatar.state.value)
    }

    @Test
    fun handlesVoiceDisabledSurfaceDoneAndIgnoresPreviousTurnCues() {
        avatar.begin("old")
        avatar.begin("new")
        avatar.surfaceDone("old", "think", "casual_happy", true)
        val stale = ClipId("old-5", 5)
        avatar.queued(stale, "deep", "whisper_happy", false)
        avatar.started(stale)
        assertEquals(AvatarFrame(), avatar.state.value)

        avatar.surfaceDone("new", "think", "serious_calm", true)
        assertEquals(AvatarPhase.Thinking, avatar.state.value.phase)
        avatar.end("new")
        assertEquals(AvatarFrame(), avatar.state.value)
    }

    @Test
    fun interruptionAndDisconnectImmediatelyCloseMouthEvenWithAnOldRmsValue() {
        avatar.begin("turn")
        val clip = ClipId("turn-0", 0)
        avatar.queued(clip, "surface", "intimate_caring", false)
        avatar.started(clip)
        assertTrue(frame(0.25f).get("mouthOpen").asFloat > 0f)
        assertTrue(frame(0.25f).get("mouthForm").asFloat > 0f)
        avatar.interrupted()
        avatar.started(clip)
        assertEquals(0f, frame(0.9f).get("mouthOpen").asFloat, 0f)
        assertEquals(0f, frame(0.9f).get("mouthForm").asFloat, 0f)
        avatar.microphone(true)
        avatar.recognition(true)
        avatar.disconnected()
        assertEquals(AvatarFrame(), avatar.state.value)
    }

    @Test
    fun waitsForLateDeepAudioButLeavesThinkingOnTimeout() {
        avatar.begin("turn")
        avatar.surfaceDone("turn", "think", null, true)
        avatar.deepDone("turn", "casual_neutral", willSpeak = true)
        avatar.end("turn")
        assertEquals(AvatarPhase.Thinking, avatar.state.value.phase)
        avatar.expireThinking()
        assertEquals(AvatarFrame(), avatar.state.value)
    }

    @Test
    fun serializesOnlyRenderingFieldsAndRejectsUnsafeEmotionValues() {
        avatar.begin("privateTurn")
        avatar.surfaceDone("privateTurn", "say", "arbitrary text", false)
        assertEquals(AvatarFrame(), avatar.state.value)
        val clip = ClipId("privateTurn-0", 0)
        avatar.queued(clip, "surface", "casual_happy", false)
        avatar.started(clip)
        val payload = frame(Float.POSITIVE_INFINITY)
        assertEquals(setOf("phase", "emotion", "mouthOpen", "mouthForm"), payload.keySet())
        assertEquals("surface", payload.get("phase").asString)
        assertEquals("casual_happy", payload.get("emotion").asString)
        assertEquals(0f, payload.get("mouthOpen").asFloat, 0f)
        assertEquals(1f, frame(4f).get("mouthOpen").asFloat, 0f)
        assertFalse(payload.toString().contains("privateTurn"))
    }

    private fun frame(rms: Float) = JsonParser.parseString(avatar.state.value.bridgeJson(rms)).asJsonObject
}
