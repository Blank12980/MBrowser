package app.mbrowser.engine

import android.graphics.Color
import android.net.Uri
import androidx.annotation.StringRes
import app.mbrowser.engine.documents.R
import app.mbrowser.engine.ocr.NormalizedRect
import java.io.File
import java.util.Locale

data class LocalMediaSource(
    val title: String,
    val path: String? = null,
    val uri: Uri? = null,
    val bytes: ByteArray? = null,
    val mimeType: String = "image/jpeg",
    val openInEditMode: Boolean = false,
    val onApplyEditedFile: ((File) -> Unit)? = null,
)

private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif", "avif")

fun isSupportedImageFilename(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT) in imageExtensions

fun isSupportedImageMime(mime: String?): Boolean =
    mime?.startsWith("image/", ignoreCase = true) == true

enum class CropAspectPreset(
    @param:StringRes val labelRes: Int?,
    private val fallbackLabel: String,
    val ratio: Float?,
) {
    FREE(R.string.doc_crop_free, "Free", null),
    SQUARE(null, "1:1", 1f),
    RATIO_4_3(null, "4:3", 4f / 3f),
    RATIO_16_9(null, "16:9", 16f / 9f),
    RATIO_3_4(null, "3:4", 3f / 4f);

    val label: String
        get() = labelRes?.let { docStr(it, fallbackLabel) } ?: fallbackLabel
}

enum class PhotoFilterPreset(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    ORIGINAL(R.string.doc_filter_original, "Original"),
    AUTO(R.string.doc_filter_auto, "Auto"),
    VIVID(R.string.doc_filter_vivid, "Vivid"),
    WARM(R.string.doc_filter_warm, "Warm"),
    COOL(R.string.doc_filter_cool, "Cool"),
    BW(R.string.doc_filter_bw, "B&W"),
    DOCUMENT(R.string.doc_filter_doc, "Document");

    val label: String
        get() = docStr(labelRes, fallbackLabel)
}

enum class PhotoMarkupTool(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    BRUSH(R.string.doc_tool_brush, "Brush"),
    HIGHLIGHTER(R.string.doc_tool_highlighter, "Highlighter"),
    ARROW(R.string.doc_tool_arrow, "Arrow"),
    RECT(R.string.doc_tool_rect, "Rectangle"),
    OVAL(R.string.doc_tool_oval, "Oval"),
    BLUR(R.string.doc_tool_blur, "Blur"),
    TEXT(R.string.doc_tool_text, "Text");

    val label: String
        get() = docStr(labelRes, fallbackLabel)
}

enum class PhotoExportFormat(val label: String, val ext: String, val mime: String) {
    JPEG("JPEG", "jpg", "image/jpeg"),
    PNG("PNG", "png", "image/png"),
    WEBP("WebP", "webp", "image/webp"),
}

data class PhotoAdjustments(
    val brightness: Float = 0f,     // -100..100
    val contrast: Float = 0f,       // -100..100
    val saturation: Float = 0f,     // -100..100
    val warmth: Float = 0f,         // -100..100
    val sharpness: Float = 0f,      // 0..100 (local highlight crispness approximation)
    val vignette: Float = 0f,       // 0..100
)

sealed interface PhotoMarkupItem {
    data class Stroke(
        val points: List<Pair<Float, Float>>,
        val argb: Int,
        val strokeNorm: Float,
        val highlighter: Boolean = false,
    ) : PhotoMarkupItem

    data class Shape(
        val tool: PhotoMarkupTool, // ARROW, RECT, OVAL
        val start: Pair<Float, Float>,
        val end: Pair<Float, Float>,
        val argb: Int,
        val strokeNorm: Float,
    ) : PhotoMarkupItem

    data class PrivacyBlur(
        val rect: NormalizedRect,
        val pixelBlocks: Int = 18,
    ) : PhotoMarkupItem

    data class TextSticker(
        val text: String,
        val nx: Float,
        val ny: Float,
        val argb: Int,
    ) : PhotoMarkupItem
}

data class PhotoEditState(
    val rotationQuarterTurns: Int = 0, // 0..3 (x90 deg)
    val straightenDegrees: Float = 0f, // -45..45
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val cropRect: NormalizedRect = NormalizedRect(0f, 0f, 1f, 1f),
    val aspectPreset: CropAspectPreset = CropAspectPreset.FREE,
    val filter: PhotoFilterPreset = PhotoFilterPreset.ORIGINAL,
    val adjustments: PhotoAdjustments = PhotoAdjustments(),
    val markups: List<PhotoMarkupItem> = emptyList(),
) {
    val isModified: Boolean
        get() = rotationQuarterTurns % 4 != 0 ||
            straightenDegrees != 0f ||
            flipHorizontal ||
            flipVertical ||
            cropRect != NormalizedRect(0f, 0f, 1f, 1f) ||
            filter != PhotoFilterPreset.ORIGINAL ||
            adjustments != PhotoAdjustments() ||
            markups.isNotEmpty()
}

class PhotoEditHistory(initial: PhotoEditState = PhotoEditState()) {
    private val undoStack = ArrayDeque<PhotoEditState>()
    private val redoStack = ArrayDeque<PhotoEditState>()
    var current: PhotoEditState = initial
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    private companion object {
        const val MAX_UNDO_HISTORY = 40
    }

    fun commit(next: PhotoEditState) {
        if (next == current) return
        if (undoStack.size >= MAX_UNDO_HISTORY) undoStack.removeFirst()
        undoStack.addLast(current)
        redoStack.clear()
        current = next
    }

    fun undo(): PhotoEditState {
        if (undoStack.isEmpty()) return current
        redoStack.addLast(current)
        current = undoStack.removeLast()
        return current
    }

    fun redo(): PhotoEditState {
        if (redoStack.isEmpty()) return current
        undoStack.addLast(current)
        current = redoStack.removeLast()
        return current
    }

    fun reset(): PhotoEditState {
        val fresh = PhotoEditState()
        if (current != fresh) commit(fresh)
        return current
    }
}

