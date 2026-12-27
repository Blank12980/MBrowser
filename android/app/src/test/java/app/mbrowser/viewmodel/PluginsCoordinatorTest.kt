package app.mbrowser.viewmodel

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.BundledPluginCatalogEntry
import app.mbrowser.data.ProxyProfile
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.ProxyHttpGetResponse
import app.mbrowser.rust.PluginPackageInspectionDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PluginsCoordinatorTest {
    private class NoopCommandPorts : PluginCommandPorts {
        override fun notify(message: String) = Unit
        override fun openTab(url: String, incognito: Boolean) = Unit
        override fun navigateTab(tabId: String, url: String, replaceHistory: Boolean) = Unit
        override fun closeTab(tabId: String) = Unit
        override fun reloadActiveTab() = Unit
        override fun addBookmark(title: String, url: String, folder: String) = Unit
        override fun removeBookmark(url: String) = Unit
        override fun updateSetting(key: String, value: String) = Unit
        override fun addAdblockRules(rules: List<String>) = Unit
        override fun setSiteZoom(host: String, zoomPct: Int) = Unit
        override fun triggerTranslatePage(targetLang: String) = Unit
        override fun toggleReaderMode() = Unit
        override fun startDownload(url: String, filenameHint: String, sourceTab: BrowserTabState?) = Unit
        override fun canRunJsForPlugin(pluginId: String, incognito: Boolean): Boolean = false
    }

    private class FakeProxyPort(private val statusCode: Int = 404) : ProxyResolutionPort {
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
        ): ProxyHttpGetResponse = ProxyHttpGetResponse(
            statusCode = statusCode,
            finalUrl = url,
            headers = emptyMap(),
            bodyBytes = ByteArray(0),
        )
    }

    @Test
    fun initRefreshLifecycleAndHookFallbacksWorkWithoutNativeLib() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tab = BrowserTabState(id = "t1", profileId = "default", url = "https://example.org", title = "Example")
        val stateHolder = UiStateHolder(MBrowserUiState(tabs = listOf(tab), activeTabId = "t1"))
        val exec = PluginCommandExecutor(stateHolder, null, NoopCommandPorts())
        var syncCount = 0
        val coord = PluginsCoordinator(
            appContext = app,
            state = stateHolder,
            proxyPort = FakeProxyPort(),
            commandExecutor = exec,
            onSyncEngineConfig = { syncCount++ },
            scope = CoroutineScope(dispatcher),
            ioDispatcher = dispatcher,
        )

        val pluginsDir = File(app.filesDir, "plugins-test").apply { mkdirs() }
        coord.initForProfile("default", pluginsDir.absolutePath, syncConfig = true)
        assertEquals(1, syncCount)
        assertTrue(coord.uiContributions.menuItems.isEmpty())
        assertFalse(coord.canRunPlugin("missing-plugin"))

        coord.initForProfile("default", pluginsDir.absolutePath, syncConfig = false)
        assertEquals(1, syncCount)

        coord.refresh()
        advanceUntilIdle()
        assertEquals(2, syncCount)

        var navigated = false
        coord.openPluginDetail("p1") { navigated = true }
        advanceUntilIdle()
        assertTrue(navigated)
        assertEquals("p1", coord.pluginsState.value.selectedPluginId)

        // All fast-path hooks safely pass through when no native hook mask bits are active
        val nav = coord.interceptNavigation("https://example.org", "t1", incognito = false)
        assertFalse(nav.handled)
        coord.onPageEvent("loaded", "t1", "https://example.org", "Example", incognito = false)
        coord.onTabEvent("activated", "t1", "https://example.org", "Example", incognito = false)
        val dl = coord.interceptDownload("https://example.org/f.zip", "f.zip", "https://example.org", false)
        assertFalse(dl.blocked)
        assertEquals("hello", coord.hookDocumentText("article", "T", "https://example.org", "hello", false))
        val blocks = listOf("b1" to "Hello")
        assertEquals(blocks, coord.hookTranslateBlocks("pre", "ru", "https://example.org", blocks, false))
        assertEquals(blocks, coord.hookTranslateBlocks("pre", "ru", "https://example.org", blocks, true))

        // Dismiss/confirm with no pending install
        coord.dismissPendingInstall()
        coord.confirmInstall(emptyList(), allowIncognito = false)
        assertNull(coord.pluginsState.value.pendingInstall)

        // Mutations gracefully handle missing native runtime / non-existent IDs
        coord.setEnabled("missing", true)
        coord.setAllowIncognito("missing", true)
        coord.setPriority("missing", 5)
        coord.toggleCapability("missing", "storage.kv", true)
        coord.updateSettings("missing", JsonObject(mapOf("k" to JsonPrimitive("v"))))
        coord.resetFaults("missing")
        coord.clearStorage("missing")
        coord.uninstall("missing")
        coord.dispatchUiAction("missing", "act")
        advanceUntilIdle()

        // Invalid install sources surface error states cleanly
        coord.inspectBundled(
            BundledPluginCatalogEntry(
                id = "missing-pack",
                name = "Missing",
                version = "1.0.0",
                description = "Desc",
                assetFile = "plugins/does-not-exist.mbplugin",
            ),
        )
        advanceUntilIdle()
        assertFalse(coord.pluginsState.value.isBusy)
        assertTrue(coord.pluginsState.value.errorMessage != null)

        coord.inspectLocalUri(Uri.fromFile(File(app.filesDir, "missing.mbplugin")))
        advanceUntilIdle()
        assertTrue(coord.pluginsState.value.errorMessage != null)

        coord.inspectRemoteUrl("https://example.org/plugin.mbplugin", expectedSha256 = null)
        advanceUntilIdle()
        assertTrue(coord.pluginsState.value.errorMessage != null)
    }

    @Test
    fun pendingPluginInstallEqualityUsesInspectionAndSourceLabel() {
        val dto = PluginPackageInspectionDto(valid = false, error = "bad")
        val a = PendingPluginInstall(byteArrayOf(1), dto, "Local")
        val b = PendingPluginInstall(byteArrayOf(2), dto, "Local")
        val c = PendingPluginInstall(byteArrayOf(1), dto, "Remote")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
    }
}
