package com.example.auraamikaxr.audio

import com.example.auraamikaxr.avatar.AvatarController
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.AUDIO
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.network.ServerEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The owner calls this on the same dispatcher used to drain the queue. */
internal class TtsQueue(
    private val scope: CoroutineScope,
    private val logger: DiagnosticLogger,
    private val loader: TtsLoader,
    private val player: PcmPlayer,
    private val acquireFocus: () -> AudioRoute?,
    private val onIdle: (String) -> Unit,
    private val avatar: AvatarController? = null,
    private val onBusy: () -> Unit = {},
) {
    private data class Item(
        val endpoint: ServerEndpoint,
        val clip: TtsClip,
        val ack: (TtsAck, ClipId) -> Boolean,
    ) {
        val encodedLength: Int get() = (clip.payload as? ClipPayload.Encoded)?.base64?.length ?: 0
    }

    private val pending = ArrayDeque<Item>()
    private var draining: Job? = null
    private var current: Item? = null
    private var generation = 0L
    private val mutableState = MutableStateFlow(PlaybackState())
    val state = mutableState.asStateFlow()
    private val mutableRms = MutableStateFlow(0f)
    val rms = mutableRms.asStateFlow()

    fun enqueue(endpoint: ServerEndpoint, clip: TtsClip, ack: (TtsAck, ClipId) -> Boolean) {
        val item = Item(endpoint, clip, ack)
        avatar?.queued(clip.id, clip.kind, clip.emotion, clip.surfaceLast)
        val retained = (current?.encodedLength ?: 0) + pending.sumOf(Item::encodedLength)
        if (pending.size >= 32 || retained + item.encodedLength > 32 * 1024 * 1024) {
            skip(item, "queue_limit")
            return
        }
        pending.addLast(item)
        if (!state.value.busy) onBusy()
        mutableState.update { it.copy(queued = pending.size, busy = true) }
        logger.info(AUDIO, "TTS_ENQUEUED", "${clip.id.diagnostic}, format=${clip.payload.format}, queued=${pending.size}")
        if (draining == null) {
            val owner = generation
            val job = scope.launch(start = CoroutineStart.LAZY) { drain(owner) }
            draining = job
            job.start()
        }
    }

    fun serverError(id: ClipId?) = error("server", id)

    fun interrupt(reason: String) {
        avatar?.interrupted()
        if (draining == null && pending.isEmpty()) return
        generation++
        val id = current?.clip?.id
        logger.info(AUDIO, "TTS_INTERRUPTED", "reason=$reason, ${id?.diagnostic ?: "turn_id=-"}, discarded=${pending.size}")
        pending.clear()
        current = null
        player.stop()
        draining?.cancel()
        draining = null
        mutableRms.value = 0f
        mutableState.update { it.copy(queued = 0, playing = null, busy = false) }
        onIdle(reason)
    }

    private suspend fun drain(owner: Long) {
        try {
            while (owner == generation && pending.isNotEmpty()) {
                val item = pending.removeFirst()
                current = item
                mutableState.update { it.copy(queued = pending.size, errorCode = null) }
                play(owner, item)
                if (owner == generation) current = null
            }
        } finally {
            if (owner == generation) {
                current = null
                draining = null
                mutableRms.value = 0f
                mutableState.update { it.copy(playing = null, busy = false) }
                onIdle("queue_drained")
            }
        }
    }

    private suspend fun play(owner: Long, item: Item) {
        val clip = item.clip
        try {
            val pcm = loader.load(item.endpoint, clip.payload)
            if (owner != generation) return
            val route = acquireFocus() ?: throw AudioFailure("focus_denied")
            val info = PlaybackInfo(clip.id, clip.payload.format, pcm.sampleRate, pcm.channels)
            val metadata = "${info.id.diagnostic}, format=${info.format}, sample_rate=${info.sampleRate}, channels=${info.channels}"
            player.play(route, pcm, onStarted = { usage ->
                if (owner == generation && current === item) {
                    mutableState.update { it.copy(playing = info, last = info) }
                    avatar?.started(clip.id)
                    if (item.ack(TtsAck.Playing, clip.id)) {
                        logger.info(AUDIO, "TTS_PLAYING", "$metadata, mode=${route.label}, usage=$usage")
                    }
                }
            }, onRms = { if (owner == generation && current === item) mutableRms.value = it })
            if (owner != generation) return
            mutableState.update { it.copy(playing = null) }
            mutableRms.value = 0f
            avatar?.retired(clip.id)
            if (item.ack(TtsAck.Finished, clip.id)) logger.info(AUDIO, "TTS_FINISHED", metadata)
            delay(clip.pauseMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (owner == generation) skip(item, (e as? AudioFailure)?.code ?: "player_failure")
        } finally {
            if (owner == generation) {
                mutableRms.value = 0f
                mutableState.update { it.copy(playing = null) }
            }
        }
    }

    private fun skip(item: Item, reason: String) {
        avatar?.retired(item.clip.id)
        error(reason, item.clip.id)
        // Retire the gateway's pending slot for a failed current clip, without a playback-start ack.
        if (item.ack(TtsAck.Finished, item.clip.id)) {
            logger.info(AUDIO, "TTS_SKIPPED", "${item.clip.id.diagnostic}, reason=$reason")
        }
    }

    private fun error(reason: String, id: ClipId?) {
        mutableState.update { it.copy(errorCode = reason) }
        logger.warn(AUDIO, "TTS_ERROR", "reason=$reason, ${id?.diagnostic ?: "turn_id=-"}")
    }
}
