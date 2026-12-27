package app.mbrowser.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.mbrowser.R
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.engine.book.BookStateStore
import app.mbrowser.ui.theme.DialogKeyboardMode
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun LocalDocumentSpecializedDialog(
    source: LocalDocumentSource,
    overlayKeyboard: Boolean,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onClose: () -> Unit,
): Boolean {
    if (source.extension in setOf("cbz", "cbr")) {
        var addedInSession by remember(source) { mutableStateOf(false) }
        val comicInLib = addedInSession || remember(state.libraryBooks, source) { viewModel.docs.isSourceInLibrary(source) }
        var lastComicFrac by remember(source) { mutableFloatStateOf(0f) }
        var lastComicLoc by remember(source) { mutableStateOf("") }
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Box(Modifier.fillMaxSize().testTag(MBrowserTestTags.LOCAL_DOCUMENT_SCREEN)) {
                val isIncognito = state.activeTab.incognito
                val targetLang = state.activeTab.targetLanguage
                LocalComicViewer(
                    source = source,
                    onTranslate = viewModel.translation::translateComicPage,
                    onExit = onClose,
                    isInLibrary = comicInLib,
                    isIncognito = isIncognito,
                    targetLang = targetLang,
                    onAddToLibrary = if (isIncognito) null else {
                        {
                            viewModel.docs.addLocalDocumentToLibrary(source) { _, _ ->
                                addedInSession = true
                                if (lastComicLoc.isNotBlank()) {
                                    viewModel.docs.syncLibraryBookProgress(
                                        source = source,
                                        progressFraction = lastComicFrac,
                                        locationLabel = lastComicLoc,
                                    )
                                }
                            }
                        }
                    },
                    onPageProgressChanged = { curPage, totalPages ->
                        if (!isIncognito && totalPages > 0) {
                            val frac = if (totalPages == 1) 1f else ((curPage + 1).toFloat() / totalPages.toFloat()).coerceIn(0f, 1f)
                            val loc = appStr(R.string.doc_page_of_total, "Page %1\$d / %2\$d", curPage + 1, totalPages)
                            lastComicFrac = frac
                            lastComicLoc = loc
                            viewModel.docs.syncLibraryBookProgress(
                                source = source,
                                progressFraction = frac,
                                locationLabel = loc,
                            )
                        }
                    },
                )
            }
        }
        return true
    }

    if (source.extension == "pdf") {
        var addedInSession by remember(source) { mutableStateOf(false) }
        val pdfInLib = addedInSession || remember(state.libraryBooks, source) { viewModel.docs.isSourceInLibrary(source) }
        var lastPdfFrac by remember(source) { mutableFloatStateOf(0f) }
        var lastPdfLoc by remember(source) { mutableStateOf("") }
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            DialogKeyboardMode(overlayKeyboard)
            Box(Modifier.fillMaxSize().testTag(MBrowserTestTags.LOCAL_DOCUMENT_SCREEN)) {
                AdvancedPdfViewer(
                    source = source,
                    ocrManager = viewModel.ocrManager,
                    ocrSettings = state.ocrSettings,
                    ocrProxy = viewModel.privacy::resolveOcrJavaProxy,
                    visionFallback = remember(
                        state.aiModels,
                        state.aiProviders,
                        state.aiApiKeys,
                        state.aiFeatureRouting,
                        state.proxyProfiles,
                        state.globalProxyId,
                        state.proxyKillSwitch,
                    ) {
                        viewModel.aiModels.resolveOcrVisionFallback()
                    },
                    narrationDeps = remember(state.aiModels, state.ttsVoices, state.translationSettings.offlineOnly) {
                        PdfNarrationDeps(
                            ttsModels = viewModel.aiModels.tts.availableBookTtsModels(viewModel.aiModels::resolveModelRuntime),
                            availableVoices = viewModel.aiModels.tts::availableBookTtsVoices,
                            resolvePipeline = viewModel.aiModels::resolveBookTtsPipeline,
                            onTelemetryLogs = viewModel.aiModels::recordBookAiTelemetry,
                            onPersistBufferAhead = viewModel.aiModels.tts::updateTtsModelBufferAheadMinutes,
                            onOpenModelsSettings = viewModel.aiModels::openModelsSettingsFromReader,
                            onOpenModelCatalog = {
                                viewModel.docs.closeLocalDocument()
                                viewModel.downloads.openModelCatalogFromNotification()
                            },
                        )
                    },
                    onTranslateSnippet = viewModel.translation::translateSnippetQuick,
                    onTranslatePage = viewModel.translation::translatePdfPage,
                    onExportTranslation = viewModel.translation::exportTranslatedPdf,
                    translationUsesGoogle = listOf(state.translationSettings.engine(false), state.translationSettings.engine(true))
                        .contains(app.mbrowser.engine.translation.TranslationEngineKind.ML_KIT),
                    onAskAi = viewModel.pointText::openAgentWithSnippet,
                    onOpenOcrSettings = viewModel.profiles::openOcrSettings,
                    onNotify = viewModel.diagnostics::notifyStatus,
                    onClose = onClose,
                    isInLibrary = pdfInLib,
                    isIncognito = state.activeTab.incognito,
                    onAddToLibrary = if (state.activeTab.incognito) null else {
                        {
                            viewModel.docs.addLocalDocumentToLibrary(source) { _, _ ->
                                addedInSession = true
                                if (lastPdfLoc.isNotBlank()) {
                                    viewModel.docs.syncLibraryBookProgress(
                                        source = source,
                                        progressFraction = lastPdfFrac,
                                        locationLabel = lastPdfLoc,
                                    )
                                }
                            }
                        }
                    },
                    onPageProgressChanged = { curPage, totalPages ->
                        if (!state.activeTab.incognito && totalPages > 0) {
                            val frac = if (totalPages == 1) 1f else ((curPage + 1).toFloat() / totalPages.toFloat()).coerceIn(0f, 1f)
                            val loc = appStr(R.string.doc_page_of_total, "Page %1\$d / %2\$d", curPage + 1, totalPages)
                            lastPdfFrac = frac
                            lastPdfLoc = loc
                            viewModel.docs.syncLibraryBookProgress(
                                source = source,
                                progressFraction = frac,
                                locationLabel = loc,
                            )
                        }
                    },
                )
            }
        }
        return true
    }
    return false
}

