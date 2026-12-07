package app.mbrowser.ui.screens

import android.app.Application
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CameraSpecAndTransformTest {

    @Test
    fun choosePreviewSizePrefersMatchingAspectAndHdResolution() {
        val candidates = listOf(
            Size(640, 480),
            Size(1280, 960),
            Size(1920, 1080),
        )
        val unrotated = choosePreviewSize(candidates, sensorRotated = false, targetRatio = 16f / 9f)
        assertEquals(Size(1920, 1080), unrotated)

        val rotated = choosePreviewSize(candidates, sensorRotated = true, targetRatio = 3f / 4f)
        assertEquals(Size(1280, 960), rotated)

        val fallback = choosePreviewSize(emptyList(), sensorRotated = false, targetRatio = 1f)
        assertEquals(Size(1280, 960), fallback)
    }

    @Test
    fun chooseVideoSizePrefersHdWithinBoundsAndMatchesRatio() {
        val preview = Size(1280, 720)
        val candidates = listOf(
            Size(640, 360),
            Size(1920, 1080),
            Size(1280, 960),
        )
        assertEquals(Size(1920, 1080), chooseVideoSize(candidates, preview))
        assertEquals(Size(1280, 720), chooseVideoSize(emptyList(), preview))
    }

    @Test
    fun computeCameraOutputOrientationHandlesFrontAndBackSensors() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backSpec = CameraSelectionInfo(
            cameraId = "0",
            facing = CameraCharacteristics.LENS_FACING_BACK,
            sensorOrientation = 90,
            hasFlash = true,
            previewSize = Size(1280, 960),
            captureSize = Size(1920, 1440),
            videoSize = Size(1280, 720),
        )
        val frontSpec = backSpec.copy(
            cameraId = "1",
            facing = CameraCharacteristics.LENS_FACING_FRONT,
            sensorOrientation = 270,
        )
        assertEquals(90, computeCameraOutputOrientation(app, backSpec))
        assertEquals(270, computeCameraOutputOrientation(app, frontSpec))
    }

    @Test
    fun configurePreviewTransformScalesNonZeroTextureAndSkipsZeroBounds() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val textureView = TextureView(app)
        configurePreviewTransform(textureView, Size(1280, 720), 90, Surface.ROTATION_0)
        assertTrue(textureView.getTransform(null).isIdentity)

        textureView.layout(0, 0, 1000, 1000)
        configurePreviewTransform(textureView, Size(1920, 1080), 90, Surface.ROTATION_0)
        assertFalse(textureView.getTransform(null).isIdentity)

        configurePreviewTransform(textureView, Size(1920, 1080), 90, Surface.ROTATION_90)
        assertFalse(textureView.getTransform(null).isIdentity)

        configurePreviewTransform(textureView, Size(1920, 1080), 90, Surface.ROTATION_180)
        assertFalse(textureView.getTransform(null).isIdentity)
    }

    @Test
    fun formatRecordingDurationAndLoadLocalMediaThumbWork() = runBlocking {
        assertEquals("00:00", formatRecordingDuration(0))
        assertEquals("00:59", formatRecordingDuration(59))
        assertEquals("01:00", formatRecordingDuration(60))
        assertEquals("10:05", formatRecordingDuration(605))

        val app = ApplicationProvider.getApplicationContext<Application>()
        val img = File(app.cacheDir, "cam_thumb.png")
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        img.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val loaded = loadLocalMediaThumb(Uri.fromFile(img), isVideo = false)
        assertNotNull(loaded)
        assertNull(loadLocalMediaThumb(Uri.parse("about:blank"), isVideo = false))
    }
}
