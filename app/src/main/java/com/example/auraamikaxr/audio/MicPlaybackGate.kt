package com.example.auraamikaxr.audio

import com.example.auraamikaxr.diagnostics.DiagnosticCategory.AUDIO
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class MicGateState(val enabled: Boolean, val closed: Boolean = false)

/** Playback and timers run on the same owner dispatcher as microphone transmission. */
internal class MicPlaybackGate(
    private val scope: CoroutineScope,
    private val logger: DiagnosticLogger,
    enabled: Boolean,
) {
    private val mutableState = MutableStateFlow(MicGateState(enabled))
    val state = mutableState.asStateFlow()
    private var queueBusy = false
    private var tail: Job? = null
    private var closes = 0
    private var opens = 0

    init {
        logger.info(AUDIO, "AUDIO_ECHO_GATE_SETTINGS", "enabled=$enabled")
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled == state.value.enabled) return
        logger.info(AUDIO, "AUDIO_ECHO_GATE_SETTINGS", "enabled=$enabled")
        updateState(enabled)
    }

    fun playbackQueued() {
        queueBusy = true
        tail?.cancel()
        tail = null
        updateState()
    }

    fun playbackEnded(manual: Boolean) {
        if (!queueBusy) return
        queueBusy = false
        tail?.cancel()
        val durationMs = if (manual) 150L else 400L
        tail = scope.launch {
            delay(durationMs)
            tail = null
            updateState()
        }
        if (state.value.enabled) logger.info(AUDIO, "AUDIO_ECHO_GATE_TAIL", "duration_ms=$durationMs")
    }

    fun reset() {
        queueBusy = false
        tail?.cancel()
        tail = null
        updateState()
    }

    private fun updateState(enabled: Boolean = state.value.enabled) {
        val closed = enabled && (queueBusy || tail != null)
        if (closed != state.value.closed) {
            if (closed) closes++ else opens++
            logger.info(AUDIO, "AUDIO_ECHO_GATE_CHANGED", "closed=$closed, closes=$closes, opens=$opens")
        }
        mutableState.value = MicGateState(enabled, closed)
    }
}
