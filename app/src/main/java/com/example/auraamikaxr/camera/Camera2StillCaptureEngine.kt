package com.example.auraamikaxr.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import com.example.auraamikaxr.diagnostics.DiagnosticCategory
import com.example.auraamikaxr.diagnostics.DiagnosticLogger
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

internal sealed interface CameraEnumerationOutcome {
    data class Success(val cameras: List<CameraDeviceInfo>) : CameraEnumerationOutcome
    data class Failure(
        val reason: String,
        val throwable: Throwable? = null,
    ) : CameraEnumerationOutcome
}

internal sealed interface CameraOpenOutcome {
    data class Success(
        val cameraId: String,
        val format: CameraCaptureFormat,
        val resolution: CameraSize,
    ) : CameraOpenOutcome

    data class PermissionDenied(val reason: String) : CameraOpenOutcome

    data class Failure(
        val reason: String,
        val throwable: Throwable? = null,
    ) : CameraOpenOutcome
}

internal sealed interface RawCaptureOutcome {
    data class Success(
        val jpegBytes: ByteArray,
        val outputFormatLabel: String,
        val resolution: CameraSize,
    ) : RawCaptureOutcome

    data class Failure(
        val reason: String,
        val throwable: Throwable? = null,
    ) : RawCaptureOutcome
}

/**
 * Backend abstraction for Camera2 enumeration, open/close lifecycle, and single-frame capture so
 * [AndroidCameraCapture] can be unit-tested on the JVM without Camera2 HAL binaries.
 */
internal interface CameraBackendGateway {
    val openedCameraId: String?
    fun setUnexpectedCloseListener(listener: ((cameraId: String, reason: String) -> Unit)?)
    suspend fun enumerateCameras(): CameraEnumerationOutcome
    suspend fun openCamera(camera: CameraDeviceInfo): CameraOpenOutcome
    suspend fun captureStill(camera: CameraDeviceInfo): RawCaptureOutcome
    suspend fun closeCamera(reason: String)
    fun release()
}

/**
 * Defensive Android Camera2 engine running all callbacks on a dedicated background [HandlerThread].
 *
 * - Uses modern API 28+ (`SessionConfiguration`, `OutputConfiguration`, `Executor`) APIs cleanly
 *   for `minSdk = 34`.
 * - Only the reader listener acquires images, and releases each image before completing its capture.
 * - Guards open, session configuration, and still capture with explicit timeouts so HAL issues
 *   cannot hang or crash the XR application.
 */
