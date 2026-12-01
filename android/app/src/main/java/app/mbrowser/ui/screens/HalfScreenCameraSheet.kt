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
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureFailure
import android.media.ImageReader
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

enum class CameraFlashMode { OFF, ON, AUTO }

private data class CameraSelectionInfo(
    val cameraId: String,
    val facing: Int,
    val sensorOrientation: Int,
    val hasFlash: Boolean,
    val previewSize: Size,
    val captureSize: Size,
)

private fun currentDisplayRotation(context: Context): Int {
    return if (Build.VERSION.SDK_INT >= 30) {
        runCatching { context.display?.rotation }.getOrNull() ?: Surface.ROTATION_0
    } else {
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }
}

private fun chooseCameraSpec(
    manager: CameraManager,
    preferFront: Boolean,
    viewWidth: Int,
    viewHeight: Int,
): CameraSelectionInfo? {
    val targetFacing = if (preferFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
    var chosenId: String? = null
    var chosenChars: CameraCharacteristics? = null
    for (id in manager.cameraIdList) {
        val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
        val facing = chars.get(CameraCharacteristics.LENS_FACING)
        if (facing == targetFacing) {
            chosenId = id
            chosenChars = chars
            break
        }
    }
    if (chosenId == null) {
        val fallbackId = manager.cameraIdList.firstOrNull() ?: return null
        chosenId = fallbackId
        chosenChars = runCatching { manager.getCameraCharacteristics(fallbackId) }.getOrNull() ?: return null
    }
    val chars = chosenChars ?: return null
    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
    val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK

    val outputSizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
    val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()

    val sensorRotated = sensorOrientation == 90 || sensorOrientation == 270
    val targetRatio = if (viewWidth > 0 && viewHeight > 0) {
        viewWidth.toFloat() / viewHeight.toFloat()
    } else {
        0.8f
    }

    val previewCandidates = outputSizes.filter { it.width <= 1920 && it.height <= 1920 && minOf(it.width, it.height) >= 480 }
        .ifEmpty { outputSizes }
    val previewSize = previewCandidates.minByOrNull { sz ->
        val visualRatio = if (sensorRotated) sz.height.toFloat() / sz.width else sz.width.toFloat() / sz.height
        val ratioDiff = abs(visualRatio - targetRatio)
        val resPenalty = if (minOf(sz.width, sz.height) >= 720) 0f else 1f
        ratioDiff + resPenalty
    } ?: Size(1280, 960)

    // Pick sharp JPEG up to ~16 MP so uncompressed attachments preserve detail without OOM
    val captureCandidates = jpegSizes.filter { it.width.toLong() * it.height.toLong() <= 16_000_000L }
        .ifEmpty { jpegSizes }
    val captureSize = captureCandidates.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(1920, 1440)

    return CameraSelectionInfo(
        cameraId = chosenId,
        facing = facing,
        sensorOrientation = sensorOrientation,
        hasFlash = hasFlash,
        previewSize = previewSize,
        captureSize = captureSize,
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
        matrix.postRotate((90 * (displayRotation - 2)).toFloat(), centerX, centerY)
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
            matrix.postRotate(180f, centerX, centerY)
        }
    }
    textureView.setTransform(matrix)
}

