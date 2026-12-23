package app.mbrowser.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.mbrowser.R
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.LocalDocumentWriters
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookAudioChunkStore
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationPhase
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.engine.book.BookStateStore
import app.mbrowser.ui.theme.LocalMBrowserColors
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
internal fun rememberManagedBookNarrationController(
    context: Context,
    scope: CoroutineScope,
    doc: LocalDocument?,
    sourceName: String,
    bookId: String?,
    bookState: BookReadingState?,
    audioChunkStore: BookAudioChunkStore,
    bookStore: BookStateStore,
    page: Int,
    viewModel: MBrowserViewModel,
    onUpdatePage: (Int) -> Unit,
    onUpdateBookState: (BookReadingState) -> Unit,
): BookNarrationController? {
    val narrationController = remember(doc, bookId) {
        val activeDoc = doc
        val id = bookId
        if (activeDoc != null && activeDoc.format == DocumentFormat.BOOK && id != null) {
            BookNarrationController(
                context = context,
                bookId = id,
                bookTitle = activeDoc.bookMeta?.title?.ifBlank { sourceName } ?: sourceName,
                sections = activeDoc.sections,
                chunkStore = audioChunkStore,
                resolvePipeline = { explicitModelId, explicitVoiceId ->
                    viewModel.aiModels.resolveBookTtsPipeline(explicitModelId, explicitVoiceId)
                },
                onTelemetryLogs = { logs -> viewModel.aiModels.recordBookAiTelemetry(logs) },
                onActiveSectionChanged = onUpdatePage,
                onPersistAudioPosition = { secIdx, chkIdx, posMs, speed ->
                    val cur = bookState ?: return@BookNarrationController
                    val next = cur.copy(
                        lastAudioSectionIndex = secIdx,
                        lastAudioChunkIndex = chkIdx,
                        lastAudioPositionMs = posMs,
                        lastAudioSpeed = speed,
                        hasSavedAudioPosition = true,
                    )
                    onUpdateBookState(next)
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
                    onUpdateBookState(next)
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
    return narrationController
}

@Composable
internal fun LocalDocumentBodySwitch(
    error: String?,
    doc: LocalDocument?,
    source: LocalDocumentSource,
    index: Int,
    editMode: Boolean,
    editableSections: List<DocumentSection>,
    draft: TextFieldValue,
    search: String,
    showSearch: Boolean,
    readerFontSizeSp: Int,
    filteredColors: MBrowserExtendedColors,
    colorFilter: ReaderColorFilter,
    fullscreen: Boolean,
    isBookDoc: Boolean,
    bookReadingMode: BookReadingMode,
    bookReaderTheme: BookReaderTheme,
    bookFontSizeSp: Int,
    bookSerifFont: Boolean,
    bookDictTapMode: Boolean = false,
    bookState: BookReadingState?,
    bookJumpRequest: BookJumpTarget?,
    narrationController: BookNarrationController?,
    narrationState: BookNarrationState,
    viewModel: MBrowserViewModel,
    onEditableSectionsChanged: (List<DocumentSection>, Boolean) -> Unit,
    onDraftChange: (TextFieldValue) -> Unit,
    onPageChange: (Int) -> Unit,
    onVisibleParaChange: (Int) -> Unit,
    onUpdateBookState: ((BookReadingState) -> BookReadingState) -> Unit,
    onToggleBookmarkAt: (Int, String, Int, String) -> Unit,
    onConsumedJump: () -> Unit,
    onToggleChrome: () -> Unit,
    onScrollDirectionChanged: (Boolean) -> Unit,
    onSaveMessage: (String?) -> Unit,
    onCloseDoc: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    CompositionLocalProvider(LocalMBrowserColors provides filteredColors) {
        when {
            error != null -> Box(modifier.padding(20.dp)) {
                StatusBox(stringResource(R.string.doc_open_failed), error, SemanticTone.ERROR)
            }
            doc == null -> Box(modifier.padding(20.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
            }
            doc.format == DocumentFormat.SPREADSHEET -> {
                SpreadsheetViewerEditor(
                    initialSheets = editableSections,
                    editable = editMode || source.extension in setOf("csv", "tsv", "tab", "xlsx"),
                    searchQuery = search.takeIf { showSearch }.orEmpty(),
                    onSheetsChanged = { updated ->
                        onEditableSectionsChanged(updated, true)
                        if (source.extension in setOf("csv", "tsv", "tab")) {
                            val nextCsv = LocalDocumentWriters.serializeSeparatedRows(
                                updated.firstOrNull()?.rows.orEmpty(),
                                tsv = source.extension != "csv",
                            )
                            onDraftChange(TextFieldValue(nextCsv, TextRange(nextCsv.length)))
                        }
                        onSaveMessage(null)
                    },
                    modifier = modifier,
                )
            }
            editMode && doc.sourceText != null -> {
                CodeAndTextEditor(
                    extension = source.extension,
                    value = draft,
                    onValueChange = { next ->
                        onDraftChange(next)
                        onSaveMessage(null)
                    },
                    onError = onSaveMessage,
                    modifier = modifier,
                )
            }
            doc.format == DocumentFormat.BOOK ||
                doc.format == DocumentFormat.PRESENTATION ||
                doc.format == DocumentFormat.WORD_DOC -> {
                val isNarrationActive = isBookDoc && narrationState.phase != BookNarrationPhase.IDLE
                RichBookAndOfficeViewer(
                    docName = source.name,
                    document = doc,
                    currentSectionIdx = index,
                    onSectionChange = onPageChange,
                    editMode = editMode,
                    editableSections = editableSections,
                    onEditableSectionsChange = { next ->
                        onEditableSectionsChanged(next, true)
                        onSaveMessage(null)
                    },
                    onOpenImage = { img ->
                        viewModel.docs.openLocalMedia(
                            LocalMediaSource(
                                title = img.caption.ifBlank { appStr(R.string.doc_illustration, "Illustration") },
                                bytes = img.bytes,
                            ),
                        )
                    },
                    modifier = modifier,
                    colorFilter = colorFilter,
                    fullscreen = fullscreen,
                    readingMode = bookReadingMode,
                    readerTheme = bookReaderTheme,
                    fontSizeSp = bookFontSizeSp,
                    serifFont = bookSerifFont,
                    dictionaryTapMode = bookDictTapMode,
                    bookState = if (isBookDoc) bookState else null,
                    onSaveBookProgress = if (isBookDoc) { secIdx, paraIdx, offsetPx, fraction ->
                        onUpdateBookState { cur ->
                            cur.copy(
                                lastSectionIndex = secIdx,
                                lastParagraphIndex = paraIdx,
                                lastScrollOffsetPx = offsetPx,
                                overallProgressFraction = fraction,
                            )
                        }
                    } else null,
                    onVisiblePositionChanged = { secIdx, p ->
                        if (bookReadingMode == BookReadingMode.CONTINUOUS_FEED) onPageChange(secIdx)
                        onVisibleParaChange(p)
                    },
                    onAddOrUpdateNote = if (isBookDoc) { existingId, secIdx, secTitle, paraIdx, quote, noteText, colorTag ->
                        onUpdateBookState { cur ->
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
                        onUpdateBookState { cur -> cur.copy(notes = cur.notes.filterNot { it.id == noteId }) }
                    } else null,
                    onToggleBookmark = if (isBookDoc) onToggleBookmarkAt else null,
                    onNarrateFromPosition = if (isBookDoc && narrationController != null) { secIdx, paraIdx ->
                        narrationController.startFrom(secIdx, paraIdx)
                    } else null,
                    onTranslateSnippet = viewModel.translation::translateSnippetQuick,
                    onAskAi = viewModel.pointText::openAgentWithSnippet,
                    searchQuery = search.takeIf { showSearch }.orEmpty(),
                    jumpRequest = bookJumpRequest,
                    onConsumedJump = onConsumedJump,
                    activeNarrationSectionIdx = if (isNarrationActive) narrationState.sectionIndex else null,
                    activeNarrationParagraphs = if (isNarrationActive) narrationState.activeParagraphRange else null,
                    autoScrollNarration = narrationState.autoScrollText,
                    onToggleChrome = if (isBookDoc) onToggleChrome else null,
                    onScrollDirectionChanged = if (isBookDoc) onScrollDirectionChanged else null,
                )
            }
            doc.format == DocumentFormat.HTML -> {
                LocalHtmlViewer(
                    rawHtml = if (doc.sourceText != null) draft.text else doc.sections.getOrNull(index)?.text.orEmpty(),
                    extension = source.extension,
                    searchQuery = search.takeIf { showSearch }.orEmpty(),
                    readerFontSizeSp = readerFontSizeSp,
                    filteredColors = filteredColors,
                    fullscreen = fullscreen,
                    onOpenUrl = { url ->
                        viewModel.tabs.navigateToInput(url)
                        onCloseDoc()
                    },
                    onUpdateHtmlSource = { updated ->
                        onDraftChange(TextFieldValue(updated, TextRange(updated.length)))
                        onSaveMessage(null)
                    },
                    onNotify = onSaveMessage,
                    modifier = modifier,
                )
            }
            else -> {
                LocalDocumentTextReaderBody(
                    doc = doc,
                    source = source,
                    sectionIndex = index,
                    draftText = draft.text,
                    searchQuery = search.takeIf { showSearch }.orEmpty(),
                    readerFontSizeSp = readerFontSizeSp,
                    filteredColors = filteredColors,
                    onOpenUrl = { url ->
                        viewModel.tabs.navigateToInput(url)
                        onCloseDoc()
                    },
                    onUpdateDraftText = { updated -> onDraftChange(TextFieldValue(updated, TextRange(updated.length))) },
                    modifier = modifier,
                )
            }
        }
    }
}
