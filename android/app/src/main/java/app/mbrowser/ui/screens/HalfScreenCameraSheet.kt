package app.mbrowser.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mbrowser.data.CameraPrivacyConfig
import kotlinx.coroutines.delay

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

    val cameraPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
    }
    val audioPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasAudioPermission = granted
    }

    LaunchedEffect(Unit) { if (!hasPermission) cameraPermLauncher.launch(Manifest.permission.CAMERA) }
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
        recordingSeconds = 0
        while (isRecording) {
            delay(1_000)
            recordingSeconds++
        }
    }

    val latestMedia = capturedMedia.firstOrNull()
    val latestThumb by produceState<Bitmap?>(null, latestMedia) {
        value = latestMedia?.let { media ->
            if (media.isVideo) loadLocalMediaThumb(media.uri, isVideo = true)
            else {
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
            onPhotoSaved = onPhotoCaptured,
            onVideoSaved = onVideoCaptured,
            onRecordingChanged = { isRecording = it },
            onCaptureFinished = { isCapturing = false },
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
                    if (hasPermission && tv != null && tv.isAvailable) controller.open(tv)
                }
                Lifecycle.Event.ON_PAUSE -> controller.closeCameraOnly()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(controller) { onDispose { controller.dispose() } }

    fun dismissSheet() {
        if (isRecording) controller.stopVideoRecording(discard = true)
        onBackToGallery()
    }

    Dialog(
        onDismissRequest = ::dismissSheet,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.50f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = ::dismissSheet),
            )

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.60f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(Color(0xFF0A0C0B))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
            ) {
                if (!hasPermission) {
                    CameraPermissionGate(
                        onRequestPermission = { cameraPermLauncher.launch(Manifest.permission.CAMERA) },
                        onBackToGallery = onBackToGallery,
                    )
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

                    CameraViewfinderTopBar(
                        isRecording = isRecording,
                        recordingSeconds = recordingSeconds,
                        hasAudioPermission = hasAudioPermission,
                        activePrivacy = activePrivacy,
                        latestMedia = latestMedia,
                        latestThumb = latestThumb,
                        capturedMediaCount = capturedMedia.size,
                        allowMultiple = allowMultiple,
                        uncompressedUris = uncompressedUris,
                        showPreviewMenu = showPreviewMenu,
                        hasEditLatestPhoto = onEditLatestPhoto != null,
                        onOpenLocationSheet = { showLocationSheet = true },
                        onConfirmCapture = onConfirmCapture,
                        onBackToGallery = onBackToGallery,
                        onSetShowPreviewMenu = { showPreviewMenu = it },
                        onToggleUncompressed = onToggleUncompressed,
                        onEditLatestPhoto = {
                            if (latestMedia != null && onEditLatestPhoto != null) {
                                onEditLatestPhoto(latestMedia.uri) { newUri -> onPhotoCaptured(newUri) }
                            }
                        },
                    )

                    CameraViewfinderBottomControls(
                        allowPhoto = allowPhoto,
                        allowVideo = allowVideo,
                        captureMode = captureMode,
                        isRecording = isRecording,
                        cameraReady = cameraReady,
                        isCapturing = isCapturing,
                        showCameraControls = showCameraControls,
                        flashMode = flashMode,
                        hasFlash = hasFlash,
                        canSwitchCamera = canSwitchCamera,
                        onSelectCaptureMode = { captureMode = it },
                        onBackToGallery = onBackToGallery,
                        onShutterClick = {
                            if (captureMode == CameraCaptureMode.PHOTO) {
                                isCapturing = true
                                showShutterFlash = true
                                controller.takePicture()
                            } else if (isRecording) {
                                controller.stopVideoRecording(discard = false)
                            } else {
                                controller.startVideoRecording(withAudio = hasAudioPermission)
                            }
                        },
                        onCycleFlash = {
                            flashMode = when (flashMode) {
                                CameraFlashMode.OFF -> CameraFlashMode.ON
                                CameraFlashMode.ON -> CameraFlashMode.AUTO
                                CameraFlashMode.AUTO -> CameraFlashMode.OFF
                            }
                        },
                        onSwitchCamera = { isFrontCamera = !isFrontCamera },
                        onToggleCameraControls = { showCameraControls = !showCameraControls },
                    )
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
