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
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.graphics.RectF as AndroidRectF
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.CropAspectPreset
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.PhotoEditHistory
import app.mbrowser.engine.PhotoEditState
import app.mbrowser.engine.PhotoEditorEngine
import app.mbrowser.engine.PhotoExportFormat
import app.mbrowser.engine.PhotoFilterPreset
import app.mbrowser.engine.PhotoMarkupItem
import app.mbrowser.engine.PhotoMarkupTool
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Proxy
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class PhotoEditorTab(val label: String) {
    VIEW_OCR("Просмотр и текст"),
    CROP("Кадр"),
    ADJUST("Коррекция"),
    MARKUP("Разметка"),
}

private enum class AdjustParam(val label: String, val range: ClosedFloatingPointRange<Float>) {
    BRIGHTNESS("Яркость", -100f..100f),
    CONTRAST("Контраст", -100f..100f),
    SATURATION("Насыщенность", -100f..100f),
    WARMTH("Теплота", -100f..100f),
    SHARPNESS("Чёткость", 0f..100f),
    VIGNETTE("Виньетка", 0f..100f),
}

private val INK_SWATCHES = listOf(
    Color(0xFFE53935),
    Color(0xFFFFC107),
    Color(0xFF43A047),
    Color(0xFF1E88E5),
    Color(0xFFFFFFFF),
    Color(0xFF111111),
)