internal class Camera2StillCaptureEngine(
    context: Context,
    private val logger: DiagnosticLogger,
) : CameraBackendGateway {

    private val appContext = context.applicationContext
    private val cameraManager: CameraManager? =
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

    private val threadLock = Any()
    private var handlerThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraExecutor: Executor? = null

    private val stateLock = Any()
    private val readerLock = Any()
    private var activeDevice: CameraDevice? = null
    private var activeSession: CameraCaptureSession? = null
    private var activeImageReader: ImageReader? = null
    private var activeCameraId: String? = null
    private var activeFormat: CameraCaptureFormat? = null
    private var activeResolution: CameraSize? = null

    private val pendingCaptureRef = AtomicReference<CompletableDeferred<RawCaptureOutcome>?>(null)

    @Volatile
    private var unexpectedCloseListener: ((cameraId: String, reason: String) -> Unit)? = null

    override val openedCameraId: String?
        get() = synchronized(stateLock) { activeCameraId }

    override fun setUnexpectedCloseListener(listener: ((cameraId: String, reason: String) -> Unit)?) {
        unexpectedCloseListener = listener
    }

    override suspend fun enumerateCameras(): CameraEnumerationOutcome {
        val manager = cameraManager
            ?: return CameraEnumerationOutcome.Failure("CameraManager system service unavailable")

        return try {
            val ids = manager.cameraIdList
            val discovered = ids.map { id ->
                inspectCameraDefensively(manager, id)
            }
            CameraEnumerationOutcome.Success(discovered)
        } catch (e: CameraAccessException) {
            CameraEnumerationOutcome.Failure(
                reason = "CameraAccessException(reason=${e.reason}): ${e.message ?: "(no message)"}",
                throwable = e,
            )
        } catch (e: SecurityException) {
            CameraEnumerationOutcome.Failure(
                reason = "SecurityException during camera enumeration: ${e.message ?: "(no message)"}",
                throwable = e,
            )
        } catch (t: Throwable) {
            CameraEnumerationOutcome.Failure(
                reason = "Enumeration failed: ${t::class.java.simpleName}: ${t.message ?: "(no message)"}",
                throwable = t,
            )
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun openCamera(camera: CameraDeviceInfo): CameraOpenOutcome {
        val manager = cameraManager
            ?: return CameraOpenOutcome.Failure("CameraManager system service unavailable")

        val format = camera.selectedFormat
            ?: return CameraOpenOutcome.Failure("Camera ${camera.id} has no supported capture format")
        val resolution = camera.selectedResolution
            ?: return CameraOpenOutcome.Failure("Camera ${camera.id} has no supported capture resolution")

        synchronized(stateLock) {
            if (
                activeCameraId == camera.id &&
                activeDevice != null &&
                activeSession != null &&
                activeImageReader != null &&
                activeFormat == format &&
                activeResolution == resolution
            ) {
                return CameraOpenOutcome.Success(camera.id, format, resolution)
            }
        }

        // Ensure any previously open camera/session/ImageReader is closed before opening a new one.
        closeCameraInternal(reason = "reopen_prepare", notifyUnexpected = false)

        val (handler, executor) = ensureCameraThread()
        val imageFormat = when (format) {
            CameraCaptureFormat.JPEG -> ImageFormat.JPEG
            CameraCaptureFormat.YUV_420_888 -> ImageFormat.YUV_420_888
        }

        var localReader: ImageReader? = null
        var localDevice: CameraDevice? = null
        var localSession: CameraCaptureSession? = null

        return try {
            localReader = ImageReader.newInstance(
                resolution.width,
                resolution.height,
                imageFormat,
                IMAGE_READER_MAX_IMAGES,
            ).apply {
                setOnImageAvailableListener(
                    { reader -> handleImageAvailable(reader) },
                    handler,
                )
            }

            localDevice = openCameraDeviceWithTimeout(
                manager = manager,
                cameraId = camera.id,
                executor = executor,
            )

            localSession = createCaptureSessionWithTimeout(
                device = localDevice,
                imageReader = localReader,
                executor = executor,
            )

            synchronized(stateLock) {
                activeDevice = localDevice
                activeSession = localSession
                activeImageReader = localReader
                activeCameraId = camera.id
                activeFormat = format
                activeResolution = resolution
            }

            CameraOpenOutcome.Success(
                cameraId = camera.id,
                format = format,
                resolution = resolution,
            )
        } catch (e: SecurityException) {
            closeResourcesQuietly(localSession, localDevice, localReader)
            CameraOpenOutcome.PermissionDenied(
                e.message ?: "CAMERA permission denied by OS",
            )
        } catch (e: TimeoutCancellationException) {
            closeResourcesQuietly(localSession, localDevice, localReader)
            CameraOpenOutcome.Failure(
                reason = "Camera ${camera.id} open/session timed out (${OPEN_TIMEOUT_MS}ms)",
                throwable = e,
            )
        } catch (e: CameraAccessException) {
            closeResourcesQuietly(localSession, localDevice, localReader)
            CameraOpenOutcome.Failure(
                reason = "CameraAccessException(reason=${e.reason}): ${e.message ?: "(no message)"}",
                throwable = e,
            )
        } catch (ce: CancellationException) {
            closeResourcesQuietly(localSession, localDevice, localReader)
            throw ce
        } catch (t: Throwable) {
            closeResourcesQuietly(localSession, localDevice, localReader)
            CameraOpenOutcome.Failure(
                reason = "Open failed: ${t::class.java.simpleName}: ${t.message ?: "(no message)"}",
                throwable = t,
            )
        }
    }

    override suspend fun captureStill(camera: CameraDeviceInfo): RawCaptureOutcome {
        val (device, session, reader) = synchronized(stateLock) {
            if (activeCameraId != camera.id) {
                return RawCaptureOutcome.Failure("Camera ${camera.id} is not currently open")
            }
            Triple(activeDevice, activeSession, activeImageReader)
        }

        if (device == null || session == null || reader == null) {
            return RawCaptureOutcome.Failure("Camera2 session/device/ImageReader unavailable")
        }

        val (_, executor) = ensureCameraThread()

        val captureDeferred = CompletableDeferred<RawCaptureOutcome>()
        synchronized(stateLock) {
            if (activeImageReader !== reader || !pendingCaptureRef.compareAndSet(null, captureDeferred)) {
                return RawCaptureOutcome.Failure("Camera2 session unavailable or still capture already pending")
            }
        }

        return try {
            val requestBuilder = createStillRequestBuilderDefensively(device, camera.id)
            requestBuilder.addTarget(reader.surface)

            val captureCallback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: CaptureFailure,
                ) {
                    val reason = when (failure.reason) {
                        CaptureFailure.REASON_ERROR -> "REASON_ERROR"
                        CaptureFailure.REASON_FLUSHED -> "REASON_FLUSHED"
                        else -> "REASON_${failure.reason}"
                    }
                    captureDeferred.complete(
                        RawCaptureOutcome.Failure("Camera2 onCaptureFailed ($reason)"),
                    )
                }

                override fun onCaptureSequenceAborted(
                    session: CameraCaptureSession,
                    sequenceId: Int,
                ) {
                    captureDeferred.complete(
                        RawCaptureOutcome.Failure("Camera2 capture sequence aborted (seq=$sequenceId)"),
                    )
                }
            }

            session.captureSingleRequest(requestBuilder.build(), executor, captureCallback)

            withTimeout(CAPTURE_TIMEOUT_MS) {
                captureDeferred.await()
            }
        } catch (e: TimeoutCancellationException) {
            RawCaptureOutcome.Failure(
                reason = "Still capture timed out after ${CAPTURE_TIMEOUT_MS}ms (camera=${camera.id})",
                throwable = e,
            )
        } catch (e: CameraAccessException) {
            RawCaptureOutcome.Failure(
                reason = "CameraAccessException(reason=${e.reason}): ${e.message ?: "(no message)"}",
                throwable = e,
            )
        } catch (e: IllegalStateException) {
            RawCaptureOutcome.Failure(
                reason = "IllegalStateException during capture: ${e.message ?: "(no message)"}",
                throwable = e,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            RawCaptureOutcome.Failure(
                reason = "Capture failed: ${t::class.java.simpleName}: ${t.message ?: "(no message)"}",
                throwable = t,
            )
        } finally {
            pendingCaptureRef.compareAndSet(captureDeferred, null)
        }
    }

    override suspend fun closeCamera(reason: String) {
        closeCameraInternal(reason = reason, notifyUnexpected = false)
    }

    override fun release() {
        closeCameraInternal(reason = "engine_release", notifyUnexpected = false)
        synchronized(threadLock) {
            handlerThread?.quitSafely()
            handlerThread = null
            cameraHandler = null
            cameraExecutor = null
        }
    }

    private fun inspectCameraDefensively(
        manager: CameraManager,
        cameraId: String,
    ): CameraDeviceInfo {
        return try {
            val chars = manager.getCameraCharacteristics(cameraId)
            val lensFacing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> CameraLensFacing.BACK
                CameraCharacteristics.LENS_FACING_FRONT -> CameraLensFacing.FRONT
                CameraCharacteristics.LENS_FACING_EXTERNAL -> CameraLensFacing.EXTERNAL
                else -> CameraLensFacing.UNKNOWN
            }
            val hardwareLevel = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> CameraHardwareLevel.LEVEL_3
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> CameraHardwareLevel.FULL
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> CameraHardwareLevel.LIMITED
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> CameraHardwareLevel.EXTERNAL
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> CameraHardwareLevel.LEGACY
                else -> CameraHardwareLevel.UNKNOWN
            }
            val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?: IntArray(0)
            val isBackwardCompatible = capabilities.contains(
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE,
            )
            val isMonochrome = capabilities.contains(
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME,
            )
            val supportsDepthOutput = capabilities.contains(
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT,
            )

            val streamConfigMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = streamConfigMap
                ?.getOutputSizes(ImageFormat.JPEG)
                ?.map { CameraSize(it.width, it.height) }
                .orEmpty()
            val yuvSizes = streamConfigMap
                ?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.map { CameraSize(it.width, it.height) }
                .orEmpty()

            CameraSelector.evaluate(
                CameraDeviceInfo(
                    id = cameraId,
                    lensFacing = lensFacing,
                    hardwareLevel = hardwareLevel,
                    sensorOrientation = sensorOrientation,
                    isBackwardCompatible = isBackwardCompatible,
                    isMonochrome = isMonochrome,
                    supportsDepthOutput = supportsDepthOutput,
                    jpegSizes = jpegSizes,
                    yuv420Sizes = yuvSizes,
                ),
            )
        } catch (t: Throwable) {
            CameraSelector.evaluate(
                CameraDeviceInfo(
                    id = cameraId,
                    lensFacing = CameraLensFacing.UNKNOWN,
                    hardwareLevel = CameraHardwareLevel.UNKNOWN,
                    isBackwardCompatible = false,
                    enumerationError = "${t::class.java.simpleName}: ${t.message ?: "(no message)"}",
                ),
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun openCameraDeviceWithTimeout(
        manager: CameraManager,
        cameraId: String,
        executor: Executor,
    ): CameraDevice {
        return withTimeout(OPEN_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val stateCallback = object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (cont.isActive) {
                            cont.resume(camera) { _, value, _ -> value.close() }
                        } else {
                            // Timed out or cancelled before callback arrived: close immediately to avoid leak.
                            try {
                                camera.close()
                            } catch (_: Throwable) {
                            }
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        val reason = "Camera $cameraId disconnected by system"
                        if (cont.isActive) {
                            try {
                                camera.close()
                            } catch (_: Throwable) {
                            }
                            cont.resumeWith(Result.failure(IllegalStateException(reason)))
                        } else {
                            handleUnexpectedDeviceDrop(camera, reason)
                        }
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        val errorName = describeCameraDeviceError(error)
                        val reason = "Camera $cameraId onError($errorName/$error)"
                        if (cont.isActive) {
                            try {
                                camera.close()
                            } catch (_: Throwable) {
                            }
                            cont.resumeWith(Result.failure(IllegalStateException(reason)))
                        } else {
                            handleUnexpectedDeviceDrop(camera, reason)
                        }
                    }
                }

                try {
                    manager.openCamera(cameraId, executor, stateCallback)
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(t))
                    }
                }
            }
        }
    }

    private suspend fun createCaptureSessionWithTimeout(
        device: CameraDevice,
        imageReader: ImageReader,
        executor: Executor,
    ): CameraCaptureSession {
        return withTimeout(SESSION_CONFIG_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val stateCallback = object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cont.isActive) {
                            cont.resume(session) { _, value, _ -> value.close() }
                        } else {
                            try {
                                session.close()
                            } catch (_: Throwable) {
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (cont.isActive) {
                            cont.resumeWith(
                                Result.failure(
                                    IllegalStateException("CameraCaptureSession onConfigureFailed"),
                                ),
                            )
                        }
                    }
                }

                try {
                    val outputConfig = OutputConfiguration(imageReader.surface)
                    val sessionConfig = SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        listOf(outputConfig),
                        executor,
                        stateCallback,
                    )
                    device.createCaptureSession(sessionConfig)
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(t))
                    }
                }
            }
        }
    }

    private fun createStillRequestBuilderDefensively(
        device: CameraDevice,
        cameraId: String,
    ): CaptureRequest.Builder {
        val builder = try {
            device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        } catch (t: Throwable) {
            logger.warn(
                category = DiagnosticCategory.CAMERA,
                event = "STILL_TEMPLATE_FALLBACK",
                details = "camera=$cameraId, falling back to TEMPLATE_PREVIEW",
                throwable = t,
            )
            device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        }

        // Apply standard AE/AF hints defensively; some XR/external cameras have fixed focus/exposure.
        try {
            val chars = cameraManager?.getCameraCharacteristics(cameraId)
            val aeModes = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
            if (aeModes != null && aeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON)) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }
            val afModes = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            if (afModes != null) {
                when {
                    afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) -> {
                        builder.set(
                            CaptureRequest.CONTROL_AF_MODE,
                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                        )
                    }
                    afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) -> {
                        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    }
                }
            }
        } catch (_: Throwable) {
            // Keep default template parameters if characteristics query fails.
        }
        return builder
    }

    private fun handleImageAvailable(reader: ImageReader) {
        val delivery = synchronized(readerLock) {
            var pending: CompletableDeferred<RawCaptureOutcome>? = null
            val outcome = try {
                val image = reader.acquireNextImage() ?: return
                image.use {
                    pending = takePendingCapture(reader) ?: return
                    readImage(it)
                }
            } catch (error: Exception) {
                if (pending == null) pending = takePendingCapture(reader)
                RawCaptureOutcome.Failure("Image acquisition/conversion failed: ${error::class.java.simpleName}", error)
            }
            pending?.let { it to outcome }
        }
        delivery?.let { (pending, outcome) -> pending.complete(outcome) }
    }

    private fun readImage(image: Image): RawCaptureOutcome {
        val resolution = CameraSize(image.width, image.height)
        return when (image.format) {
            ImageFormat.JPEG -> RawCaptureOutcome.Success(
                jpegBytes = YuvToNv21Converter.extractPlaneBytes(image.planes[0].buffer),
                outputFormatLabel = "JPEG",
                resolution = resolution,
            )
            ImageFormat.YUV_420_888 -> {
                val (y, u, v) = image.planes
                val nv21 = YuvToNv21Converter.packYuv420888ToNv21(
                    width = image.width,
                    height = image.height,
                    yBytes = YuvToNv21Converter.extractPlaneBytes(y.buffer),
                    yRowStride = y.rowStride,
                    yPixelStride = y.pixelStride,
                    uBytes = YuvToNv21Converter.extractPlaneBytes(u.buffer),
                    uRowStride = u.rowStride,
                    uPixelStride = u.pixelStride,
                    vBytes = YuvToNv21Converter.extractPlaneBytes(v.buffer),
                    vRowStride = v.rowStride,
                    vPixelStride = v.pixelStride,
                )
                val output = ByteArrayOutputStream()
                val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
                check(yuv.compressToJpeg(Rect(0, 0, image.width, image.height), 90, output))
                RawCaptureOutcome.Success(output.toByteArray(), "YUV_420_888->JPEG", resolution)
            }
            else -> RawCaptureOutcome.Failure("Unsupported ImageReader format: ${image.format}")
        }
    }

    private fun handleUnexpectedDeviceDrop(camera: CameraDevice, reason: String) {
        if (!closeCameraInternal(reason, notifyUnexpected = true, expectedDevice = camera)) return
        logger.error(
            category = DiagnosticCategory.CAMERA,
            event = "CAMERA_UNEXPECTED_DROP",
            details = "camera=${camera.id}, reason=$reason",
        )
    }

    private fun takePendingCapture(reader: ImageReader): CompletableDeferred<RawCaptureOutcome>? =
        synchronized(stateLock) {
            if (activeImageReader === reader) pendingCaptureRef.getAndSet(null) else null
        }

    private fun closeCameraInternal(reason: String, notifyUnexpected: Boolean, expectedDevice: CameraDevice? = null): Boolean {
        val pending: CompletableDeferred<RawCaptureOutcome>?
        val droppedCameraId: String?
        val sessionToClose: CameraCaptureSession?
        val deviceToClose: CameraDevice?
        val readerToClose: ImageReader?

        synchronized(stateLock) {
            if (expectedDevice != null && activeDevice !== expectedDevice) return false
            pending = pendingCaptureRef.getAndSet(null)
            droppedCameraId = activeCameraId
            sessionToClose = activeSession
            deviceToClose = activeDevice
            readerToClose = activeImageReader
            activeSession = null
            activeDevice = null
            activeImageReader = null
            activeCameraId = null
            activeFormat = null
            activeResolution = null
        }

        closeResourcesQuietly(sessionToClose, deviceToClose, readerToClose)
        pending?.complete(RawCaptureOutcome.Failure("Camera closed while capturing ($reason)"))

        if (notifyUnexpected && droppedCameraId != null) {
            unexpectedCloseListener?.invoke(droppedCameraId, reason)
        }
        return true
    }

    private fun closeResourcesQuietly(
        session: CameraCaptureSession?,
        device: CameraDevice?,
        reader: ImageReader?,
    ) {
        if (session != null) {
            try {
                session.close()
            } catch (_: Throwable) {
            }
        }
        if (device != null) {
            try {
                device.close()
            } catch (_: Throwable) {
            }
        }
        if (reader != null) {
            synchronized(readerLock) {
                runCatching { reader.setOnImageAvailableListener(null, null) }
                runCatching { reader.close() }
            }
        }
    }

    private fun ensureCameraThread(): Pair<Handler, Executor> {
        synchronized(threadLock) {
            val existingThread = handlerThread
            val existingHandler = cameraHandler
            val existingExecutor = cameraExecutor
            if (existingThread != null && existingThread.isAlive && existingHandler != null && existingExecutor != null) {
                return existingHandler to existingExecutor
            }
            val newThread = HandlerThread("AuraCamera2Thread").apply { start() }
            val newHandler = Handler(newThread.looper)
            val newExecutor = Executor { command -> newHandler.post(command) }
            handlerThread = newThread
            cameraHandler = newHandler
            cameraExecutor = newExecutor
            return newHandler to newExecutor
        }
    }

    private fun describeCameraDeviceError(errorCode: Int): String = when (errorCode) {
        CameraDevice.StateCallback.ERROR_CAMERA_IN_USE -> "ERROR_CAMERA_IN_USE"
        CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE -> "ERROR_MAX_CAMERAS_IN_USE"
        CameraDevice.StateCallback.ERROR_CAMERA_DISABLED -> "ERROR_CAMERA_DISABLED"
        CameraDevice.StateCallback.ERROR_CAMERA_DEVICE -> "ERROR_CAMERA_DEVICE"
        CameraDevice.StateCallback.ERROR_CAMERA_SERVICE -> "ERROR_CAMERA_SERVICE"
        else -> "ERROR_UNKNOWN"
    }

    companion object {
        private const val IMAGE_READER_MAX_IMAGES: Int = 2
        private const val OPEN_TIMEOUT_MS: Long = 5_000L
        private const val SESSION_CONFIG_TIMEOUT_MS: Long = 5_000L
        private const val CAPTURE_TIMEOUT_MS: Long = 6_000L
    }
}