@Composable
internal fun BoxScope.LocalDocumentOverlaySheets(
    context: Context,
    source: LocalDocumentSource,
    doc: LocalDocument?,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    bookStore: BookStateStore,
    bookPrefs: SharedPreferences,
    bookId: String?,
    bookState: BookReadingState?,
    isBookDoc: Boolean,
    index: Int,
    count: Int,
    visibleBookPara: Int,
    draftText: String,
    fullscreen: Boolean,
    editMode: Boolean,
    showFilterSheet: Boolean,
    showContents: Boolean,
    showReaderSettingsSheet: Boolean,
    showDocMenuSheet: Boolean,
    showNarrationSheet: Boolean,
    showSearch: Boolean,
    contentsInitialTab: Int,
    colorFilter: ReaderColorFilter,
    bookReadingMode: BookReadingMode,
    bookReaderTheme: BookReaderTheme,
    bookFontSizeSp: Int,
    bookSerifFont: Boolean,
    bookDictTapMode: Boolean = false,
    narrationController: BookNarrationController?,
    narrationState: BookNarrationState,
    onPageChange: (Int) -> Unit,
    onJumpToBookPosition: (Int, Int) -> Unit,
    onUpdateColorFilter: (ReaderColorFilter) -> Unit,
    onExitFullscreen: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onDismissFilterSheet: () -> Unit,
    onDismissContents: () -> Unit,
    onDismissReaderSettings: () -> Unit,
    onDismissDocMenu: () -> Unit,
    onDismissNarrationSheet: () -> Unit,
    onToggleBookmarkAt: (Int, String, Int, String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onChangeReadingMode: (BookReadingMode) -> Unit,
    onChangeReaderTheme: (BookReaderTheme) -> Unit,
    onChangeSerifFont: (Boolean) -> Unit,
    onChangeFontSizeSp: (Int) -> Unit,
    onChangeDictionaryTapMode: (Boolean) -> Unit = {},
    onToggleSearch: () -> Unit,
    onSearchHeading: (String) -> Unit = {},
    onSaveMessage: (String?) -> Unit,
    onSaveCopy: () -> Unit,
    onExportPdf: () -> Unit,
    onShare: () -> Unit,
) {
    if (fullscreen && !editMode && doc != null) {
        LocalDocumentFullscreenPill(
            count = count,
            index = index,
            colorFilter = colorFilter,
            onPrevPage = { onPageChange(index - 1) },
            onNextPage = { onPageChange(index + 1) },
            onOpenFilterSheet = onOpenFilterSheet,
            onExitFullscreen = onExitFullscreen,
        )
    }
    if (showFilterSheet) {
        ReaderFilterSelectorSheet(
            current = colorFilter,
            onSelect = {
                onUpdateColorFilter(it)
                saveReaderColorFilter(context, it)
            },
            onDismiss = onDismissFilterSheet,
        )
    }
    if (showContents && doc != null) {
        if (isBookDoc) {
            LocalBookNavigationSheet(
                doc = doc,
                sourceName = source.name,
                bookState = bookState,
                currentPage = index,
                visibleBookPara = visibleBookPara,
                contentsInitialTab = contentsInitialTab,
                onJumpTo = onJumpToBookPosition,
                onToggleBookmarkAt = onToggleBookmarkAt,
                onDeleteBookmark = onDeleteBookmark,
                onDeleteNote = onDeleteNote,
                onShareNotes = { notes -> shareBookNotesMarkdown(context, bookStore, doc, source.name, notes) },
                onDismiss = onDismissContents,
            )
        } else {
            LocalDocumentTocSheet(
                doc = doc,
                draftText = draftText,
                currentPage = index,
                onSelectPage = onPageChange,
                onSelectHeading = onSearchHeading,
                onDismiss = onDismissContents,
            )
        }
    }
    val inLibrary = remember(state.libraryBooks, source, bookId) { viewModel.docs.isSourceInLibrary(source, bookId.orEmpty()) }
    if (showReaderSettingsSheet && isBookDoc && doc != null) {
        LocalBookReaderSettingsSheet(
            doc = doc,
            index = index,
            visibleBookPara = visibleBookPara,
            bookState = bookState,
            bookReadingMode = bookReadingMode,
            bookReaderTheme = bookReaderTheme,
            bookFontSizeSp = bookFontSizeSp,
            bookSerifFont = bookSerifFont,
            bookDictTapMode = bookDictTapMode,
            colorFilter = colorFilter,
            showSearch = showSearch,
            inLibrary = inLibrary,
            bookPrefs = bookPrefs,
            onChangeReadingMode = onChangeReadingMode,
            onChangeReaderTheme = onChangeReaderTheme,
            onChangeSerifFont = onChangeSerifFont,
            onChangeFontSizeSp = onChangeFontSizeSp,
            onChangeDictionaryTapMode = onChangeDictionaryTapMode,
            onAddToLibrary = { viewModel.docs.addLocalDocumentToLibrary(source) { _, msg -> onSaveMessage(msg) } },
            onToggleSearch = onToggleSearch,
            onToggleBookmarkAt = onToggleBookmarkAt,
            onOpenFilterSheet = onOpenFilterSheet,
            onEnterFullscreen = onEnterFullscreen,
            onShare = onShare,
            onDismiss = onDismissReaderSettings,
        )
    }
    if (showDocMenuSheet && !isBookDoc && doc != null) {
        LocalDocumentMenuSheet(
            inLibrary = inLibrary,
            onAddToLibrary = { viewModel.docs.addLocalDocumentToLibrary(source) { _, msg -> onSaveMessage(msg) } },
            onSaveCopy = onSaveCopy,
            onExportPdf = onExportPdf,
            onShare = onShare,
            onDismiss = onDismissDocMenu,
        )
    }
    val canShowNarrationSheet = showNarrationSheet && isBookDoc && doc != null
    if (canShowNarrationSheet && narrationController != null) {
        val safeDoc = requireNotNull(doc)
        val ttsModels = remember(state.aiModels, state.translationSettings.offlineOnly) {
            viewModel.aiModels.tts.availableBookTtsModels(viewModel.aiModels::resolveModelRuntime)
        }
        val activePipeline = remember(
            state.aiModels,
            state.ttsVoices,
            state.aiApiKeys,
            state.aiProviders,
            state.aiFeatureRouting,
            state.translationSettings.offlineOnly,
            narrationState.selectedTtsModelId,
            narrationState.selectedVoiceEntityId,
        ) {
            viewModel.aiModels.resolveBookTtsPipeline(
                narrationState.selectedTtsModelId,
                narrationState.selectedVoiceEntityId,
            )
        }
        val availableVoices = remember(state.ttsVoices, activePipeline?.ttsModel?.id) {
            activePipeline?.let { viewModel.aiModels.tts.availableBookTtsVoices(it.ttsModel.id) }.orEmpty()
        }
        BookNarrationSheet(
            narrationState = narrationState,
            sectionTitle = safeDoc.sections.getOrNull(narrationState.sectionIndex)?.title.orEmpty(),
            currentSectionIndex = index,
            currentSectionTitle = safeDoc.sections.getOrNull(index)?.title.orEmpty(),
            currentParagraphIndex = visibleBookPara,
            ttsModels = ttsModels,
            availableVoices = availableVoices,
            activePipeline = activePipeline,
            controller = narrationController,
            onOpenModelsSettings = {
                narrationController.stop()
                viewModel.aiModels.openModelsSettingsFromReader()
            },
            onOpenModelCatalog = {
                narrationController.stop()
                viewModel.docs.closeLocalDocument()
                viewModel.downloads.openModelCatalogFromNotification()
            },
            onDismiss = onDismissNarrationSheet,
        )
    }
}
