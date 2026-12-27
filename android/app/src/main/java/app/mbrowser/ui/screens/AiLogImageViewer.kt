package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.mbrowser.R
import app.mbrowser.engine.appStr
import androidx.compose.ui.window.DialogProperties
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

private data class DecodedLogBitmap(
    val bitmap: Bitmap,
    val originalWidth: Int,
    val originalHeight: Int,
    val mimeType: String,
)

private const val EXTREME_ASPECT_THRESHOLD = 2.2f
private const val MAX_EXTREME_SHORT_SIDE = 1600
private const val EXTREME_SAMPLE_PIXELS = 4_000_000
private const val MAX_DECODED_PIXELS = 8_000_000
private const val DEFAULT_LOG_SHORT_SIDE = 1024

private suspend fun decodeLogBitmap(
    dataUrl: String,
    maxShortSide: Int = DEFAULT_LOG_SHORT_SIDE,
): DecodedLogBitmap? = withContext(Dispatchers.Default) {
    runCatching {
        val trimmed = dataUrl.trim()
        val header = trimmed.substringBefore("base64,", "")
        val b64 = if (trimmed.contains("base64,")) trimmed.substringAfter("base64,") else trimmed
        if (b64.isBlank()) return@runCatching null
        val bytes = Base64.decode(b64.trim(), Base64.DEFAULT)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val w = options.outWidth
        val h = options.outHeight
        if (w <= 0 || h <= 0) return@runCatching null
        val mime = header.removePrefix("data:").substringBefore(';').trim()
            .takeIf { it.startsWith("image/") } ?: options.outMimeType ?: "image/png"
        val longSide = maxOf(w, h)
        val shortSide = minOf(w, h).coerceAtLeast(1)
        val sample = computeLogBitmapSample(w, h, longSide, shortSide, maxShortSide)
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@runCatching null
        DecodedLogBitmap(bmp, w, h, mime)
    }.getOrNull()
}

private fun computeLogBitmapSample(
    width: Int,
    height: Int,
    longSide: Int,
    shortSide: Int,
    maxShortSide: Int,
): Int {
    val aspect = longSide.toFloat() / shortSide.toFloat()
    var sample = 1
    if (aspect > EXTREME_ASPECT_THRESHOLD) {
        val targetShort = maxShortSide.coerceAtMost(MAX_EXTREME_SHORT_SIDE)
        while (shortSide / sample > targetShort && (width / sample) * (height / sample) > EXTREME_SAMPLE_PIXELS) {
            sample *= 2
        }
        while ((width / sample) * (height / sample) > MAX_DECODED_PIXELS) {
            sample *= 2
        }
    } else {
        while (longSide / sample > maxShortSide) {
            sample *= 2
        }
    }
    return sample
}

