package app.mbrowser.viewmodel

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mbrowser.R
import app.mbrowser.data.AppLogEntry
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.NewTabTitleUtil.isDefaultNewTabTitle
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.DownloadNotifications
import app.mbrowser.engine.DownloadRuntimeRegistry
import app.mbrowser.engine.FileDownloadService
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.TabPreviewStore
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.appStr
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrModelStore
import app.mbrowser.engine.secondaryDownloadNetwork
import app.mbrowser.engine.sts.PiperLocalTtsSynthesizer
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.ModelDownloads
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.SeriesGlossaryCache
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationProgressState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Thin composition root for the browser screen hierarchy.
 * Owns shared reactive state, engine/repository singletons, and wires cohesive domain coordinators.
 */
class MBrowserViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val repo = MBrowserRepository(appContext)
    val geckoEngine = MBrowserGeckoEngine(appContext)
    private val stateHolder = UiStateHolder()
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    private val fileTransfer = HttpFileTransfer(
        interactive = { stateHolder.value.let { it.activePageLoad != null || it.isAgentBusy || it.isTranslating } },
        metered = { connectivity?.isActiveNetworkMetered ?: true },
        secondaryNetwork = { connectivity?.secondaryDownloadNetwork() },
    )
    val ocrManager = OcrEngineManager(
        appContext,
        OcrModelStore(appContext, fileTransfer) { url, _ -> privacy.modelTransferOptions(url, stateHolder.value) },
    )
    private val downloadNotifications by lazy { DownloadNotifications(appContext) }
    private val downloadManagerLazy = lazy {
        DownloadManagerEngine(
            scope = DownloadRuntimeRegistry.processScope,
            downloadsDir = repo.downloadsDirectory(),
            onUpdate = { updated -> downloads.upsertDownload(updated) },
            transfer = fileTransfer,
        )
    }
    private val downloadManager: DownloadManagerEngine by downloadManagerLazy
    private val subscriptionStore by lazy { AdBlockSubscriptionStore(appContext.filesDir) }
    private val tabPreviews by lazy { TabPreviewStore(appContext.cacheDir) }
    private val pageTranslationCache = PageTranslationCache()
    private val persistencePort = ProfilePersistenceAdapter(repo, stateHolder, viewModelScope)

    private val _activeWebPrompt = MutableStateFlow<WebPromptRequest?>(null)
    val activeWebPrompt: StateFlow<WebPromptRequest?> = _activeWebPrompt.asStateFlow()
    private val _startupPhase = MutableStateFlow(StartupPhase.PROFILE)
    val startupPhase: StateFlow<StartupPhase> = _startupPhase.asStateFlow()
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    val uiState: StateFlow<MBrowserUiState> = stateHolder.flow
    val stableUiState: StateFlow<MBrowserUiState> = stateHolder.flow.mapState { it.withoutLiveFields() }
    val pageLoadStatus: StateFlow<PageLoadStatus> = stateHolder.flow.mapState { it.pageLoadStatus() }
    val pageProgress: StateFlow<Int> = stateHolder.flow.mapState { it.pageProgress }
    val activePageLoad: StateFlow<PageLoadState?> = stateHolder.flow.mapState { it.activePageLoad }
    val downloadsFlow: StateFlow<List<DownloadTaskEntry>> = stateHolder.flow.mapState { it.downloads }
    val totalBlockedCount: StateFlow<Long> = stateHolder.flow.mapState { it.adBlockConfig.totalBlockedCount }
    val translationProgress: StateFlow<TranslationProgressState> = stateHolder.flow.mapState { it.translationProgress }
    val imageTranslationStatuses: StateFlow<Map<String, ImageTranslationStatus>> =
        stateHolder.flow.mapState { it.imageTranslationStatuses }
    val agentLiveReply: StateFlow<AgentLiveReply?> = stateHolder.flow.mapState { it.agentLiveReply }
    val appLogs: StateFlow<List<AppLogEntry>> = stateHolder.flow.mapState { it.appLogs }
    val blockedEvents: StateFlow<List<BlockedTrackerEvent>> = stateHolder.flow.mapState { it.blockedEvents }
    val archiveProgress: StateFlow<Map<String, ArchiveProgress>> = stateHolder.flow.mapState { it.archiveProgress }

    private var pendingStartupUrl: String? = null
    private var pendingStartupProfileId: String? = null
    private var pendingStartupIncognito: Boolean? = null
    private var pendingStartupDocument: Uri? = null

    val diagnostics = DataMemoryDiagnosticsCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        pageTranslationCache = pageTranslationCache,
        env = AndroidDiagnosticsEnvironment(appContext, repo, geckoEngine),
        scope = viewModelScope,
        onCacheCleared = { host -> tabs.pageCache.clearCachedUrls(host) },
    )

    val privacy: PrivacyProxyCoordinator = PrivacyProxyCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        enginePort = createPrivacyEnginePort(geckoEngine, { engineBinder }, { tabs }),
        scope = viewModelScope,
    )

    val profiles: ProfileCustomizationCoordinator = ProfileCustomizationCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        mediaGateway = AndroidProfileMediaGateway(appContext, repo),
        hooks = createProfileSwitchHooks(
            stateHolder = stateHolder,
            geckoEngine = geckoEngine,
            ocrManager = ocrManager,
            downloadManager = downloadManagerLazy,
            diagnostics = diagnostics,
            agent = { agent },
            docs = { docs },
            downloads = { downloads },
            pageTranslation = { pageTranslation },
            chrome = { chrome },
            engineBinder = { engineBinder },
            integrations = { integrations },
            clearTransientCoordinators = {
                library.clearTransientState()
                opds.clearTransientState()
                cloudSync.clearTransientState()
                tor.clearTransientState()
                agent.clearTransientState()
                offlineAgentCoordinator.clearSensitiveReadHistory()
                dubbing.stop()
                geckoEngine.pageActions.clearIncognitoTempArtifacts()
                File(appContext.cacheDir, "incognito_pdf").takeIf { it.isDirectory }?.deleteRecursively()
            },
            onSwitchPluginsProfile = { profId ->
                plugins.initForProfile(profId, app.mbrowser.engine.PluginPackageRepository.pluginsDirectoryPath(appContext, profId))
            },
        ),
        scope = viewModelScope,
    )

    val updates = UpdateBackupCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        logger = diagnostics,
        proxyPort = privacy,
        gateway = AndroidUpdateBackupGateway(appContext, repo, fileTransfer),
        scope = viewModelScope,
        onUpdateCustomization = { block -> profiles.updateCustomization(block) },
        onOpenUrlInBrowser = { url -> tabs.navigateToInput(url) },
        isPasswordsUnlocked = { integrations.isPasswordsAccessAllowed() },
        isPasswordsSessionUnlocked = { integrations.biometricState.value.passwordsUnlocked },
    )
    val appUpdateState: StateFlow<AppUpdateUiState> = updates.appUpdateState
    val dataBackupState: StateFlow<DataBackupUiState> = updates.dataBackupState

    private val translationModelStore = TranslationModelStore(application, fileTransfer)

    val aiModels = AiModelsCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        gateway = RepoAiModelsGateway(repo),
        scope = viewModelScope,
        localTtsSynthesizer = PiperLocalTtsSynthesizer(translationModelStore),
    )

    internal val siteImageCache = SiteImageCacheCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        proxyPort = privacy,
        geckoEngine = geckoEngine,
        syncEngineConfig = { engineBinder.syncEngineConfig() },
        refreshCacheStats = { diagnostics.refreshCacheStats() },
        scope = viewModelScope,
    )

    private val pageLoadTracker = PageLoadTracker(stateHolder, privacy, viewModelScope)

    val chrome: BrowserChromeCoordinator = BrowserChromeCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        refreshPort = createLibraryRefreshPort(appContext, repo) { downloads },
        diagnosticsPort = createChromeDiagnosticsPort(diagnostics),
        updateCustomization = profiles::updateCustomization,
        scope = viewModelScope,
        canAutoHideChromeBlocked = {
            mediaFind.fullscreenState.value.isFullscreen || mediaFind.findState.value.visible
        },
        isArchiveInProgress = { id -> downloads.isArchiveInProgress(id) },
    )

    private val translationEngine = TranslationEngine(pageTranslationCache, translationModelStore)
    private val seriesGlossaryCache by lazy { SeriesGlossaryCache(File(appContext.filesDir, "translation-glossaries")) }
    private val webCaptureHelper = WebImageCaptureHelper(
        state = stateHolder,
        proxyPort = privacy,
        aiResolver = aiModels,
        privacy = privacy,
        geckoEngine = geckoEngine,
        ocrManager = ocrManager,
        models = translationModelStore,
        pageTranslationCache = pageTranslationCache,
    )

    val translation: TranslationModelsCoordinator = TranslationModelsCoordinator(
        appContext = appContext,
        state = stateHolder,
        persistence = persistencePort,
        logger = diagnostics,
        proxyPort = privacy,
        aiModels = aiModels,
        pageTranslationCache = pageTranslationCache,
        translationModels = translationModelStore,
        translationEngine = translationEngine,
        seriesGlossaryCache = seriesGlossaryCache,
        captureHelper = webCaptureHelper,
        abortWebTranslation = { pageTranslation.abortTranslation() },
        scope = viewModelScope,
    )

    val pageTranslation: WebPageTranslationCoordinator = createWebPageTranslationCoordinator(
        appContext, stateHolder, persistencePort, diagnostics, aiModels, geckoEngine, ocrManager,
        translationModelStore, translationEngine, pageTranslationCache, seriesGlossaryCache,
        webCaptureHelper, { translation }, { pageTranslation }, { maintenance }, viewModelScope,
    )

    private val libraryGateway = AndroidLibraryPlatformGateway(appContext, repo, geckoEngine)

    val library: LibraryBookmarksCoordinator = LibraryBookmarksCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        gateway = libraryGateway,
        hooks = createLibraryTabHooks(persistencePort, { tabs }, { downloads }),
        scope = viewModelScope,
    )

    val docs: LocalLibraryDocumentsCoordinator = LocalLibraryDocumentsCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        proxyPort = privacy,
        gateway = libraryGateway,
        upsertDownload = { entry -> downloads.upsertDownload(entry) },
        scope = viewModelScope,
        isReady = { _ready.value },
        onQueueStartupDocument = { uri -> pendingStartupDocument = uri },
    )

    val downloads: ArchiveDownloadsCoordinator = ArchiveDownloadsCoordinator(
        appContext = appContext,
        state = stateHolder,
        repo = repo,
        persistence = persistencePort,
        proxyPort = privacy,
        geckoEngine = geckoEngine,
        downloadManager = downloadManager,
        downloadNotifications = downloadNotifications,
        modelDownloadsActive = { ModelDownloads.active.value.keys },
        isReady = { _ready.value },
        navigateScreen = { screen -> chrome.navigateScreen(screen) },
        navigateToInput = { raw -> tabs.navigateToInput(raw) },
        selectLibraryTab = { tab -> chrome.selectLibraryTab(tab) },
        scope = viewModelScope,
    )

    val maintenance: MemoryMaintenanceCoordinator = MemoryMaintenanceCoordinator(
        appContext = appContext,
        state = stateHolder,
        persistence = persistencePort,
        logger = diagnostics,
        geckoEngine = geckoEngine,
        ocrManager = ocrManager,
        sessionStorage = object : MaintenanceSessionStorage {
            override fun saveTabSessionState(profileId: String, tabId: String, serialized: String) =
                repo.saveTabSessionState(profileId, tabId, serialized)
        },
        pageLoadTracker = pageLoadTracker,
        clearDiscoveryCache = { pageTranslation.clearDiscoveryOutcomes() },
        isReady = { _ready.value },
        scope = viewModelScope,
    )

    val tabs: NavigationTabsCoordinator = NavigationTabsCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        proxyPort = privacy,
        enginePort = AndroidNavigationEnginePort(appContext, repo, geckoEngine),
        pageLoadTracker = pageLoadTracker,
        hooks = createNavigationHooks(
            isReady = { _ready.value },
            onQueueStartupUrl = { url, profileId, incognito ->
                pendingStartupUrl = url
                pendingStartupProfileId = profileId
                pendingStartupIncognito = incognito
            },
            profiles = profiles,
            chrome = chrome,
            downloads = { downloads },
            activeWebPrompt = _activeWebPrompt,
            pointActions = { pointActions },
            siteImageCache = siteImageCache,
            maintenance = maintenance,
            pageTranslation = pageTranslation,
            pageTranslationCache = pageTranslationCache,
            engineBinder = { engineBinder },
            onEvictTabPreview = { tabId -> integrations.evictTabPreview(tabId) },
            onBeforeActiveTabChanged = { outgoingTabId ->
                if (mediaFind.findState.value.visible) mediaFind.closeFindInPage(outgoingTabId)
            },
        ),
        scope = viewModelScope,
    )

    val pointActions: PointMediaActionsCoordinator = PointMediaActionsCoordinator(
        appContext = appContext,
        state = stateHolder,
        repo = repo,
        persistence = persistencePort,
        proxyPort = privacy,
        aiResolver = aiModels,
        pageTranslationCache = pageTranslationCache,
        geckoEngine = geckoEngine,
        activeWebPrompt = _activeWebPrompt,
        refreshCacheStats = { diagnostics.refreshCacheStats() },
        translationBridge = createPointMediaTranslationBridge(webCaptureHelper, translation),
        navHooks = object : PointNavigationHooks {
            override fun createTab(incognito: Boolean, url: String?) =
                tabs.createTab(incognito = incognito, url = url ?: stateHolder.value.customization.homepageUrl)
            override fun navigateToUrl(rawInput: String) = tabs.navigateToUrl(rawInput)
            override fun upsertDownload(entry: DownloadTaskEntry) = downloads.upsertDownload(entry)
        },
        scope = viewModelScope,
    )

    val pointText: PointTextAudioCoordinator = PointTextAudioCoordinator(
        appContext = appContext,
        state = stateHolder,
        repo = repo,
        persistence = persistencePort,
        proxyPort = privacy,
        aiResolver = aiModels,
        pageTranslationCache = pageTranslationCache,
        geckoEngine = geckoEngine,
        translateSnippetQuick = { text, useCache, lang -> translation.translateSnippetQuickDetailed(text, useCache, lang) },
        upsertDownload = { entry -> downloads.upsertDownload(entry) },
        scope = viewModelScope,
        offlineTranscribeBytes = { bytes -> transcribeAudioBytesOffline(translationModelStore, bytes) },
        isOfflineTranscribeReady = { translationModelStore.installedPath("sts-sensevoice") != null },
    )

    private val agentActionsHandler = AgentActionsHandler(
        state = stateHolder,
        geckoEngine = geckoEngine,
        settingsHooks = object : AgentSettingsHooks {
            override fun updateCustomization(update: CustomizationConfig.() -> CustomizationConfig) = profiles.updateCustomization(update)
            override fun updateReaderPreferences(update: ReaderPreferences.() -> ReaderPreferences) =
                profiles.updateReaderPreferences(update)
            override fun restoreChrome() = chrome.restoreChrome()
            override fun syncEngineConfig() = engineBinder.syncEngineConfig()
        },
    )

    private val offlineAgentCoordinator = OfflineAgentCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        geckoEngine = geckoEngine,
        actionsHandler = agentActionsHandler,
        navHooks = createOfflineAgentNavHooks(
            appContext, geckoEngine, stateHolder, { tabs }, chrome, { downloads }, { pageTranslation }, privacy,
        ),
        offlineModelTitle = { translation.offlineAgentPack.displayTitle },
        scope = viewModelScope,
        onLocalLlmActivity = { maintenance.markLocalLlmActivity() },
    )

    val agent: AiAgentCoordinator = AiAgentCoordinator(
        state = stateHolder,
        persistence = persistencePort,
        logger = diagnostics,
        aiResolver = aiModels,
        geckoEngine = geckoEngine,
        gateway = AndroidAgentPlatformGateway(appContext, repo),
        actionsHandler = agentActionsHandler,
        offlineCoordinator = offlineAgentCoordinator,
        offlineModelFile = { translation.offlineAgentModelFile() },
        isOfflineModelInstalled = { translation.isOfflineAgentInstalled() },
        scope = viewModelScope,
        resolveLocalLlm = { id -> translation.localLlms.resolveModel(id) },
        defaultLocalLlm = { translation.localLlms.defaultAgentModel() },
    )

    val mediaFind: BrowserMediaFindCoordinator = createMediaFindCoordinator(stateHolder, geckoEngine)
    internal val dubbing = DubbingCoordinator(
        context = appContext,
        state = stateHolder,
        models = translationModelStore,
        ai = aiModels,
        gecko = geckoEngine,
        scope = viewModelScope,
        readTtsSkillContent = repo::readTtsSkillContent,
    )
    val opds: OpdsCatalogCoordinator = createOpdsCatalogCoordinator(appContext, stateHolder, persistencePort, privacy, docs, viewModelScope)
    private val level3Deps = Level3CoordinatorsWiring(
        appContext = appContext,
        repo = repo,
        stateHolder = stateHolder,
        persistencePort = persistencePort,
        privacy = privacy,
        geckoEngine = geckoEngine,
        engineBinder = { engineBinder },
        tabs = { tabs },
        isPasswordsUnlocked = { integrations.isPasswordsAccessAllowed() },
        scope = viewModelScope,
        library = { library },
        profiles = { profiles },
        downloads = { downloads },
        pageTranslation = { pageTranslation },
        privacyRef = { privacy },
        integrations = { integrations },
    )
    val cloudSync: CloudSyncCoordinator = createCloudSyncCoordinator(level3Deps)
    val extensions: ExtensionsCoordinator = createExtensionsCoordinator(level3Deps)
    val tor: TorTransportCoordinator = createTorTransportCoordinator(level3Deps)
    val plugins: PluginsCoordinator = createPluginsCoordinator(level3Deps)

    val integrations: BrowserIntegrationCoordinator = createIntegrationCoordinator(
        stateHolder = stateHolder,
        persistencePort = persistencePort,
        privacy = privacy,
        deps = IntegrationPlatformDeps(appContext, repo, geckoEngine, subscriptionStore, tabPreviews) { _ready.value },
        refs = IntegrationCoordinatorRefs(profiles, chrome, { downloads }, { tabs }, { agent }, { engineBinder }),
        scope = viewModelScope,
    )

    private val engineBinder: GeckoEngineBinder = GeckoEngineBinder(
        state = stateHolder,
        persistence = persistencePort,
        logger = diagnostics,
        geckoEngine = geckoEngine,
        pageLoadTracker = pageLoadTracker,
        chrome = chrome,
        tabs = tabs,
        maintenance = maintenance,
        library = library,
        downloads = downloads,
        siteImageCache = siteImageCache,
        activeWebPrompt = _activeWebPrompt,
        loadPersistedSession = repo::loadTabSessionState,
        callbacks = createEngineBinderCallbacks(pageTranslation),
        scope = viewModelScope,
        subscriptionStore = subscriptionStore,
        onPagePluginEvent = { stage, tabId, url, title, incog ->
            plugins.onPageEvent(stage, tabId, url, title, incog)
        },
    )

    init {
        ModelDownloads.notifierFactory = { DownloadNotifications(it) }
        DownloadRuntimeRegistry.onStartService = {
            runCatching {
                ContextCompat.startForegroundService(appContext, Intent(appContext, FileDownloadService::class.java))
            }
        }
        geckoEngine.onFullScreenChanged = { tabId, fullScreen -> mediaFind.onFullscreenChanged(tabId, fullScreen) }
        geckoEngine.onFullScreenMediaChanged = { tabId, fullScreen, width, height ->
            mediaFind.onFullscreenChanged(tabId, fullScreen, width, height)
        }
        viewModelScope.launch { ModelDownloads.messages.collect(diagnostics::notifyStatus) }
        viewModelScope.launch {
            translation.modelCatalogRevision.collect {
                if (stateHolder.value.activeScreen == MBrowserScreen.DATA_MEMORY) diagnostics.refreshDataMemory()
            }
        }
        viewModelScope.launch {
            var previousTabId = stateHolder.value.activeTabId
            stateHolder.flow
                .map { it.activeTabId to it.activeScreen }
                .distinctUntilChanged()
                .drop(1)
                .collect { (nextTabId, _) ->
                    val switchedTab = previousTabId != nextTabId
                    if (mediaFind.findState.value.visible) {
                        mediaFind.closeFindInPage(previousTabId)
                    }
                    if (switchedTab) mediaFind.onActiveTabChanged(nextTabId)
                    previousTabId = nextTabId
                }
        }
        engineBinder.wireCallbacks()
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
        viewModelScope.launch { loadStartupProfile() }
    }

    private suspend fun loadStartupProfile() {
        val (bundle, initialState) = withContext(Dispatchers.IO) {
            app.mbrowser.engine.translation.PreparedCleanCanvas.cleanupStaleSpillFiles()
            File(appContext.cacheDir, "dubbing").takeIf(File::isDirectory)?.deleteRecursively()
            File(appContext.cacheDir, "print").takeIf(File::isDirectory)?.deleteRecursively()
            File(appContext.cacheDir, "web_uploads").takeIf(File::isDirectory)?.deleteRecursively()
            File(appContext.cacheDir, "incognito_pdf").takeIf(File::isDirectory)?.deleteRecursively()
            File(appContext.cacheDir, "incognito_archives").takeIf(File::isDirectory)?.deleteRecursively()
            File(appContext.cacheDir, "incognito_media").takeIf(File::isDirectory)?.deleteRecursively()
            val loaded = loadStartupProfileBundle(repo, downloads, subscriptionStore) { _startupPhase.value = it }
            loaded to buildInitialUiState(loaded.profiles, loaded.profile, loaded.state, loaded.tab, loaded.initialPasswords)
        }
        val activeProf = bundle.profile
        val profileState = bundle.state
        val activeTab = bundle.tab
        val offlineFile = bundle.offlineFile
        if (!app.mbrowser.data.NewTabTitleUtil.isNewTabHome(activeTab, profileState.customization.homepageUrl)) {
            engineBinder.setPreloadedSession(activeTab.id, bundle.sessionState)
        }
        if (offlineFile != null) geckoEngine.offline.prepareOfflineFile(activeTab.id, offlineFile)
        stateHolder.value = initialState

        diagnostics.log(
            appStr(R.string.common_ui, "UI"),
            "INFO",
            appStr(R.string.vm_session_started, "Browser session started"),
            mapOf("profile" to activeProf.name),
        )
        plugins.initForProfile(
            activeProf.id,
            app.mbrowser.engine.PluginPackageRepository.pluginsDirectoryPath(appContext, activeProf.id),
            syncConfig = false,
        )
        engineBinder.syncInitialEngineConfig(bundle.adBlockBundle)
        _startupPhase.value = StartupPhase.READY
        _ready.value = true
        integrations.runPendingStartupAction()
        integrations.maybeAutoUpdateAdBlockSubscriptions()
        updates.maybeAutoCheckAppUpdates()
        pendingStartupUrl?.let { url ->
            val targetProfile = pendingStartupProfileId
            val targetIncog = pendingStartupIncognito
            pendingStartupUrl = null
            pendingStartupProfileId = null
            pendingStartupIncognito = null
            tabs.openExternalUrl(url, profileId = targetProfile, incognito = targetIncog)
        }
        maintenance.startPeriodicMaintenanceLoop()
        viewModelScope.launch(Dispatchers.IO) {
            repo.pruneTabSessionStates(activeProf.id, profileState.tabs.map { it.id }.toSet())
        }
        if (downloads.openDownloadsOnStartup) downloads.openDownloadsFromNotification()
        if (downloads.openModelCatalogOnStartup) downloads.openModelCatalogFromNotification()
        if (downloads.openOfflineAgentModelsOnStartup) downloads.openOfflineAgentModels()
        pendingStartupDocument?.let { uri ->
            pendingStartupDocument = null
            docs.openDocumentFromUri(uri)
        }
    }

    fun onAppForegrounded() = maintenance.onAppForegrounded()

    fun onAppBackgrounded() = maintenance.onAppBackgrounded()

    override fun onCleared() {
        dubbing.close()
        aiModels.tts.releaseLocalTts()
        OfflineMlRuntimePool.tryEvictIdle()
        ocrManager.paddle.releaseSessions()
        persistencePort.close()
        geckoEngine.dispose()
        super.onCleared()
    }
}
