package app.mbrowser.ui.screens

import android.app.Application
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.util.Base64
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PhotoMarkupTool
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.ui.RootOverlaysHost
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class AppUiHeadroomCoverageUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun samplePngDataUrl(): String {
        val bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        return "data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    @Test
    fun headroomScreensOverlaysAndHelpersRenderCleanly() = withReadyTestViewModel { app, vm ->
        val baseState = vm.uiState.value
        val dataUrl = samplePngDataUrl()
        val imgRef = PromptImageRefDto("sample.png", dataUrl, 1.2)
        val pointImgTranslated = PointImageContextState(
            imageId = "img-tr",
            imageUrl = "https://example.com/img.png",
            contextId = "ctx-tr",
            alt = "Diagram caption",
            targetLanguage = "fr",
            translatedLanguage = "ru",
            hasCachedTranslation = true,
            showingTranslated = true,
            cachedDataUrl = dataUrl,
            originalPreviewUrl = dataUrl,
            appliedToPage = false,
            isTranslating = true,
        )
        var step by mutableIntStateOf(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                val showMenu = remember(step) { mutableStateOf(step == 7) }
                val showProxy = remember(step) { mutableStateOf(step == 8) }
                val showTranslator = remember(step) { mutableStateOf(step == 9) }
                val showSiteInfo = remember(step) { mutableStateOf(step == 10) }
                val showReader = remember(step) { mutableStateOf(step == 11) }
                val showAiLogOpts = remember(step) { mutableStateOf(step == 12) }
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> ExtensionsScreen(vm, onBack = { Unit })
                        1 -> StorageConcurrencyScreen(baseState, vm, onBack = { Unit })
                        2 -> SearchSettingsSubScreen(baseState, vm, onBack = { Unit })
                        3 -> HomeSettingsSubScreen(baseState, vm, onBack = { Unit })
                        4 -> PointImageDialog(pointImgTranslated, vm)
                        5 -> LogImagePreviewItem(imgRef, onInspect = { Unit }, onDownload = { Unit })
                        6 -> AiLogImageFullscreenViewer(
                            images = listOf(imgRef),
                            currentIndex = 0,
                            onSelectIndex = { Unit },
                            onDownload = { Unit },
                            onShare = { Unit },
                            onDecodeBytes = { byteArrayOf(1, 2) to "image/png" },
                            onEditAndOcr = { Unit },
                            onDismiss = { Unit },
                        )
                        7, 8, 9, 10, 11, 12 -> RootOverlaysHost(
                            state = baseState,
                            viewModel = vm,
                            showMenuSheet = showMenu,
                            showProxySiteDialog = showProxy,
                            showTranslatorSheet = showTranslator,
                            showSiteInfoSheet = showSiteInfo,
                            showReaderSettings = showReader,
                            showAiLogOptionsSheet = showAiLogOpts,
                        )
                        13 -> CropOverlayBox(
                            crop = NormalizedRect(0.1f, 0.1f, 0.9f, 0.9f),
                            aspectRatio = 1f,
                            bitmapAspectRatio = 1.5f,
                            onCropChange = { Unit },
                        )
                        14 -> MarkupDrawingOverlay(
                            tool = PhotoMarkupTool.BRUSH,
                            colorArgb = 0xFFFF0000.toInt(),
                            strokeNorm = 0.01f,
                            onAddMarkup = { Unit },
                            onRequestTextSticker = { _, _ -> Unit },
                        )
                        15 -> DarkToolChip(label = "Adjust", active = true, enabled = true, onClick = { Unit })
                        16 -> PdfNoteInputSheet(
                            pageIndex = 0,
                            noteDraft = "Note text",
                            onNoteDraftChange = { Unit },
                            onAddNote = { Unit },
                            onDismiss = { Unit },
                        )
                    }
                }
            }
        }
        (0..16).forEach { next -> composeRule.advanceStep { step = next } }

        assertTrue(composeRule.onAllNodesWithText("Note text", substring = true).fetchSemanticsNodes().isNotEmpty())
        val crop = computeCenteredCropRectForAspect(1f, 2f, NormalizedRect(0f, 0f, 1f, 1f))
        assertTrue(crop.left > 0f && crop.right < 1f)

        var notified = ""
        copyPdfTextToClipboard(app, "Copied PDF line") { notified = it }
        assertTrue(notified.isNotBlank())

        val copiedFile = copyPdfForShare(app, null, LocalDocumentSource("demo.pdf", bytes = byteArrayOf(1, 2, 3, 4)))
        assertNotNull(copiedFile)
        assertEquals(4L, copiedFile?.length())

        val outOk = ByteArrayOutputStream()
        assertTrue(copyStreamWithCancellation(ByteArrayInputStream(byteArrayOf(5, 6)), outOk, null))
        assertEquals(2, outOk.size())
        val cancelled = CancellationSignal().apply { cancel() }
        assertFalse(copyStreamWithCancellation(ByteArrayInputStream(byteArrayOf(5, 6)), ByteArrayOutputStream(), cancelled))

        val ctxApp = ApplicationProvider.getApplicationContext<Application>()
        assertNotNull(ctxApp.filesDir)
    }
}
