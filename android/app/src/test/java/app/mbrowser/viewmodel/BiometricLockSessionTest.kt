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

    @Test
    fun disablingBiometricLockFailsClosedWhenTemporarilyUnavailableOrEnrollmentLost() = runTest {
        val context = ApplicationProvider.getApplicationContext<Application>()
        var availability = app.mbrowser.engine.BiometricAvailability.AVAILABLE
        var authShouldSucceed = true
        var authCalls = 0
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
                subscriptionStore = AdBlockSubscriptionStore(tempFolder.newFolder("sub2")),
                tabPreviews = TabPreviewStore(tempFolder.newFolder("prev2")),
                biometricAvailability = { availability },
                biometricAuthenticate = { _, _, _, onSuccess, onError ->
                    authCalls++
                    if (authShouldSucceed) onSuccess() else onError("Verification cancelled")
                },
            ),
            hooks = object : IntegrationActionHooks {
                override fun updateCustomization(block: CustomizationConfig.() -> CustomizationConfig) {
                    state.update { it.copy(customization = it.customization.block()) }
                }
                override fun syncEngineConfig() = Unit
                override fun updateAdBlock(block: AdBlockConfig.() -> AdBlockConfig) = Unit
                override fun upsertDownload(entry: DownloadTaskEntry) = Unit
                override fun openPdfFile(file: File, title: String) = Unit
                override fun openExternalUrl(url: String, incognito: Boolean?) = Unit
                override fun createIncognitoTab() = Unit
                override fun openAssistantWithPrompt(prompt: String, openSheet: Boolean) = Unit
                override fun navigateScreen(screen: MBrowserScreen) = Unit
            },
            scope = TestScope(StandardTestDispatcher(testScheduler)),
        )

        // HIGH-2: temporarily unavailable keeps both locks enabled and blocks unlock
        availability = app.mbrowser.engine.BiometricAvailability.TEMPORARILY_UNAVAILABLE
        coord.setBiometricLockPasswords(false)
        coord.setBiometricLockIncognito(false)
        assertEquals(true, state.value.customization.biometricLockPasswords)
        assertEquals(true, state.value.customization.biometricLockIncognito)
        coord.unlockPasswords(android.app.Activity())
        coord.unlockIncognito(android.app.Activity())
        assertFalse(coord.biometricState.value.passwordsUnlocked)
        assertFalse(coord.biometricState.value.incognitoUnlocked)

        // HIGH-2: enrollment lost also fails closed and blocks enabling/disabling/unlocking
        availability = app.mbrowser.engine.BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
        coord.setBiometricLockPasswords(false)
        coord.setBiometricLockIncognito(false)
        assertEquals(true, state.value.customization.biometricLockPasswords)
        assertEquals(true, state.value.customization.biometricLockIncognito)
        assertEquals(0, authCalls)

        // AVAILABLE with null activity or auth failure keeps lock enabled
        availability = app.mbrowser.engine.BiometricAvailability.AVAILABLE
        coord.setBiometricLockPasswords(false, activity = null)
        assertEquals(true, state.value.customization.biometricLockPasswords)
        authShouldSucceed = false
        coord.setBiometricLockPasswords(false, activity = android.app.Activity())
        assertEquals(true, state.value.customization.biometricLockPasswords)

        // AVAILABLE with auth success disables lock and clears unlock flag
        authShouldSucceed = true
        coord.unlockPasswords(android.app.Activity())
        assertEquals(true, coord.biometricState.value.passwordsUnlocked)
        coord.setBiometricLockPasswords(false, activity = android.app.Activity())
        assertFalse(state.value.customization.biometricLockPasswords)
        assertFalse(coord.biometricState.value.passwordsUnlocked)

        // Cannot re-enable when unavailable
        availability = app.mbrowser.engine.BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT
        coord.setBiometricLockPasswords(true)
        assertFalse(state.value.customization.biometricLockPasswords)
    }

    @Test
    fun shouldSuppressRootOverlaysGatesOverlaysOnlyWhileLockedInIncognito() {
        assertEquals(
            true,
            app.mbrowser.ui.shouldSuppressRootOverlays(
                activeTabIncognito = true,
                biometricLockIncognito = true,
                incognitoUnlocked = false,
            ),
        )
        assertFalse(
            app.mbrowser.ui.shouldSuppressRootOverlays(
                activeTabIncognito = true,
                biometricLockIncognito = true,
                incognitoUnlocked = true,
            ),
        )
        assertFalse(
            app.mbrowser.ui.shouldSuppressRootOverlays(
                activeTabIncognito = false,
                biometricLockIncognito = true,
                incognitoUnlocked = false,
            ),
        )
        assertFalse(
            app.mbrowser.ui.shouldSuppressRootOverlays(
                activeTabIncognito = true,
                biometricLockIncognito = false,
                incognitoUnlocked = false,
            ),
        )
    }
}
