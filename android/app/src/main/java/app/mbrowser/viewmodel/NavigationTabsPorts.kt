package app.mbrowser.viewmodel

import android.content.Context
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ClosedTabRecord
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.ReaderArticleContent
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.NewTabTitleUtil
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.data.TranslationMode
import app.mbrowser.data.UndoBannerState
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

internal interface NavigationEnginePort {
    fun loadUrl(
        tabId: String,
        url: String,
        replaceHistory: Boolean,
        tabHint: BrowserTabState,
        fingerprintHint: FingerprintConfig,
        bypassCache: Boolean = false,
        forceRecycleSession: Boolean = false,
    )

    fun reload(tabId: String, bypassCache: Boolean = true, fallbackUrl: String? = null) = Unit

    fun stopLoading(tabId: String)
    fun goBack(tabId: String)
    fun setTabSuspended(tabId: String, suspended: Boolean)
    fun suspendAndDiscardSession(tabId: String)
    fun closeTabSession(tabId: String, incognito: Boolean)
    fun setDesktopMode(tabId: String, desktop: Boolean)
    fun setPageFrozen(tabId: String, frozen: Boolean)
    fun updateTranslationWatch(tabId: String, watchText: Boolean, watchImages: Boolean, visibleOnlyImages: Boolean)
    fun trimMemory(clearImageCache: Boolean, aggressive: Boolean)
    suspend fun requestExtractReader(tabId: String): JSONObject?
    suspend fun requestCaptureCacheSnapshot(tabId: String): JSONObject?
    fun cachePutPageHtml(host: String, url: String, html: String)
    fun cacheGetPageHtmlFile(tabId: String, host: String, url: String): File?
    fun openCachedPage(tabId: String, file: File)
    fun deleteTabSessionState(profileId: String, tabId: String)
}

internal class AndroidNavigationEnginePort(
    private val appContext: Context,
    private val repo: MBrowserRepository,
    private val geckoEngine: MBrowserGeckoEngine,
) : NavigationEnginePort {
    override fun loadUrl(
        tabId: String,
        url: String,
        replaceHistory: Boolean,
        tabHint: BrowserTabState,
        fingerprintHint: FingerprintConfig,
        bypassCache: Boolean,
        forceRecycleSession: Boolean,
    ) = geckoEngine.loadUrl(
        tabId = tabId,
        url = url,
        replaceHistory = replaceHistory,
        tabHint = tabHint,
        fingerprintHint = fingerprintHint,
        bypassCache = bypassCache,
        forceRecycleSession = forceRecycleSession,
    )

    override fun reload(tabId: String, bypassCache: Boolean, fallbackUrl: String?) =
        geckoEngine.reload(tabId = tabId, bypassCache = bypassCache, fallbackUrl = fallbackUrl)

    override fun stopLoading(tabId: String) = geckoEngine.stopLoading(tabId)
    override fun goBack(tabId: String) = geckoEngine.goBack(tabId)
    override fun setTabSuspended(tabId: String, suspended: Boolean) = geckoEngine.setTabSuspended(tabId, suspended)
    override fun suspendAndDiscardSession(tabId: String) = geckoEngine.suspendAndDiscardSession(tabId)
    override fun closeTabSession(tabId: String, incognito: Boolean) = geckoEngine.closeTabSession(tabId, incognito)
    override fun setDesktopMode(tabId: String, desktop: Boolean) = geckoEngine.setDesktopMode(tabId, desktop)

    override fun setPageFrozen(tabId: String, frozen: Boolean) {
        geckoEngine.sendTabCommand("setPageFrozen", tabId) { put("frozen", frozen) }
    }

    override fun updateTranslationWatch(
        tabId: String,
        watchText: Boolean,
        watchImages: Boolean,
        visibleOnlyImages: Boolean,
    ) {
        if (watchText) {
            geckoEngine.sendTabCommand("watchTextTranslation", tabId) { put("enabled", true) }
        }
        if (watchImages) {
            geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tabId) {
                put("enabled", true)
                put("visibleOnly", visibleOnlyImages)
            }
        }
    }

    override fun trimMemory(clearImageCache: Boolean, aggressive: Boolean) =
        geckoEngine.storage.trimMemory(clearImageCache = clearImageCache, aggressive = aggressive)

    override suspend fun requestExtractReader(tabId: String): JSONObject? =
        geckoEngine.requestTabCommand("extractReader", tabId = tabId, timeoutMs = EXTRACT_READER_TIMEOUT_MS)

    override suspend fun requestCaptureCacheSnapshot(tabId: String): JSONObject? =
        geckoEngine.requestTabCommand("captureCacheSnapshot", tabId, timeoutMs = SNAPSHOT_TIMEOUT_MS)

    override fun cachePutPageHtml(host: String, url: String, html: String) =
        RustBridge.cachePut(host, "page:$url", "page_html", html.encodeToByteArray())

    override fun cacheGetPageHtmlFile(tabId: String, host: String, url: String): File? {
        val bytes = RustBridge.cacheGet(host, "page:$url")
        if (bytes.isEmpty()) return null
        return runCatching {
            OfflinePageFiles.write(File(appContext.cacheDir, "cached-$tabId.html"), bytes.decodeToString())
        }.getOrNull()
    }

    override fun openCachedPage(tabId: String, file: File) = geckoEngine.offline.openCachedPage(tabId, file)

    override fun deleteTabSessionState(profileId: String, tabId: String) =
        repo.deleteTabSessionState(profileId, tabId)

    private companion object {
        const val EXTRACT_READER_TIMEOUT_MS = 2500L
        const val SNAPSHOT_TIMEOUT_MS = 3500L
    }
}

