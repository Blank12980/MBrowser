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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfAnnotation
import app.mbrowser.engine.PdfAnnotator
import app.mbrowser.engine.PdfOutlineEntry
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.PdfPasswordRequiredException
import app.mbrowser.engine.PdfSearchHit
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.engine.openPdfViewer
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.net.Proxy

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
    narrationDeps: PdfNarrationDeps? = null,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var passwordPromptRequired by remember { mutableStateOf(false) }
    var wrongPasswordAttempted by remember { mutableStateOf(false) }
    var enteredPassword by remember { mutableStateOf<String?>(null) }
    var passwordInput by remember { mutableStateOf("") }
    var showPdfMenuSheet by remember { mutableStateOf(false) }

    var session by remember { mutableStateOf<PdfViewerSession?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(source, enteredPassword) {
        loading = true
        loadError = null
        session?.close()
        session = null
        runCatching { openPdfViewer(context, source, enteredPassword) }
            .onSuccess { s ->
                session = s
                passwordPromptRequired = false
                loading = false
            }
            .onFailure { err ->
                loading = false
                if (err is PdfPasswordRequiredException) {
                    passwordPromptRequired = true
                    wrongPasswordAttempted = err.wrongPassword
                } else {
                    loadError = err.message ?: "Не удалось открыть PDF"
                }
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
                        .onSuccess { onNotify("Переведённый PDF сохранён") }
                        .onFailure { onNotify(it.message ?: "Не удалось сохранить PDF") }
                } finally {
                    pageTranslationJob = null
                }
            }
        }
    }
    DisposableEffect(translatedPage) {
        val rendered = translatedPage?.second
        onDispose { rendered?.recycle() }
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
                .onFailure { err -> translationSheetResult = "Ошибка: ${err.message ?: "не удалось перевести"}" }
        }
    }

    val activeSession = session
    val currentPageIndex by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex.coerceAtLeast(0) } }

    LaunchedEffect(activeSession) {
        if (activeSession == null) return@LaunchedEffect
        outlineEntries = runCatching { activeSession.getOrOpenTextSession(context, source).extractOutline() }.getOrDefault(emptyList())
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
            searchHits = emptyList()
            searchHitIdx = 0
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(250L)
        indexingAllPages = true
        val extractedAll = runCatching { activeSession.getOrOpenTextSession(context, source).extractAllPages() }.getOrDefault(emptyMap())
        val merged = HashMap(extractedAll)
        textLayers.forEach { (k, v) -> if ((merged[k]?.words?.isEmpty() != false) && v.hasText) merged[k] = v }
        indexingAllPages = false
        val hits = PdfTextExtractor.searchAcrossLayers(merged, q)
        searchHits = hits
        searchHitIdx = 0
        if (hits.isNotEmpty()) listState.animateScrollToItem(hits.first().pageIndex)
    }

    fun runOcrOnPage(pageIdx: Int, markdownMode: Boolean = false) {
        val s = activeSession ?: return
        if (ocrBusyPages[pageIdx] == true) return
        scope.launch {
            ocrBusyPages[pageIdx] = true
            try {
                val bmp = s.renderPage(pageIdx, targetWidthPx = 1920, cache = false)
                val cacheKey = "pdf:${source.name}:${source.path ?: source.uri}:${pageIdx}"
                ocrManager.recognize(
                    cacheKey = cacheKey,
                    bitmap = bmp,
                    settings = ocrSettings,
                    forceEngine = if (markdownMode) OcrEngineKind.XIAOMI_OCR_0 else null,
                    markdownMode = markdownMode,
                    visionFallbackEndpoint = visionFallback,
                    proxyForUrl = ocrProxy,
                ).onSuccess { res ->
                    val md = res.markdown
                    if (markdownMode && !md.isNullOrBlank()) {
                        markdownSheetTitle = "Страница ${pageIdx + 1} · ${res.engine.label}"
                        markdownSheetBody = md
                    } else if (res.lines.isNotEmpty()) {
                        textLayers[pageIdx] = PdfPageTextLayer(pageIdx, res.lines, res.fullText)
                        onNotify("Распознано строк: ${res.lines.size} (${res.engine.label})")
                    } else {
                        onNotify("Текст на странице ${pageIdx + 1} не найден")
                    }
                }.onFailure { err -> onNotify(err.message ?: "Ошибка распознавания текста") }
            } finally {
                ocrBusyPages[pageIdx] = false
            }
        }
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextZoom = (zoom * zoomChange).coerceIn(1f, 5f)
        zoom = nextZoom
        if (nextZoom <= 1.02f) {
            pan = Offset.Zero
        } else {
            val maxPanX = (viewportSize.width * (nextZoom - 1f)) * 0.5f
            val maxPanY = (viewportSize.height * (nextZoom - 1f)) * 0.35f
            pan = Offset((pan.x + panChange.x).coerceIn(-maxPanX, maxPanX), (pan.y + panChange.y).coerceIn(-maxPanY, maxPanY))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (fullscreen) colorFilter.pageBackground(Color(0xFF101114)) else c.canvas)
            .then(if (fullscreen) Modifier else Modifier.statusBarsPadding().navigationBarsPadding()),
    ) {
        if (!fullscreen) {
            PdfTopAppBar(
                docTitle = source.name.ifBlank { "PDF документ" },
                activeSession = activeSession,
                currentPageIndex = currentPageIndex,
                hasNativeLayer = textLayers[currentPageIndex]?.hasText == true,
                onClose = onClose,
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
                        pageTranslationJob = scope.launch {
                            runCatching {
                                val layer = textLayers[p] ?: activeSession.getOrOpenTextSession(context, source).extractPage(p)
                                val image = activeSession.renderPage(p, targetWidthPx = 1920, cache = false)
                                onTranslatePage(image, layer).onSuccess { result ->
                                    translatedPage = p to result
                                    showTranslatedPage = true
                                }.onFailure { onNotify(it.message ?: "Не удалось перевести страницу") }
                            }.onFailure { failure ->
                                if (failure is kotlinx.coroutines.CancellationException) throw failure
                                onNotify(failure.message ?: "Не удалось перевести страницу")
                            }
                            pageTranslationJob = null
                        }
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
                    val base = source.name.removeSuffix(".pdf").ifBlank { "annotated" }
                    val pdfDir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                    val outFile = File(File(pdfDir, "pdf_edited"), "${base}_annotated_${System.currentTimeMillis() % 10000}.pdf")
                    scope.launch {
                        PdfAnnotator.saveAnnotatedPdf(context, source, annotations.toList(), outFile, enteredPassword)
                            .onSuccess { saved -> onNotify("Сохранено: ${saved.name}") }
                            .onFailure { err -> onNotify(err.message ?: "Не удалось сохранить PDF") }
                    }
                },
                onOpenFilterSheet = { showFilterSheet = true },
                onEnterFullscreen = { fullscreen = true },
                onZoomChange = { nextZoom ->
                    zoom = nextZoom.coerceIn(1f, 5f)
                    if (zoom <= 1.02f) pan = Offset.Zero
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
                loadError != null -> StatusBox("Ошибка открытия PDF", loadError.orEmpty(), SemanticTone.ERROR)
                activeSession != null -> {
                    val pageModifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (activeTool == PdfAnnotationTool.NONE) {
                                Modifier
                                    .transformable(state = transformState, canPan = { zoom > 1.02f }, lockRotationOnZoomPan = true)
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onDoubleTap = {
                                                if (zoom > 1.15f) {
                                                    zoom = 1f
                                                    pan = Offset.Zero
                                                } else zoom = 2.2f
                                            },
                                        )
                                    }
                            } else Modifier
                        )
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                            translationX = pan.x
                            translationY = pan.y
                        }

                    LazyColumn(
                        state = listState,
                        modifier = pageModifier,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        userScrollEnabled = activeTool == PdfAnnotationTool.NONE && zoom <= 1.05f,
                    ) {
                        items(activeSession.pageCount, key = { it }) { pageIdx ->
                            PdfPageCard(
                                activeSession = activeSession,
                                pageIdx = pageIdx,
                                desiredPx = if (zoom >= 1.6f) 2200 else 1320,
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

            val selLayer = if (selectionPageIdx >= 0) textLayers[selectionPageIdx] else null
            val selWords = remember(selLayer) { selLayer?.lines?.flatMap { it.words }.orEmpty() }
            val sWord = selStartWord
            val eWord = selEndWord
            val hasWordBounds = sWord != null && eWord != null
            if (selLayer != null && hasWordBounds && selWords.isNotEmpty()) {
                val lo = minOf(requireNotNull(sWord), requireNotNull(eWord)).coerceIn(0, selWords.lastIndex)
                val hi = maxOf(requireNotNull(sWord), requireNotNull(eWord)).coerceIn(0, selWords.lastIndex)
                val selText = remember(selLayer, lo, hi) { extractTextForWordRange(selLayer.lines, lo..hi) }
                if (selText.isNotBlank()) {
                    OcrSelectionActionBar(
                        selectedText = selText,
                        canSelectAll = lo > 0 || hi < selWords.lastIndex,
                        onCopy = { copyPdfTextToClipboard(context, selText, onNotify) },
                        onSelectAll = {
                            selStartWord = 0
                            selEndWord = selWords.lastIndex
                        },
                        onTranslate = { translateSelectionInline(selText) },
                        onAskAi = { onAskAi(selText) },
                        onSearch = {
                            showSearchBar = true
                            searchQuery = selText
                        },
                        onClear = {
                            selectionPageIdx = -1
                            selStartWord = null
                            selEndWord = null
                        },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
                    )
                }
            }

            if (fullscreen) PdfFullscreenPill(colorFilter, { showFilterSheet = true }, { fullscreen = false })
        }
        AdvancedPdfNarrationHost(
            context, source, enteredPassword, activeSession, showNarrationSheet, narrationDeps,
            onJumpToPage = { idx -> scope.launch { listState.animateScrollToItem(idx) } },
            onDismissSheet = { showNarrationSheet = false },
            onNotify = onNotify,
        )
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
    if (showNavSheet && activeSession != null) {
        PdfNavigationSheet(
            activeSession = activeSession,
            outlineEntries = outlineEntries,
            currentPageIndex = currentPageIndex,
            colorFilter = colorFilter,
            onJumpToPage = { idx -> scope.launch { listState.animateScrollToItem(idx) } },
            onDismiss = { showNavSheet = false },
        )
    }
    pendingNotePage?.let { (pIdx, nx, ny) ->
        PdfNoteInputSheet(
            pageIndex = pIdx,
            noteDraft = noteDraft,
            onNoteDraftChange = { noteDraft = it },
            onAddNote = {
                annotations += PdfAnnotation.TextNote(pIdx, nx, ny, noteDraft.trim())
                pendingNotePage = null
            },
            onDismiss = { pendingNotePage = null },
        )
    }
    markdownSheetTitle?.let { title ->
        PdfMarkdownResultSheet(
            title = title,
            body = markdownSheetBody,
            onCopy = { copyPdfTextToClipboard(context, markdownSheetBody, onNotify) },
            onAskAi = {
                val body = markdownSheetBody
                markdownSheetTitle = null
                onAskAi("Разбери содержимое страницы PDF:\n$body")
            },
            onDismiss = { markdownSheetTitle = null },
        )
    }
    translationSheetSource?.let { srcText ->
        PdfTranslationSheet(
            sourceText = srcText,
            translationBusy = translationBusy,
            translationResult = translationSheetResult,
            onCopyTranslation = { copyPdfTextToClipboard(context, translationSheetResult.orEmpty(), onNotify) },
            onAskAi = {
                translationSheetSource = null
                onAskAi("Объясни этот фрагмент:\n$srcText")
            },
            onDismiss = { translationSheetSource = null },
        )
    }
    if (showPdfMenuSheet) {
        PdfFileMenuSheet(
            isInLibrary = isInLibrary,
            colorFilter = colorFilter,
            onAddToLibrary = onAddToLibrary,
            onNotifyAlreadyInLibrary = { onNotify("Книга уже в библиотеке") },
            onOpenFilterSheet = { showFilterSheet = true },
            onEnterFullscreen = { fullscreen = true },
            onPrint = { printPdfDocument(context, activeSession, source, onNotify) },
            onShare = { scope.launch { sharePdfDocument(context, activeSession, source, onNotify) } },
            onOpenOcrSettings = onOpenOcrSettings,
            onDismiss = { showPdfMenuSheet = false },
        )
    }
}
