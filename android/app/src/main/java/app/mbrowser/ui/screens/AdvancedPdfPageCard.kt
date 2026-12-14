package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import app.mbrowser.R
import androidx.compose.ui.unit.dp
import app.mbrowser.engine.PdfAnnotation
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.PdfViewerSession
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import kotlin.math.max
import kotlin.math.min

internal enum class PdfAnnotationTool { NONE, HIGHLIGHT, PEN, NOTE }

internal data class PdfPageInteractionCallbacks(
    val onSelectionChange: (startWord: Int?, endWord: Int?) -> Unit,
    val onAddAnnotation: (PdfAnnotation) -> Unit,
    val onPendingTextNote: (nx: Float, ny: Float) -> Unit,
)

@Composable
internal fun PdfPageCard(
    activeSession: PdfViewerSession,
    pageIdx: Int,
    desiredPx: Int,
    zoom: Float,
    colorFilter: ReaderColorFilter,
    pageLayer: PdfPageTextLayer?,
    pageHits: List<NormalizedRect>,
    pageAnnotations: List<PdfAnnotation>,
    translatedPage: Pair<Int, Bitmap>?,
    showTranslatedPage: Boolean,
    ocrBusy: Boolean,
    activeTool: PdfAnnotationTool,
    isSelectionPage: Boolean,
    selStartWord: Int?,
    selEndWord: Int?,
    callbacks: PdfPageInteractionCallbacks,
) {
    val c = MBrowserColors
    val aspect = activeSession.pageAspectRatios.getOrElse(pageIdx) { 0.707f }
    var pageBitmap by remember(activeSession, pageIdx, desiredPx) {
        mutableStateOf(activeSession.getCachedPage(pageIdx, desiredPx))
    }
    LaunchedEffect(activeSession, pageIdx, desiredPx) {
        val bmp = runCatching { activeSession.renderPage(pageIdx, desiredPx) }.getOrNull()
        if (bmp != null) pageBitmap = bmp
    }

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
        val visibleBitmap = translatedPage?.takeIf { showTranslatedPage && it.first == pageIdx }?.second ?: pageBitmap
        if (visibleBitmap != null) {
            Image(
                bitmap = visibleBitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.pdf_page_n, pageIdx + 1),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                colorFilter = pageFilter,
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp, color = c.accent)
            }
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            pageAnnotations.forEach { ann ->
                when (ann) {
                    is PdfAnnotation.Highlight -> drawRect(
                        color = Color(0x66FFEB3B),
                        topLeft = Offset(ann.rect.left * w, ann.rect.top * h),
                        size = Size(ann.rect.width * w, ann.rect.height * h),
                    )
                    is PdfAnnotation.InkStroke -> if (ann.points.size >= 2) {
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
                    is PdfAnnotation.TextNote -> drawCircle(
                        color = Color(0xFFFFC107),
                        radius = 12f,
                        center = Offset(ann.nx * w, ann.ny * h),
                    )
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
                drawPath(p, color = Color(0xFFE53935), style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }

        if (activeTool == PdfAnnotationTool.NONE && pageLayer != null && pageLayer.hasText) {
            InteractiveTextSelectionOverlay(
                lines = pageLayer.lines,
                selectedStartIdx = if (isSelectionPage) selStartWord else null,
                selectedEndIdx = if (isSelectionPage) selEndWord else null,
                onSelectionChange = callbacks.onSelectionChange,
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
                                    callbacks.onPendingTextNote(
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
                                    if (activeTool == PdfAnnotationTool.PEN) inProgressInk = listOf(nx to ny)
                                    else if (activeTool == PdfAnnotationTool.HIGHLIGHT) {
                                        highlightStart = nx to ny
                                        highlightEnd = nx to ny
                                    }
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    if (boxSize.width <= 0 || boxSize.height <= 0) return@detectDragGestures
                                    val nx = (change.position.x / boxSize.width).coerceIn(0f, 1f)
                                    val ny = (change.position.y / boxSize.height).coerceIn(0f, 1f)
                                    if (activeTool == PdfAnnotationTool.PEN) inProgressInk = inProgressInk + (nx to ny)
                                    else if (activeTool == PdfAnnotationTool.HIGHLIGHT) highlightEnd = nx to ny
                                },
                                onDragEnd = {
                                    if (activeTool == PdfAnnotationTool.PEN && inProgressInk.size >= 2) {
                                        callbacks.onAddAnnotation(PdfAnnotation.InkStroke(pageIdx, inProgressInk))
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
                                                callbacks.onAddAnnotation(PdfAnnotation.Highlight(pageIdx, rect))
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
            if (ocrBusy) CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp, color = c.accent)
            Text(text = "${pageIdx + 1}", style = MaterialTheme.typography.labelSmall, color = c.ink)
        }
    }
}

@Composable
internal fun BoxScope.PdfFullscreenPill(
    colorFilter: ReaderColorFilter,
    onOpenFilterSheet: () -> Unit,
    onExitFullscreen: () -> Unit,
) {
    Surface(
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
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
                modifier = Modifier.clip(CircleShape).clickable(onClick = onOpenFilterSheet).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(MBrowserIcons.Filter, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text(
                    text = if (colorFilter == ReaderColorFilter.ORIGINAL) stringResource(R.string.pdf_filter) else colorFilter.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
            Row(
                modifier = Modifier.clip(CircleShape).clickable(onClick = onExitFullscreen).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(MBrowserIcons.FullscreenExit, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.pdf_exit_fullscreen), style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
        }
    }
}

@Composable
internal fun PdfToolChip(label: String, enabled: Boolean, onClick: () -> Unit) {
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
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = if (enabled) c.ink else c.inkSecondary, maxLines = 1)
    }
}
