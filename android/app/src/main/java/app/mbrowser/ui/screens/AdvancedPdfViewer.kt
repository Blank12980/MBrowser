@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import app.mbrowser.engine.appStr
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfAnnotation
import app.mbrowser.engine.PdfBookmark
import app.mbrowser.engine.PdfOutlineEntry
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.PdfPasswordRequiredException
import app.mbrowser.engine.PdfReadingState
import app.mbrowser.engine.PdfSearchHit
import app.mbrowser.engine.PdfStateStore
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.computePdfId
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.engine.openPdfViewer
import app.mbrowser.engine.toPdfAnnotation
import app.mbrowser.engine.toStored
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Proxy
import java.util.UUID

private const val MAX_PDF_ZOOM = 5f
private const val DOUBLE_TAP_PDF_ZOOM = 2.2f
private const val ZOOM_ACTIVE_EPSILON = 1.02f
private const val ZOOM_SCROLL_EPSILON = 1.05f
private const val DOUBLE_TAP_RESET_THRESHOLD = 1.15f
private const val PAN_X_FACTOR = 0.5f
private const val PAN_Y_FACTOR = 0.35f
private const val HIGH_RES_ZOOM_THRESHOLD = 1.6f
private const val HIGH_RES_RENDER_PX = 2200
private const val STD_RENDER_PX = 1320
private const val OCR_RENDER_PX = 1920
private const val SEARCH_DEBOUNCE_MS = 250L
private const val DARK_PDF_BG_COLOR = 0xFF101114
private const val SAVE_STATE_DEBOUNCE_MS = 350L

