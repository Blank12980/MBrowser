package app.mbrowser.viewmodel

import android.os.SystemClock
import app.mbrowser.R
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class LibraryBookSummary(
    val overallProgressFraction: Float,
    val notesCount: Int,
    val bookmarksCount: Int,
)

internal interface LibraryRefreshPort {
    fun loadBookSummary(bookStateId: String, title: String): LibraryBookSummary
    fun restoreDownload(item: DownloadTaskEntry): DownloadTaskEntry
    fun loadPasswords(profileId: String): List<PasswordVaultEntry>
}

internal interface ChromeDiagnosticsPort {
    fun log(category: String, level: String, message: String, metadata: Map<String, String> = emptyMap())
    fun refreshCacheStats()
    fun runDiagnosticsChecks()
}

/**
 * Coordinates screen navigation stack, browser chrome visibility/gestures,
 * tabs/privacy/library sub-tab selection, and library tab refresh.
 */
class BrowserChromeCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val refreshPort: LibraryRefreshPort,
    private val diagnosticsPort: ChromeDiagnosticsPort,
    private val updateCustomization: (CustomizationConfig.() -> CustomizationConfig) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val canAutoHideChromeBlocked: () -> Boolean = { false },
    private val isArchiveInProgress: (String) -> Boolean = { false },
) {
    private var lastPageMultiTapMs = INITIAL_TAP_MS
    private var lastChromeTransitionMs = INITIAL_TAP_MS
    private var pendingLibraryRefreshTab: LibrarySubTab? = null

    fun navigateScreen(screen: MBrowserScreen, pushToStack: Boolean = true) {
        state.update { st ->
            val nextStack = when {
                screen == MBrowserScreen.BROWSER -> emptyList()
                pushToStack && st.activeScreen != screen -> (st.backStack + st.activeScreen).takeLast(MAX_BACK_STACK)
                else -> st.backStack
            }
            st.copy(
                activeScreen = screen,
                backStack = nextStack,
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
            )
        }
        if (screen == MBrowserScreen.STORAGE) diagnosticsPort.refreshCacheStats()
        if (screen == MBrowserScreen.LIBRARY && state.value.activeLibraryTab == LibrarySubTab.PASSWORDS) {
            refreshLibraryTab()
        }
        if (screen == MBrowserScreen.DEVELOPER_DIAGNOSTICS && state.value.diagnosticChecks.isEmpty()) {
            diagnosticsPort.runDiagnosticsChecks()
        }
        diagnosticsPort.log(
            appStr(R.string.common_ui, "UI"),
            "INFO",
            appStr(R.string.chrome_screen_opened, "Screen opened"),
            mapOf("screen" to screen.title),
        )
    }

    fun navigateBack() {
        state.update { st ->
            if (st.showAgentSheet) {
                return@update st.copy(showAgentSheet = false, showAgentHistory = false)
            }
            val prev = st.backStack.lastOrNull() ?: MBrowserScreen.BROWSER
            st.copy(
                activeScreen = prev,
                backStack = st.backStack.dropLast(1),
                chromeHidden = false,
                chromeManualHidden = false,
            )
        }
    }

    fun openAddressEditor() {
        state.update { st ->
            st.copy(
                activeScreen = MBrowserScreen.ADDRESS_EDITOR,
                backStack = if (st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) {
                    (st.backStack + st.activeScreen).takeLast(MAX_BACK_STACK)
                } else {
                    st.backStack
                },
                addressInput = if (st.showNewTabHome) "" else st.activeTab.url,
                chromeHidden = false,
                chromeManualHidden = false,
            )
        }
    }

    fun restoreChrome() {
        val nowMs = elapsedRealtimeMs()
        var changed = false
        state.update { st ->
            if (!st.chromeHidden && !st.chromeManualHidden) {
                st
            } else {
                changed = st.chromeHidden
                st.copy(chromeHidden = false, chromeManualHidden = false)
            }
        }
        if (changed) lastChromeTransitionMs = nowMs
    }

    fun restoreChromeFromPageGesture() {
        onBrowserPageMultiTap(DOUBLE_TAP_COUNT)
    }

    fun onBrowserPageMultiTap(tapCount: Int) {
        val nowMs = elapsedRealtimeMs()
        lastPageMultiTapMs = nowMs
        var revealed = false
        state.update { st ->
            val shouldReveal = ChromeVisibilityPolicy.shouldShowOnMultiTap(
                customization = st.customization,
                currentlyHidden = st.chromeHidden,
                tapCount = tapCount,
                nowMs = nowMs,
                lastTransitionMs = lastChromeTransitionMs,
            )
            if (shouldReveal) {
                revealed = true
                st.copy(chromeHidden = false, chromeManualHidden = false)
            } else {
                st
            }
        }
        if (revealed) lastChromeTransitionMs = nowMs
    }

    fun onBrowserVerticalScroll(tabId: String, scrollingDown: Boolean) {
        val nowMs = elapsedRealtimeMs()
        var transitioned = false
        state.update { st ->
            if (!st.canAutoHideChromeForTab(tabId)) return@update st
            val nextHidden = if (scrollingDown) {
                ChromeVisibilityPolicy.shouldHideOnScrollDown(
                    customization = st.customization,
                    currentlyHidden = st.chromeHidden,
                    nowMs = nowMs,
                    lastTransitionMs = lastChromeTransitionMs,
                ).let { if (it) true else null }
            } else {
                ChromeVisibilityPolicy.shouldShowOnScrollUp(
                    customization = st.customization,
                    currentlyHidden = st.chromeHidden,
                    manuallyHidden = st.chromeManualHidden,
                    nowMs = nowMs,
                    lastTransitionMs = lastChromeTransitionMs,
                ).let { if (it) false else null }
            }
            if (nextHidden != null) {
                transitioned = true
                st.copy(chromeHidden = nextHidden)
            } else {
                st
            }
        }
        if (transitioned) lastChromeTransitionMs = nowMs
    }

    fun onBrowserPageSingleTap(tabId: String) {
        val nowMs = elapsedRealtimeMs()
        var transitioned = false
        state.update { st ->
            if (!st.canAutoHideChromeForTab(tabId)) return@update st
            val shouldHide = ChromeVisibilityPolicy.shouldHideOnSingleTap(
                customization = st.customization,
                currentlyHidden = st.chromeHidden,
                nowMs = nowMs,
                lastTransitionMs = lastChromeTransitionMs,
                lastMultiTapMs = lastPageMultiTapMs,
            )
            if (shouldHide) {
                transitioned = true
                st.copy(chromeHidden = true)
            } else {
                st
            }
        }
        if (transitioned) lastChromeTransitionMs = nowMs
    }

    fun cycleChromeRevealMode() {
        val next = ChromeVisibilityPolicy.nextRevealMode(state.value.customization.chromeRevealMode)
        updateCustomization { copy(chromeRevealMode = next) }
        state.update {
            it.copy(
                statusBanner = appStr(R.string.chrome_reveal_mode_status, "Toolbar reveal: %1\$s", next.label),
            )
        }
    }

    fun selectTabsCollection(collectionIndex: Int) {
        state.update { it.copy(activeTabsCollection = collectionIndex) }
    }

    fun hideBrowserChrome() {
        val nowMs = elapsedRealtimeMs()
        var hiddenNow = false
        state.update { st ->
            if (st.customization.chromePinned || st.showNewTabHome) {
                st
            } else {
                hiddenNow = !st.chromeHidden
                val hint = when (st.customization.chromeRevealMode) {
                    ChromeRevealMode.TRIPLE_TAP_ONLY ->
                        appStr(R.string.chrome_hint_triple_or_back, "triple tap or Back restores toolbar")
                    ChromeRevealMode.MANUAL_ONLY ->
                        appStr(R.string.chrome_hint_back, "Back button restores toolbar")
                    ChromeRevealMode.DOUBLE_TAP_ONLY,
                    ChromeRevealMode.SCROLL_OR_DOUBLE_TAP ->
                        appStr(R.string.chrome_hint_double_tap, "double tap restores toolbar")
                }
                st.copy(
                    chromeHidden = true,
                    chromeManualHidden = true,
                    statusBanner = appStr(R.string.chrome_hidden_status, "Toolbar hidden · %1\$s", hint),
                )
            }
        }
        if (hiddenNow) lastChromeTransitionMs = nowMs
    }

    fun toggleBrowserChromePin() {
        updateCustomization { copy(chromePinned = !chromePinned) }
        restoreChrome()
    }

    fun selectPrivacyTab(index: Int) {
        state.update { it.copy(activePrivacyTab = index) }
    }

    fun openAiRequestDetail(logId: String) {
        state.update { st ->
            st.copy(
                selectedAiLogId = logId,
                activeScreen = MBrowserScreen.AI_REQUEST_DETAIL,
                backStack = (st.backStack + st.activeScreen).takeLast(MAX_BACK_STACK),
            )
        }
    }

    fun selectLibraryTab(tab: LibrarySubTab) {
        state.update { it.copy(activeLibraryTab = tab) }
        if (tab == LibrarySubTab.PASSWORDS) refreshLibraryTab()
    }

    fun refreshLibraryTab() {
        val before = state.value
        val tab = before.activeLibraryTab
        if (before.refreshingLibraryTab != null) {
            pendingLibraryRefreshTab = tab
            return
        }
        val profile = before.profiles.firstOrNull { it.id == before.activeProfileId } ?: return
        state.update { it.copy(refreshingLibraryTab = tab) }
        scope.launch {
            var nextQueued: LibrarySubTab? = null
            try {
                val after = withContext(ioDispatcher) { loadRefreshedLibraryState(before, profile, tab) }
                state.update { now -> mergeRefreshedLibraryState(now, before, after, profile.id, tab) }
            } finally {
                nextQueued = pendingLibraryRefreshTab
                pendingLibraryRefreshTab = null
                state.update { it.copy(refreshingLibraryTab = null) }
            }
            if (nextQueued != null && state.value.activeLibraryTab == nextQueued) {
                refreshLibraryTab()
            }
        }
    }

    private fun loadRefreshedLibraryState(
        before: MBrowserUiState,
        profile: BrowserProfile,
        tab: LibrarySubTab,
    ): MBrowserUiState = when (tab) {
        LibrarySubTab.BOOKMARKS -> before.copy(bookmarks = persistence.loadLatestProfileState(profile).bookmarks)
        LibrarySubTab.BOOKS -> before.copy(
            libraryBooks = refreshLibraryBooks(persistence.loadLatestProfileState(profile).libraryBooks),
        )
        LibrarySubTab.OPDS -> before.copy(
            opdsCatalogs = persistence.loadLatestProfileState(profile).opdsCatalogs,
        )
        LibrarySubTab.READING_LIST -> before.copy(readingList = persistence.loadLatestProfileState(profile).readingList)
        LibrarySubTab.HISTORY -> before.copy(history = persistence.loadLatestProfileState(profile).history)
        LibrarySubTab.DOWNLOADS -> before.copy(
            downloads = persistence.loadLatestProfileState(profile).downloads.map(::refreshDownloadItem),
        )
        LibrarySubTab.PASSWORDS -> before.copy(passwords = refreshPort.loadPasswords(profile.id))
    }

    private fun refreshLibraryBooks(books: List<LibraryBookEntry>): List<LibraryBookEntry> = books.map { entry ->
        if (entry.bookStateId.isBlank()) {
            entry
        } else {
            val saved = refreshPort.loadBookSummary(entry.bookStateId, entry.title)
            entry.copy(
                progressFraction = maxOf(entry.progressFraction, saved.overallProgressFraction).coerceIn(0f, 1f),
                notesCount = saved.notesCount,
                bookmarksCount = saved.bookmarksCount,
            )
        }
    }

    private fun refreshDownloadItem(item: DownloadTaskEntry): DownloadTaskEntry {
        val file = File(item.localPath)
        return if (isCompletedUnmarkedArchive(item, file)) {
            val size = file.length()
            item.copy(completed = true, downloadedBytes = size, totalBytes = size)
        } else {
            refreshPort.restoreDownload(item)
        }
    }

    private fun isCompletedUnmarkedArchive(item: DownloadTaskEntry, file: File): Boolean =
        item.kind == "archive" &&
            !item.completed &&
            item.failedMessage == null &&
            !isArchiveInProgress(item.id) &&
            file.length() > 0L

    private fun mergeRefreshedLibraryState(
        now: MBrowserUiState,
        before: MBrowserUiState,
        after: MBrowserUiState,
        profileId: String,
        tab: LibrarySubTab,
    ): MBrowserUiState = if (now.activeProfileId != profileId) {
        now
    } else {
        now.copy(
            bookmarks = mergeTabList(tab, LibrarySubTab.BOOKMARKS, now.bookmarks, before.bookmarks, after.bookmarks),
            libraryBooks = mergeTabList(tab, LibrarySubTab.BOOKS, now.libraryBooks, before.libraryBooks, after.libraryBooks),
            opdsCatalogs = mergeTabList(tab, LibrarySubTab.OPDS, now.opdsCatalogs, before.opdsCatalogs, after.opdsCatalogs),
            readingList = mergeTabList(tab, LibrarySubTab.READING_LIST, now.readingList, before.readingList, after.readingList),
            history = mergeTabList(tab, LibrarySubTab.HISTORY, now.history, before.history, after.history),
            downloads = mergeTabList(tab, LibrarySubTab.DOWNLOADS, now.downloads, before.downloads, after.downloads),
            passwords = mergeTabList(tab, LibrarySubTab.PASSWORDS, now.passwords, before.passwords, after.passwords),
            libraryRefreshVersion = now.libraryRefreshVersion + 1,
        )
    }

    private fun <T> mergeTabList(
        tab: LibrarySubTab,
        expected: LibrarySubTab,
        nowValue: T,
        beforeValue: T,
        afterValue: T,
    ): T = if (tab == expected && nowValue == beforeValue) afterValue else nowValue

    private fun MBrowserUiState.canAutoHideChromeForTab(tabId: String): Boolean {
        val tab = activeTab
        return tab.id == tabId &&
            activeScreen == MBrowserScreen.BROWSER &&
            !showNewTabHome &&
            !tab.readerMode &&
            !tab.isOffline &&
            tab.lastLoadError == null &&
            !tab.sleeping &&
            !tab.frozen &&
            !showAgentSheet &&
            activePageLoad == null &&
            !customization.chromePinned &&
            !canAutoHideChromeBlocked()
    }

    private companion object {
        const val INITIAL_TAP_MS = -10_000L
        const val DOUBLE_TAP_COUNT = 2
        const val MAX_BACK_STACK = 12
    }
}
