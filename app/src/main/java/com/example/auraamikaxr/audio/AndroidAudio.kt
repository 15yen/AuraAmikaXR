package com.example.auraamikaxr.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal interface MicSource {
    suspend fun record(
        route: AudioRoute,
        keepRecording: () -> Boolean,
        opened: suspend (MicInfo) -> Unit,
        frame: suspend (ByteArray) -> Unit,
    )
}

internal class AndroidMicSource : MicSource {
    @SuppressLint("MissingPermission")
    override suspend fun record(
        route: AudioRoute,
        keepRecording: () -> Boolean,
        opened: suspend (MicInfo) -> Unit,
        frame: suspend (ByteArray) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val (recorder, source) = openRecorder(route)
        var aec: AcousticEchoCanceler? = null
        try {
            val status = if (AcousticEchoCanceler.isAvailable()) {
                aec = runCatching { AcousticEchoCanceler.create(recorder.audioSessionId) }.getOrNull()
                if (runCatching { aec?.setEnabled(true) == 0 && aec?.enabled == true }.getOrDefault(false)) {
                    EchoCancellation.Enabled
                } else EchoCancellation.Failed
            } else EchoCancellation.Unavailable
            if (!keepRecording()) return@withContext
            currentCoroutineContext().ensureActive()
            opened(MicInfo(recorder.sampleRate, status, source))
            val framer = Pcm16Framer(recorder.sampleRate)
            val samples = ShortArray((recorder.sampleRate / 50).coerceAtLeast(512))
            val frames = ArrayList<ByteArray>(2)
            while (keepRecording()) {
                currentCoroutineContext().ensureActive()
                val count = recorder.read(samples, 0, samples.size, AudioRecord.READ_NON_BLOCKING)
                if (count < 0) throw AudioFailure("mic_read")
                if (count == 0) {
                    delay(8)
                    continue
                }
                framer.push(samples, count, frames::add)
                frames.forEach { frame(it) }
                frames.clear()
            }
            framer.finish(frames::add)
            frames.forEach { frame(it) }
        } finally {
            runCatching { recorder.stop() }
            runCatching { aec?.release() }
            recorder.release()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun openRecorder(route: AudioRoute): Pair<AudioRecord, String> {
        for (input in route.micInputs) {
            for (rate in listOf(16_000, 48_000, 44_100)) {
                currentCoroutineContext().ensureActive()
                val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minimum <= 0) continue
                val record = try {
                    AudioRecord(input.source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(minimum * 2, rate / 5 * 2))
                } catch (_: IllegalArgumentException) {
                    continue
                } catch (_: SecurityException) {
                    throw AudioFailure("mic_permission")
                }
                var accepted = false
                try {
                    if (record.state != AudioRecord.STATE_INITIALIZED) continue
                    record.startRecording()
                    accepted = record.recordingState == AudioRecord.RECORDSTATE_RECORDING
                    if (accepted) return record to input.name
                } catch (_: IllegalStateException) {
                    // Try another source/rate when the device cannot start this configuration.
                } finally {
                    if (!accepted) record.release()
                }
            }
        }
        throw AudioFailure("mic_unavailable")
    }
}

internal interface PcmPlayer {
    suspend fun play(route: AudioRoute, pcm: WavPcm, onStarted: (usage: Int) -> Unit, onRms: (Float) -> Unit)
    fun stop()
}

private fun AudioRoute.speechAttributes(): AudioAttributes {
    val builder = AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    // Playback capture policy is available on API 29. The app supports API 34 and above.
    capturePolicy?.let { builder.setAllowedCapturePolicy(it) }
    return builder.build()
}

/** Activity dispatcher only. Nonblocking writes leave the player interruptible between frames. */
internal class AndroidPcmPlayer : PcmPlayer {
    private var active: AudioTrack? = null

    override suspend fun play(route: AudioRoute, pcm: WavPcm, onStarted: (Int) -> Unit, onRms: (Float) -> Unit) {
        val mask = if (pcm.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minimum = AudioTrack.getMinBufferSize(pcm.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) throw AudioFailure("player_format")
        val track = AudioTrack.Builder()
            .setAudioAttributes(route.speechAttributes())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(pcm.sampleRate).setChannelMask(mask).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minimum)
            .build()
        active = track
        try {
            if (track.state != AudioTrack.STATE_INITIALIZED) throw AudioFailure("player_unavailable")
            var written = 0
            var played = 0
            var lastProgress = SystemClock.elapsedRealtime()
            track.play()
            while (played < pcm.frames) {
                currentCoroutineContext().ensureActive()
                if (active !== track) throw AudioFailure("player_stopped")
                if (written < pcm.samples.size) {
                    val count = track.write(pcm.samples, written, minOf(8192, pcm.samples.size - written), AudioTrack.WRITE_NON_BLOCKING)
                    if (count < 0) throw AudioFailure("player_write")
                    written += count
                    if (count > 0) lastProgress = SystemClock.elapsedRealtime()
                }
                val position = Integer.toUnsignedLong(track.playbackHeadPosition).coerceAtMost(pcm.frames.toLong()).toInt()
                if (position > played) {
                    if (played == 0) onStarted(track.audioAttributes.usage)
                    onRms(normalizedRms(pcm.samples, maxOf(played, position - pcm.sampleRate / 25) * pcm.channels,
                        position * pcm.channels))
                    played = position
                    lastProgress = SystemClock.elapsedRealtime()
                }
                if (SystemClock.elapsedRealtime() - lastProgress > 5_000L) throw AudioFailure("player_timeout")
                if (played < pcm.frames) delay(10)
            }
        } finally {
            if (active === track) stop()
        }
    }

    override fun stop() {
        val track = active ?: return
        active = null
        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.release() }
    }
}

internal interface AudioSessionFocus {
    fun acquire(route: AudioRoute, onLost: () -> Unit): Boolean
    fun release()
}

internal class AndroidAudioFocus(private val manager: AudioManager) : AudioSessionFocus {
    private var request: AudioFocusRequest? = null
    private var ownsCommunicationMode = false
    private var generation = 0L

    override fun acquire(route: AudioRoute, onLost: () -> Unit): Boolean {
        if (request != null) return true
        val id = ++generation
        val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(route.speechAttributes())
            .setOnAudioFocusChangeListener({ change ->
                if (id == generation && request != null && change < 0) onLost()
            }, Handler(Looper.getMainLooper()))
            .build()
        if (manager.requestAudioFocus(next) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        request = next
        if (route == AudioRoute.Communication) {
            ownsCommunicationMode = runCatching { manager.mode = AudioManager.MODE_IN_COMMUNICATION }.isSuccess
        }
        return true
    }

    override fun release() {
        val current = request ?: return
        request = null
        generation++
        if (ownsCommunicationMode) {
            // MODE_NORMAL relinquishes this app's request without taking ownership from other apps.
            runCatching { manager.mode = AudioManager.MODE_NORMAL }
            ownsCommunicationMode = false
        }
        manager.abandonAudioFocusRequest(current)
    }
}