@Composable
internal fun PhotoEditorScreen(
    source: LocalMediaSource,
    ocrManager: OcrEngineManager,
    ocrSettings: OcrSettings,
    ocrProxy: Proxy,
    visionFallback: XiaomiOcrEngine.EndpointConfig?,
    onSaveToGalleryAndDownloads: suspend (name: String, bytes: ByteArray, mime: String) -> Result<String>,
    onTranslateSnippet: suspend (String) -> Result<String>,
    onTranslateImage: suspend (Bitmap) -> Result<Bitmap>,
    translationUsesGoogle: Boolean,
    onAskAi: (String) -> Unit,
    onOpenOcrSettings: () -> Unit,
    onNotify: (String) -> Unit,
    onClose: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var sourceBitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var previewBitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var decodeError by remember(source) { mutableStateOf<String?>(null) }
    var activeTab by remember(source) {
        mutableStateOf(if (source.openInEditMode) PhotoEditorTab.CROP else PhotoEditorTab.VIEW_OCR)
    }

    val history = remember(source) { PhotoEditHistory() }
    var editState by remember(source) { mutableStateOf(history.current) }
    var historyTick by remember(source) { mutableIntStateOf(0) }
    var compareOriginal by remember { mutableStateOf(false) }

    // Viewer zoom/pan & iOS Live Text OCR
    var zoom by remember(source) { mutableFloatStateOf(1f) }
    var pan by remember(source) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var liveTextActive by remember(source) { mutableStateOf(false) }
    var ocrBusy by remember { mutableStateOf(false) }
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

    DisposableEffect(translatedImage) {
        val image = translatedImage
        onDispose { image?.recycle() }
    }

    // Adjust & Markup tool controls
    var selectedAdjustParam by remember { mutableStateOf(AdjustParam.BRIGHTNESS) }
    var markupTool by remember { mutableStateOf(PhotoMarkupTool.BRUSH) }
    var markupColor by remember { mutableStateOf(INK_SWATCHES.first()) }
    var markupStrokeNorm by remember { mutableFloatStateOf(0.008f) }
    var pendingTextStickerPos by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var textStickerDraft by remember { mutableStateOf("") }

    // Save sheet
    var showSaveSheet by remember { mutableStateOf(false) }
    var exportFormat by remember { mutableStateOf(PhotoExportFormat.JPEG) }
    var exportQuality by remember { mutableIntStateOf(92) }
    var savingNow by remember { mutableStateOf(false) }

    LaunchedEffect(source) {
        decodeError = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching { PhotoEditorEngine.decodeSourceBitmap(context, source, maxEdgePx = 2800) }
        }
        loaded.onSuccess { bmp ->
            sourceBitmap = bmp
            previewBitmap = bmp
        }.onFailure { err ->
            decodeError = err.message ?: "Не удалось загрузить изображение"
        }
    }

    // Re-render live preview bitmap when editState or sourceBitmap changes
    LaunchedEffect(sourceBitmap, editState) {
        val base = sourceBitmap ?: return@LaunchedEffect
        imageTranslationJob?.cancel()
        imageTranslationJob = null
        translatedImage = null
        showImageTranslation = false
        val rendered = withContext(Dispatchers.Default) {
            if (!editState.isModified) base
            else PhotoEditorEngine.renderEditedBitmap(base, editState, maxOutputEdge = 1800)
        }
        val old = previewBitmap
        previewBitmap = rendered
        if (old != null && old !== base && old !== rendered) {
            old.recycle()
        }
        // Invalidate stale OCR boxes on geometry change
        ocrLines = emptyList()
        selStartWord = null
        selEndWord = null
        if (liveTextActive) {
            // Re-run OCR on updated preview automatically when toggle stays active
            ocrBusy = true
            val cacheKey = "photo:${source.title}:${editState.hashCode()}"
            ocrManager.recognize(
                cacheKey = cacheKey,
                bitmap = rendered,
                settings = ocrSettings,
                visionFallbackEndpoint = visionFallback,
                proxy = ocrProxy,
            ).onSuccess { res ->
                ocrLines = res.lines
                ocrEngineTag = res.engine.label
            }.onFailure { err ->
                onNotify(err.message ?: "Ошибка распознавания текста")
            }
            ocrBusy = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val base = sourceBitmap
            val prev = previewBitmap
            if (prev != null && prev !== base) prev.recycle()
            base?.recycle()
        }
    }

    fun applyEdit(transform: PhotoEditState.() -> PhotoEditState) {
        val next = editState.transform()
        history.commit(next)
        editState = history.current
        historyTick++
    }

    fun runLiveTextOcr(markdownMode: Boolean = false) {
        val target = previewBitmap ?: return
        if (ocrBusy) return
        scope.launch {
            ocrBusy = true
            val cacheKey = "photo:${source.title}:${editState.hashCode()}"
            ocrManager.recognize(
                cacheKey = cacheKey,
                bitmap = target,
                settings = ocrSettings,
                forceEngine = if (markdownMode) OcrEngineKind.XIAOMI_OCR_0 else null,
                markdownMode = markdownMode,
                visionFallbackEndpoint = visionFallback,
                proxy = ocrProxy,
            ).onSuccess { res ->
                if (markdownMode && !res.markdown.isNullOrBlank()) {
                    markdownSheetBody = res.markdown
                } else {
                    liveTextActive = true
                    ocrLines = res.lines
                    ocrEngineTag = res.engine.label
                    if (res.lines.isEmpty()) {
                        onNotify("Текст на изображении не найден")
                    } else {
                        onNotify("Найдено строк: ${res.lines.size} (${res.engine.label})")
                    }
                }
            }.onFailure { err ->
                onNotify(err.message ?: "Ошибка OCR")
            }
            ocrBusy = false
        }
    }

    fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Текст с фото", text))
        onNotify("Текст скопирован")
    }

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

    suspend fun renderFinalBytes(format: PhotoExportFormat, quality: Int): ByteArray = withContext(Dispatchers.Default) {
        val translated = translatedImage
        if (showImageTranslation && translated != null) {
            return@withContext PhotoEditorEngine.encodeBitmap(translated, format, quality)
        }
        val base = checkNotNull(sourceBitmap) { "Изображение не загружено" }
        val finalBmp = if (!editState.isModified) base else PhotoEditorEngine.renderEditedBitmap(base, editState, maxOutputEdge = 4096)
        try {
            PhotoEditorEngine.encodeBitmap(finalBmp, format, quality)
        } finally {
            if (finalBmp !== base) finalBmp.recycle()
        }
    }

    val saveCopyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(exportFormat.mime)
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            savingNow = true
            val res = runCatching {
                val bytes = renderFinalBytes(exportFormat, exportQuality)
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(bytes) }
                }
            }
            savingNow = false
            onNotify(if (res.isSuccess) "Копия сохранена" else (res.exceptionOrNull()?.message ?: "Ошибка сохранения"))
            if (res.isSuccess) showSaveSheet = false
        }
    }

    fun sharePhoto() {
        scope.launch {
            val baseName = source.title.substringBeforeLast('.').ifBlank { "photo" }
            val bytes = runCatching { renderFinalBytes(PhotoExportFormat.JPEG, 92) }.getOrNull() ?: return@launch
            val outFile = withContext(Dispatchers.IO) {
                File(context.cacheDir, "edited_media").apply { mkdirs() }.let { dir ->
                    File(dir, "${baseName}_share.jpg").apply { writeBytes(bytes) }
                }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, source.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    val displayedBitmap = when {
        compareOriginal -> sourceBitmap
        showImageTranslation && activeTab == PhotoEditorTab.VIEW_OCR -> translatedImage ?: previewBitmap
        else -> previewBitmap
    }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextZoom = (zoom * zoomChange).coerceIn(1f, 6f)
        zoom = nextZoom
        if (nextZoom <= 1.02f) {
            pan = Offset.Zero
        } else {
            val maxPanX = (viewportSize.width * (nextZoom - 1f)) * 0.5f
            val maxPanY = (viewportSize.height * (nextZoom - 1f)) * 0.5f
            pan = Offset(
                x = (pan.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                y = (pan.y + panChange.y).coerceIn(-maxPanY, maxPanY),
            )
        }
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0E1014))
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top App Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF171A21))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                MBrowserIconButton(MBrowserIcons.Back, "Закрыть", onClick = onClose, tint = Color.White)
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = source.title.ifBlank { "Фото" },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val info = displayedBitmap?.let { "${it.width} × ${it.height}" } ?: "Загрузка..."
                    val ocrSuffix = ocrEngineTag?.takeIf { liveTextActive }?.let { " · $it" }.orEmpty()
                    Text(
                        text = info + ocrSuffix,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.68f),
                        maxLines = 1,
                    )
                }

                val hasChanges = remember(historyTick) { editState.isModified }
                if (activeTab != PhotoEditorTab.VIEW_OCR) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Undo,
                        contentDescription = "Отменить",
                        onClick = {
                            editState = history.undo()
                            historyTick++
                        },
                        enabled = history.canUndo,
                        tint = Color.White,
                    )
                    MBrowserIconButton(
                        icon = MBrowserIcons.Redo,
                        contentDescription = "Повторить",
                        onClick = {
                            editState = history.redo()
                            historyTick++
                        },
                        enabled = history.canRedo,
                        tint = Color.White,
                    )
                }
                if (hasChanges) {
                    Text(
                        text = if (compareOriginal) "Оригинал" else "Сравнить",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (compareOriginal) c.accent else Color.White,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { compareOriginal = !compareOriginal }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
                MBrowserIconButton(MBrowserIcons.Share, "Поделиться", onClick = ::sharePhoto, tint = Color.White)
                MBrowserTextButton(
                    label = if (source.onApplyEditedFile != null) "Готово" else "Сохранить",
                    onClick = {
                        val applyEdited = source.onApplyEditedFile
                        if (applyEdited != null && activeTab != PhotoEditorTab.VIEW_OCR) {
                            scope.launch {
                                savingNow = true
                                val bytes = runCatching { renderFinalBytes(PhotoExportFormat.JPEG, 92) }.getOrNull()
                                if (bytes != null) {
                                    val dir = File(context.cacheDir, "edited_media").apply { mkdirs() }
                                    val base = source.title.substringBeforeLast('.').ifBlank { "photo" }
                                    val file = File(dir, "${base}_${System.currentTimeMillis()}.jpg").apply { writeBytes(bytes) }
                                    applyEdited.invoke(file)
                                    savingNow = false
                                    onClose()
                                } else {
                                    savingNow = false
                                    onNotify("Не удалось сохранить изображение")
                                }
                            }
                        } else {
                            showSaveSheet = true
                        }
                    },
                    tint = c.accent,
                )
            }

            if (activeTab == PhotoEditorTab.VIEW_OCR && previewBitmap != null) {
                val label = when {
                    imageTranslationJob != null -> "Остановить перевод"
                    showImageTranslation -> "Оригинал"
                    translatedImage != null -> "Перевод"
                    translationUsesGoogle -> "Перевести с помощью Google"
                    else -> "Перевести изображение"
                }
                MBrowserTextButton(label, onClick = {
                    if (imageTranslationJob != null) {
                        imageTranslationJob?.cancel()
                    } else if (translatedImage != null) {
                        showImageTranslation = !showImageTranslation
                    } else {
                        val input = previewBitmap?.copy(Bitmap.Config.ARGB_8888, false) ?: return@MBrowserTextButton
                        imageTranslationJob = scope.launch {
                            try {
                                onTranslateImage(input).onSuccess { result ->
                                    translatedImage = result
                                    showImageTranslation = true
                                    liveTextActive = false
                                }.onFailure { onNotify(it.message ?: "Не удалось перевести изображение") }
                            } finally {
                                input.recycle()
                                imageTranslationJob = null
                            }
                        }
                    }
                })
                if (showImageTranslation && translationUsesGoogle) GoogleTranslationAttribution(Modifier.padding(8.dp))
            }

            // Main Image / Live Text / Editor Canvas
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { viewportSize = it },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    decodeError != null -> StatusBox("Не удалось открыть фото", decodeError!!, SemanticTone.ERROR)
                    displayedBitmap == null -> CircularProgressIndicator(color = c.accent)
                    else -> {
                        val bmp = displayedBitmap
                        val imgRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
                        val zoomMod = if (activeTab == PhotoEditorTab.VIEW_OCR) {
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
                                                zoom = 2.4f
                                            }
                                        },
                                    )
                                }
                                .graphicsLayer {
                                    scaleX = zoom
                                    scaleY = zoom
                                    translationX = pan.x
                                    translationY = pan.y
                                }
                        } else Modifier

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(12.dp)
                                .then(zoomMod),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .aspectRatio(imgRatio.coerceIn(0.08f, 12f), matchHeightConstraintsFirst = imgRatio < 1f)
                                    .fillMaxSize(),
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = source.title,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.FillBounds,
                                )

                                // Interactive overlays by tab
                                when (activeTab) {
                                    PhotoEditorTab.VIEW_OCR -> {
                                        if (liveTextActive && ocrLines.isNotEmpty() && !compareOriginal) {
                                            InteractiveTextSelectionOverlay(
                                                lines = ocrLines,
                                                selectedStartIdx = selStartWord,
                                                selectedEndIdx = selEndWord,
                                                onSelectionChange = { s, e ->
                                                    selStartWord = s
                                                    selEndWord = e
                                                },
                                                showSubtleLiveTextOutlines = true,
                                                zoom = zoom,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        }
                                    }
                                    PhotoEditorTab.CROP -> {
                                        CropOverlayBox(
                                            crop = editState.cropRect,
                                            aspectRatio = editState.aspectPreset.ratio,
                                            onCropChange = { nextCrop ->
                                                applyEdit { copy(cropRect = nextCrop) }
                                            },
                                        )
                                    }
                                    PhotoEditorTab.MARKUP -> {
                                        MarkupDrawingOverlay(
                                            tool = markupTool,
                                            colorArgb = markupColor.toArgb(),
                                            strokeNorm = markupStrokeNorm,
                                            onAddMarkup = { item ->
                                                applyEdit { copy(markups = markups + item) }
                                            },
                                            onRequestTextSticker = { nx, ny ->
                                                textStickerDraft = ""
                                                pendingTextStickerPos = nx to ny
                                            },
                                        )
                                    }
                                    PhotoEditorTab.ADJUST -> {}
                                }
                            }
                        }

                        // iOS Live Text floating toggle pill in View mode
                        if (activeTab == PhotoEditorTab.VIEW_OCR) {
                            Row(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (liveTextActive) c.accent else Color(0xCC1E222B),
                                    shadowElevation = 4.dp,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .clickable {
                                                if (liveTextActive) {
                                                    liveTextActive = false
                                                    selStartWord = null
                                                    selEndWord = null
                                                } else if (ocrLines.isNotEmpty()) {
                                                    liveTextActive = true
                                                } else {
                                                    runLiveTextOcr(markdownMode = false)
                                                }
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (ocrBusy) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                                color = Color.White,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = MBrowserIcons.TextScan,
                                                contentDescription = "Текст на фото",
                                                tint = Color.White,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        Text(
                                            text = if (liveTextActive) "Текст вкл." else "Текст (OCR)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White,
                                        )
                                    }
                                }
                                Surface(
                                    shape = CircleShape,
                                    color = Color(0xCC1E222B),
                                    shadowElevation = 4.dp,
                                ) {
                                    Text(
                                        text = "VLM",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White,
                                        modifier = Modifier
                                            .clickable(enabled = !ocrBusy) { runLiveTextOcr(markdownMode = true) }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }

                        // Fixed-size unscaled OCR action bar docked away from selected text
                        val allOcrWords = remember(ocrLines) { ocrLines.flatMap { it.words } }
                        val sWord = selStartWord
                        val eWord = selEndWord
                        val showSelectionActions = activeTab == PhotoEditorTab.VIEW_OCR && liveTextActive && !compareOriginal
                        val hasSelectedWords = sWord != null && eWord != null && allOcrWords.isNotEmpty()
                        if (showSelectionActions && hasSelectedWords) {
                            val lo = minOf(sWord, eWord).coerceIn(0, allOcrWords.lastIndex)
                            val hi = maxOf(sWord, eWord).coerceIn(0, allOcrWords.lastIndex)
                            val selText = remember(ocrLines, lo, hi) {
                                extractTextForWordRange(ocrLines, lo..hi)
                            }
                            if (selText.isNotBlank()) {
                                val dockBottom = allOcrWords[lo].bounds.top < 0.24f && zoom <= 1.15f
                                OcrSelectionActionBar(
                                    selectedText = selText,
                                    canSelectAll = lo > 0 || hi < allOcrWords.lastIndex,
                                    onCopy = { copyToClipboard(selText) },
                                    onSelectAll = {
                                        selStartWord = 0
                                        selEndWord = allOcrWords.lastIndex
                                    },
                                    onTranslate = { translateSelectionInline(selText) },
                                    onAskAi = { onAskAi(selText) },
                                    onClear = {
                                        selStartWord = null
                                        selEndWord = null
                                    },
                                    modifier = Modifier
                                        .align(if (dockBottom) Alignment.BottomCenter else Alignment.TopCenter)
                                        .padding(
                                            top = if (dockBottom) 0.dp else 12.dp,
                                            bottom = if (dockBottom) 66.dp else 0.dp,
                                        ),
                                )
                            }
                        }
                    }
                }
            }

            // Tool-specific bottom control deck
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF171A21))
                    .padding(top = 6.dp, bottom = 6.dp),
            ) {
                when (activeTab) {
                    PhotoEditorTab.VIEW_OCR -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DarkToolChip("−", enabled = zoom > 1.05f) {
                                zoom = (zoom - 0.5f).coerceIn(1f, 6f)
                                if (zoom <= 1.02f) pan = Offset.Zero
                            }
                            DarkToolChip("${(zoom * 100).roundToInt()}%") {
                                zoom = 1f
                                pan = Offset.Zero
                            }
                            DarkToolChip("+", enabled = zoom < 5.9f) {
                                zoom = (zoom + 0.5f).coerceIn(1f, 6f)
                            }
                            if (ocrLines.isNotEmpty()) {
                                DarkToolChip("Копировать весь текст") {
                                    copyToClipboard(ocrLines.joinToString("\n") { it.text })
                                }
                            }
                            DarkToolChip("OCR движок") { onOpenOcrSettings() }
                        }
                    }
                    PhotoEditorTab.CROP -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                DarkToolChip("↺ 90°") {
                                    applyEdit { copy(rotationQuarterTurns = (rotationQuarterTurns + 1) % 4) }
                                }
                                DarkToolChip("Отр. H", active = editState.flipHorizontal) {
                                    applyEdit { copy(flipHorizontal = !flipHorizontal) }
                                }
                                DarkToolChip("Отр. V", active = editState.flipVertical) {
                                    applyEdit { copy(flipVertical = !flipVertical) }
                                }
                                CropAspectPreset.entries.forEach { preset ->
                                    DarkToolChip(preset.label, active = editState.aspectPreset == preset) {
                                        val ratio = preset.ratio
                                        val nextCrop = if (ratio == null) editState.cropRect else {
                                            if (ratio >= 1f) {
                                                val h = (1f / ratio).coerceIn(0.2f, 1f)
                                                val t = (1f - h) * 0.5f
                                                NormalizedRect(0f, t, 1f, t + h)
                                            } else {
                                                val w = ratio.coerceIn(0.2f, 1f)
                                                val l = (1f - w) * 0.5f
                                                NormalizedRect(l, 0f, l + w, 1f)
                                            }
                                        }
                                        applyEdit { copy(aspectPreset = preset, cropRect = nextCrop) }
                                    }
                                }
                                DarkToolChip("Сброс кадра") {
                                    applyEdit {
                                        copy(
                                            rotationQuarterTurns = 0,
                                            straightenDegrees = 0f,
                                            flipHorizontal = false,
                                            flipVertical = false,
                                            cropRect = NormalizedRect(0f, 0f, 1f, 1f),
                                            aspectPreset = CropAspectPreset.FREE,
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "Горизонт: ${editState.straightenDegrees.roundToInt()}°",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.8f),
                                    modifier = Modifier.width(86.dp),
                                )
                                Slider(
                                    value = editState.straightenDegrees,
                                    onValueChange = { deg -> editState = editState.copy(straightenDegrees = deg) },
                                    onValueChangeFinished = {
                                        history.commit(editState)
                                        historyTick++
                                    },
                                    valueRange = -45f..45f,
                                    colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    PhotoEditorTab.ADJUST -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PhotoFilterPreset.entries.forEach { preset ->
                                    DarkToolChip(preset.label, active = editState.filter == preset) {
                                        applyEdit { copy(filter = preset) }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                AdjustParam.entries.forEach { p ->
                                    DarkToolChip(p.label, active = selectedAdjustParam == p) {
                                        selectedAdjustParam = p
                                    }
                                }
                            }
                            val currentVal = when (selectedAdjustParam) {
                                AdjustParam.BRIGHTNESS -> editState.adjustments.brightness
                                AdjustParam.CONTRAST -> editState.adjustments.contrast
                                AdjustParam.SATURATION -> editState.adjustments.saturation
                                AdjustParam.WARMTH -> editState.adjustments.warmth
                                AdjustParam.SHARPNESS -> editState.adjustments.sharpness
                                AdjustParam.VIGNETTE -> editState.adjustments.vignette
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "${selectedAdjustParam.label}: ${currentVal.roundToInt()}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.width(120.dp),
                                )
                                Slider(
                                    value = currentVal,
                                    onValueChange = { v ->
                                        val nextAdj = when (selectedAdjustParam) {
                                            AdjustParam.BRIGHTNESS -> editState.adjustments.copy(brightness = v)
                                            AdjustParam.CONTRAST -> editState.adjustments.copy(contrast = v)
                                            AdjustParam.SATURATION -> editState.adjustments.copy(saturation = v)
                                            AdjustParam.WARMTH -> editState.adjustments.copy(warmth = v)
                                            AdjustParam.SHARPNESS -> editState.adjustments.copy(sharpness = v)
                                            AdjustParam.VIGNETTE -> editState.adjustments.copy(vignette = v)
                                        }
                                        editState = editState.copy(adjustments = nextAdj)
                                    },
                                    onValueChangeFinished = {
                                        history.commit(editState)
                                        historyTick++
                                    },
                                    valueRange = selectedAdjustParam.range,
                                    colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    PhotoEditorTab.MARKUP -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PhotoMarkupTool.entries.forEach { t ->
                                    DarkToolChip(t.label, active = markupTool == t) {
                                        markupTool = t
                                    }
                                }
                                if (editState.markups.isNotEmpty()) {
                                    DarkToolChip("Очистить разметку") {
                                        applyEdit { copy(markups = emptyList()) }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                INK_SWATCHES.forEach { sw ->
                                    val selected = markupColor == sw
                                    Box(
                                        modifier = Modifier
                                            .size(26.dp)
                                            .clip(CircleShape)
                                            .background(sw)
                                            .border(
                                                width = if (selected) 2.5.dp else 1.dp,
                                                color = if (selected) c.accent else Color.White.copy(alpha = 0.4f),
                                                shape = CircleShape,
                                            )
                                            .clickable { markupColor = sw },
                                    )
                                }
                                DarkToolChip("Тонк.", active = markupStrokeNorm < 0.006f) { markupStrokeNorm = 0.004f }
                                DarkToolChip("Средн.", active = markupStrokeNorm in 0.006f..0.011f) { markupStrokeNorm = 0.008f }
                                DarkToolChip("Толст.", active = markupStrokeNorm > 0.011f) { markupStrokeNorm = 0.016f }
                            }
                        }
                    }
                }

                // Bottom Mode Selector
                HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.14f), modifier = Modifier.padding(top = 6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    PhotoEditorTab.entries.forEach { tab ->
                        val active = activeTab == tab
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) c.accent.copy(alpha = 0.22f) else Color.Transparent)
                                .clickable { activeTab = tab }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (active) c.accent else Color.White.copy(alpha = 0.78f),
                            )
                        }
                    }
                }
            }
        }
    }

    // Save Options Bottom Sheet
    if (showSaveSheet) {
        MBrowserBottomSheet(
            title = "Сохранить изображение",
            onDismiss = { if (!savingNow) showSaveSheet = false },
        ) {
            MBrowserSelectField(
                label = "Формат файла",
                options = PhotoExportFormat.entries.map { it.label },
                selected = exportFormat.label,
                onSelect = { label ->
                    exportFormat = PhotoExportFormat.entries.first { it.label == label }
                },
            )
            if (exportFormat != PhotoExportFormat.PNG) {
                Text(
                    text = "Качество: $exportQuality%",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                Slider(
                    value = exportQuality.toFloat(),
                    onValueChange = { exportQuality = it.roundToInt().coerceIn(40, 100) },
                    valueRange = 40f..100f,
                )
            }
            if (editState.isModified) {
                MBrowserTextButton("Сбросить все правки", onClick = {
                    editState = history.reset()
                    historyTick++
                    showSaveSheet = false
                })
            }
            MBrowserActionsRow {
                MBrowserSecondaryButton("Сохранить копию", enabled = !savingNow, onClick = {
                    val base = source.title.substringBeforeLast('.').ifBlank { "photo" }
                    saveCopyLauncher.launch("${base}_edited.${exportFormat.ext}")
                })
                MBrowserPrimaryButton("В галерею и загрузки", icon = MBrowserIcons.Download, enabled = !savingNow, onClick = {
                    scope.launch {
                        savingNow = true
                        val bytes = runCatching { renderFinalBytes(exportFormat, exportQuality) }.getOrNull()
                        if (bytes == null) {
                            savingNow = false
                            onNotify("Ошибка кодирования изображения")
                            return@launch
                        }
                        val base = source.title.substringBeforeLast('.').ifBlank { "photo" }
                        val filename = "${base}_${System.currentTimeMillis() % 10000}.${exportFormat.ext}"
                        onSaveToGalleryAndDownloads(filename, bytes, exportFormat.mime)
                            .onSuccess { msg -> onNotify(msg) }
                            .onFailure { err -> onNotify(err.message ?: "Ошибка сохранения") }
                        savingNow = false
                        showSaveSheet = false
                    }
                })
            }
        }
    }

    // Text Sticker input sheet
    pendingTextStickerPos?.let { (nx, ny) ->
        MBrowserBottomSheet(
            title = "Добавить текст на фото",
            onDismiss = { pendingTextStickerPos = null },
        ) {
            MBrowserTextField(
                label = "Надпись",
                value = textStickerDraft,
                onValueChange = { textStickerDraft = it },
                placeholder = "Введите текст",
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton("Отмена", onClick = { pendingTextStickerPos = null })
                MBrowserPrimaryButton("Добавить", enabled = textStickerDraft.isNotBlank(), onClick = {
                    applyEdit {
                        copy(
                            markups = markups + PhotoMarkupItem.TextSticker(
                                text = textStickerDraft.trim(),
                                nx = nx,
                                ny = ny,
                                argb = markupColor.toArgb(),
                            )
                        )
                    }
                    pendingTextStickerPos = null
                })
            }
        }
    }

    // VLM Markdown result sheet
    markdownSheetBody?.let { md ->
        MBrowserBottomSheet(
            title = "Распознанный текст (Markdown)",
            onDismiss = { markdownSheetBody = null },
        ) {
            SelectionContainer {
                Text(md, style = MaterialTheme.typography.bodySmall, color = c.ink)
            }
            MBrowserActionsRow {
                MBrowserSecondaryButton("Копировать", icon = MBrowserIcons.Copy, onClick = { copyToClipboard(md) })
                MBrowserPrimaryButton("В чат ИИ", icon = MBrowserIcons.Agent, onClick = {
                    markdownSheetBody = null
                    onAskAi("Помоги с этим текстом с изображения:\n$md")
                })
            }
        }
    }

    // Inline Quick Translate Sheet
    translationSheetSource?.let { srcText ->
        MBrowserBottomSheet(
            title = "Перевод текста с фото",
            onDismiss = { translationSheetSource = null },
        ) {
            SubheadTitle("Оригинал")
            SelectionContainer {
                Text(srcText, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            SubheadTitle("Перевод")
            if (translationBusy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = c.accent)
                    Text("Переводим...", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                }
            } else {
                SelectionContainer {
                    Text(translationSheetResult.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = c.ink)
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
                    onAskAi("Переведи и объясни текст с фото:\n$srcText")
                })
            }
        }
    }
}

