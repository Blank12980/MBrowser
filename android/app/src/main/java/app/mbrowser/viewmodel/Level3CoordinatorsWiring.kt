package app.mbrowser.viewmodel

import android.content.Context
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.engine.MBrowserGeckoEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal data class Level3CoordinatorsWiring(
    val appContext: Context,
    val repo: MBrowserRepository,
    val stateHolder: UiStateHolder,
    val persistencePort: ProfilePersistencePort,
    val privacy: PrivacyProxyCoordinator,
    val geckoEngine: MBrowserGeckoEngine,
    val engineBinder: () -> GeckoEngineBinder,
    val tabs: () -> NavigationTabsCoordinator,
    val isPasswordsUnlocked: () -> Boolean,
    val scope: CoroutineScope,
    val library: () -> LibraryBookmarksCoordinator = { error("library not wired") },
    val profiles: () -> ProfileCustomizationCoordinator = { error("profiles not wired") },
    val downloads: () -> ArchiveDownloadsCoordinator = { error("downloads not wired") },
    val pageTranslation: () -> WebPageTranslationCoordinator = { error("pageTranslation not wired") },
    val privacyRef: () -> PrivacyProxyCoordinator = { privacy },
    val integrations: () -> BrowserIntegrationCoordinator = { error("integrations not wired") },
)

internal fun createCloudSyncCoordinator(deps: Level3CoordinatorsWiring): CloudSyncCoordinator = CloudSyncCoordinator(
    state = deps.stateHolder,
    persistence = deps.persistencePort,
    proxyPort = deps.privacy,
    syncEngineConfig = { deps.engineBinder().syncEngineConfig() },
    saveMergedPasswords = { profileId, transform ->
        deps.repo.updatePasswords(profileId, transform)
    },
    scope = deps.scope,
    isPasswordsUnlocked = deps.isPasswordsUnlocked,
)

internal fun createExtensionsCoordinator(deps: Level3CoordinatorsWiring): ExtensionsCoordinator = ExtensionsCoordinator(
    state = deps.stateHolder,
    addonsController = deps.geckoEngine.addons,
    proxyPort = deps.privacy,
    openUrlInTab = { url ->
        val safe = url.trim()
        if (safe.startsWith("moz-extension://", ignoreCase = true) || safe.startsWith("https://", ignoreCase = true)) {
            deps.tabs().createTab(incognito = false, url = safe)
            val active = deps.stateHolder.value.activeTab
            deps.geckoEngine.loadUrl(
                tabId = active.id,
                url = safe,
                replaceHistory = false,
                tabHint = active,
                fingerprintHint = deps.stateHolder.value.fingerprintConfig,
            )
        }
    },
    scope = deps.scope,
)

internal fun createTorTransportCoordinator(deps: Level3CoordinatorsWiring): TorTransportCoordinator = TorTransportCoordinator(
    appContext = deps.appContext,
    state = deps.stateHolder,
    persistence = deps.persistencePort,
    enginePort = createPrivacyEnginePort(deps.geckoEngine, deps.engineBinder, deps.tabs),
    scope = deps.scope,
)

