package com.example.auraamikaxr.audio

import android.media.AudioAttributes

import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import com.example.auraamikaxr.network.ServerEndpoint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TtsQueueTest {
    @Test
    fun playsOneAtATimeWithExactAcksAndGapAfterCompletion() = runTest {
        val fixture = Fixture(this)
        fixture.enqueue("a", 0, pause = 125)
        fixture.enqueue("a", 1)
        runCurrent()
        assertEquals(listOf(TtsAck.Playing to ClipId("a-0", 0)), fixture.acks)
        assertEquals(0.5f, fixture.queue.rms.value, 0f)
        assertEquals(1, fixture.queue.state.value.queued)
        advanceTimeBy(50)
        runCurrent()
        assertEquals(TtsAck.Finished to ClipId("a-0", 0), fixture.acks.last())
        assertEquals(0f, fixture.queue.rms.value, 0f)
        advanceTimeBy(124)
        runCurrent()
        assertEquals(2, fixture.acks.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(TtsAck.Playing to ClipId("a-1", 1), fixture.acks.last())
        advanceTimeBy(50)
        runCurrent()
        assertEquals(TtsAck.Finished to ClipId("a-1", 1), fixture.acks.last())
        assertFalse(fixture.queue.state.value.busy)
        val starts = fixture.logger.entries.value.filter { it.event == "TTS_PLAYING" }
        assertEquals(2, starts.size)
        assertTrue(starts.all { it.details.endsWith("usage=${AudioAttributes.USAGE_MEDIA}") })
        assertEquals(2, fixture.logger.entries.value.count { it.event == "TTS_FINISHED" })
        assertTrue(fixture.logger.entries.value.filter { it.event == "TTS_FINISHED" }
            .all { "sample_rate=48000" in it.details && "format=wav" in it.details })
    }

    @Test
    fun interruptionPreventsLateCallbacksAndCompletionForOldClips() = runTest {
        val fixture = Fixture(this)
        fixture.enqueue("old", 0)
        fixture.enqueue("old", 1)
        runCurrent()
        val staleStart = fixture.player.reportStart
        val staleRms = fixture.player.reportRms
        fixture.queue.interrupt("speech_start")
        assertEquals(1, fixture.player.stops)
        assertEquals(0f, fixture.queue.rms.value, 0f)
        fixture.enqueue("new", 0)
        runCurrent()
        staleStart?.invoke(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        staleRms?.invoke(1f)
        assertEquals(0.5f, fixture.queue.rms.value, 0f)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(
            TtsAck.Playing to ClipId("old-0", 0),
            TtsAck.Playing to ClipId("new-0", 0),
            TtsAck.Finished to ClipId("new-0", 0),
        ), fixture.acks)
        assertFalse(fixture.queue.state.value.busy)
    }

    @Test
    fun missingSfxOrBadAudioRetiresOnlyTheFailedSlotAndContinues() = runTest {
        val fixture = Fixture(this)
        fixture.enqueue("a", 0, payload = ClipPayload.Sfx("secret.wav"))
        fixture.enqueue("a", 1, payload = ClipPayload.Encoded("private payload", "wav"))
        fixture.queue.serverError(ClipId("a-2", 2))
        fixture.enqueue("a", 3)
        runCurrent()
        advanceTimeBy(50)
        runCurrent()
        assertEquals(listOf(
            TtsAck.Finished to ClipId("a-0", 0), TtsAck.Finished to ClipId("a-1", 1),
            TtsAck.Playing to ClipId("a-3", 3), TtsAck.Finished to ClipId("a-3", 3),
        ), fixture.acks)
        val errors = fixture.logger.entries.value.filter { it.event == "TTS_ERROR" }.map { it.details }
        for (kind in listOf("sfx_missing", "invalid_base64", "server")) assertTrue(errors.any { "reason=$kind" in it })
        assertTrue(errors.none { "private" in it || "secret" in it })
    }

    private class Fixture(scope: TestScope) {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink)
        val player = FakePlayer()
        val acks = mutableListOf<Pair<TtsAck, ClipId>>()
        val queue = TtsQueue(scope.backgroundScope, logger, TtsLoader { _, payload ->
            if (payload is ClipPayload.Sfx) throw AudioFailure("sfx_missing")
            if (payload is ClipPayload.Encoded && payload.base64 != "test") throw AudioFailure("invalid_base64")
            WavPcm(48_000, 1, shortArrayOf(16384))
        }, player, { AudioRoute.MediaCapture }, {})

        fun enqueue(parent: String, idx: Int, pause: Long = 0, payload: ClipPayload = ClipPayload.Encoded("test", "wav")) {
            val clip = TtsClip(ClipId("$parent-$idx", idx), payload, pause)
            queue.enqueue(endpoint, clip) { ack, id -> acks.add(ack to id) }
        }
    }

    private class FakePlayer : PcmPlayer {
        var reportStart: ((Int) -> Unit)? = null
        var reportRms: ((Float) -> Unit)? = null
        var stops = 0

        override suspend fun play(route: AudioRoute, pcm: WavPcm, onStarted: (Int) -> Unit, onRms: (Float) -> Unit) {
            reportStart = onStarted
            reportRms = onRms
            onStarted(route.usage)
            onRms(0.5f)
            delay(50)
        }

        override fun stop() { stops++ }
    }

    private companion object {
        val endpoint = ServerEndpoint.parse("https://amika.example:8443", allowLanHttp = false)
    }
}
