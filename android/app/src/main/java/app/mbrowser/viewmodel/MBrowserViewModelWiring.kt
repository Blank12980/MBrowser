package app.mbrowser.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.DefaultData
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.NewTabTitleUtil.isDefaultNewTabTitle
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.AdBlockActiveBundle
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.TabPreviewStore
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.book.BookStateStore
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.withinImageBudget
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

private const val SEARCH_SNIPPET_BEFORE = 60
private const val SEARCH_SNIPPET_AFTER = 140


internal fun createPrivacyEnginePort(
    geckoEngine: MBrowserGeckoEngine,
    engineBinder: () -> GeckoEngineBinder,
    tabs: () -> NavigationTabsCoordinator,
): PrivacyEnginePort = object : PrivacyEnginePort {
    override fun syncEngineConfig() = engineBinder().syncEngineConfig()
    override fun syncBrowserTransport(state: MBrowserUiState) = engineBinder().syncBrowserTransport(state)
    override fun reloadActivePage() = tabs().reloadActivePage()
    override fun bumpNetworkEpoch(reason: String) = geckoEngine.bumpNetworkEpoch(reason)
    override fun toggleIncognitoProxy(tabId: String) = tabs().toggleIncognitoProxy(tabId)
    override fun copyToClipboard(label: String, text: String) = geckoEngine.actions.copyToClipboard(label, text)
    override fun updateCacheBudgets(maxCacheBytes: Long, perSiteQuotaBytes: Long) =
        RustBridge.updateCacheBudgets(maxCacheBytes, perSiteQuotaBytes)
    override fun testProxy(uri: String) = RustBridge.testProxy(uri)
    override fun cleanUrl(rawUrl: String, isIncognito: Boolean) = RustBridge.cleanUrl(rawUrl, isIncognito)
    override fun consumePendingContentPermissionCallback(): ((Boolean) -> Unit)? =
        engineBinder().consumePendingContentPermissionCallback()
    override fun setIncognitoSitePermission(
        originKey: String,
        update: app.mbrowser.data.SitePermissionEntry.() -> app.mbrowser.data.SitePermissionEntry,
    ) = geckoEngine.setIncognitoSitePermission(originKey, update)
}

internal fun createProfileSwitchHooks(
    stateHolder: UiStateHolder,
    geckoEngine: MBrowserGeckoEngine,
    ocrManager: OcrEngineManager,
    downloadManager: Lazy<DownloadManagerEngine>,
    diagnostics: DataMemoryDiagnosticsCoordinator,
    agent: () -> AiAgentCoordinator,
    docs: () -> LocalLibraryDocumentsCoordinator,
    downloads: () -> ArchiveDownloadsCoordinator,
    pageTranslation: () -> WebPageTranslationCoordinator,
    chrome: () -> BrowserChromeCoordinator,
    engineBinder: () -> GeckoEngineBinder,
    integrations: () -> BrowserIntegrationCoordinator = { error("integrations not wired") },
    clearTransientCoordinators: () -> Unit = {},
    onSwitchPluginsProfile: (String) -> Unit = {},
): ProfileSwitchHooks = object : ProfileSwitchHooks {
    override fun pauseRunningDownloads(downloads: List<DownloadTaskEntry>) {
        pageTranslation().abortTranslation()
        downloads.filter { it.kind == "file" && downloadManager.value.isRunning(it.id) }.forEach(downloadManager.value::pause)
    }
    override fun abortActiveWorkAndCloseDocs() {
        if (stateHolder.value.isAgentBusy) agent().abortAgentTask()
        docs().closeLocalDocument()
        pageTranslation().abortTranslation()
    }
    override fun closeAllEngineSessions() = geckoEngine.closeAllSessions()
    override fun clearProfileEngineSessionContext(profileId: String) =
        geckoEngine.storage.clearProfileSessionContext(profileId)
    override fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) =
        downloads().prepareRestoredOffline(tab, readingList)
    override fun restoreDownloadEntry(entry: DownloadTaskEntry): DownloadTaskEntry = downloads().restoreFileDownload(entry)
    override fun switchRustCacheDir(profileId: String, cacheDirPath: String, maxCacheBytes: Long, perSiteQuotaBytes: Long) {
        RustBridge.switchCacheDir(cacheDirPath, maxCacheBytes, perSiteQuotaBytes)
        onSwitchPluginsProfile(profileId)
    }
    override fun syncEngineAndRefreshStats() {
        engineBinder().syncEngineConfig()
        geckoEngine.bumpNetworkEpoch("profile-switch")
        diagnostics.refreshCacheStats()
    }
    override fun clearOcrCache() = ocrManager.clearCache()
    override fun navigateBack() = chrome().navigateBack()
    override fun resetBiometricSession() = integrations().lockAllOnBackground()
    override fun clearTransientCoordinatorsState() = clearTransientCoordinators()
}

