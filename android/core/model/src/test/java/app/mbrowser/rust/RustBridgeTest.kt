package app.mbrowser.rust

import app.mbrowser.data.SearchEngineEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RustBridgeTest {
    @Test
    fun cleanUrlFallbackStripsAllTrackingParams() {
        val res = RustBridge.kotlinCleanUrlFallback(
            "https://example.org/news?utm_source=tg&fbclid=abc&yclid=xyz&article=99"
        )
        assertEquals("https://example.org/news?article=99", res.cleanUrl)
        assertEquals(3, res.removedParams.size)
    }

    @Test
    fun benchmarkFallbackResolvesDecisionAndLlmProviders() {
        val dec = RustBridge.kotlinBenchmarkFallback("decision-router-v1", "decision")
        assertEquals("Decision Router", dec.provider)
        assertTrue(dec.medianTps > 100.0)

        val gem = RustBridge.kotlinBenchmarkFallback("gemini-2.5-flash", "llm")
        assertEquals("Google Gemini", gem.provider)
    }

    @Test
    fun customSearchEngineBuildsPlaceholderAndSuffixUrls() {
        val withPlaceholder = SearchEngineEntry(id = "sp", name = "Startpage", urlTemplate = "https://startpage.com/sp/search?q=%s")
        assertEquals("https://startpage.com/sp/search?q=kotlin%20rust", withPlaceholder.buildSearchUrl("kotlin rust", "kotlin%20rust"))

        val withSuffix = SearchEngineEntry(id = "k", name = "Kagi", urlTemplate = "https://kagi.com/search?q=")
        assertEquals("https://kagi.com/search?q=mbrowser", withSuffix.buildSearchUrl("mbrowser", "mbrowser"))
    }
}
