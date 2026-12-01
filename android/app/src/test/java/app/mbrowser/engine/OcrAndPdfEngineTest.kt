package app.mbrowser.engine

import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrLine
import app.mbrowser.engine.ocr.OcrWord
import app.mbrowser.engine.ocr.PaddleOnnxOcrEngine
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.ui.screens.extractTextForWordRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrAndPdfEngineTest {
    @Test
    fun paddleCtcGreedyDecodesCollapsedCharactersAndBlanks() {
        val dict = listOf("П", "р", "и", "в", "е", "т")
        // classes: 0=blank, 1..6=dict, 7=' '
        val numClasses = 8
        // sequence: P, P, blank, r, i, v, blank, e, t
        val steps = intArrayOf(1, 1, 0, 2, 3, 4, 0, 5, 6)
        val logits = FloatArray(steps.size * numClasses) { -5f }
        steps.forEachIndexed { t, cls -> logits[t * numClasses + cls] = 0.95f }

        val (decoded, conf) = PaddleOnnxOcrEngine.decodeCtcGreedy(logits, steps.size, numClasses, dict)
        assertEquals("Привет", decoded)
        assertTrue(conf > 0.9f)
    }

    @Test
    fun paddleDbNetExtractsSortedBoundingBoxes() {
        val w = 40
        val h = 40
        val prob = FloatArray(w * h)
        // Box 1 at bottom-right: x in 20..30, y in 24..30
        for (y in 24..30) for (x in 20..30) prob[y * w + x] = 0.9f
        // Box 2 at top-left: x in 4..14, y in 4..10
        for (y in 4..10) for (x in 4..14) prob[y * w + x] = 0.85f

        val boxes = PaddleOnnxOcrEngine.extractDbNetBoxes(prob, w, h, threshold = 0.3f)
        assertEquals(2, boxes.size)
        // Top box comes first in reading order
        assertTrue(boxes[0].top < boxes[1].top)
        assertTrue(boxes[0].left < 0.25f)
        assertTrue(boxes[1].left > 0.40f)
    }

    @Test
    fun xiaomiOcrParsesStructuredBoxesAndProportionalWords() {
        val raw = """
            Here is result:
            [{"text":"Hello world","box":[100,200,200,800]},{"text":"Second line","box":[300,200,400,600]}]
        """.trimIndent()
        val parsed = XiaomiOcrEngine().parseStructuredBoxesOrText(raw, 42L)
        assertEquals(2, parsed.lines.size)
        assertEquals("Hello world", parsed.lines[0].text)
        assertEquals(2, parsed.lines[0].words.size)
        assertEquals("Hello", parsed.lines[0].words[0].text)
        assertEquals("world", parsed.lines[0].words[1].text)
        assertTrue(parsed.lines[0].words[0].bounds.right <= parsed.lines[0].words[1].bounds.left + 0.001f)
    }

    @Test
    fun pdfSearchFindsAcrossWordBoundariesAndTextRangeExtractsLines() {
        val line1 = OcrLine(
            text = "Hello MBrowser viewer",
            bounds = NormalizedRect(0.1f, 0.1f, 0.8f, 0.2f),
            words = listOf(
                OcrWord("Hello", NormalizedRect(0.1f, 0.1f, 0.25f, 0.2f)),
                OcrWord("MBrowser", NormalizedRect(0.28f, 0.1f, 0.55f, 0.2f)),
                OcrWord("viewer", NormalizedRect(0.58f, 0.1f, 0.8f, 0.2f)),
            ),
        )
        val line2 = OcrLine(
            text = "Chrome grade PDF",
            bounds = NormalizedRect(0.1f, 0.3f, 0.7f, 0.4f),
            words = listOf(
                OcrWord("Chrome", NormalizedRect(0.1f, 0.3f, 0.3f, 0.4f)),
                OcrWord("grade", NormalizedRect(0.32f, 0.3f, 0.5f, 0.4f)),
                OcrWord("PDF", NormalizedRect(0.52f, 0.3f, 0.7f, 0.4f)),
            ),
        )
        val layers = mapOf(0 to PdfPageTextLayer(0, listOf(line1, line2), "Hello MBrowser viewer\nChrome grade PDF"))
        val hits = PdfTextExtractor.searchAcrossLayers(layers, "mbrowser viewer")
        assertEquals(1, hits.size)
        assertEquals(0, hits[0].pageIndex)
        assertEquals(2, hits[0].matchRects.size)

        val selected = extractTextForWordRange(listOf(line1, line2), 1..4)
        assertEquals("MBrowser viewer\nChrome grade", selected)
        assertFalse(hits.isEmpty())
    }
}
