package app.mbrowser.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.PhotoMarkupItem
import app.mbrowser.engine.PhotoMarkupTool
import app.mbrowser.engine.PhotoEditorEngine
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.ui.theme.MBrowserColors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal enum class PhotoEditorTab(@StringRes val labelRes: Int) {
    VIEW_OCR(R.string.pe_tab_view_text),
    CROP(R.string.pe_tab_crop),
    ADJUST(R.string.pe_tab_adjust),
    MARKUP(R.string.pe_tab_annotate),
}

internal enum class AdjustParam(@StringRes val labelRes: Int, val range: ClosedFloatingPointRange<Float>) {
    BRIGHTNESS(R.string.pe_brightness, -100f..100f),
    CONTRAST(R.string.pe_contrast, -100f..100f),
    SATURATION(R.string.pe_saturation, -100f..100f),
    WARMTH(R.string.pe_warmth, -100f..100f),
    SHARPNESS(R.string.pe_sharpness, 0f..100f),
    VIGNETTE(R.string.pe_vignette, 0f..100f),
}

internal val INK_SWATCHES = listOf(
    Color(0xFFE53935),
    Color(0xFFFFC107),
    Color(0xFF43A047),
    Color(0xFF1E88E5),
    Color(0xFFFFFFFF),
    Color(0xFF111111),
)

@Composable
internal fun CropOverlayBox(
    crop: NormalizedRect,
    aspectRatio: Float?,
    bitmapAspectRatio: Float = 1f,
    onCropChange: (NormalizedRect) -> Unit,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var draftCrop by remember(crop) { mutableStateOf(crop) }
    var activeHandle by remember { mutableStateOf<Int?>(null) }
    val safeBmpAspect = bitmapAspectRatio.coerceAtLeast(0.05f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it }
            .pointerInput(crop, aspectRatio, safeBmpAspect) {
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
                        draftCrop = dragCropRectWithAspect(
                            current = draftCrop,
                            handle = handle,
                            dx = dx,
                            dy = dy,
                            targetAspectRatio = aspectRatio,
                            bitmapAspectRatio = safeBmpAspect,
                        )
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

            drawRect(shade, Offset(0f, 0f), Size(w, ct))
            drawRect(shade, Offset(0f, cb), Size(w, h - cb))
            drawRect(shade, Offset(0f, ct), Size(cl, cb - ct))
            drawRect(shade, Offset(cr, ct), Size(w - cr, cb - ct))

            drawRect(Color.White, Offset(cl, ct), Size(cr - cl, cb - ct), style = Stroke(width = 3f))
            val thirdW = (cr - cl) / 3f
            val thirdH = (cb - ct) / 3f
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl + thirdW, ct), Offset(cl + thirdW, cb), 1.5f)
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl + thirdW * 2f, ct), Offset(cl + thirdW * 2f, cb), 1.5f)
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl, ct + thirdH), Offset(cr, ct + thirdH), 1.5f)
            drawLine(Color.White.copy(alpha = 0.45f), Offset(cl, ct + thirdH * 2f), Offset(cr, ct + thirdH * 2f), 1.5f)

            listOf(Offset(cl, ct), Offset(cr, ct), Offset(cl, cb), Offset(cr, cb)).forEach { pt ->
                drawCircle(Color.White, radius = 11f, center = pt)
            }
        }
    }
}

@Composable
internal fun MarkupDrawingOverlay(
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
                                PhotoMarkupTool.BRUSH, PhotoMarkupTool.HIGHLIGHTER -> if (currentPoints.size >= 2) {
                                    onAddMarkup(
                                        PhotoMarkupItem.Stroke(
                                            points = currentPoints,
                                            argb = colorArgb,
                                            strokeNorm = strokeNorm,
                                            highlighter = tool == PhotoMarkupTool.HIGHLIGHTER,
                                        )
                                    )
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
                when (tool) {
                    PhotoMarkupTool.BLUR -> {
                        drawRect(Color.White.copy(alpha = 0.35f), Offset(l, t), Size(rw, rh))
                        drawRect(Color.White, Offset(l, t), Size(rw, rh), style = Stroke(2.5f))
                    }
                    PhotoMarkupTool.ARROW -> drawLine(col, Offset(sx, sy), Offset(ex, ey), strokeWidth = 5f, cap = StrokeCap.Round)
                    PhotoMarkupTool.RECT -> drawRect(col, Offset(l, t), Size(rw, rh), style = Stroke(5f))
                    PhotoMarkupTool.OVAL -> drawOval(col, Offset(l, t), Size(rw, rh), style = Stroke(5f))
                    else -> {}
                }
            }
        }
    }
}

