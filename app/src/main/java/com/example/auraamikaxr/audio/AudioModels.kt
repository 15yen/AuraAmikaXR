package com.example.auraamikaxr.audio

internal data class ClipId(val turnId: String, val idx: Int) {
    val conversationId: String get() = turnId.removeSuffix("-$idx")
    val diagnostic: String get() = "turn_id=$turnId, idx=$idx"
}

internal sealed interface ClipPayload {
    val format: String
    data class Encoded(val base64: String, override val format: String) : ClipPayload
    data class Sfx(val filename: String) : ClipPayload {
        override val format: String = "wav"
    }
}

internal data class TtsClip(
    val id: ClipId,
    val payload: ClipPayload,
    val pauseMs: Long = 0,
    val kind: String? = null,
    val surfaceLast: Boolean = false,
    val emotion: String? = null,
)

internal enum class TtsAck(val eventType: String) {
    Playing("tts_playing"), Finished("tts_finished"),
}

internal enum class MicPhase { Off, Starting, Recording, Stopping }
internal enum class EchoCancellation { Unavailable, Enabled, Failed }

internal data class MicInfo(val sampleRate: Int, val aec: EchoCancellation, val source: String)

internal data class MicState(
    val permission: Boolean = false,
    val phase: MicPhase = MicPhase.Off,
    val lastCapture: MicInfo? = null,
    val error: String? = null,
)

internal data class PlaybackInfo(val id: ClipId, val format: String, val sampleRate: Int, val channels: Int)

internal data class PlaybackState(
    val queued: Int = 0,
    val playing: PlaybackInfo? = null,
    val last: PlaybackInfo? = null,
    val busy: Boolean = false,
    val errorCode: String? = null,
)

internal class AudioFailure(val code: String) : Exception(code)
