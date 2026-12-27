package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.WebDateTimeType
import app.mbrowser.engine.WebPromptRequest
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
@Config(qualifiers = "w480dp-h2400dp")
class AppFinalHeadroomUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dateTimePromptsPhotoEditorAndAttachmentPickerRenderAllVariants() = withReadyTestViewModel { _, vm ->
        val bmp = Bitmap.createBitmap(48, 36, Bitmap.Config.ARGB_8888)
        val pngBytes = ByteArrayOutputStream().use {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
        val mediaSrc = LocalMediaSource(title = "photo.png", bytes = pngBytes, mimeType = "image/png", openInEditMode = true)
        val dateReqs = listOf(
            WebPromptRequest.DateTime("d1", "t1", "Pick date", WebDateTimeType.DATE, "2026-05-10", "2020-01-01", "2030-12-31", "1", { Unit }, { Unit }),
            WebPromptRequest.DateTime("d2", "t1", "Pick time", WebDateTimeType.TIME, "14:30", "08:00", "22:00", "60", { Unit }, { Unit }),
            WebPromptRequest.DateTime("d3", "t1", "Pick month", WebDateTimeType.MONTH, "2026-05", "2020-01", "2030-12", "1", { Unit }, { Unit }),
            WebPromptRequest.DateTime("d4", "t1", "Pick week", WebDateTimeType.WEEK, "2026-W19", "2025-W01", "2027-W52", "1", { Unit }, { Unit }),
            WebPromptRequest.DateTime("d5", "t1", "Pick datetime", WebDateTimeType.DATETIME_LOCAL, "2026-05-10T14:30", "", "", "60", { Unit }, { Unit }),
        )
        var step by mutableIntStateOf(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        in 0..4 -> WebDateTimePromptSheet(request = dateReqs[step], onClearPrompt = { Unit })
                        5 -> PhotoEditorScreen(
                            source = mediaSrc,
                            ocrManager = vm.ocrManager,
                            ocrSettings = OcrSettings(),
                            ocrProxy = { Proxy.NO_PROXY },
                            visionFallback = null,
                            onSaveToGalleryAndDownloads = { _, _, _ -> Result.success("saved") },
                            onTranslateSnippet = { Result.success("ok") },
                            onTranslateImage = { Result.success(bmp) },
                            translationUsesGoogle = false,
                            onAskAi = { Unit },
                            onOpenOcrSettings = { Unit },
                            onNotify = { Unit },
                            onClose = { Unit },
                        )
                        6 -> MBrowserAttachmentPickerSheet(
                            title = "Attach media",
                            allowMultiple = true,
                            initialTab = AttachmentPickerTab.GALLERY,
                            onConfirmUris = { Unit },
                            onDismiss = { Unit },
                        )
                    }
                }
            }
        }
        (0..6).forEach { next -> composeRule.advanceStep { step = next } }
        assertTrue(composeRule.onAllNodesWithText("Attach media", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
