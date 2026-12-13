package app.mbrowser.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.TabPreviewStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BiometricLockSessionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        var persistCount = 0
        override fun persistActiveProfile(immediate: Boolean) { persistCount++ }
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private val stubProxy = object : ProxyResolutionPort {
        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null
        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options =
            HttpFileTransfer.Options()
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
    fun lockAllOnBackgroundClearsSensitiveSessionFlagsAndManagesSiteZoomAndColdStartQueue() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        var ready = false
        var sharedUrlOpened: String? = null
        val state = UiStateHolder(
            MBrowserUiState(
                customization = CustomizationConfig(biometricLockPasswords = true, biometricLockIncognito = true),
            ),
        )
        val coord = BrowserIntegrationCoordinator(
            state = state,
            persistence = FakePersistence(),
            proxyPort = stubProxy,
            deps = IntegrationPlatformDeps(
                appContext = context,
                repo = MBrowserRepository(context),
                geckoEngine = MBrowserGeckoEngine(context),
                subscriptionStore = AdBlockSubscriptionStore(tempFolder.newFolder("sub")),
                tabPreviews = TabPreviewStore(tempFolder.newFolder("prev")),
                isReady = { ready },
            ),
            hooks = object : IntegrationActionHooks {
                override fun updateCustomization(block: CustomizationConfig.() -> CustomizationConfig) = Unit
                override fun syncEngineConfig() = Unit
                override fun updateAdBlock(block: AdBlockConfig.() -> AdBlockConfig) = Unit
                override fun upsertDownload(entry: DownloadTaskEntry) = Unit
                override fun openPdfFile(file: File, title: String) = Unit
                override fun openExternalUrl(url: String, incognito: Boolean?) { sharedUrlOpened = url }
                override fun createIncognitoTab() = Unit
                override fun openAssistantWithPrompt(prompt: String, openSheet: Boolean) = Unit
                override fun navigateScreen(screen: MBrowserScreen) = Unit
            },
            scope = TestScope(StandardTestDispatcher(testScheduler)),
        )

        coord.lockAllOnBackground()
        assertFalse(coord.biometricState.value.passwordsUnlocked)
        assertFalse(coord.biometricState.value.incognitoUnlocked)

        coord.setSiteZoom("News.Example.ORG", 130)
        assertEquals(130, coord.zoomForHost("news.example.org"))
        coord.stepSiteZoom("news.example.org", 100)
        assertEquals(200, coord.zoomForHost("news.example.org"))
        coord.resetSiteZoom("news.example.org")
        assertEquals(100, coord.zoomForHost("news.example.org"))

        // Cold-start share intent is queued until ready == true
        coord.handleSharedText("Check this https://example.org/post")
        assertEquals(null, sharedUrlOpened)
        ready = true
        coord.runPendingStartupAction()
        assertEquals("https://example.org/post", sharedUrlOpened)
    }
}
