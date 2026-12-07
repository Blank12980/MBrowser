@file:OptIn(ExperimentalFoundationApi::class)

package app.mbrowser.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

enum class CameraFlashMode { OFF, ON, AUTO }

enum class CameraCaptureMode { PHOTO, VIDEO }

data class CameraCapturedMedia(
    val uri: Uri,
    val isVideo: Boolean = false,
)

private data class CameraSelectionInfo(
    val cameraId: String,
    val facing: Int,
    val sensorOrientation: Int,
    val hasFlash: Boolean,
    val previewSize: Size,
    val captureSize: Size,
    val videoSize: Size,
)

private const val CAPTURE_TIMEOUT_MS = 8_000L
private const val MIN_VIDEO_MS = 800L
private const val THUMB_MAX_DIM_PX = 240
private const val RIGHT_ANGLE_DEG = 90
private const val STRAIGHT_ANGLE_DEG = 180f
private const val FULL_CIRCLE_DEG = 360
private const val ROTATION_QUARTER_OFFSET = 2
private const val DEFAULT_PREVIEW_W = 1280
private const val DEFAULT_PREVIEW_H = 960
private const val HD_MIN_DIM = 720
private const val DEFAULT_VIDEO_W = 1280
private const val DEFAULT_VIDEO_H = 720

private fun currentDisplayRotation(context: Context): Int {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { context.display.rotation }.getOrNull() ?: Surface.ROTATION_0
    } else {
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }
}

