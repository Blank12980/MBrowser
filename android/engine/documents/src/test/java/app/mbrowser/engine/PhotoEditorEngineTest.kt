package app.mbrowser.engine

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.engine.ocr.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhotoEditorEngineTest {

    @Test
    fun editHistorySupportsCommitUndoRedoAndReset() {
        val history = PhotoEditHistory()
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        val step1 = PhotoEditState(rotationQuarterTurns = 1)
        history.commit(step1)
        history.commit(step1) // duplicate ignored
        assertTrue(history.canUndo)
        assertEquals(step1, history.current)

        val step2 = step1.copy(flipHorizontal = true)
        history.commit(step2)
        assertEquals(step1, history.undo())
        assertTrue(history.canRedo)
        assertEquals(step2, history.redo())

        val resetState = history.reset()
        assertFalse(resetState.isModified)
        assertTrue(history.canUndo)
    }

    @Test
    fun renderEditedBitmapAppliesTransformsMarkupsAndEncodesFormats() {
        val src = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
        }
        val clamped = PhotoEditorEngine.clampCropRect(NormalizedRect(-0.5f, -0.5f, 1.5f, 1.5f))
        assertEquals(NormalizedRect(0f, 0f, 1f, 1f), clamped)

        val state = PhotoEditState(
            rotationQuarterTurns = 1,
            straightenDegrees = 5f,
            flipHorizontal = true,
            cropRect = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
            filter = PhotoFilterPreset.WARM,
            adjustments = PhotoAdjustments(brightness = 15f, contrast = 10f, vignette = 25f),
            markups = listOf(
                PhotoMarkupItem.Stroke(
                    points = listOf(0.1f to 0.1f, 0.4f to 0.4f),
                    argb = Color.RED,
                    strokeNorm = 0.02f,
                ),
                PhotoMarkupItem.Shape(
                    tool = PhotoMarkupTool.ARROW,
                    start = 0.2f to 0.2f,
                    end = 0.7f to 0.7f,
                    argb = Color.GREEN,
                    strokeNorm = 0.015f,
                ),
                PhotoMarkupItem.PrivacyBlur(NormalizedRect(0.2f, 0.2f, 0.5f, 0.5f)),
                PhotoMarkupItem.TextSticker(text = "OK", nx = 0.5f, ny = 0.5f, argb = Color.WHITE),
            ),
        )
        assertTrue(state.isModified)

        val rendered = PhotoEditorEngine.renderEditedBitmap(src, state, maxOutputEdge = 100)
        assertTrue(rendered.width in 1..100)
        assertTrue(rendered.height in 1..100)

        val pngBytes = PhotoEditorEngine.encodeBitmap(rendered, PhotoExportFormat.PNG)
        val jpgBytes = PhotoEditorEngine.encodeBitmap(rendered, PhotoExportFormat.JPEG, quality = 85)
        val webpBytes = PhotoEditorEngine.encodeBitmap(rendered, PhotoExportFormat.WEBP, quality = 80)
        assertTrue(pngBytes.isNotEmpty())
        assertTrue(jpgBytes.isNotEmpty())
        assertTrue(webpBytes.isNotEmpty())

        val app = ApplicationProvider.getApplicationContext<Application>()
        val decoded = PhotoEditorEngine.decodeSourceBitmap(
            context = app,
            source = LocalMediaSource(title = "edited.png", bytes = pngBytes),
            maxEdgePx = 80,
        )
        assertTrue(decoded.width <= 80 && decoded.height <= 80)

        val oriented = PhotoEditorEngine.orientDecodedBitmap(decoded, ExifInterface.ORIENTATION_ROTATE_90)
        assertTrue(oriented.width > 0 && oriented.height > 0)
        src.recycle()
        rendered.recycle()
        oriented.recycle()
    }
}
