package app.mbrowser.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.OcrWord
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Shared Chrome / iOS Live Text selection overlay rendered directly over PDF pages and photos.
 * Expects word bounds normalized to 0f..1f of the box size.
 * The contextual action menu ([OcrSelectionActionBar]) is rendered outside the zoomed canvas
 * so it keeps a constant readable size and never covers the text under the user's fingers.
 */
@Composable
internal fun InteractiveTextSelectionOverlay(
    lines: List<OcrLine>,
    selectedStartIdx: Int?,
    selectedEndIdx: Int?,
    onSelectionChange: (startIdx: Int?, endIdx: Int?) -> Unit,
    searchHighlightRects: List<NormalizedRect> = emptyList(),
    showSubtleLiveTextOutlines: Boolean = true,
    zoom: Float = 1f,
    onCopy: (String) -> Unit = {},
    onTranslate: (String) -> Unit = {},
    onAskAi: (String) -> Unit = {},
    onSearch: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val density = LocalDensity.current
    val words = remember(lines) { lines.flatMap { it.words } }
    var overlaySize by remember { mutableStateOf(IntSize.Zero) }

    val selRange = remember(selectedStartIdx, selectedEndIdx, words.size) {
        if (selectedStartIdx != null && selectedEndIdx != null && words.isNotEmpty()) {
            val lo = min(selectedStartIdx, selectedEndIdx).coerceIn(0, words.lastIndex)
            val hi = max(selectedStartIdx, selectedEndIdx).coerceIn(0, words.lastIndex)
            lo..hi
        } else {
            null
        }
    }

    val latestRange by rememberUpdatedState(selRange)
    val latestOnSelectionChange by rememberUpdatedState(onSelectionChange)
    val latestZoom by rememberUpdatedState(zoom.coerceAtLeast(1f))

    Box(
        modifier = modifier
            .onSizeChanged { overlaySize = it }
            .pointerInput(words) {
                detectTapGestures(
                    onTap = { tap ->
                        if (overlaySize.width <= 0 || overlaySize.height <= 0 || words.isEmpty()) return@detectTapGestures
                        val nx = tap.x / overlaySize.width.toFloat()
                        val ny = tap.y / overlaySize.height.toFloat()
                        val hit = findWordIndexAt(words, nx, ny)
                        val cur = latestRange
                        if (hit != null) {
                            if (cur != null && cur.first == hit && cur.last == hit) {
                                latestOnSelectionChange(null, null)
                            } else {
                                latestOnSelectionChange(hit, hit)
                            }
                        } else if (cur != null) {
                            latestOnSelectionChange(null, null)
                        }
                    },
                    onLongPress = { press ->
                        if (overlaySize.width <= 0 || overlaySize.height <= 0 || words.isEmpty()) return@detectTapGestures
                        val nx = press.x / overlaySize.width.toFloat()
                        val ny = press.y / overlaySize.height.toFloat()
                        val hit = findNearestWordIndex(words, nx, ny)
                        if (hit != null) {
                            latestOnSelectionChange(hit, hit)
                        }
                    },
                )
            }
            .pointerInput(words) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val curRange = latestRange ?: return@awaitEachGesture
                    val w = overlaySize.width.toFloat()
                    val h = overlaySize.height.toFloat()
                    if (w <= 0f || h <= 0f || words.isEmpty()) return@awaitEachGesture

                    val z = latestZoom
                    val hitRadiusPx = with(density) { 30.dp.toPx() } / z
                    val dropOffsetX = with(density) { 5.dp.toPx() } / z
                    val dropOffsetY = with(density) { 10.dp.toPx() } / z

                    val startB = words[curRange.first].bounds
                    val endB = words[curRange.last].bounds
                    val startCenter = Offset(startB.left * w - dropOffsetX, startB.bottom * h + dropOffsetY)
                    val endCenter = Offset(endB.right * w + dropOffsetX, endB.bottom * h + dropOffsetY)

                    val dStart = min(
                        hypot(down.position.x - startCenter.x, down.position.y - startCenter.y),
                        hypot(down.position.x - startB.left * w, down.position.y - startB.bottom * h),
                    )
                    val dEnd = min(
                        hypot(down.position.x - endCenter.x, down.position.y - endCenter.y),
                        hypot(down.position.x - endB.right * w, down.position.y - endB.bottom * h),
                    )
                    if (dStart > hitRadiusPx && dEnd > hitRadiusPx) {
                        return@awaitEachGesture
                    }

                    down.consume()
                    val anchorWordIdx = if (dStart <= dEnd) curRange.last else curRange.first
                    drag(down.id) { change ->
                        change.consume()
                        val nx = (change.position.x / w).coerceIn(0f, 1f)
                        val ny = ((change.position.y - dropOffsetY) / h).coerceIn(0f, 1f)
                        val nearest = findNearestWordIndex(words, nx, ny, maxDist = 0.45f)
                        if (nearest != null) {
                            latestOnSelectionChange(
                                min(anchorWordIdx, nearest),
                                max(anchorWordIdx, nearest),
                            )
                        }
                    }
                }
            },
    ) {
        val accent = c.accent
        val highlightFill = accent.copy(alpha = 0.30f)
        val searchFill = Color(0xFFFFC107).copy(alpha = 0.38f)
        val subtleOutline = accent.copy(alpha = 0.32f)
        val safeZoom = zoom.coerceAtLeast(1f)
        val strokePx = with(density) { 2.dp.toPx() } / safeZoom
        val handleRadiusPx = with(density) { 9.dp.toPx() } / safeZoom
        val handleBorderPx = with(density) { 1.5.dp.toPx() } / safeZoom
        val dropOffsetXPx = with(density) { 5.dp.toPx() } / safeZoom
        val dropOffsetYPx = with(density) { 10.dp.toPx() } / safeZoom
        val cornerPx = with(density) { 3.dp.toPx() } / safeZoom
        val padPx = with(density) { 1.5.dp.toPx() } / safeZoom

        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            // Search match highlights
            searchHighlightRects.forEach { r ->
                drawRoundRect(
                    color = searchFill,
                    topLeft = Offset(r.left * w, r.top * h),
                    size = Size(r.width * w, r.height * h),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                )
            }

            // Subtle iOS Live Text word outlines
            if (showSubtleLiveTextOutlines && selRange == null) {
                lines.forEach { line ->
                    val b = line.bounds
                    drawRoundRect(
                        color = subtleOutline,
                        topLeft = Offset(b.left * w, b.top * h),
                        size = Size(b.width * w, b.height * h),
                        cornerRadius = CornerRadius(cornerPx, cornerPx),
                    )
                }
            }

            // Active word selection highlights + zoom-compensated handles
            if (selRange != null) {
                for (i in selRange) {
                    val b = words[i].bounds
                    drawRoundRect(
                        color = highlightFill,
                        topLeft = Offset(b.left * w - padPx, b.top * h - padPx * 0.5f),
                        size = Size(b.width * w + padPx * 2f, b.height * h + padPx),
                        cornerRadius = CornerRadius(cornerPx, cornerPx),
                    )
                }
                val firstB = words[selRange.first].bounds
                val lastB = words[selRange.last].bounds
                // Left start handle
                val sx = firstB.left * w
                val syTop = firstB.top * h
                val syBot = firstB.bottom * h
                drawLine(accent, Offset(sx, syTop), Offset(sx, syBot + dropOffsetYPx * 0.35f), strokeWidth = strokePx)
                drawCircle(accent, radius = handleRadiusPx, center = Offset(sx - dropOffsetXPx, syBot + dropOffsetYPx))
                drawCircle(
                    Color.White.copy(alpha = 0.9f),
                    radius = handleRadiusPx,
                    center = Offset(sx - dropOffsetXPx, syBot + dropOffsetYPx),
                    style = Stroke(width = handleBorderPx),
                )
                // Right end handle
                val ex = lastB.right * w
                val eyTop = lastB.top * h
                val eyBot = lastB.bottom * h
                drawLine(accent, Offset(ex, eyTop), Offset(ex, eyBot + dropOffsetYPx * 0.35f), strokeWidth = strokePx)
                drawCircle(accent, radius = handleRadiusPx, center = Offset(ex + dropOffsetXPx, eyBot + dropOffsetYPx))
                drawCircle(
                    Color.White.copy(alpha = 0.9f),
                    radius = handleRadiusPx,
                    center = Offset(ex + dropOffsetXPx, eyBot + dropOffsetYPx),
                    style = Stroke(width = handleBorderPx),
                )
            }
        }
    }
}

