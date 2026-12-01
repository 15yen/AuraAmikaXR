package com.example.auraamikaxr.dialog

import android.media.AudioAttributes

import com.example.auraamikaxr.audio.AudioRoute
import com.example.auraamikaxr.audio.AudioSessionController
import com.example.auraamikaxr.audio.AudioSessionFocus
import com.example.auraamikaxr.audio.ClipId
import com.example.auraamikaxr.audio.ClipPayload
import com.example.auraamikaxr.audio.EchoCancellation
import com.example.auraamikaxr.audio.MicInfo
import com.example.auraamikaxr.audio.MicPhase
import com.example.auraamikaxr.audio.MicSource
import com.example.auraamikaxr.audio.PcmPlayer
import com.example.auraamikaxr.audio.TtsAck
import com.example.auraamikaxr.audio.TtsClip
import com.example.auraamikaxr.audio.TtsLoader
import com.example.auraamikaxr.audio.WavPcm

import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.diagnostics.NoOpDiagnosticLogSink
import com.example.auraamikaxr.network.DialogEvent
import com.example.auraamikaxr.network.DialogFailure
import com.example.auraamikaxr.network.DialogSocket
import com.example.auraamikaxr.network.DialogTransport
import com.example.auraamikaxr.network.DialogTransportEvent
import com.example.auraamikaxr.network.DialogWire
import com.example.auraamikaxr.network.ReplyLayer
import com.example.auraamikaxr.network.ServerEndpoint
import java.net.URI
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DialogControllerTest {
    @Test
    fun sendsOnlyAfterBrainIsReadyAndSettingsHaveBeenQueued() = runTest {
        val fixture = fixture()
        val socket = fixture.transport.latest
        assertEquals(DialogConnection.Connecting, fixture.dialog.state.value.connection)
        assertFalse(fixture.dialog.send("接続前"))
        assertFalse(fixture.dialog.reset())
        assertTrue(socket.sent.isEmpty())

        socket.receive(DialogEvent.Ready(brain = true))
        runCurrent()
        assertEquals(DialogConnection.Ready, fixture.dialog.state.value.connection)
        assertFalse(fixture.dialog.send("  "))
        assertFalse(fixture.dialog.send("あ".repeat(12_001)))
        assertTrue(fixture.dialog.reset())
        assertTrue(fixture.dialog.send("  こんにちは  "))
        assertFalse(fixture.dialog.send("受理確認中の二重送信"))
        assertEquals(listOf(DialogWire.settings(true), DialogWire.RESET, DialogWire.text("こんにちは")), socket.sent)
    }

    @Test
    fun keepsTheSendGateClosedWhenReadyReportsNoBrain() = runTest {
        val fixture = fixture()
        val socket = fixture.transport.latest
        socket.receive(DialogEvent.Ready(brain = false))
        runCurrent()

        assertEquals(listOf(DialogWire.settings(true)), socket.sent)
        assertEquals(DialogConnection.Error, fixture.dialog.state.value.connection)
        assertFalse(fixture.dialog.send("送信不可"))
        assertTrue(socket.cancelled)
    }

    @Test
    fun replacesEachStreamingLayerWithItsFinalTextAndCompletesTurn() = runTest {
        val fixture = fixture()
        val socket = fixture.transport.latest
        socket.receive(DialogEvent.Ready(true))
        runCurrent()
        assertTrue(fixture.dialog.send("質問"))
        val localKey = fixture.dialog.state.value.turns.single().key
        socket.receive(DialogEvent.Commit("t", "質問"))
        socket.receive(DialogEvent.Begin("t", proactive = false))
        socket.receive(DialogEvent.Chunk("t", ReplyLayer.Surface, "表", "temporary"))
        socket.receive(DialogEvent.Chunk("t", ReplyLayer.Surface, "層", "temporary"))
        socket.receive(DialogEvent.Chunk("t", ReplyLayer.Deep, "下書き", "neutral"))
        runCurrent()
        val draft = fixture.dialog.state.value.turns.single()
        assertEquals(localKey, draft.key)
        assertEquals("t", draft.turnId)
        assertEquals("表層", draft.surface.text)
        assertFalse(draft.surface.final)
        assertEquals("下書き", draft.deep.text)

        socket.receive(DialogEvent.Done("t", ReplyLayer.Surface, "表層の確定文", listOf("happy")))
        socket.receive(DialogEvent.Chunk("t", ReplyLayer.Surface, "遅延データ", null))
        socket.receive(DialogEvent.Done("t", ReplyLayer.Deep, "深層の確定文", listOf("calm")))
        socket.receive(DialogEvent.End("t"))
        runCurrent()
        val turn = fixture.dialog.state.value.turns.single()
        assertEquals("質問", turn.userText)
        assertEquals(DialogReply("表層の確定文", listOf("happy"), final = true), turn.surface)
        assertEquals(DialogReply("深層の確定文", listOf("calm"), final = true), turn.deep)
        assertEquals(TurnProgress.Complete, turn.progress)
    }

    @Test
    fun acceptsProactiveTurnWithoutCommitAndPreservesAiErrorAfterEnd() = runTest {
        val fixture = fixture()
        val socket = fixture.transport.latest
        socket.receive(DialogEvent.Ready(true))
        socket.receive(DialogEvent.Begin("p", proactive = true))
        socket.receive(DialogEvent.Chunk("p", ReplyLayer.Deep, "途中", null))
        socket.receive(DialogEvent.Error("p", "生成失敗", null))
        socket.receive(DialogEvent.End("p"))
        runCurrent()

        val turn = fixture.dialog.state.value.turns.single()
        assertEquals("p", turn.turnId)
        assertTrue(turn.proactive)
        assertEquals("途中", turn.deep.text)
        assertEquals("生成失敗", turn.error)
        assertEquals(TurnProgress.Failed, turn.progress)
    }

    @Test
    fun petSessionAndPolicyCloseStopAutomaticRetry() = runTest {
        val stops = listOf(
            DialogTransportEvent.Message(DialogEvent.Error(null, "Pet is open", "pet_session")),
            DialogTransportEvent.Closed(1008),
        )
        for (stop in stops) {
            val fixture = fixture()
            val socket = fixture.transport.latest
            socket.emit(stop)
            runCurrent()
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(DialogConnection.Occupied, fixture.dialog.state.value.connection)
            assertTrue(fixture.dialog.state.value.detail.orEmpty().contains("Web UI または Pet"))
            assertTrue(socket.cancelled)
            assertEquals(1, fixture.transport.sockets.size)
            assertFalse(fixture.dialog.state.value.connectionRequested)
            fixture.dialog.connect(endpoint)
            assertEquals(2, fixture.transport.sockets.size)
            fixture.dialog.disconnect()
        }
    }

    @Test
    fun disconnectKeepsUnfinishedTurnsAndReconnectSendsOnlySettings() = runTest {
        val fixture = fixture()
        val socket = fixture.transport.latest
        socket.receive(DialogEvent.Ready(true))
        runCurrent()
        assertTrue(fixture.dialog.send("最初の質問"))
        socket.receive(DialogEvent.Commit("reused", "最初の質問"))
        socket.receive(DialogEvent.Chunk("reused", ReplyLayer.Surface, "途中の応答", null))
        runCurrent()
        assertTrue(fixture.dialog.send("未受理の質問"))
        socket.emit(DialogTransportEvent.Failed(DialogFailure.Io))
        runCurrent()
        assertTrue(fixture.dialog.state.value.turns.all { it.progress == TurnProgress.Interrupted })
        assertEquals("途中の応答", fixture.dialog.state.value.turns.first().surface.text)
        assertEquals("未受理の質問", fixture.dialog.state.value.turns.last().userText)

        advanceTimeBy(2_499)
        assertEquals(1, fixture.transport.sockets.size)
        advanceTimeBy(1)
        runCurrent()
        val reconnected = fixture.transport.latest
        assertFalse(fixture.dialog.send("再接続の ready 前"))
        socket.receive(DialogEvent.End("reused"))
        reconnected.receive(DialogEvent.Ready(true))
        runCurrent()
        assertEquals(listOf(DialogWire.settings(true)), reconnected.sent)
        assertTrue(fixture.dialog.send("再接続後に手動送信"))
        reconnected.receive(DialogEvent.Commit("reused", "再接続後に手動送信"))
        reconnected.receive(DialogEvent.End("reused"))
        runCurrent()
        assertEquals(
            listOf(TurnProgress.Interrupted, TurnProgress.Interrupted, TurnProgress.Complete),
            fixture.dialog.state.value.turns.map { it.progress },
        )
    }

    @Test
    fun pausesTransportAndKeepsWebViewExclusiveUntilExplicitReconnect() = runTest {
        val fixture = fixture()
        val first = fixture.transport.latest
        fixture.dialog.pause()
        assertTrue(first.cancelled)
        advanceTimeBy(25_000)
        assertEquals(1, fixture.transport.sockets.size)
        fixture.dialog.resume()
        val resumed = fixture.transport.latest
        assertEquals(2, fixture.transport.sockets.size)

        fixture.dialog.setWebProbeActive(true)
        assertTrue(resumed.cancelled)
        fixture.dialog.connect(endpoint)
        fixture.dialog.pause()
        fixture.dialog.resume()
        assertEquals(2, fixture.transport.sockets.size)
        fixture.dialog.setWebProbeActive(false)
        assertEquals(2, fixture.transport.sockets.size)
        fixture.dialog.connect(endpoint)
        assertEquals(3, fixture.transport.sockets.size)
        fixture.dialog.disconnect()
        assertTrue(fixture.transport.latest.cancelled)
    }

    @Test
    fun logsOnlyProtocolMetadataAndMarksBrainHandoffAfterCommit() = runTest {
        val fixture = fixture()
        val socket = fixture.transport.latest
        socket.receive(DialogEvent.Ready(true, tts = true))
        runCurrent()
        assertTrue(fixture.dialog.send("質問🫧"))
        socket.receive(DialogEvent.Commit("t", "質問🫧", "text"))
        runCurrent()
        assertFalse(fixture.dialog.state.value.turns.single().brainStarted)
        socket.receive(DialogEvent.Begin("t", proactive = false))
        runCurrent()
        assertTrue(fixture.dialog.state.value.turns.single().brainStarted)
        socket.receive(DialogEvent.Done("t", ReplyLayer.Surface, "非公開の応答", listOf("happy"), "say+think"))
        socket.receive(DialogEvent.Done("t", ReplyLayer.Deep, "詳しい内容", listOf("calm")))
        socket.receive(DialogEvent.End("t"))
        runCurrent()
        fixture.dialog.setWebProbeActive(true)
        val records = fixture.logger.entries.value.associate { it.event to it.details }
        assertEquals("brain=true, voice_output=true, tts=true", records["DIALOG_READY"])
        assertEquals("turn_id=t, input=text, chars=3, voice_output=true", records["DIALOG_COMMIT"])
        assertEquals("turn_id=t, mode=say+think, tone=happy, chars=6", records["DIALOG_SURFACE_DONE"])
        assertEquals("turn_id=t, mode=say+think, tone=calm, chars=5", records["DIALOG_DEEP_DONE"])
        assertEquals("turn_id=t", records["DIALOG_END"])
        assertEquals("reason=web_probe", records["DIALOG_CLOSED"])
        assertTrue(records.values.none { it.contains("質問") || it.contains("非公開") || it.contains("詳しい") })
    }

    @Test
    fun conversationStartsOneSocketAndWaitsForReadyBeforeSendingPcm() = runTest {
        val fixture = fixture(connect = false)
        fixture.dialog.startConversation(endpoint)
        assertTrue(fixture.transport.sockets.isEmpty())

        fixture.audio.updatePermission(true)
        fixture.dialog.startConversation(endpoint)
        fixture.dialog.startConversation(endpoint)
        runCurrent()
        assertEquals(1, fixture.transport.sockets.size)
        assertTrue(fixture.dialog.state.value.conversationPending)
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        val socket = fixture.transport.latest
        assertTrue(socket.sent.isEmpty())

        socket.receive(DialogEvent.Ready(true))
        runCurrent()
        assertFalse(fixture.dialog.state.value.conversationPending)
        assertEquals(MicPhase.Recording, fixture.audio.mic.value.phase)
        assertEquals(listOf(DialogWire.settings(true), "PCM:1024"), socket.sent)
        fixture.dialog.finishConversation()
        advanceTimeBy(10)
        runCurrent()
        assertEquals(DialogWire.STOP, socket.sent.last())
        assertEquals(DialogConnection.Ready, fixture.dialog.state.value.connection)
        assertFalse(socket.cancelled)
    }

    @Test
    fun queuedConversationCanBeCancelledBeforeReady() = runTest {
        val fixture = fixture()
        fixture.audio.updatePermission(true)
        fixture.dialog.startConversation(endpoint)
        assertTrue(fixture.dialog.state.value.conversationPending)
        fixture.dialog.finishConversation()
        fixture.transport.latest.receive(DialogEvent.Ready(true))
        runCurrent()
        assertEquals(listOf(DialogWire.settings(true)), fixture.transport.latest.sent)
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        assertFalse(fixture.dialog.state.value.conversationPending)
    }

    @Test
    fun queuedConversationSurvivesBriefRetryAndExpiresWhileOffline() = runTest {
        val fixture = fixture(connect = false)
        fixture.audio.updatePermission(true)
        fixture.dialog.startConversation(endpoint)
        fixture.transport.latest.emit(DialogTransportEvent.Closed(1006))
        runCurrent()
        assertTrue(fixture.dialog.state.value.conversationPending)
        advanceTimeBy(2_500)
        runCurrent()
        fixture.transport.latest.receive(DialogEvent.Ready(true))
        runCurrent()
        assertEquals(MicPhase.Recording, fixture.audio.mic.value.phase)
        fixture.dialog.disconnect()

        fixture.dialog.startConversation(endpoint)
        advanceTimeBy(20_000)
        runCurrent()
        assertFalse(fixture.dialog.state.value.conversationPending)
        advanceTimeBy(2_500)
        runCurrent()
        fixture.transport.latest.receive(DialogEvent.Ready(true))
        runCurrent()
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        assertEquals(listOf(DialogWire.settings(true)), fixture.transport.latest.sent)
    }

    @Test
    fun pauseAndWebProbeClearPendingMicrophoneAndIgnoreOldReadyCallbacks() = runTest {
        val fixture = fixture()
        fixture.audio.updatePermission(true)
        fixture.dialog.startConversation(endpoint)
        val paused = fixture.transport.latest
        fixture.dialog.pause()
        fixture.dialog.resume()
        val resumed = fixture.transport.latest
        paused.receive(DialogEvent.Ready(true))
        resumed.receive(DialogEvent.Ready(true))
        runCurrent()
        assertFalse(fixture.dialog.state.value.conversationPending)
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)

        fixture.dialog.disconnect()
        fixture.dialog.startConversation(endpoint)
        val probed = fixture.transport.latest
        fixture.dialog.setWebProbeActive(true)
        fixture.dialog.startConversation(endpoint)
        probed.receive(DialogEvent.Ready(true))
        runCurrent()
        assertEquals(3, fixture.transport.sockets.size)
        assertTrue(probed.cancelled)
        assertFalse(fixture.dialog.state.value.conversationPending)
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
    }

    @Test
    fun permissionGatesMicAndUserStopSendsTailBeforeStopWhilePauseCancelsBoth() = runTest {
        val fixture = fixture()
        val socket = fixture.transport.latest
        socket.receive(DialogEvent.Ready(true))
        runCurrent()
        fixture.dialog.startConversation(endpoint)
        runCurrent()
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        fixture.audio.updatePermission(true)
        fixture.dialog.startConversation(endpoint)
        runCurrent()
        assertEquals(MicPhase.Recording, fixture.audio.mic.value.phase)
        socket.receive(DialogEvent.SpeechStart)
        socket.receive(DialogEvent.Partial("途中だけの認識内容"))
        runCurrent()
        assertEquals("途中だけの認識内容", fixture.dialog.state.value.interimSpeech)
        fixture.dialog.finishConversation()
        advanceTimeBy(10)
        runCurrent()
        assertEquals(listOf(DialogWire.settings(true), "PCM:1024", "PCM:1024", DialogWire.STOP), socket.sent)
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        socket.receive(DialogEvent.Commit("speech", "確定した発話"))
        runCurrent()
        assertEquals("", fixture.dialog.state.value.interimSpeech)
        assertEquals("確定した発話", fixture.dialog.state.value.turns.single().userText)
        fixture.dialog.startConversation(endpoint)
        runCurrent()
        fixture.dialog.pause()
        advanceTimeBy(20)
        runCurrent()
        assertEquals(1, socket.sent.count { it == DialogWire.STOP })
        assertEquals(MicPhase.Off, fixture.audio.mic.value.phase)
        assertFalse(fixture.focus.held)
        assertTrue(fixture.logger.entries.value.none { "認識内容" in it.details || "確定した発話" in it.details })
    }

    @Test
    fun interruptionReasonsDiscardOldPlaybackAndVoiceSettingPersistsThroughReconnect() = runTest {
        for (interrupt in listOf("speech", "commit", "server", "manual", "pause", "web", "socket")) {
            val fixture = fixture()
            val dialog = fixture.dialog
            if (interrupt == "speech") dialog.setEchoGateEnabled(false)
            val socket = fixture.transport.latest
            socket.receive(DialogEvent.Ready(true))
            socket.receive(DialogEvent.Commit("old", "発話"))
            val old = TtsClip(ClipId("old-0", 0), ClipPayload.Encoded("test", "wav"))
            socket.receive(DialogEvent.Tts(old))
            runCurrent()
            assertTrue(socket.sent.contains(DialogWire.playbackAck(TtsAck.Playing, old.id)))
            when (interrupt) {
                "speech" -> socket.receive(DialogEvent.SpeechStart)
                "commit" -> socket.receive(DialogEvent.Commit("new", "次の発話"))
                "server" -> socket.receive(DialogEvent.StopAudio)
                "manual" -> dialog.stopPlayback()
                "pause" -> dialog.pause()
                "web" -> dialog.setWebProbeActive(true)
                "socket" -> socket.emit(DialogTransportEvent.Closed(1006))
            }
            socket.receive(DialogEvent.Tts(old.copy(id = ClipId("old-1", 1))))
            runCurrent()
            advanceTimeBy(501)
            runCurrent()
            assertEquals(2, socket.sent.size)
            assertFalse(fixture.audio.playback.value.busy)
            assertFalse(fixture.focus.held)
            dialog.disconnect()
        }
        val fixture = fixture()
        fixture.transport.latest.receive(DialogEvent.Ready(true))
        runCurrent()
        fixture.dialog.setVoiceOutput(false)
        assertEquals(listOf(DialogWire.settings(true), DialogWire.settings(false)), fixture.transport.latest.sent)
        fixture.transport.latest.emit(DialogTransportEvent.Closed(1006))
        runCurrent()
        advanceTimeBy(2500)
        runCurrent()
        fixture.transport.latest.receive(DialogEvent.Ready(true, tts = false))
        runCurrent()
        assertEquals(listOf(DialogWire.settings(false)), fixture.transport.latest.sent)
        fixture.transport.latest.receive(DialogEvent.Commit("silent", "会話の内容", "voice"))
        runCurrent()
        assertEquals("brain=true, voice_output=false, tts=false",
            fixture.logger.entries.value.last { it.event == "DIALOG_READY" }.details)
        assertEquals("turn_id=silent, input=voice, chars=5, voice_output=false",
            fixture.logger.entries.value.last { it.event == "DIALOG_COMMIT" }.details)
    }

    @Test
    fun echoGateClearsOldPartialAndIgnoresLateSpeechUntilGateReopens() = runTest {
        var speechStarts = 0
        val (transport, dialog, logger, audio) = fixture(onSpeechStart = { speechStarts++ })
        val socket = transport.latest
        socket.receive(DialogEvent.Ready(true))
        socket.receive(DialogEvent.Commit("turn", "確定済みの発話"))
        socket.receive(DialogEvent.Partial("残っていた仮認識"))
        runCurrent()
        assertTrue(dialog.state.value.recognizing)

        val clip = TtsClip(ClipId("turn-0", 0), ClipPayload.Encoded("test", "wav"))
        socket.receive(DialogEvent.Tts(clip))
        runCurrent()
        assertTrue(audio.micGate.value.closed)
        assertEquals("", dialog.state.value.interimSpeech)
        assertFalse(dialog.state.value.recognizing)
        socket.receive(DialogEvent.SpeechStart)
        socket.receive(DialogEvent.Partial("遅れて届いた仮認識"))
        runCurrent()
        assertEquals(0, speechStarts)
        assertTrue(audio.playback.value.busy)

        advanceTimeBy(900)
        runCurrent()
        assertTrue(socket.sent.contains(DialogWire.playbackAck(TtsAck.Finished, clip.id)))
        socket.receive(DialogEvent.Partial("古い仮認識"))
        runCurrent()
        assertFalse(dialog.state.value.recognizing)
        socket.receive(DialogEvent.SpeechStart)
        socket.receive(DialogEvent.Partial("次の発話"))
        runCurrent()
        assertEquals(1, speechStarts)
        assertEquals("次の発話", dialog.state.value.interimSpeech)
        assertTrue(logger.entries.value.none { "仮認識" in it.details || "次の発話" in it.details })
    }

    @Test
    fun visionHooksFollowReadySpeechAndDisconnectOnTheActiveSocket() = runTest {
        val endpoints = mutableListOf<ServerEndpoint?>()
        var speechStarts = 0
        val fixture = fixture(onReadyEndpoint = { endpoints += it }, onSpeechStart = { speechStarts++ })
        val socket = fixture.transport.latest
        socket.receive(DialogEvent.SpeechStart)
        runCurrent()
        assertTrue(endpoints.isEmpty())
        assertEquals(0, speechStarts)

        socket.receive(DialogEvent.Ready(brain = true))
        socket.receive(DialogEvent.SpeechStart)
        runCurrent()
        assertEquals(listOf(endpoint), endpoints)
        assertEquals(1, speechStarts)

        fixture.dialog.disconnect()
        socket.receive(DialogEvent.SpeechStart)
        runCurrent()
        assertEquals(listOf(endpoint, null), endpoints)
        assertEquals(1, speechStarts)
    }

    private fun TestScope.fixture(
        connect: Boolean = true,
        onReadyEndpoint: (ServerEndpoint?) -> Unit = {},
        onSpeechStart: () -> Unit = {},
    ): Fixture {
        val transport = FakeTransport()
        val logger = DiagnosticLogger(sink = NoOpDiagnosticLogSink)
        val focus = FakeFocus()
        val audio = AudioSessionController(backgroundScope, StandardTestDispatcher(testScheduler), logger,
            FakeMic(), FakePlayer(), TtsLoader { _, _ -> WavPcm(48_000, 1, shortArrayOf(0)) }, focus)
        val dialog = DialogController(transport, backgroundScope, logger, audio,
            onReadyEndpoint = onReadyEndpoint, onSpeechStart = onSpeechStart)
        dialog.resume()
        if (connect) dialog.connect(endpoint)
        return Fixture(transport, dialog, logger, audio, focus)
    }

    private data class Fixture(
        val transport: FakeTransport,
        val dialog: DialogController,
        val logger: DiagnosticLogger,
        val audio: AudioSessionController,
        val focus: FakeFocus,
    )

    private class FakeMic : MicSource {
        override suspend fun record(
            route: AudioRoute,
            keepRecording: () -> Boolean,
            opened: suspend (MicInfo) -> Unit,
            frame: suspend (ByteArray) -> Unit,
        ) {
            opened(MicInfo(16_000, EchoCancellation.Enabled, "VOICE_COMMUNICATION"))
            frame(ByteArray(1024))
            while (keepRecording()) delay(10)
            frame(ByteArray(1024))
        }
    }

    private class FakePlayer : PcmPlayer {
        override suspend fun play(route: AudioRoute, pcm: WavPcm, onStarted: (Int) -> Unit, onRms: (Float) -> Unit) {
            onStarted(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            delay(500)
        }
        override fun stop() = Unit
    }

    private class FakeFocus : AudioSessionFocus {
        var held = false
        override fun acquire(route: AudioRoute, onLost: () -> Unit): Boolean {
            held = true
            return true
        }
        override fun release() { held = false }
    }

    private class FakeTransport : DialogTransport {
        val sockets = mutableListOf<FakeSocket>()
        val latest: FakeSocket get() = sockets.last()

        override fun open(url: URI, onEvent: (DialogTransportEvent) -> Unit): DialogSocket =
            FakeSocket(onEvent).also(sockets::add)
    }

    private class FakeSocket(private val onEvent: (DialogTransportEvent) -> Unit) : DialogSocket {
        val sent = mutableListOf<String>()
        var cancelled = false
            private set

        override fun send(text: String): Boolean = if (cancelled) false else sent.add(text)
        override fun sendPcm(frame: ByteArray): Boolean = if (cancelled) false else sent.add("PCM:${frame.size}")
        override fun cancel() { cancelled = true }
        fun emit(event: DialogTransportEvent) = onEvent(event)
        fun receive(event: DialogEvent) = emit(DialogTransportEvent.Message(event))
    }

    private companion object {
        val endpoint = ServerEndpoint.parse("http://10.0.0.10:8080", allowLanHttp = true)
    }
}
