package com.example.auraamikaxr.vision

import com.example.auraamikaxr.camera.CameraCaptureException
import com.example.auraamikaxr.camera.CameraSize
import com.example.auraamikaxr.camera.JpegNormalizationException
import com.example.auraamikaxr.camera.JpegNormalizer
import com.example.auraamikaxr.camera.NormalizedJpeg
import com.example.auraamikaxr.camera.StillCamera
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.CAMERA
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.VISION
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import com.example.auraamikaxr.network.ServerEndpoint
import com.example.auraamikaxr.network.VisionFeed
import com.example.auraamikaxr.network.VisionNetworkException
import com.example.auraamikaxr.network.VisionStatus
import com.example.auraamikaxr.network.VisionTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class VisionPhase(val label: String) {
    Idle("待機"), Capturing("撮影中"), Waiting("描写待機"), Described("描写有効"), Error("エラー"),
}

internal data class CaptureSummary(
    val cameraId: String,
    val sourceSize: CameraSize,
    val sentSize: CameraSize,
    val format: String,
    val originalBytes: Int,
    val trimmedBytes: Int,
    val sentBytes: Int,
    val elapsedMs: Long,
    val warm: Boolean,
    val recompressed: Boolean,
)

internal data class VisionState(
    val permissionGranted: Boolean = false,
    val keepWarm: Boolean = false,
    val autoEnabled: Boolean = false,
    val autoActive: Boolean = false,
    val active: Boolean = false,
    val phase: VisionPhase = VisionPhase.Idle,
    val capture: CaptureSummary? = null,
    val status: VisionStatus? = null,
    val detail: String? = null,
    val awaitingHandoff: Boolean = false,
    val windowEndsAtMs: Long? = null,
)

