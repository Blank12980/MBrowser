@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookAudioChunkStore
import app.mbrowser.engine.book.BookBookmark
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.engine.book.BookStateStore
import app.mbrowser.engine.book.resolveBookStateId
import app.mbrowser.engine.readLocalDocument
import app.mbrowser.ui.theme.DialogKeyboardMode
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
internal fun LocalDocumentScreen(
    source: LocalDocumentSource,
    overlayKeyboard: Boolean,
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val c = MBrowserColors
    val scope = rememberCoroutineScope()

    if (LocalDocumentSpecializedDialog(source, overlayKeyboard, state, viewModel, onClose)) return

    var document by remember(source) { mutableStateOf<LocalDocument?>(null) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var page by rememberSaveable(source.path ?: source.uri?.toString() ?: source.name) { mutableIntStateOf(0) }
    var readerFontSizeSp by rememberSaveable { mutableIntStateOf(16) }
    var editMode by remember(source) { mutableStateOf(source.startInEditMode) }
    var draft by remember(source) { mutableStateOf(TextFieldValue()) }
    var savedText by remember(source) { mutableStateOf("") }
    var editableSections by remember(source) { mutableStateOf<List<DocumentSection>>(emptyList()) }
    var sectionsDirty by remember(source) { mutableStateOf(false) }
    var search by remember(source) { mutableStateOf("") }
    var showSearch by remember(source) { mutableStateOf(false) }
    var showContents by remember(source) { mutableStateOf(false) }
    var fullscreen by remember(source) { mutableStateOf(false) }
    var colorFilter by remember { mutableStateOf(loadSavedReaderColorFilter(context)) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var saveMessage by remember(source) { mutableStateOf<String?>(null) }
    var confirmClose by remember(source) { mutableStateOf(false) }
    var confirmLossyOverwrite by remember(source) { mutableStateOf(false) }
    var translatedFile by remember(source) { mutableStateOf<File?>(null) }
    var translatedDocument by remember(source) { mutableStateOf<LocalDocument?>(null) }
    var showTranslation by remember(source) { mutableStateOf(false) }
    var translationJob by remember(source) { mutableStateOf<Job?>(null) }

    val bookPrefs = remember { context.getSharedPreferences("mbrowser_book_prefs", Context.MODE_PRIVATE) }
    val bookStore = remember { BookStateStore(File(context.filesDir, "book_state")) }
    val bookSaveMutex = remember(source) { Mutex() }
    val audioChunkStore = remember { BookAudioChunkStore(File(context.filesDir, "book_audio")) }
    var bookId by remember(source) { mutableStateOf<String?>(null) }
    var bookState by remember(source) { mutableStateOf<BookReadingState?>(null) }
    var visibleBookPara by remember(source) { mutableIntStateOf(0) }
    var bookJumpRequest by remember(source) { mutableStateOf<BookJumpTarget?>(null) }
    var showNarrationSheet by remember(source) { mutableStateOf(false) }
    var showReaderSettingsSheet by remember(source) { mutableStateOf(false) }
    var showDocMenuSheet by remember(source) { mutableStateOf(false) }
    var contentsInitialTab by remember(source) { mutableIntStateOf(0) }
    var chromeVisible by remember(source) { mutableStateOf(true) }
    var bookReadingMode by remember {
        mutableStateOf(BookReadingMode.fromWire(bookPrefs.getString("reading_mode", BookReadingMode.CONTINUOUS_FEED.wire)))
    }
    var bookReaderTheme by remember {
        val raw = bookPrefs.getString("book_theme", BookReaderTheme.SYSTEM.name).orEmpty()
        mutableStateOf(runCatching { BookReaderTheme.valueOf(raw) }.getOrDefault(BookReaderTheme.SYSTEM))
    }
    var bookFontSizeSp by remember { mutableIntStateOf(bookPrefs.getInt("font_sp", 18).coerceIn(13, 26)) }
    var bookSerifFont by remember { mutableStateOf(if (bookPrefs.contains("serif")) bookPrefs.getBoolean("serif", true) else true) }
    var bookDictTapMode by remember { mutableStateOf(bookPrefs.getBoolean("dict_tap_mode", false)) }

    val translatable = source.extension in setOf("docx", "epub")
    DisposableEffect(translatedFile) {
        val file = translatedFile
        onDispose { file?.delete() }
    }
    val translationMime = if (source.extension == "epub") "application/epub+zip"
    else "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    val saveTranslation = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(translationMime)) { uri ->
        val file = translatedFile
        if (uri != null && file != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(context.contentResolver.openOutputStream(uri)).use { output ->
                        file.inputStream().use { input -> input.copyTo(output) }
                    }
                }
            }
            val okMsg = appStr(R.string.doc_translated_copy_saved, "Translated copy saved")
            val errMsg = appStr(R.string.doc_save_copy_failed, "Failed to save copy")
            saveMessage = if (result.isSuccess) okMsg else errMsg
        }
    }

    val hasUnsaved = (document?.sourceText != null && draft.text != savedText) || sectionsDirty
    val close = { if (hasUnsaved) confirmClose = true else onClose() }

    LaunchedEffect(source) {
        val result = withContext(Dispatchers.IO) { runCatching { readLocalDocument(context, source) } }
        result.onSuccess { doc ->
            savedText = doc.sourceText.orEmpty()
            draft = TextFieldValue(savedText)
            editableSections = doc.sections
            sectionsDirty = false
            if (doc.format == DocumentFormat.BOOK) {
                val resolvedTitle = doc.bookMeta?.title?.takeIf { it.isNotBlank() } ?: source.name
                val totalChars = doc.bookMeta?.totalChars ?: doc.sections.sumOf { it.charCount }
                val id = resolveBookStateId(doc, source, bookStore, totalChars)
                val loaded = withContext(Dispatchers.IO) { bookStore.load(id, resolvedTitle) }
                bookId = id
                bookState = loaded
                if (loaded.lastSectionIndex in doc.sections.indices) {
                    page = loaded.lastSectionIndex
                    visibleBookPara = loaded.lastParagraphIndex
                }
            }
            document = doc
        }.onFailure { err ->
            error = err.message ?: appStr(R.string.dict_read_file_failed, "Could not read file")
        }
    }

    val saveCopyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mimeForLocalDocumentExtension(source.extension)),
    ) { uri ->
        if (uri != null && document != null) {
            val snapText = draft.text
            val snapSections = editableSections
            val snapDirty = sectionsDirty
            scope.launch {
                val bytes = buildLocalDocumentSaveBytes(source.extension, snapSections, snapDirty, snapText)
                if (writeLocalDocumentToUri(context, uri, bytes).isSuccess) {
                    savedText = snapText
                    if (editableSections === snapSections) sectionsDirty = false
                    saveMessage = appStr(R.string.doc_copy_saved, "Copy saved")
                } else saveMessage = appStr(R.string.doc_write_copy_failed, "Failed to write copy")
            }
        }
    }

    fun executeOverwrite(localFile: File) {
        val snapText = draft.text
        val snapSections = editableSections
        val snapDirty = sectionsDirty
        scope.launch {
            val bytes = buildLocalDocumentSaveBytes(source.extension, snapSections, snapDirty, snapText)
            if (overwriteLocalDocumentFile(localFile, bytes).isSuccess) {
                savedText = snapText
                if (editableSections === snapSections) sectionsDirty = false
                saveMessage = appStr(R.string.doc_changes_saved_in, "Changes saved to %1\$s", localFile.name)
            } else saveCopyLauncher.launch(source.name)
        }
    }

    fun saveInPlaceOrCopy() {
        val doc = document ?: return
        val localFile = source.path?.let(::File)?.takeIf { it.isFile && it.canWrite() }
        if (localFile == null) { saveCopyLauncher.launch(source.name); return }
        if (doc.isTruncated || doc.hasUnsupportedFeatures) { confirmLossyOverwrite = true; return }
        executeOverwrite(localFile)
    }

    fun shareDocument() {
        if (document == null) return
        scope.launch {
            val bytes = buildLocalDocumentSaveBytes(source.extension, editableSections, sectionsDirty, draft.text)
            sharePreparedDocument(context, source.name, bytes) { msg -> saveMessage = msg }
        }
    }

    fun exportAsPdf() {
        val doc = document ?: return
        scope.launch {
            exportLocalDocumentToPdf(context, source.name, doc, draft.text, editableSections)
                .onSuccess { pdfFile -> saveMessage = appStr(R.string.doc_pdf_saved_as, "PDF saved: %1\$s", pdfFile.name) }
                .onFailure { err -> saveMessage = appStr(R.string.doc_pdf_export_err, "PDF export error: %1\$s", err.message.orEmpty()) }
        }
    }

    val isEditableFormat = remember(document, source) {
        document?.sourceText != null || source.extension in setOf("docx", "docm", "xlsx", "xlsm", "pptx", "pptm")
    }
    val isIncognito = state.activeTab.incognito

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DialogKeyboardMode(overlayKeyboard)
        DialogImmersiveFullscreen(fullscreen && !editMode)
        val filteredColors = remember(c, colorFilter, editMode) {
            if (editMode) c else colorFilter.applyToPalette(c)
        }
        val doc = if (showTranslation && !editMode) translatedDocument ?: document else document
        val isBookDoc = doc?.format == DocumentFormat.BOOK
        val count = doc?.sections?.size ?: 0
        val index = page.coerceIn(0, (count - 1).coerceAtLeast(0))

        val narrationMutator = remember { mutableStateOf<((BookReadingState) -> BookReadingState) -> Unit>({}) }
        val narrationController = rememberManagedBookNarrationController(
            context, doc, source.name, bookId, bookState, audioChunkStore,
            page, viewModel, onUpdatePage = { page = it }, onMutateBookState = { fn -> narrationMutator.value(fn) },
            isIncognito = isIncognito,
        )
        val narrationState by narrationController?.state?.collectAsStateWithLifecycle()
            ?: remember { mutableStateOf(BookNarrationState()) }

        fun updateBookState(transform: (BookReadingState) -> BookReadingState) {
            val cur = bookState ?: return
            val updated = transform(cur)
            bookState = updated
            if (isIncognito) return
            scope.launch(Dispatchers.IO) { bookSaveMutex.withLock { bookStore.save(updated) } }
        if (isBookDoc) {
            val secTitle = doc?.sections?.getOrNull(updated.lastSectionIndex)?.title
                ?.ifBlank { appStr(R.string.nar_chapter_n, "Chapter %1\$d", updated.lastSectionIndex + 1) }.orEmpty()
            viewModel.docs.syncLibraryBookProgress(
                source, updated.bookId, updated.overallProgressFraction,
                secTitle, updated.notes.size, updated.bookmarks.size,
            )
        }
        }
        narrationMutator.value = ::updateBookState

        fun toggleBookmarkAt(secIdx: Int, secTitle: String, paraIdx: Int, excerpt: String) {
            updateBookState { cur ->
                val exists = cur.bookmarks.any { it.sectionIndex == secIdx && it.paragraphIndex == paraIdx }
                val nextBookmarks = if (exists) {
                    cur.bookmarks.filterNot { it.sectionIndex == secIdx && it.paragraphIndex == paraIdx }
                } else {
                    cur.bookmarks + BookBookmark(
                        id = UUID.randomUUID().toString(),
                        sectionIndex = secIdx,
                        sectionTitle = secTitle,
                        paragraphIndex = paraIdx,
                        excerpt = excerpt,
                    )
                }
                cur.copy(bookmarks = nextBookmarks)
            }
        }

        val displayTitle = doc?.bookMeta?.title?.takeIf { it.isNotBlank() } ?: source.name

        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.LOCAL_DOCUMENT_SCREEN)
                .background(if (fullscreen && !editMode) filteredColors.canvas else c.canvas),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (fullscreen && !editMode) filteredColors.canvas else c.canvas)
                    .then(
                        if (fullscreen && !editMode) Modifier
                        else Modifier
                            .statusBarsPadding()
                            .then(if (overlayKeyboard) Modifier else Modifier.imePadding())
                            .navBarBottomUnlessIme(overlayKeyboard)
                    ),
            ) {
                val reducedMotion = LocalReducedMotion.current
                val chromeAnimMs = if (reducedMotion) 0 else 180
                if (!fullscreen || editMode) {
                    LocalDocumentTopChrome(
                        displayTitle = displayTitle,
                        isBookDoc = isBookDoc,
                        document = document,
                        editMode = editMode,
                        chromeVisible = chromeVisible,
                        showSearch = showSearch,
                        chromeAnimMs = chromeAnimMs,
                        hasNarrationController = narrationController != null,
                        narrationState = narrationState,
                        onBack = close,
                        onOpenContents = {
                            contentsInitialTab = 0
                            showContents = true
                        },
                        onOpenNarration = {
                            narrationController?.showPanel(index)
                            showNarrationSheet = true
                        },
                        onOpenReaderSettings = { showReaderSettingsSheet = true },
                        onOpenFilterSheet = { showFilterSheet = true },
                        onEnterFullscreen = { fullscreen = true },
                        onToggleSearch = { showSearch = !showSearch },
                        onShare = ::shareDocument,
                        onOpenDocMenu = { showDocMenuSheet = true },
                    )
                }

                val canShowTranslation = translatable && document != null && !editMode
    // Keep file concise: helper dialogs live in LocalDocumentFileActions.kt.
                if (canShowTranslation && !fullscreen) {
                    val usesMlKit = listOf(state.translationSettings.engine(false), state.translationSettings.engine(true))
                        .contains(app.mbrowser.engine.translation.TranslationEngineKind.ML_KIT)
                    LocalDocumentTranslationBar(
                        isTranslating = translationJob != null,
                        showTranslation = showTranslation,
                        hasTranslatedFile = translatedFile != null,
                        hasTranslatedDocument = translatedDocument != null,
                        hasUnsaved = hasUnsaved,
                        translationUsesMlKit = usesMlKit,
                        onPrimaryClick = {
                            if (translationJob != null) {
                                translationJob?.cancel()
                            } else if (translatedDocument != null) {
                                showTranslation = !showTranslation
                            } else {
                                translationJob = scope.launch {
                                    try {
                                        viewModel.translation.translatePackagedDocument(source).onSuccess { file ->
                                            translatedFile = file
                                            translatedDocument = withContext(Dispatchers.IO) {
                                                readLocalDocument(context, LocalDocumentSource(source.name, path = file.absolutePath))
                                            }
                                            showTranslation = true
                                        }.onFailure { err ->
                                            saveMessage = err.message ?: appStr(R.string.doc_translate_failed, "Failed to translate doc")
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: java.io.IOException) {
                                        val fallback = appStr(R.string.doc_open_translation_failed, "Failed to open translation")
                                        saveMessage = failure.message ?: fallback
                                        translatedFile = null
                                    } catch (failure: IllegalStateException) {
                                        val fallback = appStr(R.string.doc_open_translation_failed, "Failed to open translation")
                                        saveMessage = failure.message ?: fallback
                                        translatedFile = null
                                    } finally {
                                        translationJob = null
                                    }
                                }
                            }
                        },
                        onSaveTranslatedCopy = {
                            saveTranslation.launch(source.name.substringBeforeLast('.') + "-translated." + source.extension)
                        },
                    )
                }

                if (showSearch && (!fullscreen || editMode)) {
                    LocalDocumentSearchBar(
                        doc = doc,
                        isBookDoc = isBookDoc,
                        index = index,
                        search = search,
                        draftText = draft.text,
                        onSearchChange = { search = it },
                        onCloseSearch = { showSearch = false },
                        onJumpToBookMatch = { sIdx, pIdx ->
                            page = sIdx
                            bookJumpRequest = BookJumpTarget(sIdx, pIdx)
                        },
                    )
                }

                LocalDocumentBodySwitch(
                    error = error,
                    doc = doc,
                    source = source,
                    index = index,
                    editMode = editMode,
                    editableSections = editableSections,
                    draft = draft,
                    search = search,
                    showSearch = showSearch,
                    readerFontSizeSp = readerFontSizeSp,
                    filteredColors = filteredColors,
                    colorFilter = colorFilter,
                    fullscreen = fullscreen,
                    isBookDoc = isBookDoc,
                    bookReadingMode = bookReadingMode,
                    bookReaderTheme = bookReaderTheme,
                    bookFontSizeSp = bookFontSizeSp,
                    bookSerifFont = bookSerifFont,
                    bookDictTapMode = bookDictTapMode,
                    bookState = bookState,
                    bookJumpRequest = bookJumpRequest,
                    narrationController = narrationController,
                    narrationState = narrationState,
                    viewModel = viewModel,
                    onEditableSectionsChanged = { updated, dirty ->
                        editableSections = updated
                        sectionsDirty = dirty
                    },
                    onDraftChange = { draft = it },
                    onPageChange = { page = it },
                    onVisibleParaChange = { visibleBookPara = it },
                    onUpdateBookState = ::updateBookState,
                    onToggleBookmarkAt = ::toggleBookmarkAt,
                    onConsumedJump = { bookJumpRequest = null },
                    onToggleChrome = { chromeVisible = !chromeVisible },
                    onScrollDirectionChanged = { scrollingDown -> chromeVisible = !scrollingDown },
                    onSaveMessage = { saveMessage = it },
                    onCloseDoc = close,
                    modifier = Modifier.weight(1f),
                )

                val showMiniBarChrome = !fullscreen || editMode
                val canShowMiniBar = isBookDoc && narrationController != null && narrationState.visible
                if (canShowMiniBar && showMiniBarChrome) {
                    val spokenSecTitle = doc?.sections?.getOrNull(narrationState.sectionIndex)?.title.orEmpty()
                    BookNarrationMiniBar(
                        narrationState = narrationState,
                        sectionTitle = spokenSecTitle,
                        controller = narrationController,
                        onOpenSheet = { showNarrationSheet = true },
                        onCloseBar = { narrationController.hideBar() },
                    )
                }

                if (doc != null && (!fullscreen || editMode)) {
                    LocalDocumentBottomBar(
                        doc = doc,
                        isBookDoc = isBookDoc,
                        index = index,
                        count = count,
                        editMode = editMode,
                        chromeVisible = chromeVisible,
                        chromeAnimMs = chromeAnimMs,
                        bookReadingMode = bookReadingMode,
                        bookProgressFraction = bookState?.overallProgressFraction ?: 0f,
                        colorFilter = colorFilter,
                        isEditableFormat = isEditableFormat,
                        hasUnsaved = hasUnsaved,
                        readerFontSizeSp = readerFontSizeSp,
                        onPageChange = { page = it },
                        onOpenBookContents = {
                            contentsInitialTab = 0
                            showContents = true
                        },
                        onOpenFilterSheet = { showFilterSheet = true },
                        onEnterFullscreen = { fullscreen = true },
                        onToggleEditMode = {
                            fullscreen = false
                            editMode = !editMode
                        },
                        onChangeReaderFontSize = { readerFontSizeSp = it },
                        onSave = ::saveInPlaceOrCopy,
                        onSaveCopy = { saveCopyLauncher.launch(source.name) },
                        onExportPdf = ::exportAsPdf,
                    )
                }

                saveMessage?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.positive,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }

            LocalDocumentOverlaySheets(
                context = context,
                source = source,
                doc = doc,
                state = state,
                viewModel = viewModel,
                bookStore = bookStore,
                bookPrefs = bookPrefs,
                bookId = bookId,
                bookState = bookState,
                isBookDoc = isBookDoc,
                index = index,
                count = count,
                visibleBookPara = visibleBookPara,
                draftText = draft.text,
                fullscreen = fullscreen,
                editMode = editMode,
                showFilterSheet = showFilterSheet,
                showContents = showContents,
                showReaderSettingsSheet = showReaderSettingsSheet,
                showDocMenuSheet = showDocMenuSheet,
                showNarrationSheet = showNarrationSheet,
                showSearch = showSearch,
                contentsInitialTab = contentsInitialTab,
                colorFilter = colorFilter,
                bookReadingMode = bookReadingMode,
                bookReaderTheme = bookReaderTheme,
                bookFontSizeSp = bookFontSizeSp,
                bookSerifFont = bookSerifFont,
                bookDictTapMode = bookDictTapMode,
                narrationController = narrationController,
                narrationState = narrationState,
                onPageChange = { page = it },
                onJumpToBookPosition = { targetSec, targetPara ->
                    page = targetSec
                    bookJumpRequest = BookJumpTarget(targetSec, targetPara)
                },
                onUpdateColorFilter = { colorFilter = it },
                onExitFullscreen = { fullscreen = false },
                onEnterFullscreen = { fullscreen = true },
                onOpenFilterSheet = { showFilterSheet = true },
                onDismissFilterSheet = { showFilterSheet = false },
                onDismissContents = { showContents = false },
                onDismissReaderSettings = { showReaderSettingsSheet = false },
                onDismissDocMenu = { showDocMenuSheet = false },
                onDismissNarrationSheet = { showNarrationSheet = false },
                onToggleBookmarkAt = ::toggleBookmarkAt,
                onDeleteBookmark = { bmId -> updateBookState { cur -> cur.copy(bookmarks = cur.bookmarks.filterNot { it.id == bmId }) } },
                onDeleteNote = { noteId -> updateBookState { cur -> cur.copy(notes = cur.notes.filterNot { it.id == noteId }) } },
                onChangeReadingMode = { mode ->
                    val keepSec = index; val keepPara = visibleBookPara
                    bookReadingMode = mode; bookJumpRequest = BookJumpTarget(keepSec, keepPara)
                },
                onChangeReaderTheme = { bookReaderTheme = it }, onChangeSerifFont = { bookSerifFont = it },
                onChangeFontSizeSp = { bookFontSizeSp = it }, onChangeDictionaryTapMode = { bookDictTapMode = it },
                onToggleSearch = { showSearch = !showSearch; if (showSearch) chromeVisible = true },
                onSearchHeading = { heading -> search = heading; showSearch = true; chromeVisible = true },
                onSaveMessage = { saveMessage = it }, onSaveCopy = { saveCopyLauncher.launch(source.name) },
                onExportPdf = ::exportAsPdf, onShare = ::shareDocument,
            )
        }
    }

    if (confirmClose) {
        AgentActionDialog(
            stringResource(R.string.doc_discard_title), stringResource(R.string.doc_discard_sub),
            { confirmClose = false }, onClose, stringResource(R.string.common_close),
        )
    }
    if (confirmLossyOverwrite) {
        AgentActionDialog(
            stringResource(R.string.doc_overwrite_lossy_title), stringResource(R.string.doc_overwrite_lossy_sub),
            { confirmLossyOverwrite = false },
            { confirmLossyOverwrite = false; source.path?.let(::File)?.takeIf { it.isFile && it.canWrite() }?.let(::executeOverwrite) },
            stringResource(R.string.doc_overwrite_anyway),
        )
    }
}