@Composable
internal fun AdvancedPdfViewer(
    source: LocalDocumentSource,
    ocrManager: OcrEngineManager,
    ocrSettings: OcrSettings,
    ocrProxy: (String) -> Proxy?,
    visionFallback: XiaomiOcrEngine.EndpointConfig?,
    onTranslateSnippet: suspend (String) -> Result<String>,
    onTranslatePage: suspend (Bitmap, PdfPageTextLayer) -> Result<Bitmap>,
    onExportTranslation: suspend (LocalDocumentSource, String?, Boolean, Uri) -> Result<Unit>,
    translationUsesGoogle: Boolean,
    onAskAi: (String) -> Unit,
    onOpenOcrSettings: () -> Unit,
    onNotify: (String) -> Unit,
    onClose: () -> Unit,
    isInLibrary: Boolean = false,
    onAddToLibrary: (() -> Unit)? = null,
    onPageProgressChanged: ((currentPage: Int, totalPages: Int) -> Unit)? = null,
    onCountsChanged: ((bookmarksCount: Int, annotationsCount: Int) -> Unit)? = null,
    narrationDeps: PdfNarrationDeps? = null,
    isIncognito: Boolean = false,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stateStore = remember { PdfStateStore(File(context.filesDir, "pdf_state")) }

    var passwordPromptRequired by remember { mutableStateOf(false) }
    var wrongPasswordAttempted by remember { mutableStateOf(false) }
    var enteredPassword by remember { mutableStateOf<String?>(null) }
    var passwordInput by remember { mutableStateOf("") }
    var showPdfMenuSheet by remember { mutableStateOf(false) }

    var session by remember { mutableStateOf<PdfViewerSession?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var pdfId by remember(source) { mutableStateOf<String?>(null) }
    var stateLoaded by remember(source) { mutableStateOf(false) }

    LaunchedEffect(source, enteredPassword) {
        loading = true
        loadError = null
        session?.close()
        session = null
        try {
            val opened = openPdfViewer(context, source, enteredPassword)
            if (!isActive) { opened.close(); return@LaunchedEffect }
            session = opened; passwordPromptRequired = false; loading = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: PdfPasswordRequiredException) {
            loading = false; passwordPromptRequired = true; wrongPasswordAttempted = err.wrongPassword
        } catch (err: java.io.IOException) {
            loading = false; loadError = err.message ?: appStr(R.string.pdf_open_failed, "Failed to open PDF")
        } catch (err: SecurityException) {
            loading = false; loadError = err.message ?: appStr(R.string.pdf_open_failed, "Failed to open PDF")
        } catch (err: IllegalStateException) {
            loading = false; loadError = err.message ?: appStr(R.string.pdf_open_failed, "Failed to open PDF")
        }
    }
    DisposableEffect(Unit) { onDispose { session?.close() } }

    val listState = rememberLazyListState()
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var colorFilter by remember { mutableStateOf(loadSavedReaderColorFilter(context)) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    DialogImmersiveFullscreen(fullscreen)

    val textLayers = remember(source, enteredPassword) { mutableStateMapOf<Int, PdfPageTextLayer>() }
    var translatedPage by remember(source, enteredPassword) { mutableStateOf<Pair<Int, Bitmap>?>(null) }
    var showTranslatedPage by remember(source) { mutableStateOf(false) }
    var pageTranslationJob by remember(source) { mutableStateOf<Job?>(null) }
    var rasterExport by remember { mutableStateOf(false) }
    val saveTranslation = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null && pageTranslationJob == null) {
            pageTranslationJob = scope.launch {
                try {
                    onExportTranslation(source, enteredPassword, rasterExport, uri)
                        .onSuccess { onNotify(appStr(R.string.pdf_translated_saved, "Translated PDF saved")) }
                        .onFailure { onNotify(it.message ?: appStr(R.string.pdf_save_failed, "Failed to save PDF")) }
                } finally {
                    pageTranslationJob = null
                }
            }
        }
    }
    val ocrBusyPages = remember { mutableStateMapOf<Int, Boolean>() }
    var selectionPageIdx by remember { mutableIntStateOf(-1) }
    var selStartWord by remember { mutableStateOf<Int?>(null) }
    var selEndWord by remember { mutableStateOf<Int?>(null) }

    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchHits by remember { mutableStateOf<List<PdfSearchHit>>(emptyList()) }
    var searchHitIdx by remember { mutableIntStateOf(0) }
    var indexingAllPages by remember { mutableStateOf(false) }

    var showNavSheet by remember { mutableStateOf(false) }
    var showNarrationSheet by remember { mutableStateOf(false) }
    var outlineEntries by remember { mutableStateOf<List<PdfOutlineEntry>>(emptyList()) }

    var activeTool by remember { mutableStateOf(PdfAnnotationTool.NONE) }
    val annotations = remember(source) { mutableStateListOf<PdfAnnotation>() }
    var bookmarks by remember(source) { mutableStateOf<List<PdfBookmark>>(emptyList()) }

    var markdownSheetTitle by remember { mutableStateOf<String?>(null) }
    var markdownSheetBody by remember { mutableStateOf("") }
    var translationSheetSource by remember { mutableStateOf<String?>(null) }
    var translationSheetResult by remember { mutableStateOf<String?>(null) }
    var translationBusy by remember { mutableStateOf(false) }
    var pendingNotePage by remember { mutableStateOf<Triple<Int, Float, Float>?>(null) }
    var noteDraft by remember { mutableStateOf("") }

    fun translateSelectionInline(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        translationSheetSource = clean
        translationSheetResult = null
        translationBusy = true
        scope.launch {
            val res = onTranslateSnippet(clean)
            translationBusy = false
            res.onSuccess { out -> translationSheetResult = out }
                .onFailure { err ->
                    val fallback = appStr(R.string.para_translate_failed, "Failed to translate")
                    translationSheetResult = appStr(R.string.err_prefixed, "Error: %1\$s", err.message ?: fallback)
                }
        }
    }

    val activeSession = session
    val currentPageIndex by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex.coerceAtLeast(0) } }

    LaunchedEffect(activeSession) {
        if (activeSession == null) return@LaunchedEffect
        val id = computePdfId(source.name, source.path ?: source.uri?.toString(), activeSession.pageCount)
        pdfId = id
        val saved = withContext(Dispatchers.IO) { stateStore.load(id, source.name) }
        annotations.clear()
        annotations.addAll(saved.annotations.mapNotNull { it.toPdfAnnotation() })
        bookmarks = saved.bookmarks
        onCountsChanged?.invoke(saved.bookmarks.size, annotations.size)
        if (saved.lastPageIndex in 1 until activeSession.pageCount) {
            listState.scrollToItem(saved.lastPageIndex)
        }
        stateLoaded = true
        outlineEntries = runCatching { activeSession.getOrOpenTextSession(context, source).extractOutline() }.getOrDefault(emptyList())
    }

    LaunchedEffect(activeSession, stateLoaded, currentPageIndex, bookmarks, annotations.size) {
        val s = activeSession ?: return@LaunchedEffect
        val id = pdfId ?: return@LaunchedEffect
        if (!stateLoaded || isIncognito) return@LaunchedEffect
        onCountsChanged?.invoke(bookmarks.size, annotations.size)
        delay(SAVE_STATE_DEBOUNCE_MS)
        val snap = PdfReadingState(
            pdfId = id,
            title = source.name,
            lastPageIndex = currentPageIndex,
            totalPages = s.pageCount,
            bookmarks = bookmarks,
            annotations = annotations.map { it.toStored() },
        )
        withContext(Dispatchers.IO) { stateStore.save(snap) }
    }

    LaunchedEffect(activeSession, currentPageIndex) {
        if (activeSession == null) return@LaunchedEffect
        onPageProgressChanged?.invoke(currentPageIndex, activeSession.pageCount)
        val toPrefetch = listOf(currentPageIndex, currentPageIndex + 1).filter { it in 0 until activeSession.pageCount }
        val textSession = runCatching { activeSession.getOrOpenTextSession(context, source) }.getOrNull() ?: return@LaunchedEffect
        for (pIdx in toPrefetch) {
            if (!textLayers.containsKey(pIdx)) {
                runCatching { textSession.extractPage(pIdx) }.onSuccess { textLayers[pIdx] = it }
            }
        }
    }

    LaunchedEffect(activeSession, searchQuery) {
        if (activeSession == null) return@LaunchedEffect
        val q = searchQuery.trim()
        if (q.length < 2) {
            indexingAllPages = false
            searchHits = emptyList()
            searchHitIdx = 0
            return@LaunchedEffect
        }
        delay(SEARCH_DEBOUNCE_MS)
        indexingAllPages = true
        val extractedAll = try {
            activeSession.getOrOpenTextSession(context, source).extractAllPages()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            emptyMap()
        } catch (_: IllegalStateException) {
            emptyMap()
        } finally {
            indexingAllPages = false
        }
        val merged = HashMap(extractedAll)
        textLayers.forEach { (k, v) -> if ((merged[k]?.words?.isEmpty() != false) && v.hasText) merged[k] = v }
        val hits = PdfTextExtractor.searchAcrossLayers(merged, q)
        searchHits = hits
        searchHitIdx = 0
        if (hits.isNotEmpty()) listState.animateScrollToItem(hits.first().pageIndex)
    }

    fun toggleBookmarkAtCurrentPage() {
        val exists = bookmarks.any { it.pageIndex == currentPageIndex }
        bookmarks = if (exists) {
            bookmarks.filterNot { it.pageIndex == currentPageIndex }
        } else {
            val outlineMatch = outlineEntries.lastOrNull { it.pageIndex <= currentPageIndex }?.title.orEmpty()
            bookmarks + PdfBookmark(
                id = UUID.randomUUID().toString(),
                pageIndex = currentPageIndex,
                label = outlineMatch.ifBlank { appStr(R.string.pdf_page_n, "Page %1\$d", currentPageIndex + 1) },
            )
        }
    }

    fun runOcrOnPage(pageIdx: Int, markdownMode: Boolean = false) {
        val s = activeSession ?: return
        launchPdfOcrOnPage(
            scope = scope,
            activeSession = s,
            source = source,
            pageIdx = pageIdx,
            markdownMode = markdownMode,
            ocrManager = ocrManager,
            ocrSettings = ocrSettings,
            visionFallback = visionFallback,
            ocrProxy = ocrProxy,
            ocrBusyPages = ocrBusyPages,
            textLayers = textLayers,
            onMarkdownResult = { t, body ->
                markdownSheetTitle = t
                markdownSheetBody = body
            },
            onNotify = onNotify,
            isIncognito = isIncognito,
        )
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextZoom = (zoom * zoomChange).coerceIn(1f, MAX_PDF_ZOOM)
        zoom = nextZoom
        if (nextZoom <= ZOOM_ACTIVE_EPSILON) {
            pan = Offset.Zero
        } else {
            val maxPanX = (viewportSize.width * (nextZoom - 1f)) * PAN_X_FACTOR
            val maxPanY = (viewportSize.height * (nextZoom - 1f)) * PAN_Y_FACTOR
            pan = Offset((pan.x + panChange.x).coerceIn(-maxPanX, maxPanX), (pan.y + panChange.y).coerceIn(-maxPanY, maxPanY))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (fullscreen) colorFilter.pageBackground(Color(DARK_PDF_BG_COLOR)) else c.canvas)
            .then(if (fullscreen) Modifier else Modifier.statusBarsPadding().navigationBarsPadding()),
    ) {
        if (!fullscreen) {
            PdfTopAppBar(
                docTitle = source.name.ifBlank { stringResource(R.string.pdf_document_title) },
                activeSession = activeSession,
                currentPageIndex = currentPageIndex,
                hasNativeLayer = textLayers[currentPageIndex]?.hasText == true,
                isCurrentPageBookmarked = bookmarks.any { it.pageIndex == currentPageIndex },
                onClose = onClose,
                onToggleBookmark = { toggleBookmarkAtCurrentPage() },
                onToggleSearch = { showSearchBar = !showSearchBar },
                onOpenNav = { showNavSheet = true },
                onEnterFullscreen = { fullscreen = true },
                onRunOcr = { runOcrOnPage(currentPageIndex, markdownMode = false) },
                onShare = { scope.launch { sharePdfDocument(context, activeSession, source, onNotify) } },
                onOpenMenu = { showPdfMenuSheet = true },
            )
            PdfSecondaryActionStrip(
                activeSession = activeSession,
                currentPageIndex = currentPageIndex,
                translatedPage = translatedPage,
                showTranslatedPage = showTranslatedPage,
                pageTranslationActive = pageTranslationJob != null,
                translationUsesGoogle = translationUsesGoogle,
                ocrBusyOnCurrent = ocrBusyPages[currentPageIndex] == true,
                activeTool = activeTool,
                annotationsCount = annotations.size,
                colorFilter = colorFilter,
                zoom = zoom,
                isInLibrary = isInLibrary,
                hasAddToLibrary = onAddToLibrary != null,
                onTranslateOrToggle = {
                    val currentResult = translatedPage?.first == currentPageIndex
                    if (pageTranslationJob != null) pageTranslationJob?.cancel()
                    else if (currentResult) showTranslatedPage = !showTranslatedPage
                    else if (activeSession != null) {
                        val p = currentPageIndex
                        pageTranslationJob = launchPdfPageTranslation(
                            context, scope, activeSession, source, p, textLayers, onTranslatePage,
                            onSuccess = { result ->
                                translatedPage = p to result
                                showTranslatedPage = true
                            },
                            onNotify = onNotify,
                            onDone = { pageTranslationJob = null },
                        )
                    }
                },
                onExportPdf = { raster ->
                    rasterExport = raster
                    val suffix = if (raster) "-translated-raster.pdf" else "-translated.pdf"
                    saveTranslation.launch(source.name.substringBeforeLast('.') + suffix)
                },
                onRunOcr = { md -> runOcrOnPage(currentPageIndex, markdownMode = md) },
                onSelectTool = { tool -> activeTool = if (activeTool == tool) PdfAnnotationTool.NONE else tool },
                onUndoAnnotation = { if (annotations.isNotEmpty()) annotations.removeAt(annotations.lastIndex) },
                onSaveAnnotated = {
                    saveAnnotatedPdfToDownloads(context, scope, source, annotations.toList(), enteredPassword, onNotify)
                },
                onOpenFilterSheet = { showFilterSheet = true },
                onEnterFullscreen = { fullscreen = true },
                onZoomChange = { nextZoom ->
                    zoom = nextZoom.coerceIn(1f, MAX_PDF_ZOOM)
                    if (zoom <= ZOOM_ACTIVE_EPSILON) pan = Offset.Zero
                },
                onPrint = { printPdfDocument(context, activeSession, source, onNotify) },
                onNarrate = if (narrationDeps != null) ({ showNarrationSheet = true }) else null,
                onOpenOcrSettings = onOpenOcrSettings,
                onAddToLibrary = { onAddToLibrary?.invoke() },
            )
            if (showSearchBar) {
                PdfSearchBarRow(
                    searchQuery = searchQuery,
                    indexingAllPages = indexingAllPages,
                    searchHits = searchHits,
                    searchHitIdx = searchHitIdx,
                    onQueryChange = { searchQuery = it },
                    onPrevHit = {
                        if (searchHits.isNotEmpty()) {
                            searchHitIdx = (searchHitIdx - 1 + searchHits.size) % searchHits.size
                            scope.launch { listState.animateScrollToItem(searchHits[searchHitIdx].pageIndex) }
                        }
                    },
                    onNextHit = {
                        if (searchHits.isNotEmpty()) {
                            searchHitIdx = (searchHitIdx + 1) % searchHits.size
                            scope.launch { listState.animateScrollToItem(searchHits[searchHitIdx].pageIndex) }
                        }
                    },
                    onClose = {
                        showSearchBar = false
                        searchQuery = ""
                        searchHits = emptyList()
                    },
                )
            }
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewportSize = it },
            contentAlignment = Alignment.Center,
        ) {
            when {
                passwordPromptRequired -> PdfPasswordGate(
                    wrongPasswordAttempted = wrongPasswordAttempted,
                    passwordInput = passwordInput,
                    onPasswordInputChange = { passwordInput = it },
                    onSubmit = { enteredPassword = passwordInput },
                )
                loading -> CircularProgressIndicator(color = c.accent)
                loadError != null -> StatusBox(stringResource(R.string.pdf_open_error_title), loadError.orEmpty(), SemanticTone.ERROR)
                activeSession != null -> {
                    val pageModifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (activeTool == PdfAnnotationTool.NONE) {
                                Modifier
                                    .transformable(
                                        state = transformState,
                                        canPan = { zoom > ZOOM_ACTIVE_EPSILON },
                                        lockRotationOnZoomPan = true,
                                    )
                                    .pointerInput(Unit) {
                                        detectTapGestures(onDoubleTap = {
                                            if (zoom > DOUBLE_TAP_RESET_THRESHOLD) { zoom = 1f; pan = Offset.Zero }
                                            else zoom = DOUBLE_TAP_PDF_ZOOM
                                        })
                                    }
                            } else Modifier
                        )
                        .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y }

                    LazyColumn(
                        state = listState,
                        modifier = pageModifier,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        userScrollEnabled = activeTool == PdfAnnotationTool.NONE && zoom <= ZOOM_SCROLL_EPSILON,
                    ) {
                        items(activeSession.pageCount, key = { it }) { pageIdx ->
                            PdfPageCard(
                                activeSession = activeSession,
                                pageIdx = pageIdx,
                                desiredPx = if (zoom >= HIGH_RES_ZOOM_THRESHOLD) HIGH_RES_RENDER_PX else STD_RENDER_PX,
                                zoom = zoom,
                                colorFilter = colorFilter,
                                pageLayer = textLayers[pageIdx],
                                pageHits = remember(searchHits, pageIdx) {
                                    searchHits.filter { it.pageIndex == pageIdx }.flatMap { it.matchRects }
                                },
                                pageAnnotations = annotations.filter { it.pageIndex == pageIdx },
                                translatedPage = translatedPage,
                                showTranslatedPage = showTranslatedPage,
                                ocrBusy = ocrBusyPages[pageIdx] == true,
                                activeTool = activeTool,
                                isSelectionPage = selectionPageIdx == pageIdx,
                                selStartWord = selStartWord,
                                selEndWord = selEndWord,
                                callbacks = PdfPageInteractionCallbacks(
                                    onSelectionChange = { s, e ->
                                        selectionPageIdx = if (s == null) -1 else pageIdx
                                        selStartWord = s
                                        selEndWord = e
                                    },
                                    onAddAnnotation = { annotations += it },
                                    onPendingTextNote = { nx, ny ->
                                        noteDraft = ""
                                        pendingNotePage = Triple(pageIdx, nx, ny)
                                    },
                                ),
                            )
                        }
                    }
                }
            }

            PdfOcrSelectionBarHost(
                context = context, selLayer = if (selectionPageIdx >= 0) textLayers[selectionPageIdx] else null,
                selStartWord = selStartWord, selEndWord = selEndWord,
                onSelectRange = { s, e -> selStartWord = s; selEndWord = e },
                onTranslate = ::translateSelectionInline, onAskAi = onAskAi,
                onSearch = { selText -> showSearchBar = true; searchQuery = selText },
                onClear = { selectionPageIdx = -1; selStartWord = null; selEndWord = null },
                onNotify = onNotify,
            )

            if (fullscreen) PdfFullscreenPill(colorFilter, { showFilterSheet = true }, { fullscreen = false })
        }
        AdvancedPdfNarrationHost(
            context, source, enteredPassword, activeSession, showNarrationSheet, narrationDeps,
            onJumpToPage = { idx -> scope.launch { listState.animateScrollToItem(idx) } },
            onDismissSheet = { showNarrationSheet = false },
            onNotify = onNotify,
            isIncognito = isIncognito,
        )
    }

    PdfViewerModalsHost(
        context, scope, source, activeSession, outlineEntries, bookmarks, annotations.size, currentPageIndex, colorFilter, isInLibrary,
        showFilterSheet, showNavSheet, showPdfMenuSheet, pendingNotePage, noteDraft, markdownSheetTitle, markdownSheetBody,
        translationSheetSource, translationBusy, translationSheetResult,
        onUpdateColorFilter = { colorFilter = it },
        onJumpToPage = { idx -> scope.launch { listState.animateScrollToItem(idx) } },
        onToggleBookmark = ::toggleBookmarkAtCurrentPage,
        onDeleteBookmark = { bmId -> bookmarks = bookmarks.filterNot { it.id == bmId } },
        onNoteDraftChange = { noteDraft = it },
        onConfirmAddNote = { pIdx, nx, ny, text -> annotations += PdfAnnotation.TextNote(pIdx, nx, ny, text); pendingNotePage = null },
        onDismissFilterSheet = { showFilterSheet = false },
        onDismissNavSheet = { showNavSheet = false },
        onDismissNoteSheet = { pendingNotePage = null },
        onDismissMarkdownSheet = { markdownSheetTitle = null },
        onDismissTranslationSheet = { translationSheetSource = null },
        onDismissMenuSheet = { showPdfMenuSheet = false },
        onOpenFilterSheet = { showFilterSheet = true },
        onAddToLibrary = onAddToLibrary, onEnterFullscreen = { fullscreen = true },
        onOpenOcrSettings = onOpenOcrSettings, onAskAi = onAskAi, onNotify = onNotify,
    )
}
