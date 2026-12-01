package com.example.auraamikaxr.avatar

import com.example.auraamikaxr.audio.ClipId
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.AVATAR
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class AvatarPhase(val wireName: String) {
    Idle("idle"), Listening("listening"), Surface("surface"), Thinking("thinking"), Deep("deep"),
}

internal data class AvatarFrame(
    val phase: AvatarPhase = AvatarPhase.Idle,
    val emotion: String? = "__idle__",
    val speaking: Boolean = false,
) {
    fun bridgeJson(rms: Float): String {
        val amplitude = if (speaking && rms.isFinite()) rms.coerceIn(0f, 1f) else 0f
        return JsonObject().apply {
            addProperty("phase", phase.wireName)
            addProperty("emotion", emotion)
            addProperty("mouthOpen", (amplitude * 3f).coerceAtMost(1f))
            addProperty("mouthForm", (amplitude * 1.2f).coerceAtMost(0.55f))
        }.toString()
    }
}

/** Activity dispatcher only. Receives presentation metadata, never transcript or audio bytes. */
internal class AvatarController(private val logger: DiagnosticLogger) {
    private data class Cue(val kind: String?, val emotion: String?)

    private val mutableState = MutableStateFlow(AvatarFrame())
    val state = mutableState.asStateFlow()
    private val pending = mutableMapOf<ClipId, Cue>()
    private var playing: ClipId? = null
    private var currentTurn: String? = null
    private var microphone = false
    private var recognizing = false
    private var surfaceClosed = false
    private var deepExpected = false
    private var deepAudioExpected = false
    private var deepStarted = false
    private var ended = false
    private var preview: AvatarFrame? = null

    fun microphone(active: Boolean) {
        microphone = active
        publish()
    }

    fun recognition(active: Boolean) {
        recognizing = active
        publish()
    }

    fun begin(turnId: String) {
        resetTurn()
        currentTurn = turnId
        recognizing = false
        publish()
    }

    fun surfaceDone(turnId: String, mode: String?, tone: String?, noMoreAudio: Boolean) {
        if (turnId != currentTurn) return
        deepExpected = mode == "say+think" || mode == "think"
        surfaceClosed = surfaceClosed || noMoreAudio
        preview = emotion(tone)?.let { AvatarFrame(AvatarPhase.Surface, it) }
        publish()
    }

    fun deepDone(turnId: String, tone: String?, willSpeak: Boolean) {
        if (turnId != currentTurn) return
        deepAudioExpected = willSpeak
        if (!willSpeak) {
            deepExpected = false
            preview = emotion(tone)?.let { AvatarFrame(AvatarPhase.Deep, it) }
        }
        publish()
    }

    fun end(turnId: String) {
        if (turnId != currentTurn) return
        ended = true
        preview = null
        publish()
    }

    fun surfaceFailed(turnId: String?) {
        if (turnId == null || turnId != currentTurn) return
        surfaceClosed = true
        publish()
    }

    fun queued(id: ClipId, kind: String?, tone: String?, surfaceLast: Boolean) {
        if (id.conversationId != currentTurn) return
        pending[id] = Cue(kind, emotion(tone))
        if (surfaceLast) surfaceClosed = true
        publish()
    }

    fun started(id: ClipId) {
        val cue = pending[id] ?: return
        playing = id
        if (cue.kind == "deep") deepStarted = true
        publish()
    }

    fun retired(id: ClipId) {
        pending.remove(id)
        if (playing == id) playing = null
        publish()
    }

    fun interrupted() {
        resetTurn()
        publish()
    }

    fun disconnected() {
        microphone = false
        recognizing = false
        interrupted()
    }

    fun expireThinking() {
        if (state.value.phase != AvatarPhase.Thinking) return
        deepExpected = false
        preview = null
        publish()
    }

    private fun resetTurn() {
        pending.clear()
        playing = null
        currentTurn = null
        preview = null
        surfaceClosed = false
        deepExpected = false
        deepAudioExpected = false
        deepStarted = false
        ended = false
    }

    private fun publish() {
        val clip = pending[playing]
        val frame = when {
            clip != null -> AvatarFrame(
                if (clip.kind == "deep") AvatarPhase.Deep else AvatarPhase.Surface,
                clip.emotion ?: preview?.emotion ?: "casual_neutral",
                speaking = true,
            )
            recognizing -> AvatarFrame(AvatarPhase.Listening, "casual_caring")
            deepExpected && surfaceClosed && !deepStarted && pending.values.none { it.kind == "surface" } &&
                (!ended || deepAudioExpected || pending.values.any { it.kind == "deep" }) -> AvatarFrame(AvatarPhase.Thinking)
            preview != null -> checkNotNull(preview)
            microphone -> AvatarFrame(AvatarPhase.Listening, "casual_caring")
            else -> AvatarFrame()
        }
        val previous = mutableState.value
        if (previous.phase != frame.phase) logger.info(AVATAR, "AVATAR_STATE", "phase=${frame.phase.wireName}")
        mutableState.value = frame
    }

    private fun emotion(value: String?): String? = value?.takeIf(EMOTION_KEY::matches)

    private companion object {
        // The stage checks membership in the server's V2 registry before applying a key.
        val EMOTION_KEY = Regex("(polite|casual|serious|intimate|whisper)_[a-z_]{1,26}")
    }
}
