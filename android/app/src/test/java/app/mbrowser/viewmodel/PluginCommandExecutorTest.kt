package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserTabState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginCommandExecutorTest {
    private class RecordingPorts : PluginCommandPorts {
        val navigated = mutableListOf<Triple<String, String, Boolean>>()
        val closed = mutableListOf<String>()
        val opened = mutableListOf<Pair<String, Boolean>>()
        val zoomed = mutableListOf<Pair<String, Int>>()
        val translated = mutableListOf<String>()
        val downloads = mutableListOf<Triple<String, String, String?>>()
        var bookmarksAdded = 0

        override fun notify(message: String) = Unit
        override fun openTab(url: String, incognito: Boolean) { opened += url to incognito }
        override fun navigateTab(tabId: String, url: String, replaceHistory: Boolean) {
            navigated += Triple(tabId, url, replaceHistory)
        }
        override fun closeTab(tabId: String) { closed += tabId }
        override fun reloadActiveTab() = Unit
        override fun addBookmark(title: String, url: String, folder: String) { bookmarksAdded++ }
        override fun removeBookmark(url: String) = Unit
        override fun updateSetting(key: String, value: String) = Unit
        override fun addAdblockRules(rules: List<String>) = Unit
        override fun setSiteZoom(host: String, zoomPct: Int) { zoomed += host to zoomPct }
        override fun triggerTranslatePage(targetLang: String) { translated += targetLang }
        override fun toggleReaderMode() = Unit
        override fun startDownload(url: String, filenameHint: String, sourceTab: BrowserTabState?) {
            downloads += Triple(url, filenameHint, sourceTab?.id)
        }
        override fun canRunJsForPlugin(pluginId: String, incognito: Boolean): Boolean = false
        override fun canRunInIncognito(pluginId: String): Boolean = false
    }

    @Test
    fun highRiskCapabilityDetectionMatchesPolicy() {
        assertTrue(PluginCommandExecutor.hasHighRiskCap(listOf("storage.kv", "dom.js")))
        assertTrue(PluginCommandExecutor.hasHighRiskCap(listOf("network.intercept")))
        assertFalse(PluginCommandExecutor.hasHighRiskCap(listOf("storage.kv", "ui.menu", "ui.widgets")))
    }

    @Test
    fun safeSettingsAllowlistExcludesSecurityControls() {
        assertTrue("theme" in PluginCommandExecutor.SAFE_PLUGIN_SETTINGS)
        assertTrue("readerTheme" in PluginCommandExecutor.SAFE_PLUGIN_SETTINGS)
        assertFalse("proxyKillSwitch" in PluginCommandExecutor.SAFE_PLUGIN_SETTINGS)
        assertFalse("biometricLockPasswords" in PluginCommandExecutor.SAFE_PLUGIN_SETTINGS)
    }

    @Test
    fun snakeCaseCommandsAndNonPrimitiveValuesAreHandledSafely() {
        val tab1 = BrowserTabState(id = "t1", profileId = "default", url = "https://example.org", incognito = false)
        val tab2 = BrowserTabState(id = "t2", profileId = "default", url = "https://private.example", incognito = true)
        val state = UiStateHolder(MBrowserUiState(tabs = listOf(tab1, tab2), activeTabId = "t1"))
        val ports = RecordingPorts()
        val exec = PluginCommandExecutor(state, null, ports)

        val json = """
            [
              {"kind":"navigate_tab","tab_id":"t1","url":"https://docs.rs","replace_history":true},
              {"kind":"close_tab","tab_id":"t1"},
              {"kind":"close_tab","tab_id":"t2"},
              {"kind":"set_site_zoom","host":"example.org","zoom_pct":125},
              {"kind":"trigger_translate_page","target_lang":"en"},
              {"kind":"start_download","url":"https://example.org/a.zip","filename_hint":"a.zip"},
              {"kind":{"bad":"object"}},
              {"kind":"set_site_zoom","host":"example.org","zoom_pct":[1,2]}
            ]
        """.trimIndent()
        exec.executeCommands(json, sourcePluginId = "p1", sourceIncognito = false)

        assertEquals(listOf(Triple("t1", "https://docs.rs", true)), ports.navigated)
        assertEquals(listOf("t1"), ports.closed) // t2 (incognito) must be blocked!
        assertEquals(listOf("example.org" to 125), ports.zoomed)
        assertEquals(listOf("en"), ports.translated)
        assertEquals(listOf(Triple("https://example.org/a.zip", "a.zip", "t1")), ports.downloads)

        // From incognito: open_tab stays incognito and add_bookmark is blocked
        exec.executeCommands(
            """[{"kind":"open_tab","url":"https://example.org","incognito":false},{"kind":"add_bookmark","url":"https://example.org"}]""",
            sourcePluginId = "p1",
            sourceIncognito = true,
        )
        assertEquals(listOf("https://example.org" to true), ports.opened)
        assertEquals(0, ports.bookmarksAdded)
    }

    @Test
    fun isSafeWebUrlRejectsMalformedAndControlCharUrls() {
        assertTrue(PluginCommandExecutor.isSafeWebUrl("https://example.org/path?a=1"))
        assertFalse(PluginCommandExecutor.isSafeWebUrl("https://"))
        assertFalse(PluginCommandExecutor.isSafeWebUrl("https://example.org/\r\nfoo"))
        assertFalse(PluginCommandExecutor.isSafeWebUrl("https://user:pass@example.org/"))
        assertFalse(PluginCommandExecutor.isSafeWebUrl("javascript:alert(1)"))
    }
}
