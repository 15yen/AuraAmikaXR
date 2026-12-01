package com.example.auraamikaxr.audio

import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import com.example.auraamikaxr.network.ServerEndpoint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioEchoGateTest {
    @Test
    fun keepsRecordingAndSendsSilenceUntilFourHundredMsAfterPlayback() = runTest {
        val fixture = Fixture(this)
        fixture.sample(this, muted = false)
        fixture.enqueue(0)
        assertTrue(fixture.audio.micGate.value.closed)
        runCurrent()
        fixture.sample(this, muted = true)

        advanceTimeBy(50)
        runCurrent()
        assertFalse(fixture.audio.playback.value.busy)
        advanceTimeBy(399)
        runCurrent()
        fixture.sample(this, muted = true)
        advanceTimeBy(1)
        runCurrent()
        fixture.sample(this, muted = false)
        assertEquals(1, fixture.mic.starts)
        assertEquals(MicPhase.Recording, fixture.audio.mic.value.phase)
        assertEquals(listOf("duration_ms=400"), fixture.tails)
    }

    @Test
    fun queuedChunksKeepGateClosedThroughPauseAndNewAudioCancelsOldTail() = runTest {
        val fixture = Fixture(this)
        fixture.enqueue(0, pauseMs = 600)
        fixture.enqueue(1)
        runCurrent()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(null, fixture.audio.playback.value.playing)
        fixture.sample(this, muted = true)
        assertTrue(fixture.tails.isEmpty())
        advanceTimeBy(200)
        runCurrent()
        assertFalse(fixture.audio.playback.value.busy)
        advanceTimeBy(399)
        fixture.enqueue(2)
        advanceTimeBy(1)
        runCurrent()
        fixture.sample(this, muted = true)
        advanceTimeBy(449)
        runCurrent()
        fixture.sample(this, muted = false)
        assertEquals(2, fixture.logger.entries.value.count { it.event == "AUDIO_ECHO_GATE_CHANGED" })
    }

    @Test
    fun manualStopReopensAfterOneHundredFiftyMsAndDropsTheQueue() = runTest {
        val fixture = Fixture(this, route = AudioRoute.MediaCapture)
        fixture.enqueue(0)
        fixture.enqueue(1)
        runCurrent()
        fixture.audio.interruptPlayback("manual")
        assertFalse(fixture.audio.playback.value.busy)
        assertEquals(1, fixture.player.stops)
        advanceTimeBy(149)
        runCurrent()
        fixture.sample(this, muted = true)
        advanceTimeBy(1)
        runCurrent()
        fixture.sample(this, muted = false)
        assertEquals(listOf(TtsAck.Playing to ClipId("turn-0", 0)), fixture.acks)
        assertEquals(listOf("duration_ms=150"), fixture.tails)
    }

    @Test
    fun switchesCapturePlaybackAndFocusTogetherAfterAudioIsIdle() = runTest {
        val fixture = Fixture(this)
        val communication = AudioRoute.Communication
        val media = AudioRoute.MediaCapture
        fixture.enqueue(0)
        runCurrent()
        fixture.audio.selectAudioRoute(media)
        fixture.enqueue(1)
        fixture.sample(this, muted = true)
        fixture.audio.finishMic()
        assertTrue(fixture.mic.input.trySend(ByteArray(Pcm16Framer.FRAME_BYTES)).isSuccess)
        runCurrent()
        assertEquals(1, fixture.micCommits)
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        assertEquals(0, fixture.focus.releases)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(listOf(communication, communication), fixture.player.routes)
        assertEquals(listOf(communication), fixture.focus.routes)
        assertEquals(1, fixture.focus.releases)

        fixture.startMic()
        fixture.enqueue(2)
        runCurrent()
        assertEquals(listOf(communication, media), fixture.focus.routes)
        assertEquals(listOf(communication, media), fixture.mic.routes)
        assertEquals(listOf(communication, communication, media), fixture.player.routes)
        assertTrue(fixture.logger.entries.value.any {
            it.event == "AUDIO_MIC_STARTED" && "mode=media_capture, source=VOICE_RECOGNITION" in it.details
        })
        assertTrue(fixture.logger.entries.value.any {
            it.event == "TTS_PLAYING" && "mode=media_capture, usage=${media.usage}" in it.details
        })
        fixture.sample(this, muted = true)
        advanceTimeBy(449)
        runCurrent()
        fixture.sample(this, muted = true)
        advanceTimeBy(1)
        runCurrent()
        fixture.sample(this, muted = false)
    }

    @Test
    fun turningGateOffRestoresFullDuplexAndSessionResetCancelsAnyTail() = runTest {
        val fixture = Fixture(this, enabled = false)
        fixture.enqueue(0)
        runCurrent()
        fixture.sample(this, muted = false)
        fixture.audio.setEchoGateEnabled(true)
        fixture.sample(this, muted = true)
        fixture.audio.setEchoGateEnabled(false)
        fixture.sample(this, muted = false)
        assertTrue(fixture.audio.playback.value.busy)
        fixture.audio.setEchoGateEnabled(true)
        advanceTimeBy(50)
        runCurrent()
        assertTrue(fixture.audio.micGate.value.closed)
        fixture.audio.stopAll("activity_pause")
        runCurrent()
        assertFalse(fixture.audio.micGate.value.closed)
        assertTrue(fixture.audio.micGate.value.enabled)
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        advanceTimeBy(400)
        runCurrent()
        assertEquals(1, fixture.mic.starts)
        assertFalse(fixture.audio.micGate.value.closed)
    }

    private class Fixture(scope: TestScope, enabled: Boolean = true, route: AudioRoute = AudioRoute.Communication) {
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink)
        val mic = TestMic()
        val player = TestPlayer()
        val focus = TestFocus()
        val acks = mutableListOf<Pair<TtsAck, ClipId>>()
        var micCommits = 0
            private set
        private val sent = mutableListOf<ByteArray>()
        val tails: List<String> get() = logger.entries.value.filter { it.event == "AUDIO_ECHO_GATE_TAIL" }.map { it.details }
        val audio = AudioSessionController(
            scope.backgroundScope, StandardTestDispatcher(scope.testScheduler), logger, mic, player,
            TtsLoader { _, _ -> WavPcm(48_000, 1, shortArrayOf(0)) },
            focus,
            echoGateEnabled = enabled,
            initialAudioRoute = route,
        )

        init {
            audio.updatePermission(true)
            startMic()
            scope.runCurrent()
        }

        fun startMic() = audio.startMic(sendPcm = { sent.add(it.copyOf()) }, sendStop = { micCommits++; true })

        fun enqueue(idx: Int, pauseMs: Long = 0) {
            val clip = TtsClip(ClipId("turn-$idx", idx), ClipPayload.Encoded("test", "wav"), pauseMs)
            audio.enqueue(endpoint, clip) { ack, id -> acks.add(ack to id) }
        }

        fun sample(scope: TestScope, muted: Boolean) {
            val frame = ByteArray(Pcm16Framer.FRAME_BYTES) { 0x38 }
            val before = sent.size
            assertTrue(mic.input.trySend(frame).isSuccess)
            scope.runCurrent()
            assertEquals(before + 1, sent.size)
            assertArrayEquals(if (muted) ByteArray(Pcm16Framer.FRAME_BYTES) else frame, sent.last())
            assertEquals(muted, audio.micGate.value.closed)
            assertEquals(muted, audio.micLevel.value == 0f)
        }
    }

    private class TestMic : MicSource {
        val input = Channel<ByteArray>(Channel.UNLIMITED)
        val routes = mutableListOf<AudioRoute>()
        val starts get() = routes.size

        override suspend fun record(
            route: AudioRoute,
            keepRecording: () -> Boolean,
            opened: suspend (MicInfo) -> Unit,
            frame: suspend (ByteArray) -> Unit,
        ) {
            routes += route
            opened(MicInfo(16_000, EchoCancellation.Unavailable, route.micInputs.first().name))
            for (pcm in input) {
                if (!keepRecording()) return
                frame(pcm)
            }
        }
    }

    private class TestPlayer : PcmPlayer {
        var stops = 0
        val routes = mutableListOf<AudioRoute>()

        override suspend fun play(route: AudioRoute, pcm: WavPcm, onStarted: (Int) -> Unit, onRms: (Float) -> Unit) {
            routes += route
            onStarted(route.usage)
            delay(50)
        }

        override fun stop() { stops++ }
    }

    private class TestFocus : AudioSessionFocus {
        val routes = mutableListOf<AudioRoute>()
        var releases = 0

        override fun acquire(route: AudioRoute, onLost: () -> Unit): Boolean = routes.add(route)
        override fun release() { releases++ }
    }

    private companion object {
        val endpoint = ServerEndpoint.parse("http://10.0.0.1:8080", allowLanHttp = true)
    }
}