internal fun createLibraryRefreshPort(
    appContext: Context,
    repo: MBrowserRepository,
    downloads: () -> ArchiveDownloadsCoordinator,
): LibraryRefreshPort = object : LibraryRefreshPort {
    override fun loadBookSummary(bookStateId: String, title: String): LibraryBookSummary {
        val saved = BookStateStore(File(appContext.filesDir, "book_state")).load(bookStateId, title)
        return LibraryBookSummary(saved.overallProgressFraction, saved.notes.size, saved.bookmarks.size)
    }
    override fun restoreDownload(item: DownloadTaskEntry): DownloadTaskEntry = downloads().restoreFileDownload(item)
    override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = repo.loadPasswords(profileId)
}

internal fun createChromeDiagnosticsPort(
    diagnostics: DataMemoryDiagnosticsCoordinator,
): ChromeDiagnosticsPort = object : ChromeDiagnosticsPort {
    override fun log(category: String, level: String, message: String, metadata: Map<String, String>) =
        diagnostics.log(category, level, message, metadata)
    override fun refreshCacheStats() = diagnostics.refreshCacheStats()
    override fun runDiagnosticsChecks() = diagnostics.runDiagnosticsChecks()
}

internal fun createLibraryTabHooks(
    persistencePort: ProfilePersistenceAdapter,
    tabs: () -> NavigationTabsCoordinator,
    downloads: () -> ArchiveDownloadsCoordinator,
): LibraryTabHooks = object : LibraryTabHooks {
    override fun closeTab(tabId: String, offerUndo: Boolean) = tabs().closeTab(tabId, offerUndo)
    override fun restoreLastClosedTab(targetId: String?) = tabs().restoreLastClosedTab(targetId)
    override fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) =
        downloads().prepareRestoredOffline(tab, readingList)
    override fun upsertDownload(entry: DownloadTaskEntry) = downloads().upsertDownload(entry)
    override fun scheduleDebouncedPersist() = persistencePort.scheduleDebouncedPersist()
}

