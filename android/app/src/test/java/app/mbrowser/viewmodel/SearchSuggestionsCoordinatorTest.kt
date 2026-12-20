package app.mbrowser.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.data.VaultStore
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.TabPreviewStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SearchSuggestionsCoordinatorTest {

    private class InMemoryVault : VaultStore {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun exportAllEntries(): Map<String, String> = map.toMap()
        override fun replaceAllEntries(entries: Map<String, String>) {
            map.clear()
            map.putAll(entries)
        }
    }

    @Test
    fun bug085And087UseSelectedEngineAndClearStaleSuggestionsImmediately() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engA = SearchEngineEntry(
            id = "a",
            name = "Engine A",
            urlTemplate = "https://a.example/?q={query}",
            suggestUrlTemplate = "https://a.example/suggest?q={query}",
        )
        val engB = SearchEngineEntry(
            id = "b",
            name = "Engine B",
            urlTemplate = "https://b.example/?q={query}",
            suggestUrlTemplate = "https://b.example/suggest?q={query}",
        )
        val state = UiStateHolder(
            MBrowserUiState(
                tabs = listOf(BrowserTabState(id = "t1", profileId = "p1", url = "https://a.example", incognito = false)),
                activeTabId = "t1",
                showNewTabHome = true,
                customization = CustomizationConfig(
                    searchEngines = listOf(engA, engB),
                    activeSearchEngineId = "a",
                    homeSearchEngineId = "b",
                    searchSuggestionsEnabled = true,
                ),
            ),
        )
        val requestedUrls = mutableListOf<String>()
        val proxyPort = object : ProxyResolutionPort {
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
            ): Pair<ByteArray, String> {
                requestedUrls += url
                val resp = if (url.startsWith("https://a.example")) {
                    """["kotlin", ["from-a"]]"""
                } else {
                    """["kotlin", ["from-b"]]"""
                }
                return resp.toByteArray() to "application/json"
            }
        }
        val persistence = object : ProfilePersistencePort {
            override var suppressPersistenceForPendingRestart: Boolean = false
            override fun persistActiveProfile(immediate: Boolean) = Unit
            override fun cancelPendingPersist() = Unit
            override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
            override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
            override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
            override fun deleteProfileFiles(profileId: String) = Unit
            override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
            override fun cacheDirectoryPath(profileId: String): String = ""
        }
        val hooks = object : IntegrationActionHooks {
            override fun updateCustomization(block: CustomizationConfig.() -> CustomizationConfig) = Unit
            override fun syncEngineConfig() = Unit
            override fun updateAdBlock(block: AdBlockConfig.() -> AdBlockConfig) = Unit
            override fun upsertDownload(entry: DownloadTaskEntry) = Unit
            override fun openPdfFile(file: File, title: String) = Unit
            override fun openExternalUrl(url: String, incognito: Boolean?) = Unit
            override fun createIncognitoTab() = Unit
            override fun openAssistantWithPrompt(prompt: String, openSheet: Boolean) = Unit
            override fun navigateScreen(screen: MBrowserScreen) = Unit
        }
        val coord = BrowserIntegrationCoordinator(
            state = state,
            persistence = persistence,
            proxyPort = proxyPort,
            deps = IntegrationPlatformDeps(
                appContext = app,
                repo = MBrowserRepository(app, InMemoryVault()),
                geckoEngine = MBrowserGeckoEngine(app),
                subscriptionStore = AdBlockSubscriptionStore(app.filesDir),
                tabPreviews = TabPreviewStore(app.cacheDir),
            ),
            hooks = hooks,
            scope = this,
            ioDispatcher = dispatcher,
        )

        // Default on home screen uses homeSearchEngine (engB)
        coord.onAddressQueryChanged("kotlin")
        advanceTimeBy(400L)
        runCurrent()
        assertEquals(listOf("from-b"), coord.searchSuggestions.value)
        assertTrue(requestedUrls.last().startsWith("https://b.example"))

        // Explicit engine override clears previous results immediately and fetches from engA
        coord.onAddressQueryChanged("kotlin", engineOverride = engA)
        assertTrue(coord.searchSuggestions.value.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf("from-a"), coord.searchSuggestions.value)
        assertTrue(requestedUrls.last().startsWith("https://a.example"))

        // Clear cancels stale queries cleanly
        coord.clearSearchSuggestions()
        assertTrue(coord.searchSuggestions.value.isEmpty())
    }
}
