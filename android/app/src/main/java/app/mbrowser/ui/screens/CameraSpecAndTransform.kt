package app.mbrowser.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

enum class CameraFlashMode { OFF, ON, AUTO }

enum class CameraCaptureMode { PHOTO, VIDEO }

data class CameraCapturedMedia(
    val uri: Uri,
    val isVideo: Boolean = false,
)

internal data class CameraSelectionInfo(
    val cameraId: String,
    val facing: Int,
    val sensorOrientation: Int,
    val hasFlash: Boolean,
    val previewSize: Size,
    val captureSize: Size,
    val videoSize: Size,
)

internal const val CAMERA_CAPTURE_TIMEOUT_MS = 8_000L
internal const val CAMERA_MIN_VIDEO_MS = 800L
internal const val CAMERA_RIGHT_ANGLE_DEG = 90
internal const val CAMERA_STRAIGHT_ANGLE_DEG = 180f
internal const val CAMERA_FULL_CIRCLE_DEG = 360
private const val THUMB_MAX_DIM_PX = 240
private const val SENSOR_ROTATION_270 = 270
private const val ROTATION_QUARTER_OFFSET = 2
private const val DEFAULT_PREVIEW_W = 1280
private const val DEFAULT_PREVIEW_H = 960
private const val HD_MIN_DIM = 720
private const val PREVIEW_MIN_DIM = 480
private const val MAX_PREVIEW_DIM = 1920
private const val MAX_VIDEO_HEIGHT = 1080
private const val DEFAULT_VIDEO_W = 1280
private const val DEFAULT_VIDEO_H = 720
private const val DEFAULT_ASPECT_RATIO = 0.8f
private const val MAX_JPEG_PIXELS = 16_000_000L
private const val FALLBACK_CAPTURE_W = 1920
private const val FALLBACK_CAPTURE_H = 1440
private const val SECONDS_PER_MINUTE = 60

