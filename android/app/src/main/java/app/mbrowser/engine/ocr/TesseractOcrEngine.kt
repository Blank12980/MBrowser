package app.mbrowser.engine.ocr

import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Offline OCR backed by Tesseract 5 (tesseract4android + tessdata_fast / custom traineddata).
 */
class TesseractOcrEngine(
    private val store: OcrModelStore,
) {
    suspend fun recognize(
        bitmap: Bitmap,
        preferredLanguages: List<String>,
    ): Result<OcrResult> = withContext(Dispatchers.IO) {
        runCatching {
            val langSpec = store.resolveTesseractLanguageSpec(preferredLanguages)
            check(langSpec.isNotBlank()) { "Не установлены языковые пакеты Tesseract 5" }
            val started = System.currentTimeMillis()
            val w = bitmap.width.coerceAtLeast(1)
            val h = bitmap.height.coerceAtLeast(1)
            val tess = TessBaseAPI()
            try {
                val ok = tess.init(store.tesseractRootDir.absolutePath, langSpec)
                check(ok) { "Не удалось инициализировать Tesseract ($langSpec)" }
                tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                tess.setImage(bitmap)
                val fullFallback = tess.utF8Text.orEmpty()
                val lines = mutableListOf<OcrLine>()
                val iterator = tess.resultIterator
                if (iterator != null) {
                    try {
                        iterator.begin()
                        var currentWords = mutableListOf<OcrWord>()
                        var currentLineRect: NormalizedRect? = null
                        fun flushLine() {
                            if (currentWords.isEmpty()) return
                            val text = currentWords.joinToString(" ") { it.text }.trim()
                            if (text.isNotEmpty()) {
                                val bounds = currentLineRect ?: NormalizedRect(
                                    left = currentWords.minOf { it.bounds.left },
                                    top = currentWords.minOf { it.bounds.top },
                                    right = currentWords.maxOf { it.bounds.right },
                                    bottom = currentWords.maxOf { it.bounds.bottom },
                                ).clamped()
                                val avgConf = currentWords.map { it.confidence }.average().toFloat()
                                lines += OcrLine(text = text, bounds = bounds, words = currentWords.toList(), confidence = avgConf)
                            }
                            currentWords = mutableListOf()
                            currentLineRect = null
                        }

                        var hasNext = true
                        while (hasNext) {
                            if (iterator.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)) {
                                flushLine()
                                val lr = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                                currentLineRect = NormalizedRect(
                                    left = lr.left / w.toFloat(),
                                    top = lr.top / h.toFloat(),
                                    right = lr.right / w.toFloat(),
                                    bottom = lr.bottom / h.toFloat(),
                                ).clamped()
                            }
                            val wordText = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD).orEmpty().trim()
                            if (wordText.isNotEmpty()) {
                                val wr = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                                val conf = (iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD) / 100f).coerceIn(0f, 1f)
                                currentWords += OcrWord(
                                    text = wordText,
                                    bounds = NormalizedRect(
                                        left = wr.left / w.toFloat(),
                                        top = wr.top / h.toFloat(),
                                        right = wr.right / w.toFloat(),
                                        bottom = wr.bottom / h.toFloat(),
                                    ).clamped(),
                                    confidence = conf,
                                )
                            }
                            if (iterator.isAtFinalElement(
                                    TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE,
                                    TessBaseAPI.PageIteratorLevel.RIL_WORD,
                                )
                            ) {
                                flushLine()
                            }
                            hasNext = iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                        }
                        flushLine()
                    } finally {
                        iterator.delete()
                    }
                }
                val finalLines = if (lines.isNotEmpty() || fullFallback.isBlank()) {
                    lines
                } else {
                    val textLines = fullFallback.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    XiaomiOcrEngine.synthesizeLinesFromText(textLines)
                }
                val joined = finalLines.joinToString("\n") { it.text }.ifBlank { fullFallback.trim() }
                OcrResult(
                    engine = OcrEngineKind.TESSERACT_5,
                    lines = finalLines,
                    fullText = joined,
                    durationMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
                )
            } finally {
                runCatching { tess.stop() }
                runCatching { tess.recycle() }
            }
        }
    }
}
