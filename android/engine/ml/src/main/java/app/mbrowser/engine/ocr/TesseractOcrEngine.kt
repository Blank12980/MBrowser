package app.mbrowser.engine.ocr

import android.graphics.Bitmap
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.CancellationException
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
            check(langSpec.isNotBlank()) {
                mlStr(R.string.ml_ocr_tess_missing, "No Tesseract 5 language packs installed")
            }
            val started = System.currentTimeMillis()
            val w = bitmap.width.coerceAtLeast(1)
            val h = bitmap.height.coerceAtLeast(1)
            val tess = TessBaseAPI()
            try {
                val ok = tess.init(store.tesseractRootDir.absolutePath, langSpec)
                check(ok) { mlStr(R.string.ml_ocr_tess_init, "Failed to initialize Tesseract (%1\$s)", langSpec) }
                tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                tess.setImage(bitmap)
                val fullFallback = tess.utF8Text.orEmpty()
                val lines = extractLines(tess, w, h)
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
        }.onFailure { if (it is CancellationException) throw it }
    }

    private fun extractLines(tess: TessBaseAPI, width: Int, height: Int): List<OcrLine> {
        val iterator = tess.resultIterator ?: return emptyList()
        val lines = mutableListOf<OcrLine>()
        try {
            iterator.begin()
            var currentWords = mutableListOf<OcrWord>()
            var currentLineRect: NormalizedRect? = null
            var hasNext = true
            while (hasNext) {
                if (iterator.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)) {
                    flushLine(currentWords, currentLineRect, lines)
                    currentWords = mutableListOf()
                    val lr = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    currentLineRect = lr?.let {
                        NormalizedRect(
                            left = it.left / width.toFloat(),
                            top = it.top / height.toFloat(),
                            right = it.right / width.toFloat(),
                            bottom = it.bottom / height.toFloat(),
                        ).clamped()
                    }
                }
                readWord(iterator, width, height)?.let { currentWords += it }
                if (iterator.isAtFinalElement(
                        TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE,
                        TessBaseAPI.PageIteratorLevel.RIL_WORD,
                    )
                ) {
                    flushLine(currentWords, currentLineRect, lines)
                    currentWords = mutableListOf()
                    currentLineRect = null
                }
                hasNext = iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD)
            }
            flushLine(currentWords, currentLineRect, lines)
        } finally {
            iterator.delete()
        }
        return lines
    }

    private fun readWord(
        iterator: com.googlecode.tesseract.android.ResultIterator,
        width: Int,
        height: Int,
    ): OcrWord? {
        val wordText = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD).orEmpty().trim()
        if (wordText.isEmpty()) return null
        val wr = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD) ?: return null
        val conf = (iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD) / MAX_CONFIDENCE_SCALE).coerceIn(0f, 1f)
        return OcrWord(
            text = wordText,
            bounds = NormalizedRect(
                left = wr.left / width.toFloat(),
                top = wr.top / height.toFloat(),
                right = wr.right / width.toFloat(),
                bottom = wr.bottom / height.toFloat(),
            ).clamped(),
            confidence = conf,
        )
    }

    private fun flushLine(
        currentWords: List<OcrWord>,
        currentLineRect: NormalizedRect?,
        lines: MutableList<OcrLine>,
    ) {
        if (currentWords.isEmpty()) return
        val text = currentWords.joinToString(" ") { it.text }.trim()
        if (text.isEmpty()) return
        val bounds = currentLineRect ?: NormalizedRect(
            left = currentWords.minOf { it.bounds.left },
            top = currentWords.minOf { it.bounds.top },
            right = currentWords.maxOf { it.bounds.right },
            bottom = currentWords.maxOf { it.bounds.bottom },
        ).clamped()
        val avgConf = currentWords.map { it.confidence }.average().toFloat()
        lines += OcrLine(text = text, bounds = bounds, words = currentWords.toList(), confidence = avgConf)
    }

    private companion object {
        const val MAX_CONFIDENCE_SCALE = 100f
    }
}