@Composable
private fun CropOverlayBox(
    crop: NormalizedRect,
    aspectRatio: Float?,
    onCropChange: (NormalizedRect) -> Unit,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var draftCrop by remember(crop) { mutableStateOf(crop) }
    var activeHandle by remember { mutableStateOf<Int?>(null) } // 0=TL,1=TR,2=BL,3=BR,4=MOVE

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(crop, aspectRatio) {
                detectDragGestures(
                    onDragStart = { pos ->
                        if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                        val nx = pos.x / boxSize.width.toFloat()
                        val ny = pos.y / boxSize.height.toFloat()
                        val tol = 0.08f
                        activeHandle = when {
                            hypot(nx - draftCrop.left, ny - draftCrop.top) < tol -> 0
                            hypot(nx - draftCrop.right, ny - draftCrop.top) < tol -> 1
                            hypot(nx - draftCrop.left, ny - draftCrop.bottom) < tol -> 2
                            hypot(nx - draftCrop.right, ny - draftCrop.bottom) < tol -> 3
                            draftCrop.contains(nx, ny, pad = 0f) -> 4
                            else -> null
                        }
                    },
                    onDragEnd = {
                        onCropChange(PhotoEditorEngine.clampCropRect(draftCrop))
                        activeHandle = null
                    },
                    onDragCancel = { activeHandle = null },
                    onDrag = { change, drag ->
                        val handle = activeHandle ?: return@detectDragGestures
                        if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                        change.consume()
                        val dx = drag.x / boxSize.width.toFloat()
                        val dy = drag.y / boxSize.height.toFloat()
                        val minS = 0.12f
                        var l = draftCrop.left
                        var t = draftCrop.top
                        var r = draftCrop.right
                        var b = draftCrop.bottom
                        when (handle) {
                            0 -> {
                                l = (l + dx).coerceIn(0f, r - minS)
                                t = (t + dy).coerceIn(0f, b - minS)
                            }
                            1 -> {
                                r = (r + dx).coerceIn(l + minS, 1f)
                                t = (t + dy).coerceIn(0f, b - minS)
                            }
                            2 -> {
                                l = (l + dx).coerceIn(0f, r - minS)
                                b = (b + dy).coerceIn(t + minS, 1f)
                            }
                            3 -> {
                                r = (r + dx).coerceIn(l + minS, 1f)
                                b = (b + dy).coerceIn(t + minS, 1f)
                            }
                            4 -> {
                                val w = r - l
                                val h = b - t
                                l = (l + dx).coerceIn(0f, 1f - w)
                                t = (t + dy).coerceIn(0f, 1f - h)
                                r = l + w
                                b = t + h
                            }
                        }
                        draftCrop = PhotoEditorEngine.clampCropRect(NormalizedRect(l, t, r, b), minS)
                    },
                )
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cl = draftCrop.left * w
            val ct = draftCrop.top * h
            val cr = draftCrop.right * w
            val cb = draftCrop.bottom * h
            val shade = Color.Black.copy(alpha = 0.56f)

            // Dim outside crop region
            drawRect(shade, Offset(0f, 0f), Size(w, ct))
            drawRect(shade, Offset(0f, cb), Size(w, h - cb))
            drawRect(shade, Offset(0f, ct), Size(cl, cb - ct))
            drawRect(shade, Offset(cr, ct), Size(w - cr, cb - ct))

            // Crop frame + rule of thirds grid
            drawRect(Color.White, Offset(cl, ct), Size(cr - cl, cb - ct), style = Stroke(width = 3f))
            val thirdW = (cr - cl) / 3f
            val thirdH = (cb - ct) / 3f
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl + thirdW, ct), Offset(cl + thirdW, cb), 1.5f)
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl + thirdW * 2f, ct), Offset(cl + thirdW * 2f, cb), 1.5f)
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl, ct + thirdH), Offset(cr, ct + thirdH), 1.5f)
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl, ct + thirdH * 2f), Offset(cr, ct + thirdH * 2f), 1.5f)

            // Corner handles
            listOf(Offset(cl, ct), Offset(cr, ct), Offset(cl, cb), Offset(cr, cb)).forEach { pt ->
                drawCircle(Color.White, radius = 11f, center = pt)
            }
        }
    }
}

