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


internal data class StartupProfileBundle(
    val profiles: List<BrowserProfile>,
    val profile: BrowserProfile,
    val state: PersistedProfileState,
    val tab: BrowserTabState,
    val offlineFile: File?,
    val sessionState: String?,
    val initialPasswords: List<PasswordVaultEntry>,
    val adBlockBundle: AdBlockActiveBundle,
)

internal fun loadStartupProfileBundle(
    repo: MBrowserRepository,
    downloads: ArchiveDownloadsCoordinator,
    subscriptionStore: AdBlockSubscriptionStore,
    onPhase: (StartupPhase) -> Unit,
): StartupProfileBundle {
    val bytesPerMib = 1024L * 1024L
    val loadedProfiles = repo.loadProfiles().ifEmpty { DefaultData.defaultProfiles }
    val activeProfId = runCatching { repo.loadActiveProfileId() }.getOrDefault(loadedProfiles.first().id)
    val activeProf = loadedProfiles.firstOrNull { it.id == activeProfId } ?: loadedProfiles.first()
    val stored = repo.loadProfileState(activeProf)
    val profileState = stored.copy(downloads = stored.downloads.map(downloads::restoreFileDownload))
    onPhase(StartupPhase.ENGINE)
    val adBundle = subscriptionStore.activeRulesAndFiles(profileState.adBlockConfig)
    RustBridge.initKernel(
        adguardRules = adBundle.adguardRules,
        ublockRules = adBundle.ublockRules,
        adguardEnabled = profileState.adBlockConfig.adGuardEnabled,
        ublockEnabled = profileState.adBlockConfig.uBlockEnabled,
        maxCacheBytes = profileState.concurrencySettings.maxCacheBudgetMb.toLong() * bytesPerMib,
        perSiteQuotaBytes = profileState.concurrencySettings.perSiteQuotaMb.toLong() * bytesPerMib,
        cacheDir = repo.cacheDirectoryPath(activeProf.id),
    )
    if (adBundle.hasDownloadedLists || profileState.adBlockConfig.customRules.isNotEmpty()) {
        RustBridge.reloadAdblockFromFiles(
            RustBridge.AdBlockFilesReloadRequest(
                adguardRules = adBundle.adguardRules,
                ublockRules = adBundle.ublockRules,
                adguardFiles = adBundle.adguardFiles,
                ublockFiles = adBundle.ublockFiles,
                customRules = profileState.adBlockConfig.customRules,
                adguardEnabled = profileState.adBlockConfig.adGuardEnabled,
                ublockEnabled = profileState.adBlockConfig.uBlockEnabled,
                cacheDir = adBundle.cacheDirPath,
                fingerprint = adBundle.fingerprint,
            ),
        )
    }
    onPhase(StartupPhase.SESSION)
    val tab = profileState.tabs.firstOrNull { it.id == profileState.activeTabId } ?: profileState.tabs.first()
    val sessionState = if (!tab.isOffline && !app.mbrowser.data.NewTabTitleUtil.isNewTabHome(tab, profileState.customization.homepageUrl)) {
        repo.loadTabSessionState(activeProf.id, tab.id)
    } else {
        null
    }
    val initialPasswords = runCatching { repo.loadPasswords(activeProf.id) }.getOrDefault(emptyList())
    return StartupProfileBundle(
        profiles = loadedProfiles,
        profile = activeProf,
        state = profileState,
        tab = tab,
        offlineFile = downloads.restoredOfflineFile(tab, profileState.readingList),
        sessionState = sessionState,
        initialPasswords = initialPasswords,
        adBlockBundle = adBundle,
    )
}

