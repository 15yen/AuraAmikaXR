package com.example.auraamikaxr.audio

import com.example.auraamikaxr.avatar.AvatarController
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.AUDIO
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.network.ServerEndpoint
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Holds microphone and playback resources for the current foreground dialog. */
internal class AudioSessionController(
    private val scope: CoroutineScope,
    private val ownerDispatcher: CoroutineDispatcher,
    private val logger: DiagnosticLogger,
    private val source: MicSource,
    player: PcmPlayer,
    loader: TtsLoader,
    private val focus: AudioSessionFocus,
    avatar: AvatarController? = null,
    echoGateEnabled: Boolean = true,
    initialAudioRoute: AudioRoute = AudioRoute.Communication,
) {
    private val selectedRoute = MutableStateFlow(initialAudioRoute)
    val audioRoute = selectedRoute.asStateFlow()
    private var activeRoute: AudioRoute? = null
    private val mutableMic = MutableStateFlow(MicState())
    val mic = mutableMic.asStateFlow()
    private val mutableMicLevel = MutableStateFlow(0f)
    val micLevel = mutableMicLevel.asStateFlow()
    private val gate = MicPlaybackGate(scope, logger, echoGateEnabled)
    val micGate = gate.state
    private val queue = TtsQueue(scope, logger, loader, player, ::acquireFocus, onIdle = { reason ->
        gate.playbackEnded(manual = reason == "manual")
        releaseFocusIfIdle()
    }, avatar = avatar, onBusy = {
        gate.playbackQueued()
        if (micGate.value.closed) mutableMicLevel.value = 0f
    })
    val playback = queue.state
    val rms = queue.rms

    private var recording: AtomicBoolean? = null
    private var micJob: Job? = null

    fun updatePermission(granted: Boolean) {
        mutableMic.update { it.copy(permission = granted, error = if (granted) null else it.error) }
        if (!granted) cancelMic("permission")
    }

    fun startMic(sendPcm: (ByteArray) -> Boolean, sendStop: () -> Boolean) {
        if (!mic.value.permission || recording != null) return
        val token = AtomicBoolean(true)
        recording = token
        mutableMic.update { it.copy(phase = MicPhase.Starting, error = null) }
        val previous = micJob
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                previous?.join()
                if (!token.get()) {
                    sendStop()
                    return@launch
                }
                val route = acquireFocus() ?: throw AudioFailure("focus_denied")
                source.record(route, token::get, opened = { info ->
                    withContext(ownerDispatcher) {
                        if (recording === token) {
                            mutableMic.update {
                                it.copy(phase = if (token.get()) MicPhase.Recording else MicPhase.Stopping, lastCapture = info)
                            }
                            logger.info(AUDIO, "AUDIO_MIC_STARTED",
                                "mode=${route.label}, source=${info.source}, input_rate=${info.sampleRate}, wire_rate=16000, aec=${info.aec}")
                        }
                    }
                }, frame = { pcm ->
                    val capturedWhileMuted = micGate.value.closed
                    withContext(ownerDispatcher) {
                        if (recording === token) {
                            val muted = capturedWhileMuted || micGate.value.closed
                            if (!sendPcm(if (muted) SILENT_FRAME else pcm)) throw AudioFailure("mic_backpressure")
                            if (token.get()) mutableMicLevel.value = if (muted) 0f else pcm16Level(pcm)
                        }
                    }
                })
                if (recording === token && !token.get() && !sendStop()) throw AudioFailure("mic_commit_send")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (recording === token) {
                    val code = (e as? AudioFailure)?.code ?: if (e is SecurityException) "mic_permission" else "mic_failure"
                    mutableMic.update { it.copy(error = code) }
                    logger.warn(AUDIO, "AUDIO_MIC_ERROR", "reason=$code")
                    if (code == "mic_backpressure" || code == "mic_read") sendStop()
                }
            } finally {
                if (recording === token) {
                    recording = null
                    mutableMicLevel.value = 0f
                    mutableMic.update { it.copy(phase = MicPhase.Off) }
                    logger.info(AUDIO, "AUDIO_MIC_STOPPED", "reason=${mic.value.error ?: "toggle"}")
                    releaseFocusIfIdle()
                }
            }
        }
        micJob = job
        job.start()
    }

    fun finishMic() {
        if (recording?.getAndSet(false) == true) {
            mutableMicLevel.value = 0f
            mutableMic.update { it.copy(phase = MicPhase.Stopping) }
        }
    }

    fun enqueue(endpoint: ServerEndpoint, clip: TtsClip, ack: (TtsAck, ClipId) -> Boolean) =
        queue.enqueue(endpoint, clip, ack)

    fun serverTtsError(id: ClipId?) = queue.serverError(id)

    fun setEchoGateEnabled(enabled: Boolean) {
        gate.setEnabled(enabled)
        if (micGate.value.closed) mutableMicLevel.value = 0f
    }

    fun selectAudioRoute(route: AudioRoute) {
        selectedRoute.value = route
    }

    fun interruptPlayback(reason: String) = queue.interrupt(reason)

    fun stopAll(reason: String) {
        cancelMic(reason)
        gate.reset()
        queue.interrupt(reason)
        releaseFocusIfIdle()
    }

    private fun cancelMic(reason: String) {
        val token = recording ?: return
        recording = null
        mutableMicLevel.value = 0f
        token.set(false)
        micJob?.cancel()
        mutableMic.update { it.copy(phase = MicPhase.Off) }
        logger.info(AUDIO, "AUDIO_MIC_STOPPED", "reason=$reason")
        releaseFocusIfIdle()
    }

    private fun acquireFocus(): AudioRoute? {
        activeRoute?.let { return it }
        val route = selectedRoute.value
        if (!focus.acquire(route) { stopAll("audio_focus_loss") }) return null
        // Keep microphone, tracks and focus on one route until both recording and playback are idle.
        activeRoute = route
        return route
    }

    private fun releaseFocusIfIdle() {
        if (activeRoute != null && recording == null && !playback.value.busy) {
            activeRoute = null
            focus.release()
        }
    }

    private companion object {
        val SILENT_FRAME = ByteArray(Pcm16Framer.FRAME_BYTES)
    }
}

internal fun pcm16Level(frame: ByteArray): Float {
    val samples = frame.size / 2
    if (samples == 0) return 0f
    var sum = 0.0
    for (index in 0 until samples) {
        val offset = index * 2
        val sample = (frame[offset + 1].toInt() shl 8) or (frame[offset].toInt() and 0xff)
        val normalized = sample / 32768.0
        sum += normalized * normalized
    }
    return kotlin.math.sqrt(sum / samples).toFloat()
}