private fun findCameraIdAndChars(
    manager: CameraManager,
    preferFront: Boolean,
): Pair<String, CameraCharacteristics>? {
    val targetFacing = if (preferFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
    val pairs = manager.cameraIdList.mapNotNull { id ->
        runCatching { id to manager.getCameraCharacteristics(id) }.getOrNull()
    }
    return pairs.firstOrNull { (_, chars) -> chars.get(CameraCharacteristics.LENS_FACING) == targetFacing }
        ?: pairs.firstOrNull()
}

private fun choosePreviewSize(outputSizes: List<Size>, sensorRotated: Boolean, targetRatio: Float): Size {
    val previewCandidates = outputSizes
        .filter { it.width <= 1920 && it.height <= 1920 && minOf(it.width, it.height) >= 480 }
        .ifEmpty { outputSizes }
    return previewCandidates.minByOrNull { sz ->
        val visualRatio = if (sensorRotated) sz.height.toFloat() / sz.width else sz.width.toFloat() / sz.height
        val ratioDiff = abs(visualRatio - targetRatio)
        val resPenalty = if (minOf(sz.width, sz.height) >= HD_MIN_DIM) 0f else 1f
        ratioDiff + resPenalty
    } ?: Size(DEFAULT_PREVIEW_W, DEFAULT_PREVIEW_H)
}

private fun chooseVideoSize(recorderSizes: List<Size>, previewSize: Size): Size {
    val previewRatio = previewSize.width.toFloat() / previewSize.height.coerceAtLeast(1)
    val videoCandidates = recorderSizes.filter {
        it.width <= 1920 && it.height <= 1080 && minOf(it.width, it.height) >= 480
    }.ifEmpty { recorderSizes.filter { it.width <= 1920 && it.height <= 1080 } }
        .ifEmpty { recorderSizes }
    return videoCandidates.maxWithOrNull(
        compareBy<Size> { if (minOf(it.width, it.height) >= HD_MIN_DIM) 1 else 0 }
            .thenBy { -abs(it.width.toFloat() / it.height.coerceAtLeast(1) - previewRatio) }
            .thenBy { it.width.toLong() * it.height.toLong() }
    ) ?: Size(DEFAULT_VIDEO_W, DEFAULT_VIDEO_H)
}

private fun chooseCameraSpec(
    manager: CameraManager,
    preferFront: Boolean,
    viewWidth: Int,
    viewHeight: Int,
): CameraSelectionInfo? {
    val (chosenId, chars) = findCameraIdAndChars(manager, preferFront) ?: return null
    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
    val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: RIGHT_ANGLE_DEG
    val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK
    val sensorRotated = sensorOrientation == RIGHT_ANGLE_DEG || sensorOrientation == 270
    val targetRatio = if (viewWidth > 0 && viewHeight > 0) viewWidth.toFloat() / viewHeight.toFloat() else 0.8f
    val previewSize = choosePreviewSize(map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty(), sensorRotated, targetRatio)
    val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
    val captureSize = jpegSizes.filter { it.width.toLong() * it.height.toLong() <= 16_000_000L }
        .ifEmpty { jpegSizes }
        .maxByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(1920, 1440)
    val videoSize = chooseVideoSize(map.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty(), previewSize)
    return CameraSelectionInfo(
        cameraId = chosenId,
        facing = facing,
        sensorOrientation = sensorOrientation,
        hasFlash = hasFlash,
        previewSize = previewSize,
        captureSize = captureSize,
        videoSize = videoSize,
    )
}

private fun configurePreviewTransform(
    textureView: TextureView,
    previewSize: Size,
    sensorOrientation: Int,
    displayRotation: Int,
) {
    val viewWidth = textureView.width
    val viewHeight = textureView.height
    if (viewWidth <= 0 || viewHeight <= 0) return

    val matrix = Matrix()
    val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
    val centerX = viewRect.centerX()
    val centerY = viewRect.centerY()

    if (displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270) {
        val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        val scale = maxOf(
            viewHeight.toFloat() / previewSize.height.toFloat(),
            viewWidth.toFloat() / previewSize.width.toFloat(),
        )
        matrix.postScale(scale, scale, centerX, centerY)
        matrix.postRotate((RIGHT_ANGLE_DEG * (displayRotation - ROTATION_QUARTER_OFFSET)).toFloat(), centerX, centerY)
    } else {
        val sensorRotated = sensorOrientation == 90 || sensorOrientation == 270
        val visualW = if (sensorRotated) previewSize.height.toFloat() else previewSize.width.toFloat()
        val visualH = if (sensorRotated) previewSize.width.toFloat() else previewSize.height.toFloat()
        val ratioView = viewWidth.toFloat() / viewHeight.toFloat()
        val ratioPreview = visualW / visualH
        val scaleX: Float
        val scaleY: Float
        if (ratioPreview > ratioView) {
            scaleX = ratioPreview / ratioView
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = ratioView / ratioPreview
        }
        matrix.setScale(scaleX, scaleY, centerX, centerY)
        if (displayRotation == Surface.ROTATION_180) {
            matrix.postRotate(STRAIGHT_ANGLE_DEG, centerX, centerY)
        }
    }
    textureView.setTransform(matrix)
}

private class HalfScreenCameraController(
    private val context: Context,
    initialFront: Boolean,
    initialPrivacy: CameraPrivacyConfig,
    private val onStateError: (String?) -> Unit,
    private val onCapabilitiesChanged: (hasFlash: Boolean, canSwitch: Boolean) -> Unit,
    private val onPhotoSaved: (Uri) -> Unit,
    private val onVideoSaved: (Uri) -> Unit,
    private val onRecordingChanged: (Boolean) -> Unit,
    private val storePhotoInMemory: ((ByteArray) -> Uri?)?,
    private val onReady: (Boolean) -> Unit,
    private val onCaptureFinished: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger(0)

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

    private fun computeOutputOrientation(spec: CameraSelectionInfo): Int {
        val dispRot = currentDisplayRotation(context)
        val rotDeg = when (dispRot) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (spec.facing == CameraCharacteristics.LENS_FACING_FRONT) {
            (spec.sensorOrientation + rotDeg) % FULL_CIRCLE_DEG
        } else {
            (spec.sensorOrientation - rotDeg + FULL_CIRCLE_DEG) % FULL_CIRCLE_DEG
        }
    }

    private fun createCaptureDirectory(): File {
        val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 2 * 3600_000L
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        return dir
    }

    fun updateSettings(front: Boolean, flash: CameraFlashMode, privacy: CameraPrivacyConfig) {
        val lensChanged = isFront != front
        val flashChanged = flashMode != flash
        isFront = front
        flashMode = flash
        privacyConfig = privacy
        val tv = activeTextureView
        val shouldReopen = lensChanged && !isRecording && !isStoppingVideo && tv != null
        if (shouldReopen && tv.isAvailable) {
            open(tv)
        } else if (flashChanged && isRecording) {
            updateRepeatingRecord()
        }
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
            ?: return postCameraError("Камера недоступна на этом устройстве")
        val spec = runCatching { chooseCameraSpec(manager, isFront, textureView.width, textureView.height) }.getOrNull()
        val surfaceTexture = textureView.surfaceTexture
        if (spec == null) {
            postCameraError("Не найден модуль камеры")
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
        val reader = ImageReader.newInstance(spec.captureSize.width, spec.captureSize.height, ImageFormat.JPEG, 2)
        reader.setOnImageAvailableListener({ r -> handleAcquiredStillImage(r, myGen) }, ensureBgHandler())
        return reader
    }

    private fun handleAcquiredStillImage(reader: ImageReader, myGen: Int) {
        val img = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        val photoPrivacy = pendingPhotoPrivacy
        var privateBytes: ByteArray? = null
        var savedUri: Uri? = null
        try {
            val buf = img.planes.firstOrNull()?.buffer
            if (buf != null) {
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                if (storePhotoInMemory != null) {
                    privateBytes = CameraMetadataEngine.sanitizeJpegBytes(bytes, photoPrivacy.copy(stripDeviceMetadata = true))
                } else if (myGen == generation.get()) {
                    val out = File(createCaptureDirectory(), "cam_${System.currentTimeMillis()}.jpg")
                    out.writeBytes(bytes)
                    if (out.isFile && out.length() > 0L) {
                        CameraMetadataEngine.applyPhotoMetadataToFile(out, photoPrivacy)
                        savedUri = Uri.fromFile(out)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            img.close()
        }
        mainHandler.post { dispatchSavedStillImage(myGen, privateBytes, savedUri) }
    }

    private fun dispatchSavedStillImage(myGen: Int, privateBytes: ByteArray?, savedUri: Uri?) {
        if (myGen != generation.get()) {
            savedUri?.path?.let { File(it).delete() }
            return
        }
        val uri = privateBytes?.let { storePhotoInMemory?.invoke(it) } ?: savedUri
        if (uri != null) {
            onStateError(null)
            onPhotoSaved(uri)
        } else {
            onStateError("Не удалось сохранить снимок")
        }
        finishCapture()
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
                            onStateError("Камера отключилась")
                        }
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (myGen == generation.get()) {
                            closeCameraOnly()
                            onStateError("Ошибка открытия камеры ($error)")
                        }
                    }
                },
                mainHandler,
            )
        } catch (t: CameraAccessException) {
            closeCameraOnly()
            postCameraError("Не удалось запустить камеру: ${t.message ?: "ошибка"}")
        } catch (t: SecurityException) {
            closeCameraOnly()
            postCameraError("Нет доступа к камере: ${t.message ?: "ошибка"}")
        } catch (t: IllegalArgumentException) {
            closeCameraOnly()
            postCameraError("Некорректные параметры камеры: ${t.message ?: "ошибка"}")
        }
    }

    private fun createSession(
        camera: CameraDevice,
        pSurface: Surface,
        stillSurface: Surface,
        myGen: Int,
    ) {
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
                            onStateError("Не удалось настроить предпросмотр камеры")
                        }
                    }
                },
                mainHandler,
            )
        } catch (_: Exception) {
            closeCameraOnly()
            onStateError("Ошибка настройки сессии камеры")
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
            CameraFlashMode.ON -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
            }
            CameraFlashMode.AUTO -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH)
            }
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
            onStateError("Не удалось запустить предпросмотр камеры")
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
        if (isRecording || isStoppingVideo) {
            mainHandler.post { onCaptureFinished() }
            return
        }
        val device = cameraDevice ?: run {
            mainHandler.post { onCaptureFinished() }
            return
        }
        val session = captureSession ?: run {
            mainHandler.post { onCaptureFinished() }
            return
        }
        val stillSurface = imageReader?.surface ?: run {
            mainHandler.post { onCaptureFinished() }
            return
        }
        val spec = activeSpec ?: run {
            mainHandler.post { onCaptureFinished() }
            return
        }
        pendingPhotoPrivacy = privacyConfig
        try {
            val jpegOrientation = computeOutputOrientation(spec)
            val captureBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(stillSurface)
                applyFlashAndAe(this, spec.hasFlash)
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
                set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            }
            val timeout = Runnable {
                if (session === captureSession) {
                    closeCameraOnly()
                    onStateError("Камера не вернула снимок")
                }
            }
            captureTimeout = timeout
            mainHandler.postDelayed(timeout, CAPTURE_TIMEOUT_MS)
            session.capture(
                captureBuilder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure,
                    ) {
                        if (session !== captureSession) return
                        onStateError("Не удалось сделать фото")
                        finishCapture()
                    }
                },
                mainHandler,
            )
        } catch (_: Throwable) {
            mainHandler.post {
                onStateError("Не удалось сделать фото")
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
        val outFile = File(createCaptureDirectory(), "cam_vid_${System.currentTimeMillis()}.mp4")
        val privacySnapshot = privacyConfig
        val (recorder, recSurface) = prepareVideoRecorder(spec, withAudio, outFile, privacySnapshot) ?: return

        mediaRecorder = recorder
        recorderSurface = recSurface
        activeVideoFile = outFile
        activeVideoPrivacy = privacySnapshot
        runCatching { captureSession?.close() }
        captureSession = null
        startVideoCaptureSession(device, pSurface, recSurface, recorder, outFile, myGen)
    }

    private fun prepareVideoRecorder(
        spec: CameraSelectionInfo,
        withAudio: Boolean,
        outFile: File,
        privacySnapshot: CameraPrivacyConfig,
    ): Pair<MediaRecorder, Surface>? {
        val orientationHint = computeOutputOrientation(spec)
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        val recSurface = runCatching {
            if (withAudio) recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setOutputFile(outFile.absolutePath)
            recorder.setVideoEncodingBitRate(6_000_000)
            recorder.setVideoFrameRate(30)
            recorder.setVideoSize(spec.videoSize.width, spec.videoSize.height)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (withAudio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(128_000)
                recorder.setAudioSamplingRate(44_100)
            }
            recorder.setOrientationHint(orientationHint)
            CameraMetadataEngine.resolveEffectiveLocation(privacySnapshot)?.let { loc ->
                recorder.setLocation(loc.latitude.toFloat(), loc.longitude.toFloat())
            }
            recorder.prepare()
            recorder.surface
        }.getOrNull()
        if (recSurface == null) {
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
            outFile.delete()
            mainHandler.post { onStateError("Не удалось подготовить запись видео") }
            return null
        }
        return recorder to recSurface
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
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (myGen != generation.get() || mediaRecorder !== recorder) {
                            session.close()
                            cleanupRecorderObjects(recorder, recSurface, outFile)
                            return
                        }
                        captureSession = session
                        if (!updateRepeatingRecord()) {
                            cleanupRecorderObjects(recorder, recSurface, outFile)
                            onStateError("Не удалось запустить видеопоток")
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
                            onStateError("Не удалось начать запись видео")
                            restoreStillSession(myGen)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        session.close()
                        if (myGen == generation.get()) {
                            cleanupRecorderObjects(recorder, recSurface, outFile)
                            onStateError("Камера не поддерживает этот режим видео")
                            restoreStillSession(myGen)
                        }
                    }
                },
                mainHandler,
            )
        } catch (_: Exception) {
            cleanupRecorderObjects(recorder, recSurface, outFile)
            mainHandler.post { onStateError("Ошибка запуска записи видео") }
            restoreStillSession(myGen)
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

        val handler = ensureBgHandler()
        handler.post {
            val stopOk = runCatching {
                recorder?.stop()
                true
            }.getOrDefault(false)
            runCatching { recorder?.reset() }
            runCatching { recorder?.release() }
            runCatching { recSurf?.release() }

            val hasRecordedFile = vidFile != null && vidFile.isFile && vidFile.length() > 0L
            if (!discard && stopOk && hasRecordedFile) {
                CameraMetadataEngine.applyVideoMetadata(vidFile, vidPrivacy)
                mainHandler.post {
                    isStoppingVideo = false
                    onRecordingChanged(false)
                    if (myGen == generation.get()) {
                        onStateError(null)
                        onVideoSaved(Uri.fromFile(vidFile))
                        restoreStillSession(myGen)
                    } else {
                        vidFile.delete()
                    }
                }
            } else {
                vidFile?.delete()
                mainHandler.post {
                    isStoppingVideo = false
                    onRecordingChanged(false)
                    if (!discard && !stopOk) {
                        onStateError(if (elapsedMs < MIN_VIDEO_MS) "Запись слишком короткая" else "Не удалось сохранить видео")
                    }
                    if (myGen == generation.get()) {
                        restoreStillSession(myGen)
                    }
                }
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

private suspend fun loadLocalMediaThumb(uri: Uri, isVideo: Boolean): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val path = uri.path ?: return@runCatching null
        if (isVideo) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(path)
                return@runCatching retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally {
                runCatching { retriever.release() }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > THUMB_MAX_DIM_PX) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)
    }.getOrNull()
}

