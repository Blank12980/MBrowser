package app.mbrowser.viewmodel

import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReaderArticleContent
import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.engine.HttpFileTransfer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class PageLoadTrackerAndReaderExtractorTest {
    private lateinit var prevLocale: Locale

    @Before
    fun setUpLocale() {
        prevLocale = Locale.getDefault()
        AppLocaleManager.resetForTests()
        Locale.setDefault(Locale.US)
    }

    @After
    fun tearDownLocale() {
        Locale.setDefault(prevLocale)
        AppLocaleManager.resetForTests()
    }

    private class FakeProxyPort : ProxyResolutionPort {
        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null
        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options = HttpFileTransfer.Options()
        override fun fetchBytesWithProxy(
            url: String,
            incognito: Boolean,
            imageDocumentUrl: String?,
            imageReferrerPolicy: String,
            maxBytes: Int,
            bypassCache: Boolean,
        ): Pair<ByteArray, String>? = null
    }

    @Test
    fun pageLoadTrackerRecordsLoadsProgressSecurityErrorsAndAdBlockBatching() = runTest {
        var clock = 1_000L
        val tab = BrowserTabState(id = "tab-1", profileId = "default", url = "about:blank", title = "Blank")
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tab), activeTabId = "tab-1"))
        val tracker = PageLoadTracker(state, FakeProxyPort(), this, clockMs = { clock })

        tracker.beginOrUpdatePageLoad("tab-1", "http://plain.example/page", "Старт")
        assertNotNull(state.value.activePageLoads["tab-1"])
        assertFalse(state.value.tabs.single().isConnectionSecure)
        assertTrue(state.value.tabs.single().insecureConnectionWarning.orEmpty().contains("HTTP"))

        tracker.updateProgress("tab-1", 50)
        assertEquals(50, state.value.pageProgress)
        assertEquals("Loading HTML & resources", state.value.activePageLoads["tab-1"]?.stageLabel)

        tracker.recordAdsBlocked(
            listOf(BlockedTrackerEvent(id = "e1", domain = "tracker.example", url = "https://tracker.example/js", rule = "||tracker.example^", engine = "adguard", timestampMs = clock)),
            count = 3,
        )
        advanceTimeBy(800L)
        assertEquals(3, state.value.adBlockConfig.totalBlockedCount)
        assertEquals(3, state.value.activePageLoads["tab-1"]?.blockedCount)
        assertEquals(1, state.value.blockedEvents.size)

        tracker.updateSecurity("tab-1", isSecure = true, isException = false, host = "plain.example")
        assertFalse(state.value.tabs.single().isConnectionSecure)

        tracker.beginOrUpdatePageLoad("tab-1", "https://secure.example/page", "Старт")
        tracker.updateSecurity("tab-1", isSecure = true, isException = false, host = "secure.example")
        assertTrue(state.value.tabs.single().isConnectionSecure)

        tracker.finishPageLoad("tab-1")
        assertNull(state.value.activePageLoads["tab-1"])
        assertEquals(100, state.value.pageProgress)

        tracker.recordLoadError("tab-1", "http://plain.example/page", "Connection refused", isProxyError = true)
        assertEquals("Connection refused", state.value.tabs.single().lastLoadError)
        assertTrue(state.value.tabs.single().lastErrorIsProxy)
    }

    @Test
    fun readerArticleExtractorStripsBoilerplateDecodesEntitiesAndExtractsBlocks() {
        val html = """
            <html>
              <head><title>News &amp; Views &mdash; Daily</title></head>
              <body>
                <script>var ignored = "should not appear in reader output";</script>
                <nav><p>Navigation item repeated in header bar</p></nav>
                <h1>Main Headline For The Article</h1>
                <p>First real paragraph with&nbsp;enough length &quot;quoted&quot; here.</p>
                <p>Tiny</p>
                <footer><p>Copyright footer notice long enough to be caught</p></footer>
              </body>
            </html>
        """.trimIndent()

        val (title, blocks) = ReaderArticleExtractor.extractArticleBlocksFromHtml(html)
        assertEquals("News & Views — Daily", title)
        assertEquals(2, blocks.size)
        assertTrue(blocks[0].contains("Main Headline"))
        assertTrue(blocks[1].contains("\"quoted\""))
    }

    @Test
    fun siteImageCacheCodecEncodesDecodesValidatesExpiryAndMatchesHosts() {
        val encoded = SiteImageCacheCodec.encode("image/webp", byteArrayOf(1, 2, 3, 4), expiresAt = 20_000L)
        val valid = SiteImageCacheCodec.decode(encoded, nowMs = 10_000L)
        assertNotNull(valid)
        assertEquals("image/webp", valid?.first)
        assertEquals(4, valid?.second?.size)

        assertNull(SiteImageCacheCodec.decode(encoded, nowMs = 20_000L))
        assertNull(SiteImageCacheCodec.decode("text/plain\t99999\nabc".toByteArray(), nowMs = 1L))
        assertNull(SiteImageCacheCodec.decode(byteArrayOf(1, 2, 3), nowMs = 1L))

        val hosts = listOf("*.manga.example", "!blocked.manga.example")
        assertTrue(SiteImageCacheCodec.isHostEnabled("cdn.manga.example", hosts, defaultEnabled = false))
        assertFalse(SiteImageCacheCodec.isHostEnabled("blocked.manga.example", hosts, defaultEnabled = true))
        assertTrue(SiteImageCacheCodec.isHostEnabled("other.example", hosts, defaultEnabled = true))
        assertFalse(SiteImageCacheCodec.isHostEnabled("", hosts, defaultEnabled = true))
        assertTrue(SiteImageCacheCodec.cacheKey("https://cdn.example/a.png#frag") == SiteImageCacheCodec.cacheKey("https://cdn.example/a.png"))
    }

    @Test
    fun bug043DecodesEntitiesInSinglePassIncludingNumericAndAstralCodePoints() {
        assertEquals("&lt;tag&gt;", ReaderArticleExtractor.decodeHtmlEntities("&amp;lt;tag&amp;gt;"))
        assertEquals("© 🌿", ReaderArticleExtractor.decodeHtmlEntities("&#169; &#x1F33F;"))
        assertEquals("\uFFFD\uFFFD\uFFFD", ReaderArticleExtractor.decodeHtmlEntities("&#0;&#xD800;&#x110000;"))
        assertEquals("<tag>", ReaderArticleExtractor.decodeHtmlEntities("&lt;tag&gt;"))
    }

    @Test
    fun bug053And054PageProgressRemainsMonotonicAndSyncedPerTab() = runTest {
        val tabA = BrowserTabState(id = "A", profileId = "p1", url = "https://a.test")
        val tabB = BrowserTabState(id = "B", profileId = "p1", url = "https://b.test")
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tabA, tabB), activeTabId = "A"))
        val tracker = PageLoadTracker(state = state, proxyPort = FakeProxyPort(), scope = this, clockMs = { 1_000L })

        tracker.beginOrUpdatePageLoad("A", "https://a.test", "Load")
        tracker.updateProgress("A", 80)
        tracker.updateProgress("A", 30)
        assertEquals(80, state.value.activePageLoads["A"]?.progress)
        assertEquals(80, state.value.pageProgress)
        assertEquals(80, state.value.tabPageProgress["A"])

        // Switching to B and finishing A clears A's progress cleanly
        state.update { it.copy(activeTabId = "B", pageProgress = 100) }
        tracker.finishPageLoad("A")
        assertEquals(100, state.value.pageProgress)
        assertNull(state.value.tabPageProgress["A"])
        assertNull(state.value.activePageLoads["A"])
    }

    @Test
    fun beginOrUpdatePageLoadPreservesReaderModeForSameBaseUrlAndClearsOnDifferentUrl() = runTest {
        val article = ReaderArticleContent(title = "Article", url = "https://a.test/post", blocks = listOf("Body"))
        val tab = BrowserTabState(id = "A", profileId = "p1", url = "https://a.test/post", readerMode = true)
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(tab),
                activeTabId = "A",
                readerArticlesByTab = mapOf("A" to article),
            ),
        )
        val tracker = PageLoadTracker(state = state, proxyPort = FakeProxyPort(), scope = this, clockMs = { 1_000L })

        tracker.beginOrUpdatePageLoad("A", "https://a.test/post#section-1", "Load")
        assertTrue(state.value.tabs.first { it.id == "A" }.readerMode)
        assertEquals(article, state.value.readerArticlesByTab["A"])

        tracker.beginOrUpdatePageLoad("A", "https://a.test/other", "Load")
        assertFalse(state.value.tabs.first { it.id == "A" }.readerMode)
        assertNull(state.value.readerArticlesByTab["A"])
    }
}