internal fun buildInitialUiState(
    profilesList: List<BrowserProfile>,
    activeProf: BrowserProfile,
    profileState: PersistedProfileState,
    activeTab: BrowserTabState,
    initialPasswords: List<PasswordVaultEntry>,
): MBrowserUiState {
    val cleanTabs = profileState.tabs.map { if (it.readerMode) it.copy(readerMode = false) else it }
    val cleanClosed = profileState.closedTabs.map { rec ->
        if (rec.tab.readerMode) rec.copy(tab = rec.tab.copy(readerMode = false)) else rec
    }
    val cleanActive = if (activeTab.readerMode) activeTab.copy(readerMode = false) else activeTab
    val display = resolveTabDisplayState(cleanActive, profileState.customization.homepageUrl)
    return MBrowserUiState(
        profiles = profilesList,
        activeProfileId = activeProf.id,
        tabs = cleanTabs,
        closedTabs = cleanClosed,
        activeTabId = cleanActive.id,
        tabGroups = profileState.tabGroups,
        addressInput = display.addressInput,
        showNewTabHome = display.showNewTabHome,
        bookmarks = profileState.bookmarks,
        libraryBooks = profileState.libraryBooks,
        opdsCatalogs = profileState.opdsCatalogs,
        readingList = profileState.readingList,
        history = profileState.history,
        downloads = profileState.downloads,
        passwords = initialPasswords,
        proxyProfiles = profileState.proxyProfiles.ifEmpty { DefaultData.defaultProxyProfiles },
        siteProxyRules = profileState.siteProxyRules,
        globalProxyId = profileState.globalProxyId,
        incognitoDefaultProxyId = profileState.incognitoDefaultProxyId,
        proxyKillSwitch = profileState.proxyKillSwitch,
        adBlockConfig = profileState.adBlockConfig,
        fingerprintConfig = profileState.fingerprintConfig,
        cameraPrivacyConfig = profileState.cameraPrivacyConfig,
        sitePermissions = profileState.sitePermissions,
        aiProviders = profileState.aiProviders,
        aiApiKeys = profileState.aiApiKeys,
        aiModels = profileState.aiModels,
        ttsVoices = profileState.ttsVoices,
        aiFeatureRouting = profileState.aiFeatureRouting,
        concurrencySettings = profileState.concurrencySettings,
        aiLogs = profileState.aiLogs.take(AiModelsCoordinator.MAX_AI_LOG_ENTRIES).withinImageBudget(),
        logVisibility = profileState.logVisibility,
        readerPreferences = profileState.readerPreferences,
        customization = profileState.customization,
        ocrSettings = profileState.ocrSettings,
        translationSettings = profileState.translationSettings,
        agentConversations = profileState.agentConversations,
        activeAgentConversationId = profileState.activeConversationId,
        agentSelectedModelId = profileState.agentConversations.firstOrNull { it.id == profileState.activeConversationId }?.selectedModelId,
        siteCachedImageHosts = profileState.siteCachedImageHosts,
        siteZoomLevels = profileState.siteZoomLevels,
        cloudSyncConfig = profileState.cloudSyncConfig,
    )
}

internal fun createMediaFindCoordinator(
    stateHolder: UiStateHolder,
    geckoEngine: MBrowserGeckoEngine,
): BrowserMediaFindCoordinator = BrowserMediaFindCoordinator(
    state = stateHolder,
    enginePort = BrowserMediaFindCoordinator.createAndroidPort(geckoEngine),
    mediaState = geckoEngine.mediaBridge.mediaState,
    onPlay = geckoEngine.mediaBridge::play,
    onPause = geckoEngine.mediaBridge::pause,
    onStopMedia = geckoEngine.mediaBridge::stop,
    onNextTrack = geckoEngine.mediaBridge::nextTrack,
    onPrevTrack = geckoEngine.mediaBridge::previousTrack,
)

internal data class IntegrationCoordinatorRefs(
    val profiles: ProfileCustomizationCoordinator,
    val chrome: BrowserChromeCoordinator,
    val downloads: () -> ArchiveDownloadsCoordinator,
    val tabs: () -> NavigationTabsCoordinator,
    val agent: () -> AiAgentCoordinator,
    val engineBinder: () -> GeckoEngineBinder,
)

