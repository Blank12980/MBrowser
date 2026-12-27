package app.mbrowser.ui.screens

import android.content.Context
import android.os.Environment
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfAnnotation
import app.mbrowser.engine.PdfAnnotator
import app.mbrowser.engine.PdfBookmark
import app.mbrowser.engine.PdfOutlineEntry
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.appStr
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import android.os.CancellationSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Proxy
import java.util.UUID

private const val OCR_PAGE_WIDTH_PX = 1920
private const val PRINT_COPY_BUF_BYTES = 16 * 1024

internal fun copyPdfForShare(
    context: Context,
    activeSession: PdfViewerSession?,
    source: LocalDocumentSource,
): File? {
    val shareDir = File(context.cacheDir, "shared")
    val dest = safeChildFile(shareDir, source.name.ifBlank { "document.pdf" }, "document.pdf")
    val origFile = if (activeSession?.isDecryptedCopy == true) {
        activeSession.originalSourceFile
    } else {
        activeSession?.activeFile
    }
    val origUri = if (activeSession?.isDecryptedCopy == true) {
        activeSession.originalSourceUri ?: source.uri
    } else {
        source.uri
    }
    val srcBytes = source.bytes
    return when {
        origFile != null && origFile.isFile -> {
            origFile.inputStream().use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            dest
        }
        activeSession?.isDecryptedCopy != true && srcBytes != null -> {
            dest.writeBytes(srcBytes)
            dest
        }
        origUri != null -> {
            context.contentResolver.openInputStream(origUri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            dest
        }
        srcBytes != null -> {
            dest.writeBytes(srcBytes)
            dest
        }
        else -> null
    }
}

internal fun copyStreamWithCancellation(
    input: InputStream,
    output: OutputStream,
    signal: CancellationSignal?,
): Boolean {
    val buffer = ByteArray(PRINT_COPY_BUF_BYTES)
    while (true) {
        if (signal?.isCanceled == true) return false
        val read = input.read(buffer)
        if (read < 0) return true
        output.write(buffer, 0, read)
    }
}

internal fun launchPdfPageTranslation(
    context: Context,
    scope: CoroutineScope,
    activeSession: PdfViewerSession,
    source: LocalDocumentSource,
    pageIndex: Int,
    textLayers: Map<Int, PdfPageTextLayer>,
    onTranslatePage: suspend (android.graphics.Bitmap, PdfPageTextLayer) -> Result<android.graphics.Bitmap>,
    onSuccess: (android.graphics.Bitmap) -> Unit,
    onNotify: (String) -> Unit,
    onDone: () -> Unit,
): kotlinx.coroutines.Job = scope.launch {
    try {
        runCatching {
            val layer = textLayers[pageIndex] ?: activeSession.getOrOpenTextSession(context, source).extractPage(pageIndex)
            val image = activeSession.renderPage(pageIndex, targetWidthPx = OCR_PAGE_WIDTH_PX, cache = false)
            onTranslatePage(image, layer).onSuccess(onSuccess)
                .onFailure { onNotify(it.message ?: appStr(R.string.pdf_translate_page_failed, "Failed to translate page")) }
        }.onFailure { failure ->
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            onNotify(failure.message ?: appStr(R.string.pdf_translate_page_failed, "Failed to translate page"))
        }
    } finally {
        onDone()
    }
}

internal fun launchPdfOcrOnPage(
    scope: CoroutineScope,
    activeSession: PdfViewerSession,
    source: LocalDocumentSource,
    pageIdx: Int,
    markdownMode: Boolean,
    ocrManager: OcrEngineManager,
    ocrSettings: OcrSettings,
    visionFallback: XiaomiOcrEngine.EndpointConfig?,
    ocrProxy: (String) -> Proxy?,
    ocrBusyPages: MutableMap<Int, Boolean>,
    textLayers: MutableMap<Int, PdfPageTextLayer>,
    onMarkdownResult: (title: String, body: String) -> Unit,
    onNotify: (String) -> Unit,
    isIncognito: Boolean = false,
) {
    if (ocrBusyPages[pageIdx] == true) return
    scope.launch {
        ocrBusyPages[pageIdx] = true
        var bmp: android.graphics.Bitmap? = null
        try {
            bmp = activeSession.renderPage(pageIdx, targetWidthPx = OCR_PAGE_WIDTH_PX, cache = false)
            val sourceKey = source.path ?: source.uri?.toString()
                ?: source.bytes?.let { "${it.size}:${it.contentHashCode()}" }
                ?: source.name
            val cacheKey = "pdf:$sourceKey:$pageIdx"
            ocrManager.recognize(
                cacheKey = cacheKey,
                bitmap = bmp,
                settings = ocrSettings,
                forceEngine = if (markdownMode) OcrEngineKind.XIAOMI_OCR_0 else null,
                markdownMode = markdownMode,
                visionFallbackEndpoint = visionFallback,
                proxyForUrl = ocrProxy,
                incognito = isIncognito,
            ).onSuccess { res ->
                val md = res.markdown
                if (markdownMode && !md.isNullOrBlank()) {
                    onMarkdownResult(
                        appStr(R.string.pdf_page_engine_title, "Page %1\$d · %2\$s", pageIdx + 1, res.engine.label),
                        md,
                    )
                } else if (res.lines.isNotEmpty()) {
                    textLayers[pageIdx] = PdfPageTextLayer(pageIdx, res.lines, res.fullText)
                    onNotify(
                        appStr(
                            R.string.pdf_ocr_lines_found,
                            "Recognized lines: %1\$d (%2\$s)",
                            res.lines.size,
                            res.engine.label,
                        ),
                    )
                } else {
                    onNotify(appStr(R.string.pdf_ocr_no_text_page, "No text found on page %1\$d", pageIdx + 1))
                }
            }.onFailure { err -> onNotify(err.message ?: appStr(R.string.pdf_ocr_failed, "Text recognition failed")) }
        } finally {
            bmp?.recycle()
            ocrBusyPages[pageIdx] = false
        }
    }
}

@Composable
internal fun BoxScope.PdfOcrSelectionBarHost(
    context: Context,
    selLayer: PdfPageTextLayer?,
    selStartWord: Int?,
    selEndWord: Int?,
    onSelectRange: (Int, Int) -> Unit,
    onTranslate: (String) -> Unit,
    onAskAi: (String) -> Unit,
    onSearch: (String) -> Unit,
    onClear: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val selWords = remember(selLayer) { selLayer?.lines?.flatMap { it.words }.orEmpty() }
    val hasWordBounds = selStartWord != null && selEndWord != null
    if (selLayer == null || !hasWordBounds || selWords.isEmpty()) return
    val lo = minOf(requireNotNull(selStartWord), requireNotNull(selEndWord)).coerceIn(0, selWords.lastIndex)
    val hi = maxOf(requireNotNull(selStartWord), requireNotNull(selEndWord)).coerceIn(0, selWords.lastIndex)
    val selText = remember(selLayer, lo, hi) { extractTextForWordRange(selLayer.lines, lo..hi) }
    if (selText.isBlank()) return
    OcrSelectionActionBar(
        selectedText = selText,
        canSelectAll = lo > 0 || hi < selWords.lastIndex,
        onCopy = { copyPdfTextToClipboard(context, selText, onNotify) },
        onSelectAll = { onSelectRange(0, selWords.lastIndex) },
        onTranslate = { onTranslate(selText) },
        onAskAi = { onAskAi(selText) },
        onSearch = { onSearch(selText) },
        onClear = onClear,
        modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
    )
}

internal fun saveAnnotatedPdfToDownloads(
    context: Context,
    scope: CoroutineScope,
    source: LocalDocumentSource,
    annotations: List<PdfAnnotation>,
    enteredPassword: String?,
    onNotify: (String) -> Unit,
) {
    val baseRaw = source.name.replace('\\', '/').substringAfterLast('/').removeSuffix(".pdf")
    val base = sanitizeShareFileName(baseRaw, "annotated")
    val pdfDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
    val outFile = safeChildFile(
        File(pdfDir, "pdf_edited"),
        "${base}_annotated_${UUID.randomUUID().toString().take(8)}.pdf",
        "annotated.pdf",
    )
    scope.launch {
        var encryptionRemoved = false
        PdfAnnotator.saveAnnotatedPdf(
            context = context,
            source = source,
            annotations = annotations,
            outFile = outFile,
            password = enteredPassword,
            onEncryptionRemoved = { encryptionRemoved = true },
        )
            .onSuccess { saved ->
                val note = if (encryptionRemoved) {
                    appStr(R.string.pdf_saved_decrypted, "Saved without password protection: %1\$s", saved.name)
                } else {
                    appStr(R.string.pdf_saved_named, "Saved: %1\$s", saved.name)
                }
                onNotify(note)
            }
            .onFailure { err -> onNotify(err.message ?: appStr(R.string.pdf_save_failed, "Failed to save PDF")) }
    }
}

@Composable
internal fun PdfViewerModalsHost(
    context: Context,
    scope: CoroutineScope,
    source: LocalDocumentSource,
    activeSession: PdfViewerSession?,
    outlineEntries: List<PdfOutlineEntry>,
    bookmarks: List<PdfBookmark>,
    annotationsCount: Int,
    currentPageIndex: Int,
    colorFilter: ReaderColorFilter,
    isInLibrary: Boolean,
    showFilterSheet: Boolean,
    showNavSheet: Boolean,
    showPdfMenuSheet: Boolean,
    pendingNotePage: Triple<Int, Float, Float>?,
    noteDraft: String,
    markdownSheetTitle: String?,
    markdownSheetBody: String,
    translationSheetSource: String?,
    translationBusy: Boolean,
    translationSheetResult: String?,
    onUpdateColorFilter: (ReaderColorFilter) -> Unit,
    onJumpToPage: (Int) -> Unit,
    onToggleBookmark: () -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onNoteDraftChange: (String) -> Unit,
    onConfirmAddNote: (Int, Float, Float, String) -> Unit,
    onDismissFilterSheet: () -> Unit,
    onDismissNavSheet: () -> Unit,
    onDismissNoteSheet: () -> Unit,
    onDismissMarkdownSheet: () -> Unit,
    onDismissTranslationSheet: () -> Unit,
    onDismissMenuSheet: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onAddToLibrary: (() -> Unit)?,
    onEnterFullscreen: () -> Unit,
    onOpenOcrSettings: () -> Unit,
    onAskAi: (String) -> Unit,
    onNotify: (String) -> Unit,
) {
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
    if (showNavSheet && activeSession != null) {
        PdfNavigationSheet(
            activeSession = activeSession,
            outlineEntries = outlineEntries,
            bookmarks = bookmarks,
            annotationsCount = annotationsCount,
            currentPageIndex = currentPageIndex,
            colorFilter = colorFilter,
            onJumpToPage = onJumpToPage,
            onToggleBookmark = onToggleBookmark,
            onDeleteBookmark = onDeleteBookmark,
            onDismiss = onDismissNavSheet,
        )
    }
    pendingNotePage?.let { (pIdx, nx, ny) ->
        PdfNoteInputSheet(
            pageIndex = pIdx,
            noteDraft = noteDraft,
            onNoteDraftChange = onNoteDraftChange,
            onAddNote = { onConfirmAddNote(pIdx, nx, ny, noteDraft.trim()) },
            onDismiss = onDismissNoteSheet,
        )
    }
    markdownSheetTitle?.let { title ->
        PdfMarkdownResultSheet(
            title = title,
            body = markdownSheetBody,
            onCopy = { copyPdfTextToClipboard(context, markdownSheetBody, onNotify) },
            onAskAi = {
                onDismissMarkdownSheet()
                onAskAi(appStr(R.string.pdf_ask_ai_page_prompt, "Analyze the contents of this PDF page:\n%1\$s", markdownSheetBody))
            },
            onDismiss = onDismissMarkdownSheet,
        )
    }
    translationSheetSource?.let { srcText ->
        PdfTranslationSheet(
            sourceText = srcText,
            translationBusy = translationBusy,
            translationResult = translationSheetResult,
            onCopyTranslation = { copyPdfTextToClipboard(context, translationSheetResult.orEmpty(), onNotify) },
            onAskAi = {
                onDismissTranslationSheet()
                onAskAi(appStr(R.string.pdf_ask_ai_explain_prompt, "Explain this excerpt:\n%1\$s", srcText))
            },
            onDismiss = onDismissTranslationSheet,
        )
    }
    if (showPdfMenuSheet) {
        PdfFileMenuSheet(
            isInLibrary = isInLibrary,
            colorFilter = colorFilter,
            onAddToLibrary = onAddToLibrary,
            onNotifyAlreadyInLibrary = { onNotify(appStr(R.string.book_already_in_library, "Book is already in the library")) },
            onOpenFilterSheet = {
                onDismissMenuSheet()
                onOpenFilterSheet()
            },
            onEnterFullscreen = onEnterFullscreen,
            onPrint = { printPdfDocument(context, activeSession, source, onNotify) },
            onShare = { scope.launch { sharePdfDocument(context, activeSession, source, onNotify) } },
            onOpenOcrSettings = onOpenOcrSettings,
            onDismiss = onDismissMenuSheet,
        )
    }
}