@Composable
private fun MarkupDrawingOverlay(
    tool: PhotoMarkupTool,
    colorArgb: Int,
    strokeNorm: Float,
    onAddMarkup: (PhotoMarkupItem) -> Unit,
    onRequestTextSticker: (Float, Float) -> Unit,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var currentPoints by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
    var shapeStart by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var shapeEnd by remember { mutableStateOf<Pair<Float, Float>?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(tool, colorArgb, strokeNorm) {
                if (tool == PhotoMarkupTool.TEXT) {
                    detectTapGestures { pos ->
                        if (boxSize.width > 0 && boxSize.height > 0) {
                            onRequestTextSticker(
                                (pos.x / boxSize.width).coerceIn(0.05f, 0.9f),
                                (pos.y / boxSize.height).coerceIn(0.08f, 0.95f),
                            )
                        }
                    }
                } else {
                    detectDragGestures(
                        onDragStart = { pos ->
                            if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                            val nx = (pos.x / boxSize.width).coerceIn(0f, 1f)
                            val ny = (pos.y / boxSize.height).coerceIn(0f, 1f)
                            if (tool == PhotoMarkupTool.BRUSH || tool == PhotoMarkupTool.HIGHLIGHTER) {
                                currentPoints = listOf(nx to ny)
                            } else {
                                shapeStart = nx to ny
                                shapeEnd = nx to ny
                            }
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                            val nx = (change.position.x / boxSize.width).coerceIn(0f, 1f)
                            val ny = (change.position.y / boxSize.height).coerceIn(0f, 1f)
                            if (tool == PhotoMarkupTool.BRUSH || tool == PhotoMarkupTool.HIGHLIGHTER) {
                                currentPoints = currentPoints + (nx to ny)
                            } else {
                                shapeEnd = nx to ny
                            }
                        },
                        onDragEnd = {
                            when (tool) {
                                PhotoMarkupTool.BRUSH, PhotoMarkupTool.HIGHLIGHTER -> {
                                    if (currentPoints.size >= 2) {
                                        onAddMarkup(
                                            PhotoMarkupItem.Stroke(
                                                points = currentPoints,
                                                argb = colorArgb,
                                                strokeNorm = strokeNorm,
                                                highlighter = tool == PhotoMarkupTool.HIGHLIGHTER,
                                            )
                                        )
                                    }
                                }
                                PhotoMarkupTool.BLUR -> {
                                    val s = shapeStart
                                    val e = shapeEnd
                                    if (s != null && e != null) {
                                        val rect = NormalizedRect(
                                            min(s.first, e.first),
                                            min(s.second, e.second),
                                            max(s.first, e.first),
                                            max(s.second, e.second),
                                        ).clamped()
                                        if (rect.width > 0.015f && rect.height > 0.015f) {
                                            onAddMarkup(PhotoMarkupItem.PrivacyBlur(rect))
                                        }
                                    }
                                }
                                PhotoMarkupTool.ARROW, PhotoMarkupTool.RECT, PhotoMarkupTool.OVAL -> {
                                    val s = shapeStart
                                    val e = shapeEnd
                                    if (s != null && e != null) {
                                        onAddMarkup(PhotoMarkupItem.Shape(tool, s, e, colorArgb, strokeNorm))
                                    }
                                }
                                PhotoMarkupTool.TEXT -> {}
                            }
                            currentPoints = emptyList()
                            shapeStart = null
                            shapeEnd = null
                        },
                        onDragCancel = {
                            currentPoints = emptyList()
                            shapeStart = null
                            shapeEnd = null
                        },
                    )
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val col = Color(colorArgb)
            if (currentPoints.size >= 2) {
                val p = Path().apply {
                    moveTo(currentPoints.first().first * w, currentPoints.first().second * h)
                    currentPoints.drop(1).forEach { lineTo(it.first * w, it.second * h) }
                }
                val minStroke = if (tool == PhotoMarkupTool.HIGHLIGHTER) 16f else 5f
                drawPath(
                    p,
                    color = col.copy(alpha = if (tool == PhotoMarkupTool.HIGHLIGHTER) 0.45f else 1f),
                    style = Stroke(width = (strokeNorm * w).coerceAtLeast(minStroke), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            val s = shapeStart
            val e = shapeEnd
            if (s != null && e != null) {
                val sx = s.first * w
                val sy = s.second * h
                val ex = e.first * w
                val ey = e.second * h
                val l = min(sx, ex)
                val t = min(sy, ey)
                val rw = max(sx, ex) - l
                val rh = max(sy, ey) - t
                if (tool == PhotoMarkupTool.BLUR) {
                    drawRect(Color.White.copy(alpha = 0.35f), Offset(l, t), Size(rw, rh))
                    drawRect(Color.White, Offset(l, t), Size(rw, rh), style = Stroke(2.5f))
                } else if (tool == PhotoMarkupTool.ARROW) {
                    drawLine(col, Offset(sx, sy), Offset(ex, ey), strokeWidth = 5f, cap = StrokeCap.Round)
                } else if (tool == PhotoMarkupTool.RECT) {
                    drawRect(col, Offset(l, t), Size(rw, rh), style = Stroke(5f))
                } else if (tool == PhotoMarkupTool.OVAL) {
                    drawOval(col, Offset(l, t), Size(rw, rh), style = Stroke(5f))
                }
            }
        }
    }
}

@Composable
private fun DarkToolChip(
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) c.accent else Color(0xFF232732))
            .border(1.dp, if (active) c.accent else Color.White.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (!enabled) Color.White.copy(alpha = 0.35f) else Color.White,
        )
    }
}