internal fun createPluginsCoordinator(deps: Level3CoordinatorsWiring): PluginsCoordinator {
    var coordinatorRef: PluginsCoordinator? = null
    fun onMain(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            deps.scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) { block() }
        }
    }
    val ports = object : PluginCommandPorts {
        override fun notify(message: String) = onMain { deps.stateHolder.setStatus(message) }
        override fun openTab(url: String, incognito: Boolean) = onMain {
            deps.tabs().createTab(incognito = incognito, url = url)
        }
        override fun navigateTab(tabId: String, url: String, replaceHistory: Boolean) = onMain {
            val target = deps.stateHolder.value.tabs.firstOrNull { it.id == tabId } ?: return@onMain
            if (target.id != deps.stateHolder.value.activeTabId) {
                deps.tabs().selectTab(target.id)
            }
            deps.tabs().navigateToUrl(url, replaceHistory = replaceHistory)
        }
        override fun closeTab(tabId: String) = onMain { deps.tabs().closeTab(tabId, offerUndo = true) }
        override fun reloadActiveTab() = onMain { deps.tabs().reloadActivePage() }
        override fun addBookmark(title: String, url: String, folder: String) = onMain {
            deps.library().addOrUpdateBookmark(title, url, folder, "", "", false)
        }
        override fun removeBookmark(url: String) = onMain {
            val match = deps.stateHolder.value.bookmarks.firstOrNull { it.url == url }
            if (match != null) deps.library().deleteBookmarks(setOf(match.id))
        }
        override fun updateSetting(key: String, value: String) = onMain {
            applySafePluginSetting(key, value, deps.profiles())
        }
        override fun addAdblockRules(rules: List<String>) = onMain {
            deps.privacyRef().updateAdBlock { copy(customRules = (customRules + rules).distinct()) }
        }
        override fun setSiteZoom(host: String, zoomPct: Int) = onMain {
            deps.integrations().setSiteZoom(host, zoomPct)
        }
        override fun triggerTranslatePage(targetLang: String) = onMain {
            val lang = targetLang.ifBlank { deps.stateHolder.value.activeTab.targetLanguage.ifBlank { "ru" } }
            deps.pageTranslation().runPageTranslation(app.mbrowser.data.TranslationMode.MODE_A_TEXT_CHUNKS, lang)
        }
        override fun toggleReaderMode() = onMain { deps.tabs().toggleReaderMode() }
        override fun startDownload(
            url: String,
            filenameHint: String,
            sourceTab: app.mbrowser.data.BrowserTabState?,
        ) = onMain {
            deps.downloads().startDownload(
                url = url,
                filenameHint = filenameHint.ifBlank { null },
                sourceTab = sourceTab,
            )
        }
        override fun canRunJsForPlugin(pluginId: String, incognito: Boolean): Boolean =
            coordinatorRef?.canRunPlugin(pluginId, incognito, requireDomJs = true) == true
        override fun canRunInIncognito(pluginId: String): Boolean =
            coordinatorRef?.canRunPlugin(pluginId, incognito = true, requireDomJs = false) == true
    }
    val executor = PluginCommandExecutor(deps.stateHolder, deps.geckoEngine, ports)
    return PluginsCoordinator(
        appContext = deps.appContext,
        state = deps.stateHolder,
        proxyPort = deps.privacy,
        commandExecutor = executor,
        onSyncEngineConfig = { deps.engineBinder().syncEngineConfig() },
        scope = deps.scope,
    ).also { coordinatorRef = it }
}

private fun applySafePluginSetting(
    key: String,
    value: String,
    profiles: ProfileCustomizationCoordinator,
) {
    val lower = value.trim().lowercase()
    when (key) {
        "theme" -> app.mbrowser.data.ThemePreference.entries
            .firstOrNull { it.name.equals(lower, true) }
            ?.let { pref -> profiles.updateCustomization { copy(theme = pref) } }
        "readerTheme" -> app.mbrowser.data.ReaderTheme.entries
            .firstOrNull { it.name.equals(lower, true) }
            ?.let { rt -> profiles.updateReaderPreferences { copy(theme = rt) } }
        "autoHideChrome" -> lower.toBooleanStrictOrNull()?.let { v ->
            profiles.updateCustomization { copy(autoHideChrome = v) }
        }
        "chromePinned" -> lower.toBooleanStrictOrNull()?.let { v ->
            profiles.updateCustomization { copy(chromePinned = v) }
        }
        "pullToRefreshEnabled" -> lower.toBooleanStrictOrNull()?.let { v ->
            profiles.updateCustomization { copy(pullToRefreshEnabled = v) }
        }
    }
}

internal fun wirePluginHooksIntoCoordinators(
    plugins: PluginsCoordinator,
    tabs: NavigationTabsCoordinator,
    downloads: ArchiveDownloadsCoordinator,
    pageTranslation: WebPageTranslationCoordinator,
) {
    tabs.pluginHooks = object : PluginNavHooks {
        override fun interceptNavigation(input: String, tabId: String, incognito: Boolean) =
            plugins.interceptNavigation(input, tabId, incognito)
        override fun onTabEvent(kind: String, tabId: String, url: String, title: String, incognito: Boolean) =
            plugins.onTabEvent(kind, tabId, url, title, incognito)
        override fun hookDocumentText(kind: String, title: String, urlOrPath: String, text: String, incognito: Boolean) =
            plugins.hookDocumentText(kind, title, urlOrPath, text, incognito)
    }
    downloads.downloadInterceptHook = plugins::interceptDownload
    pageTranslation.pluginTranslateBlocksHook = plugins::hookTranslateBlocks
}
