package app.mbrowser.ui.screens

import android.content.Context
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.view.Surface
import app.mbrowser.R
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.CameraMetadataEngine
import app.mbrowser.engine.appStr
import java.io.File

private const val CAPTURE_CACHE_TTL_MS = 2 * 3600_000L
private const val VIDEO_BITRATE_BPS = 6_000_000
private const val VIDEO_FPS = 30
private const val AUDIO_BITRATE_BPS = 128_000
private const val AUDIO_SAMPLE_RATE_HZ = 44_100

internal class HalfScreenCameraCaptureHelper(
    private val context: Context,
    private val storePhotoInMemory: ((ByteArray) -> Uri?)?,
    private val onStateError: (String?) -> Unit,
    private val onPhotoSaved: (Uri) -> Unit,
    private val onFinishCapture: () -> Unit,
) {
    fun createCaptureDirectory(): File {
        val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - CAPTURE_CACHE_TTL_MS
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        return dir
    }

    fun acquireStillImageBytes(reader: ImageReader): ByteArray? {
        val img = runCatching { reader.acquireNextImage() }.getOrNull() ?: return null
        return try {
            val buf = img.planes.firstOrNull()?.buffer ?: return null
            ByteArray(buf.remaining()).also { buf.get(it) }
        } catch (_: Throwable) {
            null
        } finally {
            img.close()
        }
    }

    fun persistStillImage(
        bytes: ByteArray,
        photoPrivacy: CameraPrivacyConfig,
        isCurrentGen: () -> Boolean,
    ): Pair<ByteArray?, Uri?> {
        if (storePhotoInMemory != null) {
            val sanitized = CameraMetadataEngine.sanitizeJpegBytesOrNull(
                bytes,
                photoPrivacy.copy(stripDeviceMetadata = true),
            ) ?: return null to null
            return sanitized to null
        }
        if (!isCurrentGen()) return null to null
        val sanitized = CameraMetadataEngine.sanitizeJpegBytesOrNull(bytes, photoPrivacy)
            ?: return null to null
        val dir = createCaptureDirectory()
        val tmp = File(dir, "cam_${System.nanoTime()}.tmp")
        val out = File(dir, "cam_${System.currentTimeMillis()}_${System.nanoTime().and(0xFFFF)}.jpg")
        return try {
            tmp.writeBytes(sanitized)
            if (!tmp.isFile || tmp.length() <= 0L || !tmp.renameTo(out)) {
                tmp.delete()
                out.delete()
                null to null
            } else {
                null to Uri.fromFile(out)
            }
        } catch (_: java.io.IOException) {
            tmp.delete()
            out.delete()
            null to null
        }
    }

    fun dispatchSavedStillImage(
        isCurrentGen: Boolean,
        privateBytes: ByteArray?,
        savedUri: Uri?,
    ) {
        if (!isCurrentGen) {
            savedUri?.path?.let { File(it).delete() }
            return
        }
        val uri = privateBytes?.let { storePhotoInMemory?.invoke(it) } ?: savedUri
        if (uri != null) {
            onStateError(null)
            onPhotoSaved(uri)
        } else {
            onStateError(appStr(R.string.cam_save_photo_failed, "Failed to save snapshot"))
        }
        onFinishCapture()
    }

    fun prepareVideoRecorder(
        spec: CameraSelectionInfo,
        withAudio: Boolean,
        outFile: File,
        privacySnapshot: CameraPrivacyConfig,
        onError: (String) -> Unit,
    ): Pair<MediaRecorder, Surface>? {
        val orientationHint = computeCameraOutputOrientation(context, spec)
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
            recorder.setVideoEncodingBitRate(VIDEO_BITRATE_BPS)
            recorder.setVideoFrameRate(VIDEO_FPS)
            recorder.setVideoSize(spec.videoSize.width, spec.videoSize.height)
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (withAudio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(AUDIO_BITRATE_BPS)
                recorder.setAudioSamplingRate(AUDIO_SAMPLE_RATE_HZ)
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
            onError(appStr(R.string.cam_prepare_video_failed, "Failed to prepare video recording"))
            return null
        }
        return recorder to recSurface
    }
}
