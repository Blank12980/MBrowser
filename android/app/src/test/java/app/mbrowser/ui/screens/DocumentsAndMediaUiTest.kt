package app.mbrowser.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.font.FontFamily
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.BookMetadata
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.BookParagraphKind
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.PhotoEditState
import app.mbrowser.engine.PhotoExportFormat
import app.mbrowser.engine.PhotoMarkupTool
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookNoteColor
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.ui.theme.MBrowserTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DocumentsAndMediaUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun photoEditorAndCameraControlsRenderAndTriggerCallbacks() {
        var closed = false
        var permissionRequested = false
        var shutterClicks = 0
        var selectedMode: CameraCaptureMode? = null
        var activeSheet by mutableStateOf("")

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.DARK) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    PhotoEditorTopBar(
                        title = "photo.jpg",
                        resolutionLabel = "1920×1080",
                        ocrSuffix = " · PaddleOCR",
                        activeTab = PhotoEditorTab.ADJUST,
                        canUndo = true,
                        canRedo = false,
                        hasChanges = true,
                        compareOriginal = false,
                        hasApplyAction = false,
                        onClose = { closed = true },
                        onUndo = {},
                        onRedo = {},
                        onToggleCompare = {},
                        onShare = {},
                        onSaveOrApply = {},
                    )
                    PhotoEditorBottomDeck(
                        activeTab = PhotoEditorTab.ADJUST,
                        zoom = 1.5f,
                        hasOcrLines = true,
                        editState = PhotoEditState(),
                        bitmapAspectRatio = 1f,
                        selectedAdjustParam = AdjustParam.BRIGHTNESS,
                        markupTool = PhotoMarkupTool.BRUSH,
                        markupColor = Color.Red,
                        markupStrokeNorm = 0.01f,
                        onSelectTab = {},
                        onZoomChange = {},
                        onCopyAllOcrText = {},
                        onOpenOcrSettings = {},
                        onApplyEdit = {},
                        onUpdateLiveEditState = {},
                        onCommitLiveEditState = {},
                        onSelectAdjustParam = {},
                        onSelectMarkupTool = {},
                        onSelectMarkupColor = {},
                        onSelectMarkupStroke = {},
                    )
                    CameraPermissionGate(
                        onRequestPermission = { permissionRequested = true },
                        onBackToGallery = {},
                    )
                    Box {
                        CameraViewfinderBottomControls(
                            allowPhoto = true,
                            allowVideo = true,
                            captureMode = CameraCaptureMode.PHOTO,
                            isRecording = false,
                            cameraReady = true,
                            isCapturing = false,
                            showCameraControls = true,
                            flashMode = CameraFlashMode.AUTO,
                            hasFlash = true,
                            canSwitchCamera = true,
                            onSelectCaptureMode = { selectedMode = it },
                            onBackToGallery = {},
                            onShutterClick = { shutterClicks += 1 },
                            onCycleFlash = {},
                            onSwitchCamera = {},
                            onToggleCameraControls = {},
                        )
                    }
                }
                if (activeSheet == "save") {
                    PhotoEditorSaveSheet(
                        exportFormat = PhotoExportFormat.JPEG,
                        exportQuality = 90,
                        isModified = true,
                        savingNow = false,
                        onSelectFormat = {},
                        onChangeQuality = {},
                        onResetAllEdits = {},
                        onSaveCopy = {},
                        onSaveToGallery = {},
                        onDismiss = {},
                    )
                } else if (activeSheet == "sticker") {
                    PhotoEditorTextStickerSheet(
                        draft = "Подпись",
                        onDraftChange = {},
                        onAdd = {},
                        onDismiss = {},
                    )
                }
            }
        }

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        composeRule.onNodeWithText(ctx.getString(R.string.cam_allow_btn)).performScrollTo().performClick()
        assertTrue(permissionRequested)
        composeRule.onNodeWithText(ctx.getString(R.string.cam_video)).performScrollTo().performClick()
        assertEquals(CameraCaptureMode.VIDEO, selectedMode)
        assertEquals(0, shutterClicks)
        activeSheet = "save"
        composeRule.onNodeWithText("JPEG").assertIsDisplayed()
        activeSheet = "sticker"
        composeRule.onNodeWithText("Подпись").assertIsDisplayed()
    }

    @Test
    fun localDocumentBookPdfAndNarrationWidgetsRenderStates() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("1:05", formatAudioMs(65_000L))
        assertEquals("512 B", formatBytesCompact(512L))

        val doc = LocalDocument(
            sections = listOf(
                DocumentSection(
                    title = "Глава 1",
                    text = "Первый абзац книги.",
                    paragraphs = listOf(BookParagraph(text = "Первый абзац книги.", kind = BookParagraphKind.NORMAL)),
                ),
            ),
            sourceText = "# Заголовок 1\nСодержимое",
            markdown = true,
            format = DocumentFormat.MARKDOWN,
            bookMeta = BookMetadata(
                title = "Тестовая книга",
                authors = listOf("Автор Первый"),
                footnotes = mapOf("1" to "Пояснительная сноска."),
            ),
        )
        var pickedFilter: ReaderColorFilter? = null
        var skipClicks = 0
        var activeSheet by mutableStateOf("")

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    LocalDocumentTopChrome(
                        displayTitle = "Глава 1",
                        isBookDoc = true,
                        document = doc,
                        editMode = false,
                        chromeVisible = true,
                        showSearch = false,
                        chromeAnimMs = 0,
                        hasNarrationController = false,
                        narrationState = BookNarrationState(),
                        onBack = {},
                        onOpenContents = {},
                        onOpenNarration = {},
                        onOpenReaderSettings = {},
                        onOpenFilterSheet = {},
                        onEnterFullscreen = {},
                        onToggleSearch = {},
                        onShare = {},
                        onOpenDocMenu = {},
                    )
                    LocalDocumentTranslationBar(
                        isTranslating = false,
                        showTranslation = false,
                        hasTranslatedFile = false,
                        hasTranslatedDocument = false,
                        hasUnsaved = false,
                        translationUsesMlKit = true,
                        onPrimaryClick = {},
                        onSaveTranslatedCopy = {},
                    )
                    LocalDocumentBottomBar(
                        doc = doc,
                        isBookDoc = true,
                        index = 0,
                        count = 1,
                        editMode = false,
                        chromeVisible = true,
                        chromeAnimMs = 0,
                        bookReadingMode = BookReadingMode.CONTINUOUS_FEED,
                        bookProgressFraction = 0.25f,
                        colorFilter = ReaderColorFilter.ORIGINAL,
                        isEditableFormat = false,
                        hasUnsaved = false,
                        readerFontSizeSp = 17,
                        onPageChange = {},
                        onOpenBookContents = {},
                        onOpenFilterSheet = {},
                        onEnterFullscreen = {},
                        onToggleEditMode = {},
                        onChangeReaderFontSize = {},
                        onSave = {},
                        onSaveCopy = {},
                        onExportPdf = {},
                    )
                    BookCoverIntroBlock(
                        meta = doc.bookMeta ?: BookMetadata(),
                        coverImage = null,
                        pageInk = Color.Black,
                        pageSecondary = Color.Gray,
                        fontFamily = FontFamily.Serif,
                        expanded = true,
                        onToggleExpanded = {},
                        onOpenImage = {},
                        imageColorFilter = null,
                    )
                    BookParagraphRow(
                        para = BookParagraph(text = "Выделенный абзац", footnoteIds = listOf("1")),
                        notes = listOf(
                            BookNote(
                                id = "n1",
                                sectionIndex = 0,
                                sectionTitle = "Глава 1",
                                paragraphIndex = 0,
                                quote = "Выделенный",
                                noteText = "Заметка",
                                colorTag = BookNoteColor.ACCENT.wire,
                            ),
                        ),
                        bookmark = null,
                        isSpoken = false,
                        searchQuery = "абзац",
                        fontFamily = FontFamily.Serif,
                        fontSizeSp = 17,
                        pageInk = Color.Black,
                        pageSecondary = Color.Gray,
                        hasFootnotes = true,
                        onTapParagraph = {},
                        onLongPressParagraph = {},
                        onTapNote = {},
                        onTapFootnote = {},
                    )
                    OfficeChip(label = "Лист 1", active = true, onClick = {})
                    SkipPillButton(label = "-15s", onClick = { skipClicks += 1 })
                    SelectableChip(label = "1.5x", active = true, onClick = {})
                    OcrSelectionActionBar(
                        selectedText = "Распознанный фрагмент",
                        canSelectAll = true,
                        onCopy = {},
                        onSelectAll = {},
                        onTranslate = {},
                        onAskAi = {},
                        onSearch = {},
                        onClear = {},
                    )
                    PdfTopAppBar(
                        docTitle = "manual.pdf",
                        activeSession = null,
                        currentPageIndex = 0,
                        hasNativeLayer = true,
                        onClose = {},
                        onToggleSearch = {},
                        onOpenNav = {},
                        onEnterFullscreen = {},
                        onRunOcr = {},
                        onShare = {},
                        onOpenMenu = {},
                    )
                    PdfPasswordGate(
                        wrongPasswordAttempted = true,
                        passwordInput = "",
                        onPasswordInputChange = {},
                        onSubmit = {},
                    )
                }
                if (activeSheet == "pdfMenu") {
                    PdfFileMenuSheet(
                        isInLibrary = false,
                        colorFilter = ReaderColorFilter.ORIGINAL,
                        onAddToLibrary = {},
                        onNotifyAlreadyInLibrary = {},
                        onOpenFilterSheet = {},
                        onEnterFullscreen = {},
                        onPrint = {},
                        onShare = {},
                        onOpenOcrSettings = {},
                        onDismiss = {},
                    )
                } else if (activeSheet == "filter") {
                    ReaderFilterSelectorSheet(
                        current = ReaderColorFilter.ORIGINAL,
                        onSelect = { pickedFilter = it },
                        onDismiss = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Тестовая книга").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.pdf_wrong_password)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(ctx.getString(R.string.nar_rewind_15s)).performScrollTo().performClick()
        assertEquals(1, skipClicks)
        activeSheet = "pdfMenu"
        composeRule.onNodeWithText(ctx.getString(R.string.pdf_file_menu)).assertIsDisplayed()
        activeSheet = "filter"
        composeRule.onNodeWithText(ctx.getString(ReaderColorFilter.SEPIA.labelRes)).performClick()
        assertEquals(ReaderColorFilter.SEPIA, pickedFilter)
    }
}