internal fun createNavigationHooks(
    isReady: () -> Boolean,
    onQueueStartupUrl: (String, String?, Boolean?) -> Unit,
    profiles: ProfileCustomizationCoordinator,
    chrome: BrowserChromeCoordinator,
    downloads: () -> ArchiveDownloadsCoordinator,
    activeWebPrompt: StateFlow<WebPromptRequest?>,
    pointActions: () -> PointMediaActionsCoordinator,
    siteImageCache: SiteImageCacheCoordinator,
    maintenance: MemoryMaintenanceCoordinator,
    pageTranslation: WebPageTranslationCoordinator,
    pageTranslationCache: app.mbrowser.data.PageTranslationCache,
    engineBinder: () -> GeckoEngineBinder,
    onEvictTabPreview: (String) -> Unit = {},
    onBeforeActiveTabChanged: (String) -> Unit = {},
): NavigationCoordinatorHooks = object : NavigationCoordinatorHooks {
    override fun isReady(): Boolean = isReady()
    override fun queueStartupUrl(url: String, profileId: String?, incognito: Boolean?) =
        onQueueStartupUrl(url, profileId, incognito)
    override fun switchProfile(profileId: String) = profiles.switchProfile(profileId)
    override fun syncEngineConfig() = engineBinder().syncEngineConfig()
    override fun restoreChrome() = chrome.restoreChrome()
    override fun navigateBack() = chrome.navigateBack()
    override fun abortTranslation() = pageTranslation.abortTranslation()
    override fun clearMissingOfflineEntry() = downloads().clearMissingOfflineEntry()
    override fun takeOfflineOrigin(tabId: String): OfflineOrigin? = downloads().takeOfflineOrigin(tabId)
    override fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) =
        downloads().prepareRestoredOffline(tab, readingList)
    override fun dismissActiveWebPromptIf(predicate: (WebPromptRequest?) -> Boolean) {
        if (predicate(activeWebPrompt.value)) pointActions().dismissActiveWebPrompt()
    }
    override fun cancelSiteImageJobs(tabId: String) = siteImageCache.cancelTabJobs(tabId)
    override fun cancelTabSessionSave(tabId: String) = maintenance.cancelTabSessionSave(tabId)
    override fun clearPrivateTranslationCache(tabId: String) = pageTranslationCache.closePrivateTab(tabId)
    override fun clearDiscoveryCacheIfNeeded() = pageTranslation.trimDiscoveryOutcomesIfNeeded()
    override fun removePopupParent(tabId: String) = engineBinder().removePopupParent(tabId)
    override fun evictTabPreview(tabId: String) = onEvictTabPreview(tabId)
    override fun clearFirstPaint(tabId: String) = maintenance.clearFirstPaint(tabId)
    override fun onBeforeActiveTabChanged(outgoingTabId: String) = onBeforeActiveTabChanged(outgoingTabId)
}

internal fun createPointMediaTranslationBridge(
    webCaptureHelper: WebImageCaptureHelper,
    translation: TranslationModelsCoordinator,
): PointMediaTranslationBridge = object : PointMediaTranslationBridge {
    override suspend fun captureImage(
        imageId: String,
        imageUrl: String,
        tab: BrowserTabState,
        documentId: String?,
        documentUrl: String?,
    ): CapturedImage? = webCaptureHelper.captureImage(imageId, imageUrl, tab, documentId, documentUrl)

    override fun emitImageStatuses(
        tab: BrowserTabState,
        documentId: String?,
        documentUrl: String?,
        updates: List<ImageTranslationStatus>,
    ) = webCaptureHelper.emitImageStatuses(tab, documentId, documentUrl, updates)

    override suspend fun translateRasterWithEngine(
        bitmap: Bitmap,
        tab: BrowserTabState,
        targetLanguage: String,
        engine: TranslationEngineKind,
        settings: TranslationSettings,
        allowNoText: Boolean,
        useCache: Boolean,
    ): Bitmap = translation.translateRasterWithEngine(bitmap, tab, targetLanguage, engine, settings, allowNoText, useCache)

    override fun redrawPayload(
        images: List<PageImageInput>,
        host: String,
        targetLanguage: String,
        primary: ResolvedAiModelRuntime,
        fallback: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
    ): JSONObject = webCaptureHelper.redrawPayload(images, host, targetLanguage, primary, fallback, cfg)
}

