package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ContentPermissionPromptState
import app.mbrowser.data.DefaultData
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.PageLoadLogEntry
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.AdBlockActiveBundle
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.appStr
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
import java.util.UUID


internal interface EngineBinderCallbacks {
    fun hasActiveTranslation(): Boolean
    fun abortTranslation()
    fun handleDiscoveredTranslationImages(tabId: String, docId: String, docUrl: String, reportId: String, images: List<JSONObject>): Job?
    fun handleDiscoveredTranslationText(
        tabId: String,
        docId: String,
        docUrl: String,
        reportId: String,
        blocks: List<JSONObject>,
    ): Job?
    fun acknowledgeTranslationDiscovery(tabId: String, docId: String, docUrl: String, reportId: String, job: Job?)
}


internal object GeckoEngineBinderHelpers {
    fun applyNavigatedTabUpdate(
        st: MBrowserUiState,
        tabId: String,
        old: BrowserTabState,
        url: String,
        title: String?,
        changed: Boolean,
        updatePageLoad: (Map<String, PageLoadState>, String, String, String?, Boolean) -> Map<String, PageLoadState>,
    ): MBrowserUiState {
        val nextUrl = if (url.isNotBlank() && old.lastLoadError == null) url else old.url
        val nextTitle = title ?: if (changed) Uri.parse(nextUrl).host.orEmpty() else old.title
        if (nextUrl == old.url && nextTitle == old.title) return st
        val next = old.copy(
            url = nextUrl,
            title = nextTitle,
            readerMode = if (changed) false else old.readerMode,
            isNewTabHome = if (changed || !title.isNullOrBlank()) false else old.isNewTabHome,
            translationMode = if (changed) TranslationMode.OFF else old.translationMode,
            translationShowingOriginal = if (changed) false else old.translationShowingOriginal,
            lastActiveAtMs = System.currentTimeMillis(),
        )
        return applyNavigatedChromeAndAddress(st, tabId, old.url, old.incognito, next, title, changed, updatePageLoad)
    }

    private fun applyNavigatedChromeAndAddress(
        st: MBrowserUiState,
        tabId: String,
        previousUrl: String,
        incognito: Boolean,
        next: BrowserTabState,
        title: String?,
        changed: Boolean,
        updatePageLoad: (Map<String, PageLoadState>, String, String, String?, Boolean) -> Map<String, PageLoadState>,
    ): MBrowserUiState {
        val active = st.activeTabId == tabId
        val keepChromeHidden = ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
            customization = st.customization,
            currentlyHidden = st.chromeHidden,
            manuallyHidden = st.chromeManualHidden,
            previousUrl = previousUrl,
            nextUrl = next.url,
        )
        val resetChrome = active && changed && !keepChromeHidden
        val updateAddress = active && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR && !st.showNewTabHome
        return st.copy(
            tabs = st.tabs.map { if (it.id == tabId) next else it },
            readerArticlesByTab = if (changed) st.readerArticlesByTab - tabId else st.readerArticlesByTab,
            history = updateNavigatedHistory(st.history, incognito, next.url, title),
            activePageLoads = updatePageLoad(st.activePageLoads, tabId, next.url, title, changed),
            chromeHidden = if (resetChrome) false else st.chromeHidden,
            chromeManualHidden = if (resetChrome) false else st.chromeManualHidden,
            addressInput = if (updateAddress) next.url else st.addressInput,
        )
    }

    private fun updateNavigatedHistory(
        history: List<HistoryEntry>,
        incognito: Boolean,
        nextUrl: String,
        title: String?,
    ): List<HistoryEntry> {
        val first = history.firstOrNull()
        val canRetitle = !incognito && title != null && first?.url == nextUrl
        return if (canRetitle && first.title != title) {
            listOf(first.copy(title = title)) + history.drop(1)
        } else {
            history
        }
    }

    fun fallbackAdBlockFingerprint(config: AdBlockConfig): String = listOf(
        config.adGuardEnabled,
        config.uBlockEnabled,
        config.adGuardBase,
        config.adGuardTracking,
        config.adGuardAnnoyances,
        config.uBlockFilters,
        config.uBlockPrivacy,
        config.easyListRu,
        config.customRules.joinToString("\n"),
    ).joinToString("|")
}
