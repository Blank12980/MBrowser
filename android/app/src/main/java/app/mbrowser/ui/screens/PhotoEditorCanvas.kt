package app.mbrowser.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.TransformableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.activity.result.contract.ActivityResultContract
import android.app.Activity
import android.net.Uri
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.mbrowser.R
import app.mbrowser.engine.PhotoEditState
import app.mbrowser.engine.PhotoEditorEngine
import app.mbrowser.engine.PhotoExportFormat
import app.mbrowser.engine.PhotoMarkupItem
import app.mbrowser.engine.PhotoMarkupTool
import app.mbrowser.engine.appStr
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_EDITOR_EXPORT_EDGE = 4096
private const val FULL_TURN_QUARTERS = 4

internal class DynamicCreateDocumentContract : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.second
            putExtra(Intent.EXTRA_TITLE, input.first)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

internal fun copyPhotoTextToClipboard(context: Context, text: String, onNotify: (String) -> Unit) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(appStr(R.string.pe_photo_text_clip, "Photo text"), text))
    onNotify(appStr(R.string.pdf_text_copied, "Text copied"))
}

internal suspend fun encodeFinalPhotoBytes(
    sourceBitmap: Bitmap?,
    translatedImage: Bitmap?,
    showImageTranslation: Boolean,
    editState: PhotoEditState,
    format: PhotoExportFormat,
    quality: Int,
): ByteArray = withContext(Dispatchers.Default) {
    if (showImageTranslation && translatedImage != null) {
        return@withContext PhotoEditorEngine.encodeBitmap(translatedImage, format, quality)
    }
    val base = checkNotNull(sourceBitmap) { appStr(R.string.pe_image_not_loaded, "Image not loaded") }
    val finalBmp = if (!editState.isModified) base else {
        PhotoEditorEngine.renderEditedBitmap(base, editState, maxOutputEdge = MAX_EDITOR_EXPORT_EDGE)
    }
    try {
        PhotoEditorEngine.encodeBitmap(finalBmp, format, quality)
    } finally {
        if (finalBmp !== base) finalBmp.recycle()
    }
}

internal suspend fun writeEditedMediaFile(context: Context, title: String, bytes: ByteArray): File =
    withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "edited_media")
        val baseRaw = title.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.')
        val base = sanitizeShareFileName(baseRaw, "photo")
        safeChildFile(dir, "${base}_${System.currentTimeMillis()}.jpg", "photo.jpg").apply { writeBytes(bytes) }
    }

