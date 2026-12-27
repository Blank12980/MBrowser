package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ContentPermissionPromptState
import app.mbrowser.data.DefaultData
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.rust.CleanUrlResultDto
import app.mbrowser.rust.ProxyTestResultDto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class PrivacyProxyCoordinatorTest {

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

    private class FakeEnginePort : PrivacyEnginePort {
        var syncConfigCalls = 0
        var syncTransportCalls = 0
        var reloadCalls = 0
        val epochReasons = mutableListOf<String>()
        var toggledIncognitoTabId: String? = null
        var lastCopied: Pair<String, String>? = null
        var updatedBudgets: Pair<Long, Long>? = null
        var nextProxyResult = ProxyTestResultDto(reachable = true, latencyMs = 42L)
        var nextCleanUrlResult = CleanUrlResultDto(cleanUrl = "https://example.com/item", removedParams = listOf("utm_source"))
        var pendingPermResult: Boolean? = null

        override fun syncEngineConfig() { syncConfigCalls++ }
        override fun syncBrowserTransport(state: MBrowserUiState) { syncTransportCalls++ }
        override fun reloadActivePage() { reloadCalls++ }
        override fun bumpNetworkEpoch(reason: String) { epochReasons += reason }
        override fun toggleIncognitoProxy(tabId: String) { toggledIncognitoTabId = tabId }
        override fun copyToClipboard(label: String, text: String) { lastCopied = label to text }
        override fun updateCacheBudgets(maxCacheBytes: Long, perSiteQuotaBytes: Long) {
            updatedBudgets = maxCacheBytes to perSiteQuotaBytes
        }
        override fun testProxy(uri: String): ProxyTestResultDto = nextProxyResult
        override fun cleanUrl(rawUrl: String, isIncognito: Boolean): CleanUrlResultDto = nextCleanUrlResult
        override fun consumePendingContentPermissionCallback(): ((Boolean) -> Unit)? = { granted ->
            pendingPermResult = granted
        }
    }

    private fun build(
        state: UiStateHolder,
        scope: TestScope,
        engine: FakeEnginePort = FakeEnginePort(),
    ): Pair<PrivacyProxyCoordinator, FakeEnginePort> {
        val coord = PrivacyProxyCoordinator(
            state = state,
            persistence = FakePersistence(),
            enginePort = engine,
            scope = scope,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
        )
        return coord to engine
    }

    @Test
    fun savingALinkDoesNotNavigateAndKeepsTheExactSubdomain() = runTest {
        val state = UiStateHolder()
        val (privacy, engine) = build(state, this)
        privacy.proxyCurrentSite("M.Target.example.", "socks-nl", null, "", 0, "", "", true, reloadCurrentPage = false)
        assertEquals("m.target.example", state.value.siteProxyRules.single().domainPattern)
        assertNull(privacy.resolveEffectiveProxyForUrl("https://target.example", state = state.value))
        assertEquals(0, engine.reloadCalls)
        privacy.proxyCurrentSite("m.target.example", null, ProxyProtocol.HTTP, "proxy.example", 65536, "", "", true, false)
        assertEquals("socks-nl", state.value.siteProxyRules.single().proxyProfileId)
        privacy.proxyCurrentSite("m.target.example", null, null, "", 0, "", "", true, false)
        assertTrue(state.value.siteProxyRules.isEmpty())
        assertEquals(0, engine.reloadCalls)

        privacy.addSiteProxyRule("пример.рф", "socks-nl", true)
        state.update { it.copy(siteProxyRules = listOf(SiteProxyRule("legacy", "пример.рф", "socks-nl"))) }
        privacy.proxyCurrentSite("xn--e1afmkfd.xn--p1ai", "http-edge", null, "", 0, "", "", false, false)
        assertEquals(1, state.value.siteProxyRules.size)
        assertEquals("http-edge", state.value.siteProxyRules.single().proxyProfileId)
        privacy.proxyCurrentSite("пример.рф", null, null, "", 0, "", "", true, false)
        assertTrue(state.value.siteProxyRules.isEmpty())
    }

    @Test
    fun killSwitchIsProfileScopedAndHonorsExplicitDirectRules() = runTest {
        val state = UiStateHolder(MBrowserUiState(globalProxyId = "missing"))
        val (privacy, engine) = build(state, this)
        assertTrue(state.value.proxyKillSwitch)
        assertNull(privacy.resolveOcrJavaProxy("https://ocr.example/v1"))
        assertEquals(Proxy.NO_PROXY, privacy.resolveOcrJavaProxy("http://127.0.0.1:8000/v1"))
        privacy.addSiteProxyRule("public.example", "direct", true)
        val options = privacy.modelTransferOptions("https://public.example/file", state.value)
        assertEquals(Proxy.NO_PROXY, options.proxy)
        val checkRedirect = requireNotNull(options.checkDestination)
        assertTrue(runCatching { checkRedirect("https://other.example") }.exceptionOrNull() is java.io.IOException)
        privacy.setProxyKillSwitch(false)
        privacy.setProxyKillSwitch(false)
        assertFalse(state.value.proxyKillSwitch)
        assertEquals(2, engine.syncConfigCalls)
        assertEquals(Proxy.NO_PROXY, privacy.modelTransferOptions("https://other.example/file", state.value).proxy)
        assertTrue(PersistedProfileState().proxyKillSwitch)
    }

    @Test
    fun aMissingSiteProxyMustNotBecomeADirectDownload() = runTest {
        val st = MBrowserUiState(siteProxyRules = listOf(SiteProxyRule("r", "secure.example", "missing")))
        val (privacy, _) = build(UiStateHolder(st), this)
        val blocked = runCatching { privacy.modelTransferOptions("https://secure.example/file", st) }
        assertTrue(blocked.exceptionOrNull() is java.io.IOException)
        assertEquals(Proxy.NO_PROXY, privacy.modelTransferOptions("https://public.example/file", st).proxy)
    }

    @Test
    fun privateOptOutAndProtectedDocumentResourcesAgreeWithGecko() = runTest {
        val st = MBrowserUiState(
            globalProxyId = "http-edge",
            siteProxyRules = listOf(SiteProxyRule("r", "*.secure.example", "socks-nl")),
        )
        val (privacy, _) = build(UiStateHolder(st), this)
        assertNull(privacy.resolveEffectiveProxyForUrl("https://normal.example", true, privateProxyEnabled = false, state = st))
        assertEquals("socks-nl", privacy.resolveEffectiveProxyForUrl(
            "https://cdn.example/asset", documentUrl = "https://secure.example./page", state = st,
        )?.id)
    }

    @Test
    fun proxyPrecedenceResolvesSiteRuleThenIncognitoThenGlobal() = runTest {
        val socks = ProxyProfile(id = "socks-1", name = "NL", protocol = ProxyProtocol.SOCKS5, host = "127.0.0.1", port = 1080)
        val http = ProxyProfile(id = "http-1", name = "DE", protocol = ProxyProtocol.HTTP, host = "10.0.0.2", port = 8080)
        val direct = ProxyProfile(id = "direct", name = "Direct", protocol = ProxyProtocol.DIRECT, host = "", port = 0)
        val state = UiStateHolder(
            MBrowserUiState(
                proxyProfiles = listOf(direct, socks, http),
                globalProxyId = "direct",
                incognitoDefaultProxyId = "socks-1",
                siteProxyRules = listOf(SiteProxyRule(id = "r1", domainPattern = "*.blocked.example", proxyProfileId = "http-1")),
            ),
        )
        val (privacy, _) = build(state, this)

        assertEquals("http-1", privacy.resolveEffectiveProxyForUrl("https://sub.blocked.example/path", state = state.value)?.id)
        assertNull(privacy.resolveEffectiveProxyForUrl("https://normal.example", state = state.value))
        assertEquals("socks-1", privacy.resolveEffectiveProxyForUrl("https://normal.example", incognito = true, privateProxyEnabled = true, state = state.value)?.id)

        privacy.setGlobalProxy("socks-1")
        assertTrue(state.value.activeProxyRoute().required)
        assertTrue(privacy.toggleQuickProxyForActiveContext())
        assertEquals("direct", state.value.globalProxyId)
        assertTrue(privacy.toggleQuickProxyForActiveContext())
        assertEquals("socks-1", state.value.globalProxyId)
    }

    @Test
    fun adBlockProxyTestingAndSiteRulesUpdateAndSyncEngine() = runTest {
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://site.example/page", title = "Site")
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tab), activeTabId = "t1"))
        val (privacy, engine) = build(state, this)

        privacy.addCustomAdBlockRule("||ads.example^")
        assertTrue(state.value.adBlockConfig.customRules.contains("||ads.example^"))

        val added = privacy.addProxyProfile("Work SOCKS", ProxyProtocol.SOCKS5, "127.0.0.1", 9050, "", "", "se")
        assertEquals("SE", added.countryCode)
        privacy.testProxyProfile(added.id)
        advanceUntilIdle()
        assertEquals("Verified", state.value.proxyProfiles.first { it.id == added.id }.testStatus)
        assertEquals("Proxy responded · 42 ms", state.value.statusBanner)

        privacy.proxyCurrentSite(
            domainPattern = "site.example",
            proxyProfileId = added.id,
            newProtocol = null,
            newHost = "",
            newPort = 0,
            newUser = "",
            newPass = "",
            proxyAllSubresources = false,
        )
        assertEquals(1, state.value.siteProxyRules.size)
        assertTrue(engine.epochReasons.isNotEmpty() || engine.syncConfigCalls >= 1)

        val ruleId = state.value.siteProxyRules.single().id
        privacy.toggleSiteProxyRule(ruleId)
        assertFalse(state.value.siteProxyRules.single().enabled)
        privacy.removeSiteProxyRule(ruleId)
        assertTrue(state.value.siteProxyRules.isEmpty())
    }

    @Test
    fun dohCleanUrlPermissionsAndOcrProxyResolution() = runTest {
        val socks = ProxyProfile(id = "socks-ocr", name = "OCR Proxy", protocol = ProxyProtocol.SOCKS5, host = "127.0.0.1", port = 1088)
        val state = UiStateHolder(MBrowserUiState(proxyProfiles = DefaultData.defaultProxyProfiles + socks, globalProxyId = "socks-ocr"))
        val (privacy, engine) = build(state, this)

        assertFalse(privacy.updateBrowserDohResolver("http://insecure.example/dns-query"))
        assertTrue(privacy.updateBrowserDohResolver("https://dns.quad9.net/dns-query"))
        assertEquals("https://dns.quad9.net/dns-query", state.value.concurrencySettings.browserDohResolver)
        assertTrue(engine.syncTransportCalls >= 1)

        val javaProxy = privacy.resolveOcrJavaProxy("https://ocr.example/v1")
        assertEquals(Proxy.Type.SOCKS, javaProxy?.type())

        privacy.setSitePermission("camera.example") { copy(camera = true) }
        assertTrue(state.value.sitePermissions.single { it.host == "camera.example" }.camera)
        state.update {
            it.copy(pendingContentPermission = ContentPermissionPromptState("cp-1", "camera.example", 0, "Media", "Detail"))
        }
        privacy.respondToContentPermission(true)
        assertEquals(true, engine.pendingPermResult)
        privacy.resetSitePermissions("camera.example")
        assertTrue(state.value.sitePermissions.none { it.host == "camera.example" })

        privacy.copyCleanLink("https://example.com/item?utm_source=x", stripTracking = true)
        assertEquals("https://example.com/item", engine.lastCopied?.second)
        privacy.openCleanLinkPreview("https://example.com/item?utm_source=x", "Item")
        assertNotNull(state.value.cleanLinkPreview)
        privacy.dismissCleanLinkPreview()
        assertNull(state.value.cleanLinkPreview)
    }

    @Test
    fun bug078And080SanitizeAutoSleepAndPreserveTogglesOnResetLimits() = runTest {
        val state = UiStateHolder(MBrowserUiState())
        val (privacy, _) = build(state, this)

        privacy.updateConcurrency {
            copy(
                autoSleepTabsMinutes = 0,
                maxParallelAiRequests = 12,
                modelDownloadsUnmeteredOnly = true,
                enableFallbackModel = false,
                imageCompressionEnabled = false,
                browserHttp3Experiment = true,
                browserDohResolver = "https://dns.example/dns-query",
            )
        }
        assertEquals(1, state.value.concurrencySettings.autoSleepTabsMinutes)

        privacy.resetConcurrencyToRecommended()
        val after = state.value.concurrencySettings
        assertEquals(4, after.maxParallelAiRequests)
        assertEquals(5, after.autoSleepTabsMinutes)
        assertTrue(after.modelDownloadsUnmeteredOnly)
        assertFalse(after.enableFallbackModel)
        assertFalse(after.imageCompressionEnabled)
        assertTrue(after.browserHttp3Experiment)
        assertEquals("https://dns.example/dns-query", after.browserDohResolver)
    }
}
