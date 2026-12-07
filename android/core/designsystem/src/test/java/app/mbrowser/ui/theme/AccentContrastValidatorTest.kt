package app.mbrowser.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentContrastValidatorTest {

    @Test
    fun parseStrictHexAcceptsSixDigitHexAndRejectsMalformedInputs() {
        val parsed = AccentContrastValidator.parseStrictHex(" #155b5d ")
        assertNotNull(parsed)
        assertEquals("#155B5D", parsed?.toHexString())
        assertEquals("#155B5D", AccentContrastValidator.parseStrictHex("155B5D")?.toHexString())

        assertNull(AccentContrastValidator.parseStrictHex("#FFF"))
        assertNull(AccentContrastValidator.parseStrictHex("#GGGGGG"))
        assertNull(AccentContrastValidator.parseStrictHex(""))
        assertNull(AccentContrastValidator.parseStrictHex("#FF155B5D"))
    }

    @Test
    fun luminanceAndContrastMatchWcagExtremes() {
        val blackLum = AccentContrastValidator.relativeLuminance(Color.Black)
        val whiteLum = AccentContrastValidator.relativeLuminance(Color.White)
        assertEquals(0.0, blackLum, 1e-6)
        assertEquals(1.0, whiteLum, 1e-6)

        val bwContrast = AccentContrastValidator.contrastRatio(Color.Black, Color.White)
        assertEquals(21.0, bwContrast, 0.01)
        assertEquals(1.0, AccentContrastValidator.contrastRatio(Color.Gray, Color.Gray), 1e-6)
    }

    @Test
    fun validateCustomAccentRejectsLowContrastAndInvalidHex() {
        val emptyResult = AccentContrastValidator.validateCustomAccent("", isDark = false)
        assertTrue(emptyResult.valid)

        val malformed = AccentContrastValidator.validateCustomAccent("not-a-color", isDark = false)
        assertFalse(malformed.valid)
        assertNotNull(malformed.errorMessage)

        val lowLightContrast = AccentContrastValidator.validateCustomAccent("#FFFFFF", isDark = false)
        assertFalse(lowLightContrast.valid)
        assertNotNull(lowLightContrast.errorMessage)

        val lowHcContrast = AccentContrastValidator.validateCustomAccent(
            "#337777",
            isDark = false,
            isHighContrast = true,
        )
        assertFalse(lowHcContrast.valid)
        assertTrue(lowHcContrast.errorMessage.orEmpty().contains("7:1"))

        val strongLight = AccentContrastValidator.validateCustomAccent("#0E4A4C", isDark = false)
        assertTrue(strongLight.valid)
        assertNull(strongLight.errorMessage)
    }

    @Test
    fun adaptAccentForThemePreservesValidColorAndAdjustsWeakShade() {
        val emptyAdapt = AccentContrastValidator.adaptAccentForTheme("", isDark = true)
        assertTrue(emptyAdapt.valid)
        assertFalse(emptyAdapt.adjusted)

        val invalidAdapt = AccentContrastValidator.adaptAccentForTheme("#12", isDark = true)
        assertFalse(invalidAdapt.valid)

        val adjustedOnDark = AccentContrastValidator.adaptAccentForTheme("#101010", isDark = true)
        assertTrue(adjustedOnDark.valid)
        assertTrue(adjustedOnDark.adjusted)
        assertTrue(
            AccentContrastValidator.contrastRatio(
                adjustedOnDark.accentColor,
                adjustedOnDark.onAccentColor,
            ) >= 3.0,
        )

        val adjustedOnLight = AccentContrastValidator.adaptAccentForTheme("#FAFAFA", isDark = false)
        assertTrue(adjustedOnLight.valid)
        assertTrue(adjustedOnLight.adjusted)
    }

    @Test
    fun parseHexColorHandlesSixAndEightDigitsWithFallback() {
        val fallback = Color.Red
        assertEquals("#00AAFF", parseHexColor("#00AAFF", fallback).toHexString())
        assertEquals(128f, parseHexColor("8000AAFF", fallback).alpha * 255f, 2f)
        assertEquals(fallback, parseHexColor("bad-hex", fallback))
    }
}
