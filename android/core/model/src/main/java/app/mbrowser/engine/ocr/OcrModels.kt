package app.mbrowser.engine.ocr

import app.mbrowser.data.biStr
import kotlinx.serialization.Serializable

enum class OcrEngineKind(
    val wire: String,
    private val enLabel: String,
    private val ruLabel: String,
    private val enDescription: String,
    private val ruDescription: String,
) {
    AUTO(
        "AUTO",
        "Auto",
        "Авто",
        "PaddleOCR → Tesseract 5 → Xiaomi-OCR-0",
        "PaddleOCR → Tesseract 5 → Xiaomi-OCR-0",
    ),
    PADDLE_OCR(
        "PADDLE_OCR",
        "PaddleOCR",
        "PaddleOCR",
        "Fast local neural OCR (PP-OCRv5/v4 ONNX)",
        "Быстрый локальный нейронный OCR (PP-OCRv5/v4 ONNX)",
    ),
    TESSERACT_5(
        "TESSERACT_5",
        "Tesseract 5",
        "Tesseract 5",
        "Classic offline OCR (traineddata)",
        "Классический офлайн OCR (traineddata)",
    ),
    XIAOMI_OCR_0(
        "XIAOMI_OCR_0",
        "Xiaomi-OCR-0",
        "Xiaomi-OCR-0",
        "VLM document parser (Markdown, formulas, tables)",
        "VLM-парсер документов (Markdown, формулы, таблицы)",
    ),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
    val description: String get() = biStr(enDescription, ruDescription)

    companion object {
        fun fromWire(value: String): OcrEngineKind =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: AUTO
    }
}

@Serializable
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun clamped(): NormalizedRect {
        val l = left.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val r = right.coerceIn(l, 1f)
        val b = bottom.coerceIn(t, 1f)
        return NormalizedRect(l, t, r, b)
    }

    fun contains(nx: Float, ny: Float, pad: Float = 0.012f): Boolean =
        nx >= left - pad && nx <= right + pad && ny >= top - pad && ny <= bottom + pad
}

data class OcrWord(
    val text: String,
    val bounds: NormalizedRect,
    val confidence: Float = 1f,
)

data class OcrLine(
    val text: String,
    val bounds: NormalizedRect,
    val words: List<OcrWord>,
    val confidence: Float = 1f,
    val speechBubble: NormalizedRect? = null,
    val soundEffect: Boolean = false,
)

data class OcrResult(
    val engine: OcrEngineKind,
    val lines: List<OcrLine>,
    val fullText: String,
    val markdown: String? = null,
    val durationMs: Long = 0L,
) {
    val allWords: List<OcrWord> get() = lines.flatMap { it.words }
    val isEmpty: Boolean get() = lines.isEmpty() && fullText.isBlank()
}
