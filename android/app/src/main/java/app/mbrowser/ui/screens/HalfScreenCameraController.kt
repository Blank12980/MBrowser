package app.mbrowser.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.core.content.ContextCompat
import app.mbrowser.R
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.engine.appStr
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

private const val MAX_STILL_IMAGES = 2
private const val CAMERA_JPEG_QUALITY = 95

internal class HalfScreenCameraController(
    private val context: Context,
    initialFront: Boolean,
    initialPrivacy: CameraPrivacyConfig,
    private val onStateError: (String?) -> Unit,
    private val onCapabilitiesChanged: (hasFlash: Boolean, canSwitch: Boolean) -> Unit,
    onPhotoSaved: (Uri) -> Unit,
    private val onVideoSaved: (Uri) -> Unit,
    private val onRecordingChanged: (Boolean) -> Unit,
    storePhotoInMemory: ((ByteArray) -> Uri?)?,
    private val onReady: (Boolean) -> Unit,
    private val onCaptureFinished: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger(0)
    private val captureHelper = HalfScreenCameraCaptureHelper(
        context = context,
        storePhotoInMemory = storePhotoInMemory,
        onStateError = onStateError,
        onPhotoSaved = onPhotoSaved,
        onFinishCapture = ::finishCapture,
    )

    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var activeTextureView: TextureView? = null
    private var activeSpec: CameraSelectionInfo? = null

    private var isFront = initialFront
    private var flashMode = CameraFlashMode.OFF
    @Volatile
    private var privacyConfig = initialPrivacy
    @Volatile
    private var pendingPhotoPrivacy = initialPrivacy
    private var openedFront = false
    private var captureTimeout: Runnable? = null

    private var mediaRecorder: MediaRecorder? = null
    private var recorderSurface: Surface? = null
    private var activeVideoFile: File? = null
    private var activeVideoPrivacy: CameraPrivacyConfig = initialPrivacy
    private var isRecording = false
    private var isStoppingVideo = false
    private var recordingStartMs = 0L

    private fun ensureBgHandler(): Handler {
        val existing = bgHandler
        if (existing != null && bgThread?.isAlive == true) return existing
        val thread = HandlerThread("mbrowser-cam2").apply { start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler
        return handler
    }

    fun updateSettings(front: Boolean, flash: CameraFlashMode, privacy: CameraPrivacyConfig) {
        val lensChanged = isFront != front
        val flashChanged = flashMode != flash
        isFront = front
        flashMode = flash
        privacyConfig = privacy
        val tv = activeTextureView
        val shouldReopen = lensChanged && !isRecording && !isStoppingVideo && tv != null
        if (shouldReopen && tv.isAvailable) open(tv)
        else if (flashChanged && isRecording) updateRepeatingRecord()
    }

    @SuppressLint("MissingPermission")
    fun open(textureView: TextureView) {
        activeTextureView = textureView
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val alreadyOpen = previewSurface != null && openedFront == isFront
        if (!textureView.isAvailable || !hasPerm || alreadyOpen) return
        closeCameraOnly()
        val myGen = generation.get()
        openedFront = isFront
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return postCameraError(appStr(R.string.cam_unavailable, "Camera unavailable"))
        val spec = runCatching { chooseCameraSpec(manager, isFront, textureView.width, textureView.height) }.getOrNull()
        val surfaceTexture = textureView.surfaceTexture
        if (spec == null) {
            postCameraError(appStr(R.string.cam_not_found, "Camera module not found"))
        } else if (surfaceTexture != null) {
            activeSpec = spec
            notifyCameraCapabilities(manager, textureView, spec)
            surfaceTexture.setDefaultBufferSize(spec.previewSize.width, spec.previewSize.height)
            val pSurface = Surface(surfaceTexture).also { previewSurface = it }
            val reader = createStillImageReader(spec, myGen).also { imageReader = it }
            openCameraDevice(manager, spec.cameraId, pSurface, reader.surface, myGen)
        }
    }

    private fun postCameraError(message: String) {
        mainHandler.post { onStateError(message) }
    }

    private fun notifyCameraCapabilities(manager: CameraManager, textureView: TextureView, spec: CameraSelectionInfo) {
        val canSwitch = runCatching {
            val facings = manager.cameraIdList.map { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) }
            CameraCharacteristics.LENS_FACING_FRONT in facings && CameraCharacteristics.LENS_FACING_BACK in facings
        }.getOrDefault(false)
        val displayRot = currentDisplayRotation(context)
        mainHandler.post {
            onCapabilitiesChanged(spec.hasFlash, canSwitch)
            configurePreviewTransform(textureView, spec.previewSize, spec.sensorOrientation, displayRot)
        }
    }

    private fun createStillImageReader(spec: CameraSelectionInfo, myGen: Int): ImageReader {
        val reader = ImageReader.newInstance(spec.captureSize.width, spec.captureSize.height, ImageFormat.JPEG, MAX_STILL_IMAGES)
        reader.setOnImageAvailableListener({ r -> handleAcquiredStillImage(r, myGen) }, ensureBgHandler())
        return reader
    }

    private fun handleAcquiredStillImage(reader: ImageReader, myGen: Int) {
        val bytes = captureHelper.acquireStillImageBytes(reader)
        val (privateBytes, savedUri) = if (bytes != null) {
            captureHelper.persistStillImage(bytes, pendingPhotoPrivacy) { myGen == generation.get() }
        } else null to null
        mainHandler.post {
            captureHelper.dispatchSavedStillImage(myGen == generation.get(), privateBytes, savedUri)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraDevice(
        manager: CameraManager,
        cameraId: String,
        pSurface: Surface,
        stillSurface: Surface,
        myGen: Int,
    ) {
        try {
            manager.openCamera(
                cameraId,
                buildCameraStateCallback(myGen, pSurface, stillSurface),
                mainHandler,
            )
        } catch (t: CameraAccessException) {
            handleOpenCameraFailure(appStr(R.string.cam_start_failed, "Failed to start camera"), t.message)
        } catch (t: SecurityException) {
            handleOpenCameraFailure(appStr(R.string.cam_no_permission, "No camera permission"), t.message)
        } catch (t: IllegalArgumentException) {
            handleOpenCameraFailure(appStr(R.string.cam_invalid_params, "Invalid camera parameters"), t.message)
        }
    }

    private fun handleOpenCameraFailure(prefix: String, detail: String?) {
        closeCameraOnly()
        postCameraError("$prefix: ${detail ?: appStr(R.string.common_error, "Error")}")
    }

    private fun buildCameraStateCallback(myGen: Int, pSurface: Surface, stillSurface: Surface) =
        object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (myGen != generation.get()) {
                    camera.close()
                    return
                }
                cameraDevice = camera
                createSession(camera, pSurface, stillSurface, myGen)
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                if (myGen == generation.get()) {
                    closeCameraOnly()
                    onStateError(appStr(R.string.cam_disconnected, "Camera disconnected"))
                }
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                if (myGen == generation.get()) {
                    closeCameraOnly()
                    onStateError(appStr(R.string.cam_open_error_code, "Camera open error (%1\$d)", error))
                }
            }
        }

    private fun createSession(camera: CameraDevice, pSurface: Surface, stillSurface: Surface, myGen: Int) {
        try {
            @Suppress("DEPRECATION")
            camera.createCaptureSession(
                listOf(pSurface, stillSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (myGen != generation.get()) {
                            session.close()
                            return
                        }
                        captureSession = session
                        if (updateRepeatingPreview()) {
                            onStateError(null)
                            onReady(true)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        session.close()
                        if (myGen == generation.get()) {
                            closeCameraOnly()
                            onStateError(appStr(R.string.cam_preview_config_failed, "Failed to configure preview"))
                        }
                    }
                },
                mainHandler,
            )
        } catch (_: Exception) {
            closeCameraOnly()
            onStateError(appStr(R.string.cam_session_config_failed, "Camera session failed"))
        }
    }

    private fun applyFlashAndAe(builder: CaptureRequest.Builder, hasFlash: Boolean) {
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        if (!hasFlash) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            return
        }
        when (flashMode) {
            CameraFlashMode.OFF -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            CameraFlashMode.ON -> builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
            CameraFlashMode.AUTO -> builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH)
        }
    }

    private fun updateRepeatingPreview(): Boolean {
        val device = cameraDevice ?: return false
        val session = captureSession ?: return false
        val surface = previewSurface ?: return false
        return try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            }.build()
            session.setRepeatingRequest(request, null, mainHandler)
            true
        } catch (_: Exception) {
            closeCameraOnly()
            onStateError(appStr(R.string.cam_preview_start_failed, "Failed to start preview"))
            false
        }
    }

    private fun updateRepeatingRecord(): Boolean {
        val device = cameraDevice ?: return false
        val session = captureSession ?: return false
        val pSurface = previewSurface ?: return false
        val rSurface = recorderSurface ?: return false
        val hasFlash = activeSpec?.hasFlash == true
        return try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(pSurface)
                addTarget(rSurface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                set(
                    CaptureRequest.FLASH_MODE,
                    if (hasFlash && flashMode == CameraFlashMode.ON) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF,
                )
            }.build()
            session.setRepeatingRequest(request, null, mainHandler)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun resizePreview(view: TextureView) {
        val spec = activeSpec ?: return
        configurePreviewTransform(view, spec.previewSize, spec.sensorOrientation, currentDisplayRotation(context))
    }

    fun takePicture() {
        val device = cameraDevice
        val session = captureSession
        val stillSurface = imageReader?.surface
        val spec = activeSpec
        val blocked = isRecording || isStoppingVideo || device == null || session == null || stillSurface == null || spec == null
        if (blocked) {
            mainHandler.post { onCaptureFinished() }
            return
        }
        pendingPhotoPrivacy = privacyConfig
        try {
            val captureBuilder = checkNotNull(device).createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(checkNotNull(stillSurface))
                applyFlashAndAe(this, checkNotNull(spec).hasFlash)
                set(CaptureRequest.JPEG_ORIENTATION, computeCameraOutputOrientation(context, checkNotNull(spec)))
                set(CaptureRequest.JPEG_QUALITY, CAMERA_JPEG_QUALITY.toByte())
            }
            val timeout = Runnable {
                if (session === captureSession) {
                    closeCameraOnly()
                    onStateError(appStr(R.string.cam_no_image_returned, "Camera did not return image"))
                }
            }
            captureTimeout = timeout
            mainHandler.postDelayed(timeout, CAMERA_CAPTURE_TIMEOUT_MS)
            checkNotNull(session).capture(
                captureBuilder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                        if (s !== captureSession) return
                        onStateError(appStr(R.string.cam_capture_photo_failed, "Failed to capture photo"))
                        finishCapture()
                    }
                },
                mainHandler,
            )
        } catch (_: Throwable) {
            mainHandler.post {
                onStateError(appStr(R.string.cam_capture_photo_failed, "Failed to capture photo"))
                finishCapture()
            }
        }
    }

    fun startVideoRecording(withAudio: Boolean) {
        if (isRecording || isStoppingVideo) return
        val device = cameraDevice ?: return
        val pSurface = previewSurface ?: return
        val spec = activeSpec ?: return
        val myGen = generation.get()
        val outFile = File(captureHelper.createCaptureDirectory(), "cam_vid_${System.currentTimeMillis()}.mp4")
        val privacySnapshot = privacyConfig
        val (recorder, recSurface) = captureHelper.prepareVideoRecorder(spec, withAudio, outFile, privacySnapshot) { msg ->
            postCameraError(msg)
        } ?: return

        mediaRecorder = recorder
        recorderSurface = recSurface
        activeVideoFile = outFile
        activeVideoPrivacy = privacySnapshot
        runCatching { captureSession?.close() }
        captureSession = null
        startVideoCaptureSession(device, pSurface, recSurface, recorder, outFile, myGen)
    }

    private fun startVideoCaptureSession(
        device: CameraDevice,
        pSurface: Surface,
        recSurface: Surface,
        recorder: MediaRecorder,
        outFile: File,
        myGen: Int,
    ) {
        try {
            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(pSurface, recSurface),
                buildVideoSessionCallback(myGen, recorder, recSurface, outFile),
                mainHandler,
            )
        } catch (_: Exception) {
            cleanupRecorderObjects(recorder, recSurface, outFile)
            postCameraError(appStr(R.string.cam_video_start_error, "Failed to start recording"))
            restoreStillSession(myGen)
        }
    }

    private fun buildVideoSessionCallback(
        myGen: Int,
        recorder: MediaRecorder,
        recSurface: Surface,
        outFile: File,
    ) = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(session: CameraCaptureSession) {
            if (myGen != generation.get() || mediaRecorder !== recorder) {
                session.close()
                cleanupRecorderObjects(recorder, recSurface, outFile)
                return
            }
            captureSession = session
            if (!updateRepeatingRecord()) {
                cleanupRecorderObjects(recorder, recSurface, outFile)
                onStateError(appStr(R.string.cam_video_stream_failed, "Failed to start video stream"))
                restoreStillSession(myGen)
                return
            }
            val started = runCatching {
                recorder.start()
                true
            }.getOrDefault(false)
            if (started) {
                isRecording = true
                recordingStartMs = System.currentTimeMillis()
                onStateError(null)
                onRecordingChanged(true)
            } else {
                cleanupRecorderObjects(recorder, recSurface, outFile)
                onStateError(appStr(R.string.cam_video_start_error, "Failed to start recording"))
                restoreStillSession(myGen)
            }
        }

        override fun onConfigureFailed(session: CameraCaptureSession) {
            session.close()
            if (myGen == generation.get()) {
                cleanupRecorderObjects(recorder, recSurface, outFile)
                onStateError(appStr(R.string.cam_video_mode_unsupported, "Unsupported video mode"))
                restoreStillSession(myGen)
            }
        }
    }

    private fun cleanupRecorderObjects(recorder: MediaRecorder?, surf: Surface?, file: File?) {
        if (mediaRecorder === recorder) mediaRecorder = null
        if (recorderSurface === surf) recorderSurface = null
        if (activeVideoFile === file) activeVideoFile = null
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        runCatching { surf?.release() }
        file?.delete()
    }

    private fun restoreStillSession(expectedGen: Int) {
        if (expectedGen != generation.get()) return
        val device = cameraDevice ?: return
        val pSurface = previewSurface ?: return
        val stillSurface = imageReader?.surface ?: return
        createSession(device, pSurface, stillSurface, expectedGen)
    }

    fun stopVideoRecording(discard: Boolean = false) {
        if (!isRecording || isStoppingVideo) return
        isStoppingVideo = true
        isRecording = false

        val recorder = mediaRecorder
        val recSurf = recorderSurface
        val vidFile = activeVideoFile
        val vidPrivacy = activeVideoPrivacy
        val elapsedMs = System.currentTimeMillis() - recordingStartMs
        val myGen = generation.get()
        mediaRecorder = null
        recorderSurface = null
        activeVideoFile = null

        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null

        ensureBgHandler().post {
            finalizeStoppedVideoRecording(recorder, recSurf, vidFile, vidPrivacy, discard, elapsedMs, myGen)
        }
    }

    private fun finalizeStoppedVideoRecording(
        recorder: MediaRecorder?,
        recSurf: Surface?,
        vidFile: File?,
        vidPrivacy: CameraPrivacyConfig,
        discard: Boolean,
        elapsedMs: Long,
        myGen: Int,
    ) {
        val stopOk = runCatching {
            recorder?.stop()
            true
        }.getOrDefault(false)
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        runCatching { recSurf?.release() }

        val hasRecordedFile = vidFile != null && vidFile.isFile && vidFile.length() > 0L
        if (!discard && stopOk && hasRecordedFile) {
            val metaOk = CameraMetadataEngine.applyVideoMetadata(vidFile, vidPrivacy)
            if (!metaOk) {
                vidFile.delete()
                mainHandler.post {
                    isStoppingVideo = false
                    onRecordingChanged(false)
                    onStateError(appStr(R.string.cam_strip_video_meta_failed, "Failed to strip metadata"))
                    if (myGen == generation.get()) restoreStillSession(myGen)
                }
                return
            }
            mainHandler.post {
                isStoppingVideo = false
                onRecordingChanged(false)
                if (myGen == generation.get()) {
                    onStateError(null)
                    onVideoSaved(Uri.fromFile(vidFile))
                    restoreStillSession(myGen)
                } else vidFile.delete()
            }
        } else {
            vidFile?.delete()
            mainHandler.post {
                isStoppingVideo = false
                onRecordingChanged(false)
                if (!discard && !stopOk) {
                    val err = if (elapsedMs < CAMERA_MIN_VIDEO_MS) {
                        appStr(R.string.cam_video_too_short, "Recording is too short")
                    } else appStr(R.string.cam_save_video_failed, "Failed to save video")
                    onStateError(err)
                }
                if (myGen == generation.get()) restoreStillSession(myGen)
            }
        }
    }

    private fun finishCapture() {
        captureTimeout?.let(mainHandler::removeCallbacks)
        captureTimeout = null
        onCaptureFinished()
    }

    fun closeCameraOnly() {
        generation.incrementAndGet()
        isRecording = false
        isStoppingVideo = false
        onReady(false)
        onRecordingChanged(false)
        finishCapture()

        val recorder = mediaRecorder
        val recSurf = recorderSurface
        val vidFile = activeVideoFile
        mediaRecorder = null
        recorderSurface = null
        activeVideoFile = null
        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
        }
        runCatching { recSurf?.release() }
        vidFile?.delete()

        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { previewSurface?.release() }
        previewSurface = null
    }

    fun dispose() {
        closeCameraOnly()
        bgThread?.quitSafely()
        bgThread = null
        bgHandler = null
    }
}