internal interface PluginNavHooks {
    fun interceptNavigation(input: String, tabId: String, incognito: Boolean): PluginNavResult
    fun onTabEvent(kind: String, tabId: String, url: String, title: String, incognito: Boolean)
    fun hookDocumentText(kind: String, title: String, urlOrPath: String, text: String, incognito: Boolean): String
}

internal interface NavigationCoordinatorHooks {
    fun isReady(): Boolean
    fun queueStartupUrl(url: String, profileId: String?, incognito: Boolean?)
    fun switchProfile(profileId: String)
    fun syncEngineConfig()
    fun restoreChrome()
    fun navigateBack()
    fun abortTranslation()
    fun clearMissingOfflineEntry()
    fun takeOfflineOrigin(tabId: String): OfflineOrigin?
    fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>)
    fun dismissActiveWebPromptIf(predicate: (WebPromptRequest?) -> Boolean)
    fun cancelSiteImageJobs(tabId: String)
    fun cancelTabSessionSave(tabId: String)
    fun clearPrivateTranslationCache(tabId: String)
    fun clearDiscoveryCacheIfNeeded()
    fun removePopupParent(tabId: String)
    fun evictTabPreview(tabId: String) {}
    fun clearFirstPaint(tabId: String) {}
    fun onBeforeActiveTabChanged(outgoingTabId: String) {}
}

/**
 * Owns browser navigation commands, URL normalization, tab CRUD, pinning, sleeping,
 * freezing, reader mode, cached page snapshots, and tab group management.
 */

internal object NavigationTabsHelpers {
    fun normalizeUrl(raw: String, homepageUrl: String, engine: SearchEngineEntry): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return homepageUrl
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) return trimmed
        val host = trimmed.substringBefore('/').substringBefore(':')
        val looksLikeHost = host.contains('.') || host.equals("localhost", true) || trimmed.startsWith("[")
        if (trimmed.none(Char::isWhitespace) && looksLikeHost) {
            return "https://$trimmed"
        }
        val encoded = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
        return engine.buildSearchUrl(trimmed, encoded)
    }

    fun resolveCloseUndoBanner(
        current: UndoBannerState?,
        offerUndo: Boolean,
        incognito: Boolean,
        tabId: String,
    ): UndoBannerState? = when {
        !offerUndo -> current
        incognito -> UndoBannerState(appStr(R.string.nav_private_tab_closed, "Private tab closed"))
        else -> UndoBannerState(
            appStr(R.string.nav_tab_closed, "Tab closed"),
            appStr(R.string.common_undo, "Undo"),
            "undo-tab",
            targetId = tabId,
        )
    }

    fun hostOf(url: String): String = runCatching { URI(url).host.orEmpty() }.getOrDefault("")
}
