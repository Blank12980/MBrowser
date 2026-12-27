package app.mbrowser.viewmodel

import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ClosedTabRecord
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.NewTabTitleUtil
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.TabGroup
import app.mbrowser.data.UndoBannerState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal const val MAX_CLOSED_TABS = 25
private const val FULL_PAGE_PROGRESS = 100
private const val HOME_RECENT_TABS_LIMIT = 3

internal data class TabDisplayState(
    val showNewTabHome: Boolean,
    val addressInput: String,
)

internal fun resolveTabDisplayState(tab: BrowserTabState, homepageUrl: String): TabDisplayState {
    val isHome = NewTabTitleUtil.isNewTabHome(tab, homepageUrl)
    return TabDisplayState(showNewTabHome = isHome, addressInput = if (isHome) "" else tab.url)
}

internal fun resolveTabPageProgress(
    tabId: String,
    activePageLoads: Map<String, PageLoadState>,
    tabPageProgress: Map<String, Int>,
): Int = tabPageProgress[tabId] ?: activePageLoads[tabId]?.progress ?: FULL_PAGE_PROGRESS

internal fun applyCloseTabState(
    current: MBrowserUiState,
    target: BrowserTabState,
    remaining: List<BrowserTabState>,
    offerUndo: Boolean,
    undoBanner: UndoBannerState?,
): MBrowserUiState {
    val closingActive = current.activeTabId == target.id
    val nextActive = if (closingActive) {
        remaining.first()
    } else {
        remaining.firstOrNull { it.id == current.activeTabId } ?: remaining.first()
    }
    val nextClosed = if (target.incognito || !offerUndo) {
        current.closedTabs
    } else {
        (listOf(ClosedTabRecord(target)) + current.closedTabs).take(MAX_CLOSED_TABS)
    }
    val nextLoads = current.activePageLoads - target.id
    val nextTabProgress = current.tabPageProgress - target.id
    val clearPrivateChats = target.incognito && remaining.none { it.incognito }
    val base = if (clearPrivateChats) {
        current.copy(privateAgentConversations = emptyList(), privateAiLogs = emptyList())
    } else {
        current
    }
    val nextActiveState = if (closingActive) {
        val display = resolveTabDisplayState(nextActive, current.customization.homepageUrl)
        base.copy(
            addressInput = display.addressInput,
            showNewTabHome = display.showNewTabHome,
            pageProgress = resolveTabPageProgress(nextActive.id, nextLoads, nextTabProgress),
            agentPendingAttachments = emptyList(),
            pendingQuote = null,
            pendingAttachment = null,
        )
    } else {
        base
    }
    return nextActiveState.copy(
        tabs = remaining,
        closedTabs = nextClosed,
        activeTabId = nextActive.id,
        activePageLoads = nextLoads,
        tabPageProgress = nextTabProgress,
        readerArticlesByTab = current.readerArticlesByTab - target.id,
        sessionVersions = current.sessionVersions - target.id,
        undoBanner = undoBanner,
    )
}

internal fun recentOpenTabsForHome(
    tabs: List<BrowserTabState>,
    activeTabId: String,
    limit: Int = HOME_RECENT_TABS_LIMIT,
): List<BrowserTabState> = tabs
    .filter { !it.incognito && it.url.startsWith("http", true) && it.id != activeTabId }
    .sortedByDescending { it.lastActiveAtMs }
    .take(limit)