@Composable
internal fun OcrSelectionActionBar(
    selectedText: String,
    canSelectAll: Boolean,
    onCopy: () -> Unit,
    onSelectAll: () -> Unit,
    onTranslate: () -> Unit,
    onAskAi: () -> Unit,
    onSearch: (() -> Unit)? = null,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selectedText.isBlank()) return
    val c = MBrowserColors
    Surface(
        modifier = modifier
            .padding(horizontal = 12.dp)
            .widthIn(max = 460.dp),
        shape = RoundedCornerShape(16.dp),
        color = c.surface,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .border(1.dp, c.controlOutline, RoundedCornerShape(16.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SelectionActionPill(
                label = stringResource(R.string.common_copy),
                icon = MBrowserIcons.Copy,
                onClick = onCopy,
            )
            if (canSelectAll) {
                SelectionActionPill(
                    label = stringResource(R.string.sel_all),
                    icon = null,
                    onClick = onSelectAll,
                )
            }
            SelectionActionPill(
                label = stringResource(R.string.dock_translate),
                icon = MBrowserIcons.Lang,
                onClick = onTranslate,
            )
            SelectionActionPill(
                label = stringResource(R.string.pdf_to_ai_chat),
                icon = MBrowserIcons.Agent,
                onClick = onAskAi,
            )
            if (onSearch != null) {
                SelectionActionPill(
                    label = stringResource(R.string.sel_search),
                    icon = MBrowserIcons.Search,
                    onClick = onSearch,
                )
            }
            SelectionActionPill(
                label = stringResource(R.string.sel_clear),
                icon = MBrowserIcons.Close,
                onClick = onClear,
            )
        }
    }
}