internal suspend fun shareEncodedPhoto(context: Context, title: String, bytes: ByteArray) {
    val baseRaw = title.replace('\\', '/').substringAfterLast('/').substringBeforeLast('.')
    val baseName = sanitizeShareFileName(baseRaw, "photo")
    val outFile = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "shared")
            safeChildFile(dir, "${baseName}_share.jpg", "photo_share.jpg").apply { writeBytes(bytes) }
        }.getOrNull()
    } ?: return
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, outFile.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
internal fun BoxScope.PhotoEditorViewportStage(
    bmp: Bitmap,
    contentDesc: String,
    activeTab: PhotoEditorTab,
    transformState: TransformableState,
    zoom: Float,
    pan: Offset,
    compareOriginal: Boolean,
    liveTextActive: Boolean,
    ocrBusy: Boolean,
    ocrLines: List<OcrLine>,
    selStartWord: Int?,
    selEndWord: Int?,
    editState: PhotoEditState,
    markupTool: PhotoMarkupTool,
    markupColor: Color,
    markupStrokeNorm: Float,
    onResetZoom: () -> Unit,
    onZoomDoubleTap: () -> Unit,
    onSelectionChange: (Int?, Int?) -> Unit,
    onApplyCrop: (app.mbrowser.engine.ocr.NormalizedRect) -> Unit,
    onAddMarkup: (PhotoMarkupItem) -> Unit,
    onRequestTextSticker: (Float, Float) -> Unit,
    onToggleLiveText: () -> Unit,
    onRunVlmOcr: () -> Unit,
    onCopySelection: (String) -> Unit,
    onSelectAllWords: (Int) -> Unit,
    onTranslateSelection: (String) -> Unit,
    onAskAi: (String) -> Unit,
) {
    val c = MBrowserColors
    val imgRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
    val latestZoom by rememberUpdatedState(zoom)
    val latestResetZoom by rememberUpdatedState(onResetZoom)
    val latestZoomDoubleTap by rememberUpdatedState(onZoomDoubleTap)
    val zoomMod = if (activeTab == PhotoEditorTab.VIEW_OCR) {
        Modifier
            .transformable(state = transformState, canPan = { latestZoom > 1.02f }, lockRotationOnZoomPan = true)
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { if (latestZoom > 1.15f) latestResetZoom() else latestZoomDoubleTap() },
                )
            }
            .graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            }
    } else Modifier

    Box(modifier = Modifier.fillMaxSize().padding(12.dp).then(zoomMod), contentAlignment = Alignment.Center) {
        Box(modifier = Modifier.aspectRatio(imgRatio.coerceIn(0.08f, 12f), matchHeightConstraintsFirst = imgRatio < 1f).fillMaxSize()) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = contentDesc,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
            )
            when (activeTab) {
                PhotoEditorTab.VIEW_OCR -> if (liveTextActive && ocrLines.isNotEmpty() && !compareOriginal) {
                    InteractiveTextSelectionOverlay(
                        lines = ocrLines,
                        selectedStartIdx = selStartWord,
                        selectedEndIdx = selEndWord,
                        onSelectionChange = onSelectionChange,
                        showSubtleLiveTextOutlines = true,
                        zoom = zoom,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                PhotoEditorTab.CROP -> CropOverlayBox(
                    crop = editState.cropRect,
                    aspectRatio = editState.aspectPreset.ratio,
                    bitmapAspectRatio = imgRatio,
                    onCropChange = onApplyCrop,
                )
                PhotoEditorTab.MARKUP -> MarkupDrawingOverlay(
                    tool = markupTool,
                    colorArgb = markupColor.toArgb(),
                    strokeNorm = markupStrokeNorm,
                    onAddMarkup = onAddMarkup,
                    onRequestTextSticker = onRequestTextSticker,
                )
                PhotoEditorTab.ADJUST -> {}
            }
        }
    }

    if (activeTab == PhotoEditorTab.VIEW_OCR) {
        Row(
            modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = CircleShape, color = if (liveTextActive) c.accent else Color(0xCC1E222B), shadowElevation = 4.dp) {
                Row(
                    modifier = Modifier.clickable(onClick = onToggleLiveText).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (ocrBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Icon(
                            imageVector = MBrowserIcons.TextScan,
                            contentDescription = stringResource(R.string.pe_text_on_photo),
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = stringResource(if (liveTextActive) R.string.pe_text_on else R.string.pe_text_ocr_btn),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
            }
            Surface(shape = CircleShape, color = Color(0xCC1E222B), shadowElevation = 4.dp) {
                Text(
                    text = "VLM",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.clickable(enabled = !ocrBusy, onClick = onRunVlmOcr).padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }

    val allOcrWords = remember(ocrLines) { ocrLines.flatMap { it.words } }
    val showSelActions = activeTab == PhotoEditorTab.VIEW_OCR && liveTextActive && !compareOriginal
    val hasSelectedBounds = selStartWord != null && selEndWord != null
    if (showSelActions && hasSelectedBounds && allOcrWords.isNotEmpty()) {
        val lo = minOf(requireNotNull(selStartWord), requireNotNull(selEndWord)).coerceIn(0, allOcrWords.lastIndex)
        val hi = maxOf(requireNotNull(selStartWord), requireNotNull(selEndWord)).coerceIn(0, allOcrWords.lastIndex)
        val selText = remember(ocrLines, lo, hi) { extractTextForWordRange(ocrLines, lo..hi) }
        if (selText.isNotBlank()) {
            val dockBottom = allOcrWords[lo].bounds.top < 0.24f && zoom <= 1.15f
            OcrSelectionActionBar(
                selectedText = selText,
                canSelectAll = lo > 0 || hi < allOcrWords.lastIndex,
                onCopy = { onCopySelection(selText) },
                onSelectAll = { onSelectAllWords(allOcrWords.lastIndex) },
                onTranslate = { onTranslateSelection(selText) },
                onAskAi = { onAskAi(selText) },
                onClear = { onSelectionChange(null, null) },
                modifier = Modifier
                    .align(if (dockBottom) Alignment.BottomCenter else Alignment.TopCenter)
                    .padding(top = if (dockBottom) 0.dp else 12.dp, bottom = if (dockBottom) 66.dp else 0.dp),
            )
        }
    }
}

internal suspend fun renderEditorPreviewTriplet(
    base: Bitmap,
    editState: PhotoEditState,
    maxEdgePx: Int,
): Triple<Bitmap, Bitmap, Bitmap> = withContext(Dispatchers.Default) {
    val fullCrop = app.mbrowser.engine.ocr.NormalizedRect(0f, 0f, 1f, 1f)
    val rendered = if (!editState.isModified) base
    else PhotoEditorEngine.renderEditedBitmap(base, editState, maxOutputEdge = maxEdgePx)
    val uncropped = if (editState.cropRect == fullCrop) rendered
    else PhotoEditorEngine.renderEditedBitmap(base, editState.copy(cropRect = fullCrop), maxOutputEdge = maxEdgePx)
    val identityTransform = editState.rotationQuarterTurns % FULL_TURN_QUARTERS == 0 &&
        editState.straightenDegrees == 0f &&
        !editState.flipHorizontal &&
        !editState.flipVertical &&
        editState.cropRect == fullCrop
    val markup = if (identityTransform) rendered
    else PhotoEditorEngine.renderEditedBitmap(
        base,
        editState.copy(
            rotationQuarterTurns = 0,
            straightenDegrees = 0f,
            flipHorizontal = false,
            flipVertical = false,
            cropRect = fullCrop,
        ),
        maxOutputEdge = maxEdgePx,
    )
    Triple(rendered, uncropped, markup)
}

private const val MIN_PAN_ZOOM_EPSILON = 1.02f

internal fun clampPhotoPan(pan: Offset, viewportSize: androidx.compose.ui.unit.IntSize, zoom: Float): Offset {
    if (zoom <= MIN_PAN_ZOOM_EPSILON) return Offset.Zero
    val maxX = viewportSize.width * (zoom - 1f) * 0.5f
    val maxY = viewportSize.height * (zoom - 1f) * 0.5f
    return Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY))
}