@Composable
internal fun DarkToolChip(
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

private const val MIN_CROP_SIZE = 0.12f
private const val MIN_SAFE_ASPECT = 0.05f
private const val HANDLE_TOP_LEFT = 0
private const val HANDLE_TOP_RIGHT = 1
private const val HANDLE_BOTTOM_LEFT = 2
private const val HANDLE_BOTTOM_RIGHT = 3
private const val HANDLE_MOVE = 4

internal fun computeCenteredCropRectForAspect(
    targetAspectRatio: Float?,
    bitmapAspectRatio: Float,
    fallback: NormalizedRect,
): NormalizedRect {
    if (targetAspectRatio == null) return fallback
    val normRatio = targetAspectRatio / bitmapAspectRatio.coerceAtLeast(MIN_SAFE_ASPECT)
    return if (normRatio >= 1f) {
        val h = (1f / normRatio).coerceIn(MIN_CROP_SIZE, 1f)
        val t = (1f - h) * 0.5f
        NormalizedRect(0f, t, 1f, t + h)
    } else {
        val w = normRatio.coerceIn(MIN_CROP_SIZE, 1f)
        val l = (1f - w) * 0.5f
        NormalizedRect(l, 0f, l + w, 1f)
    }
}

internal fun dragCropRectWithAspect(
    current: NormalizedRect,
    handle: Int,
    dx: Float,
    dy: Float,
    targetAspectRatio: Float?,
    bitmapAspectRatio: Float,
): NormalizedRect {
    if (handle == HANDLE_MOVE) {
        val w = current.right - current.left
        val h = current.bottom - current.top
        val nl = (current.left + dx).coerceIn(0f, 1f - w)
        val nt = (current.top + dy).coerceIn(0f, 1f - h)
        return PhotoEditorEngine.clampCropRect(NormalizedRect(nl, nt, nl + w, nt + h), MIN_CROP_SIZE)
    }
    val dragged = applyCropCornerDrag(current, handle, dx, dy)
    if (targetAspectRatio == null) return PhotoEditorEngine.clampCropRect(dragged, MIN_CROP_SIZE)
    return constrainCropRectToAspect(dragged, handle, targetAspectRatio, bitmapAspectRatio)
}

private fun applyCropCornerDrag(current: NormalizedRect, handle: Int, dx: Float, dy: Float): NormalizedRect {
    var l = current.left
    var t = current.top
    var r = current.right
    var b = current.bottom
    when (handle) {
        HANDLE_TOP_LEFT -> { l = (l + dx).coerceIn(0f, r - MIN_CROP_SIZE); t = (t + dy).coerceIn(0f, b - MIN_CROP_SIZE) }
        HANDLE_TOP_RIGHT -> { r = (r + dx).coerceIn(l + MIN_CROP_SIZE, 1f); t = (t + dy).coerceIn(0f, b - MIN_CROP_SIZE) }
        HANDLE_BOTTOM_LEFT -> { l = (l + dx).coerceIn(0f, r - MIN_CROP_SIZE); b = (b + dy).coerceIn(t + MIN_CROP_SIZE, 1f) }
        HANDLE_BOTTOM_RIGHT -> { r = (r + dx).coerceIn(l + MIN_CROP_SIZE, 1f); b = (b + dy).coerceIn(t + MIN_CROP_SIZE, 1f) }
    }
    return NormalizedRect(l, t, r, b)
}

private fun constrainCropRectToAspect(
    rect: NormalizedRect,
    handle: Int,
    targetAspectRatio: Float,
    bitmapAspectRatio: Float,
): NormalizedRect {
    val normRatio = (targetAspectRatio / bitmapAspectRatio.coerceAtLeast(MIN_SAFE_ASPECT)).coerceAtLeast(MIN_SAFE_ASPECT)
    val anchorRight = handle == HANDLE_TOP_LEFT || handle == HANDLE_BOTTOM_LEFT
    val anchorBottom = handle == HANDLE_TOP_LEFT || handle == HANDLE_TOP_RIGHT
    val availW = (if (anchorRight) rect.right else 1f - rect.left).coerceAtLeast(MIN_CROP_SIZE)
    val availH = (if (anchorBottom) rect.bottom else 1f - rect.top).coerceAtLeast(MIN_CROP_SIZE)
    var w = (rect.right - rect.left).coerceIn(MIN_CROP_SIZE, availW)
    var h = w / normRatio
    if (h > availH) {
        h = availH
        w = h * normRatio
    }
    if (h < MIN_CROP_SIZE) {
        h = MIN_CROP_SIZE
        w = (h * normRatio).coerceAtMost(availW)
    }
    val l = if (anchorRight) rect.right - w else rect.left
    val r = if (anchorRight) rect.right else rect.left + w
    val t = if (anchorBottom) rect.bottom - h else rect.top
    val b = if (anchorBottom) rect.bottom else rect.top + h
    return PhotoEditorEngine.clampCropRect(NormalizedRect(l, t, r, b), MIN_CROP_SIZE)
}