internal fun createIntegrationCoordinator(
    stateHolder: UiStateHolder,
    persistencePort: ProfilePersistencePort,
    privacy: PrivacyProxyCoordinator,
    deps: IntegrationPlatformDeps,
    refs: IntegrationCoordinatorRefs,
    scope: kotlinx.coroutines.CoroutineScope,
): BrowserIntegrationCoordinator = BrowserIntegrationCoordinator(
    state = stateHolder,
    persistence = persistencePort,
    proxyPort = privacy,
    deps = deps,
    hooks = object : IntegrationActionHooks {
        override fun updateCustomization(block: app.mbrowser.data.CustomizationConfig.() -> app.mbrowser.data.CustomizationConfig) =
            refs.profiles.updateCustomization(block)
        override fun syncEngineConfig() = refs.engineBinder().syncEngineConfig()
        override fun updateAdBlock(block: app.mbrowser.data.AdBlockConfig.() -> app.mbrowser.data.AdBlockConfig) =
            privacy.updateAdBlock(block)
        override fun upsertDownload(entry: DownloadTaskEntry) = refs.downloads().upsertDownload(entry)
        override fun openPdfFile(file: File, title: String) {
            stateHolder.update {
                it.copy(localDocument = app.mbrowser.engine.LocalDocumentSource(name = title, path = file.absolutePath))
            }
        }
        override fun openExternalUrl(url: String, incognito: Boolean?) =
            refs.tabs().openExternalUrl(url, incognito = incognito)
        override fun createIncognitoTab() {
            refs.tabs().createTab(incognito = true)
            refs.chrome.navigateScreen(MBrowserScreen.BROWSER)
        }
        override fun openAssistantWithPrompt(prompt: String, openSheet: Boolean) {
            if (prompt.isNotBlank()) {
                stateHolder.update {
                    it.copy(showAgentSheet = true, showAgentHistory = false, agentUsePageContext = false, agentDraftSeed = prompt)
                }
            } else if (openSheet) {
                refs.agent().openAgentSheet()
            }
        }
        override fun navigateScreen(screen: MBrowserScreen) = refs.chrome.navigateScreen(screen)
    },
    scope = scope,
)

internal fun createWebPageTranslationCoordinator(
    appContext: Context,
    stateHolder: UiStateHolder,
    persistencePort: ProfilePersistencePort,
    diagnostics: DataMemoryDiagnosticsCoordinator,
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
    maintenance: () -> MemoryMaintenanceCoordinator,
    scope: kotlinx.coroutines.CoroutineScope,
): WebPageTranslationCoordinator {
    val ocrTranslator = createOcrWebImageTranslator(
        appContext, stateHolder, aiModels, geckoEngine, ocrManager, translationModelStore,
        translationEngine, pageTranslationCache, seriesGlossaryCache, webCaptureHelper, translation, pageTranslation,
    )
    val visionTranslator = createVisionWebImageTranslator(
        stateHolder, aiModels, geckoEngine, pageTranslationCache, webCaptureHelper, ocrTranslator, pageTranslation,
    )
    return WebPageTranslationCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        logger = diagnostics,
        aiModels = aiModels,
        geckoEngine = geckoEngine,
        pageTranslationCache = pageTranslationCache,
        translationModels = translationModelStore,
        translationEngine = translationEngine,
        captureHelper = webCaptureHelper,
        ocrTranslator = ocrTranslator,
        visionTranslator = visionTranslator,
        translationResult = { block -> translation().translationResult(block) },
        saveTranslationLogs = { tab, logs -> translation().saveTranslationLogs(tab, logs) },
        markTranslationActivity = { maintenance().markTranslationActivity() },
        refreshCacheStats = { diagnostics.refreshCacheStats() },
        scope = scope,
    )
}

internal suspend fun transcribeAudioBytesOffline(
    store: app.mbrowser.engine.translation.TranslationModelStore,
    bytes: ByteArray,
): Result<String> = runCatching {
    val memSource = object : android.media.MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position < 0 || position >= bytes.size) return -1
            val start = position.toInt()
            val n = minOf(size, bytes.size - start)
            bytes.copyInto(buffer, offset, start, start + n)
            return n
        }
        override fun getSize(): Long = bytes.size.toLong()
        override fun close() = Unit
    }
    val processor = app.mbrowser.engine.sts.SpeechProcessor(
        store,
        app.mbrowser.engine.sts.StsOptions(mode = app.mbrowser.engine.sts.StsMode.TRANSCRIBE_ONLY, source = "auto"),
        endpoints = null,
    )
    val result = processor.transcribe(app.mbrowser.engine.sts.SpeechMedia.Web(memSource), 0L) { _, _ -> }
    result.cues.joinToString("\n") { it.text }
}.onFailure { err ->
    if (err is kotlinx.coroutines.CancellationException) throw err
}

internal fun createOpdsCatalogCoordinator(
    appContext: Context,
    stateHolder: UiStateHolder,
    persistencePort: ProfilePersistencePort,
    privacy: PrivacyProxyCoordinator,
    docs: LocalLibraryDocumentsCoordinator,
    scope: kotlinx.coroutines.CoroutineScope,
): OpdsCatalogCoordinator = OpdsCatalogCoordinator(
    cacheDir = appContext.cacheDir,
    state = stateHolder,
    persistence = persistencePort,
    proxyPort = privacy,
    docs = docs,
    scope = scope,
)
