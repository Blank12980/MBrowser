@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.AiModelRole
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.LocalDocumentWriters
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.readLocalDocument
import app.mbrowser.engine.book.BookAudioChunkStore
import app.mbrowser.engine.book.BookBookmark
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookNoteColor
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.engine.book.BookStateStore
import app.mbrowser.engine.book.computeBookId
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.DialogKeyboardMode
import app.mbrowser.ui.theme.LocalMBrowserColors
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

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

    if (source.extension in setOf("cbz", "cbr")) {
        val comicInLib = remember(state.libraryBooks, source) { viewModel.docs.isSourceInLibrary(source) }
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            LocalComicViewer(
                source = source,
                onTranslate = viewModel.translation::translateComicPage,
                onExit = onClose,
                isInLibrary = comicInLib,
                onAddToLibrary = { viewModel.docs.addLocalDocumentToLibrary(source) },
            )
        }
        return
    }

    if (source.extension == "pdf") {
        val pdfInLib = remember(state.libraryBooks, source) { viewModel.docs.isSourceInLibrary(source) }
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            DialogKeyboardMode(overlayKeyboard)
            AdvancedPdfViewer(
                source = source,
                ocrManager = viewModel.ocrManager,
                ocrSettings = state.ocrSettings,
                ocrProxy = remember(state.globalProxyId, state.proxyProfiles, state.activeTab.incognito) {
                    viewModel.privacy.resolveOcrJavaProxy()
                },
                visionFallback = remember(state.aiModels, state.aiProviders, state.aiApiKeys, state.aiFeatureRouting) {
                    viewModel.aiModels.resolveOcrVisionFallback()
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
                onAddToLibrary = { viewModel.docs.addLocalDocumentToLibrary(source) },
                onPageProgressChanged = { curPage, totalPages ->
                    if (totalPages > 0) {
                        val frac = if (totalPages == 1) 1f else ((curPage + 1).toFloat() / totalPages.toFloat()).coerceIn(0f, 1f)
                        viewModel.docs.syncLibraryBookProgress(
                            source = source,
                            progressFraction = frac,
                            locationLabel = "Стр. ${curPage + 1} / $totalPages",
                        )
                    }
                },
            )
        }
        return
    }

    var document by remember(source) { mutableStateOf<LocalDocument?>(null) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var page by rememberSaveable(source.name) { mutableIntStateOf(0) }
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
    var translatedFile by remember(source) { mutableStateOf<File?>(null) }
    var translatedDocument by remember(source) { mutableStateOf<LocalDocument?>(null) }
    var showTranslation by remember(source) { mutableStateOf(false) }
    var translationJob by remember(source) { mutableStateOf<Job?>(null) }

    // Book reading progress, notes, bookmarks & audiobook narration state
    val bookPrefs = remember { context.getSharedPreferences("mbrowser_book_prefs", Context.MODE_PRIVATE) }
    val bookStore = remember { BookStateStore(File(context.filesDir, "book_state")) }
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
        mutableStateOf(
            runCatching {
                BookReaderTheme.valueOf(bookPrefs.getString("book_theme", BookReaderTheme.SYSTEM.name).orEmpty())
            }.getOrDefault(BookReaderTheme.SYSTEM)
        )
    }
    var bookFontSizeSp by remember { mutableIntStateOf(bookPrefs.getInt("font_sp", 18).coerceIn(13, 26)) }
    var bookSerifFont by remember {
        mutableStateOf(if (bookPrefs.contains("serif")) bookPrefs.getBoolean("serif", true) else true)
    }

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
            saveMessage = if (result.isSuccess) "Переведённая копия сохранена" else "Не удалось сохранить копию"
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
                val id = computeBookId(
                    docName = source.name,
                    sourcePathOrUri = source.path ?: source.uri?.toString(),
                    bookTitle = doc.bookMeta?.title,
                    totalChars = totalChars,
                )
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
            error = err.message ?: "Не удалось прочитать файл"
        }
    }

    fun buildBytesForSave(doc: LocalDocument): ByteArray {
        val ext = source.extension
        return when {
            ext == "xlsx" || ext == "xlsm" -> LocalDocumentWriters.writeXlsxBytes(editableSections)
            ext == "docx" || ext == "docm" -> LocalDocumentWriters.writeDocxBytes(editableSections)
            ext == "pptx" || ext == "pptm" -> LocalDocumentWriters.writePptxBytes(editableSections)
            ext in setOf("csv", "tsv", "tab") -> {
                val content = if (sectionsDirty) {
                    LocalDocumentWriters.serializeSeparatedRows(
                        editableSections.firstOrNull()?.rows.orEmpty(),
                        tsv = ext != "csv",
                    )
                } else {
                    draft.text
                }
                content.toByteArray(Charsets.UTF_8)
            }
            else -> draft.text.toByteArray(Charsets.UTF_8)
        }
    }

    val saveCopyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            when (source.extension) {
                "csv" -> "text/csv"
                "tsv", "tab" -> "text/tab-separated-values"
                "md", "mdown", "markdown", "mdx" -> "text/markdown"
                "json" -> "application/json"
                "html", "htm" -> "text/html"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                else -> "text/plain"
            }
        )
    ) { uri ->
        val doc = document ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = buildBytesForSave(doc)
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    }
                }
                if (res.isSuccess) {
                    savedText = draft.text
                    sectionsDirty = false
                    saveMessage = "Копия сохранена"
                } else {
                    saveMessage = "Не удалось записать копию"
                }
            }
        }
    }

    fun saveInPlaceOrCopy() {
        val doc = document ?: return
        val localFile = source.path?.let(::File)?.takeIf { it.isFile && it.canWrite() }
        if (localFile != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = buildBytesForSave(doc)
                        val tmp = File(localFile.parentFile, "${localFile.name}.tmp")
                        tmp.writeBytes(bytes)
                        if (localFile.exists()) localFile.delete()
                        check(tmp.renameTo(localFile)) { "Ошибка перезаписи" }
                    }
                }
                if (res.isSuccess) {
                    savedText = draft.text
                    sectionsDirty = false
                    saveMessage = "Изменения сохранены в ${localFile.name}"
                } else {
                    saveCopyLauncher.launch(source.name)
                }
            }
        } else {
            saveCopyLauncher.launch(source.name)
        }
    }

    fun shareDocument() {
        val doc = document ?: return
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val out = File(context.cacheDir, "share_docs").apply { mkdirs() }
                        .let { File(it, source.name.ifBlank { "document.txt" }) }
                    out.writeBytes(buildBytesForSave(doc))
                    out
                }.getOrNull()
            }
            if (file == null || !file.isFile) {
                saveMessage = "Не удалось подготовить файл для отправки"
                return@launch
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, source.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun exportAsPdf() {
        val doc = document ?: return
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val baseName = source.name.substringBeforeLast('.').ifBlank { "document" }
                    val pdfDir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                    val outDir = File(pdfDir, "exported_pdf")
                    val outFile = File(outDir, "${baseName}_${System.currentTimeMillis() % 10000}.pdf")
                    val textBody = if (doc.sourceText != null) draft.text else editableSections.joinToString("\n\n") { s ->
                        val header = if (s.title.isNotBlank()) s.title + "\n" else ""
                        val rowsTxt = if (s.rows.isNotEmpty()) s.rows.joinToString("\n") { it.joinToString(" | ") } else s.text
                        header + rowsTxt
                    }
                    LocalDocumentWriters.exportTextDocumentToPdf(outFile, source.name, textBody)
                }
            }
            res.onSuccess { pdfFile ->
                saveMessage = "PDF сохранён: ${pdfFile.name}"
            }.onFailure { err ->
                saveMessage = "Ошибка экспорта PDF: ${err.message}"
            }
        }
    }

    val isEditableFormat = remember(document, source) {
        val ext = source.extension
        document?.sourceText != null || ext in setOf("docx", "xlsx", "pptx")
    }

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

        val narrationController = remember(doc, bookId) {
            val activeDoc = doc
            val id = bookId
            if (activeDoc != null && activeDoc.format == DocumentFormat.BOOK && id != null) {
                BookNarrationController(
                    context = context,
                    bookId = id,
                    bookTitle = activeDoc.bookMeta?.title?.ifBlank { source.name } ?: source.name,
                    sections = activeDoc.sections,
                    chunkStore = audioChunkStore,
                    resolvePipeline = { explicitModelId, explicitVoiceId ->
                        viewModel.aiModels.resolveBookTtsPipeline(explicitModelId, explicitVoiceId)
                    },
                    onTelemetryLogs = { logs -> viewModel.aiModels.recordBookAiTelemetry(logs) },
                    onActiveSectionChanged = { secIdx -> page = secIdx },
                    onPersistAudioPosition = { secIdx, chkIdx, posMs, speed ->
                        val cur = bookState ?: return@BookNarrationController
                        val next = cur.copy(
                            lastAudioSectionIndex = secIdx,
                            lastAudioChunkIndex = chkIdx,
                            lastAudioPositionMs = posMs,
                            lastAudioSpeed = speed,
                            hasSavedAudioPosition = true,
                        )
                        bookState = next
                        scope.launch(Dispatchers.IO) { bookStore.save(next) }
                    },
                    initialSectionIndex = bookState?.lastAudioSectionIndex ?: page,
                    initialChunkIndex = bookState?.lastAudioChunkIndex ?: 0,
                    initialPositionMs = bookState?.lastAudioPositionMs ?: 0L,
                    initialPlaybackSpeed = bookState?.lastAudioSpeed ?: 1.0f,
                    hasSavedAudioPosition = bookState?.hasSavedAudioPosition == true,
                    initialTtsModelId = bookState?.lastTtsModelId,
                    initialVoiceEntityId = bookState?.lastVoiceEntityId,
                    onPersistAudioSelection = { mId, vId ->
                        val cur = bookState ?: return@BookNarrationController
                        val next = cur.copy(lastTtsModelId = mId, lastVoiceEntityId = vId)
                        bookState = next
                        scope.launch(Dispatchers.IO) { bookStore.save(next) }
                    },
                    onPersistBufferAheadMinutes = { mId, mins ->
                        viewModel.aiModels.tts.updateTtsModelBufferAheadMinutes(mId, mins)
                    },
                )
            } else null
        }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, narrationController) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                    narrationController?.persistPositionNow()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        DisposableEffect(narrationController) {
            onDispose { narrationController?.release() }
        }
        val narrationState by narrationController?.state?.collectAsStateWithLifecycle()
            ?: remember { mutableStateOf(BookNarrationState()) }

        fun updateBookState(transform: (BookReadingState) -> BookReadingState) {
            val cur = bookState ?: return
            val updated = transform(cur)
            bookState = updated
            scope.launch(Dispatchers.IO) { bookStore.save(updated) }
            val secTitle = doc?.sections?.getOrNull(updated.lastSectionIndex)?.title
                ?.ifBlank { "Глава ${updated.lastSectionIndex + 1}" }.orEmpty()
            viewModel.docs.syncLibraryBookProgress(
                source = source,
                bookStateId = updated.bookId,
                progressFraction = updated.overallProgressFraction,
                locationLabel = secTitle,
                notesCount = updated.notes.size,
                bookmarksCount = updated.bookmarks.size,
            )
        }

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

        fun shareBookNotesMarkdown(currentDoc: LocalDocument, notes: List<BookNote>) {
            val md = bookStore.exportNotesAsMarkdown(
                bookTitle = currentDoc.bookMeta?.title?.ifBlank { source.name } ?: source.name,
                authors = currentDoc.bookMeta?.authors.orEmpty(),
                notes = notes,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/markdown"
                putExtra(Intent.EXTRA_TEXT, md)
            }
            context.startActivity(Intent.createChooser(intent, "Поделиться заметками").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        val displayTitle = doc?.bookMeta?.title?.takeIf { it.isNotBlank() } ?: source.name

        Box(
            modifier = Modifier
                .fillMaxSize()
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
                if (isBookDoc) {
                    AnimatedVisibility(
                        visible = chromeVisible || showSearch || editMode,
                        enter = expandVertically(tween(chromeAnimMs)) + fadeIn(tween(chromeAnimMs)),
                        exit = shrinkVertically(tween(chromeAnimMs)) + fadeOut(tween(chromeAnimMs)),
                    ) {
                        MBrowserCompactTopBar(displayTitle, onBack = close, trailing = {
                            MBrowserIconButton(
                                icon = MBrowserIcons.Book,
                                contentDescription = "Навигация и заметки",
                                onClick = {
                                    contentsInitialTab = 0
                                    showContents = true
                                },
                            )
                            if (narrationController != null) {
                                MBrowserIconButton(
                                    icon = MBrowserIcons.Headphones,
                                    contentDescription = "Озвучить книгу",
                                    onClick = {
                                        narrationController.showPanel(index)
                                        showNarrationSheet = true
                                    },
                                    tint = if (narrationState.visible || narrationState.hasSavedPosition) c.accent else c.ink,
                                )
                            }
                            MBrowserIconButton(
                                icon = MBrowserIcons.Tune,
                                contentDescription = "Настройки чтения",
                                onClick = { showReaderSettingsSheet = true },
                            )
                        })
                    }
                } else {
                    MBrowserCompactTopBar(displayTitle, onBack = close, trailing = {
                        if (document != null && !editMode) {
                            MBrowserIconButton(MBrowserIcons.Filter, "Фильтр чтения", onClick = { showFilterSheet = true })
                            MBrowserIconButton(MBrowserIcons.Fullscreen, "На весь экран", onClick = { fullscreen = true })
                        }
                        if (document != null) {
                            MBrowserIconButton(MBrowserIcons.Search, "Найти в документе", onClick = { showSearch = !showSearch })
                        }
                        if ((document?.sections?.size ?: 0) > 1 || document?.format == DocumentFormat.MARKDOWN) {
                            MBrowserIconButton(
                                icon = MBrowserIcons.Book,
                                contentDescription = "Навигация и заметки",
                                onClick = {
                                    contentsInitialTab = 0
                                    showContents = true
                                },
                            )
                        }
                        if (document != null) {
                            MBrowserIconButton(MBrowserIcons.Share, "Поделиться файлом", onClick = ::shareDocument)
                            MBrowserIconButton(MBrowserIcons.More, "Меню файла", onClick = { showDocMenuSheet = true })
                        }
                    })
                }
            }

            val canShowTranslationBar = translatable && document != null && !editMode
            if (canShowTranslationBar && !fullscreen) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = when {
                        translationJob != null -> "Остановить перевод"
                        showTranslation -> "Оригинал"
                        translatedFile != null -> "Перевод"
                        else -> "Перевести документ"
                    }
                    MBrowserTextButton(label, onClick = {
                        if (translationJob != null) {
                            translationJob?.cancel()
                        } else if (translatedDocument != null) {
                            showTranslation = !showTranslation
                        } else {
                            translationJob = scope.launch {
                                runCatching {
                                    viewModel.translation.translatePackagedDocument(source).onSuccess { file ->
                                        translatedFile = file
                                        translatedDocument = withContext(Dispatchers.IO) {
                                            readLocalDocument(context, LocalDocumentSource(source.name, path = file.absolutePath))
                                        }
                                        showTranslation = true
                                    }.onFailure { error ->
                                        saveMessage = error.message ?: "Не удалось перевести документ"
                                    }
                                }.onFailure { failure ->
                                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                                    saveMessage = failure.message ?: "Не удалось открыть перевод"
                                    translatedFile = null
                                }
                                translationJob = null
                            }
                        }
                    }, enabled = !hasUnsaved)
                    if (translatedDocument != null) {
                        MBrowserTextButton("Сохранить копию", onClick = {
                            saveTranslation.launch(source.name.substringBeforeLast('.') + "-translated." + source.extension)
                        })
                    }
                }
                if (showTranslation && listOf(state.translationSettings.engine(false), state.translationSettings.engine(true))
                        .contains(app.mbrowser.engine.translation.TranslationEngineKind.ML_KIT)
                ) GoogleTranslationAttribution(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }

            if (showSearch && (!fullscreen || editMode)) {
                val bookMatches = remember(doc, search) {
                    if (!isBookDoc || search.isBlank() || doc == null) emptyList()
                    else {
                        val q = search.trim()
                        val out = mutableListOf<Triple<Int, Int, String>>()
                        for ((sIdx, sec) in doc.sections.withIndex()) {
                            val paras = if (sec.paragraphs.isNotEmpty()) {
                                sec.paragraphs.map { it.text }
                            } else {
                                sec.text.split(Regex("""\n\s*\n"""))
                            }
                            for ((pIdx, pText) in paras.withIndex()) {
                                val hitIdx = pText.indexOf(q, ignoreCase = true)
                                if (hitIdx >= 0) {
                                    val from = (hitIdx - 28).coerceAtLeast(0)
                                    val to = (hitIdx + q.length + 52).coerceAtMost(pText.length)
                                    val snippet = (if (from > 0) "…" else "") +
                                        pText.substring(from, to).replace('\n', ' ') +
                                        (if (to < pText.length) "…" else "")
                                    out.add(Triple(sIdx, pIdx, snippet))
                                    if (out.size >= 40) break
                                }
                            }
                            if (out.size >= 40) break
                        }
                        out
                    }
                }
                val searchable = if (doc?.sourceText != null) draft.text else doc?.sections?.getOrNull(index)?.let { section ->
                    section.text.ifBlank { section.rows.joinToString("\n") { it.joinToString("\t") } }
                }.orEmpty()
                val matchCount = remember(searchable, search) {
                    if (search.isBlank()) 0 else Regex(Regex.escape(search), RegexOption.IGNORE_CASE).findAll(searchable).count()
                }
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    MBrowserTextField(
                        value = search,
                        label = if (isBookDoc) "Поиск по всей книге" else "Поиск в документе",
                        onValueChange = { search = it },
                    )
                    if (isBookDoc || search.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = when {
                                    search.isBlank() -> "Введите слово или фразу"
                                    isBookDoc -> "Найдено фрагментов: ${bookMatches.size}"
                                    else -> "Совпадений: $matchCount"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                            if (isBookDoc) {
                                MBrowserTextButton("Закрыть", onClick = { showSearch = false })
                            }
                        }
                    }
                    val showMatchesList = search.isNotBlank() && isBookDoc && doc != null
                    if (showMatchesList && bookMatches.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .padding(top = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(bookMatches) { _, (sIdx, pIdx, snippet) ->
                                val secTitle = doc.sections.getOrNull(sIdx)?.title?.ifBlank { "Глава ${sIdx + 1}" } ?: "Глава ${sIdx + 1}"
                                RuleListRow(
                                    title = secTitle,
                                    detail = snippet,
                                    active = sIdx == index,
                                    onClick = {
                                        page = sIdx
                                        bookJumpRequest = BookJumpTarget(sIdx, pIdx)
                                    },
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = c.divider)
            }

            CompositionLocalProvider(LocalMBrowserColors provides filteredColors) {
            when {
                error != null -> Box(Modifier.weight(1f).padding(20.dp)) {
                    StatusBox("Не удалось открыть файл", error.orEmpty(), SemanticTone.ERROR)
                }
                doc == null -> Box(Modifier.weight(1f).padding(20.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
                }
                doc.format == DocumentFormat.SPREADSHEET -> {
                    SpreadsheetViewerEditor(
                        initialSheets = editableSections,
                        editable = editMode || source.extension in setOf("csv", "tsv", "tab", "xlsx"),
                        searchQuery = search.takeIf { showSearch }.orEmpty(),
                        onSheetsChanged = { updated ->
                            editableSections = updated
                            sectionsDirty = true
                            if (source.extension in setOf("csv", "tsv", "tab")) {
                                val nextCsv = LocalDocumentWriters.serializeSeparatedRows(
                                    updated.firstOrNull()?.rows.orEmpty(),
                                    tsv = source.extension != "csv",
                                )
                                draft = TextFieldValue(nextCsv, TextRange(nextCsv.length))
                            }
                            saveMessage = null
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                editMode && doc.sourceText != null -> {
                    CodeAndTextEditor(
                        extension = source.extension,
                        value = draft,
                        onValueChange = { next ->
                            draft = next
                            saveMessage = null
                        },
                        onError = { msg -> saveMessage = msg },
                        modifier = Modifier.weight(1f),
                    )
                }
                doc.format == DocumentFormat.BOOK || doc.format == DocumentFormat.PRESENTATION || doc.format == DocumentFormat.WORD_DOC -> {
                    RichBookAndOfficeViewer(
                        docName = source.name,
                        document = doc,
                        currentSectionIdx = index,
                        onSectionChange = { page = it },
                        editMode = editMode,
                        editableSections = editableSections,
                        onEditableSectionsChange = { next ->
                            editableSections = next
                            sectionsDirty = true
                            saveMessage = null
                        },
                        onOpenImage = { img ->
                            viewModel.docs.openLocalMedia(
                                LocalMediaSource(
                                    title = img.caption.ifBlank { "Иллюстрация" },
                                    bytes = img.bytes,
                                )
                            )
                        },
                        modifier = Modifier.weight(1f),
                        colorFilter = colorFilter,
                        fullscreen = fullscreen,
                        readingMode = bookReadingMode,
                        readerTheme = bookReaderTheme,
                        fontSizeSp = bookFontSizeSp,
                        serifFont = bookSerifFont,
                        bookState = if (isBookDoc) bookState else null,
                        onSaveBookProgress = if (isBookDoc) { secIdx, paraIdx, offsetPx, fraction ->
                            updateBookState { cur ->
                                cur.copy(
                                    lastSectionIndex = secIdx,
                                    lastParagraphIndex = paraIdx,
                                    lastScrollOffsetPx = offsetPx,
                                    overallProgressFraction = fraction,
                                )
                            }
                        } else null,
                        onVisiblePositionChanged = { secIdx, p ->
                            if (bookReadingMode == BookReadingMode.CONTINUOUS_FEED) {
                                page = secIdx
                            }
                            visibleBookPara = p
                        },
                        onAddOrUpdateNote = if (isBookDoc) { existingId, secIdx, secTitle, paraIdx, quote, noteText, colorTag ->
                            updateBookState { cur ->
                                val nextNotes = if (existingId != null) {
                                    cur.notes.map { n ->
                                        if (n.id == existingId) {
                                            n.copy(noteText = noteText, colorTag = colorTag, updatedAtMs = System.currentTimeMillis())
                                        } else n
                                    }
                                } else {
                                    cur.notes + BookNote(
                                        id = UUID.randomUUID().toString(),
                                        sectionIndex = secIdx,
                                        sectionTitle = secTitle,
                                        paragraphIndex = paraIdx,
                                        quote = quote,
                                        noteText = noteText,
                                        colorTag = colorTag,
                                    )
                                }
                                cur.copy(notes = nextNotes)
                            }
                        } else null,
                        onDeleteNote = if (isBookDoc) { noteId ->
                            updateBookState { cur -> cur.copy(notes = cur.notes.filterNot { it.id == noteId }) }
                        } else null,
                        onToggleBookmark = if (isBookDoc) { secIdx, secTitle, paraIdx, excerpt ->
                            toggleBookmarkAt(secIdx, secTitle, paraIdx, excerpt)
                        } else null,
                        onNarrateFromPosition = if (isBookDoc && narrationController != null) { secIdx, paraIdx ->
                            narrationController.startFrom(secIdx, paraIdx)
                        } else null,
                        onTranslateSnippet = viewModel.translation::translateSnippetQuick,
                        onAskAi = { snippet ->
                            viewModel.pointText.openAgentWithSnippet(snippet)
                        },
                        searchQuery = search.takeIf { showSearch }.orEmpty(),
                        jumpRequest = bookJumpRequest,
                        onConsumedJump = { bookJumpRequest = null },
                        activeNarrationSectionIdx = if (isBookDoc &&
                            narrationState.phase != app.mbrowser.engine.book.BookNarrationPhase.IDLE
                        ) narrationState.sectionIndex else null,
                        activeNarrationParagraphs = if (isBookDoc &&
                            narrationState.phase != app.mbrowser.engine.book.BookNarrationPhase.IDLE
                        ) narrationState.activeParagraphRange else null,
                        autoScrollNarration = narrationState.autoScrollText,
                        onToggleChrome = if (isBookDoc) {
                            { chromeVisible = !chromeVisible }
                        } else null,
                        onScrollDirectionChanged = if (isBookDoc) { scrollingDown ->
                            chromeVisible = !scrollingDown
                        } else null,
                    )
                }
                else -> {
                    // Markdown, Code, JSON, HTML, Plain Text reading view
                    val section = doc.sections[index]
                    val currentText = if (doc.sourceText != null) draft.text else section.text
                    SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
                            contentPadding = PaddingValues(vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (doc.markdown) {
                                item {
                                    MarkdownContent(
                                        text = currentText,
                                        search = search.takeIf { showSearch }.orEmpty(),
                                        fontSizeSp = readerFontSizeSp,
                                        onOpenUrl = { url ->
                                            viewModel.tabs.navigateToInput(url)
                                            close()
                                        },
                                        onToggleTaskCheckbox = { lineIndex, checked ->
                                            val lines = currentText.replace("\r\n", "\n").split('\n').toMutableList()
                                            if (lineIndex in lines.indices) {
                                                lines[lineIndex] = if (checked) {
                                                    lines[lineIndex].replaceFirst(Regex("\\[ ]"), "[x]")
                                                } else {
                                                    lines[lineIndex].replaceFirst(Regex("\\[[xX]]"), "[ ]")
                                                }
                                                val updated = lines.joinToString("\n")
                                                draft = TextFieldValue(updated, TextRange(updated.length))
                                            }
                                        },
                                    )
                                }
                            } else if (doc.format == DocumentFormat.CODE || doc.format == DocumentFormat.JSON) {
                                item {
                                    Text(
                                        text = highlightSyntax(
                                            currentText,
                                            source.extension,
                                            filteredColors.ink,
                                            filteredColors.accent,
                                            filteredColors.inkSecondary,
                                            filteredColors.positive,
                                        ),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                            fontSize = (readerFontSizeSp - 2).coerceAtLeast(11).sp,
                                            lineHeight = (readerFontSizeSp + 4).sp,
                                        ),
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    )
                                }
                            } else {
                                val blocks = currentText.split(Regex("""\n\s*\n""")).flatMap { it.chunked(4000) }
                                itemsIndexed(blocks) { _, block ->
                                    val activeSearch = search.takeIf { showSearch }.orEmpty()
                                    Text(
                                        text = highlighted(block, activeSearch, filteredColors.accent, filteredColors.accentQuiet),
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = readerFontSizeSp.sp,
                                            lineHeight = (readerFontSizeSp + 7).sp,
                                        ),
                                        color = filteredColors.ink,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            } // end CompositionLocalProvider(LocalMBrowserColors)

            val narrationVisible = narrationController != null && narrationState.visible && (!fullscreen || editMode)
            if (isBookDoc && narrationVisible) {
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
                if (isBookDoc) {
                    val activeSecTitle = doc.sections.getOrNull(index)?.title?.ifBlank { "Глава ${index + 1}" }.orEmpty()
                    val fraction = (bookState?.overallProgressFraction ?: 0f).coerceIn(0f, 1f)
                    val pct = (fraction * 100f).roundToInt().coerceIn(0, 100)
                    AnimatedVisibility(
                        visible = chromeVisible || editMode,
                        enter = expandVertically(tween(chromeAnimMs)) + fadeIn(tween(chromeAnimMs)),
                        exit = shrinkVertically(tween(chromeAnimMs)) + fadeOut(tween(chromeAnimMs)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(c.surface),
                        ) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth().height(2.dp),
                                color = c.accent,
                                trackColor = c.divider,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        contentsInitialTab = 0
                                        showContents = true
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (bookReadingMode == BookReadingMode.BY_CHAPTER && count > 1) {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.ChevronLeft,
                                        contentDescription = "Предыдущая глава",
                                        enabled = index > 0,
                                        onClick = { page = index - 1 },
                                    )
                                }
                                Text(
                                    text = activeSecTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                                )
                                Text(
                                    text = if (bookReadingMode == BookReadingMode.BY_CHAPTER && count > 1) {
                                        "${index + 1}/$count · $pct%"
                                    } else {
                                        "$pct%"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                    color = c.accent,
                                )
                                if (bookReadingMode == BookReadingMode.BY_CHAPTER && count > 1) {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Next,
                                        contentDescription = "Следующая глава",
                                        enabled = index + 1 < count,
                                        onClick = { page = index + 1 },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    HorizontalDivider(color = c.divider)
                    MBrowserActionsRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        if (count > 1) {
                            MBrowserTextButton("Назад", enabled = index > 0, onClick = { page = index - 1 })
                            Text("${index + 1} / $count", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                            MBrowserTextButton("Далее", enabled = index + 1 < count, onClick = { page = index + 1 })
                        }
                        if (!editMode) {
                            MBrowserTextButton(
                                if (colorFilter == ReaderColorFilter.ORIGINAL) "Фильтр" else colorFilter.label,
                                onClick = { showFilterSheet = true },
                            )
                            MBrowserTextButton("Весь экран", onClick = { fullscreen = true })
                        }
                        if (isEditableFormat && doc.format != DocumentFormat.SPREADSHEET) {
                            MBrowserTextButton(if (editMode) "Просмотр" else "Редактировать", onClick = {
                                fullscreen = false
                                editMode = !editMode
                            })
                        }
                        val textReaderFormats = setOf(
                            DocumentFormat.MARKDOWN,
                            DocumentFormat.PLAIN_TEXT,
                            DocumentFormat.CODE,
                            DocumentFormat.JSON,
                        )
                        if (!editMode && doc.format in textReaderFormats) {
                            MBrowserTextButton("A−", enabled = readerFontSizeSp > 12, onClick = { readerFontSizeSp -= 1 })
                            MBrowserTextButton("A+", enabled = readerFontSizeSp < 24, onClick = { readerFontSizeSp += 1 })
                        }
                        if (isEditableFormat && (hasUnsaved || editMode)) {
                            MBrowserPrimaryButton("Сохранить", onClick = ::saveInPlaceOrCopy)
                        }
                        MBrowserSecondaryButton("Копия", onClick = { saveCopyLauncher.launch(source.name) })
                        MBrowserTextButton("В PDF", onClick = ::exportAsPdf)
                    }
                }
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

        if (fullscreen && !editMode && doc != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp),
                shape = CircleShape,
                color = Color(0xCC181A20),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (count > 1 && index > 0) {
                        Text(
                            text = "‹",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { page = index - 1 }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { showFilterSheet = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MBrowserIcons.Filter, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text(
                            text = if (colorFilter == ReaderColorFilter.ORIGINAL) "Фильтр" else colorFilter.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                    if (count > 1 && index + 1 < count) {
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { page = index + 1 }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { fullscreen = false }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MBrowserIcons.FullscreenExit, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text("Выйти", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    }
                }
            }
        }
        if (showFilterSheet) {
            ReaderFilterSelectorSheet(
                current = colorFilter,
                onSelect = {
                    colorFilter = it
                    saveReaderColorFilter(context, it)
                },
                onDismiss = { showFilterSheet = false },
            )
        }

        if (showContents && doc != null) {
            if (isBookDoc) {
                var navTab by remember(contentsInitialTab) { mutableIntStateOf(contentsInitialTab) }
                var tocFilter by remember { mutableStateOf("") }
                val meta = doc.bookMeta
                val pct = ((bookState?.overallProgressFraction ?: 0f) * 100f).roundToInt().coerceIn(0, 100)
                val bookmarks = bookState?.bookmarks.orEmpty()
                val notes = bookState?.notes.orEmpty()

                MBrowserBottomSheet(title = "Навигация по книге", onDismiss = { showContents = false }) {
                    val headerSummary = buildString {
                        if (meta != null && meta.title.isNotBlank()) append(meta.title) else append(source.name)
                        if (meta != null && meta.authors.isNotEmpty()) {
                            append(" · ")
                            append(meta.authors.joinToString(", "))
                        }
                        append("\nПрочитано: $pct% · Глав: ${doc.sections.size}")
                    }
                    Text(headerSummary, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                    ActionTabRow(
                        tabs = listOf(
                            "Оглавление (${doc.sections.size})",
                            "Закладки (${bookmarks.size})",
                            "Заметки (${notes.size})",
                        ),
                        selectedIndex = navTab,
                        onSelect = { navTab = it },
                    )
                    when (navTab) {
                        0 -> {
                            if (count > 1) {
                                val activeSecLabel = doc.sections.getOrNull(index)?.title?.ifBlank { "Глава ${index + 1}" }.orEmpty()
                                Text(
                                    text = "Быстрый переход: $activeSecLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Slider(
                                    value = index.toFloat(),
                                    onValueChange = { target ->
                                        val targetIdx = target.roundToInt().coerceIn(0, count - 1)
                                        page = targetIdx
                                        bookJumpRequest = BookJumpTarget(targetIdx, 0)
                                    },
                                    valueRange = 0f..(count - 1).coerceAtLeast(1).toFloat(),
                                    steps = (count - 2).coerceAtLeast(0),
                                    modifier = Modifier.fillMaxWidth().height(28.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = c.accent,
                                        activeTrackColor = c.accent,
                                        inactiveTrackColor = c.surfaceQuiet,
                                    ),
                                )
                            }
                            MBrowserTextField(
                                label = "Найти главу",
                                value = tocFilter,
                                onValueChange = { tocFilter = it },
                                placeholder = "Название главы…",
                            )
                            val filtered = remember(doc.sections, tocFilter) {
                                val q = tocFilter.trim()
                                doc.sections.mapIndexedNotNull { idx, sec ->
                                    val t = sec.title.ifBlank { "Глава ${idx + 1}" }
                                    if (q.isBlank() || t.contains(q, ignoreCase = true)) idx to sec else null
                                }
                            }
                            if (filtered.isEmpty()) {
                                Text("Главы не найдены.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                            } else {
                                filtered.forEach { (idx, sec) ->
                                    val mins = (sec.charCount / 1100).coerceAtLeast(1)
                                    val detailStr = if (sec.text.isBlank()) "Раздел" else "~$mins мин · ${sec.charCount} симв."
                                    Box(modifier = Modifier.padding(start = (sec.level.coerceIn(0, 3) * 14).dp)) {
                                        RuleListRow(
                                            title = sec.title.ifBlank { "Глава ${idx + 1}" },
                                            detail = detailStr,
                                            active = idx == page,
                                            onClick = {
                                                page = idx
                                                bookJumpRequest = BookJumpTarget(idx, 0)
                                                showContents = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        1 -> {
                            val activeSecTitle = doc.sections.getOrNull(index)?.title?.ifBlank { "Глава ${index + 1}" }.orEmpty()
                            val curParaText = doc.sections.getOrNull(index)?.paragraphs?.getOrNull(visibleBookPara)?.text
                                ?: doc.sections.getOrNull(index)?.text?.take(140).orEmpty()
                            MBrowserActionsRow {
                                MBrowserPrimaryButton(
                                    label = "Добавить текущую позицию",
                                    icon = MBrowserIcons.Bookmark,
                                    onClick = {
                                        toggleBookmarkAt(index, activeSecTitle, visibleBookPara, curParaText.take(140))
                                    },
                                )
                            }
                            if (bookmarks.isEmpty()) {
                                Text(
                                    text = "Закладок пока нет. Удерживайте абзац или нажмите кнопку выше, чтобы сохранить позицию.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                )
                            } else {
                                bookmarks.sortedByDescending { it.createdAtMs }.forEach { bm ->
                                    RuleListRow(
                                        title = bm.sectionTitle.ifBlank { "Глава ${bm.sectionIndex + 1}" },
                                        detail = bm.excerpt,
                                        leadingIcon = MBrowserIcons.Bookmark,
                                        onClick = {
                                            val targetSec = bm.sectionIndex.coerceIn(0, (doc.sections.size - 1).coerceAtLeast(0))
                                            page = targetSec
                                            bookJumpRequest = BookJumpTarget(targetSec, bm.paragraphIndex)
                                            showContents = false
                                        },
                                        trailing = {
                                            MBrowserIconButton(
                                                icon = MBrowserIcons.Close,
                                                contentDescription = "Удалить закладку",
                                                onClick = {
                                                    updateBookState { cur ->
                                                        cur.copy(bookmarks = cur.bookmarks.filterNot { it.id == bm.id })
                                                    }
                                                },
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        else -> {
                            if (notes.isEmpty()) {
                                Text(
                                    text = "Заметок пока нет. Удерживайте любой абзац в книге, чтобы добавить заметку.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                )
                            } else {
                                MBrowserActionsRow {
                                    MBrowserSecondaryButton(
                                        label = "Поделиться заметками (.md)",
                                        icon = MBrowserIcons.Share,
                                        onClick = { shareBookNotesMarkdown(doc, notes) },
                                    )
                                }
                                notes.sortedWith(compareBy<BookNote> { it.sectionIndex }.thenBy { it.paragraphIndex }).forEach { note ->
                                    val dotColor = noteTagColor(note.colorTag, c)
                                    val noteSec = note.sectionTitle.ifBlank { "Глава ${note.sectionIndex + 1}" }
                                    val tagLabel = BookNoteColor.fromWire(note.colorTag).label
                                    RuleListRow(
                                        title = "$noteSec · $tagLabel",
                                        detail = buildString {
                                            append(note.noteText)
                                            if (note.quote.isNotBlank()) {
                                                append("\n«")
                                                append(note.quote.take(90))
                                                append("»")
                                            }
                                        },
                                        leadingIcon = MBrowserIcons.Note,
                                        onClick = {
                                            val targetSec = note.sectionIndex.coerceIn(0, (doc.sections.size - 1).coerceAtLeast(0))
                                            page = targetSec
                                            bookJumpRequest = BookJumpTarget(targetSec, note.paragraphIndex)
                                            showContents = false
                                        },
                                        trailing = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(10.dp)
                                                        .clip(RoundedCornerShape(50))
                                                        .background(dotColor),
                                                )
                                                MBrowserIconButton(
                                                    icon = MBrowserIcons.Close,
                                                    contentDescription = "Удалить заметку",
                                                    onClick = {
                                                        updateBookState { cur ->
                                                            cur.copy(notes = cur.notes.filterNot { it.id == note.id })
                                                        }
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                MBrowserBottomSheet(title = "Содержание и разделы", onDismiss = { showContents = false }) {
                    if (doc.format == DocumentFormat.MARKDOWN) {
                        val mdHeadings = remember(draft.text) {
                            parseMarkdownBlocks(draft.text).filterIsInstance<MdBlock.Heading>()
                        }
                        if (mdHeadings.isEmpty()) {
                            Text("Заголовки Markdown не найдены.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        } else {
                            mdHeadings.forEach { h ->
                                RuleListRow(
                                    title = "${"#".repeat(h.level)} ${h.text}",
                                    onClick = { showContents = false },
                                )
                            }
                        }
                    } else {
                        doc.sections.forEachIndexed { idx, item ->
                            RuleListRow(
                                title = item.title.ifBlank { "Раздел ${idx + 1}" },
                                active = idx == page,
                                onClick = {
                                    page = idx
                                    showContents = false
                                },
                            )
                        }
                    }
                }
            }
        }

        if (showReaderSettingsSheet && isBookDoc && doc != null) {
            val activeSecTitle = doc.sections.getOrNull(index)?.title?.ifBlank { "Глава ${index + 1}" }.orEmpty()
            val curParaText = doc.sections.getOrNull(index)?.paragraphs?.getOrNull(visibleBookPara)?.text
                ?: doc.sections.getOrNull(index)?.text?.take(140).orEmpty()
            val isBookmarkedHere = bookState?.bookmarks?.any {
                it.sectionIndex == index && it.paragraphIndex == visibleBookPara
            } == true

            MBrowserBottomSheet(title = "Настройки чтения", onDismiss = { showReaderSettingsSheet = false }) {
                Text("Режим чтения", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BookReadingMode.entries.forEach { mode ->
                        val active = bookReadingMode == mode
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) c.accent else c.surfaceQuiet)
                                .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(10.dp))
                                .clickable {
                                    if (bookReadingMode != mode) {
                                        val keepSec = index
                                        val keepPara = visibleBookPara
                                        bookReadingMode = mode
                                        bookPrefs.edit().putString("reading_mode", mode.wire).apply()
                                        bookJumpRequest = BookJumpTarget(keepSec, keepPara)
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) c.onAccent else c.ink,
                            )
                        }
                    }
                }

                Text("Оформление", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BookReaderTheme.entries.forEach { t ->
                        val active = bookReaderTheme == t
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) c.accent else c.surfaceQuiet)
                                .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(10.dp))
                                .clickable {
                                    bookReaderTheme = t
                                    bookPrefs.edit().putString("book_theme", t.name).apply()
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = t.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) c.onAccent else c.ink,
                            )
                        }
                    }
                }

                Text("Типографика", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (bookSerifFont) c.accent else c.surfaceQuiet)
                            .border(1.dp, if (bookSerifFont) c.accent else c.divider, RoundedCornerShape(10.dp))
                            .clickable {
                                bookSerifFont = !bookSerifFont
                                bookPrefs.edit().putBoolean("serif", bookSerifFont).apply()
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = if (bookSerifFont) "Шрифт: Serif" else "Шрифт: Sans",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (bookSerifFont) c.onAccent else c.ink,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    MBrowserSecondaryButton("A−", enabled = bookFontSizeSp > 13, onClick = {
                        bookFontSizeSp = (bookFontSizeSp - 1).coerceAtLeast(13)
                        bookPrefs.edit().putInt("font_sp", bookFontSizeSp).apply()
                    })
                    Text(
                        text = "$bookFontSizeSp sp",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = c.ink,
                    )
                    MBrowserSecondaryButton("A+", enabled = bookFontSizeSp < 26, onClick = {
                        bookFontSizeSp = (bookFontSizeSp + 1).coerceAtMost(26)
                        bookPrefs.edit().putInt("font_sp", bookFontSizeSp).apply()
                    })
                }

                val inLibrary = remember(state.libraryBooks, source, bookId) {
                    viewModel.docs.isSourceInLibrary(source, bookId.orEmpty())
                }
                MBrowserRuleList {
                    RuleListRow(
                        title = if (inLibrary) "В библиотеке" else "Добавить в библиотеку",
                        leadingIcon = MBrowserIcons.Book,
                        active = inLibrary,
                        onClick = {
                            showReaderSettingsSheet = false
                            viewModel.docs.addLocalDocumentToLibrary(source) { _, msg -> saveMessage = msg }
                        },
                    )
                    RuleListRow(
                        title = if (showSearch) "Скрыть поиск" else "Поиск по книге",
                        leadingIcon = MBrowserIcons.Search,
                        onClick = {
                            showSearch = !showSearch
                            if (showSearch) chromeVisible = true
                            showReaderSettingsSheet = false
                        },
                    )
                    RuleListRow(
                        title = if (isBookmarkedHere) "Убрать закладку" else "Поставить закладку",
                        leadingIcon = MBrowserIcons.Bookmark,
                        active = isBookmarkedHere,
                        onClick = {
                            toggleBookmarkAt(index, activeSecTitle, visibleBookPara, curParaText.take(140))
                            showReaderSettingsSheet = false
                        },
                    )
                    RuleListRow(
                        title = "Фильтр чтения",
                        detail = colorFilter.label,
                        leadingIcon = MBrowserIcons.Filter,
                        onClick = {
                            showReaderSettingsSheet = false
                            showFilterSheet = true
                        },
                    )
                    RuleListRow(
                        title = "На весь экран",
                        leadingIcon = MBrowserIcons.Fullscreen,
                        onClick = {
                            showReaderSettingsSheet = false
                            fullscreen = true
                        },
                    )
                    RuleListRow(
                        title = "Поделиться файлом",
                        leadingIcon = MBrowserIcons.Share,
                        showBottomDivider = false,
                        onClick = {
                            showReaderSettingsSheet = false
                            shareDocument()
                        },
                    )
                }

                Text(
                    text = "Удерживайте любой абзац, чтобы добавить заметку, закладку или начать озвучку с этого места.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }

        if (showDocMenuSheet && !isBookDoc && doc != null) {
            val inLibrary = remember(state.libraryBooks, source, bookId) {
                viewModel.docs.isSourceInLibrary(source, bookId.orEmpty())
            }
            MBrowserBottomSheet(title = "Меню файла", onDismiss = { showDocMenuSheet = false }) {
                MBrowserRuleList {
                    RuleListRow(
                        title = if (inLibrary) "В библиотеке" else "Добавить в библиотеку",
                        leadingIcon = MBrowserIcons.Book,
                        active = inLibrary,
                        onClick = {
                            showDocMenuSheet = false
                            viewModel.docs.addLocalDocumentToLibrary(source) { _, msg -> saveMessage = msg }
                        },
                    )
                    RuleListRow(
                        title = "Сохранить копию",
                        leadingIcon = MBrowserIcons.Download,
                        onClick = {
                            showDocMenuSheet = false
                            saveCopyLauncher.launch(source.name)
                        },
                    )
                    RuleListRow(
                        title = "Экспорт в PDF",
                        leadingIcon = MBrowserIcons.File,
                        onClick = {
                            showDocMenuSheet = false
                            exportAsPdf()
                        },
                    )
                    RuleListRow(
                        title = "Поделиться файлом",
                        leadingIcon = MBrowserIcons.Share,
                        showBottomDivider = false,
                        onClick = {
                            showDocMenuSheet = false
                            shareDocument()
                        },
                    )
                }
            }
        }

        val canOpenNarrationSheet = showNarrationSheet && isBookDoc && narrationController != null
        if (canOpenNarrationSheet && doc != null) {
            val ttsModels = remember(state.aiModels) {
                state.aiModels.filter { it.enabled && it.role == AiModelRole.TTS && viewModel.aiModels.resolveModelRuntime(it) != null }
            }
            val activePipeline = remember(
                state.aiModels,
                state.ttsVoices,
                state.aiApiKeys,
                state.aiProviders,
                state.aiFeatureRouting,
                narrationState.selectedTtsModelId,
                narrationState.selectedVoiceEntityId,
            ) {
                viewModel.aiModels.resolveBookTtsPipeline(
                    narrationState.selectedTtsModelId,
                    narrationState.selectedVoiceEntityId,
                )
            }
            val availableVoices = remember(state.ttsVoices, activePipeline?.ttsModel?.id) {
                activePipeline?.let { app.mbrowser.data.voicesForTtsModel(state.ttsVoices, it.ttsModel.id) }.orEmpty()
            }
            val spokenTitle = doc.sections.getOrNull(narrationState.sectionIndex)?.title.orEmpty()
            val readingTitle = doc.sections.getOrNull(index)?.title.orEmpty()
            BookNarrationSheet(
                narrationState = narrationState,
                sectionTitle = spokenTitle,
                currentSectionIndex = index,
                currentSectionTitle = readingTitle,
                currentParagraphIndex = visibleBookPara,
                ttsModels = ttsModels,
                availableVoices = availableVoices,
                activePipeline = activePipeline,
                controller = narrationController,
                onOpenModelsSettings = {
                    narrationController.stop()
                    viewModel.aiModels.openModelsSettingsFromReader()
                },
                onDismiss = { showNarrationSheet = false },
            )
        }
        }
    }

    if (confirmClose) {
        AgentActionDialog(
            title = "Закрыть без сохранения?",
            detail = "Внесённые правки будут потеряны.",
            onDismiss = { confirmClose = false },
            onConfirm = onClose,
            confirmLabel = "Закрыть",
        )
    }
}

private fun highlighted(
    text: String,
    query: String,
    accent: androidx.compose.ui.graphics.Color,
    accentQuiet: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val builder = AnnotatedString.Builder(text)
    val highlight = SpanStyle(background = accentQuiet, color = accent)
    Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(text).forEach { match ->
        builder.addStyle(highlight, match.range.first, match.range.last + 1)
    }
    return builder.toAnnotatedString()
}