private fun formatRecordingDuration(elapsedSec: Int): String {
    val mins = elapsedSec / 60
    val secs = elapsedSec % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

@Composable
fun HalfScreenCameraSheet(
    allowMultiple: Boolean,
    allowPhoto: Boolean = true,
    allowVideo: Boolean = true,
    initialCaptureMode: CameraCaptureMode = CameraCaptureMode.PHOTO,
    initialFrontCamera: Boolean = false,
    capturedMedia: List<CameraCapturedMedia>,
    uncompressedUris: Set<Uri>,
    cameraPrivacyConfig: CameraPrivacyConfig = CameraPrivacyConfig(),
    isIncognitoSession: Boolean = false,
    onCameraPrivacyChange: (CameraPrivacyConfig) -> Unit = {},
    onPhotoCaptured: (Uri) -> Unit,
    onVideoCaptured: (Uri) -> Unit = {},
    onToggleUncompressed: (Uri) -> Unit,
    onConfirmCapture: () -> Unit,
    onBackToGallery: () -> Unit,
    storePhotoInMemory: ((ByteArray) -> Uri?)? = null,
    readMemoryPhoto: (Uri) -> ByteArray? = { null },
    onEditLatestPhoto: ((Uri, (Uri) -> Unit) -> Unit)? = null,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var requestedAudioOnce by remember { mutableStateOf(false) }

    var captureMode by remember(initialCaptureMode, allowPhoto, allowVideo) {
        mutableStateOf(
            when {
                initialCaptureMode == CameraCaptureMode.VIDEO && allowVideo -> CameraCaptureMode.VIDEO
                allowPhoto -> CameraCaptureMode.PHOTO
                else -> CameraCaptureMode.VIDEO
            }
        )
    }
    var isFrontCamera by remember(initialFrontCamera) { mutableStateOf(initialFrontCamera) }
    var flashMode by remember { mutableStateOf(CameraFlashMode.OFF) }
    var hasFlash by remember { mutableStateOf(false) }
    var canSwitchCamera by remember { mutableStateOf(true) }
    var cameraReady by remember { mutableStateOf(false) }
    var showCameraControls by remember { mutableStateOf(false) }
    var showLocationSheet by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var isCapturing by remember { mutableStateOf(false) }
    var isRecording by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableIntStateOf(0) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var showPreviewMenu by remember { mutableStateOf(false) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    var activePrivacy by remember(cameraPrivacyConfig) { mutableStateOf(cameraPrivacyConfig) }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
    }
    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAudioPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(captureMode, hasPermission) {
        val shouldRequestAudio = hasPermission && captureMode == CameraCaptureMode.VIDEO
        if (shouldRequestAudio && !hasAudioPermission && !requestedAudioOnce) {
            requestedAudioOnce = true
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(showShutterFlash) {
        if (showShutterFlash) {
            delay(110)
            showShutterFlash = false
        }
    }

    LaunchedEffect(isRecording) {
        if (!isRecording) {
            recordingSeconds = 0
        } else {
            recordingSeconds = 0
            while (true) {
                delay(1_000)
                recordingSeconds++
            }
        }
    }

    val latestMedia = capturedMedia.firstOrNull()
    val latestThumb by produceState<Bitmap?>(null, latestMedia) {
        value = latestMedia?.let { media ->
            if (media.isVideo) {
                loadLocalMediaThumb(media.uri, isVideo = true)
            } else {
                val bytes = readMemoryPhoto(media.uri)
                if (bytes == null) loadLocalMediaThumb(media.uri, isVideo = false) else loadSampledBitmap(360, bytes = bytes)
            }
        }
    }

    val controller = remember(context) {
        HalfScreenCameraController(
            context = context,
            initialFront = initialFrontCamera,
            initialPrivacy = activePrivacy,
            onStateError = { cameraError = it },
            onReady = { cameraReady = it },
            storePhotoInMemory = storePhotoInMemory,
            onCapabilitiesChanged = { flashAvail, switchAvail ->
                hasFlash = flashAvail
                canSwitchCamera = switchAvail
            },
            onPhotoSaved = { uri ->
                onPhotoCaptured(uri)
            },
            onVideoSaved = { uri ->
                onVideoCaptured(uri)
            },
            onRecordingChanged = { rec ->
                isRecording = rec
            },
            onCaptureFinished = {
                isCapturing = false
            },
        )
    }

    LaunchedEffect(isFrontCamera, flashMode, activePrivacy) {
        controller.updateSettings(isFrontCamera, flashMode, activePrivacy)
    }

    DisposableEffect(lifecycle, controller, hasPermission, textureViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val tv = textureViewRef
                    if (hasPermission && tv != null && tv.isAvailable) {
                        controller.open(tv)
                    }
                }
                Lifecycle.Event.ON_PAUSE -> controller.closeCameraOnly()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(controller) {
        onDispose {
            controller.dispose()
        }
    }

    fun dismissSheet() {
        if (isRecording) {
            controller.stopVideoRecording(discard = true)
        }
        onBackToGallery()
    }

    Dialog(
        onDismissRequest = ::dismissSheet,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.50f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = ::dismissSheet,
                    ),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.60f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(Color(0xFF0A0C0B))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                if (!hasPermission) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Spacer(Modifier.height(4.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            StatusBox(
                                title = "Нужен доступ к камере",
                                detail = "Разрешите приложению использовать камеру, " +
                                    "чтобы снимать фото и видео без перехода на другой экран.",
                                tone = SemanticTone.NEUTRAL,
                            )
                            MBrowserPrimaryButton(
                                label = "Разрешить камеру",
                                icon = MBrowserIcons.Camera,
                                onClick = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CameraCircleButton(
                                icon = MBrowserIcons.ChevronLeft,
                                contentDescription = "Назад к галерее",
                                onClick = onBackToGallery,
                            )
                        }
                    }
                } else {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                textureViewRef = this
                                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) controller.open(this@apply)
                                    }

                                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                                        controller.resizePreview(this@apply)
                                    }

                                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                        controller.closeCameraOnly()
                                        return true
                                    }

                                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                                }
                            }
                        },
                    )

                    AnimatedVisibility(
                        visible = showShutterFlash,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.55f)))
                    }

                    cameraError?.let { err ->
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.Black.copy(alpha = 0.72f))
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(err, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    // Top bar inside viewfinder: location metadata pill, recording timer, captured preview, attach button
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isRecording) {
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color(0xFFB3261E).copy(alpha = 0.90f))
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(Color.White),
                                    )
                                    Text(
                                        text = formatRecordingDuration(recordingSeconds) +
                                            if (!hasAudioPermission) " · без звука" else "",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    )
                                }
                            } else {
                                val locLabel = CameraMetadataEngine.summarizeCameraPrivacy(activePrivacy)
                                val hasLocation = activePrivacy.locationMode != CameraLocationMode.NONE &&
                                    CameraMetadataEngine.resolveEffectiveLocation(activePrivacy) != null
                                Row(
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .heightIn(min = 38.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.62f))
                                        .border(
                                            width = 1.dp,
                                            color = if (hasLocation) c.accent.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.24f),
                                            shape = CircleShape,
                                        )
                                        .clickable { showLocationSheet = true }
                                        .semantics { contentDescription = "Место в метаданных: $locLabel" }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = if (hasLocation) MBrowserIcons.Location else MBrowserIcons.Shield,
                                        contentDescription = null,
                                        tint = if (hasLocation) c.accent else Color.White,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = locLabel,
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            if (!isRecording && latestMedia != null) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .clip(CircleShape)
                                        .background(c.accent)
                                        .clickable(onClick = onConfirmCapture)
                                        .padding(horizontal = 16.dp, vertical = 9.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (capturedMedia.size > 1 && allowMultiple) {
                                            "Прикрепить (${capturedMedia.size})"
                                        } else {
                                            "Прикрепить"
                                        },
                                        color = c.onAccent,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    )
                                }
                            }
                        }

                        if (!isRecording && latestMedia != null) {
                            val isUncompressed = latestMedia.uri in uncompressedUris
                            Box {
                                val previewBorderColor =
                                    if (!latestMedia.isVideo && isUncompressed) c.accent else Color.White.copy(alpha = 0.28f)
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color.Black.copy(alpha = 0.62f))
                                        .border(
                                            width = 1.5.dp,
                                            color = previewBorderColor,
                                            shape = RoundedCornerShape(16.dp),
                                        )
                                        .combinedClickable(
                                            onClick = onBackToGallery,
                                            onLongClick = {
                                                if (!latestMedia.isVideo) showPreviewMenu = true
                                            },
                                        )
                                        .padding(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color(0xFF1F2421)),
                                    ) {
                                        latestThumb?.let { bmp ->
                                            Image(
                                                bitmap = bmp.asImageBitmap(),
                                                contentDescription = if (latestMedia.isVideo) "Видео" else "Снимок",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                        if (latestMedia.isVideo) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .padding(3.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.Black.copy(alpha = 0.72f))
                                                    .padding(3.dp),
                                            ) {
                                                Icon(
                                                    imageVector = MBrowserIcons.Video,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(11.dp),
                                                )
                                            }
                                        }
                                        if (capturedMedia.size > 1) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(2.dp)
                                                    .size(18.dp)
                                                    .clip(CircleShape)
                                                    .background(c.accent),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = "${capturedMedia.size}",
                                                    color = c.onAccent,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                    Column(modifier = Modifier.padding(end = 6.dp)) {
                                        Text(
                                            text = when {
                                                latestMedia.isVideo -> "Видео (MP4)"
                                                isUncompressed -> "Без сжатия"
                                                else -> "Сжато (удерж.)"
                                            },
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                        )
                                        Text(
                                            text = if (allowMultiple) "Галерея · ${capturedMedia.size}" else "Открыть в галерее",
                                            color = Color.White.copy(alpha = 0.72f),
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        )
                                    }
                                }

                                if (!latestMedia.isVideo) {
                                    DropdownMenu(
                                        expanded = showPreviewMenu,
                                        onDismissRequest = { showPreviewMenu = false },
                                        containerColor = c.surface,
                                    ) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = if (isUncompressed) "Применить сжатие" else "Отменить сжатие",
                                                    color = c.ink,
                                                )
                                            },
                                            onClick = {
                                                onToggleUncompressed(latestMedia.uri)
                                                showPreviewMenu = false
                                            },
                                        )
                                        if (onEditLatestPhoto != null) {
                                            DropdownMenuItem(
                                                text = { Text("Редактировать фото", color = c.ink) },
                                                onClick = {
                                                    showPreviewMenu = false
                                                    onEditLatestPhoto(latestMedia.uri) { newUri ->
                                                        onPhotoCaptured(newUri)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom controls: mode switcher (Photo / Video), back, shutter, flash/switch
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (allowPhoto && allowVideo && !isRecording) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.56f))
                                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                                    .padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                listOf(
                                    CameraCaptureMode.PHOTO to "Фото",
                                    CameraCaptureMode.VIDEO to "Видео",
                                ).forEach { (mode, label) ->
                                    val selected = captureMode == mode
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 34.dp)
                                            .clip(CircleShape)
                                            .background(if (selected) Color.White else Color.Transparent)
                                            .clickable { captureMode = mode }
                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (selected) Color.Black else Color.White,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            ),
                                        )
                                    }
                                }
                            }
                        }

                        Box(modifier = Modifier.fillMaxWidth()) {
                            // Bottom-left: back to gallery picker
                            CameraCircleButton(
                                icon = MBrowserIcons.ChevronLeft,
                                contentDescription = "Назад к галерее",
                                enabled = !isRecording,
                                modifier = Modifier.align(Alignment.BottomStart),
                                onClick = onBackToGallery,
                            )

                            // Bottom-center: photo shutter or video record/stop button
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .size(74.dp)
                                    .clip(CircleShape)
                                    .border(3.dp, Color.White, CircleShape)
                                    .clickable(enabled = cameraReady && !isCapturing) {
                                        if (captureMode == CameraCaptureMode.PHOTO) {
                                            isCapturing = true
                                            showShutterFlash = true
                                            controller.takePicture()
                                        } else if (isRecording) {
                                            controller.stopVideoRecording(discard = false)
                                        } else {
                                            controller.startVideoRecording(withAudio = hasAudioPermission)
                                        }
                                    }
                                    .semantics {
                                        contentDescription = when {
                                            captureMode == CameraCaptureMode.PHOTO -> "Сделать фото"
                                            isRecording -> "Остановить запись видео"
                                            else -> "Начать запись видео"
                                        }
                                    }
                                    .padding(if (isRecording) 20.dp else 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(if (isRecording) RoundedCornerShape(8.dp) else CircleShape)
                                        .background(
                                            when {
                                                captureMode == CameraCaptureMode.VIDEO -> Color(0xFFD9383A)
                                                isCapturing -> Color.White.copy(alpha = 0.55f)
                                                else -> Color.White
                                            }
                                        ),
                                )
                            }

                            // Bottom-right vertical column: flash toggle, switch lens, controls toggle
                            Column(
                                modifier = Modifier.align(Alignment.BottomEnd),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (showCameraControls) {
                                    CameraCircleButton(
                                        icon = when (flashMode) {
                                            CameraFlashMode.OFF -> MBrowserIcons.FlashOff
                                            CameraFlashMode.ON -> MBrowserIcons.FlashOn
                                            CameraFlashMode.AUTO -> MBrowserIcons.FlashAuto
                                        },
                                        contentDescription = when (flashMode) {
                                            CameraFlashMode.OFF -> "Вспышка выключена"
                                            CameraFlashMode.ON -> "Вспышка включена"
                                            CameraFlashMode.AUTO -> "Автовспышка"
                                        },
                                        enabled = hasFlash,
                                        highlighted = hasFlash && flashMode != CameraFlashMode.OFF,
                                        accentColor = c.accent,
                                        onClick = {
                                            flashMode = when (flashMode) {
                                                CameraFlashMode.OFF -> CameraFlashMode.ON
                                                CameraFlashMode.ON -> CameraFlashMode.AUTO
                                                CameraFlashMode.AUTO -> CameraFlashMode.OFF
                                            }
                                        },
                                    )
                                    if (canSwitchCamera && !isRecording) {
                                        CameraCircleButton(
                                            icon = MBrowserIcons.SwitchCamera,
                                            contentDescription = "Переключить камеру",
                                            onClick = { isFrontCamera = !isFrontCamera },
                                        )
                                    }
                                }
                                CameraCircleButton(
                                    icon = MBrowserIcons.Close,
                                    contentDescription = if (showCameraControls) "Скрыть настройки камеры" else "Показать настройки камеры",
                                    onClick = { showCameraControls = !showCameraControls },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showLocationSheet) {
        CameraPrivacyPickerSheet(
            config = activePrivacy,
            isIncognitoSession = isIncognitoSession,
            onApply = { updated ->
                activePrivacy = updated
                onCameraPrivacyChange(updated)
                showLocationSheet = false
            },
            onDismiss = { showLocationSheet = false },
        )
    }
}

@Composable
private fun CameraCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    accentColor: Color = Color(0xFFA2DDD4),
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(
                when {
                    !enabled -> Color.Black.copy(alpha = 0.28f)
                    highlighted -> accentColor
                    else -> Color.Black.copy(alpha = 0.56f)
                }
            )
            .border(
                width = 1.dp,
                color = Color.White.copy(alpha = if (enabled) 0.16f else 0.06f),
                shape = CircleShape,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.35f),
            modifier = Modifier.size(21.dp),
        )
    }
}