internal fun createOfflineAgentNavHooks(
    appContext: Context,
    geckoEngine: MBrowserGeckoEngine,
    stateHolder: UiStateHolder,
    tabs: () -> NavigationTabsCoordinator,
    chrome: BrowserChromeCoordinator,
    downloads: () -> ArchiveDownloadsCoordinator,
    pageTranslation: () -> WebPageTranslationCoordinator,
    privacy: PrivacyProxyCoordinator,
): OfflineAgentNavHooks = object : OfflineAgentNavHooks {
    override fun createTab(incognito: Boolean) = tabs().createTab(incognito = incognito)
    override fun selectTab(tabId: String) = tabs().selectTab(tabId)
    override fun closeTab(tabId: String) = tabs().closeTab(tabId)
    override fun browserBack() = tabs().browserBack()
    override fun goForward(tabId: String) = geckoEngine.goForward(tabId)
    override fun openHistoryScreen() {
        chrome.selectLibraryTab(LibrarySubTab.HISTORY)
        chrome.navigateScreen(MBrowserScreen.LIBRARY)
    }
    override fun openOfflineReadingItem(item: ReadingListEntry) = downloads().openOfflineReadingItemInBrowser(item)
    override fun startDownload(url: String) = downloads().startDownload(url)
    override fun navigateToUrl(url: String, replaceHistory: Boolean) = tabs().navigateToUrl(url, replaceHistory = replaceHistory)
    override fun toggleReaderMode() = tabs().toggleReaderMode()
    override fun translateActivePage() {
        val st = stateHolder.value
        pageTranslation().runPageTranslation(
            app.mbrowser.data.TranslationMode.MODE_A_TEXT_CHUNKS,
            st.activeTab.targetLanguage.ifBlank { "ru" },
        )
    }
    override fun toggleQuickProxy(): Boolean = privacy.toggleQuickProxyForActiveContext()
    override suspend fun readActiveDocumentExcerpt(maxChars: Int): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val docSrc = stateHolder.value.localDocument ?: return@withContext null
            runCatching {
                if (docSrc.extension.equals("pdf", true)) {
                    val session = app.mbrowser.engine.PdfTextExtractor.openSession(appContext, docSrc)
                    session.use {
                        app.mbrowser.engine.PdfNarrationAdapter.buildNarrationDocument(docSrc.name, docSrc, it).plainText(maxChars)
                    }
                } else {
                    app.mbrowser.engine.readLocalDocument(appContext, docSrc).plainText(maxChars)
                }
            }.getOrNull()?.let { rawText ->
                if (app.mbrowser.rust.RustPluginBridge.hasHook(app.mbrowser.rust.PluginHookMask.DOCUMENT_TEXT)) {
                    val payload = JSONObject()
                        .put("kind", "book")
                        .put("title", docSrc.name)
                        .put("urlOrPath", docSrc.path.orEmpty())
                        .put("text", rawText)
                        .put("isIncognito", stateHolder.value.activeTab.incognito)
                        .toString()
                    val resp = runCatching {
                        JSONObject(app.mbrowser.rust.RustPluginBridge.dispatchHook("document_text", payload))
                    }.getOrNull()
                    resp?.optStringOrNull("textOverride") ?: rawText
                } else rawText
            }
        }
    override suspend fun searchBookContent(query: String, maxHits: Int): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val docSrc = stateHolder.value.localDocument ?: return@withContext null
            val doc = runCatching {
                if (docSrc.extension.equals("pdf", true)) {
                    val session = app.mbrowser.engine.PdfTextExtractor.openSession(appContext, docSrc)
                    session.use { app.mbrowser.engine.PdfNarrationAdapter.buildNarrationDocument(docSrc.name, docSrc, it) }
                } else {
                    app.mbrowser.engine.readLocalDocument(appContext, docSrc)
                }
            }.getOrNull() ?: return@withContext null
            val matches = doc.sections.mapIndexedNotNull { secIdx, sec ->
                val text = sec.text.ifBlank { sec.paragraphs.joinToString("\n") { it.text } }
                val pos = text.indexOf(query, ignoreCase = true)
                if (pos >= 0) {
                    val start = (pos - SEARCH_SNIPPET_BEFORE).coerceAtLeast(0)
                    val end = (pos + query.length + SEARCH_SNIPPET_AFTER).coerceAtMost(text.length)
                    "${sec.title.ifBlank { "Раздел ${secIdx + 1}" }}: …${text.substring(start, end).replace('\n', ' ')}…"
                } else null
            }.take(maxHits)
            matches.joinToString("\n").ifBlank { null }
        }
}

