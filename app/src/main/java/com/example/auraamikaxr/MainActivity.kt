package com.example.auraamikaxr

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.xr.runtime.manifest.HEAD_TRACKING
import androidx.xr.runtime.manifest.SCENE_UNDERSTANDING_COARSE
import com.example.auraamikaxr.audio.AndroidAudioFocus
import com.example.auraamikaxr.audio.AndroidMicSource
import com.example.auraamikaxr.audio.AndroidPcmPlayer
import com.example.auraamikaxr.audio.AudioRoute
import com.example.auraamikaxr.audio.AudioSessionController
import com.example.auraamikaxr.audio.MicPhase
import com.example.auraamikaxr.audio.OpenAmikaTtsLoader
import com.example.auraamikaxr.audio.audioRoute
import com.example.auraamikaxr.avatar.AvatarController
import com.example.auraamikaxr.avatar.AvatarPhase
import com.example.auraamikaxr.avatar.AvatarWebStage
import com.example.auraamikaxr.camera.AndroidCameraCapture
import com.example.auraamikaxr.camera.AndroidJpegResizer
import com.example.auraamikaxr.camera.Camera2StillCaptureEngine
import com.example.auraamikaxr.camera.JpegNormalizer
import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.dialog.DialogController
import com.example.auraamikaxr.network.OkHttpDialogTransport
import com.example.auraamikaxr.network.OkHttpVisionTransport
import com.example.auraamikaxr.tracking.SpatialTrackingController
import com.example.auraamikaxr.ui.StepOneScreen
import com.example.auraamikaxr.ui.theme.AuraTheme
import com.example.auraamikaxr.vision.VisionContextController
import com.example.auraamikaxr.vision.VisionPhase
import com.example.auraamikaxr.xr.ActivityLifecycleState
import com.example.auraamikaxr.xr.XrSessionController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val ECHO_GATE_PREFERENCE = "mute_mic_during_tts"

class MainActivity : ComponentActivity() {
    private val logger = DiagnosticLogger()
    private val xr = XrSessionController(logger)
    private val tracking = SpatialTrackingController(logger)
    private val avatar = AvatarController(logger)
    private val avatarStage = AvatarWebStage(logger)
    private val audioPreferences by lazy { getSharedPreferences("audio", MODE_PRIVATE) }
    private val audio by lazy {
        AudioSessionController(
            lifecycleScope, Dispatchers.Main.immediate, logger, AndroidMicSource(), AndroidPcmPlayer(),
            OpenAmikaTtsLoader(), AndroidAudioFocus(getSystemService(AudioManager::class.java)),
            avatar,
            echoGateEnabled = audioPreferences.getBoolean(ECHO_GATE_PREFERENCE, true),
            initialAudioRoute = audioPreferences.audioRoute,
        )
    }
    private val dialog by lazy {
        DialogController(
            OkHttpDialogTransport(), lifecycleScope, logger, audio, avatar,
            onReadyEndpoint = { vision.setDialogEndpoint(it) },
            onSpeechStart = { vision.onSpeechStart() },
        ) { handoff ->
            val currentVision = vision.state.value
            if (!currentVision.autoEnabled) {
                if (currentVision.phase == VisionPhase.Described) vision.afterQuestion(handoff)
                else if (currentVision.active) vision.close("voice_without_vision")
            }
        }
    }
    private val visionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val vision by lazy {
        VisionContextController(
            AndroidCameraCapture(Camera2StillCaptureEngine(applicationContext, logger), logger),
            JpegNormalizer(AndroidJpegResizer), OkHttpVisionTransport(), visionScope, Dispatchers.Default, logger,
            { hasPermission(Manifest.permission.CAMERA) },
        )
    }
    private var pendingNetworkAction: ((Boolean) -> Unit)? = null
    private var pendingCameraAction: (() -> Unit)? = null
    private var pendingMicAction: (() -> Unit)? = null
    private var activityResumed = false