internal fun applyRestoredClosedTabState(
    st: MBrowserUiState,
    record: ClosedTabRecord,
    nowMs: Long,
    clearUndoAlways: Boolean = false,
): MBrowserUiState {
    val outgoingId = st.activeTabId
    val restored = record.tab.copy(readerMode = false, sleeping = false, lastActiveAtMs = nowMs)
    val display = resolveTabDisplayState(restored, st.customization.homepageUrl)
    val updatedExisting = st.tabs.map { if (it.id == outgoingId && outgoingId != restored.id) it.copy(lastActiveAtMs = nowMs) else it }
    val nextUndo = when {
        clearUndoAlways -> null
        st.undoBanner?.undoType == "undo-tab" && (st.undoBanner.targetId == null || st.undoBanner.targetId == restored.id) -> null
        else -> st.undoBanner
    }
    return st.copy(
        tabs = listOf(restored) + updatedExisting.filterNot { it.id == restored.id },
        closedTabs = st.closedTabs.filterNot { it.tab.id == restored.id },
        activeTabId = restored.id,
        activeTabsCollection = if (restored.incognito) 1 else 0,
        agentPendingAttachments = if (st.activeTab.incognito != restored.incognito) emptyList() else st.agentPendingAttachments,
        pendingQuote = if (st.activeTab.incognito != restored.incognito) null else st.pendingQuote,
        pendingAttachment = if (st.activeTab.incognito != restored.incognito) null else st.pendingAttachment,
        addressInput = display.addressInput,
        showNewTabHome = display.showNewTabHome,
        pageProgress = resolveTabPageProgress(restored.id, st.activePageLoads, st.tabPageProgress),
        activeScreen = MBrowserScreen.BROWSER,
        backStack = emptyList(),
        undoBanner = nextUndo,
    )
}

internal fun buildNavigatedTab(
    activeTab: BrowserTabState,
    url: String,
    title: String,
    nowMs: Long,
    insecureWarning: String?,
): BrowserTabState = activeTab.copy(
    url = url,
    title = title,
    lastLoadError = null,
    lastErrorIsProxy = false,
    isConnectionSecure = false,
    insecureConnectionWarning = insecureWarning,
    frozen = false,
    readerMode = false,
    offlineEntryId = null,
    offlineFilePath = null,
    offlineSourceUrl = null,
    isNewTabHome = false,
    translationMode = app.mbrowser.data.TranslationMode.OFF,
    translationShowingOriginal = false,
    lastActiveAtMs = nowMs,
)

internal class TabReaderTracker {
    private val generations = ConcurrentHashMap<String, Long>()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val nextGen = AtomicLong(0L)

    fun invalidate(tabId: String) {
        generations[tabId] = nextGen.incrementAndGet()
        jobs.remove(tabId)?.cancel()
    }

    fun beginRequest(tabId: String): Long {
        jobs.remove(tabId)?.cancel()
        val gen = nextGen.incrementAndGet()
        generations[tabId] = gen
        return gen
    }

    fun isCurrent(tabId: String, generation: Long): Boolean = generations[tabId] == generation

    fun trackJob(tabId: String, job: Job) {
        jobs[tabId] = job
    }