internal fun currentDisplayRotation(context: Context): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
    runCatching { context.display.rotation }.getOrNull() ?: Surface.ROTATION_0
} else {
    @Suppress("DEPRECATION")
    (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
}

internal fun computeCameraOutputOrientation(context: Context, spec: CameraSelectionInfo): Int {
    val rotDeg = when (currentDisplayRotation(context)) {
        Surface.ROTATION_90 -> CAMERA_RIGHT_ANGLE_DEG
        Surface.ROTATION_180 -> CAMERA_STRAIGHT_ANGLE_DEG.toInt()
        Surface.ROTATION_270 -> SENSOR_ROTATION_270
        else -> 0
    }
    return if (spec.facing == CameraCharacteristics.LENS_FACING_FRONT) {
        (spec.sensorOrientation + rotDeg) % CAMERA_FULL_CIRCLE_DEG
    } else {
        (spec.sensorOrientation - rotDeg + CAMERA_FULL_CIRCLE_DEG) % CAMERA_FULL_CIRCLE_DEG
    }
}

internal fun findCameraIdAndChars(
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

internal fun choosePreviewSize(outputSizes: List<Size>, sensorRotated: Boolean, targetRatio: Float): Size {
    val previewCandidates = outputSizes
        .filter { it.width <= MAX_PREVIEW_DIM && it.height <= MAX_PREVIEW_DIM && minOf(it.width, it.height) >= PREVIEW_MIN_DIM }
        .ifEmpty { outputSizes }
    return previewCandidates.minByOrNull { sz ->
        val visualRatio = if (sensorRotated) sz.height.toFloat() / sz.width else sz.width.toFloat() / sz.height
        val ratioDiff = abs(visualRatio - targetRatio)
        val resPenalty = if (minOf(sz.width, sz.height) >= HD_MIN_DIM) 0f else 1f
        ratioDiff + resPenalty
    } ?: Size(DEFAULT_PREVIEW_W, DEFAULT_PREVIEW_H)
}

internal fun chooseVideoSize(recorderSizes: List<Size>, previewSize: Size): Size {
    val previewRatio = previewSize.width.toFloat() / previewSize.height.coerceAtLeast(1)
    val videoCandidates = recorderSizes.filter {
        it.width <= MAX_PREVIEW_DIM && it.height <= MAX_VIDEO_HEIGHT && minOf(it.width, it.height) >= PREVIEW_MIN_DIM
    }.ifEmpty { recorderSizes.filter { it.width <= MAX_PREVIEW_DIM && it.height <= MAX_VIDEO_HEIGHT } }
        .ifEmpty { recorderSizes }
    return videoCandidates.maxWithOrNull(
        compareBy<Size> { if (minOf(it.width, it.height) >= HD_MIN_DIM) 1 else 0 }
            .thenBy { -abs(it.width.toFloat() / it.height.coerceAtLeast(1) - previewRatio) }
            .thenBy { it.width.toLong() * it.height.toLong() }
    ) ?: Size(DEFAULT_VIDEO_W, DEFAULT_VIDEO_H)
}

internal fun chooseCameraSpec(
    manager: CameraManager,
    preferFront: Boolean,
    viewWidth: Int,
    viewHeight: Int,
): CameraSelectionInfo? {
    val (chosenId, chars) = findCameraIdAndChars(manager, preferFront) ?: return null
    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
    val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: CAMERA_RIGHT_ANGLE_DEG
    val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK
    val sensorRotated = sensorOrientation == CAMERA_RIGHT_ANGLE_DEG || sensorOrientation == SENSOR_ROTATION_270
    val targetRatio = if (viewWidth > 0 && viewHeight > 0) viewWidth.toFloat() / viewHeight.toFloat() else DEFAULT_ASPECT_RATIO
    val previewSize = choosePreviewSize(map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty(), sensorRotated, targetRatio)
    val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
    val captureSize = jpegSizes.filter { it.width.toLong() * it.height.toLong() <= MAX_JPEG_PIXELS }
        .ifEmpty { jpegSizes }
        .maxByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(FALLBACK_CAPTURE_W, FALLBACK_CAPTURE_H)
    val videoSize = chooseVideoSize(map.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty(), previewSize)
    return CameraSelectionInfo(chosenId, facing, sensorOrientation, hasFlash, previewSize, captureSize, videoSize)
}

internal fun configurePreviewTransform(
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
        matrix.postRotate((CAMERA_RIGHT_ANGLE_DEG * (displayRotation - ROTATION_QUARTER_OFFSET)).toFloat(), centerX, centerY)
    } else {
        val sensorRotated = sensorOrientation == CAMERA_RIGHT_ANGLE_DEG || sensorOrientation == SENSOR_ROTATION_270
        val visualW = if (sensorRotated) previewSize.height.toFloat() else previewSize.width.toFloat()
        val visualH = if (sensorRotated) previewSize.width.toFloat() else previewSize.height.toFloat()
        val ratioView = viewWidth.toFloat() / viewHeight.toFloat()
        val ratioPreview = visualW / visualH
        val scaleX = if (ratioPreview > ratioView) ratioPreview / ratioView else 1f
        val scaleY = if (ratioPreview > ratioView) 1f else ratioView / ratioPreview
        matrix.setScale(scaleX, scaleY, centerX, centerY)
        if (displayRotation == Surface.ROTATION_180) {
            matrix.postRotate(CAMERA_STRAIGHT_ANGLE_DEG, centerX, centerY)
        }
    }
    textureView.setTransform(matrix)
}

internal suspend fun loadLocalMediaThumb(uri: Uri, isVideo: Boolean): Bitmap? = withContext(Dispatchers.IO) {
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
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}

internal fun formatRecordingDuration(elapsedSec: Int): String {
    val mins = elapsedSec / SECONDS_PER_MINUTE
    val secs = elapsedSec % SECONDS_PER_MINUTE
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
