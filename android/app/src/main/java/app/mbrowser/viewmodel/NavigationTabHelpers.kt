package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.TabGroup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URI

class TabGroupsController internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val nowMs: () -> Long,
) {
    fun createTabGroup(name: String, colorKey: String = "blue") {
        if (name.isBlank()) return
        val group = TabGroup(id = "grp-${nowMs()}", name = name.trim(), colorKey = colorKey)
        state.update { it.copy(tabGroups = it.tabGroups + group) }
        persistence.persistActiveProfile()
    }

    fun toggleGroupCollapse(groupId: String) {
        state.update { st ->
            st.copy(tabGroups = st.tabGroups.map { if (it.id == groupId) it.copy(collapsed = !it.collapsed) else it })
        }
    }

    fun assignTabToGroup(tabId: String, groupId: String?) {
        state.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(groupId = groupId) else it }) }
        persistence.persistActiveProfile()
    }
}

internal class TabPageCacheTracker(
    private val state: UiStateHolder,
    private val enginePort: NavigationEnginePort,
    private val hooks: NavigationCoordinatorHooks,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private companion object {
        const val NAVIGATIONS_PER_MEMORY_TRIM = 10
        const val SNAPSHOT_DELAY_MS = 5000L
    }

    private val cachedPageTabs = mutableSetOf<String>()
    private val lastCachedPageUrls = mutableMapOf<String, String>()
    private val pendingPageSnapshots = mutableMapOf<String, Job>()
    private var navigationsSinceMemoryTrim = 0

    fun isCachedPageTab(tabId: String): Boolean = tabId in cachedPageTabs

    fun lastCachedUrl(tabId: String): String? = lastCachedPageUrls[tabId]

    fun markCachedPageTab(tabId: String) {
        cachedPageTabs += tabId
    }

    fun onNavigationStarted(tabId: String) {
        cachedPageTabs.remove(tabId)
        pendingPageSnapshots.remove(tabId)?.cancel()
    }

    fun clearTab(tabId: String) {
        cachedPageTabs.remove(tabId)
        lastCachedPageUrls.remove(tabId)
        pendingPageSnapshots.remove(tabId)?.cancel()
    }

    fun resetPerNavigationCaches(tabId: String, clearUiStatuses: Boolean) {
        pendingPageSnapshots.remove(tabId)?.cancel()
        hooks.cancelSiteImageJobs(tabId)
        if (clearUiStatuses && state.value.activeTabId == tabId && !state.value.isTranslating) {
            state.update { st ->
                if (st.activeTabId != tabId || st.isTranslating || st.imageTranslationStatuses.isEmpty()) st
                else st.copy(imageTranslationStatuses = emptyMap())
            }
        }
        hooks.clearDiscoveryCacheIfNeeded()
        navigationsSinceMemoryTrim += 1
        if (navigationsSinceMemoryTrim >= NAVIGATIONS_PER_MEMORY_TRIM) {
            navigationsSinceMemoryTrim = 0
            enginePort.trimMemory(clearImageCache = false, aggressive = false)
        }
    }

    fun schedulePageSnapshot(tab: BrowserTabState) {
        pendingPageSnapshots.remove(tab.id)?.cancel()
        pendingPageSnapshots[tab.id] = scope.launch {
            try {
                delay(SNAPSHOT_DELAY_MS)
                val st = state.value
                if (st.activePageLoads.isNotEmpty()) return@launch
                val host = runCatching { URI(tab.url).host.orEmpty() }.getOrDefault("")
                if (host.isBlank() || st.tabs.none { it.id == tab.id && it.url == tab.url }) return@launch
                val snap = enginePort.requestCaptureCacheSnapshot(tab.id)
                if (snap?.optString("url") != tab.url) return@launch
                val html = snap.optString("htmlSnapshot")
                if (html.isBlank()) return@launch
                withContext(ioDispatcher) { enginePort.cachePutPageHtml(host, tab.url, html) }
                lastCachedPageUrls[tab.id] = tab.url
            } finally {
                if (pendingPageSnapshots[tab.id] === coroutineContext[Job]) pendingPageSnapshots.remove(tab.id)
            }
        }
    }
}