    fun clearTab(tabId: String) {
        generations.remove(tabId)
        jobs.remove(tabId)?.cancel()
    }
}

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

    private val cachedPageTabs = ConcurrentHashMap.newKeySet<String>()
    private val lastCachedPageUrls = ConcurrentHashMap<String, String>()
    private val pendingPageSnapshots = ConcurrentHashMap<String, Job>()
    private val navigationsSinceMemoryTrim = AtomicInteger(0)

    fun isCachedPageTab(tabId: String): Boolean = tabId in cachedPageTabs

    fun lastCachedUrl(tabId: String): String? = lastCachedPageUrls[tabId]

    fun markCachedPageTab(tabId: String) {
        cachedPageTabs += tabId
    }

    fun onNavigationStarted(tabId: String) {
        cachedPageTabs.remove(tabId)
        lastCachedPageUrls.remove(tabId)
        pendingPageSnapshots.remove(tabId)?.cancel()
    }

    fun clearCachedUrls(host: String? = null) {
        if (host.isNullOrBlank()) {
            lastCachedPageUrls.clear()
            return
        }
        val cleanHost = host.trim().lowercase()
        lastCachedPageUrls.entries.removeAll { (_, url) ->
            runCatching { URI(url).host.orEmpty().lowercase() == cleanHost }.getOrDefault(false)
        }
    }

    fun clearTab(tabId: String) {
        cachedPageTabs.remove(tabId)
        lastCachedPageUrls.remove(tabId)
        pendingPageSnapshots.remove(tabId)?.cancel()
    }

    fun resetPerNavigationCaches(tabId: String, clearUiStatuses: Boolean) {
        if (clearUiStatuses) lastCachedPageUrls.remove(tabId)
        pendingPageSnapshots.remove(tabId)?.cancel()
        hooks.cancelSiteImageJobs(tabId)
        if (clearUiStatuses && state.value.activeTabId == tabId && !state.value.isTranslating) {
            state.update { st ->
                if (st.activeTabId != tabId || st.isTranslating || st.imageTranslationStatuses.isEmpty()) st
                else st.copy(imageTranslationStatuses = emptyMap())
            }
        }
        hooks.clearDiscoveryCacheIfNeeded()
        if (navigationsSinceMemoryTrim.incrementAndGet() >= NAVIGATIONS_PER_MEMORY_TRIM) {
            navigationsSinceMemoryTrim.set(0)
            enginePort.trimMemory(clearImageCache = false, aggressive = false)
        }
    }

    fun schedulePageSnapshot(tab: BrowserTabState) {
        pendingPageSnapshots.remove(tab.id)?.cancel()
        pendingPageSnapshots[tab.id] = scope.launch {
            try {
                delay(SNAPSHOT_DELAY_MS)
                val st = if (state.value.activePageLoads.isNotEmpty()) {
                    state.flow.first { cur ->
                        cur.activePageLoads.isEmpty() || cur.tabs.none { it.id == tab.id && it.url == tab.url }
                    }
                } else {
                    state.value
                }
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

internal data class DeletedBookmarkSnapshot(
    val index: Int,
    val entry: BookmarkEntry,
)

internal data class PendingPasswordUndo(
    val profileId: String,
    val entryId: String,
    val previousEntry: PasswordVaultEntry?,
    val savedUpdatedAtMs: Long = 0L,
)

internal fun restoreDeletedBookmarksSnapshot(
    live: List<BookmarkEntry>,
    deleted: List<DeletedBookmarkSnapshot>,
): List<BookmarkEntry> {
    if (deleted.isEmpty()) return live
    val existingIds = live.mapTo(HashSet()) { it.id }
    val out = live.toMutableList()
    for (item in deleted.sortedBy { it.index }) {
        if (item.entry.id in existingIds) continue
        val insertAt = item.index.coerceIn(0, out.size)
        out.add(insertAt, item.entry)
        existingIds += item.entry.id
    }
    return out
}

internal fun applyPasswordUndoEntries(
    existing: List<PasswordVaultEntry>,
    undo: PendingPasswordUndo,
): List<PasswordVaultEntry> {
    val current = existing.firstOrNull { it.id == undo.entryId }
    if (undo.savedUpdatedAtMs > 0L && current != null && current.updatedAtMs != undo.savedUpdatedAtMs) {
        return existing
    }
    val prev = undo.previousEntry ?: return existing.filterNot { it.id == undo.entryId }
    return if (current != null) {
        existing.map { if (it.id == undo.entryId) prev else it }
    } else {
        listOf(prev) + existing
    }
}

internal fun deleteUnreferencedReadingArtifacts(
    removed: ReadingListEntry,
    remainingReading: List<ReadingListEntry>,
    tabs: List<BrowserTabState>,
    downloads: List<DownloadTaskEntry>,
    archivesDir: File,
) {
    val root = runCatching { archivesDir.canonicalFile }.getOrNull() ?: return
    val rootPrefix = root.path + File.separator
    val referenced = buildSet {
        remainingReading.mapNotNull { it.offlineHtmlPath.takeIf(String::isNotBlank) }.forEach { path ->
            runCatching { File(path).canonicalPath }.getOrNull()?.let(::add)
        }
        tabs.mapNotNull { it.offlineFilePath?.takeIf(String::isNotBlank) }.forEach { path ->
            runCatching { File(path).canonicalPath }.getOrNull()?.let(::add)
        }
        downloads.mapNotNull { it.localPath.takeIf(String::isNotBlank) }.forEach { path ->
            runCatching { File(path).canonicalPath }.getOrNull()?.let(::add)
        }
    }
    val safeId = removed.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    val candidates = buildList {
        if (removed.offlineHtmlPath.isNotBlank()) add(File(removed.offlineHtmlPath))
        add(File(root, "view_$safeId.html"))
    }
    for (candidate in candidates) {
        runCatching {
            val canonical = candidate.canonicalFile
            val name = canonical.name
            val owned = canonical.path.startsWith(rootPrefix) &&
                canonical.isFile &&
                (name.startsWith("snapshot-") || name.startsWith("view_")) &&
                name.endsWith(".html")
            if (owned && canonical.path !in referenced) canonical.delete()
        }
    }
}
