package app.mbrowser.engine.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class PaddleOnnxOcrEngineTest {
    @Test
    fun sortBoxesReadingOrderHandlesStaircaseWithoutTimSortViolation() {
        val boxes = (0 until 40).map { i ->
            val top = 0.01f + i * 0.02f
            val left = 0.85f - (i % 5) * 0.18f
            NormalizedRect(left = left, top = top, right = left + 0.10f, bottom = top + 0.04f)
        }
        val sorted = PaddleOnnxOcrEngine.sortBoxesReadingOrder(boxes)
        assertEquals(boxes.size, sorted.size)
    }
}
