package com.example.auraamikaxr.dialog

import com.example.auraamikaxr.audio.AudioSessionController
import com.example.auraamikaxr.avatar.AvatarController

import com.example.auraamikaxr.diagnostics.DiagnosticCategory.NETWORK
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.network.DialogEvent
import com.example.auraamikaxr.network.DialogFailure
import com.example.auraamikaxr.network.DialogSocket
import com.example.auraamikaxr.network.DialogTransport
import com.example.auraamikaxr.network.DialogTransportEvent
import com.example.auraamikaxr.network.DialogWire
import com.example.auraamikaxr.network.ReplyLayer
import com.example.auraamikaxr.network.ServerEndpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Owned by the Activity. Calls and transport events are serialized on the Activity's dispatcher. */
internal class DialogController(
    private val transport: DialogTransport,
    private val scope: CoroutineScope,
    private val logger: DiagnosticLogger,
    private val audio: AudioSessionController? = null,
    private val avatar: AvatarController? = null,
    private val onReadyEndpoint: (ServerEndpoint?) -> Unit = {},
    private val onSpeechStart: () -> Unit = {},
    private val onVoiceCommit: (Flow<Boolean>) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(DialogState())
    val state = mutableState.asStateFlow()
    private var requested: ServerEndpoint? = null
    private var resumed = false
    private var webProbeActive = false
    private var socket: DialogSocket? = null
    private var retryJob: Job? = null
    private var readyDeadline: Job? = null
    private var connectionId = 0L
    private var nextTurnKey = 0L
    private var audibleTurn: String? = null
    private var serverTtsAvailable: Boolean? = null
    private var micStartDeadline: Job? = null
    private var waitForSpeechStart = false

    fun connect(endpoint: ServerEndpoint) {
        if (webProbeActive || requested != null) return
        requested = endpoint
        if (resumed) open(endpoint) else updateConnection(DialogConnection.Disconnected)
    }

    fun disconnect(reason: String = "manual") {
        requested = null
        cancelConversationStart()
        stopAttempt(reason)
        interruptTurns()
        updateConnection(DialogConnection.Disconnected)
    }

    fun setWebProbeActive(active: Boolean) {
        webProbeActive = active
        if (active) disconnect("web_probe")
    }

    fun resume() {
        if (resumed) return
        resumed = true
        requested?.takeUnless { webProbeActive }?.let(::open)
    }

    fun pause() {
        resumed = false
        cancelConversationStart()
        stopAttempt("activity_pause")
        interruptTurns()
        if (requested != null) {
            updateConnection(DialogConnection.Disconnected, "画面の休止中は切断します。")
        }
    }

    fun send(text: String): Boolean {
        if (!state.value.canSend) return false
        val input = text.trim()
        val json = DialogWire.text(input) ?: return false
        if (!sendFrame(json)) return false
        val turn = DialogTurn(++nextTurnKey, connectionId, userText = input, progress = TurnProgress.AwaitingCommit)
        addTurn(turn)
        mutableState.update { it.copy(detail = null) }
        return true
    }

    fun setVoiceOutput(enabled: Boolean) {
        if (state.value.voiceOutput == enabled) return
        mutableState.update { it.copy(voiceOutput = enabled) }
        if (!enabled) interruptPlayback("voice_output_off")
        if (state.value.connection == DialogConnection.Ready && sendFrame(DialogWire.settings(enabled))) {
            logger.info(NETWORK, "DIALOG_VOICE_OUTPUT", "voice_output=$enabled")
        }
    }

    fun startConversation(endpoint: ServerEndpoint) {
        if (!resumed || webProbeActive || audio?.mic?.value?.permission != true || state.value.conversationPending) return
        if (state.value.connection == DialogConnection.Ready) {
            startMicrophone()
        } else {
            mutableState.update { it.copy(conversationPending = true) }
            micStartDeadline = scope.launch {
                delay(READY_TIMEOUT_MS)
                micStartDeadline = null
                cancelConversationStart()
            }
            connect(endpoint)
        }
    }

    fun cancelConversationStart() {
        micStartDeadline?.cancel()
        micStartDeadline = null
        mutableState.update { it.copy(conversationPending = false) }
    }

    fun finishConversation() {
        cancelConversationStart()
        audio?.finishMic()
    }

    private fun startMicrophone() {
        val audio = audio ?: return
        val owner = connectionId
        audio.startMic(
            sendPcm = { frame -> owner == connectionId && socket?.sendPcm(frame) == true },
            sendStop = { owner == connectionId && sendFrame(DialogWire.STOP) },
        )
    }

    fun stopPlayback() = interruptPlayback("manual")

    fun setEchoGateEnabled(enabled: Boolean) {
        audio?.setEchoGateEnabled(enabled)
        if (!enabled) waitForSpeechStart = false
        clearRecognitionWhileMuted()
    }

    private fun clearRecognitionWhileMuted() {
        if (audio?.micGate?.value?.closed != true || waitForSpeechStart) return
        waitForSpeechStart = true
        avatar?.recognition(false)
        mutableState.update { it.copy(recognizing = false, interimSpeech = "") }
    }

    private fun interruptPlayback(reason: String) {
        audibleTurn = null
        audio?.interruptPlayback(reason)
    }

    // This resets the server's input buffer. Conversation history is unaffected.
    fun reset(): Boolean = state.value.connection == DialogConnection.Ready && sendFrame(DialogWire.RESET)

    fun questionHandoff(key: Long): Flow<Boolean> = state.map { snapshot ->
        snapshot.turns.firstOrNull { it.key == key }?.brainStarted == true
    }

    private fun open(endpoint: ServerEndpoint) {
        val id = ++connectionId
        updateConnection(DialogConnection.Connecting)
        logger.info(NETWORK, "DIALOG_CONNECTING", "/ws/dialog")
        socket = transport.open(endpoint.dialogUrl) { event ->
            scope.launch { if (id == connectionId) handleTransportEvent(event) }
        }
        readyDeadline = scope.launch {
            delay(READY_TIMEOUT_MS)
            reconnect(DialogFailure.Timeout.explanation, "ready_timeout")
        }
    }

    private fun handleTransportEvent(event: DialogTransportEvent) {
        when (event) {
            is DialogTransportEvent.Message -> handleMessage(event.event)
            is DialogTransportEvent.Closed -> {
                if (event.code == 1008) occupied("close_1008")
                else reconnect("接続が切れました（${event.code}）。", "close_${event.code}")
            }
            is DialogTransportEvent.Failed -> {
                val explanation = event.kind.explanation
                val detail = event.httpStatus?.let { "HTTP $it · $explanation" } ?: explanation
                reconnect(detail, event.kind.name + (event.httpStatus?.let { " HTTP $it" } ?: ""))
            }
        }
    }

    private fun handleMessage(event: DialogEvent) {
        when (event) {
            is DialogEvent.Ready -> {
                if (state.value.connection != DialogConnection.Connecting) return
                readyDeadline?.cancel()
                readyDeadline = null
                val voiceOutput = state.value.voiceOutput
                if (!sendFrame(DialogWire.settings(voiceOutput))) return
                if (!event.brain) {
                    reconnect("OpenAmika の Brain に接続できません。", "brain_unavailable")
                    return
                }
                serverTtsAvailable = event.tts
                updateConnection(DialogConnection.Ready)
                logger.info(NETWORK, "DIALOG_READY", "brain=true, voice_output=$voiceOutput, tts=${event.tts ?: "unknown"}")
                if (state.value.conversationPending) {
                    cancelConversationStart()
                    startMicrophone()
                }
            }
            is DialogEvent.Error -> {
                if (event.code == "pet_session") {
                    occupied("pet_session")
                } else {
                    val message = event.message?.takeIf(String::isNotBlank) ?: "OpenAmika がエラーを返しました。"
                    logger.warn(NETWORK, "DIALOG_AI_ERROR", "server_error")
                    event.turnId?.let { avatar?.end(it) }
                    val index = event.turnId?.let(::turnIndex) ?: pendingIndex()
                    if (index >= 0) {
                        changeTurn(index) { it.copy(progress = TurnProgress.Failed, error = message) }
                    } else {
                        mutableState.update { it.copy(detail = message) }
                    }
                }
            }
            else -> if (state.value.connection == DialogConnection.Ready) handleTurn(event)
        }
    }

    private fun handleTurn(event: DialogEvent) {
        when (event) {
            DialogEvent.SpeechStart -> {
                if (audio?.micGate?.value?.closed == true) return
                waitForSpeechStart = false
                interruptPlayback("speech_start")
                avatar?.recognition(true)
                mutableState.update { it.copy(recognizing = true, interimSpeech = "") }
                logger.debug(NETWORK, "DIALOG_SPEECH_START", "recognized=false")
                onSpeechStart()
            }
            is DialogEvent.Partial -> {
                if (waitForSpeechStart || audio?.micGate?.value?.closed == true) return
                avatar?.recognition(true)
                mutableState.update { it.copy(recognizing = true, interimSpeech = event.text) }
            }
            DialogEvent.RecognitionCancelled -> {
                avatar?.recognition(false)
                mutableState.update { it.copy(recognizing = false, interimSpeech = "") }
            }
            DialogEvent.StopAudio -> interruptPlayback("stop_audio")
            is DialogEvent.TtsError -> {
                if (event.surfaceLast) avatar?.surfaceFailed(event.id?.conversationId)
                audio?.serverTtsError(event.id)
            }
            is DialogEvent.Tts -> {
                val endpoint = requested ?: return
                val owner = connectionId
                if (state.value.voiceOutput && event.clip.id.conversationId == audibleTurn) {
                    audio?.enqueue(endpoint, event.clip) { ack, id ->
                        owner == connectionId && id.conversationId == audibleTurn && state.value.voiceOutput &&
                            sendFrame(DialogWire.playbackAck(ack, id))
                    }
                    clearRecognitionWhileMuted()
                }
            }
            is DialogEvent.Commit -> {
                avatar?.recognition(false)
                mutableState.update { it.copy(recognizing = false, interimSpeech = "") }
                val pending = pendingIndex().takeIf {
                    event.input != "voice" && it >= 0 && state.value.turns[it].userText == event.text
                }
                val input = event.input?.takeIf { it in INPUT_TYPES }
                    ?: if (pending == null) "voice" else "text"
                logger.info(NETWORK, "DIALOG_COMMIT", "turn_id=${event.turnId?.let(::safeToken) ?: "-"}, " +
                    "input=$input, chars=${DialogWire.characterCount(event.text)}, voice_output=${state.value.voiceOutput}")
                val turnId = event.turnId ?: return
                if (turnIndex(turnId) >= 0 || event.text.isBlank()) return
                interruptPlayback("commit")
                audibleTurn = turnId
                avatar?.begin(turnId)
                // A new commit supersedes earlier in-flight rounds at the gateway.
                interruptTurns(except = pending)
                if (pending == null) {
                    val key = ++nextTurnKey
                    addTurn(DialogTurn(key, connectionId, turnId, event.text))
                    if (input == "voice") onVoiceCommit(questionHandoff(key))
                } else {
                    changeTurn(pending) { it.copy(turnId = turnId, progress = TurnProgress.Streaming) }
                }
            }
            is DialogEvent.Begin -> {
                if (event.proactive && turnIndex(event.turnId) < 0) {
                    audibleTurn = event.turnId
                    avatar?.begin(event.turnId)
                    addTurn(DialogTurn(++nextTurnKey, connectionId, event.turnId, proactive = true, brainStarted = true))
                } else {
                    streamingTurn(event.turnId) { it.copy(brainStarted = true) }
                }
            }
            is DialogEvent.Chunk -> updateReply(event.turnId, event.layer) { reply ->
                if (reply.final) reply
                else reply.copy(text = reply.text + event.text, tones = (reply.tones + listOfNotNull(event.emotion)).distinct())
            }
            is DialogEvent.Done -> {
                if (event.layer == ReplyLayer.Surface) {
                    avatar?.surfaceDone(event.turnId, event.mode, event.tones.firstOrNull(), event.surfaceTtsDone)
                } else {
                    avatar?.deepDone(
                        event.turnId, event.tones.firstOrNull(),
                        state.value.voiceOutput && serverTtsAvailable != false && event.text.isNotBlank(),
                    )
                }
                val index = turnIndex(event.turnId)
                val mode = (event.mode ?: state.value.turns.getOrNull(index)?.mode)?.takeIf { it in REPLY_MODES }
                val tone = event.tones.take(8).joinToString(",") { safeToken(it) }.ifEmpty { "-" }
                val eventName = if (event.layer == ReplyLayer.Surface) "DIALOG_SURFACE_DONE" else "DIALOG_DEEP_DONE"
                logger.info(NETWORK, eventName, "turn_id=${safeToken(event.turnId)}, mode=${mode ?: "-"}, " +
                    "tone=$tone, chars=${DialogWire.characterCount(event.text)}")
                streamingTurn(event.turnId) { it.copy(brainStarted = true, mode = mode) }
                updateReply(event.turnId, event.layer) { reply ->
                    DialogReply(event.text, event.tones.ifEmpty { reply.tones }, final = true)
                }
            }
            is DialogEvent.End -> {
                avatar?.end(event.turnId)
                logger.info(NETWORK, "DIALOG_END", "turn_id=${safeToken(event.turnId)}")
                streamingTurn(event.turnId) { it.copy(progress = TurnProgress.Complete) }
            }
            else -> Unit
        }
    }

    private fun occupied(reason: String) {
        requested = null
        cancelConversationStart()
        stopAttempt(reason)
        interruptTurns()
        logger.warn(NETWORK, "DIALOG_OCCUPIED", reason)
        updateConnection(
            DialogConnection.Occupied,
            "PC 側の Web UI または Pet が接続中の場合は、閉じてから再接続してください。" +
                "サーバーの制御中は、完了後に再接続してください。",
        )
    }

    private fun reconnect(explanation: String, reason: String) {
        stopAttempt(reason)
        interruptTurns()
        if (!resumed || webProbeActive || requested == null) return
        logger.warn(NETWORK, "DIALOG_RETRY", reason)
        updateConnection(DialogConnection.Error, "$explanation 2.5 秒後に再接続します。")
        retryJob = scope.launch {
            delay(RETRY_DELAY_MS)
            retryJob = null
            requested?.let(::open)
        }
    }

    private fun stopAttempt(reason: String) {
        connectionId++ // Ignore queued callbacks from the socket being retired.
        audibleTurn = null
        serverTtsAvailable = null
        waitForSpeechStart = false
        audio?.stopAll(reason)
        avatar?.disconnected()
        mutableState.update { it.copy(recognizing = false, interimSpeech = "") }
        retryJob?.cancel()
        retryJob = null
        readyDeadline?.cancel()
        readyDeadline = null
        socket?.let {
            it.cancel()
            logger.info(NETWORK, "DIALOG_CLOSED", "reason=$reason")
        }
        socket = null
    }

    private fun sendFrame(json: String): Boolean {
        if (socket?.send(json) == true) return true
        reconnect("送信前に接続が失われました。", "send_failed")
        return false
    }

    private fun updateConnection(connection: DialogConnection, detail: String? = null) {
        val wasReady = state.value.connection == DialogConnection.Ready
        val ready = connection == DialogConnection.Ready
        mutableState.update { it.copy(connection = connection, connectionRequested = requested != null, detail = detail) }
        if (wasReady != ready) onReadyEndpoint(if (ready) requested else null)
    }

    private fun addTurn(turn: DialogTurn) {
        mutableState.update { it.copy(turns = (it.turns + turn).takeLast(HISTORY_LIMIT)) }
    }

    private fun turnIndex(turnId: String): Int =
        state.value.turns.indexOfLast { it.connectionId == connectionId && it.turnId == turnId }

    private fun pendingIndex(): Int =
        state.value.turns.indexOfLast { it.progress == TurnProgress.AwaitingCommit }

    private fun interruptTurns(except: Int? = null) {
        mutableState.update { state ->
            state.copy(turns = state.turns.mapIndexed { index, turn ->
                if (index != except && turn.inProgress) turn.copy(progress = TurnProgress.Interrupted) else turn
            })
        }
    }

    private fun changeTurn(index: Int, change: (DialogTurn) -> DialogTurn) {
        mutableState.update { state ->
            val turns = state.turns.toMutableList()
            turns[index] = change(turns[index])
            state.copy(turns = turns)
        }
    }

    private fun streamingTurn(turnId: String, change: (DialogTurn) -> DialogTurn) {
        val index = turnIndex(turnId)
        if (index >= 0 && state.value.turns[index].inProgress) changeTurn(index, change)
    }

    private fun updateReply(turnId: String, layer: ReplyLayer, change: (DialogReply) -> DialogReply) {
        streamingTurn(turnId) { turn ->
            when (layer) {
                ReplyLayer.Surface -> turn.copy(surface = change(turn.surface), brainStarted = true)
                ReplyLayer.Deep -> turn.copy(deep = change(turn.deep), brainStarted = true)
            }
        }
    }

    private companion object {
        val INPUT_TYPES = setOf("text", "inject", "voice")
        val REPLY_MODES = setOf("say", "think", "say+think", "silent", "none")
        val LOG_TOKEN = Regex("[A-Za-z0-9_:-]{1,80}")
        fun safeToken(token: String): String = token.takeIf { LOG_TOKEN.matches(it) } ?: "-"
        const val RETRY_DELAY_MS = 2_500L
        const val READY_TIMEOUT_MS = 20_000L
        const val HISTORY_LIMIT = 100
    }
}
