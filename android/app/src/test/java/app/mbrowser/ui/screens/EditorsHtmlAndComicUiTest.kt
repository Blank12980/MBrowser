package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.input.TextFieldValue
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.HtmlDocumentAnalysis
import app.mbrowser.engine.HtmlHeadingItem
import app.mbrowser.engine.HtmlLinkItem
import app.mbrowser.engine.HtmlLinkKind
import app.mbrowser.engine.HtmlViewerTheme
import app.mbrowser.engine.HtmlViewportMode
import app.mbrowser.engine.book.ComicReadingMode
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w480dp-h2400dp")
class EditorsHtmlAndComicUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun codeSpreadsheetHtmlAndComicModesRenderAndExerciseHelpers() {
        val sampleBmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        val analysis = HtmlDocumentAnalysis(
            title = "Local HTML Page",
            description = "Saved article summary",
            language = "en",
            charset = "UTF-8",
            baseHref = "https://example.com/",
            headings = listOf(
                HtmlHeadingItem(1, "h1-intro", "Introduction", 0),
                HtmlHeadingItem(2, "h2-details", "Details", 0),
            ),
            links = listOf(
                HtmlLinkItem("https://example.com/ref", "External Ref", HtmlLinkKind.EXTERNAL),
                HtmlLinkItem("#h2-details", "Details anchor", HtmlLinkKind.ANCHOR),
            ),
            scriptCount = 2,
            styleCount = 1,
            imageCount = 3,
            tableCount = 1,
            wordCount = 250,
            readingMinutes = 2,
            byteSize = 4096,
        )
        val sheets = listOf(
            DocumentSection(
                title = "Data",
                rows = listOf(
                    listOf("Item", "Count"),
                    listOf("Alpha", "10"),
                    listOf("Beta", "2"),
                ),
            ),
            DocumentSection(
                title = "Summary",
                rows = listOf(listOf("Total", "12")),
            ),
        )
        var codeVal by mutableStateOf(TextFieldValue("fun main() {\n" + """    println("hi")""" + "\n}"))
        var step by mutableIntStateOf(0)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Box(Modifier.fillMaxSize()) {
                    when (step) {
                        0 -> CodeAndTextEditor(
                            extension = "kt",
                            value = codeVal,
                            onValueChange = { codeVal = it },
                            onError = { Unit },
                        )
                        1 -> CodeAndTextEditor(
                            extension = "html",
                            value = TextFieldValue("<h1>Hello</h1>"),
                            onValueChange = { Unit },
                            onError = { Unit },
                        )
                        2 -> SpreadsheetViewerEditor(
                            initialSheets = sheets,
                            editable = true,
                            searchQuery = "Alpha",
                            onSheetsChanged = { Unit },
                        )
                        3 -> HtmlInspectorSheet(
                            analysis = analysis,
                            allowJavaScript = false,
                            onJumpToHeading = { Unit },
                            onOpenExternalUrl = { Unit },
                            onCopyUrl = { Unit },
                            onDismiss = { Unit },
                        )
                        4 -> HtmlDisplaySettingsSheet(
                            theme = HtmlViewerTheme.SEPIA,
                            viewportMode = HtmlViewportMode.DESKTOP,
                            allowJavaScript = true,
                            zoomPercent = 115,
                            onSelectTheme = { Unit },
                            onSelectViewport = { Unit },
                            onToggleJavaScript = { Unit },
                            onChangeZoom = { Unit },
                            onDismiss = { Unit },
                        )
                        5 -> ComicZoomablePageViewport(
                            image = sampleBmp,
                            pageIndex = 0,
                            readingMode = ComicReadingMode.MANGA_RTL,
                            composeFilter = null,
                            onStepPrev = { Unit },
                            onStepNext = { Unit },
                            onToggleChrome = { Unit },
                        )
                        6 -> ComicWebtoonStrip(
                            pageCount = 2,
                            initialPage = 0,
                            showTranslated = false,
                            composeFilter = null,
                            loadPage = { sampleBmp },
                            loadTranslatedPage = { sampleBmp },
                            onVisiblePageChanged = { Unit },
                            onToggleChrome = { Unit },
                        )
                        7 -> ComicExportFormatSheet(
                            onSelectFormat = { Unit },
                            onDismiss = { Unit },
                        )
                        8 -> ComicFileMenuSheet(
                            readingMode = ComicReadingMode.WEBTOON,
                            colorFilter = ReaderColorFilter.ORIGINAL,
                            isInLibrary = false,
                            hasAddToLibrary = true,
                            onChangeMode = { Unit },
                            onAddToLibrary = { Unit },
                            onOpenFilterSheet = { Unit },
                            onClearTranslationCache = { Unit },
                            onEnterFullscreen = { Unit },
                            onDismiss = { Unit },
                        )
                    }
                }
            }
        }
        (0..8).forEach { next -> composeRule.advanceStep { step = next } }
        assertTrue(compareSpreadsheetCells("2", "10") < 0)
        assertTrue(compareSpreadsheetCells("apple", "banana") < 0)
        assertTrue(composeRule.onAllNodesWithText("Settings", substring = true).fetchSemanticsNodes().isNotEmpty() ||
            composeRule.onAllNodesWithText("Webtoon", substring = true).fetchSemanticsNodes().isNotEmpty())
    }
}
