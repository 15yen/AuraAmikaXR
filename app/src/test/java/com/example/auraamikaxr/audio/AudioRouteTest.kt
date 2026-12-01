package com.example.auraamikaxr.audio

import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.MediaRecorder
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioRouteTest {
    @Test
    fun recordingPreferenceDefaultsOffAndPersistsBothToggleValues() {
        val stored = mutableMapOf<String, Boolean>()
        val preferences = fakePreferences(stored)
        assertEquals(AudioRoute.Communication, preferences.audioRoute)
        preferences.audioRoute = AudioRoute.MediaCapture
        assertEquals(AudioRoute.MediaCapture, fakePreferences(stored).audioRoute)
        preferences.audioRoute = AudioRoute.Communication
        assertEquals(AudioRoute.Communication, fakePreferences(stored).audioRoute)
        assertEquals(listOf(false), stored.values.toList())
    }

    @Test
    fun mediaCaptureUsesCaptureEligiblePlaybackAndNormalMicSourceOrder() {
        val route = AudioRoute.MediaCapture
        assertEquals(AudioAttributes.USAGE_MEDIA, route.usage)
        assertEquals(AudioAttributes.ALLOW_CAPTURE_BY_ALL, route.capturePolicy)
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
            route.micInputs.map(MicInput::source),
        )
    }

    @Test
    fun defaultRouteKeepsExistingCommunicationUsageAndMicSourceOrder() {
        val route = AudioRoute.Communication
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, route.usage)
        assertNull(route.capturePolicy)
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC),
            route.micInputs.map(MicInput::source),
        )
    }

    private fun fakePreferences(stored: MutableMap<String, Boolean>): SharedPreferences {
        val type = SharedPreferences::class.java
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            when (method.name) {
                "getBoolean" -> stored[args[0] as String] ?: args[1]
                "edit" -> fakeEditor(stored)
                else -> error("Unexpected SharedPreferences method: ${method.name}")
            }
        })
    }

    private fun fakeEditor(stored: MutableMap<String, Boolean>): SharedPreferences.Editor {
        val type = SharedPreferences.Editor::class.java
        val pending = mutableMapOf<String, Boolean>()
        return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { editor, method, args ->
            when (method.name) {
                "putBoolean" -> {
                    pending[args[0] as String] = args[1] as Boolean
                    editor
                }
                "apply" -> stored.putAll(pending)
                else -> error("Unexpected Editor method: ${method.name}")
            }
        })
    }
}