@Composable
internal fun LogImagePreviewItem(
    imgRef: PromptImageRefDto,
    onInspect: () -> Unit,
    onDownload: () -> Unit,
) {
    val c = MBrowserColors
    val ruLocale = LocalLocale.current.platformLocale
    val state by produceState<Result<DecodedLogBitmap>?>(null, imgRef.dataUrl) {
        value = null
        val decoded = decodeLogBitmap(imgRef.dataUrl, maxShortSide = 1024)
        value = if (decoded != null) Result.success(decoded) else Result.failure(IllegalStateException("decode failed"))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.surfaceQuiet)
            .border(1.dp, c.divider, RoundedCornerShape(12.dp))
            .clickable(onClick = onInspect)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val info = state?.getOrNull()
            val kbFmt = stringResource(R.string.ag_size_kb)
            val meta = if (info != null) {
                val fmt = info.mimeType.substringAfter('/').uppercase(Locale.US)
                "${info.originalWidth}×${info.originalHeight} · $fmt · " +
                    String.format(ruLocale, kbFmt, imgRef.compressedKb)
            } else {
                String.format(ruLocale, kbFmt, imgRef.compressedKb)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = imgRef.label.ifBlank { stringResource(R.string.common_image) },
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.inkSecondary,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Download,
                contentDescription = stringResource(R.string.ai_download_image),
                onClick = onDownload,
            )
        }
        when {
            state == null -> {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
            }
            state?.isSuccess == true -> {
                val decoded = state!!.getOrThrow()
                Image(
                    bitmap = decoded.bitmap.asImageBitmap(),
                    contentDescription = imgRef.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp, max = 220.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            }
            else -> {
                Text(
                    text = stringResource(
                        if (imgRef.dataUrl.isBlank()) R.string.ai_img_pruned_hint else R.string.ai_img_preview_unavail,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }
    }
}

@Composable
internal fun AiLogImageFullscreenViewer(
    images: List<PromptImageRefDto>,
    currentIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onDownload: (PromptImageRefDto) -> Unit,
    onShare: (PromptImageRefDto) -> Unit,
    onDecodeBytes: (PromptImageRefDto) -> Pair<ByteArray, String>?,
    onEditAndOcr: (PromptImageRefDto) -> Unit,
    onDismiss: () -> Unit,
) {
    if (images.isEmpty()) return
    val safeIndex = currentIndex.coerceIn(0, images.lastIndex)
    val c = MBrowserColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val imgRef = images[safeIndex]
    val decodedState by produceState<Result<DecodedLogBitmap>?>(null, imgRef.dataUrl) {
        value = null
        val decoded = decodeLogBitmap(imgRef.dataUrl, maxShortSide = 2048)
        value = if (decoded != null) Result.success(decoded) else Result.failure(IllegalStateException("decode failed"))
    }

    var scale by remember(safeIndex) { mutableFloatStateOf(1f) }
    var panOffset by remember(safeIndex) { mutableStateOf(Offset.Zero) }
    var saveStatus by remember(safeIndex) { mutableStateOf<String?>(null) }

    val decodedInfo = decodedState?.getOrNull()
    val mimeGuess = decodedInfo?.mimeType ?: "image/png"
    val extGuess = when {
        mimeGuess.contains("jpeg", true) || mimeGuess.contains("jpg", true) -> "jpg"
        mimeGuess.contains("webp", true) -> "webp"
        else -> "png"
    }
    val saveAsLauncher = rememberLauncherForActivityResult(DynamicCreateDocumentContract()) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    val pair = onDecodeBytes(imgRef) ?: return@withContext false
                    runCatching {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(pair.first) }
                    }.isSuccess
                }
                saveStatus = if (ok) {
                    appStr(R.string.ai_file_saved, "File saved")
                } else {
                    appStr(R.string.ai_file_save_err, "Error saving file")
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(c.canvas)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            MBrowserCompactTopBar(
                title = imgRef.label.ifBlank { stringResource(R.string.common_image) },
                onBack = onDismiss,
                trailing = {
                    if (images.size > 1) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Back,
                            contentDescription = stringResource(R.string.ai_prev_image),
                            enabled = safeIndex > 0,
                            onClick = { onSelectIndex(safeIndex - 1) },
                        )
                        Text(
                            text = "${safeIndex + 1}/${images.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = c.inkSecondary,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        MBrowserIconButton(
                            icon = MBrowserIcons.Next,
                            contentDescription = stringResource(R.string.ai_next_image),
                            enabled = safeIndex + 1 < images.size,
                            onClick = { onSelectIndex(safeIndex + 1) },
                        )
                    }
                },
            )
            if (decodedInfo != null) {
                val fmt = decodedInfo.mimeType.substringAfter('/').uppercase(Locale.US)
                val locale = LocalLocale.current.platformLocale
                Text(
                    text = "${decodedInfo.originalWidth}×${decodedInfo.originalHeight} · $fmt · " +
                        String.format(locale, stringResource(R.string.ag_size_kb), imgRef.compressedKb),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.inkSecondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(c.surfaceQuiet)
                    .pointerInput(currentIndex) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.1f) {
                                    scale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    scale = 2.4f
                                }
                            },
                        )
                    }
                    .pointerInput(safeIndex) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 6f)
                            val maxPanX = size.width * (nextScale - 1f) * 0.5f
                            val maxPanY = size.height * (nextScale - 1f) * 0.5f
                            scale = nextScale
                            panOffset = if (nextScale <= 1.01f) Offset.Zero else Offset(
                                (panOffset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                                (panOffset.y + pan.y).coerceIn(-maxPanY, maxPanY),
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    decodedState == null -> {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                            color = c.accent,
                        )
                    }
                    decodedInfo != null -> {
                        val isTall = decodedInfo.originalHeight > decodedInfo.originalWidth * 2
                        val modifierZoom = Modifier.graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = panOffset.x
                            translationY = panOffset.y
                        }
                        if (isTall && scale <= 1.05f) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Image(
                                    bitmap = decodedInfo.bitmap.asImageBitmap(),
                                    contentDescription = imgRef.label,
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        } else {
                            Image(
                                bitmap = decodedInfo.bitmap.asImageBitmap(),
                                contentDescription = imgRef.label,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(12.dp)
                                    .then(modifierZoom),
                            )
                        }
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.ai_decode_img_err),
                            style = MaterialTheme.typography.bodyMedium,
                            color = c.error,
                        )
                    }
                }
                if (scale > 1.05f) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(c.surface.copy(alpha = 0.92f))
                            .border(1.dp, c.divider, RoundedCornerShape(16.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MBrowserTextButton(
                            label = "${(scale * 100).toInt()}%",
                            onClick = {
                                scale = 1f
                                panOffset = Offset.Zero
                            },
                        )
                    }
                }
            }
            saveStatus?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.accent,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_download),
                    icon = MBrowserIcons.Download,
                    onClick = { onDownload(imgRef) },
                )
                MBrowserSecondaryButton(
                    label = stringResource(R.string.ag_editor_ocr_btn),
                    icon = MBrowserIcons.TextScan,
                    onClick = { onEditAndOcr(imgRef) },
                )
                MBrowserSecondaryButton(
                    label = stringResource(R.string.ai_save_as),
                    onClick = {
                        val clean = imgRef.label.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(32).ifBlank { "ai_image" }
                        saveAsLauncher.launch("$clean.$extGuess" to mimeGuess)
                    },
                )
                MBrowserTextButton(label = stringResource(R.string.common_share), onClick = { onShare(imgRef) })
                MBrowserTextButton(label = stringResource(R.string.common_close), onClick = onDismiss)
            }
        }
    }
}
