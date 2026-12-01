package com.example.auraamikaxr.camera

import android.os.SystemClock
import com.example.auraamikaxr.diagnostics.DiagnosticCategory.CAMERA
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal interface StillCamera {
    suspend fun capture(keepWarm: Boolean, reportSelection: Boolean = true): CameraShot
    suspend fun close()
    suspend fun release()
}

internal data class CameraShot(
    val cameraId: String,
    val size: CameraSize,
    val format: String,
    val bytes: ByteArray,
    val elapsedMs: Long,
    val warm: Boolean,
)

internal class CameraCaptureException(val code: String, message: String) : Exception(message)

internal class AndroidCameraCapture(
    private val engine: CameraBackendGateway,
    private val logger: DiagnosticLogger,
) : StillCamera {
    private val gate = Mutex()

    override suspend fun capture(keepWarm: Boolean, reportSelection: Boolean): CameraShot = withContext(Dispatchers.IO) {
        gate.withLock {
            var keepSession = false
            try {
                val cameras = when (val result = engine.enumerateCameras()) {
                    is CameraEnumerationOutcome.Success -> result.cameras
                    is CameraEnumerationOutcome.Failure ->
                        throw CameraCaptureException("enumeration", "カメラを列挙できませんでした。")
                }
                val camera = CameraSelector.selectBestCamera(cameras)
                    ?: throw CameraCaptureException("no_rgb_camera", "撮影できる RGB カメラがありません。")
                val warm = engine.openedCameraId == camera.id
                if (reportSelection || !warm) logger.info(CAMERA, "CAMERA_SELECTED", camera.formatDiagnosticLine())
                val start = SystemClock.elapsedRealtime()
                when (engine.openCamera(camera)) {
                    is CameraOpenOutcome.Success -> Unit
                    is CameraOpenOutcome.PermissionDenied ->
                        throw CameraCaptureException("permission", "カメラ権限が必要です。")
                    is CameraOpenOutcome.Failure ->
                        throw CameraCaptureException("open", "カメラを開けませんでした。")
                }
                when (val shot = engine.captureStill(camera)) {
                    is RawCaptureOutcome.Success -> CameraShot(
                        camera.id, shot.resolution, shot.outputFormatLabel, shot.jpegBytes,
                        SystemClock.elapsedRealtime() - start, warm,
                    ).also { keepSession = keepWarm }
                    is RawCaptureOutcome.Failure ->
                        throw CameraCaptureException("capture", "撮影に失敗しました。撮り直してください。")
                }
            } finally {
                if (!keepSession || !currentCoroutineContext().isActive) {
                    withContext(NonCancellable) { engine.closeCamera("still_finished") }
                }
            }
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        gate.withLock { engine.closeCamera("vision_closed") }
    }

    override suspend fun release() = withContext(Dispatchers.IO) {
        gate.withLock { engine.release() }
    }
}
