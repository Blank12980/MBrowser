package app.mbrowser.engine

import app.mbrowser.data.DefaultData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestionsClientTest {
    private val googleEngine = DefaultData.defaultSearchEngines.first { it.id == "google" }

    @Test
    fun parsesOpenSearchAndDuckDuckGoFormatsWithDedupAndLimit() {
        val openSearch = """["kot", ["kotlin", "Kotlin", "kotlin coroutines", "kotlin flow", "kotin test", "kotin 2", "kotin 3", "kot"]]"""
        val parsedOs = SearchSuggestionsClient.parseSuggestions(openSearch, "kot")
        assertEquals(
            listOf("kotlin", "Kotlin", "kotlin coroutines", "kotlin flow", "kotin test", "kotin 2"),
            parsedOs,
        )

        val ddg = """[{"phrase":"mbrowser"},{"phrase":"mbrowser android"},{"phrase":"mbrowser github"}]"""
        val parsedDdg = SearchSuggestionsClient.parseSuggestions(ddg, "mbrowse")
        assertEquals(listOf("mbrowser", "mbrowser android", "mbrowser github"), parsedDdg)

        assertTrue(SearchSuggestionsClient.parseSuggestions("not json", "q").isEmpty())
    }

    @Test
    fun enforcesOptInIncognitoAndDirectUrlGuardrails() {
        var fetchCalls = 0
        val fetcher: (String) -> ByteArray = {
            fetchCalls++
            """["rust", ["rust lang", "rustup"]]""".toByteArray()
        }

        assertTrue(SearchSuggestionsClient.fetch("rust", enabled = false, incognito = false, googleEngine, fetcher).isEmpty())
        assertTrue(SearchSuggestionsClient.fetch("rust", enabled = true, incognito = true, googleEngine, fetcher).isEmpty())
        assertTrue(SearchSuggestionsClient.fetch("https://example.org", enabled = true, incognito = false, googleEngine, fetcher).isEmpty())
        assertTrue(SearchSuggestionsClient.fetch("example.org", enabled = true, incognito = false, googleEngine, fetcher).isEmpty())
        assertTrue(SearchSuggestionsClient.fetch("a", enabled = true, incognito = false, googleEngine, fetcher).isEmpty())
        assertEquals(0, fetchCalls)

        val ok = SearchSuggestionsClient.fetch("rust", enabled = true, incognito = false, googleEngine, fetcher)
        assertEquals(listOf("rust lang", "rustup"), ok)
        assertEquals(1, fetchCalls)
        assertFalse(SearchSuggestionsClient.shouldQuery("about:blank", enabled = true, incognito = false, googleEngine))
    }
}