@Composable
private fun SelectionActionPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = c.ink,
            maxLines = 1,
        )
    }
}

internal fun extractTextForWordRange(lines: List<OcrLine>, range: IntRange?): String {
    if (range == null || lines.isEmpty()) return ""
    var globalIdx = 0
    val lineTexts = mutableListOf<String>()
    for (line in lines) {
        val picked = mutableListOf<String>()
        for (word in line.words) {
            if (globalIdx in range) {
                picked += word.text
            }
            globalIdx++
        }
        if (picked.isNotEmpty()) {
            lineTexts += picked.joinToString(" ")
        }
    }
    return lineTexts.joinToString("\n")
}

internal fun findWordIndexAt(words: List<OcrWord>, nx: Float, ny: Float): Int? {
    words.forEachIndexed { idx, w ->
        if (w.bounds.contains(nx, ny, pad = 0.012f)) return idx
    }
    return null
}

internal fun findNearestWordIndex(
    words: List<OcrWord>,
    nx: Float,
    ny: Float,
    maxDist: Float = 0.12f,
): Int? {
    var bestIdx: Int? = null
    var bestDist = maxDist
    words.forEachIndexed { idx, w ->
        val b = w.bounds
        val dx = when {
            nx < b.left -> b.left - nx
            nx > b.right -> nx - b.right
            else -> 0f
        }
        val dy = when {
            ny < b.top -> b.top - ny
            ny > b.bottom -> ny - b.bottom
            else -> 0f
        }
        val dist = hypot(dx, dy)
        if (dist <= bestDist) {
            bestDist = dist
            bestIdx = idx
        }
    }
    return bestIdx
}