private class HalfScreenCameraController(
    private val context: Context,
    initialFront: Boolean,
    private val onStateError: (String?) -> Unit,
    private val onCapabilitiesChanged: (hasFlash: Boolean, canSwitch: Boolean) -> Unit,
    private val onPhotoSaved: (Uri) -> Unit,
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
    private var openedFront = false
    private var captureTimeout: Runnable? = null

    private fun ensureBgHandler(): Handler {
        val existing = bgHandler
        if (existing != null && bgThread?.isAlive == true) return existing
        val thread = HandlerThread("mbrowser-cam2").apply { start() }
        val handler = Handler(thread.looper)
        bgThread = thread
        bgHandler = handler
        return handler
    }

    fun updateSettings(front: Boolean, flash: CameraFlashMode) {
        val lensChanged = isFront != front
        isFront = front
        flashMode = flash
        val tv = activeTextureView
        if (lensChanged && tv != null && tv.isAvailable) {
            open(tv)
        }
    }

    @SuppressLint("MissingPermission")
    fun open(textureView: TextureView) {
        activeTextureView = textureView
        if (!textureView.isAvailable) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return
        }

        if (previewSurface != null && openedFront == isFront) return
        closeCameraOnly()
        val myGen = generation.get()
        openedFront = isFront

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: run {
            mainHandler.post { onStateError("Камера недоступна на этом устройстве") }
            return
        }
        val canSwitch = runCatching {
            val facings = manager.cameraIdList.map { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) }
            CameraCharacteristics.LENS_FACING_FRONT in facings && CameraCharacteristics.LENS_FACING_BACK in facings
        }.getOrDefault(false)
        val spec = runCatching { chooseCameraSpec(manager, isFront, textureView.width, textureView.height) }.getOrNull() ?: run {
            mainHandler.post { onStateError("Не найден модуль камеры") }
            return
        }
        activeSpec = spec
        val displayRot = currentDisplayRotation(context)
        mainHandler.post {
            onCapabilitiesChanged(spec.hasFlash, canSwitch)
            configurePreviewTransform(textureView, spec.previewSize, spec.sensorOrientation, displayRot)
        }

        val handler = ensureBgHandler()
        val reader = ImageReader.newInstance(spec.captureSize.width, spec.captureSize.height, ImageFormat.JPEG, 2)
        reader.setOnImageAvailableListener({ r ->
            val img = runCatching { r.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
            var privateBytes: ByteArray? = null
            var savedUri: Uri? = null
            try {
                val buf = img.planes.firstOrNull()?.buffer
                if (buf != null) {
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    if (storePhotoInMemory != null) {
                        privateBytes = bytes
                    } else if (myGen == generation.get()) {
                        val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
                        val cutoff = System.currentTimeMillis() - 2 * 3600_000L
                        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
                        val out = File(dir, "cam_${System.currentTimeMillis()}.jpg")
                        out.writeBytes(bytes)
                        if (out.isFile && out.length() > 0L) {
                            savedUri = Uri.fromFile(out)
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
            mainHandler.post {
                if (myGen != generation.get()) {
                    savedUri?.path?.let { File(it).delete() }
                    return@post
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
        }, handler)
        imageReader = reader

        val surfaceTexture = textureView.surfaceTexture ?: return
        surfaceTexture.setDefaultBufferSize(spec.previewSize.width, spec.previewSize.height)
        val pSurface = Surface(surfaceTexture)
        previewSurface = pSurface

        try {
            manager.openCamera(
                spec.cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (myGen != generation.get()) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        createSession(camera, pSurface, reader.surface, myGen)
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
        } catch (t: Exception) {
            closeCameraOnly()
            mainHandler.post { onStateError("Не удалось запустить камеру: ${t.message ?: "ошибка"}") }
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

    fun resizePreview(view: TextureView) {
        val spec = activeSpec ?: return
        configurePreviewTransform(view, spec.previewSize, spec.sensorOrientation, currentDisplayRotation(context))
    }

    fun takePicture() {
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
        try {
            val dispRot = currentDisplayRotation(context)
            val rotDeg = when (dispRot) {
                Surface.ROTATION_0 -> 0
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
            val jpegOrientation = if (spec.facing == CameraCharacteristics.LENS_FACING_FRONT) {
                (spec.sensorOrientation + rotDeg) % 360
            } else {
                (spec.sensorOrientation - rotDeg + 360) % 360
            }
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
            mainHandler.postDelayed(timeout, 8_000)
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

    private fun finishCapture() {
        captureTimeout?.let(mainHandler::removeCallbacks)
        captureTimeout = null
        onCaptureFinished()
    }

    fun closeCameraOnly() {
        generation.incrementAndGet()
        onReady(false)
        finishCapture()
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

private suspend fun loadLocalCameraThumb(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val path = uri.path ?: return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 240) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)
    }.getOrNull()
}

@Composable
fun HalfScreenCameraSheet(
    allowMultiple: Boolean,
    initialFrontCamera: Boolean = false,
    capturedPhotos: List<Uri>,
    uncompressedUris: Set<Uri>,
    onPhotoCaptured: (Uri) -> Unit,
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
    var isFrontCamera by remember(initialFrontCamera) { mutableStateOf(initialFrontCamera) }
    var flashMode by remember { mutableStateOf(CameraFlashMode.OFF) }
    var hasFlash by remember { mutableStateOf(false) }
    var canSwitchCamera by remember { mutableStateOf(true) }
    var cameraReady by remember { mutableStateOf(false) }
    var showCameraControls by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var isCapturing by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }
    var showPreviewMenu by remember { mutableStateOf(false) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(showShutterFlash) {
        if (showShutterFlash) {
            delay(110)
            showShutterFlash = false
        }
    }

    val latestPhoto = capturedPhotos.firstOrNull()
    val latestThumb by produceState<Bitmap?>(null, latestPhoto) {
        value = latestPhoto?.let { uri ->
            val bytes = readMemoryPhoto(uri)
            if (bytes == null) loadLocalCameraThumb(uri) else loadSampledBitmap(360, bytes = bytes)
        }
    }

    val controller = remember(context) {
        HalfScreenCameraController(
            context = context,
            initialFront = initialFrontCamera,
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
            onCaptureFinished = {
                isCapturing = false
            },
        )
    }

    LaunchedEffect(isFrontCamera, flashMode) {
        controller.updateSettings(isFrontCamera, flashMode)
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

    Dialog(
        onDismissRequest = onBackToGallery,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Top dimmed backdrop area matching ChatGPT half-screen camera
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.50f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onBackToGallery,
                    ),
            )

            // Bottom half-screen rounded camera viewfinder (~58% height)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.58f)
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
                                detail = "Разрешите приложению использовать камеру, чтобы делать снимки и прикреплять их без перехода на другой экран.",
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

                    // Top bar inside viewfinder when one or more photos were taken
                    if (latestPhoto != null) {
                        val isUncompressed = latestPhoto in uncompressedUris
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color.Black.copy(alpha = 0.62f))
                                        .border(
                                            width = 1.5.dp,
                                            color = if (isUncompressed) c.accent else Color.White.copy(alpha = 0.28f),
                                            shape = RoundedCornerShape(16.dp),
                                        )
                                        .combinedClickable(
                                            onClick = onBackToGallery,
                                            onLongClick = { showPreviewMenu = true },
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
                                                contentDescription = "Снимок",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                        if (capturedPhotos.size > 1) {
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
                                                    text = "${capturedPhotos.size}",
                                                    color = c.onAccent,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                    Column(modifier = Modifier.padding(end = 6.dp)) {
                                        Text(
                                            text = if (isUncompressed) "Без сжатия" else "Сжато (удерж.)",
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                        )
                                        Text(
                                            text = if (allowMultiple) "Галерея · ${capturedPhotos.size}" else "Открыть в галерее",
                                            color = Color.White.copy(alpha = 0.72f),
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                        )
                                    }
                                }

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
                                            onToggleUncompressed(latestPhoto)
                                            showPreviewMenu = false
                                        },
                                    )
                                    if (onEditLatestPhoto != null) {
                                        DropdownMenuItem(
                                            text = { Text("Редактировать фото", color = c.ink) },
                                            onClick = {
                                                showPreviewMenu = false
                                                onEditLatestPhoto(latestPhoto) { newUri ->
                                                    onPhotoCaptured(newUri)
                                                }
                                            },
                                        )
                                    }
                                }
                            }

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
                                    text = if (capturedPhotos.size > 1 && allowMultiple) {
                                        "Прикрепить (${capturedPhotos.size})"
                                    } else {
                                        "Прикрепить"
                                    },
                                    color = c.onAccent,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                        }
                    }

                    // Bottom controls matching the ChatGPT half-screen camera layout
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 18.dp),
                    ) {
                        // Bottom-left: back to gallery picker
                        CameraCircleButton(
                            icon = MBrowserIcons.ChevronLeft,
                            contentDescription = "Назад к галерее",
                            modifier = Modifier.align(Alignment.BottomStart),
                            onClick = onBackToGallery,
                        )

                        // Bottom-center: shutter circle
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .size(74.dp)
                                .clip(CircleShape)
                                .border(3.dp, Color.White, CircleShape)
                                .clickable(enabled = cameraReady && !isCapturing) {
                                    isCapturing = true
                                    showShutterFlash = true
                                    controller.takePicture()
                                }
                                .semantics { contentDescription = "Сделать фото" }
                                .padding(6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(
                                        if (isCapturing) Color.White.copy(alpha = 0.55f) else Color.White
                                    ),
                            )
                        }

                        // Bottom-right vertical column: flash toggle, switch lens, close X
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
                                if (canSwitchCamera) {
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
