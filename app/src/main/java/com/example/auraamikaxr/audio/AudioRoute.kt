package com.example.auraamikaxr.audio

import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.MediaRecorder

internal enum class MicInput(val source: Int) {
    VOICE_COMMUNICATION(MediaRecorder.AudioSource.VOICE_COMMUNICATION),
    VOICE_RECOGNITION(MediaRecorder.AudioSource.VOICE_RECOGNITION),
    MIC(MediaRecorder.AudioSource.MIC),
}

internal enum class AudioRoute(
    val label: String,
    val usage: Int,
    val capturePolicy: Int?,
    val micInputs: List<MicInput>,
) {
    Communication(
        "communication", AudioAttributes.USAGE_VOICE_COMMUNICATION, null,
        listOf(MicInput.VOICE_COMMUNICATION, MicInput.MIC),
    ),
    MediaCapture(
        "media_capture", AudioAttributes.USAGE_MEDIA, AudioAttributes.ALLOW_CAPTURE_BY_ALL,
        listOf(MicInput.VOICE_RECOGNITION, MicInput.MIC),
    ),
}

private const val RECORDING_AUDIO_PREFERENCE = "recording_audio_mode"

internal var SharedPreferences.audioRoute: AudioRoute
    get() = if (getBoolean(RECORDING_AUDIO_PREFERENCE, false)) AudioRoute.MediaCapture else AudioRoute.Communication
    set(route) {
        edit().putBoolean(RECORDING_AUDIO_PREFERENCE, route == AudioRoute.MediaCapture).apply()
    }
