@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package app.mbrowser.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import app.mbrowser.R
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.appStr
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.PhotoEditHistory
import app.mbrowser.engine.PhotoEditState
import app.mbrowser.engine.PhotoEditorEngine
import app.mbrowser.engine.PhotoExportFormat
import app.mbrowser.engine.PhotoMarkupItem
import app.mbrowser.engine.PhotoMarkupTool
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Proxy
import java.util.UUID

private const val MAX_EDITOR_DECODE_EDGE = 2800
private const val MAX_EDITOR_PREVIEW_EDGE = 1800
private const val SHARE_JPEG_QUALITY = 92

@Composable
internal fun PhotoEditorScreen(
    source: LocalMediaSource,
    ocrManager: OcrEngineManager,
    ocrSettings: OcrSettings,
    ocrProxy: (String) -> Proxy?,
    visionFallback: XiaomiOcrEngine.EndpointConfig?,
    onSaveToGalleryAndDownloads: suspend (name: String, bytes: ByteArray, mime: String) -> Result<String>,
    onTranslateSnippet: suspend (String) -> Result<String>,
    onTranslateImage: suspend (Bitmap) -> Result<Bitmap>,
    translationUsesGoogle: Boolean,
    onAskAi: (String) -> Unit,
    onOpenOcrSettings: () -> Unit,
    onNotify: (String) -> Unit,
    onClose: () -> Unit,
    isIncognito: Boolean = false,
) {
    val c = MBrowserColors; val context = LocalContext.current; val scope = rememberCoroutineScope()
    var sourceBitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var previewBitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var uncroppedPreviewBitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var sourceSpaceMarkupBitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var confirmDiscard by remember(source) { mutableStateOf(false) }
    var decodeError by remember(source) { mutableStateOf<String?>(null) }
    var activeTab by remember(source) {
        mutableStateOf(if (source.openInEditMode) PhotoEditorTab.CROP else PhotoEditorTab.VIEW_OCR)
    }

    val history = remember(source) { PhotoEditHistory() }
    var editState by remember(source) { mutableStateOf(history.current) }
    var historyTick by remember(source) { mutableIntStateOf(0) }
    var compareOriginal by remember { mutableStateOf(false) }

    var zoom by remember(source) { mutableFloatStateOf(1f) }
    var pan by remember(source) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var liveTextActive by remember(source) { mutableStateOf(false) }
    var ocrBusy by remember(source) { mutableStateOf(false) }
    var ocrLines by remember(source) { mutableStateOf<List<OcrLine>>(emptyList()) }
    var ocrEngineTag by remember(source) { mutableStateOf<String?>(null) }
    var selStartWord by remember { mutableStateOf<Int?>(null) }
    var selEndWord by remember { mutableStateOf<Int?>(null) }
    var markdownSheetBody by remember { mutableStateOf<String?>(null) }
    var translationSheetSource by remember { mutableStateOf<String?>(null) }
    var translationSheetResult by remember { mutableStateOf<String?>(null) }
    var translationBusy by remember { mutableStateOf(false) }
    var translatedImage by remember(source) { mutableStateOf<Bitmap?>(null) }
    var showImageTranslation by remember(source) { mutableStateOf(false) }
    var imageTranslationJob by remember(source) { mutableStateOf<Job?>(null) }

    // Avoid eager recycle() while Compose may still be drawing the previous frame's ImageBitmap.

    var selectedAdjustParam by remember { mutableStateOf(AdjustParam.BRIGHTNESS) }
    var markupTool by remember { mutableStateOf(PhotoMarkupTool.BRUSH) }
    var markupColor by remember { mutableStateOf(INK_SWATCHES.first()) }
    var markupStrokeNorm by remember { mutableFloatStateOf(0.008f) }
    var pendingTextStickerPos by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var textStickerDraft by remember { mutableStateOf("") }

    var showSaveSheet by remember { mutableStateOf(false) }
    var exportFormat by remember { mutableStateOf(PhotoExportFormat.JPEG) }
    var exportQuality by remember { mutableIntStateOf(SHARE_JPEG_QUALITY) }
    var savingNow by remember { mutableStateOf(false) }

    LaunchedEffect(source) {
        decodeError = null
        withContext(Dispatchers.IO) {
            runCatching { PhotoEditorEngine.decodeSourceBitmap(context, source, maxEdgePx = MAX_EDITOR_DECODE_EDGE) }
        }.onSuccess { bmp ->
            sourceBitmap = bmp
            previewBitmap = bmp
            uncroppedPreviewBitmap = bmp
            sourceSpaceMarkupBitmap = bmp
        }.onFailure { err ->
            decodeError = err.message ?: appStr(R.string.pe_load_image_failed, "Failed to load image")
        }
    }

    val ocrSourceKey = remember(source) {
        source.uri?.toString()
            ?: source.bytes?.let { "${it.size}:${it.contentHashCode()}" }
            ?: source.title
    }
    LaunchedEffect(sourceBitmap, editState) {
        val base = sourceBitmap ?: return@LaunchedEffect
        imageTranslationJob?.cancel(); imageTranslationJob = null
        translatedImage = null; showImageTranslation = false
        val (rendered, uncropped, markupPreview) = renderEditorPreviewTriplet(base, editState, MAX_EDITOR_PREVIEW_EDGE)
        previewBitmap = rendered; uncroppedPreviewBitmap = uncropped; sourceSpaceMarkupBitmap = markupPreview
        ocrLines = emptyList(); selStartWord = null; selEndWord = null
        if (liveTextActive) {
            ocrBusy = true
            try {
                ocrManager.recognize(
                    cacheKey = "photo:$ocrSourceKey:${editState.hashCode()}", bitmap = rendered, settings = ocrSettings,
                    visionFallbackEndpoint = visionFallback, proxyForUrl = ocrProxy, incognito = isIncognito,
                ).onSuccess { res -> ocrLines = res.lines; ocrEngineTag = res.engine.label }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        onNotify(err.message ?: appStr(R.string.pdf_ocr_failed, "Text recognition failed"))
                    }
            } finally { ocrBusy = false }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            sourceBitmap = null; previewBitmap = null
            uncroppedPreviewBitmap = null; sourceSpaceMarkupBitmap = null; translatedImage = null
        }
    }

    fun applyEdit(transform: PhotoEditState.() -> PhotoEditState) {
        history.commit(editState.transform())
        editState = history.current
        historyTick++
    }

    fun runLiveTextOcr(markdownMode: Boolean = false) {
        val target = previewBitmap ?: return
        if (ocrBusy) return
        scope.launch {
            ocrBusy = true
            try {
                ocrManager.recognize(
                    cacheKey = "photo:$ocrSourceKey:${editState.hashCode()}",
                    bitmap = target, settings = ocrSettings,
                    forceEngine = if (markdownMode) OcrEngineKind.XIAOMI_OCR_0 else null,
                    markdownMode = markdownMode, visionFallbackEndpoint = visionFallback,
                    proxyForUrl = ocrProxy, incognito = isIncognito,
                ).onSuccess { res ->
                    if (markdownMode && !res.markdown.isNullOrBlank()) markdownSheetBody = res.markdown
                    else {
                        liveTextActive = true; ocrLines = res.lines; ocrEngineTag = res.engine.label
                        if (res.lines.isEmpty()) onNotify(appStr(R.string.pe_no_text_found, "No text found in image"))
                        else onNotify(appStr(R.string.pe_ocr_lines_count, "Lines found: %1\$d (%2\$s)", res.lines.size, res.engine.label))
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    onNotify(err.message ?: appStr(R.string.pe_ocr_error_title, "OCR error"))
                }
            } finally { ocrBusy = false }
        }
    }

    fun translateSelectionInline(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        translationSheetSource = clean
        translationSheetResult = null
        translationBusy = true
        scope.launch {
            try {
                onTranslateSnippet(clean)
                    .onSuccess { translationSheetResult = it }
                    .onFailure {
                        if (it is CancellationException) throw it
                        val reason = it.message ?: appStr(R.string.para_translate_failed, "Failed to translate")
                        translationSheetResult = appStr(R.string.err_prefixed, "Error: %1\$s", reason)
                    }
            } finally { translationBusy = false }
        }
    }

    val saveCopyLauncher = rememberLauncherForActivityResult(DynamicCreateDocumentContract()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            savingNow = true
            val res = runCatching {
                val bytes = encodeFinalPhotoBytes(
                    sourceBitmap = sourceBitmap,
                    translatedImage = translatedImage,
                    showImageTranslation = showImageTranslation,
                    editState = editState,
                    format = exportFormat,
                    quality = exportQuality,
                )
                withContext(Dispatchers.IO) { checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(bytes) } }
            }
            savingNow = false
            onNotify(
                if (res.isSuccess) appStr(R.string.doc_copy_saved, "Copy saved")
                else (res.exceptionOrNull()?.message ?: appStr(R.string.pe_save_error, "Save error")),
            )
            if (res.isSuccess) showSaveSheet = false
        }
    }

    val displayedBitmap = when {
        compareOriginal -> sourceBitmap
        activeTab == PhotoEditorTab.CROP -> uncroppedPreviewBitmap ?: previewBitmap
        activeTab == PhotoEditorTab.MARKUP -> sourceSpaceMarkupBitmap ?: sourceBitmap
        showImageTranslation && activeTab == PhotoEditorTab.VIEW_OCR -> translatedImage ?: previewBitmap
        else -> previewBitmap
    }
    val requestClose = { if (editState.isModified) confirmDiscard = true else onClose() }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextZoom = (zoom * zoomChange).coerceIn(1f, 6f)
        zoom = nextZoom
        pan = clampPhotoPan(pan + panChange, viewportSize, nextZoom)
    }

    Dialog(
        onDismissRequest = requestClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(modifier = Modifier.fillMaxSize().background(Color(0xFF0E1014)).statusBarsPadding().navigationBarsPadding()) {
            val hasChanges = remember(historyTick) { editState.isModified }
            PhotoEditorTopBar(
                title = source.title.ifBlank { stringResource(R.string.pe_photo_title) },
                resolutionLabel = displayedBitmap?.let { "${it.width} × ${it.height}" }
                    ?: stringResource(R.string.common_loading),
                ocrSuffix = ocrEngineTag?.takeIf { liveTextActive }?.let { " · $it" }.orEmpty(),
                activeTab = activeTab,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                hasChanges = hasChanges,
                compareOriginal = compareOriginal,
                hasApplyAction = source.onApplyEditedFile != null,
                onClose = requestClose,
                onUndo = {
                    editState = history.undo()
                    historyTick++
                },
                onRedo = {
                    editState = history.redo()
                    historyTick++
                },
                onToggleCompare = { compareOriginal = !compareOriginal },
                onShare = {
                    scope.launch {
                        val bytes = runCatching {
                            encodeFinalPhotoBytes(
                                sourceBitmap = sourceBitmap,
                                translatedImage = translatedImage,
                                showImageTranslation = showImageTranslation,
                                editState = editState,
                                format = PhotoExportFormat.JPEG,
                                quality = SHARE_JPEG_QUALITY,
                            )
                        }.getOrNull() ?: return@launch
                        shareEncodedPhoto(context, source.title, bytes)
                    }
                },
                onSaveOrApply = {
                    if (savingNow) return@PhotoEditorTopBar
                    val applyEdited = source.onApplyEditedFile
                    if (applyEdited != null) {
                        scope.launch {
                            savingNow = true
                            val bytes = runCatching {
                                encodeFinalPhotoBytes(
                                    sourceBitmap = sourceBitmap,
                                    translatedImage = translatedImage,
                                    showImageTranslation = showImageTranslation,
                                    editState = editState,
                                    format = PhotoExportFormat.JPEG,
                                    quality = SHARE_JPEG_QUALITY,
                                )
                            }.getOrNull()
                            if (bytes != null) {
                                val file = writeEditedMediaFile(context, source.title, bytes)
                                applyEdited.invoke(file)
                                savingNow = false
                                onClose()
                            } else {
                                savingNow = false
                                onNotify(appStr(R.string.pe_image_save_failed, "Failed to save image"))
                            }
                        }
                    } else {
                        showSaveSheet = true
                    }
                },
            )

            if (activeTab == PhotoEditorTab.VIEW_OCR && previewBitmap != null) {
                val label = stringResource(
                    when {
                        imageTranslationJob != null -> R.string.tr_stop_translation
                        showImageTranslation -> R.string.dock_original
                        translatedImage != null -> R.string.tr_sheet_title
                        translationUsesGoogle -> R.string.tr_translate_with_google
                        else -> R.string.pt_translate_image
                    },
                )
                MBrowserTextButton(label, onClick = {
                    if (imageTranslationJob != null) imageTranslationJob?.cancel()
                    else if (translatedImage != null) showImageTranslation = !showImageTranslation
                    else {
                        val input = previewBitmap?.copy(Bitmap.Config.ARGB_8888, false) ?: return@MBrowserTextButton
                        imageTranslationJob = scope.launch {
                            try {
                                onTranslateImage(input).onSuccess { result ->
                                    translatedImage = result
                                    showImageTranslation = true
                                    liveTextActive = false
                                }.onFailure {
                                    onNotify(it.message ?: appStr(R.string.pe_translate_image_failed, "Failed to translate image"))
                                }
                            } finally {
                                input.recycle()
                                imageTranslationJob = null
                            }
                        }
                    }
                })
                if (showImageTranslation && translationUsesGoogle) GoogleTranslationAttribution(Modifier.padding(8.dp))
            }

            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().onSizeChanged { viewportSize = it },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    decodeError != null -> StatusBox(
                        stringResource(R.string.pe_open_photo_failed),
                        decodeError.orEmpty(),
                        SemanticTone.ERROR,
                    )
                    displayedBitmap == null -> CircularProgressIndicator(color = c.accent)
                    else -> PhotoEditorViewportStage(
                        bmp = displayedBitmap,
                        contentDesc = source.title,
                        activeTab = activeTab,
                        transformState = transformState,
                        zoom = zoom,
                        pan = pan,
                        compareOriginal = compareOriginal,
                        liveTextActive = liveTextActive,
                        ocrBusy = ocrBusy,
                        ocrLines = ocrLines,
                        selStartWord = selStartWord,
                        selEndWord = selEndWord,
                        editState = editState,
                        markupTool = markupTool,
                        markupColor = markupColor,
                        markupStrokeNorm = markupStrokeNorm,
                        onResetZoom = {
                            zoom = 1f
                            pan = Offset.Zero
                        },
                        onZoomDoubleTap = { zoom = 2.4f },
                        onSelectionChange = { s, e ->
                            selStartWord = s
                            selEndWord = e
                        },
                        onApplyCrop = { nextCrop -> applyEdit { copy(cropRect = nextCrop) } },
                        onAddMarkup = { item -> applyEdit { copy(markups = markups + item) } },
                        onRequestTextSticker = { nx, ny ->
                            textStickerDraft = ""
                            pendingTextStickerPos = nx to ny
                        },
                        onToggleLiveText = {
                            if (liveTextActive) {
                                liveTextActive = false
                                selStartWord = null
                                selEndWord = null
                            } else if (ocrLines.isNotEmpty()) liveTextActive = true
                            else runLiveTextOcr(markdownMode = false)
                        },
                        onRunVlmOcr = { runLiveTextOcr(markdownMode = true) },
                        onCopySelection = { selText -> copyPhotoTextToClipboard(context, selText, onNotify) },
                        onSelectAllWords = { lastIdx ->
                            selStartWord = 0
                            selEndWord = lastIdx
                        },
                        onTranslateSelection = ::translateSelectionInline,
                        onAskAi = onAskAi,
                    )
                }
            }

            PhotoEditorBottomDeck(
                activeTab = activeTab,
                zoom = zoom,
                hasOcrLines = ocrLines.isNotEmpty(),
                editState = editState,
                bitmapAspectRatio = (uncroppedPreviewBitmap ?: previewBitmap)?.let {
                    it.width.toFloat() / it.height.coerceAtLeast(1)
                } ?: 1f,
                selectedAdjustParam = selectedAdjustParam,
                markupTool = markupTool,
                markupColor = markupColor,
                markupStrokeNorm = markupStrokeNorm,
                onSelectTab = { activeTab = it },
                onZoomChange = { next ->
                    val clamped = next.coerceIn(1f, 6f)
                    zoom = clamped
                    pan = clampPhotoPan(pan, viewportSize, clamped)
                },
                onCopyAllOcrText = { copyPhotoTextToClipboard(context, ocrLines.joinToString("\n") { it.text }, onNotify) },
                onOpenOcrSettings = onOpenOcrSettings,
                onApplyEdit = ::applyEdit,
                onUpdateLiveEditState = { editState = it },
                onCommitLiveEditState = {
                    history.commit(editState)
                    historyTick++
                },
                onSelectAdjustParam = { selectedAdjustParam = it },
                onSelectMarkupTool = { markupTool = it },
                onSelectMarkupColor = { markupColor = it },
                onSelectMarkupStroke = { markupStrokeNorm = it },
            )
        }
    }

    if (showSaveSheet) {
        PhotoEditorSaveSheet(
            exportFormat = exportFormat,
            exportQuality = exportQuality,
            isModified = editState.isModified,
            savingNow = savingNow,
            onSelectFormat = { exportFormat = it },
            onChangeQuality = { exportQuality = it },
            onResetAllEdits = {
                editState = history.reset()
                historyTick++
                showSaveSheet = false
            },
            onSaveCopy = {
                val base = source.title.substringBeforeLast('.').ifBlank { "photo" }
                saveCopyLauncher.launch("${base}_edited.${exportFormat.ext}" to exportFormat.mime)
            },
            onSaveToGallery = {
                if (savingNow) return@PhotoEditorSaveSheet
                scope.launch {
                    savingNow = true
                    val bytes = runCatching {
                        encodeFinalPhotoBytes(sourceBitmap, translatedImage, showImageTranslation, editState, exportFormat, exportQuality)
                    }.getOrNull()
                    if (bytes == null) {
                        savingNow = false
                        onNotify(appStr(R.string.pe_encode_error, "Image encoding error"))
                        return@launch
                    }
                    val base = source.title.substringBeforeLast('.').ifBlank { "photo" }
                    val filename = "${base}_${UUID.randomUUID().toString().take(8)}.${exportFormat.ext}"
                    onSaveToGalleryAndDownloads(filename, bytes, exportFormat.mime)
                        .onSuccess { onNotify(it) }
                        .onFailure { onNotify(it.message ?: appStr(R.string.pe_save_error, "Save error")) }
                    savingNow = false
                    showSaveSheet = false
                }
            },
            onDismiss = { if (!savingNow) showSaveSheet = false },
        )
    }
    pendingTextStickerPos?.let { (nx, ny) ->
        PhotoEditorTextStickerSheet(
            draft = textStickerDraft,
            onDraftChange = { textStickerDraft = it },
            onAdd = {
                applyEdit {
                    copy(markups = markups + PhotoMarkupItem.TextSticker(textStickerDraft.trim(), nx, ny, markupColor.toArgb()))
                }
                pendingTextStickerPos = null
            },
            onDismiss = { pendingTextStickerPos = null },
        )
    }
    markdownSheetBody?.let { md ->
        PhotoEditorMarkdownSheet(
            markdown = md,
            onCopy = { copyPhotoTextToClipboard(context, md, onNotify) },
            onAskAi = {
                markdownSheetBody = null
                onAskAi(appStr(R.string.pe_ask_ai_md_prompt, "Help me with this text from an image:\n%1\$s", md))
            },
            onDismiss = { markdownSheetBody = null },
        )
    }
    translationSheetSource?.let { srcText ->
        PhotoEditorTranslationSheet(
            sourceText = srcText,
            translationBusy = translationBusy,
            translationResult = translationSheetResult,
            onCopyTranslation = { copyPhotoTextToClipboard(context, translationSheetResult.orEmpty(), onNotify) },
            onAskAi = {
                translationSheetSource = null
                onAskAi(
                    appStr(
                        R.string.pe_ask_ai_translate_prompt,
                        "Translate and explain the text from the photo:\n%1\$s",
                        srcText,
                    ),
                )
            },
            onDismiss = { translationSheetSource = null },
        )
    }
    if (confirmDiscard) {
        AgentActionDialog(
            title = stringResource(R.string.doc_discard_title),
            detail = stringResource(R.string.doc_discard_sub),
            onDismiss = { confirmDiscard = false },
            onConfirm = onClose,
            confirmLabel = stringResource(R.string.common_close),
        )
    }
}
