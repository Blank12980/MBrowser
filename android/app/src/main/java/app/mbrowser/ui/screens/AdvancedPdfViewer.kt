@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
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
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.engine.openPdfViewer
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.Proxy
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class PdfAnnotationTool { NONE, HIGHLIGHT, PEN, NOTE }

@Composable
internal fun AdvancedPdfViewer(
    source: LocalDocumentSource,
    ocrManager: OcrEngineManager,
    ocrSettings: OcrSettings,
    ocrProxy: Proxy,
    visionFallback: XiaomiOcrEngine.EndpointConfig?,
    onTranslateSnippet: suspend (String) -> Result<String>,
    onTranslatePage: suspend (Bitmap, PdfPageTextLayer) -> Result<Bitmap>,
    onExportTranslation: suspend (LocalDocumentSource, String?, Boolean, android.net.Uri) -> Result<Unit>,
    translationUsesGoogle: Boolean,
    onAskAi: (String) -> Unit,
    onOpenOcrSettings: () -> Unit,
    onNotify: (String) -> Unit,
    onClose: () -> Unit,
    isInLibrary: Boolean = false,
    onAddToLibrary: (() -> Unit)? = null,
    onPageProgressChanged: ((currentPage: Int, totalPages: Int) -> Unit)? = null,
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
        runCatching {
            openPdfViewer(context, source, enteredPassword)
        }.onSuccess { s ->
            session = s
            passwordPromptRequired = false
            loading = false
        }.onFailure { err ->
            loading = false
            if (err is PdfPasswordRequiredException) {
                passwordPromptRequired = true
                wrongPasswordAttempted = err.wrongPassword
            } else {
                loadError = err.message ?: "Не удалось открыть PDF"
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { session?.close() }
    }

    val listState = rememberLazyListState()
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var colorFilter by remember { mutableStateOf(loadSavedReaderColorFilter(context)) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    DialogImmersiveFullscreen(fullscreen)

    // Text layers & OCR
    val textLayers = remember(source, enteredPassword) { mutableStateMapOf<Int, PdfPageTextLayer>() }
    var translatedPage by remember(source, enteredPassword) { mutableStateOf<Pair<Int, Bitmap>?>(null) }
    var showTranslatedPage by remember(source) { mutableStateOf(false) }
    var pageTranslationJob by remember(source) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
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

    // Search
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchHits by remember { mutableStateOf<List<PdfSearchHit>>(emptyList()) }
    var searchHitIdx by remember { mutableIntStateOf(0) }
    var indexingAllPages by remember { mutableStateOf(false) }

    // Outline & Thumbnails
    var showNavSheet by remember { mutableStateOf(false) }
    var outlineEntries by remember { mutableStateOf<List<PdfOutlineEntry>>(emptyList()) }

    // Annotations
    var activeTool by remember { mutableStateOf(PdfAnnotationTool.NONE) }
    val annotations = remember(source) { mutableStateListOf<PdfAnnotation>() }

    // Xiaomi-OCR-0 Markdown sheet & inline translation sheet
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
    val currentPageIndex by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex.coerceAtLeast(0) }
    }

    // Load outline + current page native text automatically
    LaunchedEffect(activeSession) {
        if (activeSession == null) return@LaunchedEffect
        outlineEntries = runCatching {
            PdfTextExtractor.extractOutline(context, source, enteredPassword)
        }.getOrDefault(emptyList())
    }

    LaunchedEffect(activeSession, currentPageIndex) {
        if (activeSession == null) return@LaunchedEffect
        onPageProgressChanged?.invoke(currentPageIndex, activeSession.pageCount)
        val toPrefetch = listOf(currentPageIndex, currentPageIndex + 1).filter { it in 0 until activeSession.pageCount }
        for (pIdx in toPrefetch) {
            if (!textLayers.containsKey(pIdx)) {
                runCatching {
                    PdfTextExtractor.extractPageTextLayer(context, source, pIdx, enteredPassword)
                }.onSuccess { layer ->
                    textLayers[pIdx] = layer
                }
            }
        }
    }

    // Recompute search when query changes
    LaunchedEffect(activeSession, searchQuery) {
        if (activeSession == null) return@LaunchedEffect
        val q = searchQuery.trim()
        if (q.length < 2) {
            searchHits = emptyList()
            searchHitIdx = 0
            return@LaunchedEffect
        }
        indexingAllPages = true
        val extractedAll = runCatching {
            PdfTextExtractor.extractAllPagesText(context, source, enteredPassword)
        }.getOrDefault(emptyMap())
        val merged = HashMap(extractedAll)
        textLayers.forEach { (k, v) ->
            if ((merged[k]?.words?.isEmpty() != false) && v.hasText) {
                merged[k] = v
            }
        }
        indexingAllPages = false
        val hits = PdfTextExtractor.searchAcrossLayers(merged, q)
        searchHits = hits
        searchHitIdx = 0
        if (hits.isNotEmpty()) {
            listState.animateScrollToItem(hits.first().pageIndex)
        }
    }

    fun runOcrOnPage(pageIdx: Int, markdownMode: Boolean = false) {
        val s = activeSession ?: return
        if (ocrBusyPages[pageIdx] == true) return
        scope.launch {
            ocrBusyPages[pageIdx] = true
            try {
                val bmp = s.renderPage(pageIdx, targetWidthPx = 1920)
                val cacheKey = "pdf:${source.name}:${source.path ?: source.uri}:${pageIdx}"
                val forceEngine = if (markdownMode) OcrEngineKind.XIAOMI_OCR_0 else null
                ocrManager.recognize(
                    cacheKey = cacheKey,
                    bitmap = bmp,
                    settings = ocrSettings,
                    forceEngine = forceEngine,
                    markdownMode = markdownMode,
                    visionFallbackEndpoint = visionFallback,
                    proxy = ocrProxy,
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
                }.onFailure { err ->
                    onNotify(err.message ?: "Ошибка распознавания текста")
                }
            } finally {
                ocrBusyPages[pageIdx] = false
            }
        }
    }

    fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PDF текст", text))
        onNotify("Текст скопирован")
    }

    fun shareCurrentPdf() {
        scope.launch {
            val file = activeSession?.activeFile ?: withContext(Dispatchers.IO) {
                val dest = File(context.cacheDir, "share_${source.name.ifBlank { "document.pdf" }}")
                val bytes = source.bytes ?: source.uri?.let { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }
                if (bytes != null) {
                    dest.writeBytes(bytes)
                    dest
                } else null
            }
            if (file == null || !file.isFile) {
                onNotify("Не удалось подготовить PDF для отправки")
                return@launch
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, source.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun printCurrentPdf() {
        val file = activeSession?.activeFile
        val mgr = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        if (file == null && source.bytes == null && source.uri == null) {
            onNotify("Печать недоступна для этого файла")
            return
        }
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes?,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback?,
                extras: Bundle?,
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback?.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder(source.name.ifBlank { "document.pdf" })
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(activeSession?.pageCount ?: PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                    .build()
                callback?.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor?,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback?,
            ) {
                if (destination == null) {
                    callback?.onWriteFailed("Нет дескриптора печати")
                    return
                }
                runCatching {
                    FileOutputStream(destination.fileDescriptor).use { out ->
                        val srcBytes = source.bytes
                        val srcUri = source.uri
                        when {
                            file != null && file.isFile -> file.inputStream().use { it.copyTo(out) }
                            srcBytes != null -> out.write(srcBytes)
                            srcUri != null -> context.contentResolver.openInputStream(srcUri)?.use { it.copyTo(out) }
                        }
                    }
                    callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                }.onFailure { err ->
                    callback?.onWriteFailed(err.message ?: "Ошибка печати")
                }
            }
        }
        mgr.print(source.name.ifBlank { "PDF документ" }, adapter, null)
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextZoom = (zoom * zoomChange).coerceIn(1f, 5f)
        zoom = nextZoom
        if (nextZoom <= 1.02f) {
            pan = Offset.Zero
        } else {
            val maxPanX = (viewportSize.width * (nextZoom - 1f)) * 0.5f
            val maxPanY = (viewportSize.height * (nextZoom - 1f)) * 0.35f
            pan = Offset(
                x = (pan.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                y = (pan.y + panChange.y).coerceIn(-maxPanY, maxPanY),
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (fullscreen) colorFilter.pageBackground(Color(0xFF101114)) else c.canvas)
            .then(
                if (fullscreen) Modifier else Modifier.statusBarsPadding().navigationBarsPadding()
            ),
    ) {
        if (!fullscreen) {
            // Chrome-grade Top App Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MBrowserIconButton(MBrowserIcons.Back, "Закрыть", onClick = onClose)
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = source.name.ifBlank { "PDF документ" },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (activeSession != null) {
                        val hasNative = textLayers[currentPageIndex]?.hasText == true
                        val layerTag = if (hasNative) "Текст готов" else "Скан / OCR"
                        Text(
                            text = "Стр. ${currentPageIndex + 1} / ${activeSession.pageCount} · $layerTag",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                            maxLines = 1,
                        )
                    }
                }
                MBrowserIconButton(
                    icon = MBrowserIcons.Search,
                    contentDescription = "Поиск по PDF",
                    onClick = { showSearchBar = !showSearchBar },
                )
                MBrowserIconButton(
                    icon = MBrowserIcons.Layout,
                    contentDescription = "Оглавление и страницы",
                    onClick = { showNavSheet = true },
                )
                MBrowserIconButton(
                    icon = MBrowserIcons.Fullscreen,
                    contentDescription = "Полноэкранное чтение",
                    onClick = { fullscreen = true },
                )
                MBrowserIconButton(
                    icon = MBrowserIcons.TextScan,
                    contentDescription = "Распознать текст (OCR)",
                    onClick = { runOcrOnPage(currentPageIndex, markdownMode = false) },
                )
                MBrowserIconButton(
                    icon = MBrowserIcons.Share,
                    contentDescription = "Поделиться PDF",
                    onClick = ::shareCurrentPdf,
                )
                MBrowserIconButton(
                    icon = MBrowserIcons.More,
                    contentDescription = "Меню файла",
                    onClick = { showPdfMenuSheet = true },
                )
            }

        // Secondary action strip: Annotations, Dark invert, Zoom controls, Markdown OCR, Print, OCR settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surfaceQuiet)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (activeSession != null) {
                val currentResult = translatedPage?.first == currentPageIndex
                PdfToolChip(
                    when {
                        pageTranslationJob != null -> "Остановить перевод"
                        currentResult && showTranslatedPage -> "Оригинал"
                        currentResult -> "Перевод"
                        translationUsesGoogle -> "Перевести с помощью Google"
                        else -> "Перевести страницу"
                    },
                    true,
                ) {
                    if (pageTranslationJob != null) {
                        pageTranslationJob?.cancel()
                    } else if (currentResult) {
                        showTranslatedPage = !showTranslatedPage
                    } else {
                        val page = currentPageIndex
                        pageTranslationJob = scope.launch {
                            runCatching {
                                val layer = textLayers[page]
                                    ?: PdfTextExtractor.extractPageTextLayer(context, source, page, enteredPassword)
                                val image = activeSession.renderPage(page, targetWidthPx = 1920)
                                onTranslatePage(image, layer).onSuccess { result ->
                                    translatedPage = page to result
                                    showTranslatedPage = true
                                }.onFailure { onNotify(it.message ?: "Не удалось перевести страницу") }
                            }.onFailure { failure ->
                                if (failure is kotlinx.coroutines.CancellationException) throw failure
                                onNotify(failure.message ?: "Не удалось перевести страницу")
                            }
                            pageTranslationJob = null
                        }
                    }
                }
                if (currentResult && showTranslatedPage && translationUsesGoogle) GoogleTranslationAttribution()
                PdfToolChip("Сохранить перевод PDF", pageTranslationJob == null) {
                    rasterExport = false
                    saveTranslation.launch(source.name.substringBeforeLast('.') + "-translated.pdf")
                }
                PdfToolChip("Сохранить упрощённый PDF", pageTranslationJob == null) {
                    rasterExport = true
                    saveTranslation.launch(source.name.substringBeforeLast('.') + "-translated-raster.pdf")
                }
            }
            PdfToolChip("OCR стр.", ocrBusyPages[currentPageIndex] != true) {
                runOcrOnPage(currentPageIndex, markdownMode = false)
            }
            PdfToolChip("Markdown VLM", ocrBusyPages[currentPageIndex] != true) {
                runOcrOnPage(currentPageIndex, markdownMode = true)
            }
            PdfToolChip(
                label = if (activeTool == PdfAnnotationTool.HIGHLIGHT) "Выделение ✓" else "Маркер",
                enabled = true,
            ) {
                activeTool = if (activeTool == PdfAnnotationTool.HIGHLIGHT) PdfAnnotationTool.NONE else PdfAnnotationTool.HIGHLIGHT
            }
            PdfToolChip(
                label = if (activeTool == PdfAnnotationTool.PEN) "Перо ✓" else "Перо",
                enabled = true,
            ) {
                activeTool = if (activeTool == PdfAnnotationTool.PEN) PdfAnnotationTool.NONE else PdfAnnotationTool.PEN
            }
            PdfToolChip(
                label = if (activeTool == PdfAnnotationTool.NOTE) "Заметка ✓" else "Заметка",
                enabled = true,
            ) {
                activeTool = if (activeTool == PdfAnnotationTool.NOTE) PdfAnnotationTool.NONE else PdfAnnotationTool.NOTE
            }
            if (annotations.isNotEmpty()) {
                PdfToolChip("Отменить (${annotations.size})", true) {
                    annotations.removeAt(annotations.lastIndex)
                }
                PdfToolChip("Сохранить PDF", true) {
                    val base = source.name.removeSuffix(".pdf").ifBlank { "annotated" }
                    val pdfDir = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                    val outDir = File(pdfDir, "pdf_edited")
                    val outFile = File(outDir, "${base}_annotated_${System.currentTimeMillis() % 10000}.pdf")
                    scope.launch {
                        PdfAnnotator.saveAnnotatedPdf(context, source, annotations.toList(), outFile, enteredPassword)
                            .onSuccess { saved -> onNotify("Сохранено: ${saved.name}") }
                            .onFailure { err -> onNotify(err.message ?: "Не удалось сохранить PDF") }
                    }
                }
            }
            PdfToolChip(
                if (colorFilter == ReaderColorFilter.ORIGINAL) "Фильтр" else "Фильтр: ${colorFilter.label}",
                true,
            ) {
                showFilterSheet = true
            }
            PdfToolChip("На весь экран", true) {
                fullscreen = true
            }
            PdfToolChip("−", zoom > 1.05f) {
                zoom = (zoom - 0.5f).coerceIn(1f, 5f)
                if (zoom <= 1.02f) pan = Offset.Zero
            }
            PdfToolChip("${(zoom * 100).roundToInt()}%", true) {
                zoom = 1f
                pan = Offset.Zero
            }
            PdfToolChip("+", zoom < 4.9f) {
                zoom = (zoom + 0.5f).coerceIn(1f, 5f)
            }
            PdfToolChip("Печать", activeSession != null) {
                printCurrentPdf()
            }
            PdfToolChip("OCR движок", true) {
                onOpenOcrSettings()
            }
            if (onAddToLibrary != null) {
                PdfToolChip(if (isInLibrary) "В библиотеке ✓" else "В библиотеку", !isInLibrary) {
                    onAddToLibrary()
                }
            }
        }

        // Full-document Search Bar
        if (showSearchBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MBrowserTextField(
                    label = "",
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = "Поиск по всему PDF...",
                    modifier = Modifier.weight(1f),
                )
                if (indexingAllPages) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                } else {
                    Text(
                        text = if (searchHits.isEmpty()) "0/0" else "${searchHitIdx + 1}/${searchHits.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                    )
                }
                MBrowserIconButton(MBrowserIcons.Back, "Предыдущее", onClick = {
                    if (searchHits.isNotEmpty()) {
                        searchHitIdx = (searchHitIdx - 1 + searchHits.size) % searchHits.size
                        scope.launch { listState.animateScrollToItem(searchHits[searchHitIdx].pageIndex) }
                    }
                })
                MBrowserIconButton(MBrowserIcons.Next, "Следующее", onClick = {
                    if (searchHits.isNotEmpty()) {
                        searchHitIdx = (searchHitIdx + 1) % searchHits.size
                        scope.launch { listState.animateScrollToItem(searchHits[searchHitIdx].pageIndex) }
                    }
                })
                MBrowserIconButton(MBrowserIcons.Close, "Закрыть поиск", onClick = {
                    showSearchBar = false
                    searchQuery = ""
                    searchHits = emptyList()
                })
            }
        }
        } // end !fullscreen chrome

        if (!fullscreen) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }

        // Main PDF viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { viewportSize = it },
            contentAlignment = Alignment.Center,
        ) {
            when {
                passwordPromptRequired -> {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 360.dp)
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        StatusBox(
                            title = if (wrongPasswordAttempted) "Неверный пароль" else "Документ защищён паролем",
                            detail = "Введите пароль PDF для расшифровки и просмотра.",
                            tone = if (wrongPasswordAttempted) SemanticTone.ERROR else SemanticTone.NEUTRAL,
                        )
                        MBrowserTextField(
                            label = "Пароль PDF",
                            value = passwordInput,
                            onValueChange = { passwordInput = it },
                            placeholder = "Введите пароль",
                        )
                        MBrowserPrimaryButton(
                            label = "Открыть документ",
                            modifier = Modifier.fillMaxWidth(),
                            enabled = passwordInput.isNotEmpty(),
                            onClick = { enteredPassword = passwordInput },
                        )
                    }
                }
                loading -> CircularProgressIndicator(color = c.accent)
                loadError != null -> StatusBox("Ошибка открытия PDF", loadError!!, SemanticTone.ERROR)
                activeSession != null -> {
                    val pageModifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (activeTool == PdfAnnotationTool.NONE) {
                                Modifier
                                    .transformable(
                                        state = transformState,
                                        canPan = { zoom > 1.02f },
                                        lockRotationOnZoomPan = true,
                                    )
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onDoubleTap = {
                                                if (zoom > 1.15f) {
                                                    zoom = 1f
                                                    pan = Offset.Zero
                                                } else {
                                                    zoom = 2.2f
                                                }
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
                            val aspect = activeSession.pageAspectRatios.getOrElse(pageIdx) { 0.707f }
                            val desiredPx = if (zoom >= 1.6f) 2200 else 1320
                            var pageBitmap by remember(activeSession, pageIdx, desiredPx) {
                                mutableStateOf(activeSession.getCachedPage(pageIdx, desiredPx))
                            }

                            LaunchedEffect(activeSession, pageIdx, desiredPx) {
                                val bmp = runCatching { activeSession.renderPage(pageIdx, desiredPx) }.getOrNull()
                                if (bmp != null) pageBitmap = bmp
                            }

                            val pageLayer = textLayers[pageIdx]
                            val pageHits = remember(searchHits, pageIdx) {
                                searchHits.filter { it.pageIndex == pageIdx }.flatMap { it.matchRects }
                            }
                            val pageAnnotations = annotations.filter { it.pageIndex == pageIdx }
                            var inProgressInk by remember(pageIdx) { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
                            var highlightStart by remember(pageIdx) { mutableStateOf<Pair<Float, Float>?>(null) }
                            var highlightEnd by remember(pageIdx) { mutableStateOf<Pair<Float, Float>?>(null) }
                            var boxSize by remember { mutableStateOf(IntSize.Zero) }

                            val pageFilter = remember(colorFilter) { colorFilter.toComposeColorFilter() }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(aspect)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colorFilter.pageBackground(Color.White))
                                    .border(1.dp, c.divider, RoundedCornerShape(8.dp))
                                    .onSizeChanged { boxSize = it },
                            ) {
                                val visibleBitmap = translatedPage
                                    ?.takeIf { showTranslatedPage && it.first == pageIdx }?.second ?: pageBitmap
                                if (visibleBitmap != null) {
                                    Image(
                                        bitmap = visibleBitmap.asImageBitmap(),
                                        contentDescription = "Страница ${pageIdx + 1}",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.FillBounds,
                                        colorFilter = pageFilter,
                                    )
                                } else {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp, color = c.accent)
                                    }
                                }

                                // Saved annotations + live annotation stroke overlay
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val w = size.width
                                    val h = size.height
                                    pageAnnotations.forEach { ann ->
                                        when (ann) {
                                            is PdfAnnotation.Highlight -> {
                                                drawRect(
                                                    color = Color(0x66FFEB3B),
                                                    topLeft = Offset(ann.rect.left * w, ann.rect.top * h),
                                                    size = Size(ann.rect.width * w, ann.rect.height * h),
                                                )
                                            }
                                            is PdfAnnotation.InkStroke -> {
                                                if (ann.points.size >= 2) {
                                                    val p = Path().apply {
                                                        moveTo(ann.points.first().first * w, ann.points.first().second * h)
                                                        ann.points.drop(1).forEach { lineTo(it.first * w, it.second * h) }
                                                    }
                                                    drawPath(
                                                        path = p,
                                                        color = Color(ann.argb),
                                                        style = Stroke(
                                                            width = (ann.strokeWidthNorm * w).coerceAtLeast(3f),
                                                            cap = StrokeCap.Round,
                                                            join = StrokeJoin.Round,
                                                        ),
                                                    )
                                                }
                                            }
                                            is PdfAnnotation.TextNote -> {
                                                drawCircle(
                                                    color = Color(0xFFFFC107),
                                                    radius = 12f,
                                                    center = Offset(ann.nx * w, ann.ny * h),
                                                )
                                            }
                                        }
                                    }
                                    val hs = highlightStart
                                    val he = highlightEnd
                                    if (hs != null && he != null) {
                                        val l = min(hs.first, he.first) * w
                                        val t = min(hs.second, he.second) * h
                                        val r = max(hs.first, he.first) * w
                                        val b = max(hs.second, he.second) * h
                                        drawRect(Color(0x55FFEB3B), Offset(l, t), Size(r - l, b - t))
                                    }
                                    if (inProgressInk.size >= 2) {
                                        val p = Path().apply {
                                            moveTo(inProgressInk.first().first * w, inProgressInk.first().second * h)
                                            inProgressInk.drop(1).forEach { lineTo(it.first * w, it.second * h) }
                                        }
                                        drawPath(
                                            path = p,
                                            color = Color(0xFFE53935),
                                            style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                        )
                                    }
                                }

                                // Interactive text selection overlay (native PDF text or OCR)
                                if (activeTool == PdfAnnotationTool.NONE && pageLayer != null && pageLayer.hasText) {
                                    InteractiveTextSelectionOverlay(
                                        lines = pageLayer.lines,
                                        selectedStartIdx = if (selectionPageIdx == pageIdx) selStartWord else null,
                                        selectedEndIdx = if (selectionPageIdx == pageIdx) selEndWord else null,
                                        onSelectionChange = { s, e ->
                                            selectionPageIdx = if (s == null) -1 else pageIdx
                                            selStartWord = s
                                            selEndWord = e
                                        },
                                        searchHighlightRects = pageHits,
                                        showSubtleLiveTextOutlines = false,
                                        zoom = zoom,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else if (activeTool != PdfAnnotationTool.NONE) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .pointerInput(activeTool, pageIdx) {
                                                if (activeTool == PdfAnnotationTool.NOTE) {
                                                    detectTapGestures { pos ->
                                                        if (boxSize.width > 0 && boxSize.height > 0) {
                                                            noteDraft = ""
                                                            pendingNotePage = Triple(
                                                                pageIdx,
                                                                (pos.x / boxSize.width).coerceIn(0f, 1f),
                                                                (pos.y / boxSize.height).coerceIn(0f, 1f),
                                                            )
                                                        }
                                                    }
                                                } else {
                                                    detectDragGestures(
                                                        onDragStart = { pos ->
                                                            if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                                                            val nx = (pos.x / boxSize.width).coerceIn(0f, 1f)
                                                            val ny = (pos.y / boxSize.height).coerceIn(0f, 1f)
                                                            if (activeTool == PdfAnnotationTool.PEN) {
                                                                inProgressInk = listOf(nx to ny)
                                                            } else if (activeTool == PdfAnnotationTool.HIGHLIGHT) {
                                                                highlightStart = nx to ny
                                                                highlightEnd = nx to ny
                                                            }
                                                        },
                                                        onDrag = { change, _ ->
                                                            change.consume()
                                                            if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                                                            val nx = (change.position.x / boxSize.width).coerceIn(0f, 1f)
                                                            val ny = (change.position.y / boxSize.height).coerceIn(0f, 1f)
                                                            if (activeTool == PdfAnnotationTool.PEN) {
                                                                inProgressInk = inProgressInk + (nx to ny)
                                                            } else if (activeTool == PdfAnnotationTool.HIGHLIGHT) {
                                                                highlightEnd = nx to ny
                                                            }
                                                        },
                                                        onDragEnd = {
                                                            if (activeTool == PdfAnnotationTool.PEN && inProgressInk.size >= 2) {
                                                                annotations += PdfAnnotation.InkStroke(pageIdx, inProgressInk)
                                                            }
                                                            if (activeTool == PdfAnnotationTool.HIGHLIGHT) {
                                                                val hs = highlightStart
                                                                val he = highlightEnd
                                                                if (hs != null && he != null) {
                                                                    val rect = NormalizedRect(
                                                                        min(hs.first, he.first),
                                                                        min(hs.second, he.second),
                                                                        max(hs.first, he.first),
                                                                        max(hs.second, he.second),
                                                                    ).clamped()
                                                                    if (rect.width > 0.01f && rect.height > 0.008f) {
                                                                        annotations += PdfAnnotation.Highlight(pageIdx, rect)
                                                                    }
                                                                }
                                                            }
                                                            inProgressInk = emptyList()
                                                            highlightStart = null
                                                            highlightEnd = null
                                                        },
                                                        onDragCancel = {
                                                            inProgressInk = emptyList()
                                                            highlightStart = null
                                                            highlightEnd = null
                                                        },
                                                    )
                                                }
                                            },
                                    )
                                }

                                // Page number & OCR spinner badge in corner
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(8.dp)
                                        .clip(CircleShape)
                                        .background(c.surface.copy(alpha = 0.88f))
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (ocrBusyPages[pageIdx] == true) {
                                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = c.accent)
                                    }
                                    Text(
                                        text = "${pageIdx + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = c.ink,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Fixed-size unscaled OCR action bar docked outside zoomed LazyColumn
            val selLayer = if (selectionPageIdx >= 0) textLayers[selectionPageIdx] else null
            val selWords = remember(selLayer) { selLayer?.lines?.flatMap { it.words }.orEmpty() }
            val sWord = selStartWord
            val eWord = selEndWord
            val hasWordBounds = sWord != null && eWord != null
            if (selLayer != null && hasWordBounds && selWords.isNotEmpty()) {
                val lo = minOf(sWord, eWord).coerceIn(0, selWords.lastIndex)
                val hi = maxOf(sWord, eWord).coerceIn(0, selWords.lastIndex)
                val selText = remember(selLayer, lo, hi) {
                    extractTextForWordRange(selLayer.lines, lo..hi)
                }
                if (selText.isNotBlank()) {
                    OcrSelectionActionBar(
                        selectedText = selText,
                        canSelectAll = lo > 0 || hi < selWords.lastIndex,
                        onCopy = { copyToClipboard(selText) },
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
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp),
                    )
                }
            }

            if (fullscreen) {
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
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { fullscreen = false }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = MBrowserIcons.FullscreenExit,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Text("Выйти", style = MaterialTheme.typography.labelMedium, color = Color.White)
                        }
                    }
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

    // Outline & Thumbnails Sheet
    if (showNavSheet && activeSession != null) {
        var navTab by remember { mutableIntStateOf(if (outlineEntries.isNotEmpty()) 0 else 1) }
        MBrowserBottomSheet(
            title = "Навигация по PDF",
            onDismiss = { showNavSheet = false },
        ) {
            ActionTabRow(
                tabs = listOf("Оглавление", "Страницы (${activeSession.pageCount})"),
                selectedIndex = navTab,
                onSelect = { navTab = it },
            )
            if (navTab == 0) {
                if (outlineEntries.isEmpty()) {
                    Text(
                        text = "В этом PDF нет встроенного оглавления.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        LazyColumn {
                            items(outlineEntries.size) { idx ->
                                val item = outlineEntries[idx]
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            showNavSheet = false
                                            scope.launch { listState.animateScrollToItem(item.pageIndex) }
                                        }
                                        .padding(start = (8 + item.level * 14).dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = item.title,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = c.ink,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "стр. ${item.pageIndex + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = c.inkSecondary,
                                    )
                                }
                                HorizontalDivider(thickness = 0.5.dp, color = c.divider)
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(96.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp, max = 400.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items((0 until activeSession.pageCount).toList()) { pIdx ->
                        var thumb by remember(activeSession, pIdx) { mutableStateOf(activeSession.getCachedPage(pIdx, 220)) }
                        LaunchedEffect(activeSession, pIdx) {
                            thumb = runCatching { activeSession.renderThumbnail(pIdx, 220) }.getOrNull()
                        }
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    width = if (pIdx == currentPageIndex) 2.dp else 1.dp,
                                    color = if (pIdx == currentPageIndex) c.accent else c.divider,
                                    shape = RoundedCornerShape(10.dp),
                                )
                                .clickable {
                                    showNavSheet = false
                                    scope.launch { listState.animateScrollToItem(pIdx) }
                                }
                                .padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(activeSession.pageAspectRatios.getOrElse(pIdx) { 0.707f })
                                    .background(colorFilter.pageBackground(Color.White), RoundedCornerShape(6.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (thumb != null) {
                                    Image(
                                        bitmap = thumb!!.asImageBitmap(),
                                        contentDescription = "Миниатюра ${pIdx + 1}",
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop,
                                        colorFilter = colorFilter.toComposeColorFilter(),
                                    )
                                }
                            }
                            Text(
                                text = "${pIdx + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = c.ink,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    // Text Note input sheet
    pendingNotePage?.let { (pIdx, nx, ny) ->
        MBrowserBottomSheet(
            title = "Заметка на стр. ${pIdx + 1}",
            onDismiss = { pendingNotePage = null },
        ) {
            MBrowserTextField(
                label = "Текст заметки",
                value = noteDraft,
                onValueChange = { noteDraft = it },
                placeholder = "Введите комментарий",
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton("Отмена", onClick = { pendingNotePage = null })
                MBrowserPrimaryButton("Добавить", enabled = noteDraft.isNotBlank(), onClick = {
                    annotations += PdfAnnotation.TextNote(pIdx, nx, ny, noteDraft.trim())
                    pendingNotePage = null
                })
            }
        }
    }

    // Xiaomi-OCR-0 Markdown inspection sheet
    markdownSheetTitle?.let { title ->
        MBrowserBottomSheet(
            title = title,
            onDismiss = { markdownSheetTitle = null },
        ) {
            SelectionContainer {
                Text(
                    text = markdownSheetBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.ink,
                )
            }
            MBrowserActionsRow {
                MBrowserSecondaryButton("Копировать", icon = MBrowserIcons.Copy, onClick = {
                    copyToClipboard(markdownSheetBody)
                })
                MBrowserPrimaryButton("В чат ИИ", icon = MBrowserIcons.Agent, onClick = {
                    val body = markdownSheetBody
                    markdownSheetTitle = null
                    onAskAi("Разбери содержимое страницы PDF:\n$body")
                })
            }
        }
    }

    // Inline quick translation sheet
    translationSheetSource?.let { srcText ->
        MBrowserBottomSheet(
            title = "Перевод выделенного текста",
            onDismiss = { translationSheetSource = null },
        ) {
            SubheadTitle("Оригинал")
            SelectionContainer {
                Text(srcText, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            SubheadTitle("Перевод")
            if (translationBusy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                    Text("Переводим...", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                }
            } else {
                SelectionContainer {
                    Text(
                        text = translationSheetResult.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.ink,
                    )
                }
            }
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = "Копировать перевод",
                    icon = MBrowserIcons.Copy,
                    enabled = !translationBusy && !translationSheetResult.isNullOrBlank(),
                    onClick = { copyToClipboard(translationSheetResult.orEmpty()) },
                )
                MBrowserPrimaryButton("В чат ИИ", icon = MBrowserIcons.Agent, onClick = {
                    translationSheetSource = null
                    onAskAi("Объясни этот фрагмент:\n$srcText")
                })
            }
        }
    }

    if (showPdfMenuSheet) {
        MBrowserBottomSheet(title = "Меню файла", onDismiss = { showPdfMenuSheet = false }) {
            MBrowserRuleList {
                if (onAddToLibrary != null) {
                    RuleListRow(
                        title = if (isInLibrary) "В библиотеке" else "Добавить в библиотеку",
                        leadingIcon = MBrowserIcons.Book,
                        active = isInLibrary,
                        onClick = {
                            showPdfMenuSheet = false
                            if (!isInLibrary) onAddToLibrary() else onNotify("Книга уже в библиотеке")
                        },
                    )
                }
                RuleListRow(
                    title = "Фильтр чтения",
                    detail = colorFilter.label,
                    leadingIcon = MBrowserIcons.Filter,
                    onClick = {
                        showPdfMenuSheet = false
                        showFilterSheet = true
                    },
                )
                RuleListRow(
                    title = "На весь экран",
                    leadingIcon = MBrowserIcons.Fullscreen,
                    onClick = {
                        showPdfMenuSheet = false
                        fullscreen = true
                    },
                )
                RuleListRow(
                    title = "Печать",
                    leadingIcon = MBrowserIcons.Print,
                    onClick = {
                        showPdfMenuSheet = false
                        printCurrentPdf()
                    },
                )
                RuleListRow(
                    title = "Поделиться PDF",
                    leadingIcon = MBrowserIcons.Share,
                    onClick = {
                        showPdfMenuSheet = false
                        shareCurrentPdf()
                    },
                )
                RuleListRow(
                    title = "OCR движок",
                    leadingIcon = MBrowserIcons.TextScan,
                    showBottomDivider = false,
                    onClick = {
                        showPdfMenuSheet = false
                        onOpenOcrSettings()
                    },
                )
            }
        }
    }
}

@Composable
private fun PdfToolChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (enabled) c.surface else c.surfaceQuiet)
            .border(1.dp, c.divider, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) c.ink else c.inkSecondary,
            maxLines = 1,
        )
    }
}
