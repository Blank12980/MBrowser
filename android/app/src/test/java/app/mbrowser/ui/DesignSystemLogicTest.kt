package app.mbrowser.ui

import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.data.DefaultData
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.ui.theme.AccentContrastValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignSystemLogicTest {
    @Test
    fun wcagAccentValidationEnforcesContrastOnLightAndDarkSurfaces() {
        val validLight = AccentContrastValidator.validateCustomAccent("#155B5D", isDark = false)
        assertTrue(validLight.valid)

        // White on light canvas #F7F6F1 fails 4.5:1 contrast and must be rejected
        val invalidLight = AccentContrastValidator.validateCustomAccent("#FFFFFF", isDark = false)
        assertFalse(invalidLight.valid)

        val validDark = AccentContrastValidator.validateCustomAccent("#A2DDD4", isDark = true)
        assertTrue(validDark.valid)

        // Near-black on dark canvas #171917 fails 4.5:1 contrast and must be rejected
        val invalidDark = AccentContrastValidator.validateCustomAccent("#171917", isDark = true)
        assertFalse(invalidDark.valid)
    }

    @Test
    fun defaultSearchEnginesIncludeBingAndSupportBothPlaceholders() {
        val bing = DefaultData.defaultSearchEngines.firstOrNull { it.name.equals("Bing", ignoreCase = true) }
        assertTrue("Bing must be present in default search engines", bing != null)

        val queryEngine = SearchEngineEntry(id = "q", name = "Q", urlTemplate = "https://search.example/?q={query}")
        assertEquals("https://search.example/?q=rust%20android", queryEngine.buildSearchUrl("rust android", "rust%20android"))

        val percentEngine = SearchEngineEntry(id = "p", name = "P", urlTemplate = "https://search.example/?q=%s")
        assertEquals("https://search.example/?q=kotlin", percentEngine.buildSearchUrl("kotlin", "kotlin"))
    }

    @Test
    fun aiLogVisibilityPresetsToggleContentFieldsProperly() {
        val all = AiLogVisibilityConfig.allFields()
        assertTrue(all.showPromptTextBlocks)
        assertTrue(all.showPromptImages)
        assertTrue(all.showReasoning)
        assertTrue(all.showCalledTools)

        val metricsOnly = AiLogVisibilityConfig.metricsOnly()
        assertTrue(metricsOnly.showCost)
        assertTrue(metricsOnly.showTokens)
        assertFalse(metricsOnly.showPromptTextBlocks)
        assertFalse(metricsOnly.showPromptImages)
        assertFalse(metricsOnly.showReasoning)
        assertFalse(metricsOnly.showCalledTools)
    }
}
