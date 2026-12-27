package app.mbrowser.engine.ocr

import app.mbrowser.data.AppLanguage
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrAndModelsCoverageTest {
    @Test
    fun ocrEngineKindAndNormalizedRectWorkAcrossAllCases() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertEquals(OcrEngineKind.AUTO, OcrEngineKind.fromWire("unknown"))
            assertEquals(OcrEngineKind.PADDLE_OCR, OcrEngineKind.fromWire("paddle_ocr"))
            assertEquals(OcrEngineKind.TESSERACT_5, OcrEngineKind.fromWire("TESSERACT_5"))
            assertEquals(OcrEngineKind.XIAOMI_OCR_0, OcrEngineKind.fromWire("xiaomi_ocr_0"))
            assertTrue(OcrEngineKind.entries.all { it.label.isNotBlank() && it.description.isNotBlank() })
            Locale.setDefault(Locale.forLanguageTag("ru-RU"))
            assertTrue(OcrEngineKind.entries.all { it.label.isNotBlank() && it.description.isNotBlank() })
        } finally {
            Locale.setDefault(prevLocale)
        }

        val rect = NormalizedRect(-0.5f, 0.2f, 1.5f, 0.1f)
        val clamped = rect.clamped()
        assertEquals(0f, clamped.left, 0.001f)
        assertEquals(0.2f, clamped.top, 0.001f)
        assertEquals(1f, clamped.right, 0.001f)
        assertEquals(0.2f, clamped.bottom, 0.001f)
        assertEquals(0f, rect.width.coerceAtLeast(0f).let { NormalizedRect(0.8f, 0.2f, 0.2f, 0.5f).width }, 0.001f)
        assertEquals(0.5f, NormalizedRect(0.2f, 0.1f, 0.8f, 0.9f).centerX, 0.001f)
        assertEquals(0.5f, NormalizedRect(0.2f, 0.1f, 0.8f, 0.9f).centerY, 0.001f)
        assertEquals(0.8f, NormalizedRect(0.2f, 0.1f, 0.8f, 0.9f).height, 0.001f)

        val validRect = NormalizedRect(0.1f, 0.2f, 0.5f, 0.6f)
        assertTrue(validRect.contains(0.3f, 0.4f))
        assertTrue(validRect.contains(0.095f, 0.4f))
        assertFalse(validRect.contains(0.9f, 0.4f))

        val word = OcrWord("hello", validRect, 0.95f)
        val line = OcrLine("hello", validRect, listOf(word), 0.95f, validRect, false)
        val result = OcrResult(OcrEngineKind.PADDLE_OCR, listOf(line), "hello", "**hello**", 12L)
        assertEquals(1, result.allWords.size)
        assertFalse(result.isEmpty)
        assertTrue(OcrResult(OcrEngineKind.AUTO, emptyList(), "  ").isEmpty)
    }

    @Test
    fun appLanguageResolvesTagsWithEnglishFallback() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("   "))
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromTag("ru"))
        assertEquals(AppLanguage.RUSSIAN, AppLanguage.fromTag("RU-ru"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en-US"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("de-DE"))
    }
}