/** Serializes window changes on the Activity dispatcher. Camera and network calls are cancellable. */
internal class VisionContextController(
    private val camera: StillCamera,
    private val normalizer: JpegNormalizer,
    private val network: VisionTransport,
    private val scope: CoroutineScope,
    private val imageDispatcher: CoroutineDispatcher,
    private val logger: DiagnosticLogger,
    private val hasCameraPermission: () -> Boolean,
    private val nowMs: () -> Long = ::visionNowMs,
) {
    private val mutableState = MutableStateFlow(VisionState())
    val state = mutableState.asStateFlow()
    private var operation: Job? = null
    private var cameraClose: Job? = null
    private var handoff: Job? = null
    private var cameraFeed: VisionFeed? = null
    private var dialogEndpoint: ServerEndpoint? = null
    private var auto: AutoRun? = null
    private var hasWarmCamera = false
    private var resumed = false
    private var destroyed = false
    private var windowId = 0L

    fun resume(permissionGranted: Boolean) {
        resumed = true
        updatePermission(permissionGranted)
        startAutoIfEligible("activity_resume")
    }

    fun updatePermission(granted: Boolean, requested: Boolean = false) {
        val wasGranted = state.value.permissionGranted
        mutableState.update { it.copy(permissionGranted = granted) }
        if (!granted && (state.value.active || requested)) {
            finish("camera_permission", VisionPhase.Error, "カメラ権限がありません。テキストのみで会話できます。")
        } else if (granted && !wasGranted) {
            startAutoIfEligible("camera_permission_ready")
        }
    }

    fun pause() {
        resumed = false
        close("activity_pause")
    }

    fun destroy(): Job {
        destroyed = true
        close("activity_destroy")
        return scope.launch {
            cameraClose?.join()
            camera.release()
        }
    }

    fun setKeepWarm(keepWarm: Boolean) {
        mutableState.update { it.copy(keepWarm = keepWarm) }
        if (!keepWarm && hasWarmCamera && auto == null) closeHardware()
    }

    fun setDialogEndpoint(endpoint: ServerEndpoint?) {
        if (dialogEndpoint == endpoint) return
        dialogEndpoint = endpoint
        if (auto != null) finish(if (endpoint == null) "dialog_disconnect" else "server_changed")
        if (endpoint != null) startAutoIfEligible("dialog_ready")
    }

    fun setAutoEnabled(enabled: Boolean) {
        if (state.value.autoEnabled == enabled) return
        mutableState.update { it.copy(autoEnabled = enabled) }
        if (state.value.active || state.value.phase == VisionPhase.Error) {
            finish(if (enabled) "auto_enabled" else "auto_disabled")
        }
        if (enabled) startAutoIfEligible("auto_enabled")
    }

    fun stopSharing() {
        mutableState.update { it.copy(autoEnabled = false) }
        finish("manual")
    }

    fun onSpeechStart() {
        val run = auto ?: return
        val latest = run.lastFinishedMs ?: return
        if (!run.capturing && run.requested == null && nowMs() - latest >= SPEECH_MIN_INTERVAL_MS) {
            run.request(CaptureTrigger.Speech)
        }
    }

    fun capture(endpoint: ServerEndpoint) {
        if (state.value.autoEnabled) {
            val run = auto
            if (run != null) run.request(CaptureTrigger.Manual)
            else startAutoIfEligible("manual_retry", CaptureTrigger.Manual)
            return
        }
        if (!resumed || destroyed || state.value.phase == VisionPhase.Capturing) return
        if (!state.value.permissionGranted) {
            updatePermission(granted = false, requested = true)
            return
        }
        val retain = state.value.keepWarm
        finish("recapture", closeCamera = !retain)
        mutableState.update { it.copy(active = true, phase = VisionPhase.Capturing, detail = null, status = null) }
        launchOperation { id ->
            val frame = captureFrame(retain, automatic = false) ?: return@launchOperation
            observe(endpoint, frame)
            if (id == windowId) close("timeout")
        }
    }

    private fun launchOperation(block: suspend (Long) -> Unit) {
        val id = windowId
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                cameraClose?.join()
                block(id)
            } catch (error: CameraCaptureException) {
                if (id == windowId) finish(error.code, VisionPhase.Error, error.message)
            } catch (error: VisionNetworkException) {
                if (id == windowId) finish(error.code, VisionPhase.Error, error.message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                if (id == windowId) finish("capture_failed", VisionPhase.Error, "撮影または画像送信に失敗しました。")
            }
        }
        operation = job
        job.start()
    }

    private suspend fun captureFrame(retain: Boolean, automatic: Boolean): CapturedFrame? {
        if (!checkPermission()) return null
        val shot = camera.capture(retain, reportSelection = !automatic)
        hasWarmCamera = retain
        if (!automatic && retain && !state.value.keepWarm) closeHardware()
        val jpeg = try {
            withContext(imageDispatcher) {
                normalizer.normalize(shot.bytes, fitForAutoVision = automatic, allowCameraTrailer = shot.format == "JPEG")
            }
        } catch (error: JpegNormalizationException) {
            logger.warn(CAMERA, "JPEG_NORMALIZATION_FAILED",
                "stage=${error.stage}, source_size=${shot.size.label}, buffer_bytes=${shot.bytes.size}, warm=${shot.warm}")
            throw CameraCaptureException("invalid_jpeg", "送信可能な JPEG を取得できませんでした。撮り直してください。")
        }
        if (!checkPermission()) return null
        val summary = CaptureSummary(
            shot.cameraId, shot.size, jpeg.size, shot.format, shot.bytes.size, jpeg.trimmedBytes,
            jpeg.bytes.size, shot.elapsedMs, shot.warm, jpeg.recompressed,
        )
        if (!automatic) {
            mutableState.update { it.copy(phase = VisionPhase.Waiting) }
            logger.info(
                CAMERA, "JPEG_NORMALIZED",
                "id=${summary.cameraId}, size=${summary.sourceSize.label}, sent_size=${summary.sentSize.label}, " +
                    "original=${summary.originalBytes}, trimmed=${summary.trimmedBytes}, bytes=${summary.sentBytes}, " +
                    "ms=${summary.elapsedMs}, warm=${summary.warm}, recompressed=${summary.recompressed}, " +
                    "camera_trailer=${jpeg.discardedNonZeroTrailer}",
            )
        }
        return CapturedFrame(jpeg, summary)
    }

    private fun startAutoIfEligible(reason: String, first: CaptureTrigger = CaptureTrigger.Periodic) {
        val endpoint = dialogEndpoint ?: return
        if (destroyed || !resumed || !state.value.autoEnabled || !state.value.permissionGranted || auto != null) return
        if (!checkPermission()) return
        val run = AutoRun()
        run.request(first)
        auto = run
        mutableState.update { it.copy(active = true, autoActive = true, phase = VisionPhase.Waiting, detail = null, status = null) }
        logger.info(VISION, "VISION_AUTO_STARTED", "reason=$reason, interval_ms=$FRAME_INTERVAL_MS")
        launchOperation {
            if (!checkPermission()) return@launchOperation
            val feed = openFeed(endpoint)
            coroutineScope {
                launch { sendAutomaticFrames(run, feed) }
                launch { pollStatus(endpoint) }
                captureAutomaticFrames(run)
            }
        }
    }

    private suspend fun captureAutomaticFrames(run: AutoRun) {
        while (true) {
            val wait = run.lastStartedMs?.let { FRAME_INTERVAL_MS - (nowMs() - it) } ?: 0L
            if (run.requested == null && wait > 0) withTimeoutOrNull(wait) { run.captureWake.receive() }
            val trigger = run.requested ?: CaptureTrigger.Periodic
            run.requested = null
            run.captureWake.tryReceive()
            run.capturing = true
            run.lastStartedMs = nowMs()
            val frame = try {
                captureFrame(retain = true, automatic = true)
            } catch (error: CameraCaptureException) {
                if (!checkPermission()) return
                if (error.code == "permission") throw error
                run.captureFailures++
                run.consecutiveFailures++
                val retry = run.consecutiveFailures < MAX_CAPTURE_FAILURES
                logger.warn(VISION, "VISION_AUTO_CAPTURE_FAILED",
                    "reason=${error.code}, consecutive=${run.consecutiveFailures}, retry=$retry")
                if (!retry) throw error
                closeHardware()
                cameraClose?.join()
                delay(CAPTURE_RETRY_MS)
                if (run.requested == null) run.requested = trigger
                continue
            } finally {
                run.capturing = false
                run.lastFinishedMs = nowMs()
            } ?: return
            if (run.consecutiveFailures > 0) {
                logger.info(VISION, "VISION_AUTO_CAPTURE_RECOVERED", "failures=${run.consecutiveFailures}")
                run.consecutiveFailures = 0
            }
            if (frame.jpeg.discardedNonZeroTrailer) run.cameraTrailers++
            run.captured++
            run.totalCaptureMs += frame.summary.elapsedMs
            run.totalBytes += frame.summary.sentBytes
            run.pending = PendingFrame(frame, trigger)
            run.sendWake.trySend(Unit)
        }
    }

    private suspend fun sendAutomaticFrames(run: AutoRun, feed: VisionFeed) {
        while (true) {
            run.sendWake.receive()
            while (run.pending != null) {
                if (!checkPermission()) return
                if (!offerPending(run, feed)) delay(SEND_RETRY_MS)
            }
        }
    }

    private fun offerPending(run: AutoRun, feed: VisionFeed): Boolean {
        val frame = run.pending ?: return true
        if (!feed.offerFrame(frame.capture.jpeg.bytes)) {
            if (!frame.blocked) run.skipped++
            frame.blocked = true
            return false
        }
        run.pending = null
        mutableState.update { it.copy(capture = frame.capture.summary) }
        run.sent[frame.trigger.ordinal]++
        if (run.sent.sum() % AUTO_SUMMARY_FRAMES == 0) {
            logger.info(VISION, "VISION_AUTO_SUMMARY", run.summary())
        }
        return true
    }

    /**
     * The gateway echoes commit before it attaches the current description to the question.
     * Keep the feed through the first Brain event for this turn, bounded by this grace and the window.
     */
    fun afterQuestion(forwardedOrFinished: Flow<Boolean>) {
        if (!state.value.active || state.value.autoEnabled || state.value.awaitingHandoff) return
        val id = windowId
        mutableState.update { it.copy(awaitingHandoff = true) }
        handoff = scope.launch {
            val forwarded = withTimeoutOrNull(QUESTION_GRACE_MS) { forwardedOrFinished.first { it } }
            if (id == windowId) close(if (forwarded == true) "question_forwarded" else "question_timeout")
        }
    }

    fun close(reason: String = "manual") = finish(reason)

    private suspend fun observe(endpoint: ServerEndpoint, frame: CapturedFrame) {
        mutableState.update { it.copy(windowEndsAtMs = nowMs() + WINDOW_MS) }
        withTimeoutOrNull(WINDOW_MS) {
            val feed = openFeed(endpoint)
            coroutineScope {
                launch {
                    var first = true
                    while (true) {
                        if (!checkPermission()) return@launch
                        if (feed.offerFrame(frame.jpeg.bytes) && first) {
                            mutableState.update { it.copy(capture = frame.summary) }
                            logger.info(VISION, "CAMERA_FRAME_SENT", "bytes=${frame.summary.sentBytes}")
                            first = false
                        }
                        delay(FRAME_INTERVAL_MS)
                    }
                }
                launch { pollStatus(endpoint) }
                awaitCancellation()
            }
        }
    }

    private suspend fun openFeed(endpoint: ServerEndpoint): VisionFeed {
        return withTimeoutOrNull(OPEN_TIMEOUT_MS) { network.openCamera(endpoint).also { cameraFeed = it } }
            ?: throw VisionNetworkException("socket_timeout", "画像送信先への接続がタイムアウトしました。")
    }

    private suspend fun pollStatus(endpoint: ServerEndpoint) {
        while (checkPermission()) {
            try {
                val status = network.status(endpoint)
                applyStatus(status)
                if (!status.enabled) {
                    finish("vlm_disabled", VisionPhase.Error, state.value.detail)
                    return
                }
            } catch (error: VisionNetworkException) {
                if (state.value.phase != VisionPhase.Error || state.value.detail != error.message) {
                    logger.warn(VISION, "VISION_POLL_ERROR", "reason=${error.code}")
                }
                mutableState.update {
                    it.copy(phase = VisionPhase.Error, detail = error.message, status = it.status?.withoutDescription())
                }
            }
            delay(POLL_INTERVAL_MS)
        }
    }

    private fun applyStatus(status: VisionStatus) {
        val descriptionReady = status.cameraClients > 0 && status.description.isNotBlank() &&
            status.descriptionAgeSeconds?.let { it <= 3.0 } == true
        val (phase, detail) = when {
            !status.enabled -> VisionPhase.Error to "OpenAmika の視覚機能が無効です。"
            status.feedConnected != true -> VisionPhase.Error to "VLM の画像フィードに接続できません。"
            descriptionReady -> VisionPhase.Described to null
            else -> VisionPhase.Waiting to null
        }
        val previous = state.value
        if (previous.phase != phase || previous.status?.feedConnected != status.feedConnected ||
            previous.status?.cameraClients != status.cameraClients
        ) {
            logger.info(VISION, "VISION_STATUS", "phase=${phase.name}, enabled=${status.enabled}, " +
                "feed_connected=${status.feedConnected}, camera_clients=${status.cameraClients}")
        }
        mutableState.update {
            it.copy(phase = phase, detail = detail, status = if (phase == VisionPhase.Described) status else status.withoutDescription())
        }
    }

    private fun finish(
        reason: String,
        phase: VisionPhase = VisionPhase.Idle,
        detail: String? = null,
        closeCamera: Boolean = true,
    ) {
        val wasActive = state.value.active
        windowId++
        auto?.let { run ->
            run.pending = null
            logger.info(VISION, "VISION_AUTO_STOPPED", "reason=$reason, ${run.summary()}")
        }
        auto = null
        handoff?.cancel()
        handoff = null
        operation?.cancel()
        operation = null
        cameraFeed?.close()
        cameraFeed = null
        if (closeCamera && (hasWarmCamera || wasActive)) closeHardware()
        if (wasActive || phase == VisionPhase.Error) {
            logger.info(VISION, "VISION_CLOSED", "reason=$reason, phase=${phase.name}")
        }
        mutableState.update {
            it.copy(active = false, autoActive = false, phase = phase, detail = detail, awaitingHandoff = false,
                status = it.status?.withoutDescription(), windowEndsAtMs = null)
        }
    }

    private fun closeHardware() {
        hasWarmCamera = false
        if (cameraClose?.isActive != true) cameraClose = scope.launch { camera.close() }
    }

    private fun checkPermission(): Boolean {
        if (hasCameraPermission()) return true
        updatePermission(granted = false, requested = true)
        return false
    }

    private fun VisionStatus.withoutDescription() = copy(description = "", descriptionAgeSeconds = null)

    private enum class CaptureTrigger { Periodic, Speech, Manual }

    private data class CapturedFrame(val jpeg: NormalizedJpeg, val summary: CaptureSummary)
    private class PendingFrame(val capture: CapturedFrame, val trigger: CaptureTrigger, var blocked: Boolean = false)

    private class AutoRun {
        val captureWake = Channel<Unit>(Channel.CONFLATED)
        val sendWake = Channel<Unit>(Channel.CONFLATED)
        var requested: CaptureTrigger? = null
        var capturing = false
        var lastStartedMs: Long? = null
        var lastFinishedMs: Long? = null
        var pending: PendingFrame? = null
        val sent = IntArray(CaptureTrigger.entries.size)
        var captured = 0
        var totalCaptureMs = 0L
        var totalBytes = 0L
        var skipped = 0
        var consecutiveFailures = 0
        var captureFailures = 0
        var cameraTrailers = 0

        fun request(trigger: CaptureTrigger) {
            requested = trigger
            captureWake.trySend(Unit)
        }

        fun summary(): String {
            val divisor = captured.coerceAtLeast(1)
            return "periodic=${sent[CaptureTrigger.Periodic.ordinal]}, speech=${sent[CaptureTrigger.Speech.ordinal]}, " +
                "manual=${sent[CaptureTrigger.Manual.ordinal]}, captured=$captured, avg_ms=${totalCaptureMs / divisor}, " +
                "avg_bytes=${totalBytes / divisor}, backpressure_skips=$skipped, " +
                "capture_failures=$captureFailures, camera_trailers=$cameraTrailers"
        }
    }

    private companion object {
        const val OPEN_TIMEOUT_MS = 5_000L
        const val QUESTION_GRACE_MS = 5_000L
        const val FRAME_INTERVAL_MS = 1_750L
        const val POLL_INTERVAL_MS = 900L
        const val SPEECH_MIN_INTERVAL_MS = 800L
        const val SEND_RETRY_MS = 150L
        const val CAPTURE_RETRY_MS = 350L
        const val MAX_CAPTURE_FAILURES = 4
        const val AUTO_SUMMARY_FRAMES = 10
    }
}

internal const val WINDOW_MS = 30_000L
internal fun visionNowMs() = System.nanoTime() / 1_000_000L
