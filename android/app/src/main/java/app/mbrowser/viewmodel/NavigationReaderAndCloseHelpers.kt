package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ClosedTabRecord
import app.mbrowser.engine.appStr
import java.io.File
import java.net.URI

private const val NAV_MAX_CLOSED_TABS = 20

internal fun applyCloseUnpinnedTabsState(
    cur: MBrowserUiState,
    toClose: List<BrowserTabState>,
    closeIds: Set<String>,
    nowMs: Long,
): MBrowserUiState {
    val kept = cur.tabs.filter { it.id !in closeIds }.ifEmpty {
        listOf(
            BrowserTabState(
                id = "tab-home-$nowMs",
                profileId = cur.activeProfileId,
                url = cur.customization.homepageUrl,
                isNewTabHome = true,
            ),
        )
    }
    val nextActive = kept.firstOrNull { it.id == cur.activeTabId } ?: kept.first()
    val activeChanged = nextActive.id != cur.activeTabId
    val nextDisplay = if (activeChanged) resolveTabDisplayState(nextActive, cur.customization.homepageUrl) else null
    val nextLoads = cur.activePageLoads - closeIds
    val nextTabProgress = cur.tabPageProgress - closeIds
    val nextUndo = if (cur.undoBanner?.undoType == "undo-tab") null else cur.undoBanner
    val incognitoChanged = cur.activeTab.incognito != nextActive.incognito
    return cur.copy(
        tabs = kept,
        closedTabs = (toClose.map { c -> ClosedTabRecord(c) } + cur.closedTabs).take(NAV_MAX_CLOSED_TABS),
        activeTabId = nextActive.id,
        activeTabsCollection = if (nextActive.incognito) 1 else 0,
        agentPendingAttachments = if (incognitoChanged) emptyList() else cur.agentPendingAttachments,
        pendingQuote = if (incognitoChanged) null else cur.pendingQuote,
        pendingAttachment = if (incognitoChanged) null else cur.pendingAttachment,
        addressInput = nextDisplay?.addressInput ?: cur.addressInput,
        showNewTabHome = nextDisplay?.showNewTabHome ?: cur.showNewTabHome,
        pageProgress = if (activeChanged) resolveTabPageProgress(nextActive.id, nextLoads, nextTabProgress) else cur.pageProgress,
        activePageLoads = nextLoads,
        tabPageProgress = nextTabProgress,
        readerArticlesByTab = cur.readerArticlesByTab - closeIds,
        sessionVersions = cur.sessionVersions - closeIds,
        undoBanner = nextUndo,
        statusBanner = appStr(R.string.nav_unpinned_closed, "Unpinned regular tabs closed"),
    )
}

internal suspend fun resolveReaderContentHelper(
    tab: BrowserTabState,
    state: UiStateHolder,
    enginePort: NavigationEnginePort,
    proxyPort: ProxyResolutionPort,
    pluginHooks: PluginNavHooks?,
): Pair<String, List<String>> {
    val extracted = if (tab.offlineEntryId == null) enginePort.requestExtractReader(tab.id) else null
    val arr = extracted?.optJSONArray("blocks")
    val initialBlocks = if (arr != null) {
        (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }
    } else {
        emptyList()
    }
    val initialTitle = extracted?.optString("title").orEmpty().ifBlank { tab.title }
    val (title, blocks) = if (initialBlocks.isEmpty()) {
        extractFallbackReaderContent(tab, initialTitle, state, enginePort, proxyPort)
    } else {
        initialTitle to initialBlocks
    }
    if (pluginHooks == null || blocks.isEmpty()) return title to blocks
    return title to blocks.map { b -> pluginHooks.hookDocumentText("reader", title, tab.url, b, tab.incognito) }
}

private suspend fun extractFallbackReaderContent(
    tab: BrowserTabState,
    fallbackTitle: String,
    state: UiStateHolder,
    enginePort: NavigationEnginePort,
    proxyPort: ProxyResolutionPort,
): Pair<String, List<String>> {
    val offlineHtml = tab.offlineEntryId
        ?.let { id -> state.value.readingList.firstOrNull { it.id == id }?.offlineHtmlPath }
        ?.let(::File)
        ?.takeIf { it.exists() }
        ?.let { runCatching { it.readText() }.getOrNull() }
    if (!offlineHtml.isNullOrBlank()) {
        val (parsedTitle, parsedBlocks) = ReaderArticleExtractor.extractArticleBlocksFromHtml(offlineHtml)
        return parsedTitle.ifBlank { fallbackTitle } to parsedBlocks
    }
    if (!tab.url.startsWith("http")) return fallbackTitle to emptyList()
    val host = runCatching { URI(tab.url).host.orEmpty() }.getOrDefault("")
    val htmlText = proxyPort.fetchBytesWithProxy(tab.url, tab.incognito)?.first?.let { String(it, Charsets.UTF_8) }
        ?: if (host.isNotBlank()) enginePort.cacheGetPageHtmlFile(tab.id, host, tab.url)?.readText() else null
    if (htmlText.isNullOrBlank()) return fallbackTitle to emptyList()
    val (parsedTitle, parsedBlocks) = ReaderArticleExtractor.extractArticleBlocksFromHtml(htmlText)
    return parsedTitle.ifBlank { fallbackTitle } to parsedBlocks
}