internal fun createEngineBinderCallbacks(
    pageTranslation: WebPageTranslationCoordinator,
): EngineBinderCallbacks = object : EngineBinderCallbacks {
    override fun hasActiveTranslation(): Boolean = pageTranslation.hasActiveJobs()
    override fun abortTranslation() = pageTranslation.abortTranslation()
    override fun handleDiscoveredTranslationImages(
        tabId: String,
        docId: String,
        docUrl: String,
        reportId: String,
        images: List<JSONObject>,
    ): Job? = pageTranslation.handleDiscoveredTranslationImages(tabId, docId, docUrl, reportId, images)

    override fun handleDiscoveredTranslationText(
        tabId: String,
        docId: String,
        docUrl: String,
        reportId: String,
        blocks: List<JSONObject>,
    ): Job? = pageTranslation.handleDiscoveredTranslationText(tabId, docId, docUrl, reportId, blocks)

    override fun acknowledgeTranslationDiscovery(
        tabId: String,
        docId: String,
        docUrl: String,
        reportId: String,
        job: Job?,
    ) = pageTranslation.acknowledgeTranslationDiscovery(tabId, docId, docUrl, reportId, job)
}

internal fun createOcrWebImageTranslator(
    appContext: Context,
    stateHolder: UiStateHolder,
    aiModels: AiModelsCoordinator,
    geckoEngine: MBrowserGeckoEngine,
    ocrManager: OcrEngineManager,
    translationModelStore: app.mbrowser.engine.translation.TranslationModelStore,
    translationEngine: app.mbrowser.engine.translation.TranslationEngine,
    pageTranslationCache: app.mbrowser.data.PageTranslationCache,
    seriesGlossaryCache: app.mbrowser.engine.translation.SeriesGlossaryCache,
    webCaptureHelper: WebImageCaptureHelper,
    translation: () -> TranslationModelsCoordinator,
    pageTranslation: () -> WebPageTranslationCoordinator,
): OcrWebImageTranslator = OcrWebImageTranslator(
    appContext = appContext,
    state = stateHolder,
    aiModels = aiModels,
    geckoEngine = geckoEngine,
    ocrManager = ocrManager,
    models = translationModelStore,
    translationEngine = translationEngine,
    pageTranslationCache = pageTranslationCache,
    seriesGlossaryCache = seriesGlossaryCache,
    captureHelper = webCaptureHelper,
    saveLogs = { tab, logs -> translation().saveTranslationLogs(tab, logs) },
    applyWebTranslation = { tabId, docId, docUrl, src, batch ->
        pageTranslation().applyWebTranslation(tabId, docId, docUrl, src, batch)
    },
    updateProgress = { tab, allowIdle, transform ->
        pageTranslation().updateTranslationProgress(tab, allowIdle, transform)
    },
)

internal fun createVisionWebImageTranslator(
    stateHolder: UiStateHolder,
    aiModels: AiModelsCoordinator,
    geckoEngine: MBrowserGeckoEngine,
    pageTranslationCache: app.mbrowser.data.PageTranslationCache,
    webCaptureHelper: WebImageCaptureHelper,
    ocrTranslator: OcrWebImageTranslator,
    pageTranslation: () -> WebPageTranslationCoordinator,
): VisionWebImageTranslator = VisionWebImageTranslator(
    state = stateHolder,
    aiResolver = aiModels,
    geckoEngine = geckoEngine,
    pageTranslationCache = pageTranslationCache,
    captureHelper = webCaptureHelper,
    ocrTranslator = ocrTranslator,
    updateProgress = { tab, allowIdle, transform ->
        pageTranslation().updateTranslationProgress(tab, allowIdle, transform)
    },
)