    private val xrPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        syncXrPermissions(hasRequested = true)
    }
    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingNetworkAction
        pendingNetworkAction = null
        logger.info(DiagnosticCategory.NETWORK, "LAN_PERMISSION_RESULT", "granted=$granted")
        action?.invoke(granted)
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vision.updatePermission(granted, requested = true)
        logger.info(DiagnosticCategory.CAMERA, "CAMERA_PERMISSION_RESULT", "granted=$granted")
        if (granted) runPendingCameraAction() else pendingCameraAction = null
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        audio.updatePermission(granted)
        logger.info(DiagnosticCategory.AUDIO, "AUDIO_MIC_PERMISSION", "granted=$granted")
        if (granted) runPendingMicAction() else pendingMicAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        xr.onActivityLifecycleEvent(ActivityLifecycleState.CREATED)
        syncXrPermissions()
        lifecycleScope.launch {
            audio.mic.collect { avatar.microphone(it.phase == MicPhase.Recording) }
        }
        lifecycleScope.launch {
            avatar.state.collectLatest { frame ->
                if (frame.phase == AvatarPhase.Thinking) {
                    delay(120_000)
                    avatar.expireThinking()
                }
            }
        }
        setContent {
            AuraTheme {
                StepOneScreen(
                    xr, tracking, dialog, vision, audio, avatar, avatarStage, logger,
                    ::requestTrackingPermissions, ::withNetworkPermission, ::withCameraPermission, ::withMicPermission,
                    ::canAccessLan,
                    ::saveEchoGatePreference,
                    ::saveRecordingAudioPreference,
                )
            }
        }
    }

    private fun saveEchoGatePreference(enabled: Boolean) {
        dialog.setEchoGateEnabled(enabled)
        audioPreferences.edit().putBoolean(ECHO_GATE_PREFERENCE, enabled).apply()
    }

    private fun saveRecordingAudioPreference(enabled: Boolean) {
        val route = if (enabled) AudioRoute.MediaCapture else AudioRoute.Communication
        audioPreferences.audioRoute = route
        audio.selectAudioRoute(route)
    }

    override fun onStart() {
        super.onStart()
        xr.onActivityLifecycleEvent(ActivityLifecycleState.STARTED)
    }

    override fun onResume() {
        super.onResume()
        syncXrPermissions()
        xr.onActivityLifecycleEvent(ActivityLifecycleState.RESUMED)
        activityResumed = true
        audio.updatePermission(hasPermission(Manifest.permission.RECORD_AUDIO))
        dialog.resume()
        vision.resume(hasPermission(Manifest.permission.CAMERA))
        runPendingCameraAction()
        runPendingMicAction()
    }

    override fun onPause() {
        activityResumed = false
        avatarStage.close()
        vision.pause()
        dialog.pause()
        xr.onActivityLifecycleEvent(ActivityLifecycleState.PAUSED)
        super.onPause()
    }

    override fun onStop() {
        xr.onActivityLifecycleEvent(ActivityLifecycleState.STOPPED)
        super.onStop()
    }

    override fun onDestroy() {
        avatarStage.close()
        pendingNetworkAction = null
        pendingCameraAction = null
        pendingMicAction = null
        vision.destroy().invokeOnCompletion { visionScope.cancel() }
        dialog.disconnect("activity_destroy")
        xr.onActivityLifecycleEvent(ActivityLifecycleState.DESTROYED)
        tracking.release()
        xr.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        xr.onWindowFocusChanged(hasFocus)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun syncXrPermissions(hasRequested: Boolean = tracking.uiState.value.permissions.hasRequestedOnce) {
        tracking.onPermissionsUpdated(
            headTrackingGranted = hasPermission(HEAD_TRACKING),
            sceneUnderstandingGranted = hasPermission(SCENE_UNDERSTANDING_COARSE),
            hasRequestedOnce = hasRequested,
        )
    }

    private fun requestTrackingPermissions() {
        syncXrPermissions()
        val missing = tracking.uiState.value.permissions.missingPermissions()
        if (missing.isNotEmpty()) {
            logger.info(DiagnosticCategory.TRACKING, "PERMISSIONS_REQUESTED", missing.joinToString())
            xrPermissions.launch(missing.toTypedArray())
        }
    }

    private fun withNetworkPermission(action: (Boolean) -> Unit) {
        if (canAccessLan()) {
            action(true)
        } else if (pendingNetworkAction == null) {
            pendingNetworkAction = action
            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }

    private fun canAccessLan(): Boolean =
        Build.VERSION.SDK_INT < 37 || hasPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)

    private fun withCameraPermission(action: () -> Unit) {
        if (pendingCameraAction != null) return
        pendingCameraAction = action
        if (hasPermission(Manifest.permission.CAMERA)) {
            vision.updatePermission(true)
            runPendingCameraAction()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun runPendingCameraAction() {
        if (!activityResumed || !hasPermission(Manifest.permission.CAMERA)) return
        val action = pendingCameraAction
        pendingCameraAction = null
        action?.invoke()
    }

    private fun withMicPermission(action: () -> Unit) {
        if (pendingMicAction != null) return
        pendingMicAction = action
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            audio.updatePermission(true)
            runPendingMicAction()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun runPendingMicAction() {
        if (!activityResumed || !hasPermission(Manifest.permission.RECORD_AUDIO)) return
        val action = pendingMicAction
        pendingMicAction = null
        action?.invoke()
    }
}
