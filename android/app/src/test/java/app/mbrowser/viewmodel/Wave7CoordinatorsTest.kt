package app.mbrowser.viewmodel

import android.app.Activity
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DefaultData
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.BiometricAvailability
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.ProxyHttpGetResponse
import app.mbrowser.engine.TabPreviewStore
import app.mbrowser.engine.agent.OfflineAction
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.rust.CleanUrlResultDto
import app.mbrowser.rust.ProxyTestResultDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class Wave7CoordinatorsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        override fun persistActiveProfile(immediate: Boolean) = Unit
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState =
            PersistedProfileState(tabs = emptyList())
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class FakeProxyPort : ProxyResolutionPort {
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

        override fun fetchHttpGetWithProxy(
            url: String,
            headers: Map<String, String>,
            incognito: Boolean,
            maxBytes: Int,
        ): ProxyHttpGetResponse = ProxyHttpGetResponse(200, url, emptyMap(), ByteArray(0))
    }

    private class NoopAgentSettingsHooks : AgentSettingsHooks {
        override fun updateCustomization(update: CustomizationConfig.() -> CustomizationConfig) = Unit
        override fun updateReaderPreferences(update: ReaderPreferences.() -> ReaderPreferences) = Unit
        override fun restoreChrome() = Unit
        override fun syncEngineConfig() = Unit
    }

    private class NoopPrivacyEnginePort : PrivacyEnginePort {
        override fun syncEngineConfig() = Unit
        override fun syncBrowserTransport(state: MBrowserUiState) = Unit
        override fun reloadActivePage() = Unit
        override fun bumpNetworkEpoch(reason: String) = Unit
        override fun toggleIncognitoProxy(tabId: String) = Unit
        override fun copyToClipboard(label: String, text: String) = Unit
        override fun updateCacheBudgets(maxCacheBytes: Long, perSiteQuotaBytes: Long) = Unit
        override fun testProxy(uri: String): ProxyTestResultDto = ProxyTestResultDto(false, 0, "")
        override fun cleanUrl(rawUrl: String, isIncognito: Boolean): CleanUrlResultDto =
            CleanUrlResultDto(rawUrl, emptyList())
        override fun consumePendingContentPermissionCallback(): ((Boolean) -> Unit)? = null
        override fun setIncognitoSitePermission(
            originKey: String,
            update: SitePermissionEntry.() -> SitePermissionEntry,
        ) = Unit
    }

    @Test
    fun systemPickerSuppressionKeepsPasswordsUnlockedOnceWhileLockingIncognito() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val state = UiStateHolder(
                MBrowserUiState(
                    tabs = listOf(BrowserTabState(id = "t1", profileId = "default", incognito = true)),
                    activeTabId = "t1",
                    customization = CustomizationConfig(biometricLockPasswords = true, biometricLockIncognito = true),
                ),
            )
            val coordinator = BrowserIntegrationCoordinator(
                state = state,
                persistence = FakePersistence(),
                proxyPort = FakeProxyPort(),
                deps = IntegrationPlatformDeps(
                    appContext = app,
                    repo = MBrowserRepository(app),
                    geckoEngine = MBrowserGeckoEngine(app),
                    subscriptionStore = AdBlockSubscriptionStore(tempFolder.newFolder("adblock")),
                    tabPreviews = TabPreviewStore(tempFolder.newFolder("previews")),
                    biometricAvailability = { BiometricAvailability.AVAILABLE },
                    biometricAuthenticate = { _, _, _, onOk, _ -> onOk() },
                ),
                hooks = object : IntegrationActionHooks {
                    override fun updateCustomization(block: CustomizationConfig.() -> CustomizationConfig) = Unit
                    override fun syncEngineConfig() = Unit
                    override fun updateAdBlock(block: app.mbrowser.data.AdBlockConfig.() -> app.mbrowser.data.AdBlockConfig) = Unit
                    override fun upsertDownload(entry: DownloadTaskEntry) = Unit
                    override fun openPdfFile(file: File, title: String) = Unit
                    override fun openExternalUrl(url: String, incognito: Boolean?) = Unit
                    override fun createIncognitoTab() = Unit
                    override fun openAssistantWithPrompt(prompt: String, openSheet: Boolean) = Unit
                    override fun navigateScreen(screen: MBrowserScreen) = Unit
                },
                scope = scope,
            )
            coordinator.unlockPasswords(Activity())
            coordinator.unlockIncognito(Activity())
            assertTrue(coordinator.biometricState.value.passwordsUnlocked)
            assertTrue(coordinator.biometricState.value.incognitoUnlocked)

            coordinator.suppressNextBackgroundLockForSystemPicker()
            coordinator.lockAllOnBackground()
            assertTrue(coordinator.biometricState.value.passwordsUnlocked)
            assertFalse(coordinator.biometricState.value.incognitoUnlocked)

            // Single-shot: next background lock clears passwordsUnlocked
            coordinator.lockAllOnBackground()
            assertFalse(coordinator.biometricState.value.passwordsUnlocked)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun agentPatchRejectsNullTabIdAndAwaitApprovalPropagatesCancellation() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tab = BrowserTabState(id = "tab-1", profileId = "default", url = "https://example.org/")
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tab), activeTabId = tab.id, showNewTabHome = false))
        val handler = AgentActionsHandler(state, MBrowserGeckoEngine(app), NoopAgentSettingsHooks())

        val nullTabMsg = AgentChatMessage(
            id = "m-null",
            isUser = false,
            text = "patch",
            domPatchCss = "#a { display: none; }",
            patchTabId = null,
            patchPageUrl = tab.url,
        )
        handler.applyOrUndoAgentPatch(nullTabMsg, remove = false)
        assertEquals(app.getString(R.string.agent_patch_open_target_page), state.value.statusBanner)

        val deferred = async(Dispatchers.Default) {
            handler.awaitAgentApproval(
                request = AgentConfirmation(id = "req-1", title = "Confirm?", detail = "https://a.test"),
                job = kotlin.coroutines.coroutineContext[Job]!!,
            )
        }
        deferred.cancel()
        var sawCancel = false
        try {
            deferred.await()
        } catch (_: CancellationException) {
            sawCancel = true
        }
        assertTrue(sawCancel)
    }

    @Test
    fun torDisableRestoresPreviousKillSwitchAndFingerprint() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val origFp = FingerprintConfig(canvasNoise = false, audioContextNoise = false, webrtcPolicy = "default")
            val state = UiStateHolder(
                MBrowserUiState(
                    globalProxyId = "direct",
                    proxyKillSwitch = false,
                    fingerprintConfig = origFp,
                ),
            )
            val tor = TorTransportCoordinator(app, state, FakePersistence(), NoopPrivacyEnginePort(), scope)
            tor.enableTorMode(incognitoOnly = false)
            assertEquals(DefaultData.TOR_ORBOT_PROXY_ID, state.value.globalProxyId)
            assertTrue(state.value.proxyKillSwitch)

            tor.disableTorMode()
            assertEquals("direct", state.value.globalProxyId)
            assertFalse(state.value.proxyKillSwitch)
            assertEquals(origFp, state.value.fingerprintConfig)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun restoreFileDownloadRejectsTruncatedAndUnknownSizeFiles() {
        val dlDir = tempFolder.newFolder("downloads")
        val id = "dl-trunc"
        val partial = File(File(dlDir, id).apply { mkdirs() }, "file.bin").apply { writeBytes(ByteArray(10)) }
        val mgr = DownloadManagerEngine(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            downloadsDir = dlDir,
            onUpdate = { _ -> },
        )
        val truncated = DownloadTaskEntry(
            id = id,
            filename = "file.bin",
            sourceUrl = "https://example.org/file.bin",
            localPath = partial.absolutePath,
            totalBytes = 100L,
            completed = false,
        )
        val unknownSize = truncated.copy(totalBytes = 0L)
        assertFalse(restoreFileDownloadHelper(truncated, mgr).completed)
        assertFalse(restoreFileDownloadHelper(unknownSize, mgr).completed)
        assertTrue(restoreFileDownloadHelper(truncated.copy(totalBytes = 10L), mgr).completed)
    }

    @Test
    fun pointMediaExportProducesUniqueBlobTabUrls() {
        val a = PointMediaExportHelper.buildOpenBlobTabState("tab-a", "default", false)
        val b = PointMediaExportHelper.buildOpenBlobTabState("tab-b", "default", false)
        assertTrue(a.url.startsWith("archive://blob_"))
        assertTrue(b.url.startsWith("archive://blob_"))
        assertTrue(a.url != b.url)
    }

    @Test
    fun offlineAgentToolExecutorUsesFreshStateProxyRouteForTargetUrl() = runBlocking {
        val proxy = ProxyProfile(id = "p1", name = "P1", protocol = ProxyProtocol.HTTP, host = "127.0.0.1", port = 8080)
        val tab = BrowserTabState(id = "t1", profileId = "default", incognito = false)
        val initial = MBrowserUiState(
            tabs = listOf(tab),
            activeTabId = tab.id,
            proxyProfiles = listOf(proxy),
            globalProxyId = "direct",
            proxyKillSwitch = false,
        )
        val routed = initial.copy(
            siteProxyRules = listOf(SiteProxyRule(id = "r1", domainPattern = "routed.example", proxyProfileId = "p1", enabled = true)),
        )
        var calls = 0
        var freshReads = 0
        val noHooks = object : OfflineAgentNavHooks {
            override fun createTab(incognito: Boolean) = Unit
            override fun selectTab(tabId: String) = Unit
            override fun closeTab(tabId: String) = Unit
            override fun browserBack() = Unit
            override fun goForward(tabId: String) = Unit
            override fun openHistoryScreen() = Unit
            override fun openOfflineReadingItem(item: ReadingListEntry) = Unit
            override fun startDownload(url: String) = Unit
            override fun navigateToUrl(url: String, replaceHistory: Boolean) { calls++ }
        }
        val res = OfflineAgentToolExecutor.executeNetworkAction(
            action = OfflineAction.NAVIGATE,
            curState = initial,
            origin = tab,
            query = "https://routed.example/page",
            sensitiveReadOccurred = false,
            navHooks = noHooks,
            domAction = { null },
            approve = { _, _ -> true },
            changed = OfflineObservation("changed", false),
            freshState = {
                freshReads++
                routed
            },
        )
        assertEquals(1, freshReads)
        assertEquals(1, calls)
        assertTrue(res.terminal)
    }
}
