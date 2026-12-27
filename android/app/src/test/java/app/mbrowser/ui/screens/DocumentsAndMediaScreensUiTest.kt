package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.WebDateTimeType
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class DocumentsAndMediaScreensUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun localDocumentHtmlDateTimeAndAttachmentPickerRender() = withReadyTestViewModel { _, vm ->
        composeRule.mainClock.autoAdvance = false
        var step by mutableIntStateOf(0)
        var pickedDate = ""
        val txtSource = LocalDocumentSource(
            name = "readme.md",
            bytes = "# Demo Document\nHello MBrowser".toByteArray(Charsets.UTF_8),
        )
        val dateReq = WebPromptRequest.DateTime(
            id = "d1",
            tabId = "t1",
            title = "Pick Date",
            type = WebDateTimeType.DATE,
            defaultValue = "2026-05-15",
            minValue = "2026-01-01",
            maxValue = "2026-12-31",
            stepValue = "",
            onConfirm = { pickedDate = it },
            onDismiss = {},
        )
        val baseState = vm.uiState.value
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                when (step) {
                    0 -> LocalDocumentScreen(
                        source = txtSource,
                        overlayKeyboard = false,
                        state = baseState,
                        viewModel = vm,
                        onClose = {},
                    )
                    1 -> LocalHtmlViewer(
                        rawHtml = "<html><body><h1>Local Page</h1><p>Content</p></body></html>",
                        extension = "html",
                        searchQuery = "",
                        readerFontSizeSp = 16,
                        filteredColors = MBrowserColors,
                        fullscreen = false,
                        onOpenUrl = {},
                        onUpdateHtmlSource = {},
                        onNotify = {},
                    )
                    2 -> WebDateTimePromptSheet(request = dateReq, onClearPrompt = {})
                    else -> MBrowserAttachmentPickerSheet(
                        title = "Attach file",
                        allowMultiple = false,
                        initialTab = AttachmentPickerTab.FILES,
                        onConfirmItems = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.onNodeWithText("readme.md").assertIsDisplayed()

        composeRule.advanceStep { step = 1 }

        composeRule.advanceStep { step = 2 }
        composeRule.onNodeWithText("Pick Date").assertExists()
        assertTrue(pickedDate.isEmpty())

        composeRule.advanceStep { step = 3 }
        composeRule.onAllNodesWithText("Attach file")[0].assertExists()
    }

    @Test
    fun photoEditorComicAndPdfViewersHandleValidAndInvalidSources() = withReadyTestViewModel { _, vm ->
        composeRule.mainClock.autoAdvance = false
        var step by mutableIntStateOf(0)
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
        val pngBytes = bos.toByteArray()
        bmp.recycle()

        composeRule.setContent {
            MBrowserTheme(preference = if (step == 2) ThemePreference.LIGHT else ThemePreference.DARK) {
                when (step) {
                    0 -> PhotoEditorScreen(
                        source = LocalMediaSource(title = "sample.png", bytes = pngBytes),
                        ocrManager = vm.ocrManager,
                        ocrSettings = OcrSettings(),
                        ocrProxy = { Proxy.NO_PROXY },
                        visionFallback = null,
                        onSaveToGalleryAndDownloads = { _, _, _ -> Result.success("/tmp/ok.png") },
                        onTranslateSnippet = { Result.success(it) },
                        onTranslateImage = { Result.success(it) },
                        translationUsesGoogle = false,
                        onAskAi = {},
                        onOpenOcrSettings = {},
                        onNotify = {},
                        onClose = {},
                    )
                    else -> AdvancedPdfViewer(
                        source = LocalDocumentSource(name = "empty.pdf", bytes = ByteArray(0)),
                        ocrManager = vm.ocrManager,
                        ocrSettings = OcrSettings(),
                        ocrProxy = { Proxy.NO_PROXY },
                        visionFallback = null,
                        onTranslateSnippet = { Result.success(it) },
                        onTranslatePage = { b, _ -> Result.success(b) },
                        onExportTranslation = { _, _, _, _ -> Result.success(Unit) },
                        translationUsesGoogle = false,
                        onAskAi = {},
                        onOpenOcrSettings = {},
                        onNotify = {},
                        onClose = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(400)
        composeRule.onNodeWithText("sample.png").assertIsDisplayed()

        composeRule.advanceStep { step = 1 }
    }
}
