package app.mbrowser.viewmodel

import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.agent.OfflineAction
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAgentCoordinatorTest {
    private fun baseState(
        offlineOnly: Boolean = false,
        pipeline: TranslationPipelineMode = TranslationPipelineMode.HYBRID,
        engine: TranslationEngineKind = TranslationEngineKind.LEGACY,
    ): MBrowserUiState = MBrowserUiState(
        tabs = listOf(BrowserTabState(id = "tab-1", profileId = "profile-personal", title = "Demo", url = "https://example.org")),
        activeTabId = "tab-1",
        bookmarks = listOf(
            BookmarkEntry(id = "b1", title = "Android Docs", url = "https://developer.android.com", folder = "Dev", tags = listOf("kotlin")),
            BookmarkEntry(id = "b2", title = "Weather", url = "https://meteo.example", folder = "Daily"),
        ),
        libraryBooks = listOf(
            LibraryBookEntry(id = "lib-1", title = "Остров сокровищ", author = "Стивенсон", filename = "island.epub", format = "EPUB", localPath = "/tmp/island.epub"),
        ),
        localDocument = LocalDocumentSource(name = "sample.epub", path = "/tmp/sample.epub"),
        translationSettings = TranslationSettings(offlineOnly = offlineOnly, pipelineMode = pipeline, nativeEngine = engine),
    )

    @Test
    fun bookmarksSearchAndWildcardReturnExpectedEntries() = runTest {
        val hooks = RecordingNavHooks()
        val allObs = OfflineAgentToolExecutor.execute(OfflineAction.BOOKMARKS, "*", baseState(), hooks) { _, _ -> true }
        assertTrue(allObs.text.contains("Android Docs"))
        assertTrue(allObs.text.contains("Weather"))
        assertFalse(allObs.terminal)

        val kotlinObs = OfflineAgentToolExecutor.execute(OfflineAction.BOOKMARKS, "kotlin", baseState(), hooks) { _, _ -> true }
        assertTrue(kotlinObs.text.contains("Android Docs"))
        assertFalse(kotlinObs.text.contains("Weather"))
    }

    @Test
    fun searchBookCombinesOpenBookAndLibraryFallback() = runTest {
        val hooks = RecordingNavHooks(searchResult = "Глава 2: …карта старого пирата…")
        val bookObs = OfflineAgentToolExecutor.execute(OfflineAction.SEARCH_BOOK, "пират", baseState(), hooks) { _, _ -> true }
        assertTrue(bookObs.text.contains("Глава 2"))

        val noHookHits = RecordingNavHooks(searchResult = null)
        val libObs = OfflineAgentToolExecutor.execute(OfflineAction.SEARCH_BOOK, "Стивенсон", baseState(), noHookHits) { _, _ -> true }
        assertTrue(libObs.text.contains("Остров сокровищ"))
        assertTrue(libObs.text.contains("EPUB"))
    }

    @Test
    fun summarizeDocumentHandlesActiveAndEmptyDocumentStates() = runTest {
        val hooksWithText = RecordingNavHooks(excerpt = "Первые строки текста книги")
        val ok = OfflineAgentToolExecutor.execute(OfflineAction.SUMMARIZE_DOCUMENT, "", baseState(), hooksWithText) { _, _ -> true }
        assertTrue(ok.text.contains("sample.epub"))
        assertTrue(ok.text.contains("Первые строки"))
        assertFalse(ok.terminal)

        val emptyHooks = RecordingNavHooks(excerpt = null)
        val missing = OfflineAgentToolExecutor.execute(OfflineAction.SUMMARIZE_DOCUMENT, "", baseState(), emptyHooks) { _, _ -> true }
        assertTrue(missing.terminal)
        assertTrue(missing.text.contains("нет открытого документа"))
    }

    @Test
    fun translatePageAndProxyRespectApprovalAndOfflineMode() = runTest {
        val hooks = RecordingNavHooks(proxyToggled = true)
        var asked = false
        val deniedTranslate = OfflineAgentToolExecutor.execute(OfflineAction.TRANSLATE_PAGE, "", baseState(), hooks) { _, _ ->
            asked = true
            false
        }
        assertTrue(asked)
        assertTrue(deniedTranslate.terminal)
        assertFalse(hooks.translatedCalled)

        asked = false
        val offlineTranslate = OfflineAgentToolExecutor.execute(
            OfflineAction.TRANSLATE_PAGE,
            "",
            baseState(offlineOnly = true),
            hooks,
        ) { _, _ ->
            asked = true
            false
        }
        assertFalse(asked)
        assertTrue(hooks.translatedCalled)
        assertTrue(offlineTranslate.terminal)

        val proxyDenied = OfflineAgentToolExecutor.execute(OfflineAction.TOGGLE_PROXY, "", baseState(), hooks) { _, _ -> false }
        assertTrue(proxyDenied.text.contains("отменено"))
        assertFalse(hooks.proxyToggleCalled)

        val proxyAllowed = OfflineAgentToolExecutor.execute(OfflineAction.TOGGLE_PROXY, "", baseState(), hooks) { _, _ -> true }
        assertTrue(hooks.proxyToggleCalled)
        assertTrue(proxyAllowed.text.contains("переключены"))

        OfflineAgentToolExecutor.execute(OfflineAction.READER_MODE, "", baseState(), hooks) { _, _ -> true }
        assertTrue(hooks.readerToggled)
    }

    private class RecordingNavHooks(
        private val excerpt: String? = null,
        private val searchResult: String? = null,
        private val proxyToggled: Boolean = false,
    ) : OfflineAgentNavHooks {
        var readerToggled = false
        var translatedCalled = false
        var proxyToggleCalled = false

        override fun createTab(incognito: Boolean) = Unit
        override fun selectTab(tabId: String) = Unit
        override fun closeTab(tabId: String) = Unit
        override fun browserBack() = Unit
        override fun goForward(tabId: String) = Unit
        override fun openHistoryScreen() = Unit
        override fun openOfflineReadingItem(item: app.mbrowser.data.ReadingListEntry) = Unit
        override fun startDownload(url: String) = Unit
        override fun navigateToUrl(url: String, replaceHistory: Boolean) = Unit
        override fun toggleReaderMode() {
            readerToggled = true
        }
        override fun translateActivePage() {
            translatedCalled = true
        }
        override fun toggleQuickProxy(): Boolean {
            proxyToggleCalled = true
            return proxyToggled
        }
        override suspend fun readActiveDocumentExcerpt(maxChars: Int): String? = excerpt
        override suspend fun searchBookContent(query: String, maxHits: Int): String? = searchResult
    }
}
