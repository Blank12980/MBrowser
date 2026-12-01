package app.mbrowser.viewmodel

import android.app.Application
import android.app.ActivityManager
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.mbrowser.data.*
import app.mbrowser.engine.ArchiveWorkInput
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.DownloadNotifications
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.PageArchiveWorker
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.isSupportedImageFilename
import app.mbrowser.engine.isSupportedImageMime
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.CachedImageText
import app.mbrowser.engine.translation.asImageRegions
import app.mbrowser.engine.translation.bitmapFingerprint
import app.mbrowser.engine.translation.decodeOriginalTranslationBitmap
import app.mbrowser.engine.translation.encodeWebTranslationBitmap
import app.mbrowser.engine.translation.PdfPageTranslation
import app.mbrowser.engine.translation.nativeTranslationRegions
import app.mbrowser.engine.translation.attachComicLayout
import app.mbrowser.engine.translation.comicRecognitionAreas
import app.mbrowser.engine.translation.detectComicRegions
import app.mbrowser.engine.translation.withSoundEffects
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.engine.translation.TranslationSourceKind
import app.mbrowser.engine.translation.TranslationSourceRef
import app.mbrowser.engine.translation.translationWindows
import app.mbrowser.engine.translation.imagePixelBounds
import app.mbrowser.engine.translation.intersectionFraction
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.XiaomiOcrEngine
import app.mbrowser.engine.readLocalDocument
import app.mbrowser.engine.readBounded
import app.mbrowser.engine.supportsLocalDocument
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ImageOverlayBlockDto
import app.mbrowser.rust.ImageOverlayItemResultDto
import app.mbrowser.rust.NativeBookmarkDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.withoutPrivatePayload
import app.mbrowser.rust.SiteStorageUsageDto
import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.TextTranslationBatchResponseDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

enum class MBrowserScreen(val title: String) {
    BROWSER("Обзор"),
    ADDRESS_EDITOR("Ввод адреса"),
    TABS("Вкладки"),
    LIBRARY("Библиотека"),
    PRIVACY("Приватность"),
    SETTINGS_HUB("Настройки"),
    PROFILES("Профили"),
    APPEARANCE("Оформление"),
    SEARCH_SETTINGS("Поисковые системы"),
    HOME_SETTINGS("Стартовая страница"),
    TRANSLATION_SETTINGS("Перевод страниц"),
    STORAGE("Память и потоки"),
    MODELS("Модели ИИ"),
    AI_STATS("Статистика ИИ"),
    AI_REQUEST_DETAIL("Детали запроса ИИ"),
    HELP_FAQ("Справка"),
    DEVELOPER_HUB("Для разработчиков"),
    DEVELOPER_LOGS("Журнал приложения"),
    DEVELOPER_STRESS("Стресс-тест"),
    DEVELOPER_DIAGNOSTICS("Диагностика"),
}

enum class LibrarySubTab(val label: String) {
    BOOKMARKS("Закладки"),
    READING_LIST("Офлайн"),
    HISTORY("История"),
    DOWNLOADS("Загрузки"),
    PASSWORDS("Пароли"),
}

enum class StartupPhase(val label: String, val progress: Float) {
    PROFILE("Открываем профиль", 0.2f),
    ENGINE("Настраиваем движок", 0.5f),
    SESSION("Восстанавливаем вкладку", 0.8f),
    READY("Готово", 1f),
}

data class AgentLiveReply(
    val conversationId: String,
    val text: String = "",
    val phase: String = "Подготовка запроса",
    val model: String = "",
    val reasoning: String = "",
    val reasoningTokens: Long? = null,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val ttftMs: Long? = null,
    val startedAtMs: Long = System.currentTimeMillis(),
    val sources: List<AgentSourceLink> = emptyList(),
    val tools: List<AgentToolEventDto> = emptyList(),
)

data class ArchiveProgress(
    val id: String,
    val tabId: String,
    val profileId: String,
    val title: String,
    val phase: String = "Снимок страницы",
    val progress: Float = 0.1f,
)

data class AgentConfirmation(val id: String, val title: String, val detail: String)

data class MBrowserUiState(
    val activeScreen: MBrowserScreen = MBrowserScreen.BROWSER,
    val backStack: List<MBrowserScreen> = emptyList(),
    val activeLibraryTab: LibrarySubTab = LibrarySubTab.BOOKMARKS,
    val refreshingLibraryTab: LibrarySubTab? = null,
    val libraryRefreshVersion: Int = 0,
    val activePrivacyTab: Int = 0,
    val activeTabsCollection: Int = 0, // 0 = Обычные, 1 = Инкогнито
    val showAgentSheet: Boolean = false,
    val showAgentHistory: Boolean = false,
    val chromeHidden: Boolean = false,
    val chromeManualHidden: Boolean = false,
    val profiles: List<BrowserProfile> = DefaultData.defaultProfiles,
    val activeProfileId: String = DefaultData.defaultProfiles.first().id,
    val tabs: List<BrowserTabState> = emptyList(),
    val closedTabs: List<ClosedTabRecord> = emptyList(),
    val activeTabId: String = "",
    val tabGroups: List<TabGroup> = emptyList(),
    val pageProgress: Int = 100,
    val addressInput: String = "",
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val deletedBookmarksBackup: List<BookmarkEntry> = emptyList(),
    val readingList: List<ReadingListEntry> = emptyList(),
    val missingOfflineEntry: ReadingListEntry? = null,
    val history: List<HistoryEntry> = emptyList(),
    val downloads: List<DownloadTaskEntry> = emptyList(),
    val passwords: List<PasswordVaultEntry> = emptyList(),
    val proxyProfiles: List<ProxyProfile> = DefaultData.defaultProxyProfiles,
    val siteProxyRules: List<SiteProxyRule> = emptyList(),
    val globalProxyId: String = "direct",
    val incognitoDefaultProxyId: String = "socks-nl",
    val adBlockConfig: AdBlockConfig = AdBlockConfig(),
    val blockedEvents: List<BlockedTrackerEvent> = emptyList(),
    val fingerprintConfig: FingerprintConfig = FingerprintConfig(),
    val sitePermissions: List<SitePermissionEntry> = emptyList(),
    val aiProviders: List<AiProvider> = emptyList(),
    val aiApiKeys: List<AiApiKey> = emptyList(),
    val aiModels: List<AiModelConfig> = emptyList(),
    val aiFeatureRouting: Map<String, String> = emptyMap(),
    val concurrencySettings: ConcurrencyAndCacheSettings = ConcurrencyAndCacheSettings(),
    val cacheTotalBytes: Long = 0L,
    val siteStorageUsage: List<SiteStorageUsageDto> = emptyList(),
    val aiLogs: List<AiRequestTelemetryDto> = emptyList(),
    val selectedAiLogId: String? = null,
    val logVisibility: AiLogVisibilityConfig = AiLogVisibilityConfig(),
    val readerPreferences: ReaderPreferences = ReaderPreferences(),
    val readerArticle: ReaderArticleContent? = null,
    val customization: CustomizationConfig = CustomizationConfig(),
    val ocrSettings: OcrSettings = OcrSettings(),
    val translationSettings: TranslationSettings = TranslationSettings(),
    val translationStage: TranslationStage? = null,
    val showOcrSettingsSheet: Boolean = false,
    val agentConversations: List<AgentConversation> = emptyList(),
    val privateAgentConversations: List<AgentConversation> = emptyList(),
    val isSavingPrivateConversation: Boolean = false,
    val activeAgentConversationId: String? = null,
    val agentUsePageContext: Boolean = true,
    val agentSelectedModelId: String? = null,
    val pendingQuote: AgentChatQuote? = null,
    val pendingQuoteFromIncognito: Boolean = false,
    val pendingAttachment: AgentAttachment? = null,
    val agentPendingAttachments: List<AgentAttachment> = emptyList(),
    val agentLastError: String? = null,
    val activeTextSelection: ActiveTextSelection? = null,
    val isTranslating: Boolean = false,
    val translationResultVersion: Int = 0,
    val translationError: String? = null,
    val isAgentBusy: Boolean = false,
    val agentLiveReply: AgentLiveReply? = null,
    val agentDraftSeed: String? = null,
    val agentConfirmation: AgentConfirmation? = null,
    val archiveProgress: Map<String, ArchiveProgress> = emptyMap(),
    val localDocument: LocalDocumentSource? = null,
    val localMedia: LocalMediaSource? = null,
    val showNewTabHome: Boolean = true,
    val pointImageContext: PointImageContextState? = null,
    val pointLinkContext: PointLinkContextState? = null,
    val pointTextState: PointTextTranslationState? = null,
    val audioTranscriptState: AudioTranscriptState? = null,
    val cleanLinkPreview: CleanLinkPreviewState? = null,
    val pendingWebFilePrompt: MBrowserGeckoEngine.WebFilePromptRequest? = null,
    val pendingMediaPermission: MBrowserGeckoEngine.MediaPermissionRequest? = null,
    val pendingContentPermission: ContentPermissionPromptState? = null,
    val deviceStorageBreakdown: DeviceStorageBreakdown = DeviceStorageBreakdown(),
    val siteCachedImageHosts: List<String> = emptyList(),
    val activePageLoads: Map<String, PageLoadState> = emptyMap(),
    val sessionVersions: Map<String, Int> = emptyMap(),
    val foregroundResumeCounter: Int = 0,
    val dismissedInsecureHosts: Set<String> = emptySet(),
    val undoBanner: UndoBannerState? = null,
    val statusBanner: String? = null,
    val appLogs: List<AppLogEntry> = emptyList(),
    val stressRunning: Boolean = false,
    val stressProgress: Float = 0f,
    val stressResult: StressRunResult? = null,
    val diagnosticChecks: List<DiagnosticCheckItem> = emptyList(),
) {
    val activeProfile: BrowserProfile
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first()

    val activeTab: BrowserTabState
        get() = tabs.firstOrNull { it.id == activeTabId }
            ?: tabs.firstOrNull()
            ?: BrowserTabState(id = "tab-fallback", profileId = activeProfileId)

    val activePageLoad: PageLoadState?
        get() = activePageLoads[activeTabId]

    val activeSearchEngine: SearchEngineEntry
        get() = customization.searchEngines.firstOrNull { it.id == customization.activeSearchEngineId }
            ?: customization.searchEngines.firstOrNull()
            ?: DefaultData.defaultSearchEngines.first()

    val homeSearchEngine: SearchEngineEntry
        get() = customization.searchEngines.firstOrNull { it.id == customization.homeSearchEngineId }
            ?: activeSearchEngine

    val currentSessionConversations: List<AgentConversation>
        get() = if (activeTab.incognito) privateAgentConversations else agentConversations

    val activeAgentConversation: AgentConversation?
        get() = currentSessionConversations.firstOrNull { it.id == activeAgentConversationId }

    val agentMessages: List<AgentChatMessage>
        get() = activeAgentConversation?.messages ?: emptyList()
}

class MBrowserViewModel(application: Application) : AndroidViewModel(application) {
    private val repo = MBrowserRepository(application.applicationContext)
    val geckoEngine = MBrowserGeckoEngine(application.applicationContext)
    val ocrManager = OcrEngineManager(application.applicationContext)
    private val downloadNotifications by lazy { DownloadNotifications(getApplication()) }
    private val downloadManager by lazy { DownloadManagerEngine(
        scope = viewModelScope,
        downloadsDir = repo.downloadsDirectory(),
        onUpdate = { updated -> upsertDownload(updated) }
    ) }

    private val _uiState = MutableStateFlow(MBrowserUiState())
    val uiState: StateFlow<MBrowserUiState> = _uiState.asStateFlow()

    private data class OfflineOrigin(
        val tabId: String,
        val screen: MBrowserScreen,
        val stack: List<MBrowserScreen>,
        val wasHome: Boolean,
        val libraryTab: LibrarySubTab,
    )
    private val profileStateWriter = ProfileStateWriter(repo::saveProfileState)
    private val offlineOrigins = mutableMapOf<String, OfflineOrigin>()
    private val popupParentTabs = mutableMapOf<String, String>()
    private val cachedPageTabs = mutableSetOf<String>()
    private val lastCachedPageUrls = mutableMapOf<String, String>()
    private val pendingPageSnapshots = mutableMapOf<String, Job>()
    private var appliedAdBlockRules: Triple<List<String>, Boolean, Boolean>? = null
    private var activeAgentJob: Job? = null
    private var agentApproval: CompletableDeferred<Boolean>? = null
    private var pendingContentPermCallback: ((Boolean) -> Unit)? = null
    private var lastUndoSavedPasswordId: String? = null
    private var lastNonDirectGlobalProxyId: String? = null
    private var lastPageDoubleTapMs = -1000L
    private val pageTranslationCache = PageTranslationCache()
    val translationModels = TranslationModelStore(application)
    private val translationEngine = TranslationEngine(pageTranslationCache, translationModels)
    private val siteImageCacheSemaphore = Semaphore(3)
    private var activeTranslationJob: Job? = null
    private var discoveredTranslationJob: Job? = null
    private val discoveredTranslationTasks = mutableSetOf<Job>()
    private var stressJob: Job? = null
    private var debouncedPersistJob: Job? = null
    private val sessionStateSaveJobs = mutableMapOf<String, Job>()
    private val latestSessionStatePayloads = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    private val firstPaintTabs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val pendingBlockedEventsBuffer = mutableListOf<BlockedTrackerEvent>()
    private var pendingBlockedCountBuffer = 0
    private var adBlockFlushJob: Job? = null
    private var backgroundedAtMs = 0L
    private var appLogCounter = 0L

    private val _startupPhase = MutableStateFlow(StartupPhase.PROFILE)
    val startupPhase = _startupPhase.asStateFlow()
    private val _ready = MutableStateFlow(false)
    val ready = _ready.asStateFlow()
    private var pendingStartupUrl: String? = null
    private var pendingStartupProfileId: String? = null
    private var pendingStartupIncognito: Boolean? = null
    private var pendingStartupDocument: Uri? = null
    private var openDownloadsOnStartup = false
    private var preloadedSession: Pair<String, String?>? = null

    init {
        wireEngineCallbacks()
        viewModelScope.launch { loadStartupProfile() }
    }

    private data class StartupProfile(
        val profiles: List<BrowserProfile>,
        val profile: BrowserProfile,
        val state: PersistedProfileState,
        val tab: BrowserTabState,
        val offlineFile: File?,
        val sessionState: String?,
    )

    private suspend fun loadStartupProfile() {
        // Start GeckoRuntime + built-in proxy WebExtension warmup in parallel with profile disk I/O
        geckoEngine.warmupRuntime()
        val (profiles, activeProf, profileState, activeTab, offlineFile, sessionState) = withContext(Dispatchers.IO) {
            val profiles = repo.loadProfiles().ifEmpty { DefaultData.defaultProfiles }
            val activeProfId = runCatching { repo.loadActiveProfileId() }.getOrDefault(profiles.first().id)
            val activeProf = profiles.firstOrNull { it.id == activeProfId } ?: profiles.first()
            val profileState = repo.loadProfileState(activeProf)

            _startupPhase.value = StartupPhase.ENGINE
            RustBridge.initKernel(
                adguardRules = DefaultData.defaultAdGuardRules + profileState.adBlockConfig.customRules,
                ublockRules = DefaultData.defaultUBlockRules,
                adguardEnabled = profileState.adBlockConfig.adGuardEnabled,
                ublockEnabled = profileState.adBlockConfig.uBlockEnabled,
                maxCacheBytes = profileState.concurrencySettings.maxCacheBudgetMb.toLong() * 1024L * 1024L,
                perSiteQuotaBytes = profileState.concurrencySettings.perSiteQuotaMb.toLong() * 1024L * 1024L,
                cacheDir = repo.cacheDirectoryPath(activeProf.id),
            )

            _startupPhase.value = StartupPhase.SESSION
            val tab = profileState.tabs.firstOrNull { it.id == profileState.activeTabId }
                ?: profileState.tabs.first()
            val sessionState = if (!tab.isOffline && tab.title != "Новая вкладка") {
                repo.loadTabSessionState(activeProf.id, tab.id)
            } else null
            StartupProfile(profiles, activeProf, profileState, tab, restoredOfflineFile(tab, profileState.readingList), sessionState)
        }
        val initialPasswords = withContext(Dispatchers.IO) { repo.loadPasswords(activeProf.id) }
        if (activeTab.title != "Новая вкладка") preloadedSession = activeTab.id to sessionState
        if (offlineFile != null) geckoEngine.prepareOfflineFile(activeTab.id, offlineFile)
        _uiState.value = MBrowserUiState(
            profiles = profiles,
            activeProfileId = activeProf.id,
            tabs = profileState.tabs,
            closedTabs = profileState.closedTabs,
            activeTabId = activeTab.id,
            tabGroups = profileState.tabGroups,
            addressInput = if (activeTab.title == "Новая вкладка" && activeTab.url == profileState.customization.homepageUrl) "" else activeTab.url,
            showNewTabHome = activeTab.title == "Новая вкладка" && activeTab.url == profileState.customization.homepageUrl,
            bookmarks = profileState.bookmarks,
            readingList = profileState.readingList,
            history = profileState.history,
            downloads = profileState.downloads,
            passwords = initialPasswords,
            proxyProfiles = profileState.proxyProfiles.ifEmpty { DefaultData.defaultProxyProfiles },
            siteProxyRules = profileState.siteProxyRules,
            globalProxyId = profileState.globalProxyId,
            incognitoDefaultProxyId = profileState.incognitoDefaultProxyId,
            adBlockConfig = profileState.adBlockConfig,
            fingerprintConfig = profileState.fingerprintConfig,
            sitePermissions = profileState.sitePermissions,
            aiProviders = profileState.aiProviders,
            aiApiKeys = profileState.aiApiKeys,
            aiModels = profileState.aiModels,
            aiFeatureRouting = profileState.aiFeatureRouting,
            concurrencySettings = profileState.concurrencySettings,
            aiLogs = profileState.aiLogs,
            logVisibility = profileState.logVisibility,
            readerPreferences = profileState.readerPreferences,
            customization = profileState.customization,
            ocrSettings = profileState.ocrSettings,
            translationSettings = profileState.translationSettings,
            agentConversations = profileState.agentConversations,
            activeAgentConversationId = profileState.activeConversationId,
            siteCachedImageHosts = profileState.siteCachedImageHosts,
        )

        appliedAdBlockRules = adBlockRules(_uiState.value.adBlockConfig)
        logAppEvent("Интерфейс", "INFO", "Сессия браузера запущена", mapOf("profile" to activeProf.name))
        syncEngineConfig()
        _startupPhase.value = StartupPhase.READY
        _ready.value = true
        pendingStartupUrl?.let { url ->
            val targetProfile = pendingStartupProfileId
            val targetIncog = pendingStartupIncognito
            pendingStartupUrl = null
            pendingStartupProfileId = null
            pendingStartupIncognito = null
            openExternalUrl(url, profileId = targetProfile, incognito = targetIncog)
        }
        viewModelScope.launch {
            while (isActive) {
                delay(60_000L)
                sleepIdleBackgroundTabs()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            repo.pruneTabSessionStates(activeProf.id, profileState.tabs.map { it.id }.toSet())
        }
        if (openDownloadsOnStartup) openDownloadsFromNotification()
        pendingStartupDocument?.let { uri ->
            pendingStartupDocument = null
            openDocumentFromUri(uri)
        }
    }

    private fun bumpSessionVersion(tabId: String) {
        _uiState.update { st ->
            st.copy(sessionVersions = st.sessionVersions + (tabId to (st.sessionVersions[tabId] ?: 0) + 1))
        }
    }

    fun onAppForegrounded() {
        geckoEngine.setAppForeground(true)
        if (!_ready.value) return
        if (backgroundedAtMs > 0L && SystemClock.elapsedRealtime() - backgroundedAtMs > 10_000L) {
            geckoEngine.bumpNetworkEpoch("foreground-resume")
        }
        val st = _uiState.value
        val tab = st.activeTab
        _uiState.update { it.copy(foregroundResumeCounter = it.foregroundResumeCounter + 1) }
        if (!st.showNewTabHome && !tab.isOffline && !tab.readerMode && !tab.sleeping && !tab.frozen &&
            tab.url.startsWith("http", ignoreCase = true)
        ) {
            val recreated = geckoEngine.ensureActiveTabHealthy(tab, st.fingerprintConfig)
            if (recreated) {
                finishPageLoad(tab.id, "SessionRecreated")
            } else {
                val stalledLoad = st.activePageLoads[tab.id]
                if (stalledLoad != null &&
                    tab.id !in firstPaintTabs &&
                    stalledLoad.progress < 90 &&
                    System.currentTimeMillis() - stalledLoad.startedAtMs > 15_000L
                ) {
                    geckoEngine.loadUrl(
                        tabId = tab.id,
                        url = stalledLoad.targetUrl,
                        replaceHistory = false,
                        tabHint = tab,
                        fingerprintHint = st.fingerprintConfig,
                        bypassCache = true,
                    )
                }
            }
        }
    }

    fun onAppBackgrounded() {
        geckoEngine.setAppForeground(false)
        backgroundedAtMs = SystemClock.elapsedRealtime()
        if (!_ready.value) return
        debouncedPersistJob?.cancel()
        flushPendingSessionStates()
        persistActiveProfile(immediate = true)
    }

    private fun flushPendingSessionStates() {
        val pending = latestSessionStatePayloads.entries.toList()
        if (pending.isEmpty()) return
        sessionStateSaveJobs.values.forEach { it.cancel() }
        sessionStateSaveJobs.clear()
        viewModelScope.launch(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
            for ((tabId, pair) in pending) {
                repo.saveTabSessionState(pair.first, tabId, pair.second)
                latestSessionStatePayloads.remove(tabId, pair)
            }
        }
    }

    private fun scheduleDebouncedPersist() {
        debouncedPersistJob?.cancel()
        debouncedPersistJob = viewModelScope.launch {
            delay(450L)
            persistActiveProfile()
        }
    }

    private fun resolveRouteDisplayLabel(url: String, incognito: Boolean): String {
        val proxy = resolveEffectiveProxyForUrl(url, incognito)
        return proxy?.let { "${it.name} (${it.protocol.label})" } ?: "Прямое соединение"
    }

    private fun beginOrUpdatePageLoad(tabId: String, url: String, stageLabel: String, logMessage: String? = null) {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        val now = System.currentTimeMillis()
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("").ifBlank { url }
        val isHttp = url.startsWith("http://", true)
        _uiState.update { st ->
            val tab = st.tabs.firstOrNull { it.id == tabId } ?: return@update st
            val existing = st.activePageLoads[tabId]
            val startedAt = if (existing != null && now - existing.startedAtMs < 15_000L) existing.startedAtMs else now
            val elapsed = (now - startedAt).coerceAtLeast(0L)
            val routeLabel = resolveRouteDisplayLabel(url, tab.incognito)
            val isSameUrl = existing?.targetUrl == url
            val baseLogs = if (existing != null && now - existing.startedAtMs < 15_000L) existing.logs else emptyList()
            val entryText = logMessage ?: if (existing == null || !isSameUrl) "Переход на $url ($routeLabel)" else null
            val nextLogs = if (entryText != null && baseLogs.lastOrNull()?.message != entryText) {
                (baseLogs + PageLoadLogEntry(elapsed, stageLabel, entryText, isWarning = isHttp)).takeLast(40)
            } else baseLogs
            val nextLoad = PageLoadState(
                tabId = tabId,
                targetUrl = url,
                host = host,
                routeLabel = routeLabel,
                startedAtMs = startedAt,
                progress = if (isSameUrl && existing != null) max(existing.progress, 5) else 5,
                stageLabel = stageLabel,
                protocolLabel = if (isHttp) "HTTP (не защищено)" else "HTTPS",
                blockedCount = existing?.blockedCount ?: 0,
                redirectedCount = if (existing != null && !isSameUrl && existing.targetUrl.isNotBlank()) existing.redirectedCount + 1 else (existing?.redirectedCount ?: 0),
                isInsecureWarning = isHttp || (existing?.isInsecureWarning == true && isSameUrl),
                logs = nextLogs,
            )
            val nextTab = tab.copy(
                url = url,
                title = if (tab.url != url && host.isNotBlank()) host else tab.title,
                lastLoadError = null,
                lastErrorIsProxy = false,
                isConnectionSecure = !isHttp,
                insecureConnectionWarning = if (isHttp) tab.insecureConnectionWarning ?: "Соединение не защищено (HTTP)" else null,
                sleeping = false,
                frozen = false,
                readerMode = false,
                offlineEntryId = null,
                offlineFilePath = null,
                offlineSourceUrl = null,
                lastActiveAtMs = now,
            )
            val isActive = st.activeTabId == tabId
            st.copy(
                tabs = st.tabs.map { if (it.id == tabId) nextTab else it },
                activePageLoads = st.activePageLoads + (tabId to nextLoad),
                showNewTabHome = if (isActive) false else st.showNewTabHome,
                missingOfflineEntry = if (isActive) null else st.missingOfflineEntry,
                chromeHidden = if (isActive) false else st.chromeHidden,
                chromeManualHidden = if (isActive) false else st.chromeManualHidden,
                pageProgress = if (isActive) nextLoad.progress else st.pageProgress,
                addressInput = if (isActive && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) url else st.addressInput,
                activeTextSelection = if (isActive) null else st.activeTextSelection,
            )
        }
    }

    private fun finishPageLoad(tabId: String, reason: String) {
        _uiState.update { st ->
            if (tabId !in st.activePageLoads) st
            else st.copy(
                activePageLoads = st.activePageLoads - tabId,
                pageProgress = if (st.activeTabId == tabId) 100 else st.pageProgress,
            )
        }
    }

    private fun flushAdBlockedBuffer() {
        val (events, count) = synchronized(pendingBlockedEventsBuffer) {
            if (pendingBlockedCountBuffer == 0) return
            val ev = pendingBlockedEventsBuffer.toList()
            val c = pendingBlockedCountBuffer
            pendingBlockedEventsBuffer.clear()
            pendingBlockedCountBuffer = 0
            ev to c
        }
        _uiState.update { st ->
            val curLoad = st.activePageLoads[st.activeTabId]
            val nextLoads = if (curLoad != null) {
                val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                val sampleDomain = events.firstOrNull()?.domain?.takeIf { it.isNotBlank() } ?: "трекер"
                val log = PageLoadLogEntry(elapsed, "Фильтр", "Заблокировано ($count): $sampleDomain")
                st.activePageLoads + (st.activeTabId to curLoad.copy(
                    blockedCount = curLoad.blockedCount + count,
                    logs = (curLoad.logs + log).takeLast(40),
                ))
            } else st.activePageLoads
            st.copy(
                adBlockConfig = st.adBlockConfig.copy(totalBlockedCount = st.adBlockConfig.totalBlockedCount + count),
                blockedEvents = (events + st.blockedEvents).take(80),
                activePageLoads = nextLoads,
            )
        }
    }

    private fun wireEngineCallbacks() {
        geckoEngine.onAdsBlocked = { events, count ->
            synchronized(pendingBlockedEventsBuffer) {
                pendingBlockedCountBuffer += count
                for (ev in events) {
                    if (pendingBlockedEventsBuffer.size >= 80) pendingBlockedEventsBuffer.removeAt(0)
                    pendingBlockedEventsBuffer.add(ev)
                }
            }
            if (adBlockFlushJob?.isActive != true) {
                adBlockFlushJob = viewModelScope.launch {
                    delay(750L)
                    flushAdBlockedBuffer()
                }
            }
        }
        geckoEngine.onPageStarted = { tabId, url ->
            if (_uiState.value.activeTabId == tabId && (activeTranslationJob != null || discoveredTranslationJob != null)) {
                abortTranslation()
            }
            firstPaintTabs.remove(tabId)
            beginOrUpdatePageLoad(tabId, url, "Установка соединения", "Запрос ресурса: $url")
        }
        geckoEngine.onLoadRetryAttempt = { tabId, uri, attempt, maxAttempts, reason ->
            _uiState.update { st ->
                val curLoad = st.activePageLoads[tabId] ?: return@update st
                val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                val label = "Повтор $attempt/$maxAttempts ($reason)"
                st.copy(
                    activePageLoads = st.activePageLoads + (tabId to curLoad.copy(
                        stageLabel = label,
                        logs = (curLoad.logs + PageLoadLogEntry(elapsed, "Сеть", "$label → $uri", isWarning = true)).takeLast(40),
                    ))
                )
            }
        }
        geckoEngine.onPageNavigated = { tabId, url, title ->
            _uiState.update { st ->
                val old = st.tabs.firstOrNull { it.id == tabId } ?: return@update st
                val changed = url.isNotBlank() && url != old.url
                val nextUrl = if (url.isNotBlank() && old.lastLoadError == null) url else old.url
                val nextTitle = title ?: if (changed) Uri.parse(nextUrl).host.orEmpty() else old.title
                if (nextUrl == old.url && nextTitle == old.title) return@update st
                val next = old.copy(
                    url = nextUrl,
                    title = nextTitle,
                    translationMode = if (changed) TranslationMode.OFF else old.translationMode,
                    translationShowingOriginal = if (changed) false else old.translationShowingOriginal,
                    lastActiveAtMs = System.currentTimeMillis(),
                )
                val active = st.activeTabId == tabId
                val first = st.history.firstOrNull()
                val history = if (!old.incognito && title != null && first?.url == nextUrl && first.title != title) {
                    listOf(first.copy(title = title)) + st.history.drop(1)
                } else st.history
                val curLoad = st.activePageLoads[tabId]
                val nextLoads = if (curLoad != null && changed) {
                    val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                    val host = runCatching { Uri.parse(nextUrl).host.orEmpty() }.getOrDefault("").ifBlank { nextUrl }
                    val isHttp = nextUrl.startsWith("http://", true)
                    st.activePageLoads + (tabId to curLoad.copy(
                        targetUrl = nextUrl,
                        host = host,
                        protocolLabel = if (isHttp) "HTTP (не защищено)" else "HTTPS",
                        isInsecureWarning = isHttp || curLoad.isInsecureWarning,
                        redirectedCount = curLoad.redirectedCount + 1,
                        stageLabel = "Получение документа",
                        logs = (curLoad.logs + PageLoadLogEntry(elapsed, "URL", "Адрес обновлён → $nextUrl", isWarning = isHttp)).takeLast(40),
                    ))
                } else if (curLoad != null && !title.isNullOrBlank()) {
                    val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                    st.activePageLoads + (tabId to curLoad.copy(
                        logs = (curLoad.logs + PageLoadLogEntry(elapsed, "DOM", "Заголовок: $title")).takeLast(40),
                    ))
                } else st.activePageLoads
                st.copy(
                    tabs = st.tabs.map { if (it.id == tabId) next else it },
                    history = history,
                    activePageLoads = nextLoads,
                    chromeHidden = if (active && changed) false else st.chromeHidden,
                    chromeManualHidden = if (active && changed) false else st.chromeManualHidden,
                    addressInput = if (active && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR && !st.showNewTabHome) nextUrl else st.addressInput,
                )
            }
            scheduleDebouncedPersist()
        }
        geckoEngine.onFirstPaint = { tabId ->
            firstPaintTabs.add(tabId)
            finishPageLoad(tabId, "FirstContentfulPaint")
        }
        geckoEngine.onPageLoaded = { tabId ->
            firstPaintTabs.add(tabId)
            flushAdBlockedBuffer()
            finishPageLoad(tabId, "PageStop")
            val tab = _uiState.value.tabs.firstOrNull { it.id == tabId }
            if (tab != null && tab.offlineEntryId != null) {
                val entry = _uiState.value.readingList.firstOrNull { it.id == tab.offlineEntryId }
                if (entry != null && (entry.savedScrollPct > 0 || entry.savedScrollY > 0)) {
                    geckoEngine.sendTabCommand("restoreScroll", tabId) {
                        put("scrollPct", entry.savedScrollPct)
                        put("scrollY", entry.savedScrollY)
                    }
                }
            }
            if (tab != null && !tab.incognito && tab.url.startsWith("http", true) &&
                tab.lastLoadError == null && tabId !in cachedPageTabs
            ) {
                val item = HistoryEntry(
                    id = "hist-${UUID.randomUUID()}",
                    title = tab.title.ifBlank { tab.url },
                    url = tab.url,
                    host = Uri.parse(tab.url).host.orEmpty(),
                )
                _uiState.update { it.copy(history = (listOf(item) + it.history).take(400)) }
                scheduleDebouncedPersist()
                if (lastCachedPageUrls[tabId] != tab.url) schedulePageSnapshot(tab)
            }
        }
        geckoEngine.onPdfPageDetected = { tabId, isPdf ->
            _uiState.update { st ->
                st.copy(
                    tabs = st.tabs.map { t ->
                        if (t.id == tabId && t.isPdfPage != isPdf) t.copy(isPdfPage = isPdf) else t
                    }
                )
            }
        }
        geckoEngine.onHistoryStateChanged = { tabId, back, fwd ->
            _uiState.update { st ->
                st.copy(
                    tabs = st.tabs.map { t ->
                        if (t.id == tabId) {
                            t.copy(
                                canGoBack = back ?: t.canGoBack,
                                canGoForward = fwd ?: t.canGoForward,
                            )
                        } else t
                    }
                )
            }
        }
        geckoEngine.onSecurityChanged = { tabId, isSecure, isException, host ->
            _uiState.update { st ->
                val tab = st.tabs.firstOrNull { it.id == tabId } ?: return@update st
                val isHttp = tab.url.startsWith("http://", true)
                val secureNow = isSecure && !isException && !isHttp
                val warningText = when {
                    secureNow -> null
                    !tab.insecureConnectionWarning.isNullOrBlank() -> tab.insecureConnectionWarning
                    isException -> "Используется неподтверждённый сертификат TLS."
                    else -> "Соединение с ${host?.takeIf { it.isNotBlank() } ?: "сайтом"} не защищено (HTTP)."
                }
                val curLoad = st.activePageLoads[tabId]
                val nextLoads = if (curLoad != null) {
                    val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                    val secMsg = if (secureNow) "TLS-соединение проверено" else (warningText ?: "Соединение не защищено")
                    st.activePageLoads + (tabId to curLoad.copy(
                        protocolLabel = when {
                            secureNow -> "HTTPS (TLS)"
                            isException -> "HTTPS (сертификат)"
                            else -> "HTTP (не защищено)"
                        },
                        isInsecureWarning = !secureNow,
                        logs = if (curLoad.logs.lastOrNull()?.message == secMsg) curLoad.logs
                        else (curLoad.logs + PageLoadLogEntry(elapsed, "TLS", secMsg, isWarning = !secureNow)).takeLast(40),
                    ))
                } else st.activePageLoads
                st.copy(
                    tabs = st.tabs.map {
                        if (it.id == tabId) it.copy(isConnectionSecure = secureNow, insecureConnectionWarning = warningText)
                        else it
                    },
                    activePageLoads = nextLoads,
                )
            }
        }
        geckoEngine.onInsecureFallback = { tabId, fromUrl, toUrl, reason ->
            val warnMsg = "Не удалось установить защищённое HTTPS-соединение ($reason). Открыто незащищённое HTTP-соединение."
            logAppEvent("Сеть", "WARN", warnMsg, mapOf("from" to fromUrl, "to" to toUrl))
            _uiState.update { st ->
                val curLoad = st.activePageLoads[tabId]
                val elapsed = if (curLoad != null) (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L) else 0L
                val host = runCatching { Uri.parse(toUrl).host.orEmpty() }.getOrDefault("").ifBlank { toUrl }
                val nextLoads = if (curLoad != null) {
                    st.activePageLoads + (tabId to curLoad.copy(
                        targetUrl = toUrl,
                        host = host,
                        protocolLabel = "HTTP (не защищено)",
                        stageLabel = "Переключение на HTTP",
                        isInsecureWarning = true,
                        redirectedCount = curLoad.redirectedCount + 1,
                        logs = (curLoad.logs + PageLoadLogEntry(elapsed, "HTTPS", "$warnMsg → $toUrl", isWarning = true)).takeLast(40),
                    ))
                } else st.activePageLoads
                val isActive = st.activeTabId == tabId
                st.copy(
                    tabs = st.tabs.map {
                        if (it.id == tabId) {
                            it.copy(
                                url = toUrl,
                                isConnectionSecure = false,
                                insecureConnectionWarning = warnMsg,
                                lastLoadError = null,
                                lastErrorIsProxy = false,
                            )
                        } else it
                    },
                    activePageLoads = nextLoads,
                    addressInput = if (isActive && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) toUrl else st.addressInput,
                    statusBanner = if (isActive) "HTTPS недоступен — открыто незащищённое соединение" else st.statusBanner,
                )
            }
        }
        geckoEngine.loadPersistedSessionState = { tabId ->
            val preloaded = preloadedSession
            if (preloaded?.first == tabId) {
                preloadedSession = null
                preloaded.second
            } else repo.loadTabSessionState(_uiState.value.activeProfileId, tabId)
        }
        geckoEngine.onSessionRecreated = { tabId ->
            bumpSessionVersion(tabId)
        }
        geckoEngine.onPageLoadCancelled = { tabId ->
            finishPageLoad(tabId, "Cancelled")
        }
        geckoEngine.onSessionStateSaved = { tabId, serialized ->
            if (!serialized.isNullOrBlank()) {
                val target = _uiState.value.tabs.firstOrNull { it.id == tabId }
                if (target != null && !target.incognito) {
                    val profileId = _uiState.value.activeProfileId
                    latestSessionStatePayloads[tabId] = profileId to serialized
                    sessionStateSaveJobs.remove(tabId)?.cancel()
                    sessionStateSaveJobs[tabId] = viewModelScope.launch(Dispatchers.IO) {
                        delay(350L)
                        repo.saveTabSessionState(profileId, tabId, serialized)
                        latestSessionStatePayloads.remove(tabId, profileId to serialized)
                    }
                }
            }
        }
        geckoEngine.onLoadError = { tabId, uri, message, isProxyError ->
            val tab = _uiState.value.tabs.firstOrNull { it.id == tabId }
            if (tab != null) {
                val url = uri ?: tab.url
                logAppEvent("Ошибки", "ERROR", message, mapOf("proxy" to isProxyError.toString()))
                _uiState.update { st ->
                    st.copy(
                        activePageLoads = st.activePageLoads - tabId,
                        pageProgress = if (st.activeTabId == tabId) 100 else st.pageProgress,
                        chromeHidden = if (st.activeTabId == tabId) false else st.chromeHidden,
                        chromeManualHidden = if (st.activeTabId == tabId) false else st.chromeManualHidden,
                        addressInput = if (st.activeTabId == tabId && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) url else st.addressInput,
                        tabs = st.tabs.map {
                            if (it.id == tabId) it.copy(url = url, lastLoadError = message, lastErrorIsProxy = isProxyError) else it
                        },
                    )
                }
            }
        }
        geckoEngine.onOfflineLink = { tabId, url ->
            if (_uiState.value.activeTabId == tabId) navigateToUrl(url, replaceHistory = true)
        }
        geckoEngine.onExternalDownload = { url, filenameHint ->
            startDownload(url, filenameHint)
        }
        geckoEngine.onArchiveProgress = { tabId, operationId, completed, total ->
            val fraction = if (total > 0) completed.toFloat().div(total).coerceIn(0f, 1f) else 1f
            _uiState.update { state ->
                val progress = state.archiveProgress[operationId]
                if (progress == null || progress.tabId != tabId || progress.progress > 0.75f) state
                else state.copy(archiveProgress = state.archiveProgress + (operationId to progress.copy(
                    phase = "Сбор ресурсов · $completed из $total",
                    progress = 0.20f + 0.55f * fraction,
                )))
            }
        }
        geckoEngine.onPageScrollDirection = { tabId, direction, _ ->
            when (direction) {
                "down" -> onBrowserVerticalScroll(tabId, scrollingDown = true)
                "up", "top" -> onBrowserVerticalScroll(tabId, scrollingDown = false)
                "tap" -> onBrowserPageSingleTap(tabId)
                "doubleTap" -> restoreChromeFromPageGesture()
            }
        }
        geckoEngine.onProgressChanged = { tabId, progress ->
            val displayedProgress = if (progress >= 100) 100 else ((progress / 5) * 5).coerceAtLeast(1)
            _uiState.update { st ->
                val curLoad = st.activePageLoads[tabId]
                val nextLoads = if (curLoad != null && progress < 100) {
                    val stage = when {
                        progress < 25 -> "Соединение и маршрут"
                        progress < 60 -> "Загрузка HTML и ресурсов"
                        progress < 90 -> "Построение DOM и стилей"
                        else -> "Отрисовка страницы"
                    }
                    val elapsed = (System.currentTimeMillis() - curLoad.startedAtMs).coerceAtLeast(0L)
                    val shouldLog = curLoad.stageLabel != stage || progress - curLoad.progress >= 25
                    val nextLogs = if (shouldLog) {
                        (curLoad.logs + PageLoadLogEntry(elapsed, "$displayedProgress%", stage)).takeLast(40)
                    } else curLoad.logs
                    st.activePageLoads + (tabId to curLoad.copy(
                        progress = max(curLoad.progress, displayedProgress),
                        stageLabel = stage,
                        logs = nextLogs,
                    ))
                } else if (curLoad != null && progress >= 100) {
                    st.activePageLoads - tabId
                } else st.activePageLoads
                st.copy(
                    pageProgress = if (st.activeTabId == tabId) displayedProgress else st.pageProgress,
                    activePageLoads = nextLoads,
                )
            }
        }
        geckoEngine.onTextSelectionChanged = { sel ->
            _uiState.update { it.copy(activeTextSelection = sel) }
        }
        geckoEngine.onLongPressLink = { tabId, link ->
            val stNow = _uiState.value
            if (tabId == stNow.activeTabId) {
                _uiState.update { st ->
                    if (tabId != st.activeTabId) st else st.copy(pointLinkContext = link)
                }
            }
        }
        geckoEngine.onLongPressImage = { tabId, image ->
            val stNow = _uiState.value
            if (tabId == stNow.activeTabId) {
                val lang = stNow.activeTab.targetLanguage.ifBlank { "ru" }
                val translatedLang = if (image.hasCachedTranslation || image.showingTranslated) lang else null
                val docHost = runCatching {
                    Uri.parse(image.documentUrl ?: stNow.activeTab.url).host.orEmpty().lowercase(Locale.ROOT)
                }.getOrDefault("")
                val cacheEnabled = !stNow.activeTab.incognito && docHost.isNotBlank() && isSiteCachedImagesEnabled(docHost)
                val ctxId = UUID.randomUUID().toString()
                _uiState.update { st ->
                    if (tabId != st.activeTabId) st
                    else st.copy(
                        pointImageContext = image.copy(
                            contextId = ctxId,
                            targetLanguage = lang,
                            translatedLanguage = translatedLang,
                            useCachedImagesEnabled = cacheEnabled,
                        )
                    )
                }
                if (!stNow.activeTab.incognito && docHost.isNotBlank() && image.imageUrl.startsWith("http", true)) {
                    viewModelScope.launch(Dispatchers.IO) {
                        val raw = RustBridge.cacheGet(docHost, siteImageCacheKey(image.imageUrl))
                        val decoded = if (raw.isNotEmpty()) decodeCachedSiteImage(raw) else null
                        if (decoded != null) {
                            val dataUrl = cachedSiteImageDataUrl(decoded.first, decoded.second)
                            _uiState.update { st ->
                                val cur = st.pointImageContext ?: return@update st
                                if (cur.contextId != ctxId) return@update st
                                st.copy(
                                    pointImageContext = cur.copy(
                                        isCachedLocally = true,
                                        originalPreviewUrl = cur.originalPreviewUrl ?: dataUrl,
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        geckoEngine.onLongPressAudio = { audioUrl, title ->
            _uiState.update {
                it.copy(audioTranscriptState = AudioTranscriptState(audioUrl = audioUrl, title = title))
            }
        }
        geckoEngine.onFilePromptRequest = { req ->
            val previous = _uiState.value.pendingWebFilePrompt
            if (previous != null && previous.id != req.id) {
                previous.onComplete(null)
            }
            _uiState.update { it.copy(pendingWebFilePrompt = req) }
        }
        geckoEngine.onMediaPermissionRequest = { req ->
            val previous = _uiState.value.pendingMediaPermission
            if (previous != null && previous.id != req.id) {
                previous.onDecision(false)
            }
            _uiState.update { it.copy(pendingMediaPermission = req) }
        }
        geckoEngine.onContentPermissionRequest = { req ->
            val previous = _uiState.value.pendingContentPermission
            if (previous != null && previous.id != req.id) {
                pendingContentPermCallback?.invoke(false)
            }
            pendingContentPermCallback = req.onDecision
            _uiState.update {
                it.copy(
                    pendingContentPermission = ContentPermissionPromptState(
                        id = req.id,
                        host = req.host,
                        permissionType = req.permissionType,
                        title = req.title,
                        detail = req.detail,
                    )
                )
            }
        }
        geckoEngine.onCredentialsSubmitted = { host, username, password ->
            handleCapturedCredentials(host, username, password)
        }
        geckoEngine.onOfflineScroll = { tabId, pct, scrollY ->
            val tab = _uiState.value.tabs.firstOrNull { it.id == tabId }
            val readingId = tab?.offlineEntryId
            if (!readingId.isNullOrBlank()) {
                updateReadingProgress(readingId, pct, scrollY = scrollY)
            }
        }
        geckoEngine.onLookupCachedImages = { tabId, documentId, documentUrl, images ->
            handleLookupCachedImages(tabId, documentId, documentUrl, images)
        }
        geckoEngine.onPageImagesObserved = { tabId, documentId, documentUrl, images ->
            handlePageImagesObserved(tabId, documentId, documentUrl, images)
        }
        geckoEngine.onPageImagesDiscovered = { tabId, documentId, documentUrl, reportId, images ->
            val job = handleDiscoveredTranslationImages(tabId, documentId, documentUrl, images)
            acknowledgeTranslationDiscovery(tabId, documentId, documentUrl, reportId, job)
        }
        geckoEngine.onPageTextDiscovered = { tabId, documentId, documentUrl, reportId, blocks ->
            val job = handleDiscoveredTranslationText(tabId, documentId, documentUrl, blocks)
            acknowledgeTranslationDiscovery(tabId, documentId, documentUrl, reportId, job)
        }
        geckoEngine.onNewTabSession = { parentTabId, uri, incognito ->
            val stNow = _uiState.value
            val parent = stNow.tabs.firstOrNull { it.id == parentTabId }
            val childId = (if (incognito) "incog-" else "tab-") + UUID.randomUUID().toString().take(8)
            val safeUri = uri.ifBlank { "about:blank" }
            val childHost = runCatching { Uri.parse(safeUri).host.orEmpty() }.getOrDefault("")
            val child = BrowserTabState(
                id = childId,
                profileId = parent?.profileId ?: stNow.activeProfileId,
                url = safeUri,
                title = childHost.ifBlank { "Авторизация" },
                incognito = incognito,
                incognitoProxyEnabled = parent?.incognitoProxyEnabled ?: true,
                targetLanguage = parent?.targetLanguage ?: "ru",
            )
            popupParentTabs[childId] = parentTabId
            val popupSession = geckoEngine.createPopupSession(child, stNow.fingerprintConfig)
            _uiState.update { st ->
                st.copy(
                    tabs = listOf(child) + st.tabs,
                    activeTabId = child.id,
                    addressInput = if (safeUri == "about:blank") "" else safeUri,
                    showNewTabHome = false,
                    missingOfflineEntry = null,
                    activeScreen = MBrowserScreen.BROWSER,
                    backStack = emptyList(),
                    showAgentSheet = false,
                    chromeHidden = false,
                    chromeManualHidden = false,
                    activeTabsCollection = if (incognito) 1 else 0,
                )
            }
            popupSession
        }
        geckoEngine.onCloseTabRequested = { tabId ->
            val parentId = popupParentTabs.remove(tabId)
            closeTab(tabId, offerUndo = false)
            if (parentId != null && _uiState.value.tabs.any { it.id == parentId }) {
                selectTab(parentId)
            }
        }
    }

    @Synchronized
    private fun persistActiveProfile(immediate: Boolean = false) {
        val st = _uiState.value
        val snapshot = PersistedProfileState(
            tabs = st.tabs.filterNot { it.incognito },
            closedTabs = st.closedTabs.filterNot { it.tab.incognito },
            activeTabId = st.activeTabId.takeUnless { st.activeTab.incognito }
                ?: st.tabs.firstOrNull { !it.incognito }?.id.orEmpty(),
            tabGroups = st.tabGroups,
            bookmarks = st.bookmarks,
            readingList = st.readingList,
            history = st.history,
            downloads = st.downloads,
            proxyProfiles = st.proxyProfiles,
            siteProxyRules = st.siteProxyRules,
            globalProxyId = st.globalProxyId,
            incognitoDefaultProxyId = st.incognitoDefaultProxyId,
            adBlockConfig = st.adBlockConfig,
            fingerprintConfig = st.fingerprintConfig,
            sitePermissions = st.sitePermissions,
            aiProviders = st.aiProviders,
            aiApiKeys = st.aiApiKeys,
            aiModels = st.aiModels,
            aiFeatureRouting = st.aiFeatureRouting,
            concurrencySettings = st.concurrencySettings,
            aiLogs = st.aiLogs.take(250),
            logVisibility = st.logVisibility,
            readerPreferences = st.readerPreferences,
            customization = st.customization,
            ocrSettings = st.ocrSettings,
            translationSettings = st.translationSettings,
            agentConversations = st.agentConversations.take(40),
            activeConversationId = st.activeAgentConversationId.takeIf { id -> st.agentConversations.any { it.id == id } },
            siteCachedImageHosts = st.siteCachedImageHosts,
        )
        if (immediate) profileStateWriter.flushNow(st.activeProfileId, snapshot)
        else profileStateWriter.enqueue(st.activeProfileId, snapshot)
    }

    override fun onCleared() {
        profileStateWriter.close()
        geckoEngine.dispose()
        super.onCleared()
    }

    private fun adBlockRules(config: AdBlockConfig) = Triple(config.customRules, config.adGuardEnabled, config.uBlockEnabled)

    private fun syncEngineConfig() {
        val st = _uiState.value
        geckoEngine.updateSitePermissions(st.sitePermissions)
        geckoEngine.pushExtensionConfig(
            adBlock = st.adBlockConfig,
            proxyProfiles = st.proxyProfiles,
            siteRules = st.siteProxyRules,
            globalProxyId = st.globalProxyId,
            incognitoDefaultProxyId = st.incognitoDefaultProxyId,
            tabs = st.tabs,
            fingerprint = st.fingerprintConfig,
            siteCachedImageHosts = st.siteCachedImageHosts,
            cachedImagesDefault = st.customization.cacheSiteImagesByDefault,
        )
        val rules = adBlockRules(st.adBlockConfig)
        if (rules != appliedAdBlockRules) {
            RustBridge.reloadAdblockRules(
                adguardRules = DefaultData.defaultAdGuardRules + rules.first,
                ublockRules = DefaultData.defaultUBlockRules,
                adguardEnabled = rules.second,
                ublockEnabled = rules.third,
            )
            appliedAdBlockRules = rules
        }
    }

    // Screen Navigation Stack & Chrome Controls
    fun navigateScreen(screen: MBrowserScreen, pushToStack: Boolean = true) {
        _uiState.update { st ->
            val nextStack = when {
                screen == MBrowserScreen.BROWSER -> emptyList()
                pushToStack && st.activeScreen != screen -> (st.backStack + st.activeScreen).takeLast(12)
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
        if (screen == MBrowserScreen.STORAGE) refreshCacheStats()
        if (screen == MBrowserScreen.LIBRARY && _uiState.value.activeLibraryTab == LibrarySubTab.PASSWORDS) refreshLibraryTab()
        if (screen == MBrowserScreen.DEVELOPER_DIAGNOSTICS && _uiState.value.diagnosticChecks.isEmpty()) {
            runDiagnosticsChecks()
        }
        logAppEvent("Интерфейс", "INFO", "Открыт экран", mapOf("screen" to screen.title))
    }

    fun navigateBack() {
        _uiState.update { st ->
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
        _uiState.update { st ->
            st.copy(
                activeScreen = MBrowserScreen.ADDRESS_EDITOR,
                backStack = if (st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) (st.backStack + st.activeScreen).takeLast(12) else st.backStack,
                addressInput = if (st.showNewTabHome) "" else st.activeTab.url,
                chromeHidden = false,
                chromeManualHidden = false,
            )
        }
    }

    fun restoreChrome() {
        _uiState.update {
            if (!it.chromeHidden && !it.chromeManualHidden) it
            else it.copy(chromeHidden = false, chromeManualHidden = false)
        }
    }

    fun restoreChromeFromPageGesture() {
        lastPageDoubleTapMs = SystemClock.elapsedRealtime()
        restoreChrome()
    }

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
            !customization.chromePinned
    }

    fun onBrowserVerticalScroll(tabId: String, scrollingDown: Boolean) {
        _uiState.update { st ->
            if (!st.canAutoHideChromeForTab(tabId)) return@update st
            if (scrollingDown) {
                if (st.customization.autoHideChrome && !st.chromeHidden) st.copy(chromeHidden = true) else st
            } else {
                if (st.chromeHidden && !st.chromeManualHidden) st.copy(chromeHidden = false) else st
            }
        }
    }

    fun onBrowserPageSingleTap(tabId: String) {
        if (SystemClock.elapsedRealtime() - lastPageDoubleTapMs < 450L) return
        _uiState.update { st ->
            if (!st.canAutoHideChromeForTab(tabId)) return@update st
            if (st.customization.autoHideChrome && !st.chromeHidden) st.copy(chromeHidden = true) else st
        }
    }

    fun selectTabsCollection(collectionIndex: Int) {
        _uiState.update { it.copy(activeTabsCollection = collectionIndex) }
    }

    fun selectPrivacyTab(index: Int) {
        _uiState.update { it.copy(activePrivacyTab = index) }
    }

    fun openAiRequestDetail(logId: String) {
        _uiState.update { st ->
            st.copy(
                selectedAiLogId = logId,
                activeScreen = MBrowserScreen.AI_REQUEST_DETAIL,
                backStack = (st.backStack + st.activeScreen).takeLast(12),
            )
        }
    }

    fun openAgentSheet() {
        _uiState.update { it.copy(showAgentSheet = true, showAgentHistory = false, chromeHidden = false, chromeManualHidden = false) }
    }

    fun openAvatarAgent() {
        if (_uiState.value.isAgentBusy) return
        startNewAgentConversation()
        _uiState.update { it.copy(
            showAgentSheet = true,
            agentUsePageContext = false,
            agentDraftSeed = "Создай квадратный аватар профиля. Стиль: ",
        ) }
    }

    fun consumeAgentDraftSeed() {
        _uiState.update { it.copy(agentDraftSeed = null) }
    }

    fun closeAgentSheet() {
        _uiState.value.agentConfirmation?.let { decideAgentAction(it.id, false) }
        _uiState.update { it.copy(showAgentSheet = false, showAgentHistory = false) }
    }

    fun openAgentHistory() {
        _uiState.update { it.copy(showAgentHistory = true) }
    }

    fun closeAgentHistory() {
        _uiState.update { it.copy(showAgentHistory = false) }
    }

    fun startNewAgentConversation() {
        if (_uiState.value.isAgentBusy) abortAgentTask()
        _uiState.update {
            it.copy(
                activeAgentConversationId = null,
                showAgentHistory = false,
                pendingQuote = null,
                pendingAttachment = null,
                agentPendingAttachments = emptyList(),
                agentLastError = null,
            )
        }
        persistActiveProfile()
    }

    fun clearAgentChat() = startNewAgentConversation()

    fun selectAgentConversation(convId: String) {
        _uiState.update { st ->
            val found = st.currentSessionConversations.firstOrNull { it.id == convId }
            st.copy(
                activeAgentConversationId = found?.id,
                agentSelectedModelId = found?.selectedModelId,
                showAgentHistory = false,
                agentLastError = null,
            )
        }
    }

    fun setAgentUsePageContext(enabled: Boolean) {
        _uiState.update { it.copy(agentUsePageContext = enabled) }
    }

    fun setAgentSelectedModel(modelId: String?) {
        _uiState.update { st ->
            val convId = st.activeAgentConversationId
            val updateList: (List<AgentConversation>) -> List<AgentConversation> = { list ->
                list.map { if (it.id == convId) it.copy(selectedModelId = modelId) else it }
            }
            st.copy(
                agentSelectedModelId = modelId,
                agentConversations = if (st.activeTab.incognito) st.agentConversations else updateList(st.agentConversations),
                privateAgentConversations = if (st.activeTab.incognito) updateList(st.privateAgentConversations) else st.privateAgentConversations,
            )
        }
        persistActiveProfile()
    }

    fun savePrivateAgentConversation() {
        val initial = _uiState.value
        val conversation = initial.activeAgentConversation?.takeIf { it.isPrivate } ?: return
        if (initial.isAgentBusy || initial.isSavingPrivateConversation) return
        _uiState.update { it.copy(isSavingPrivateConversation = true) }
        viewModelScope.launch {
            val files = mutableMapOf<String, AgentAttachment>()
            var committed = false
            try {
                val saved = withContext(Dispatchers.IO) {
                    fun save(attachment: AgentAttachment) = files.getOrPut(attachment.localPath) {
                        repo.saveAgentAttachmentFromMemory(attachment)
                    }
                    conversation.copy(
                        id = "conv-${UUID.randomUUID()}",
                        isPrivate = false,
                        updatedAtMs = System.currentTimeMillis(),
                        messages = conversation.messages.map { message ->
                            message.copy(
                                attachment = message.attachment?.let(::save),
                                attachments = message.attachments.map(::save),
                            )
                        },
                    )
                }
                if (_uiState.value.activeProfileId == initial.activeProfileId) {
                    _uiState.update { st -> st.copy(
                        agentConversations = (listOf(saved) + st.agentConversations).take(40),
                        statusBanner = "Копия диалога сохранена в обычной истории",
                    ) }
                    persistActiveProfile()
                    committed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(statusBanner = "Не удалось сохранить диалог") }
            } finally {
                if (!committed) {
                    files.values.filter { it.localPath !in files.keys }.forEach { File(it.localPath).delete() }
                }
                _uiState.update { it.copy(isSavingPrivateConversation = false) }
            }
        }
    }

    fun addAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean = false, pickedBytes: ByteArray? = null) {
        val tab = _uiState.value.activeTab
        viewModelScope.launch(Dispatchers.IO) {
            val attachment = if (tab.incognito) {
                val cap = 24 * 1024 * 1024
                val bytes = pickedBytes ?: runCatching {
                    val stream = if (uri.scheme == "file") uri.path?.let { File(it).inputStream() }
                        else getApplication<Application>().contentResolver.openInputStream(uri)
                    stream?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var count = input.read(buffer)
                        while (count >= 0) {
                            if (out.size() + count > cap) return@use null
                            out.write(buffer, 0, count)
                            count = input.read(buffer)
                        }
                        out.toByteArray()
                    }
                }.getOrNull()
                if (bytes == null || bytes.isEmpty() || bytes.size > cap) {
                    _uiState.update { st -> st.copy(statusBanner = "Не удалось загрузить вложение в память · максимум 24 МиБ") }
                    return@launch
                }
                val name = if (uri.scheme == "content") runCatching {
                    getApplication<Application>().contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                }.getOrNull() else uri.lastPathSegment
                AgentAttachment(name ?: if (isImage) "photo.jpg" else "file", "memory:${UUID.randomUUID()}",
                    bytes.size.toLong(), isImage, uncompressed, bytes)
            } else {
                repo.saveAgentAttachmentFromUri(uri, isImage, uncompressed) ?: return@launch
            }
            _uiState.update { st ->
                if (st.activeTab.id != tab.id || st.activeProfileId != tab.profileId) st
                else st.copy(agentPendingAttachments = st.agentPendingAttachments + attachment)
            }
        }
    }

    fun removeAgentAttachment(localPath: String) {
        _uiState.update { st ->
            st.copy(agentPendingAttachments = st.agentPendingAttachments.filterNot { it.localPath == localPath })
        }
    }

    fun selectLibraryTab(tab: LibrarySubTab) {
        _uiState.update { it.copy(activeLibraryTab = tab) }
        if (tab == LibrarySubTab.PASSWORDS) refreshLibraryTab()
    }

    fun refreshLibraryTab() {
        val before = _uiState.value
        if (before.refreshingLibraryTab != null) return
        val profile = before.profiles.firstOrNull { it.id == before.activeProfileId } ?: return
        val tab = before.activeLibraryTab
        _uiState.update { it.copy(refreshingLibraryTab = tab) }
        viewModelScope.launch {
            try {
                val after = withContext(Dispatchers.IO) {
                    when (tab) {
                        LibrarySubTab.BOOKMARKS -> before.copy(bookmarks = loadLatestProfileState(profile).bookmarks)
                        LibrarySubTab.READING_LIST -> before.copy(readingList = loadLatestProfileState(profile).readingList)
                        LibrarySubTab.HISTORY -> before.copy(history = loadLatestProfileState(profile).history)
                        LibrarySubTab.DOWNLOADS -> before.copy(downloads = loadLatestProfileState(profile).downloads.map { item ->
                            val file = File(item.localPath)
                            if (item.kind == "archive" && !item.completed && item.failedMessage == null && file.length() > 0) {
                                val size = file.length()
                                item.copy(completed = true, downloadedBytes = size, totalBytes = size)
                            } else item
                        })
                        LibrarySubTab.PASSWORDS -> before.copy(passwords = repo.loadPasswords(profile.id))
                    }
                }
                _uiState.update { now ->
                    if (now.activeProfileId != profile.id) now else now.copy(
                        bookmarks = if (tab == LibrarySubTab.BOOKMARKS && now.bookmarks == before.bookmarks) after.bookmarks else now.bookmarks,
                        readingList = if (tab == LibrarySubTab.READING_LIST && now.readingList == before.readingList) after.readingList else now.readingList,
                        history = if (tab == LibrarySubTab.HISTORY && now.history == before.history) after.history else now.history,
                        downloads = if (tab == LibrarySubTab.DOWNLOADS && now.downloads == before.downloads) after.downloads else now.downloads,
                        passwords = if (tab == LibrarySubTab.PASSWORDS && now.passwords == before.passwords) after.passwords else now.passwords,
                        libraryRefreshVersion = now.libraryRefreshVersion + 1,
                    )
                }
            } finally {
                _uiState.update { it.copy(refreshingLibraryTab = null) }
            }
        }
    }

    private fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState =
        profileStateWriter.latest(profile.id) ?: repo.loadProfileState(profile)

    fun setAddressInput(value: String) {
        _uiState.update { it.copy(addressInput = value) }
    }

    fun openExternalUrl(url: String, profileId: String? = null, incognito: Boolean? = null) {
        if (!_ready.value) {
            pendingStartupUrl = url
            pendingStartupProfileId = profileId
            pendingStartupIncognito = incognito
            return
        }
        if (!profileId.isNullOrBlank() && profileId != _uiState.value.activeProfileId) {
            switchProfile(profileId)
        }
        if (incognito == true && !_uiState.value.activeTab.incognito) {
            createTab(incognito = true, url = url)
            geckoEngine.loadUrl(
                tabId = _uiState.value.activeTabId,
                url = url,
                replaceHistory = false,
                tabHint = _uiState.value.activeTab,
                fingerprintHint = _uiState.value.fingerprintConfig,
            )
            return
        }
        navigateToInput(url)
    }

    fun navigateToInput(raw: String = _uiState.value.addressInput, searchEngineOverride: SearchEngineEntry? = null) {
        val st = _uiState.value
        val normalized = normalizeUrl(raw, searchEngineOverride ?: st.activeSearchEngine)
        navigateToUrl(normalized, replaceHistory = st.activeTab.isOffline)
    }

    fun reloadActivePage() {
        val tab = _uiState.value.activeTab
        if (!tab.isOffline && tab.url.startsWith("http", true)) {
            val hadError = !tab.lastLoadError.isNullOrBlank() || tab.id in _uiState.value.activePageLoads
            navigateToUrl(
                url = tab.url,
                replaceHistory = tab.lastLoadError == null,
                bypassCache = true,
                forceRecycleSession = hadError,
            )
        }
    }

    private fun navigateToUrl(
        url: String,
        replaceHistory: Boolean = false,
        bypassCache: Boolean = false,
        forceRecycleSession: Boolean = false,
    ) {
        val state = _uiState.value
        val activeId = state.activeTab.id
        if (state.activeTab.frozen) {
            geckoEngine.setTabSuspended(activeId, false)
        }
        val isHttp = url.startsWith("http://", true)
        val tab = state.activeTab.copy(
            url = url,
            title = if (url == state.activeTab.url) state.activeTab.title else Uri.parse(url).host.orEmpty(),
            sleeping = false,
            frozen = false,
            readerMode = false,
            lastLoadError = null,
            lastErrorIsProxy = false,
            isConnectionSecure = !isHttp,
            insecureConnectionWarning = if (isHttp) "Соединение с сайтом не защищено (HTTP)" else null,
            offlineEntryId = null,
            offlineFilePath = null,
            offlineSourceUrl = null,
            translationMode = TranslationMode.OFF,
            translationShowingOriginal = false,
            lastActiveAtMs = System.currentTimeMillis(),
        )
        abortTranslation()
        offlineOrigins.remove(tab.id)
        cachedPageTabs.remove(tab.id)
        pendingPageSnapshots.remove(tab.id)?.cancel()
        _uiState.update { st ->
            st.copy(
                showNewTabHome = false,
                missingOfflineEntry = null,
                addressInput = url,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                pageProgress = 5,
                activeTextSelection = null,
                tabs = st.tabs.map { if (it.id == tab.id) tab else it },
            )
        }
        beginOrUpdatePageLoad(activeId, url, "Подготовка перехода", "Старт перехода → $url")
        geckoEngine.loadUrl(
            tabId = tab.id,
            url = url,
            replaceHistory = replaceHistory,
            tabHint = tab,
            fingerprintHint = _uiState.value.fingerprintConfig,
            bypassCache = bypassCache,
            forceRecycleSession = forceRecycleSession,
        )
    }

    fun stopLoadingActivePage() {
        val tabId = _uiState.value.activeTab.id
        geckoEngine.stopLoading(tabId)
        _uiState.update { st ->
            st.copy(
                activePageLoads = st.activePageLoads - tabId,
                pageProgress = 100,
            )
        }
    }

    fun dismissInsecureWarningForHost(host: String) {
        val clean = host.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return
        _uiState.update { it.copy(dismissedInsecureHosts = it.dismissedInsecureHosts + clean) }
    }

    fun browserBack() {
        val st = _uiState.value
        val tab = st.activeTab
        when {
            st.missingOfflineEntry != null -> {
                clearMissingOfflineEntry()
                navigateBack()
            }
            tab.readerMode -> toggleReaderMode()
            tab.isOffline -> leaveOfflinePage(tab)
            st.chromeHidden -> restoreChrome()
            !st.showNewTabHome && tab.canGoBack -> {
                _uiState.update { now ->
                    now.copy(tabs = now.tabs.map {
                        if (it.id == tab.id) it.copy(lastLoadError = null, lastErrorIsProxy = false) else it
                    })
                }
                geckoEngine.goBack(tab.id)
            }
            !st.showNewTabHome -> openNewTabHome()
        }
    }

    private fun leaveOfflinePage(tab: BrowserTabState) {
        val origin = offlineOrigins.remove(tab.id)
        closeTab(tab.id, offerUndo = false)
        val next = _uiState.value
        val previous = next.tabs.firstOrNull { it.id == origin?.tabId } ?: next.activeTab
        prepareRestoredOffline(previous, next.readingList)
        _uiState.update {
            it.copy(
                activeTabId = previous.id,
                showNewTabHome = origin?.wasHome ?: (previous.title == "Новая вкладка" && previous.url == it.customization.homepageUrl),
                addressInput = previous.url,
                chromeHidden = false,
                chromeManualHidden = false,
                activeScreen = origin?.screen ?: MBrowserScreen.LIBRARY,
                backStack = origin?.stack ?: listOf(MBrowserScreen.BROWSER),
                activeLibraryTab = origin?.libraryTab ?: if (tab.offlineEntryId != null) LibrarySubTab.READING_LIST else LibrarySubTab.DOWNLOADS,
            )
        }
        persistActiveProfile()
    }

    fun openNewTabHome() {
        _uiState.update {
            it.copy(
                showNewTabHome = true,
                missingOfflineEntry = null,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                addressInput = "",
            )
        }
    }

    fun goHome() {
        val cust = _uiState.value.customization
        if (cust.openHomepageUrlOnHomeButton && cust.homepageUrl.isNotBlank()) {
            navigateToInput(cust.homepageUrl)
        } else {
            openNewTabHome()
        }
    }

    private fun normalizeUrl(raw: String, engine: SearchEngineEntry): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return _uiState.value.customization.homepageUrl
        if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) return trimmed
        val host = trimmed.substringBefore('/').substringBefore(':')
        if (trimmed.none(Char::isWhitespace) && (host.contains('.') || host.equals("localhost", true) || trimmed.startsWith("["))) {
            return "https://$trimmed"
        }
        return engine.buildSearchUrl(trimmed, Uri.encode(trimmed))
    }

    // Custom Search Engines
    fun addSearchEngine(name: String, urlTemplate: String) {
        val cleanName = name.trim()
        val cleanTpl = urlTemplate.trim()
        if (cleanName.isEmpty() || cleanTpl.isEmpty()) return
        val normalizedTpl = if (cleanTpl.startsWith("http://", true) || cleanTpl.startsWith("https://", true)) {
            cleanTpl
        } else {
            "https://$cleanTpl"
        }
        val entry = SearchEngineEntry(
            id = "se-${System.currentTimeMillis()}",
            name = cleanName,
            urlTemplate = normalizedTpl,
            isBuiltIn = false,
        )
        updateCustomization {
            copy(
                searchEngines = searchEngines + entry,
                activeSearchEngineId = entry.id,
            )
        }
        _uiState.update { it.copy(statusBanner = "Поисковая система «$cleanName» добавлена") }
    }

    fun deleteSearchEngine(engineId: String) {
        updateCustomization {
            val remaining = searchEngines.filterNot { it.id == engineId && !it.isBuiltIn }
            val fallbackId = remaining.firstOrNull()?.id ?: "google"
            copy(
                searchEngines = remaining,
                activeSearchEngineId = if (activeSearchEngineId == engineId) fallbackId else activeSearchEngineId,
                homeSearchEngineId = if (homeSearchEngineId == engineId) fallbackId else homeSearchEngineId,
            )
        }
    }

    // Tabs, Groups, Sleep, Freeze, Private, Restore
    fun createTab(incognito: Boolean = false, url: String = _uiState.value.customization.homepageUrl, groupId: String? = null) {
        val next = BrowserTabState(
            id = (if (incognito) "incog-" else "tab-") + UUID.randomUUID().toString().take(8),
            profileId = _uiState.value.activeProfileId,
            url = url,
            title = if (incognito) "Инкогнито" else "Новая вкладка",
            incognito = incognito,
            incognitoProxyEnabled = true,
            groupId = groupId,
        )
        val isHome = url == _uiState.value.customization.homepageUrl
        _uiState.update { st ->
            st.copy(
                tabs = listOf(next) + st.tabs,
                activeTabId = next.id,
                agentPendingAttachments = if (st.activeTab.incognito != next.incognito) emptyList() else st.agentPendingAttachments,
                pendingQuote = if (st.activeTab.incognito != next.incognito) null else st.pendingQuote,
                pendingAttachment = if (st.activeTab.incognito != next.incognito) null else st.pendingAttachment,
                addressInput = if (isHome) "" else next.url,
                showNewTabHome = isHome,
                missingOfflineEntry = null,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                activeTabsCollection = if (incognito) 1 else 0,
            )
        }
        syncEngineConfig()
        if (!isHome && url.startsWith("http", true)) {
            beginOrUpdatePageLoad(next.id, url, "Открытие новой вкладки", "Новая вкладка → $url")
        }
        persistActiveProfile()
    }

    fun selectTab(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val changed = _uiState.value.activeTabId != tabId
        if (changed) abortTranslation()
        val woken = if (target.sleeping) target.copy(sleeping = false, lastActiveAtMs = System.currentTimeMillis())
        else target.copy(lastActiveAtMs = System.currentTimeMillis())
        if (target.sleeping) geckoEngine.setTabSuspended(tabId, false)
        prepareRestoredOffline(woken, _uiState.value.readingList)
        val isHome = woken.title == "Новая вкладка" && woken.url == _uiState.value.customization.homepageUrl
        _uiState.update { st ->
            st.copy(
                tabs = st.tabs.map { if (it.id == tabId) woken else it },
                activeTabId = tabId,
                agentPendingAttachments = if (st.activeTab.incognito != target.incognito) emptyList() else st.agentPendingAttachments,
                pendingQuote = if (st.activeTab.incognito != target.incognito) null else st.pendingQuote,
                pendingAttachment = if (st.activeTab.incognito != target.incognito) null else st.pendingAttachment,
                addressInput = if (isHome) "" else woken.url,
                showNewTabHome = isHome,
                missingOfflineEntry = null,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
            )
        }
        if (changed && !woken.translationShowingOriginal && woken.translationMode != TranslationMode.OFF) {
            val settings = _uiState.value.translationSettings
            if (settings.engine(false) != TranslationEngineKind.LEGACY) {
                geckoEngine.sendTabCommand("watchTextTranslation", tabId) { put("enabled", true) }
            }
            if (woken.translationMode != TranslationMode.MODE_A_TEXT_CHUNKS) {
                geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tabId) {
                    put("enabled", true)
                    put("visibleOnly", settings.engine(true) != TranslationEngineKind.LEGACY)
                }
            }
        }
        persistActiveProfile()
    }

    fun closeTab(tabId: String, offerUndo: Boolean = true) {
        if (_uiState.value.activeTabId == tabId) abortTranslation()
        val st = _uiState.value
        val target = st.tabs.firstOrNull { it.id == tabId } ?: return
        if (target.pinned && offerUndo) return
        if (target.incognito) pageTranslationCache.closePrivateTab(tabId)
        popupParentTabs.remove(tabId)
        offlineOrigins.remove(tabId)
        cachedPageTabs.remove(tabId)
        lastCachedPageUrls.remove(tabId)
        pendingPageSnapshots.remove(tabId)?.cancel()
        sessionStateSaveJobs.remove(tabId)?.cancel()
        geckoEngine.closeTabSession(tabId, target.incognito)
        if (!target.incognito) {
            val profileId = st.activeProfileId
            viewModelScope.launch(Dispatchers.IO) { repo.deleteTabSessionState(profileId, tabId) }
        }
        val remaining = st.tabs.filterNot { it.id == tabId }.ifEmpty {
            listOf(BrowserTabState(id = "tab-new-${System.currentTimeMillis()}", profileId = st.activeProfileId, url = st.customization.homepageUrl))
        }
        val nextActive = if (st.activeTabId == tabId) remaining.first() else remaining.first { it.id == st.activeTabId }
        val nextClosed = if (target.incognito || !offerUndo) st.closedTabs else (listOf(ClosedTabRecord(target)) + st.closedTabs).take(25)
        val clearPrivateChats = target.incognito && remaining.none { it.incognito }
        _uiState.update {
            it.copy(
                tabs = remaining,
                closedTabs = nextClosed,
                activeTabId = nextActive.id,
                addressInput = nextActive.url,
                activePageLoads = it.activePageLoads - tabId,
                sessionVersions = it.sessionVersions - tabId,
                privateAgentConversations = if (clearPrivateChats) emptyList() else it.privateAgentConversations,
                agentPendingAttachments = if (it.activeTabId == tabId) emptyList() else it.agentPendingAttachments,
                pendingQuote = if (it.activeTabId == tabId) null else it.pendingQuote,
                pendingAttachment = if (it.activeTabId == tabId) null else it.pendingAttachment,
                undoBanner = when {
                    !offerUndo -> it.undoBanner
                    target.incognito -> UndoBannerState("Приватная вкладка закрыта")
                    else -> UndoBannerState("Вкладка закрыта", "Вернуть", "undo-tab")
                },
            )
        }
        persistActiveProfile()
    }

    fun closeUnpinnedTabs() {
        val st = _uiState.value
        val toClose = st.tabs.filterNot { it.pinned || it.incognito }
        val closeIds = toClose.map { it.id }.toSet()
        toClose.forEach {
            pendingPageSnapshots.remove(it.id)?.cancel()
            sessionStateSaveJobs.remove(it.id)?.cancel()
            lastCachedPageUrls.remove(it.id)
            geckoEngine.closeTabSession(it.id, false)
        }
        if (closeIds.isNotEmpty()) {
            val profileId = st.activeProfileId
            viewModelScope.launch(Dispatchers.IO) {
                closeIds.forEach { repo.deleteTabSessionState(profileId, it) }
            }
        }
        val kept = st.tabs.filter { it.pinned || it.incognito }.ifEmpty {
            listOf(BrowserTabState(id = "tab-home-${System.currentTimeMillis()}", profileId = st.activeProfileId, url = st.customization.homepageUrl))
        }
        val closedAdd = toClose.map { ClosedTabRecord(it) }
        _uiState.update {
            it.copy(
                tabs = kept,
                closedTabs = (closedAdd + it.closedTabs).take(25),
                activeTabId = kept.first().id,
                addressInput = kept.first().url,
                activePageLoads = it.activePageLoads - closeIds,
                sessionVersions = it.sessionVersions - closeIds,
                statusBanner = "Незакреплённые обычные вкладки закрыты",
            )
        }
        persistActiveProfile()
    }

    fun restoreLastClosedTab() {
        val st = _uiState.value
        val first = st.closedTabs.firstOrNull() ?: return
        prepareRestoredOffline(first.tab, st.readingList)
        _uiState.update {
            it.copy(
                tabs = listOf(first.tab) + it.tabs,
                closedTabs = it.closedTabs.drop(1),
                activeTabId = first.tab.id,
                addressInput = first.tab.url,
                showNewTabHome = false,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                undoBanner = null,
            )
        }
        persistActiveProfile()
    }

    fun togglePinTab(tabId: String) {
        _uiState.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(pinned = !it.pinned) else it }) }
        persistActiveProfile()
    }

    fun toggleSleepTab(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val nextSleep = !target.sleeping
        if (nextSleep) geckoEngine.suspendAndDiscardSession(tabId)
        else geckoEngine.setTabSuspended(tabId, false)
        _uiState.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(sleeping = nextSleep) else it }) }
        persistActiveProfile()
    }

    private fun sleepIdleBackgroundTabs() {
        val st = _uiState.value
        val timeoutMin = st.concurrencySettings.autoSleepTabsMinutes.coerceAtLeast(1)
        val cutoff = System.currentTimeMillis() - timeoutMin * 60_000L
        val toSleep = st.tabs.filter { tab ->
            tab.id != st.activeTabId &&
                !tab.pinned &&
                !tab.sleeping &&
                !tab.frozen &&
                !tab.incognito &&
                tab.lastActiveAtMs < cutoff &&
                tab.url.startsWith("http", true)
        }
        if (toSleep.isEmpty()) return
        toSleep.forEach { geckoEngine.suspendAndDiscardSession(it.id) }
        val sleepIds = toSleep.map { it.id }.toSet()
        _uiState.update { cur ->
            cur.copy(tabs = cur.tabs.map { if (it.id in sleepIds) it.copy(sleeping = true) else it })
        }
        logAppEvent("Память", "INFO", "Автосон фоновых вкладок: ${toSleep.size}")
        persistActiveProfile()
    }

    fun handleMemoryPressure(aggressive: Boolean) {
        val st = _uiState.value
        val candidates = st.tabs
            .filter { it.id != st.activeTabId && !it.sleeping && !it.frozen && !it.pinned }
            .sortedBy { it.lastActiveAtMs }
        val toSleep = if (aggressive) candidates else candidates.dropLast(2)
        if (toSleep.isEmpty()) return
        toSleep.forEach { geckoEngine.suspendAndDiscardSession(it.id) }
        val sleepIds = toSleep.map { it.id }.toSet()
        _uiState.update { cur ->
            cur.copy(tabs = cur.tabs.map { if (it.id in sleepIds) it.copy(sleeping = true) else it })
        }
        logAppEvent("Память", "WARN", "Освобождено фоновых вкладок по сигналу ОС: ${toSleep.size}")
        persistActiveProfile()
    }

    fun toggleFreezeActiveTab() {
        val tab = _uiState.value.activeTab
        val nextFrozen = !tab.frozen
        geckoEngine.sendTabCommand("setPageFrozen", tab.id) {
            put("frozen", nextFrozen)
        }
        _uiState.update { st ->
            st.copy(
                tabs = st.tabs.map { if (it.id == tab.id) it.copy(frozen = nextFrozen) else it },
                statusBanner = if (nextFrozen) "Страница заморожена · скрипты и таймеры остановлены" else "Страница разморожена",
            )
        }
        persistActiveProfile()
    }

    fun isProxyActiveForCurrentContext(st: MBrowserUiState = _uiState.value): Boolean {
        val tab = st.activeTab
        if (tab.incognito) {
            val incog = st.proxyProfiles.firstOrNull { it.id == st.incognitoDefaultProxyId }
            return tab.incognitoProxyEnabled && incog != null && incog.protocol != ProxyProtocol.DIRECT
        }
        val host = runCatching { Uri.parse(tab.url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val siteRule = if (host.isNotBlank()) {
            st.siteProxyRules.firstOrNull { app.mbrowser.engine.domainMatchesPatternApex(host, it.domainPattern) }
        } else null
        if (siteRule != null) {
            val ruleProxy = st.proxyProfiles.firstOrNull { it.id == siteRule.proxyProfileId }
            return siteRule.enabled && ruleProxy != null && ruleProxy.protocol != ProxyProtocol.DIRECT
        }
        val global = st.proxyProfiles.firstOrNull { it.id == st.globalProxyId }
        return global != null && global.protocol != ProxyProtocol.DIRECT
    }

    fun toggleQuickProxyForActiveContext(): Boolean {
        val st = _uiState.value
        val tab = st.activeTab
        if (tab.incognito) {
            toggleIncognitoProxy(tab.id)
            geckoEngine.bumpNetworkEpoch("incog-proxy-toggle")
            return true
        }
        val host = runCatching { Uri.parse(tab.url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val siteRule = if (host.isNotBlank() && !st.showNewTabHome) {
            st.siteProxyRules.firstOrNull { app.mbrowser.engine.domainMatchesPatternApex(host, it.domainPattern) }
        } else null
        if (siteRule != null) {
            val nextEnabled = !siteRule.enabled
            _uiState.update { cur ->
                cur.copy(
                    siteProxyRules = cur.siteProxyRules.map {
                        if (it.id == siteRule.id) it.copy(enabled = nextEnabled) else it
                    },
                    statusBanner = if (nextEnabled) "Прокси для $host включён" else "Прокси для $host отключён",
                )
            }
            syncEngineConfig()
            geckoEngine.bumpNetworkEpoch("site-proxy-toggle")
            persistActiveProfile()
            return true
        }
        val currentGlobal = st.proxyProfiles.firstOrNull { it.id == st.globalProxyId }
        if (currentGlobal != null && currentGlobal.protocol != ProxyProtocol.DIRECT) {
            lastNonDirectGlobalProxyId = currentGlobal.id
            setGlobalProxy("direct")
            _uiState.update { it.copy(statusBanner = "Прокси отключён (прямое соединение)") }
            return true
        }
        val candidate = st.proxyProfiles.firstOrNull { it.id == lastNonDirectGlobalProxyId && it.protocol != ProxyProtocol.DIRECT }
            ?: st.proxyProfiles.firstOrNull { it.protocol != ProxyProtocol.DIRECT && !it.host.startsWith("127.0.0.1") }
            ?: st.proxyProfiles.firstOrNull { it.protocol != ProxyProtocol.DIRECT }
        if (candidate != null) {
            setGlobalProxy(candidate.id)
            _uiState.update { it.copy(statusBanner = "Прокси включён · ${candidate.name}") }
            return true
        }
        return false
    }

    fun toggleDesktopMode() {
        val tab = _uiState.value.activeTab
        val nextDesktop = !tab.desktopMode
        geckoEngine.setDesktopMode(tab.id, nextDesktop)
        _uiState.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(desktopMode = nextDesktop) else it }) }
        persistActiveProfile()
    }

    private fun resolveEffectiveProxyForUrl(
        url: String,
        incognito: Boolean = false,
        documentUrl: String? = null,
        privateProxyEnabled: Boolean = _uiState.value.activeTab.incognitoProxyEnabled,
    ): ProxyProfile? {
        val st = _uiState.value
        val host = Uri.parse(url).host.orEmpty().lowercase(Locale.ROOT)
        val documentHost = documentUrl?.let { Uri.parse(it).host.orEmpty().lowercase(Locale.ROOT) }.orEmpty()
        val rule = st.siteProxyRules.firstOrNull { rule ->
            val pattern = rule.domainPattern.lowercase(Locale.ROOT).trim().removePrefix("*.")
            rule.enabled && pattern.isNotEmpty() &&
                (documentUrl == null || rule.proxyAllSubresources) &&
                (host == pattern || host.endsWith(".$pattern") ||
                    documentHost == pattern || documentHost.endsWith(".$pattern"))
        }
        val proxyId = when {
            rule != null -> rule.proxyProfileId
            incognito && privateProxyEnabled -> st.incognitoDefaultProxyId
            incognito && documentUrl != null -> "direct"
            else -> st.globalProxyId
        }
        return st.proxyProfiles.firstOrNull { it.id == proxyId && it.protocol != ProxyProtocol.DIRECT && it.host.isNotBlank() && it.port > 0 }
    }

    private fun fetchBytesWithProxy(
        url: String,
        incognito: Boolean = false,
        imageDocumentUrl: String? = null,
        imageReferrerPolicy: String = "",
        maxBytes: Int = Int.MAX_VALUE,
        bypassCache: Boolean = false,
    ): Pair<ByteArray, String>? {
        if (url.startsWith("data:", ignoreCase = true)) {
            val comma = url.indexOf(',')
            if (comma > 0) {
                val header = url.substring(5, comma)
                val mime = header.substringBefore(';').ifBlank { "application/octet-stream" }
                val payload = url.substring(comma + 1)
                val bytes = if (header.contains(";base64", ignoreCase = true)) {
                    runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
                } else {
                    Uri.decode(payload).toByteArray(Charsets.UTF_8)
                }
                if (bytes != null && bytes.size <= maxBytes) return bytes to mime
            }
            return null
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        return runCatching {
            var current = url
            for (hop in 0..4) {
                val profile = resolveEffectiveProxyForUrl(current, incognito, imageDocumentUrl)
                val proxy = if (profile == null) Proxy.NO_PROXY else Proxy(
                    if (profile.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
                    InetSocketAddress(profile.host, profile.port),
                )
                if (profile != null && profile.username.isNotBlank()) {
                    Authenticator.setDefault(object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication? {
                            return if (requestorType == RequestorType.PROXY &&
                                requestingHost.equals(profile.host, ignoreCase = true) && requestingPort == profile.port
                            ) PasswordAuthentication(profile.username, profile.password.toCharArray()) else null
                        }
                    })
                }
                val conn = URL(current).openConnection(proxy) as HttpURLConnection
                try {
                    conn.connectTimeout = if (imageDocumentUrl != null) 12_000 else 10_000
                    conn.readTimeout = if (imageDocumentUrl != null) 20_000 else 16_000
                    conn.instanceFollowRedirects = false
                    if (bypassCache) {
                        conn.useCaches = false
                        conn.setRequestProperty("Cache-Control", "no-cache, no-store")
                        conn.setRequestProperty("Pragma", "no-cache")
                    }
                    conn.setRequestProperty("User-Agent", _uiState.value.fingerprintConfig.customUserAgent.ifBlank {
                        "Mozilla/5.0 (Android 13; Mobile; rv:161.0) Gecko/161.0 Firefox/161.0"
                    })
                    if (imageDocumentUrl != null) {
                        conn.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/svg+xml,image/*;q=0.8,*/*;q=0.5")
                        imageReferer(imageDocumentUrl, current, imageReferrerPolicy)?.let {
                            conn.setRequestProperty("Referer", it)
                        }
                    }
                    if (profile?.protocol == ProxyProtocol.HTTP && profile.username.isNotBlank()) {
                        val creds = Base64.encodeToString("${profile.username}:${profile.password}".toByteArray(), Base64.NO_WRAP)
                        conn.setRequestProperty("Proxy-Authorization", "Basic $creds")
                    }
                    val code = conn.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val loc = conn.getHeaderField("Location")?.takeIf(String::isNotBlank) ?: return null
                        val redirect = URL(URL(current), loc)
                        if (redirect.protocol !in setOf("http", "https")) return null
                        current = redirect.toString()
                        continue
                    }
                    if (code !in 200..299 || conn.contentLengthLong > maxBytes) return null
                    val mime = conn.contentType?.substringBefore(';')?.trim().orEmpty()
                    val bytes = conn.inputStream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count > maxBytes - output.size()) return null
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    return bytes to mime
                } finally {
                    conn.disconnect()
                }
            }
            null
        }.getOrNull()
    }

    private fun imageReferer(documentUrl: String, targetUrl: String, imagePolicy: String): String? {
        val profilePolicy = _uiState.value.fingerprintConfig.referrerPolicy
        if (profilePolicy == "no-referrer" || imagePolicy == "no-referrer") return null
        val source = Uri.parse(documentUrl)
        val target = Uri.parse(targetUrl)
        if (source.scheme !in setOf("http", "https") || source.host.isNullOrBlank()) return null
        if (source.scheme == "https" && target.scheme != "https") return null
        val sameOrigin = source.scheme == target.scheme && source.host.equals(target.host, true) &&
            (source.port.takeIf { it >= 0 } ?: if (source.scheme == "https") 443 else 80) ==
            (target.port.takeIf { it >= 0 } ?: if (target.scheme == "https") 443 else 80)
        if (imagePolicy == "same-origin" && !sameOrigin) return null
        val authority = source.encodedAuthority?.substringAfterLast('@') ?: return null
        val origin = "${source.scheme}://$authority/"
        return if (sameOrigin && imagePolicy !in setOf("origin", "strict-origin") && profilePolicy != "origin") {
            source.buildUpon().encodedAuthority(authority).fragment(null).build().toString()
        } else origin
    }

    private fun decodeHtmlEntities(raw: String): String =
        raw.replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")

    private fun extractArticleBlocksFromHtml(html: String): Pair<String, List<String>> {
        val title = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)
            ?.let { decodeHtmlEntities(it).trim() }.orEmpty()
        val bodyOnly = html
            .replace(Regex("<(script|style|noscript|svg|nav|footer)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), " ")
        val tagBlocks = Regex("<(h[1-4]|p|li|blockquote|pre)[^>]*>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE)
            .findAll(bodyOnly)
            .map { decodeHtmlEntities(it.groupValues[2].replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ")).trim() }
            .filter { it.length >= 12 }
            .distinct()
            .take(180)
            .toList()
        val finalBlocks = if (tagBlocks.isNotEmpty()) tagBlocks else {
            decodeHtmlEntities(bodyOnly.replace(Regex("<[^>]+>"), "\n"))
                .split(Regex("\\n+"))
                .map { it.replace(Regex("\\s+"), " ").trim() }
                .filter { it.length >= 20 }
                .distinct()
                .take(120)
        }
        return title to finalBlocks
    }

    private fun schedulePageSnapshot(tab: BrowserTabState) {
        pendingPageSnapshots.remove(tab.id)?.cancel()
        pendingPageSnapshots[tab.id] = viewModelScope.launch {
            try {
                delay(5000)
                val st = _uiState.value
                if (st.activePageLoads.isNotEmpty()) return@launch
                val host = Uri.parse(tab.url).host.orEmpty()
                if (host.isBlank() || st.tabs.none { it.id == tab.id && it.url == tab.url }) return@launch
                val snap = geckoEngine.requestTabCommand("captureCacheSnapshot", tab.id, timeoutMs = 3500L)
                if (snap?.optString("url") != tab.url) return@launch
                val html = snap.optString("htmlSnapshot")
                if (html.isBlank()) return@launch
                withContext(Dispatchers.IO) {
                    RustBridge.cachePut(host, "page:${tab.url}", "page_html", html.encodeToByteArray())
                }
                lastCachedPageUrls[tab.id] = tab.url
            } finally {
                if (pendingPageSnapshots[tab.id] === coroutineContext[Job]) pendingPageSnapshots.remove(tab.id)
            }
        }
    }

    fun openCachedActivePage() {
        val tab = _uiState.value.activeTab
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                val host = Uri.parse(tab.url).host.orEmpty()
                val bytes = RustBridge.cacheGet(host, "page:${tab.url}")
                if (bytes.isEmpty()) null else runCatching {
                    OfflinePageFiles.write(File(getApplication<Application>().cacheDir, "cached-${tab.id}.html"), bytes.decodeToString())
                }.getOrNull()
            }
            if (_uiState.value.activeTab != tab) return@launch
            if (file == null) {
                _uiState.update { it.copy(statusBanner = "Для этой страницы нет копии в кэше") }
            } else {
                cachedPageTabs += tab.id
                _uiState.update { st ->
                    st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(lastLoadError = null, lastErrorIsProxy = false) else it },
                        statusBanner = "Страница открыта из кэша")
                }
                geckoEngine.openCachedPage(tab.id, file)
            }
        }
    }

    fun toggleReaderMode() {
        val tab = _uiState.value.activeTab
        val entering = !tab.readerMode
        if (!entering) {
            _uiState.update { st ->
                st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(readerMode = false) else it })
            }
            persistActiveProfile()
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val extracted = if (tab.offlineEntryId == null) {
                geckoEngine.requestTabCommand("extractReader", tabId = tab.id, timeoutMs = 2500L)
            } else null

            val arr = extracted?.optJSONArray("blocks")
            var blocks = if (arr != null) {
                (0 until arr.length()).mapNotNull { i -> arr.optString(i).trim().takeIf { it.isNotEmpty() } }
            } else emptyList()
            var title = extracted?.optString("title").orEmpty().ifBlank { tab.title }

            if (blocks.isEmpty()) {
                val offlineItem = tab.offlineEntryId?.let { id -> _uiState.value.readingList.firstOrNull { it.id == id } }
                val offlineHtml = offlineItem?.offlineHtmlPath?.let { path ->
                    File(path).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }
                }
                if (!offlineHtml.isNullOrBlank()) {
                    val (parsedTitle, parsedBlocks) = extractArticleBlocksFromHtml(offlineHtml)
                    if (parsedTitle.isNotBlank()) title = parsedTitle
                    blocks = parsedBlocks
                }
            }

            if (blocks.isEmpty() && tab.url.startsWith("http")) {
                val host = runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("")
                val htmlText = fetchBytesWithProxy(tab.url, tab.incognito)?.first?.let { String(it, Charsets.UTF_8) }
                    ?: if (host.isNotBlank()) {
                        RustBridge.cacheGet(host, "page:${tab.url}").takeIf { it.isNotEmpty() }?.let { String(it, Charsets.UTF_8) }
                    } else null
                if (!htmlText.isNullOrBlank()) {
                    val (parsedTitle, parsedBlocks) = extractArticleBlocksFromHtml(htmlText)
                    if (parsedTitle.isNotBlank()) title = parsedTitle
                    blocks = parsedBlocks
                }
            }

            _uiState.update { st ->
                st.copy(
                    readerArticle = ReaderArticleContent(title = title, url = tab.url, blocks = blocks),
                    chromeHidden = false,
                    chromeManualHidden = false,
                    tabs = st.tabs.map { if (it.id == tab.id) it.copy(readerMode = true) else it }
                )
            }
            persistActiveProfile()
        }
    }

    fun toggleIncognitoProxy(tabId: String) {
        _uiState.update { st ->
            st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(incognitoProxyEnabled = !it.incognitoProxyEnabled) else it })
        }
        syncEngineConfig()
    }

    fun createTabGroup(name: String, colorKey: String = "blue") {
        if (name.isBlank()) return
        val group = TabGroup(id = "grp-${System.currentTimeMillis()}", name = name.trim(), colorKey = colorKey)
        _uiState.update { it.copy(tabGroups = it.tabGroups + group) }
        persistActiveProfile()
    }

    fun toggleGroupCollapse(groupId: String) {
        _uiState.update { st -> st.copy(tabGroups = st.tabGroups.map { if (it.id == groupId) it.copy(collapsed = !it.collapsed) else it }) }
    }

    fun assignTabToGroup(tabId: String, groupId: String?) {
        _uiState.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(groupId = groupId) else it }) }
        persistActiveProfile()
    }

    // Profiles & Customization
    fun switchProfile(profileId: String) {
        if (_uiState.value.activeProfileId != profileId) abortTranslation()
        persistActiveProfile(immediate = true)
        val profile = _uiState.value.profiles.firstOrNull { it.id == profileId } ?: return
        if (_uiState.value.isAgentBusy) abortAgentTask()
        closeLocalDocument()
        abortTranslation()
        geckoEngine.closeAllSessions()
        val loaded = loadLatestProfileState(profile)
        val profilePasswords = repo.loadPasswords(profile.id)
        val tabs = loaded.tabs.ifEmpty { DefaultData.initialProfileState(profile).tabs }
        val activeTab = tabs.firstOrNull { it.id == loaded.activeTabId } ?: tabs.first()
        prepareRestoredOffline(activeTab, loaded.readingList)
        RustBridge.switchCacheDir(
            repo.cacheDirectoryPath(profile.id),
            loaded.concurrencySettings.maxCacheBudgetMb.coerceAtLeast(1).toLong() * 1024L * 1024L,
            loaded.concurrencySettings.perSiteQuotaMb.coerceAtLeast(1).toLong() * 1024L * 1024L,
        )
        _uiState.update { st ->
            st.copy(
                activeProfileId = profile.id,
                tabs = tabs,
                closedTabs = loaded.closedTabs,
                activeTabId = activeTab.id,
                tabGroups = loaded.tabGroups,
                addressInput = if (activeTab.title == "Новая вкладка" && activeTab.url == loaded.customization.homepageUrl) "" else activeTab.url,
                showNewTabHome = activeTab.title == "Новая вкладка" && activeTab.url == loaded.customization.homepageUrl,
                bookmarks = loaded.bookmarks,
                readingList = loaded.readingList,
                history = loaded.history,
                downloads = loaded.downloads,
                passwords = profilePasswords,
                proxyProfiles = loaded.proxyProfiles.ifEmpty { DefaultData.defaultProxyProfiles },
                siteProxyRules = loaded.siteProxyRules,
                globalProxyId = loaded.globalProxyId,
                incognitoDefaultProxyId = loaded.incognitoDefaultProxyId,
                adBlockConfig = loaded.adBlockConfig,
                fingerprintConfig = loaded.fingerprintConfig,
                sitePermissions = loaded.sitePermissions,
                aiProviders = loaded.aiProviders,
                aiApiKeys = loaded.aiApiKeys,
                aiModels = loaded.aiModels,
                aiFeatureRouting = loaded.aiFeatureRouting,
                concurrencySettings = loaded.concurrencySettings,
                aiLogs = loaded.aiLogs,
                logVisibility = loaded.logVisibility,
                readerPreferences = loaded.readerPreferences,
                customization = loaded.customization,
                ocrSettings = loaded.ocrSettings,
                translationSettings = loaded.translationSettings,
                agentConversations = loaded.agentConversations,
                privateAgentConversations = emptyList(),
                agentPendingAttachments = emptyList(),
                pendingQuote = null,
                pendingAttachment = null,
                activeAgentConversationId = loaded.activeConversationId,
                siteCachedImageHosts = loaded.siteCachedImageHosts,
                backStack = emptyList(),
                statusBanner = "Активный профиль · ${profile.name}",
            )
        }
        syncEngineConfig()
        geckoEngine.bumpNetworkEpoch("profile-switch")
        refreshCacheStats()
        repo.saveProfiles(_uiState.value.profiles, profile.id)
        viewModelScope.launch(Dispatchers.IO) {
            repo.pruneTabSessionStates(profile.id, tabs.map { it.id }.toSet())
        }
    }

    fun deleteProfile(profileId: String) {
        val st = _uiState.value
        if (st.profiles.size <= 1) {
            _uiState.update { it.copy(statusBanner = "Нельзя удалить единственный профиль") }
            return
        }
        val target = st.profiles.firstOrNull { it.id == profileId } ?: return
        val remaining = st.profiles.filterNot { it.id == profileId }
        if (st.activeProfileId == profileId) {
            switchProfile(remaining.first().id)
        }
        _uiState.update { cur ->
            cur.copy(
                profiles = cur.profiles.filterNot { it.id == profileId },
                statusBanner = "Профиль «${target.name}» удалён",
            )
        }
        repo.saveProfiles(_uiState.value.profiles, _uiState.value.activeProfileId)
        geckoEngine.clearProfileSessionContext(profileId)
        viewModelScope.launch(Dispatchers.IO) {
            repo.deleteProfileFiles(profileId)
        }
    }

    fun updateHomepageUrl(rawUrl: String) {
        val clean = rawUrl.trim().ifBlank { "https://www.google.com" }
        val normalized = if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) clean else "https://$clean"
        updateCustomization { copy(homepageUrl = normalized) }
        _uiState.update { it.copy(statusBanner = "Домашняя страница сохранена") }
    }

    fun markHomeConfigured() {
        updateCustomization { copy(homeConfigured = true) }
    }

    fun saveHomeSettings() {
        updateCustomization { copy(homeConfigured = true) }
        navigateBack()
    }

    fun hideTranslationBar() {
        updateCustomization { copy(translationBarHidden = true) }
        _uiState.update {
            it.copy(statusBanner = "Плашка свёрнута. Её можно вернуть в настройках перевода.")
        }
    }

    fun setTranslationBarVisible(visible: Boolean) {
        updateCustomization { copy(translationBarHidden = !visible) }
    }

    fun createProfile(name: String, homepageUrl: String, theme: ThemePreference) {
        if (name.isBlank()) return
        val initials = name.trim().take(2).uppercase()
        val profile = BrowserProfile(
            id = "profile-${System.currentTimeMillis()}",
            name = name.trim(),
            initials = initials,
            homepageUrl = homepageUrl.ifBlank { "https://www.google.com" },
            themePreference = theme,
        )
        _uiState.update { it.copy(profiles = it.profiles + profile) }
        repo.saveProfiles(_uiState.value.profiles, _uiState.value.activeProfileId)
        switchProfile(profile.id)
    }

    fun hideBrowserChrome() {
        _uiState.update {
            if (it.customization.chromePinned || it.showNewTabHome) it
            else it.copy(
                chromeHidden = true,
                chromeManualHidden = true,
                statusBanner = "Шапка скрыта · двойное касание вернёт панель",
            )
        }
    }

    fun toggleBrowserChromePin() {
        updateCustomization { copy(chromePinned = !chromePinned) }
        restoreChrome()
    }

    fun updateCustomization(update: CustomizationConfig.() -> CustomizationConfig) {
        _uiState.update { st ->
            val next = st.customization.update()
            st.copy(
                customization = next,
                profiles = st.profiles.map {
                    if (it.id == st.activeProfileId) {
                        it.copy(homepageUrl = next.homepageUrl, themePreference = next.theme)
                    } else it
                }
            )
        }
        persistActiveProfile()
    }

    fun setProfileAvatar(attachment: AgentAttachment) {
        if (!attachment.isImage || _uiState.value.activeTab.incognito) return
        setProfileAvatar(LocalDocumentSource(attachment.filename, path = attachment.localPath, bytes = attachment.memoryBytes))
    }

    fun setProfileAvatarFromUri(uri: Uri) = setProfileAvatar(LocalDocumentSource("Аватар", uri = uri))

    private fun setProfileAvatar(source: LocalDocumentSource) {
        val profile = _uiState.value.activeProfileId
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) {
                runCatching {
                    val app = getApplication<Application>()
                    val bytes = source.open(app).use { it.readBounded(20 * 1024 * 1024) }
                    val image = RustBridge.compressImage(bytes, 384, 92)
                    check(image.dataBase64.isNotBlank()) { "Не удалось обработать изображение" }
                    val avatar = Base64.decode(image.dataBase64, Base64.DEFAULT)
                    repo.saveAgentAttachmentFromMemory(AgentAttachment("profile-avatar.webp", "", avatar.size.toLong(),
                        isImage = true, memoryBytes = avatar)).localPath
                }.getOrNull()
            }
            if (_uiState.value.activeProfileId != profile) return@launch
            _uiState.update { state ->
                if (path == null) state.copy(statusBanner = "Не удалось сохранить аватар")
                else state.copy(profiles = state.profiles.map { if (it.id == profile) it.copy(avatarPath = path) else it },
                    statusBanner = "Аватар профиля обновлён")
            }
            if (path != null) repo.saveProfiles(_uiState.value.profiles, profile)
        }
    }

    fun setProfilePresetAvatar(presetIndex: Int) {
        val state = _uiState.value
        val profile = state.activeProfile
        val palette = presetAvatarPalette.getOrElse(presetIndex.coerceAtLeast(0) % presetAvatarPalette.size) { presetAvatarPalette.first() }
        val initials = profile.initials
        viewModelScope.launch {
            val path = withContext(Dispatchers.IO) {
                runCatching {
                    val bitmap = android.graphics.Bitmap.createBitmap(384, 384, android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bitmap)
                    val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = palette.first
                        style = android.graphics.Paint.Style.FILL
                    }
                    canvas.drawRect(0f, 0f, 384f, 384f, bgPaint)
                    val ringPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = palette.second
                        alpha = 48
                        style = android.graphics.Paint.Style.STROKE
                        strokeWidth = 10f
                    }
                    canvas.drawCircle(192f, 192f, 146f, ringPaint)
                    val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = palette.second
                        textSize = if (initials.length <= 1) 168f else 142f
                        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        textAlign = android.graphics.Paint.Align.CENTER
                    }
                    val fm = textPaint.fontMetrics
                    val baseline = 192f - (fm.ascent + fm.descent) / 2f
                    canvas.drawText(initials, 192f, baseline, textPaint)
                    val bytes = java.io.ByteArrayOutputStream().use { out ->
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                        bitmap.recycle()
                        out.toByteArray()
                    }
                    repo.saveAgentAttachmentFromMemory(
                        AgentAttachment(
                            filename = "profile-preset-$presetIndex.png",
                            localPath = "",
                            sizeBytes = bytes.size.toLong(),
                            isImage = true,
                            memoryBytes = bytes,
                        ),
                    ).localPath
                }.getOrNull()
            }
            if (_uiState.value.activeProfileId != profile.id) return@launch
            _uiState.update { current ->
                if (path == null) current.copy(statusBanner = "Не удалось создать аватар")
                else current.copy(
                    profiles = current.profiles.map { if (it.id == profile.id) it.copy(avatarPath = path) else it },
                    statusBanner = "Аватар профиля обновлён",
                )
            }
            if (path != null) repo.saveProfiles(_uiState.value.profiles, profile.id)
        }
    }

    fun clearProfileAvatar() {
        val profile = _uiState.value.activeProfileId
        _uiState.update { state ->
            state.copy(
                profiles = state.profiles.map { if (it.id == profile) it.copy(avatarPath = null) else it },
                statusBanner = "Аватар сброшен",
            )
        }
        repo.saveProfiles(_uiState.value.profiles, profile)
    }

    private companion object {
        val presetAvatarPalette = listOf(
            0xFF155B5D.toInt() to 0xFFFFFFFF.toInt(),
            0xFF365F3D.toInt() to 0xFFF7F6F1.toInt(),
            0xFF54436E.toInt() to 0xFFF3F2E9.toInt(),
            0xFF825313.toInt() to 0xFFFDFCF8.toInt(),
            0xFF20251F.toInt() to 0xFFA2DDD4.toInt(),
            0xFF922E2C.toInt() to 0xFFFDFCF8.toInt(),
        )
    }

    fun setHomeBackgroundImageFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val savedPath = repo.saveHomeBackgroundImage(uri)
            if (savedPath != null) {
                updateCustomization {
                    copy(
                        homeBackgroundType = HomeBackgroundType.IMAGE_FILE,
                        homeBackgroundImagePath = savedPath,
                    )
                }
                _uiState.update { it.copy(statusBanner = "Фон домашней страницы обновлён") }
            }
        }
    }

    fun updateReaderPreferences(update: ReaderPreferences.() -> ReaderPreferences) {
        _uiState.update { it.copy(readerPreferences = it.readerPreferences.update()) }
        persistActiveProfile()
    }

    // Privacy, AdGuard + uBlock, SOCKS5/HTTP Proxies, Quick Site Proxy, Fingerprint, Site Permissions
    fun updateAdBlock(update: AdBlockConfig.() -> AdBlockConfig) {
        _uiState.update { it.copy(adBlockConfig = it.adBlockConfig.update()) }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun addCustomAdBlockRule(rule: String) {
        if (rule.isBlank()) return
        updateAdBlock { copy(customRules = (customRules + rule.trim()).distinct()) }
    }

    fun addProxyProfile(name: String, protocol: ProxyProtocol, host: String, port: Int, user: String, pass: String, country: String): ProxyProfile {
        val profile = ProxyProfile(
            id = "proxy-${System.currentTimeMillis()}",
            name = name.ifBlank { "$protocol · $host" },
            protocol = protocol,
            host = host.trim(),
            port = port,
            username = user.trim(),
            password = pass,
            countryCode = country.ifBlank { "NET" }.uppercase(),
        )
        _uiState.update { it.copy(proxyProfiles = it.proxyProfiles + profile) }
        syncEngineConfig()
        persistActiveProfile()
        return profile
    }

    fun testProxyProfile(proxyId: String) {
        val prof = _uiState.value.proxyProfiles.firstOrNull { it.id == proxyId } ?: return
        val uri = prof.toUri() ?: "direct"
        _uiState.update { st ->
            st.copy(
                proxyProfiles = st.proxyProfiles.map {
                    if (it.id == proxyId) it.copy(testStatus = "Проверяется") else it
                }
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val res = RustBridge.testProxy(uri)
            val statusLabel = when {
                prof.protocol == ProxyProtocol.DIRECT -> "Прямой"
                res.reachable -> "Проверен"
                else -> "Ошибка"
            }
            _uiState.update { st ->
                st.copy(
                    proxyProfiles = st.proxyProfiles.map {
                        if (it.id == proxyId) it.copy(reachable = res.reachable, latencyMs = res.latencyMs, testStatus = statusLabel) else it
                    },
                    statusBanner = if (res.reachable) "Прокси ответил · ${res.latencyMs} мс" else "${prof.name}: недоступен (${res.error ?: "таймаут"})"
                )
            }
            persistActiveProfile()
        }
    }

    fun setGlobalProxy(proxyId: String) {
        _uiState.update { it.copy(globalProxyId = proxyId) }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun setIncognitoDefaultProxy(proxyId: String) {
        _uiState.update { it.copy(incognitoDefaultProxyId = proxyId) }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun addSiteProxyRule(domainPattern: String, proxyProfileId: String, proxyAllSubresources: Boolean) {
        if (domainPattern.isBlank()) return
        val clean = domainPattern.trim().lowercase()
        val rule = SiteProxyRule(
            id = "rule-${System.currentTimeMillis()}",
            domainPattern = clean,
            proxyProfileId = proxyProfileId,
            proxyAllSubresources = proxyAllSubresources,
            enabled = true,
        )
        _uiState.update {
            it.copy(siteProxyRules = listOf(rule) + it.siteProxyRules.filterNot { r -> r.domainPattern.equals(clean, ignoreCase = true) })
        }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun proxyCurrentSite(
        domainPattern: String,
        proxyProfileId: String?,
        newProtocol: ProxyProtocol?,
        newHost: String,
        newPort: Int,
        newUser: String,
        newPass: String,
        proxyAllSubresources: Boolean,
    ) {
        val targetProfileId = if (proxyProfileId != null) {
            proxyProfileId
        } else if (newProtocol != null && newProtocol != ProxyProtocol.DIRECT && newHost.isNotBlank()) {
            val created = addProxyProfile(
                name = "${newProtocol.label} · ${domainPattern.removePrefix("*.")}",
                protocol = newProtocol,
                host = newHost,
                port = newPort,
                user = newUser,
                pass = newPass,
                country = newProtocol.name,
            )
            created.id
        } else {
            // Disable rule for this site (Direct)
            _uiState.update { st ->
                st.copy(
                    siteProxyRules = st.siteProxyRules.filterNot {
                        it.domainPattern.equals(domainPattern, ignoreCase = true)
                    },
                    statusBanner = "$domainPattern использует маршрут по умолчанию"
                )
            }
            syncEngineConfig()
            persistActiveProfile()
            reloadActivePage()
            return
        }

        addSiteProxyRule(domainPattern, targetProfileId, proxyAllSubresources)
        val profName = _uiState.value.proxyProfiles.firstOrNull { it.id == targetProfileId }?.name ?: targetProfileId
        _uiState.update { it.copy(statusBanner = "Для $domainPattern выбран прокси $profName") }
        reloadActivePage()
    }

    fun toggleSiteProxyRule(ruleId: String) {
        _uiState.update { st ->
            st.copy(siteProxyRules = st.siteProxyRules.map { if (it.id == ruleId) it.copy(enabled = !it.enabled) else it })
        }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun removeSiteProxyRule(ruleId: String) {
        _uiState.update { st -> st.copy(siteProxyRules = st.siteProxyRules.filterNot { it.id == ruleId }) }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun updateFingerprint(update: FingerprintConfig.() -> FingerprintConfig) {
        _uiState.update { it.copy(fingerprintConfig = it.fingerprintConfig.update()) }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun setSitePermission(host: String, update: SitePermissionEntry.() -> SitePermissionEntry) {
        val normalized = host.trim().lowercase()
        if (normalized.isEmpty()) return
        _uiState.update { st ->
            val existing = st.sitePermissions.firstOrNull { it.host == normalized } ?: SitePermissionEntry(host = normalized)
            val updated = existing.update()
            st.copy(sitePermissions = st.sitePermissions.filterNot { it.host == normalized } + updated)
        }
        syncEngineConfig()
        persistActiveProfile()
    }

    // Storage & Concurrency (unrestricted arbitrary values with validation/warnings in UI)
    fun updateConcurrency(update: ConcurrencyAndCacheSettings.() -> ConcurrencyAndCacheSettings) {
        _uiState.update { st ->
            val next = st.concurrencySettings.update()
            RustBridge.updateCacheBudgets(
                next.maxCacheBudgetMb.coerceAtLeast(1).toLong() * 1024L * 1024L,
                next.perSiteQuotaMb.coerceAtLeast(1).toLong() * 1024L * 1024L,
            )
            st.copy(concurrencySettings = next)
        }
        persistActiveProfile()
    }

    fun resetConcurrencyToRecommended() {
        updateConcurrency { ConcurrencyAndCacheSettings() }
        _uiState.update { it.copy(statusBanner = "Параметры сброшены к рекомендуемым") }
    }

    fun refreshCacheStats() {
        viewModelScope.launch(Dispatchers.IO) {
            val stats = RustBridge.cacheStats()
            _uiState.update { it.copy(cacheTotalBytes = stats.totalBytes, siteStorageUsage = stats.sites) }
        }
        refreshDeviceStorageBreakdown()
    }

    fun refreshDeviceStorageBreakdown() {
        val profileId = _uiState.value.activeProfileId
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            fun dirSize(file: File): Long {
                if (!file.exists()) return 0L
                if (file.isFile) return file.length()
                return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            }
            val stat = runCatching { android.os.StatFs(ctx.filesDir.absolutePath) }.getOrNull()
            val total = stat?.totalBytes ?: 0L
            val free = stat?.availableBytes ?: 0L
            val rustBytes = dirSize(File(repo.cacheDirectoryPath(profileId)))
            val geckoBytes = dirSize(File(ctx.filesDir, "mozilla")) + dirSize(File(ctx.cacheDir, "mozilla"))
            val archivesBytes = dirSize(repo.archivesDirectory())
            val downloadsBytes = dirSize(repo.downloadsDirectory())
            val ocrBytes = dirSize(File(ctx.filesDir, "ocr_models")) + dirSize(File(ctx.filesDir, "translation_models"))
            _uiState.update {
                it.copy(
                    deviceStorageBreakdown = DeviceStorageBreakdown(
                        deviceTotalBytes = total,
                        deviceFreeBytes = free,
                        rustCacheBytes = rustBytes,
                        geckoBytes = geckoBytes,
                        archivesBytes = archivesBytes,
                        downloadsBytes = downloadsBytes,
                        ocrModelsBytes = ocrBytes,
                    )
                )
            }
        }
    }

    fun clearSiteCacheAndData(host: String, clearSiteData: Boolean, clearCache: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            if (clearCache) {
                pageTranslationCache.clear(host) { RustBridge.cacheClearSite(host) }
                geckoEngine.clearSiteCacheOnly(host)
            }
            if (clearSiteData && clearCache) {
                geckoEngine.clearSiteStorage(host)
            } else if (clearSiteData) {
                geckoEngine.clearSiteDataOnly(host)
            }
            val stats = RustBridge.cacheStats()
            _uiState.update {
                it.copy(
                    cacheTotalBytes = stats.totalBytes,
                    siteStorageUsage = stats.sites,
                    statusBanner = when {
                        clearSiteData && clearCache -> "Кэш и данные сайта $host очищены"
                        clearSiteData -> "Данные сайта $host (cookie/storage) очищены"
                        else -> "Кэш сайта $host очищен"
                    }
                )
            }
            refreshDeviceStorageBreakdown()
        }
    }

    fun clearAllCache() {
        viewModelScope.launch(Dispatchers.IO) {
            pageTranslationCache.clear { RustBridge.cacheClearAll() }
            geckoEngine.clearAllGeckoCaches()
            val stats = RustBridge.cacheStats()
            _uiState.update { it.copy(cacheTotalBytes = stats.totalBytes, siteStorageUsage = stats.sites, statusBanner = "Весь кэш очищен") }
            refreshDeviceStorageBreakdown()
        }
    }

    // OOP AI Hierarchy: Provider -> ApiKey -> Model
    fun addOrUpdateProvider(
        name: String,
        baseUrl: String,
        defaultProxyProfileId: String,
        supportsSubProviders: Boolean,
        notes: String,
        existingId: String? = null,
    ) {
        val provider = AiProvider(
            id = existingId ?: "prov-${System.currentTimeMillis()}",
            name = name.trim(),
            baseUrl = baseUrl.trim().trimEnd('/'),
            defaultProxyProfileId = defaultProxyProfileId,
            supportsSubProviders = supportsSubProviders,
            notes = notes.trim(),
        )
        _uiState.update { st ->
            val next = if (existingId != null) st.aiProviders.map { if (it.id == existingId) provider else it }
            else st.aiProviders + provider
            st.copy(aiProviders = next, statusBanner = "Провайдер «${provider.name}» сохранён")
        }
        persistActiveProfile()
    }

    private fun pruneFeatureRouting(
        routing: Map<String, String>,
        models: List<AiModelConfig>,
    ): Map<String, String> {
        val byId = models.associateBy { it.id }
        return routing.filter { (wire, modelId) ->
            val feature = AiRoutingFeature.entries.firstOrNull { it.wire == wire } ?: return@filter false
            val model = byId[modelId] ?: return@filter false
            isModelSelectableForFeature(feature, model.copy(enabled = true))
        }
    }

    fun deleteProvider(providerId: String) {
        _uiState.update { st ->
            val removedKeyIds = st.aiApiKeys.filter { it.providerId == providerId }.map { it.id }.toSet()
            val nextModels = st.aiModels.filterNot { it.apiKeyId in removedKeyIds }
            st.copy(
                aiProviders = st.aiProviders.filterNot { it.id == providerId },
                aiApiKeys = st.aiApiKeys.filterNot { it.providerId == providerId },
                aiModels = nextModels,
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, nextModels),
            )
        }
        persistActiveProfile()
    }

    fun addOrUpdateApiKey(
        label: String,
        providerId: String,
        secretKey: String,
        baseUrlOverride: String?,
        proxyProfileIdOverride: String?,
        existingId: String? = null,
    ) {
        val provider = _uiState.value.aiProviders.firstOrNull { it.id == providerId } ?: return
        val key = AiApiKey(
            id = existingId ?: "key-${System.currentTimeMillis()}",
            label = label.ifBlank { "${provider.name} Key" }.trim(),
            providerId = providerId,
            secretKey = secretKey.trim(),
            baseUrlOverride = baseUrlOverride?.trim()?.takeIf { it.isNotBlank() && it != provider.baseUrl },
            proxyProfileIdOverride = proxyProfileIdOverride?.takeIf { it.isNotBlank() },
        )
        _uiState.update { st ->
            val next = if (existingId != null) st.aiApiKeys.map { if (it.id == existingId) key else it }
            else st.aiApiKeys + key
            st.copy(aiApiKeys = next, statusBanner = "API-ключ «${key.label}» сохранён в Keystore")
        }
        persistActiveProfile()
    }

    fun deleteApiKey(keyId: String) {
        _uiState.update { st ->
            val nextModels = st.aiModels.filterNot { it.apiKeyId == keyId }
            st.copy(
                aiApiKeys = st.aiApiKeys.filterNot { it.id == keyId },
                aiModels = nextModels,
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, nextModels),
            )
        }
        persistActiveProfile()
    }

    fun addOrUpdateAiModel(
        modelId: String,
        displayName: String,
        apiKeyId: String,
        role: AiModelRole,
        supportsVision: Boolean,
        preferredSubProvider: String?,
        priority: Int,
        proxyProfileIdOverride: String?,
        reasoningEffort: String = "low",
        metadata: AiModelMetadata,
        existingId: String? = null,
    ) {
        val bench = RustBridge.lookupBenchmarks(modelId, role.wire)
        val savedId = existingId ?: "model-${System.currentTimeMillis()}"
        val model = AiModelConfig(
            id = savedId,
            modelId = modelId.trim(),
            displayName = displayName.ifBlank { modelId }.trim(),
            apiKeyId = apiKeyId,
            role = role,
            supportsVision = supportsVision,
            preferredSubProvider = preferredSubProvider?.trim()?.takeIf { it.isNotBlank() },
            priority = priority,
            enabled = true,
            proxyProfileIdOverride = proxyProfileIdOverride?.takeIf { it.isNotBlank() },
            reasoningEffort = reasoningEffort.trim().ifBlank { "low" },
            metadata = metadata,
            benchmark = bench,
        )
        _uiState.update { st ->
            val next = if (existingId != null) st.aiModels.map { if (it.id == existingId) model else it }
            else st.aiModels + model
            st.copy(
                aiModels = next,
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, next),
                statusBanner = "Модель ${model.modelId} сохранена · обновляем бенчмарки…",
            )
        }
        persistActiveProfile()
        refreshModelBenchmarks(savedId, silent = true)
    }

    fun refreshModelBenchmarks(modelConfigId: String, silent: Boolean = false) {
        val st = _uiState.value
        val model = st.aiModels.firstOrNull { it.id == modelConfigId } ?: return
        val profileId = st.activeProfileId
        val key = st.aiApiKeys.firstOrNull { it.id == model.apiKeyId }
        val provider = key?.let { k -> st.aiProviders.firstOrNull { it.id == k.providerId } }
        val baseUrl = key?.baseUrlOverride?.takeIf { it.isNotBlank() } ?: provider?.baseUrl.orEmpty()
        val proxyId = model.proxyProfileIdOverride
            ?: key?.proxyProfileIdOverride
            ?: provider?.defaultProxyProfileId
            ?: st.globalProxyId
        val proxyUri = st.proxyProfiles.firstOrNull { it.id == proxyId }?.toUri()
        viewModelScope.launch(Dispatchers.IO) {
            val online = RustBridge.fetchBenchmarksOnline(model.modelId, model.role.wire, baseUrl, proxyUri)
            withContext(Dispatchers.Main) {
                if (_uiState.value.activeProfileId != profileId) return@withContext
                _uiState.update { cur ->
                    cur.copy(
                        aiModels = cur.aiModels.map { if (it.id == modelConfigId) it.copy(benchmark = online) else it },
                        statusBanner = if (silent && online.source.contains("офлайн", true)) {
                            "Модель ${model.modelId} сохранена · локальные бенчмарки"
                        } else {
                            "Бенчмарки ${model.modelId} обновлены (${online.source})"
                        },
                    )
                }
                persistActiveProfile()
            }
        }
    }

    fun deleteAiModel(modelId: String) {
        _uiState.update { st ->
            val nextModels = st.aiModels.filterNot { it.id == modelId }
            st.copy(
                aiModels = nextModels,
                aiFeatureRouting = pruneFeatureRouting(st.aiFeatureRouting, nextModels),
            )
        }
        persistActiveProfile()
    }

    fun toggleAiModelEnabled(modelId: String) {
        _uiState.update { st ->
            st.copy(aiModels = st.aiModels.map { if (it.id == modelId) it.copy(enabled = !it.enabled) else it })
        }
        persistActiveProfile()
    }

    fun setAiFeatureRoute(feature: AiRoutingFeature, modelId: String?) {
        _uiState.update { st ->
            if (modelId == null) {
                st.copy(
                    aiFeatureRouting = st.aiFeatureRouting - feature.wire,
                    statusBanner = "Маршрут «${feature.title}» сброшен на автовыбор",
                )
            } else {
                val target = st.aiModels.firstOrNull { it.id == modelId } ?: return@update st
                st.copy(
                    aiFeatureRouting = st.aiFeatureRouting + (feature.wire to modelId),
                    statusBanner = "Для «${feature.title}» выбрана модель ${target.displayName}",
                )
            }
        }
        persistActiveProfile()
    }

    fun clearAllAiFeatureRoutes() {
        _uiState.update { st ->
            st.copy(
                aiFeatureRouting = emptyMap(),
                statusBanner = "Маршрутизация моделей сброшена на автовыбор",
            )
        }
        persistActiveProfile()
    }

    fun resolveModelRuntime(model: AiModelConfig): ResolvedAiModelRuntime? {
        val st = _uiState.value
        val key = st.aiApiKeys.firstOrNull { it.id == model.apiKeyId } ?: return null
        val provider = st.aiProviders.firstOrNull { it.id == key.providerId } ?: return null
        val effectiveBaseUrl = key.baseUrlOverride?.takeIf { it.isNotBlank() } ?: provider.baseUrl
        val effectiveProxyId = model.proxyProfileIdOverride
            ?: key.proxyProfileIdOverride
            ?: provider.defaultProxyProfileId
        val proxyUri = when (effectiveProxyId) {
            "direct" -> null
            "global" -> st.proxyProfiles.firstOrNull { it.id == st.globalProxyId }?.toUri()
            else -> st.proxyProfiles.firstOrNull { it.id == effectiveProxyId }?.toUri()
        }
        return ResolvedAiModelRuntime(
            model = model,
            apiKey = key,
            provider = provider,
            effectiveBaseUrl = effectiveBaseUrl,
            effectiveSecretKey = key.secretKey,
            effectiveProxyProfileId = effectiveProxyId,
            effectiveProxyUri = proxyUri,
        )
    }

    private fun resolvedToDtoJson(rt: ResolvedAiModelRuntime): String {
        val m = rt.model
        return """
            {
              "id": ${RustBridge.json.encodeToString(m.id)},
              "name": ${RustBridge.json.encodeToString(m.displayName)},
              "role": ${RustBridge.json.encodeToString(m.role.wire)},
              "baseUrl": ${RustBridge.json.encodeToString(rt.effectiveBaseUrl)},
              "apiKey": ${RustBridge.json.encodeToString(rt.effectiveSecretKey)},
              "modelName": ${RustBridge.json.encodeToString(m.modelId)},
              "supportsVision": ${m.supportsVision},
              "proxyUri": ${RustBridge.json.encodeToString(rt.effectiveProxyUri)},
              "priority": ${m.priority},
              "preferredSubProvider": ${RustBridge.json.encodeToString(m.preferredSubProvider)},
              "providerName": ${RustBridge.json.encodeToString(rt.provider.name)},
              "reasoningEffort": ${RustBridge.json.encodeToString(m.reasoningEffort)}
            }
        """.trimIndent()
    }

    private fun resolveFeatureModels(
        feature: AiRoutingFeature,
        explicitOverrideModelId: String? = null,
    ): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> {
        val st = _uiState.value
        val resolution = resolveFeatureModelConfigs(
            feature = feature,
            models = st.aiModels,
            routing = st.aiFeatureRouting,
            explicitOverrideModelId = explicitOverrideModelId,
            enableFallbackModel = st.concurrencySettings.enableFallbackModel,
            canResolve = { resolveModelRuntime(it) != null },
        )
        return resolution.primary?.let(::resolveModelRuntime) to resolution.fallback?.let(::resolveModelRuntime)
    }

    fun updateLogVisibility(update: AiLogVisibilityConfig.() -> AiLogVisibilityConfig) {
        _uiState.update { it.copy(logVisibility = it.logVisibility.update()) }
        persistActiveProfile()
    }

    fun clearAiLogs() {
        _uiState.update { it.copy(aiLogs = emptyList()) }
        persistActiveProfile()
    }

    // 3-Mode AI Translator + Point-Translate Image / Text + ASR Transcript
    fun abortTranslation() {
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        val pending = synchronized(discoveredTranslationTasks) {
            discoveredTranslationJob = null
            discoveredTranslationTasks.toList().also { discoveredTranslationTasks.clear() }
        }
        pending.forEach(Job::cancel)
        val tab = _uiState.value.activeTab
        if (tab.translationMode != TranslationMode.OFF) {
            geckoEngine.sendTabCommand("watchTextTranslation", tab.id) { put("enabled", false) }
            geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tab.id) { put("enabled", false) }
        }
        _uiState.update {
            val stopped = it.isTranslating || it.translationStage == TranslationStage.WAITING || pending.isNotEmpty()
            it.copy(isTranslating = false, translationError = null,
                translationStage = if (stopped) TranslationStage.CANCELLED else it.translationStage)
        }
    }

    fun updateTranslationSettings(settings: TranslationSettings) {
        abortTranslation()
        _uiState.update { it.copy(translationSettings = settings) }
        persistActiveProfile()
    }

    internal suspend fun testTranslationApi(settings: TranslationSettings) = withContext(Dispatchers.IO) {
        val model = checkNotNull(resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first) {
            "Добавьте LLM в разделе «Модели ИИ»"
        }
        val tab = _uiState.value.activeTab
        val scope = pageTranslationCache.pageKey(tab.profileId, "translation-test", "translation-test", "ru",
            tab.id.takeIf { tab.incognito })
        translationEngine.translate(
            listOf(TranslationBlock("test", "Good morning!", "en")), "ru", TranslationEngineKind.LLM,
            settings.copy(sourceLanguage = "en"), scope, resolvedToDtoJson(model), useCache = false,
        ).blocks.single().translatedText
    }

    private suspend fun <T> translationResult(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Result.failure(failure)
    }

    internal suspend fun translatePhoto(bitmap: Bitmap): Result<Bitmap> = translateRaster(bitmap, allowNoText = false)

    internal suspend fun translateComicPage(bitmap: Bitmap): Result<Bitmap> = translateRaster(bitmap, allowNoText = true)

    private suspend fun translateRaster(bitmap: Bitmap, allowNoText: Boolean): Result<Bitmap> = withContext(Dispatchers.IO) {
        translationResult {
            val state = _uiState.value
            val settings = state.translationSettings
            val tab = state.activeTab
            val language = tab.targetLanguage
            val engine = settings.engine(true).let {
                if (it == TranslationEngineKind.LEGACY) TranslationEngineKind.LLM else it
            }
            translateRasterWithEngine(bitmap, tab, language, engine, settings, allowNoText)
        }
    }

    private suspend fun translateRasterWithEngine(
        bitmap: Bitmap,
        tab: BrowserTabState,
        language: String,
        engine: TranslationEngineKind,
        settings: TranslationSettings,
        allowNoText: Boolean,
        useCache: Boolean = true,
    ): Bitmap {
        val regions = recognizeTranslationBitmap(bitmap, "photo", tab, settings)
        if (regions.isEmpty() && allowNoText) return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        check(regions.isNotEmpty()) { "На изображении не найден текст для перевода" }
        val scope = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito })
        val model = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
        val result = translationEngine.translate(
            regions.map { it.block }, language, engine, settings, scope, model?.let(::resolvedToDtoJson),
            useCache = useCache,
            onLogs = { saveTranslationLogs(tab, it) },
        )
        currentCoroutineContext().ensureActive()
        check(_uiState.value.activeProfileId == tab.profileId) { "Профиль изменился" }
        return app.mbrowser.engine.translation.composeTranslationImage(
            bitmap, regions, result.blocks.associate { it.id to it.translatedText },
            settings.retouch, translationModels.installedPath("lama"),
        )
    }

    internal suspend fun translatePackagedDocument(source: LocalDocumentSource): Result<File> =
        withContext(Dispatchers.IO) {
            translationResult {
                val tab = _uiState.value.activeTab
                val context = getApplication<Application>()
                val directory = File(context.cacheDir, "translation-documents").apply { mkdirs() }
                val destination = File.createTempFile("translated-", ".${source.extension}", directory)
                var finished = false
                try {
                    val settings = _uiState.value.translationSettings
                    app.mbrowser.engine.translation.translatePackagedDocument(
                        context, source, destination,
                        translateImage = { extension, bytes ->
                            translateDocumentImage(tab, settings, extension, bytes)
                        },
                    ) {
                        translateDocumentBlocks(tab, it)
                    }
                    ensureActive()
                    finished = true
                    destination
                } finally {
                    if (!finished) destination.delete()
                }
            }
        }

    private suspend fun translateDocumentImage(
        tab: BrowserTabState,
        settings: TranslationSettings,
        extension: String,
        bytes: ByteArray,
    ): ByteArray? {
        val engine = settings.engine(true)
        if (engine == TranslationEngineKind.LEGACY) return null
        val original = app.mbrowser.engine.translation.decodeOcrBitmap(bytes, 2000) ?: return null
        val translated = try {
            translateRasterWithEngine(original, tab, tab.targetLanguage, engine, settings, allowNoText = true)
        } finally {
            original.recycle()
        }
        try {
            val format = when (extension) {
                "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
                "webp" -> Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.PNG
            }
            return java.io.ByteArrayOutputStream().use { stream ->
                check(translated.compress(format, 94, stream)) { "Не удалось сохранить иллюстрацию" }
                stream.toByteArray()
            }
        } finally {
            translated.recycle()
        }
    }

    internal suspend fun translatePdfPage(bitmap: Bitmap, layer: PdfPageTextLayer): Result<Bitmap> =
        withContext(Dispatchers.IO) {
            translationResult {
                val state = _uiState.value
                val translated = translatePdfRegions(state.activeTab, bitmap, layer, state.translationSettings)
                app.mbrowser.engine.translation.composeTranslationImage(
                    bitmap, translated.all, translated.texts, state.translationSettings.retouch,
                    translationModels.installedPath("lama"),
                )
            }
        }

    private suspend fun translatePdfRegions(
        tab: BrowserTabState,
        bitmap: Bitmap?,
        layer: PdfPageTextLayer,
        settings: TranslationSettings,
        documentId: String = tab.id,
    ): PdfPageTranslation {
        check(_uiState.value.activeProfileId == tab.profileId) { "Профиль изменился" }
        val native = layer.nativeTranslationRegions(documentId)
        val imageEngine = settings.engine(true)
        val raster = if (bitmap != null && (native.isEmpty() || layer.hasRaster)) {
            val candidates = layer.rasterAreas.ifEmpty { listOf(NormalizedRect(0f, 0f, 1f, 1f)) }
            val recognized = mutableListOf<app.mbrowser.engine.translation.ImageTextRegion>()
            for ((index, area) in candidates.withIndex()) {
                currentCoroutineContext().ensureActive()
                val sampled = imagePixelBounds(bitmap, area)
                if (sampled.width() < 22 || sampled.height() < 22) continue
                val tile = Bitmap.createBitmap(bitmap, sampled.left, sampled.top, sampled.width(), sampled.height())
                try {
                    val crop = NormalizedRect(sampled.left.toFloat() / bitmap.width, sampled.top.toFloat() / bitmap.height,
                        sampled.right.toFloat() / bitmap.width, sampled.bottom.toFloat() / bitmap.height)
                    for (region in recognizeTranslationBitmap(tile, "pdf-raster-$index", tab, settings)) {
                        val mapped = region.inPage(crop).atSource(documentId, layer.pageIndex.toString(), "image-$index")
                        if (native.any { intersectionFraction(it.bounds, mapped.bounds) > .65f }) continue
                        if (recognized.none { it.block.text == mapped.block.text && intersectionFraction(it.bounds, mapped.bounds) > .65f }) {
                            recognized += mapped
                        }
                    }
                } finally {
                    if (tile !== bitmap) tile.recycle()
                }
            }
            recognized.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        } else emptyList()
        val nativeTranslations = translateDocumentBlocks(tab, native.map { it.block }, settings)
        val imageTranslations = if (raster.isNotEmpty()) {
            val model = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
            val key = pageTranslationCache.imageScope(tab.profileId, tab.targetLanguage, tab.id.takeIf { tab.incognito })
            val engine = if (imageEngine == TranslationEngineKind.LEGACY) TranslationEngineKind.LLM else imageEngine
            translationEngine.translate(raster.map { it.block }, tab.targetLanguage, engine, settings, key,
                model?.let(::resolvedToDtoJson), onLogs = { saveTranslationLogs(tab, it) }).blocks
        } else emptyList()
        return PdfPageTranslation(native, raster, (nativeTranslations + imageTranslations).associate { it.id to it.translatedText })
    }

    internal suspend fun exportTranslatedPdf(
        source: LocalDocumentSource,
        password: String?,
        raster: Boolean,
        destination: Uri,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        translationResult {
            val state = _uiState.value
            val tab = state.activeTab
            val context = getApplication<Application>()
            val temp = File.createTempFile("translated-pdf-", ".pdf", context.cacheDir)
            try {
                app.mbrowser.engine.translation.exportTranslatedPdf(
                    context, source, password, temp, raster,
                    retouch = state.translationSettings.retouch,
                    lama = translationModels.installedPath("lama"),
                    translate = { bitmap, layer ->
                        translatePdfRegions(tab, bitmap, layer, state.translationSettings,
                            source.path ?: source.uri?.toString() ?: source.name)
                    },
                )
                ensureActive()
                check(_uiState.value.activeProfileId == tab.profileId) { "Профиль изменился" }
                checkNotNull(context.contentResolver.openOutputStream(destination)).use { output ->
                    temp.inputStream().use { input -> input.copyTo(output) }
                }
                Unit
            } finally {
                temp.delete()
            }
        }
    }

    private suspend fun translateDocumentBlocks(
        tab: BrowserTabState,
        blocks: List<TranslationBlock>,
        settings: TranslationSettings = _uiState.value.translationSettings,
    ): List<app.mbrowser.rust.TranslatedBlockResultDto> {
        val state = _uiState.value
        check(state.activeProfileId == tab.profileId) { "Профиль изменился" }
        val engine = settings.engine(false).let {
            if (it == TranslationEngineKind.LEGACY) TranslationEngineKind.LLM else it
        }
        val scope = pageTranslationCache.pageKey(
            tab.profileId, "translation-document", "translation-document", tab.targetLanguage,
            tab.id.takeIf { tab.incognito },
        )
        val model = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
        return translationEngine.translate(
            blocks, tab.targetLanguage, engine, settings, scope, model?.let(::resolvedToDtoJson),
            onLogs = { saveTranslationLogs(tab, it) },
        ).blocks
    }

    fun toggleActiveTabTranslationOriginal() {
        val tab = _uiState.value.activeTab
        val showOriginal = !tab.translationShowingOriginal
        if (showOriginal && _uiState.value.isTranslating) abortTranslation()
        viewModelScope.launch {
            val result = geckoEngine.requestTabCommand(
                if (showOriginal) "restoreOriginalText" else "showTranslatedText", tab.id
            )
            if (_uiState.value.activeTabId != tab.id || _uiState.value.activeTab.url != tab.url) return@launch
            if (result?.optBoolean("ok") == true) {
                if (_uiState.value.translationSettings.engine(false) != TranslationEngineKind.LEGACY) {
                    geckoEngine.sendTabCommand("watchTextTranslation", tab.id) { put("enabled", !showOriginal) }
                }
                if (tab.translationMode == TranslationMode.MODE_B_TEXT_AND_BLOCKS ||
                    tab.translationMode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN
                ) {
                    geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tab.id) {
                        put("enabled", !showOriginal)
                        put("visibleOnly", _uiState.value.translationSettings.engine(true) != TranslationEngineKind.LEGACY)
                    }
                }
                _uiState.update { st ->
                    st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(translationShowingOriginal = showOriginal) else it })
                }
            } else {
                _uiState.update { it.copy(statusBanner = "Перевод недоступен для текущей версии страницы") }
            }
        }
    }

    fun runPageTranslation(mode: TranslationMode, targetLanguage: String) {
        val tab = _uiState.value.activeTab
        if (mode == TranslationMode.OFF) {
            abortTranslation()
            geckoEngine.sendTabCommand("restoreOriginalText", tabId = tab.id)
            _uiState.update { st ->
                st.copy(
                    translationError = null,
                    tabs = st.tabs.map {
                        if (it.id == tab.id) it.copy(translationMode = TranslationMode.OFF, translationShowingOriginal = false) else it
                    }
                )
            }
            return
        }

        val language = targetLanguage.trim().lowercase(Locale.ROOT)
        val (llm, fallbackLlm) = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
        val (overlayLlm, fallbackOverlayLlm) = resolveFeatureModels(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION)
        val (decision, _) = resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        val (imgGen, fallbackImg) = resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION)
        val state = _uiState.value
        val cfg = state.concurrencySettings
        val offlineSource = tab.offlineSourceUrl ?: state.readingList.firstOrNull { it.id == tab.offlineEntryId }?.url
        val translationSettings = state.translationSettings
        val textEngine = translationSettings.engine(false)
        val imageEngine = translationSettings.engine(true)

        abortTranslation()
        _uiState.update { st ->
            st.copy(
                isTranslating = true,
                translationStage = TranslationStage.QUEUED,
                translationError = null,
                tabs = st.tabs.map {
                    if (it.id == tab.id) it.copy(
                        translationMode = mode,
                        targetLanguage = language,
                        translationShowingOriginal = false,
                        translationUsesGoogle = textEngine == TranslationEngineKind.ML_KIT ||
                            (mode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine == TranslationEngineKind.ML_KIT),
                    ) else it
                },
            )
        }

        activeTranslationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                setPageTranslationStage(tab, TranslationStage.EXTRACTING)
                val extracted = geckoEngine.requestTabCommand("extractTextBlocks", tab.id) {
                    put("includeImages", mode != TranslationMode.MODE_A_TEXT_CHUNKS)
                    put("visibleImagesOnly", imageEngine != TranslationEngineKind.LEGACY)
                    put("includeFrames", textEngine != TranslationEngineKind.LEGACY)
                    put("visibleTextOnly", textEngine != TranslationEngineKind.LEGACY)
                }
                val documentId = extracted?.optString("documentId").orEmpty()
                val documentUrl = extracted?.optString("url").orEmpty()
                if (documentId.isBlank() || documentUrl.isBlank()) {
                    finishPageTranslation(tab, error = "Вкладка ещё загружается или не поддерживает перевод. Повторите попытку.")
                    return@launch
                }

                val blocksJson = extracted?.optJSONArray("blocks")
                val blockLanguages = mutableMapOf<String, String>()
                val pageBlocks = buildList {
                    for (i in 0 until (blocksJson?.length() ?: 0)) {
                        val obj = blocksJson?.optJSONObject(i) ?: continue
                        val id = obj.optString("id")
                        val text = obj.optString("text").trim()
                        if (id.isNotBlank() && text.isNotEmpty()) {
                            add(TextBlockInputDto(id, text))
                            obj.optString("language").takeIf(String::isNotBlank)?.let { blockLanguages[id] = it }
                        }
                    }
                }
                val images = extracted?.optJSONArray("images")
                if (pageBlocks.isEmpty() && (images?.length() ?: 0) == 0) {
                    val watchText = textEngine != TranslationEngineKind.LEGACY
                    val watchImages = mode != TranslationMode.MODE_A_TEXT_CHUNKS
                    if (watchText || watchImages) {
                        finishPageTranslation(tab, banner = "Перевод включён · ждём содержимое страницы", stage = TranslationStage.WAITING)
                        if (watchText) geckoEngine.sendTabCommand("watchTextTranslation", tab.id) {
                            put("enabled", true)
                            put("initial", JSONArray())
                        }
                        if (watchImages) enablePageImageWatch(tab.id, images, imageEngine != TranslationEngineKind.LEGACY)
                    } else {
                        finishPageTranslation(tab, error = "На странице не найдено содержимое для перевода.")
                    }
                    return@launch
                }

                val sourceUrl = if (tab.isOffline) offlineSource ?: tab.url else documentUrl
                val host = Uri.parse(sourceUrl).host.orEmpty().lowercase(Locale.ROOT).ifBlank { "offline" }
                val page = pageTranslationCache.pageKey(
                    tab.profileId, host, sourceUrl, language, tab.id.takeIf { tab.incognito },
                )
                if (textEngine != TranslationEngineKind.LEGACY) {
                    val documentLanguage = extracted?.optString("language").orEmpty().ifBlank { "und" }
                    setPageTranslationStage(tab, TranslationStage.TRANSLATING)
                    val result = translationEngine.translate(
                        blocks = pageBlocks.map {
                            TranslationBlock(it.id, it.text, blockLanguages[it.id] ?: documentLanguage, source =
                                TranslationSourceRef(documentId, documentId, TranslationSourceKind.DOM, it.id))
                        },
                        target = language,
                        kind = textEngine,
                        settings = translationSettings,
                        scope = page,
                        modelJson = llm?.let(::resolvedToDtoJson),
                        onBatch = { batch ->
                            setPageTranslationStage(tab, TranslationStage.COMPOSING)
                            applyWebTranslation(tab.id, documentId, documentUrl, pageBlocks.associate { it.id to it.text }, batch)
                            setPageTranslationStage(tab, TranslationStage.TRANSLATING)
                        },
                        onLogs = { saveTranslationLogs(tab, it) },
                    )
                    geckoEngine.sendTabCommand("watchTextTranslation", tab.id) {
                        put("enabled", true)
                        put("initial", blocksJson ?: JSONArray())
                    }
                    val imageResult = if (mode != TranslationMode.MODE_A_TEXT_CHUNKS && images != null) {
                        translatePageImages(
                            tab, documentId, documentUrl, mode, language, images, cfg,
                            if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) overlayLlm else imgGen,
                            if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) fallbackOverlayLlm else fallbackImg,
                            decision,
                        )
                    } else PageImageTranslation()
                    ensureActive()
                    if (mode != TranslationMode.MODE_A_TEXT_CHUNKS) {
                        enablePageImageWatch(tab.id, images, imageEngine != TranslationEngineKind.LEGACY)
                    }
                    val banner = if (result.cacheHits > 0 && result.logs.isEmpty() && imageResult.logs.isEmpty()) {
                        "Перевод из кэша"
                    } else "Перевод готов"
                    finishPageTranslation(tab, imageResult.error, banner, imageResult.logs)
                    refreshCacheStats()
                    return@launch
                }
                val lookupStart = SystemClock.elapsedRealtime()
                val plan = pageTranslationCache.lookupText(page, pageBlocks)
                val missing = plan.missing
                val lookupMs = SystemClock.elapsedRealtime() - lookupStart
                var textError: String? = null
                val textResult = when {
                    missing.isEmpty() -> TextTranslationBatchResponseDto()
                    llm == null -> {
                        textError = "Добавьте провайдера, API-ключ и LLM в разделе «Модели ИИ», чтобы перевести новые фрагменты."
                        TextTranslationBatchResponseDto()
                    }
                    else -> RustBridge.translateChunks(
                        """
                        {
                          "blocks": ${RustBridge.json.encodeToString(missing)},
                          "targetLanguage": ${RustBridge.json.encodeToString(language)},
                          "primaryModel": ${resolvedToDtoJson(llm)},
                          "fallbackModel": ${if (cfg.enableFallbackModel && fallbackLlm != null) resolvedToDtoJson(fallbackLlm) else "null"},
                          "decisionModel": ${decision?.let(::resolvedToDtoJson) ?: "null"},
                          "useDecisionGate": ${cfg.enableDecisionModelOptimization && plan.cached.isEmpty()},
                          "minChars": ${cfg.textChunkMinChars},
                          "maxChars": ${cfg.textChunkMaxChars},
                          "maxParallel": ${cfg.maxParallelAiRequests},
                          "maxRetries": ${cfg.maxRetries}
                        }
                        """.trimIndent()
                    )
                }
                ensureActive()
                val needsNoTranslation = plan.cachedNoOp || textResult.skippedByDecision
                if (needsNoTranslation) {
                    geckoEngine.requestTabCommand("restoreOriginalText", tab.id) {
                        put("documentId", documentId)
                        put("documentUrl", documentUrl)
                    }
                    if (textResult.skippedByDecision) pageTranslationCache.storeText(page, plan, emptyList(), needsNoTranslation = true)
                }
                val originalById = pageBlocks.associate { it.id to it.text }
                val fresh = if (textResult.skippedByDecision) emptyList() else textResult.blocks.filter {
                    it.id in originalById && it.translatedText.isNotBlank()
                }.distinctBy { it.id }
                val translated = plan.cached + fresh
                if (translated.isNotEmpty()) {
                    val items = JSONArray()
                    for (block in translated) {
                        items.put(JSONObject()
                            .put("id", block.id)
                            .put("sourceText", originalById.getValue(block.id))
                            .put("translatedText", block.translatedText))
                    }
                    geckoEngine.requestTabCommand("applyTextTranslations", tab.id, timeoutMs = 4500L) {
                        put("documentId", documentId)
                        put("documentUrl", documentUrl)
                        put("items", items)
                    }
                    if (fresh.isNotEmpty()) pageTranslationCache.storeText(page, plan, fresh)
                }
                if (!textResult.skippedByDecision && fresh.size < missing.size) {
                    textError = textError ?: textResult.logs.firstOrNull {
                        it.feature == "translate_text" && it.errorMessage != null
                    }?.errorMessage
                }

                // Always translate images in Mode B/C even if a dynamic text node mutated during text translation
                val imageResult = if (mode != TranslationMode.MODE_A_TEXT_CHUNKS && images != null && images.length() > 0) {
                    translatePageImages(
                        tab, documentId, documentUrl, mode, language, images, cfg,
                        if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) overlayLlm else imgGen,
                        if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) fallbackOverlayLlm else fallbackImg,
                        decision,
                    )
                } else PageImageTranslation()
                ensureActive()
                if (mode != TranslationMode.MODE_A_TEXT_CHUNKS) {
                    enablePageImageWatch(tab.id, images, imageEngine != TranslationEngineKind.LEGACY)
                }
                val error = imageResult.error ?: if (imageResult.requested) null else textError
                val logs = buildList {
                    if (plan.cached.isNotEmpty() || plan.cachedNoOp || imageResult.cachedCount > 0) {
                        add(AiRequestTelemetryDto(
                            id = "translation-cache-${UUID.randomUUID()}",
                            timestampMs = System.currentTimeMillis(),
                            feature = "translate_text",
                            provider = "Кэш MBrowser",
                            modelName = "",
                            role = AiModelRole.LLM.wire,
                            status = "cached",
                            proxyUsed = "local_cache",
                            responsePreview = "Текстовых фрагментов: ${plan.cached.size}, изображений: ${imageResult.cachedCount}",
                            totalDurationMs = lookupMs,
                        ))
                    }
                    addAll(imageResult.logs)
                    addAll(textResult.logs)
                }
                val fullHit = error == null && missing.isEmpty() && !imageResult.requested &&
                    (plan.cached.isNotEmpty() || imageResult.cachedCount > 0)
                val banner = when {
                    plan.cachedNoOp && (images?.length() ?: 0) == 0 -> "Страница уже на выбранном языке · из кэша"
                    fullHit -> "Перевод из кэша"
                    textResult.skippedByDecision && (images?.length() ?: 0) == 0 -> "Страница уже на выбранном языке"
                    plan.cached.isNotEmpty() -> "Перевод готов · из кэша ${plan.cached.size} фрагм."
                    else -> "Перевод готов"
                }
                finishPageTranslation(tab, error, banner, logs)
                if (fresh.isNotEmpty() || textResult.skippedByDecision || imageResult.requested) refreshCacheStats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val detail = if (textEngine != TranslationEngineKind.LEGACY || imageEngine != TranslationEngineKind.LEGACY) {
                    e.message
                } else null
                finishPageTranslation(tab, error = detail ?: "Не удалось обработать перевод. Повторите попытку.")
            }
        }
    }

    private fun enablePageImageWatch(tabId: String, images: JSONArray?, visibleOnly: Boolean) {
        geckoEngine.sendTabCommand("setActiveImageTranslationWatch", tabId) {
            put("enabled", true)
            put("visibleOnly", visibleOnly)
            if (visibleOnly) {
                val initial = JSONArray()
                for (i in 0 until minOf(images?.length() ?: 0, 150)) {
                    val item = images?.optJSONObject(i) ?: continue
                    initial.put(JSONObject().put("id", item.optString("id")).put("src", item.optString("src")))
                }
                put("initialImages", initial)
            }
        }
    }

    private fun saveTranslationLogs(tab: BrowserTabState, logs: List<AiRequestTelemetryDto>) {
        if (logs.isEmpty()) return
        _uiState.update { current ->
            if (current.activeProfileId != tab.profileId) current else
                current.copy(aiLogs = (logs.withoutPrivatePayload(tab.incognito) + current.aiLogs).take(250))
        }
        if (_uiState.value.activeProfileId == tab.profileId) persistActiveProfile()
    }

    private suspend fun applyWebTranslation(
        tabId: String,
        documentId: String,
        documentUrl: String,
        source: Map<String, String>,
        batch: List<app.mbrowser.rust.TranslatedBlockResultDto>,
    ) {
        currentCoroutineContext().ensureActive()
        val items = JSONArray(batch.map {
            JSONObject().put("id", it.id).put("sourceText", source.getValue(it.id)).put("translatedText", it.translatedText)
        })
        geckoEngine.requestTabCommand("applyTextTranslations", tabId, timeoutMs = 4500L) {
            put("documentId", documentId)
            put("documentUrl", documentUrl)
            put("items", items)
        }
    }

    private fun handleDiscoveredTranslationText(tabId: String, documentId: String, documentUrl: String, items: List<JSONObject>): Job? {
        val state = _uiState.value
        val tab = state.activeTab
        val settings = state.translationSettings
        val kind = settings.engine(false)
        if (tab.id != tabId || tab.translationShowingOriginal || tab.translationMode == TranslationMode.OFF ||
            kind == TranslationEngineKind.LEGACY
        ) return null
        val blocks = items.mapNotNull {
            val id = it.optString("id")
            val text = it.optString("text")
            if (id.isBlank() || text.isBlank()) null else TranslationBlock(id, text, it.optString("language").ifBlank { "und" },
                source = TranslationSourceRef(documentId, documentId, TranslationSourceKind.DOM, id))
        }
        val pageUrl = tab.offlineSourceUrl ?: documentUrl
        val page = pageTranslationCache.pageKey(
            tab.profileId, Uri.parse(pageUrl).host.orEmpty().ifBlank { "offline" }, pageUrl,
            tab.targetLanguage, tab.id.takeIf { tab.incognito },
        )
        val model = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
        return queueDiscoveredTranslation(tab) {
            translationEngine.translate(
                blocks, tab.targetLanguage, kind, settings, page, model?.let(::resolvedToDtoJson),
                onBatch = { batch ->
                    applyWebTranslation(tab.id, documentId, documentUrl, blocks.associate { it.id to it.text }, batch)
                },
                onLogs = { saveTranslationLogs(tab, it) },
            )
        }
    }

    private fun finishPageTranslation(
        tab: BrowserTabState,
        error: String? = null,
        banner: String? = null,
        logs: List<AiRequestTelemetryDto> = emptyList(),
        stage: TranslationStage = TranslationStage.READY,
    ) {
        _uiState.update { st ->
            if (st.activeProfileId != tab.profileId || st.activeTabId != tab.id) return@update st
            st.copy(
                isTranslating = false,
                translationStage = if (error == null) stage else TranslationStage.FAILED,
                translationError = error,
                translationResultVersion = if (error == null) st.translationResultVersion + 1 else st.translationResultVersion,
                aiLogs = (logs.withoutPrivatePayload(tab.incognito) + st.aiLogs).take(250),
                statusBanner = error?.let { "Ошибка перевода: $it" } ?: banner,
            )
        }
        if (logs.isNotEmpty() && _uiState.value.activeProfileId == tab.profileId) persistActiveProfile()
    }

    private suspend fun setPageTranslationStage(tab: BrowserTabState, stage: TranslationStage) {
        currentCoroutineContext().ensureActive()
        _uiState.update { state ->
            if (state.isTranslating && state.activeTabId == tab.id && state.activeProfileId == tab.profileId) {
                state.copy(translationStage = stage)
            } else state
        }
    }

    private data class PageImageInput(
        val id: String,
        val key: String,
        val alt: String,
        val bytes: ByteArray,
        val mimeType: String,
    ) {
        fun payload(host: String): JSONObject = JSONObject()
            .put("id", id)
            .put("host", host)
            .put("mimeType", mimeType)
            .put("dataBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("alt", alt)
    }

    private data class PageImageTranslation(
        val logs: List<AiRequestTelemetryDto> = emptyList(),
        val cachedCount: Int = 0,
        val requested: Boolean = false,
        val error: String? = null,
    )

    private fun imageBatchPayload(
        images: List<PageImageInput>,
        host: String,
        language: String,
        fallback: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
    ): JSONObject = JSONObject()
        .put("images", JSONArray(images.map { it.payload(host) }))
        .put("targetLanguage", language)
        .put("fallbackModel", if (cfg.enableFallbackModel && fallback != null) JSONObject(resolvedToDtoJson(fallback)) else JSONObject.NULL)
        .put("maxImageDim", cfg.maxImageDimensionPx)
        .put("webpQuality", cfg.webpQuality)
        .put("maxParallel", cfg.maxParallelAiRequests)
        .put("maxRetries", cfg.maxRetries)
        .put("imageCompressionEnabled", cfg.imageCompressionEnabled)
        .put("imageCompressionFormat", cfg.imageCompressionFormat)

    private fun redrawPayload(
        images: List<PageImageInput>,
        host: String,
        language: String,
        model: ResolvedAiModelRuntime,
        fallback: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
    ): JSONObject = imageBatchPayload(images, host, language, fallback, cfg)
        .put("imageModel", JSONObject(resolvedToDtoJson(model)))

    private fun handleDiscoveredTranslationImages(
        tabId: String,
        documentId: String,
        documentUrl: String,
        images: List<JSONObject>,
    ): Job? {
        val st = _uiState.value
        val tab = st.tabs.firstOrNull { it.id == tabId } ?: return null
        if (tab.translationMode != TranslationMode.MODE_B_TEXT_AND_BLOCKS &&
            tab.translationMode != TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN
        ) return null
        if (tab.translationShowingOriginal || st.activeTabId != tabId) return null
        val cfg = st.concurrencySettings
        val (overlayLlm, fallbackOverlayLlm) = resolveFeatureModels(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION)
        val (imgGen, fallbackImg) = resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION)
        val (decision, _) = resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        val arr = JSONArray(images)
        return queueDiscoveredTranslation(tab) {
            val result = translatePageImages(
                tab = tab,
                documentId = documentId,
                documentUrl = documentUrl,
                mode = tab.translationMode,
                language = tab.targetLanguage.ifBlank { "ru" },
                images = arr,
                cfg = cfg,
                model = if (tab.translationMode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) overlayLlm else imgGen,
                fallback = if (tab.translationMode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) fallbackOverlayLlm else fallbackImg,
                decision = decision,
            )
            saveTranslationLogs(tab, result.logs)
        }
    }

    private fun acknowledgeTranslationDiscovery(tabId: String, documentId: String, documentUrl: String, reportId: String, job: Job?) {
        if (reportId.isBlank()) return
        fun sendAck() = geckoEngine.sendTabCommand("ackTranslationDiscovery", tabId) {
            put("documentId", documentId)
            put("documentUrl", documentUrl)
            put("reportId", reportId)
        }
        if (job == null) sendAck() else job.invokeOnCompletion { if (it !is CancellationException) sendAck() }
    }

    private fun queueDiscoveredTranslation(tab: BrowserTabState, action: suspend () -> Unit): Job {
        val job = synchronized(discoveredTranslationTasks) {
            val prior = discoveredTranslationJob
            viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                prior?.join()
                val current = _uiState.value
                if (current.activeTabId != tab.id || current.activeTab.translationShowingOriginal) return@launch
                translationResult(action).onFailure { failure ->
                    if (_uiState.value.activeTabId == tab.id) notifyStatus(failure.message ?: "Не удалось продолжить перевод")
                }
            }.also {
                discoveredTranslationJob = it
                discoveredTranslationTasks.add(it)
            }
        }
        job.invokeOnCompletion {
            synchronized(discoveredTranslationTasks) {
                discoveredTranslationTasks.remove(job)
                if (discoveredTranslationJob === job) discoveredTranslationJob = null
            }
        }
        job.start()
        return job
    }

    private suspend fun translatePageImagesWithOcr(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        language: String,
        images: JSONArray,
        cfg: ConcurrencyAndCacheSettings,
        settings: TranslationSettings,
        composeImages: Boolean,
    ): PageImageTranslation {
        val kind = settings.engine(true)
        val llm = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
        val lama = translationModels.installedPath("lama")
        val cache = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito })
        var recognized = 0
        var cached = 0
        val memory = ActivityManager.MemoryInfo().also {
            getApplication<Application>().getSystemService(ActivityManager::class.java)?.getMemoryInfo(it)
        }
        val heap = Runtime.getRuntime()
        val free = minOf(heap.maxMemory() - heap.totalMemory() + heap.freeMemory(), memory.availMem.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val pixelBudget = (free / 18L).coerceIn(2_000_000L, 12_000_000L)
        val sizes = LongArray(minOf(images.length(), 150)) { index ->
            val item = images.optJSONObject(index)
            val w = (item?.optLong("width", 1280L) ?: 1280L).coerceIn(1L, 40_000L)
            val h = (item?.optLong("height", 1024L) ?: 1024L).coerceIn(1L, 40_000L)
            (w * h).coerceIn(40_000L, pixelBudget)
        }
        val maxImages = if (memory.lowMemory || free < 56L * 1024 * 1024) 1 else if (free < 112L * 1024 * 1024) 2 else 4
        for (range in translationWindows(sizes, pixelBudget, maxImages)) {
            currentCoroutineContext().ensureActive()
            check(_uiState.value.activeProfileId == tab.profileId) { "Профиль изменился" }
            setPageTranslationStage(tab, TranslationStage.OCR)
            val captures = mutableMapOf<String, CapturedImage>()
            val replacements = mutableSetOf<String>()
            val regions = mutableListOf<app.mbrowser.engine.translation.ImageTextRegion>()
            for (index in range) {
                val item = images.optJSONObject(index) ?: continue
                val imageId = item.optString("id").takeIf(String::isNotBlank) ?: continue
                val imageUrl = item.optString("src").takeIf(String::isNotBlank) ?: continue
                val capture = captureImage(imageId, imageUrl, tab, documentId, documentUrl) ?: continue
                val bitmap = app.mbrowser.engine.translation.decodeOcrBitmap(capture.bytes, cfg.maxImageDimensionPx) ?: continue
                val found = try {
                    recognizeTranslationBitmap(bitmap, "web:$imageId", tab, settings)
                } finally {
                    bitmap.recycle()
                }
                captures[imageId] = capture
                if (item.optString("kind") in setOf("svg", "background")) replacements += imageId
                regions += found.map { it.atSource(documentId, documentId, imageId) }
            }
            if (regions.isEmpty()) continue
            setPageTranslationStage(tab, TranslationStage.ANALYZING)
            recognized += regions.size
            setPageTranslationStage(tab, TranslationStage.TRANSLATING)
            val reply = translationEngine.translate(
                blocks = regions.map { it.block },
                target = language,
                kind = kind,
                settings = settings,
                scope = cache,
                modelJson = llm?.let(::resolvedToDtoJson),
                onLogs = { saveTranslationLogs(tab, it) },
            )
            setPageTranslationStage(tab, TranslationStage.COMPOSING)
            cached += reply.cacheHits
            val translated = reply.blocks.associate { it.id to it.translatedText }
            val overlays = JSONArray()
            regions.groupBy { it.block.imageGroup }.forEach { (group, items) ->
                val imageId = group?.removePrefix("web:") ?: return@forEach
                val capture = captures[imageId] ?: return@forEach
                val blocks = items.mapNotNull { item -> translated[item.block.id]?.let(item::overlay) }
                if (blocks.isEmpty()) return@forEach
                if (composeImages || imageId in replacements) {
                    val identity = RustBridge.json.encodeToString(listOf(
                        "comic-layout-v1", settings.retouch.name, lama?.name.orEmpty(), settings.comicSoundEffects.name,
                        RustBridge.json.encodeToString(blocks),
                        RustBridge.json.encodeToString(items.map { CachedImageText(it.block.text, it.bounds, it.block.kind, it.speechBubble, it.angle) }),
                    ))
                    val key = pageTranslationCache.renderKey(capture.bytes, identity)
                    val dataUrl = pageTranslationCache.lookupRedraw(cache, key) ?: run {
                        decodeOriginalTranslationBitmap(capture.bytes)?.let { bitmap ->
                            val result = try {
                                app.mbrowser.engine.translation.composeTranslationImage(bitmap, items, translated, settings.retouch, lama)
                            } finally {
                                bitmap.recycle()
                            }
                            try { encodeWebTranslationBitmap(result) } finally { result.recycle() }
                        }?.also { encoded ->
                            currentCoroutineContext().ensureActive()
                            pageTranslationCache.storeRedraw(cache, key, encoded)
                        }
                    }
                    if (dataUrl != null) {
                        currentCoroutineContext().ensureActive()
                        val swapped = geckoEngine.requestTabCommand("swapImageSrc", tab.id, timeoutMs = 6000L) {
                            capture.message(this, showTranslated = true)
                            put("dataUrl", dataUrl)
                        }
                        if (swapped?.optBoolean("ok") == true) return@forEach
                    }
                }
                overlays.put(JSONObject()
                    .put("imageId", capture.imageId)
                    .put("imageUrl", capture.sourceUrl)
                    .put("imageVersion", capture.version)
                    .put("blocks", JSONArray(RustBridge.json.encodeToString(blocks))))
            }
            currentCoroutineContext().ensureActive()
            if (overlays.length() > 0) {
                geckoEngine.requestTabCommand("applyImageOverlays", tab.id, timeoutMs = 4500L) {
                    put("documentId", documentId)
                    put("documentUrl", documentUrl)
                    put("results", overlays)
                }
            }
        }
        return PageImageTranslation(cachedCount = cached, requested = recognized > 0 && cached == 0)
    }

    private suspend fun recognizeTranslationBitmap(
        bitmap: Bitmap,
        group: String,
        tab: BrowserTabState,
        settings: TranslationSettings,
    ): List<app.mbrowser.engine.translation.ImageTextRegion> {
        val ocr = _uiState.value.ocrSettings
        val pack = when (settings.sourceLanguage.substringBefore('-')) {
            "ko" -> "paddle-v5-ko"
            "ru" -> "paddle-v5-cyrillic"
            else -> "paddle-v6-rec"
        }
        val det = translationModels.installedPath("paddle-v6-det")
        val rec = translationModels.installedPath(pack)
        val comic = if (settings.comicDetector) checkNotNull(translationModels.installedPath("comic-detector")) {
            "Скачайте детектор текста и облачков"
        } else null
        val fingerprint = bitmapFingerprint(bitmap)
        val signature = RustBridge.json.encodeToString(
            listOf("comic-layout-v1", fingerprint, settings.ocr.name, settings.sourceLanguage, ocr.preferredEngine,
                ocr.languages.joinToString(), det?.name.orEmpty(), rec?.name.orEmpty(),
                translationModels.installedPath("manga-ocr")?.name.orEmpty(),
                comic?.name.orEmpty(),
                settings.comicDetector.toString(), settings.paddleVlEndpoint,
                ocrManager.store.paddleDetFile.lastModified().toString(),
                ocrManager.store.paddleRecFile.lastModified().toString()),
        )
        val cacheScope = pageTranslationCache.imageScope(tab.profileId, "ocr", tab.id.takeIf { tab.incognito })
        pageTranslationCache.lookupOcr(cacheScope, signature)?.let {
            return it.asImageRegions(group, settings.sourceLanguage).withSoundEffects(settings.comicSoundEffects)
                .map { region -> region.atSource(fingerprint, "image", group) }
        }
        val regions = app.mbrowser.engine.translation.recognizeImageRegions(bitmap, group, settings.sourceLanguage) { tile ->
            val engine = when (val preferred = OcrEngineKind.fromWire(ocr.preferredEngine)) {
                OcrEngineKind.TESSERACT_5, OcrEngineKind.PADDLE_OCR -> preferred
                else -> ocrManager.resolvedEngine(ocr)
            }
            val comicRegions = comic?.let { detectComicRegions(tile, it) }
            val lines = when (settings.ocr) {
                TranslationOcr.ML_KIT -> app.mbrowser.engine.translation.mlKitOcr(tile, settings.sourceLanguage)
                TranslationOcr.MANGA -> {
                    val directory = checkNotNull(translationModels.installedPath("manga-ocr")) {
                        "Скачайте Manga OCR в настройках перевода"
                    }
                    val boxes = if (comicRegions != null) {
                        comicRecognitionAreas(comicRegions)
                    } else {
                        ocrManager.paddle.detectTranslationRegions(tile, checkNotNull(det) { "Скачайте детектор PaddleOCR" })
                    }
                    app.mbrowser.engine.translation.mangaOcr(tile, boxes, directory)
                }
                TranslationOcr.PADDLE_VL -> {
                    check(!settings.offlineOnly && settings.engine(true) !in setOf(
                        TranslationEngineKind.LLM, TranslationEngineKind.LEGACY,
                    )) { "Для PaddleOCR-VL выберите локальный перевод и выключите режим «Только офлайн»" }
                    app.mbrowser.engine.translation.paddleVlOcr(tile, settings.paddleVlEndpoint, resolveOcrJavaProxy())
                }
                TranslationOcr.PADDLE, TranslationOcr.TESSERACT -> {
                    if (settings.ocr == TranslationOcr.PADDLE && det != null && rec != null) {
                        ocrManager.recognizeTranslationPaddle(tile, det, rec).getOrThrow().lines
                    } else {
                        check(settings.ocr != TranslationOcr.PADDLE || pack == "paddle-v6-rec") {
                            "Скачайте детектор PaddleOCR и пакет $pack в настройках перевода"
                        }
                        val selected = if (settings.ocr == TranslationOcr.TESSERACT) OcrEngineKind.TESSERACT_5
                            else OcrEngineKind.PADDLE_OCR
                        check(selected == OcrEngineKind.TESSERACT_5 || engine == OcrEngineKind.PADDLE_OCR || ocrManager.store.paddleStatus().ready) {
                            "Скачайте модели PaddleOCR в настройках перевода"
                        }
                        ocrManager.recognize(
                            cacheKey = "translation:${tab.profileId}:$group:${UUID.randomUUID()}",
                            bitmap = tile, settings = ocr,
                            forceEngine = selected,
                            cacheResult = false,
                        ).getOrThrow().lines
                    }
                }
            }
            if (comicRegions == null) lines else attachComicLayout(lines, comicRegions)
        }
        currentCoroutineContext().ensureActive()
        pageTranslationCache.storeOcr(cacheScope, signature, regions.map {
            CachedImageText(it.block.text, it.bounds, it.block.kind, it.speechBubble, it.angle)
        })
        return regions.withSoundEffects(settings.comicSoundEffects).map { it.atSource(fingerprint, "image", group) }
    }

    private suspend fun translatePageImages(
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        mode: TranslationMode,
        language: String,
        images: JSONArray,
        cfg: ConcurrencyAndCacheSettings,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
    ): PageImageTranslation {
        val settings = _uiState.value.translationSettings
        if (settings.engine(true) != TranslationEngineKind.LEGACY) {
            val compose = when (settings.composition) {
                TranslationComposition.OVERLAY -> false
                TranslationComposition.BITMAP -> true
                TranslationComposition.PAGE_MODE -> mode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN
            }
            return translatePageImagesWithOcr(tab, documentId, documentUrl, language, images, cfg, settings, compose)
        }
        val overlay = mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS
        val scope = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito })
        val captureSem = Semaphore(4)
        val maxImages = minOf(images.length(), 150)
        val capturedList = coroutineScope {
            (0 until maxImages).map { i ->
                async(Dispatchers.IO) {
                    val img = images.optJSONObject(i) ?: return@async null
                    val id = img.optString("id")
                    val src = img.optString("src")
                    val alt = img.optString("alt")
                    if (id.isBlank() || src.isBlank()) return@async null
                    val fetched = captureSem.withPermit {
                        captureImage(id, src, tab, documentId, documentUrl)
                    } ?: return@async null
                    val key = pageTranslationCache.imageKey(mode, fetched.bytes, alt, cfg.maxImageDimensionPx, cfg.webpQuality)
                    PageImageInput(id, key, alt, fetched.bytes, fetched.mimeType) to fetched
                }
            }.awaitAll().filterNotNull()
        }
        val prepared = capturedList.map { it.first }
        val sources = capturedList.associate { it.first.id to it.second }
        if (prepared.isEmpty()) return PageImageTranslation(error = "Браузер не получил изображения со страницы.")

        val overlayByKey = mutableMapOf<String, List<ImageOverlayBlockDto>>()
        val redrawByKey = mutableMapOf<String, String>()
        val missing = prepared.distinctBy { it.key }.filter { img ->
            if (overlay) {
                pageTranslationCache.lookupOverlay(scope, img.key)?.let { overlayByKey[img.key] = it } == null
            } else {
                pageTranslationCache.lookupRedraw(scope, img.key)?.let { redrawByKey[img.key] = it } == null
            }
        }
        val cachedCount = prepared.count { it.key in overlayByKey || it.key in redrawByKey }

        // Immediately apply any cached hits while fresh batches translate
        if (overlayByKey.isNotEmpty()) {
            val cachedItems = prepared.mapNotNull { img -> overlayByKey[img.key]?.let { ImageOverlayItemResultDto(img.id, it) } }
            geckoEngine.requestTabCommand("applyImageOverlays", tab.id, timeoutMs = 4000L) {
                put("documentId", documentId)
                put("documentUrl", documentUrl)
                put("results", JSONArray(RustBridge.json.encodeToString(cachedItems)))
            }
        }
        for (img in prepared) {
            val dataUrl = redrawByKey[img.key] ?: continue
            val source = sources[img.id] ?: continue
            geckoEngine.requestTabCommand("swapImageSrc", tab.id, timeoutMs = 6000L) {
                source.message(this, true)
                put("dataUrl", dataUrl)
            }
        }

        val allLogs = mutableListOf<AiRequestTelemetryDto>()
        var error: String? = null
        if (missing.isNotEmpty()) {
            val inputs = missing.mapNotNull { img ->
                val encoded = sources[img.id]?.modelInput(cfg.maxImageDimensionPx) ?: return@mapNotNull null
                img.copy(bytes = encoded.first, mimeType = encoded.second)
            }
            if (model == null) {
                error = if (overlay) "Добавьте LLM с поддержкой изображений в разделе «Модели ИИ»."
                else "Добавьте модель Image Generate в разделе «Модели ИИ»."
            } else if (inputs.isEmpty()) {
                error = "Формат исходных изображений не поддерживается для перевода."
            } else {
                val batchSize = cfg.maxParallelAiRequests.coerceIn(2, 8)
                val preparedByKey = prepared.groupBy { it.key }
                for (batch in inputs.chunked(batchSize)) {
                    currentCoroutineContext().ensureActive()
                    val byId = batch.associateBy { it.id }
                    if (overlay) {
                        val payload = imageBatchPayload(batch, scope.host, language, fallback, cfg)
                            .put("visionModel", JSONObject(resolvedToDtoJson(model)))
                            .put("decisionModel", decision?.let { JSONObject(resolvedToDtoJson(it)) } ?: JSONObject.NULL)
                            .put("useDecisionGate", false)
                        val result = RustBridge.translateImageBlocks(payload.toString())
                        currentCoroutineContext().ensureActive()
                        allLogs.addAll(result.logs)
                        val freshOverlays = mutableListOf<ImageOverlayItemResultDto>()
                        for (item in result.results) {
                            val img = byId[item.imageId] ?: continue
                            if (item.cacheable) {
                                pageTranslationCache.storeOverlay(scope, img.key, item.blocks)
                                overlayByKey[img.key] = item.blocks
                                preparedByKey[img.key].orEmpty().forEach { dup ->
                                    freshOverlays.add(ImageOverlayItemResultDto(dup.id, item.blocks))
                                }
                            }
                        }
                        if (freshOverlays.isNotEmpty()) {
                            geckoEngine.requestTabCommand("applyImageOverlays", tab.id, timeoutMs = 4500L) {
                                put("documentId", documentId)
                                put("documentUrl", documentUrl)
                                put("results", JSONArray(RustBridge.json.encodeToString(freshOverlays)))
                            }
                        }
                    } else {
                        val result = RustBridge.translateImageRedraw(
                            redrawPayload(batch, scope.host, language, model, fallback, cfg).toString()
                        )
                        currentCoroutineContext().ensureActive()
                        allLogs.addAll(result.logs)
                        for (item in result.results) {
                            val img = byId[item.imageId] ?: continue
                            if (item.dataUrl.startsWith("data:image/")) {
                                pageTranslationCache.storeRedraw(scope, img.key, item.dataUrl)
                                redrawByKey[img.key] = item.dataUrl
                                preparedByKey[img.key].orEmpty().forEach { dup ->
                                    val src = sources[dup.id] ?: return@forEach
                                    geckoEngine.requestTabCommand("swapImageSrc", tab.id, timeoutMs = 6000L) {
                                        src.message(this, true)
                                        put("dataUrl", item.dataUrl)
                                    }
                                }
                            }
                        }
                    }
                    if (error == null) {
                        error = resultFirstError(allLogs)
                    }
                }
            }
        }
        val anyTranslated = overlayByKey.isNotEmpty() || redrawByKey.isNotEmpty()
        return PageImageTranslation(
            logs = allLogs,
            cachedCount = cachedCount,
            requested = missing.isNotEmpty(),
            error = if (anyTranslated) null else error,
        )
    }

    private fun resultFirstError(logs: List<AiRequestTelemetryDto>): String? =
        logs.firstOrNull { it.feature == "translate_image" && it.errorMessage != null }?.errorMessage

    private data class CapturedImage(
        val bytes: ByteArray,
        val mimeType: String,
        val imageId: String,
        val sourceUrl: String,
        val documentId: String?,
        val documentUrl: String?,
        val version: Int?,
    ) {
        fun message(json: JSONObject, showTranslated: Boolean) {
            json.put("imageId", imageId).put("imageUrl", sourceUrl).put("showTranslated", showTranslated)
            documentId?.let { json.put("documentId", it) }
            documentUrl?.let { json.put("documentUrl", it) }
            version?.let { json.put("imageVersion", it) }
        }
    }

    private suspend fun captureImage(
        imageId: String,
        imageUrl: String,
        tab: BrowserTabState,
        documentId: String? = null,
        documentUrl: String? = null,
    ): CapturedImage? {
        val fromDom = geckoEngine.requestTabCommand("fetchImageBase64", tab.id, timeoutMs = 18_000L) {
            if (documentId != null) put("documentId", documentId)
            if (documentUrl != null) put("documentUrl", documentUrl)
            put("imageId", imageId)
            put("imageUrl", imageUrl)
        }
        if (fromDom?.optString("error") == "document_changed") return null
        val sourceUrl = fromDom?.optString("sourceUrl")?.takeIf(String::isNotBlank) ?: imageUrl
        val actualDocumentUrl = fromDom?.optString("documentUrl")?.takeIf(String::isNotBlank) ?: documentUrl
        val limit = 24 * 1024 * 1024
        val inline = fromDom?.optString("dataUrl").orEmpty().takeIf { it.startsWith("data:", true) }
        val result = inline?.let { fetchBytesWithProxy(it, maxBytes = limit) } ?: when {
            sourceUrl.startsWith("data:", true) -> fetchBytesWithProxy(sourceUrl, maxBytes = limit)
            else -> fetchBytesWithProxy(
                sourceUrl,
                incognito = tab.incognito,
                imageDocumentUrl = actualDocumentUrl ?: tab.offlineSourceUrl ?: tab.url,
                imageReferrerPolicy = fromDom?.optString("referrerPolicy").orEmpty(),
                maxBytes = limit,
            )
        }
        val bytes = result?.first?.takeIf(ByteArray::isNotEmpty) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val mime = bounds.outMimeType ?: return null
        return CapturedImage(
            bytes,
            mime,
            fromDom?.optString("imageId")?.takeIf(String::isNotBlank) ?: imageId,
            sourceUrl,
            fromDom?.optString("documentId")?.takeIf(String::isNotBlank) ?: documentId,
            actualDocumentUrl,
            fromDom?.takeUnless { it.isNull("imageVersion") }?.optInt("imageVersion", -1)?.takeIf { it >= 0 },
        )
    }

    private suspend fun fetchImageBytes(image: PointImageContextState, tab: BrowserTabState): Pair<ByteArray, String>? =
        captureImage(image.imageId, image.imageUrl, tab, image.documentId, image.documentUrl)?.let { it.bytes to it.mimeType }

    private fun CapturedImage.modelInput(maxDimension: Int): Pair<ByteArray, String>? {
        if (mimeType in setOf("image/png", "image/jpeg", "image/webp")) return bytes to mimeType
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val longSide = maxOf(w, h)
        val shortSide = minOf(w, h).coerceAtLeast(1)
        val aspect = longSide.toFloat() / shortSide.toFloat()
        var sampleSize = 1
        if (aspect > 2.2f) {
            val shortCap = maxDimension.coerceIn(768, 1600)
            while (shortSide / sampleSize / 2 >= shortCap && (w / sampleSize) * (h / sampleSize) > 12_000_000) {
                sampleSize *= 2
            }
            while ((w / sampleSize) * (h / sampleSize) > 16_000_000) {
                sampleSize *= 2
            }
        } else {
            while (longSide / sampleSize > maxDimension.coerceIn(256, 2048) * 2) {
                sampleSize *= 2
            }
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return try {
            val encoded = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded)) encoded.toByteArray() to "image/png" else null
        } finally {
            bitmap.recycle()
        }
    }

    fun setPointImageTargetLanguage(language: String) {
        val clean = language.trim().lowercase(Locale.ROOT)
        _uiState.update { st ->
            val ctx = st.pointImageContext ?: return@update st
            val changedTranslated = clean != ctx.translatedLanguage
            st.copy(
                pointImageContext = ctx.copy(
                    targetLanguage = clean,
                    showingTranslated = if (changedTranslated) false else ctx.showingTranslated,
                    hasCachedTranslation = if (changedTranslated) false else ctx.hasCachedTranslation,
                    errorMessage = if (changedTranslated) null else ctx.errorMessage,
                ),
                tabs = if (clean.isNotBlank()) {
                    st.tabs.map { if (it.id == st.activeTabId) it.copy(targetLanguage = clean) else it }
                } else st.tabs,
            )
        }
    }

    fun pointTranslateImage(forceRegenerate: Boolean = false, targetLanguage: String? = null) {
        val state = _uiState.value
        val ctx = state.pointImageContext?.takeUnless { it.isTranslating } ?: return
        val tab = state.activeTab
        val cfg = state.concurrencySettings
        val language = (targetLanguage ?: ctx.targetLanguage).trim().lowercase(Locale.ROOT)
            .ifBlank { tab.targetLanguage.trim().lowercase(Locale.ROOT).ifBlank { "ru" } }
        val (model, fallback) = resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION)
        _uiState.update {
            it.copy(pointImageContext = ctx.copy(targetLanguage = language, isTranslating = true, errorMessage = null))
        }
        viewModelScope.launch(Dispatchers.IO) {
            fun current() = _uiState.value.let { it.activeTabId == tab.id && it.pointImageContext?.contextId == ctx.contextId }
            fun complete(
                error: String? = null,
                dataUrl: String? = null,
                source: CapturedImage? = null,
                applied: Boolean = false,
                cached: Boolean = false,
                outputBytes: Long = 0,
                logs: List<AiRequestTelemetryDto> = emptyList(),
            ) {
                val originalPreview = source?.takeIf { it.bytes.size <= 2 * 1024 * 1024 }?.let {
                    "data:${it.mimeType};base64,${Base64.encodeToString(it.bytes, Base64.NO_WRAP)}"
                }
                _uiState.update { ui ->
                    if (ui.activeTabId != tab.id || ui.pointImageContext?.contextId != ctx.contextId) return@update ui
                    val image = ui.pointImageContext ?: return@update ui
                    ui.copy(
                        pointImageContext = image.copy(
                            imageId = source?.imageId ?: image.imageId,
                            imageUrl = source?.sourceUrl ?: image.imageUrl,
                            documentId = source?.documentId ?: image.documentId,
                            documentUrl = source?.documentUrl ?: image.documentUrl,
                            targetLanguage = language,
                            translatedLanguage = if (dataUrl != null) language else image.translatedLanguage,
                            isTranslating = false,
                            errorMessage = error,
                            showingTranslated = dataUrl != null || image.showingTranslated,
                            hasCachedTranslation = dataUrl != null || image.hasCachedTranslation,
                            cachedDataUrl = dataUrl ?: image.cachedDataUrl,
                            appliedToPage = if (dataUrl != null) applied else image.appliedToPage,
                            originalPreviewUrl = originalPreview ?: image.originalPreviewUrl,
                            originalBytes = source?.bytes?.size?.toLong() ?: image.originalBytes,
                            compressedBytes = if (dataUrl != null) outputBytes else image.compressedBytes,
                        ),
                        aiLogs = (logs.withoutPrivatePayload(tab.incognito) + ui.aiLogs).take(250),
                        statusBanner = when {
                            error != null -> "Ошибка перевода фото: $error"
                            cached -> "Перевод изображения из кэша"
                            applied -> "Изображение переведено"
                            else -> "Перевод готов в предпросмотре"
                        },
                    )
                }
                if (logs.isNotEmpty() && current()) persistActiveProfile()
            }

            try {
                val source = captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
                if (!current()) return@launch
                if (source == null) {
                    complete(error = "Браузер не получил исходное изображение со страницы.")
                    return@launch
                }
                val translationSettings = state.translationSettings
                val engine = translationSettings.engine(true)
                if (engine != TranslationEngineKind.LEGACY) {
                    val bitmap = checkNotNull(app.mbrowser.engine.translation.decodeOcrBitmap(
                        source.bytes, cfg.maxImageDimensionPx,
                    )) { "Формат исходного изображения не поддерживается" }
                    val rendered = try {
                        translateRasterWithEngine(
                            bitmap, tab, language, engine, translationSettings,
                            allowNoText = false, useCache = !forceRegenerate,
                        )
                    } finally {
                        bitmap.recycle()
                    }
                    val encoded = try {
                        java.io.ByteArrayOutputStream().use {
                            check(rendered.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Не удалось собрать изображение" }
                            it.toByteArray()
                        }
                    } finally {
                        rendered.recycle()
                    }
                    ensureActive()
                    if (!current()) return@launch
                    val dataUrl = "data:image/png;base64," + Base64.encodeToString(encoded, Base64.NO_WRAP)
                    val applied = geckoEngine.requestTabCommand("swapImageSrc", tab.id, timeoutMs = 6000L) {
                        source.message(this, true)
                        put("dataUrl", dataUrl)
                    }?.optBoolean("ok") == true
                    complete(dataUrl = dataUrl, source = source, applied = applied, outputBytes = encoded.size.toLong())
                    return@launch
                }
                val scope = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito })
                val key = pageTranslationCache.imageKey(
                    TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN, source.bytes, "", cfg.maxImageDimensionPx, cfg.webpQuality,
                )
                val lookupStarted = SystemClock.elapsedRealtime()
                val cachedUrl = if (forceRegenerate) null else pageTranslationCache.lookupRedraw(scope, key)
                var logs = emptyList<AiRequestTelemetryDto>()
                var outputBytes = 0L
                val dataUrl = if (cachedUrl != null) {
                    outputBytes = fetchBytesWithProxy(cachedUrl)?.first?.size?.toLong() ?: 0
                    logs = listOf(AiRequestTelemetryDto(
                        id = "image-cache-${UUID.randomUUID()}",
                        timestampMs = System.currentTimeMillis(),
                        feature = "translate_image",
                        provider = "Кэш MBrowser",
                        modelName = "",
                        role = AiModelRole.IMAGE_GENERATE.wire,
                        status = "cached",
                        proxyUsed = "local_cache",
                        responseImages = listOf(
                            app.mbrowser.rust.PromptImageRefDto(
                                label = "${ctx.imageId.ifBlank { "image" }} (из кэша)",
                                dataUrl = cachedUrl,
                                compressedKb = outputBytes.toDouble() / 1024.0,
                            )
                        ),
                        totalDurationMs = SystemClock.elapsedRealtime() - lookupStarted,
                    ))
                    cachedUrl
                } else {
                    if (model == null) {
                        complete(error = "Добавьте модель Image Generate в разделе «Модели ИИ».")
                        return@launch
                    }
                    val modelInput = source.modelInput(cfg.maxImageDimensionPx)
                    if (modelInput == null) {
                        complete(error = "Формат исходного изображения не поддерживается для перевода.")
                        return@launch
                    }
                    val image = PageImageInput(source.imageId.ifBlank { "selected" }, key, ctx.alt, modelInput.first, modelInput.second)
                    val response = RustBridge.translateImageRedraw(
                        redrawPayload(listOf(image), scope.host, language, model, fallback, cfg).toString()
                    )
                    ensureActive()
                    logs = response.logs
                    val translated = response.results.firstOrNull()?.takeIf { it.dataUrl.startsWith("data:image/") }
                    if (translated == null) {
                        complete(error = logs.firstOrNull { it.errorMessage != null }?.errorMessage
                            ?: "Модель не вернула изображение.", logs = logs)
                        return@launch
                    }
                    outputBytes = translated.compressedBytes
                    pageTranslationCache.storeRedraw(scope, key, translated.dataUrl)
                    translated.dataUrl
                }
                if (!current()) return@launch
                val applied = geckoEngine.requestTabCommand("swapImageSrc", tab.id, timeoutMs = 4000L) {
                    source.message(this, true)
                    put("dataUrl", dataUrl)
                }?.optBoolean("ok") == true
                if (cachedUrl == null) refreshCacheStats()
                complete(
                    dataUrl = dataUrl, source = source, applied = applied, cached = cachedUrl != null,
                    outputBytes = outputBytes, logs = logs,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val detail = e.message.takeIf { state.translationSettings.engine(true) != TranslationEngineKind.LEGACY }
                complete(error = detail ?: "Не удалось обработать изображение.")
            }
        }
    }

    fun showOriginalPointImage() {
        val ctx = _uiState.value.pointImageContext ?: return
        val tabId = _uiState.value.activeTabId
        geckoEngine.sendTabCommand("swapImageSrc", tabId) {
            put("imageId", ctx.imageId)
            put("imageUrl", ctx.imageUrl)
            ctx.documentId?.let { put("documentId", it) }
            ctx.documentUrl?.let { put("documentUrl", it) }
            put("showTranslated", false)
        }
        _uiState.update { it.copy(pointImageContext = ctx.copy(showingTranslated = false, appliedToPage = false)) }
    }

    fun downloadPointImage(format: String, quality: Int, maxDimPx: Int) {
        val ctx = _uiState.value.pointImageContext ?: return
        val tab = _uiState.value.activeTab
        _uiState.update { it.copy(pointImageContext = ctx.copy(isDownloading = true, errorMessage = null)) }

        viewModelScope.launch(Dispatchers.IO) {
            val fetched = fetchImageBytes(ctx, tab)
            val rawBytes = fetched?.first ?: ByteArray(0)
            if (rawBytes.isEmpty()) {
                _uiState.update { st ->
                    st.copy(
                        pointImageContext = st.pointImageContext?.copy(isDownloading = false, errorMessage = "Не удалось скачать изображение"),
                        statusBanner = "Не удалось скачать изображение"
                    )
                }
                return@launch
            }

            val baseName = Uri.parse(ctx.imageUrl).lastPathSegment
                ?.substringBeforeLast('.')
                ?.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                ?.take(32)
                ?.ifBlank { "image" } ?: "image"

            val (outBytes, ext) = if (format == "Оригинал" && maxDimPx <= 0) {
                val origExt = when {
                    fetched?.second?.contains("png", true) == true -> "png"
                    fetched?.second?.contains("webp", true) == true -> "webp"
                    else -> "jpg"
                }
                rawBytes to origExt
            } else {
                val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                if (bmp == null) {
                    rawBytes to "bin"
                } else {
                    val scaled = if (maxDimPx > 0) {
                        val longSide = max(bmp.width, bmp.height)
                        val shortSide = minOf(bmp.width, bmp.height).coerceAtLeast(1)
                        val aspect = longSide.toFloat() / shortSide.toFloat()
                        val needScale = if (aspect > 2.2f) shortSide > maxDimPx else longSide > maxDimPx
                        if (needScale) {
                            val scale = if (aspect > 2.2f) maxDimPx.toFloat() / shortSide.toFloat() else maxDimPx.toFloat() / longSide.toFloat()
                            Bitmap.createScaledBitmap(
                                bmp,
                                (bmp.width * scale).roundToInt().coerceAtLeast(1),
                                (bmp.height * scale).roundToInt().coerceAtLeast(1),
                                true,
                            )
                        } else bmp
                    } else bmp

                    val compressFmt = when (format) {
                        "PNG" -> Bitmap.CompressFormat.PNG
                        "JPEG" -> Bitmap.CompressFormat.JPEG
                        else -> if (Build.VERSION.SDK_INT >= 30) {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP
                        }
                    }
                    val targetExt = when (format) {
                        "PNG" -> "png"
                        "JPEG" -> "jpg"
                        else -> "webp"
                    }
                    val baos = ByteArrayOutputStream()
                    scaled.compress(compressFmt, quality.coerceIn(10, 100), baos)
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    baos.toByteArray() to targetExt
                }
            }

            val downloadsDir = repo.downloadsDirectory().apply { mkdirs() }
            val filename = "${baseName}_${System.currentTimeMillis() / 1000}.$ext"
            val file = File(downloadsDir, filename)
            file.writeBytes(outBytes)

            val entry = DownloadTaskEntry(
                id = "dl-img-${System.currentTimeMillis()}",
                filename = filename,
                sourceUrl = ctx.imageUrl,
                localPath = file.absolutePath,
                kind = "image",
                downloadedBytes = file.length(),
                totalBytes = file.length(),
                resumable = false,
                completed = true,
                summary = "$format · ${outBytes.size / 1024} КБ (было ${rawBytes.size / 1024} КБ)",
            )
            upsertDownload(entry)
            _uiState.update {
                it.copy(
                    pointImageContext = null,
                    statusBanner = "Сохранено: $filename (${rawBytes.size / 1024} → ${outBytes.size / 1024} КБ)"
                )
            }
        }
    }

    fun sharePointImage() {
        val ctx = _uiState.value.pointImageContext ?: return
        val tab = _uiState.value.activeTab
        viewModelScope.launch(Dispatchers.IO) {
            val fetched = fetchImageBytes(ctx, tab)
            val bytes = fetched?.first ?: ByteArray(0)
            if (bytes.isEmpty()) {
                _uiState.update { it.copy(statusBanner = "Не удалось подготовить изображение") }
                return@launch
            }
            val mime = fetched?.second?.takeIf { it.startsWith("image/") } ?: "image/png"
            val ext = when {
                mime.contains("webp", true) -> "webp"
                mime.contains("jpeg", true) || mime.contains("jpg", true) -> "jpg"
                else -> "png"
            }
            val shareDir = File(getApplication<Application>().cacheDir, "shared").apply { mkdirs() }
            val file = File(shareDir, "share_${System.currentTimeMillis()}.$ext")
            file.writeBytes(bytes)
            withContext(Dispatchers.Main) {
                geckoEngine.shareLocalImage(file, mime)
            }
        }
    }

    fun openPointImageInEditor() {
        val ctx = _uiState.value.pointImageContext ?: return
        val tab = _uiState.value.activeTab
        _uiState.update { it.copy(statusBanner = "Загрузка изображения...") }
        viewModelScope.launch(Dispatchers.IO) {
            val fetched = fetchImageBytes(ctx, tab)
            val bytes = fetched?.first ?: ByteArray(0)
            if (bytes.isEmpty()) {
                _uiState.update { it.copy(statusBanner = "Не удалось открыть изображение в редакторе") }
                return@launch
            }
            val mime = fetched?.second?.takeIf { it.startsWith("image/") } ?: "image/png"
            val title = ctx.alt.takeIf { it.isNotBlank() }?.take(36)
                ?: Uri.parse(ctx.imageUrl).lastPathSegment?.takeIf { it.isNotBlank() }
                ?: "Изображение"
            _uiState.update {
                it.copy(
                    statusBanner = null,
                    pointImageContext = null,
                    localMedia = LocalMediaSource(title = title, bytes = bytes, mimeType = mime),
                )
            }
        }
    }

    fun openPointImageAsBlob() {
        val ctx = _uiState.value.pointImageContext ?: return
        val tab = _uiState.value.activeTab
        viewModelScope.launch(Dispatchers.IO) {
            val fetched = fetchImageBytes(ctx, tab)
            val bytes = fetched?.first ?: ByteArray(0)
            if (bytes.isEmpty()) {
                _uiState.update { it.copy(statusBanner = "Не удалось открыть изображение как blob") }
                return@launch
            }
            val mime = fetched?.second?.takeIf { it.startsWith("image/") } ?: "image/png"
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val viewerHtml = """
                <!doctype html>
                <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>Blob Image</title>
                <style>
                body{margin:0;min-height:100vh;background:#111311;color:#f3f2e9;font-family:sans-serif;display:flex;flex-direction:column}
                header{padding:10px 14px;background:#1c1f1c;border-bottom:1px solid #353b35;font:12px/1.4 monospace;word-break:break-all}
                main{flex:1;display:flex;align-items:center;justify-content:center;padding:12px}
                img{max-width:100%;max-height:85vh;object-fit:contain;border-radius:8px}
                </style></head>
                <body>
                <header id="hdr">Создаём blob: URL...</header>
                <main><img id="preview" alt="Blob preview"/></main>
                <script>
                const bin = atob("$b64");
                const arr = new Uint8Array(bin.length);
                for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                const blob = new Blob([arr], { type: "$mime" });
                const url = URL.createObjectURL(blob);
                document.getElementById("hdr").textContent = url + " (" + Math.round(blob.size / 1024) + " KB)";
                document.getElementById("preview").src = url;
                </script>
                </body></html>
            """.trimIndent()
            val tabId = "blob-tab-${System.currentTimeMillis()}"
            val blobLabelUrl = "archive://blob_${System.currentTimeMillis() % 10000}.html"
            val newTab = BrowserTabState(
                id = tabId,
                profileId = _uiState.value.activeProfileId,
                url = blobLabelUrl,
                title = "Изображение (blob)",
                incognito = tab.incognito,
            )
            geckoEngine.prepareOfflineHtml(tabId, viewerHtml)
            _uiState.update { st ->
                st.copy(
                    tabs = listOf(newTab) + st.tabs,
                    activeTabId = tabId,
                    addressInput = "blob://image",
                    showNewTabHome = false,
                    activeScreen = MBrowserScreen.BROWSER,
                    pointImageContext = null,
                    statusBanner = "Изображение открыто в blob-вкладке"
                )
            }
        }
    }

    fun openPointImageInNewTab(incognito: Boolean) {
        val ctx = _uiState.value.pointImageContext ?: return
        _uiState.update { it.copy(pointImageContext = null) }
        createTab(incognito = incognito, url = ctx.imageUrl)
    }

    fun dismissPointImageContext() {
        _uiState.update { it.copy(pointImageContext = null) }
    }

    fun openLinkContextFromImage(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
        _uiState.update { st ->
            st.copy(
                pointImageContext = null,
                pointLinkContext = PointLinkContextState(url = clean, text = st.pointImageContext?.alt.orEmpty()),
            )
        }
    }

    fun dismissPointLinkContext() {
        _uiState.update { it.copy(pointLinkContext = null) }
    }

    fun openPointLinkInCurrentTab(url: String) {
        _uiState.update { it.copy(pointLinkContext = null) }
        navigateToUrl(url)
    }

    fun openPointLinkInNewTab(url: String, incognito: Boolean) {
        _uiState.update { it.copy(pointLinkContext = null) }
        createTab(incognito = incognito, url = url)
    }

    fun copyPointLink(url: String) {
        geckoEngine.copyToClipboard("Ссылка", url)
        _uiState.update { it.copy(pointLinkContext = null, statusBanner = "Ссылка скопирована") }
    }

    fun sharePointLink(title: String, url: String) {
        _uiState.update { it.copy(pointLinkContext = null) }
        geckoEngine.shareLink(title.ifBlank { url }, url)
    }

    fun shareQrBitmap(bitmap: Bitmap, url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(getApplication<Application>().cacheDir, "qr_share").apply { mkdirs() }
            dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3600_000L) it.delete() }
            val file = File(dir, "qr_${System.currentTimeMillis()}.png")
            val ok = runCatching {
                file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
                file.exists() && file.length() > 0L
            }.getOrDefault(false)
            if (ok) {
                geckoEngine.shareLocalImage(file, "image/png")
            } else {
                _uiState.update { it.copy(statusBanner = "Не удалось подготовить QR-код для отправки") }
            }
        }
    }

    fun saveQrBitmapToDownloads(bitmap: Bitmap, url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .take(28)
                .ifBlank { "link" }
            val filename = "qr_${host}_${System.currentTimeMillis()}.png"
            val dest = File(repo.downloadsDirectory(), filename)
            dest.parentFile?.mkdirs()
            val ok = runCatching {
                dest.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
                dest.exists() && dest.length() > 0L
            }.getOrDefault(false)
            if (ok) {
                val entry = DownloadTaskEntry(
                    id = "dl-qr-${System.currentTimeMillis()}",
                    filename = filename,
                    sourceUrl = url,
                    localPath = dest.absolutePath,
                    totalBytes = dest.length(),
                    downloadedBytes = dest.length(),
                    completed = true,
                    kind = "image",
                )
                upsertDownload(entry)
                _uiState.update { it.copy(statusBanner = "QR-код сохранён в загрузки") }
            } else {
                _uiState.update { it.copy(statusBanner = "Не удалось сохранить QR-код") }
            }
        }
    }

    fun completeWebFilePrompt(uris: List<Uri>?) {
        val pending = _uiState.value.pendingWebFilePrompt ?: return
        _uiState.update { it.copy(pendingWebFilePrompt = null) }
        pending.onComplete(uris)
    }

    fun respondToMediaPermission(allow: Boolean) {
        val pending = _uiState.value.pendingMediaPermission ?: return
        _uiState.update { it.copy(pendingMediaPermission = null) }
        if (allow && pending.host.isNotBlank()) {
            setSitePermission(pending.host) {
                copy(
                    camera = if (pending.requestsCamera) true else camera,
                    microphone = if (pending.requestsMicrophone) true else microphone,
                )
            }
        }
        pending.onDecision(allow)
    }

    fun respondToContentPermission(allow: Boolean) {
        val pending = _uiState.value.pendingContentPermission ?: return
        val cb = pendingContentPermCallback
        pendingContentPermCallback = null
        _uiState.update { it.copy(pendingContentPermission = null) }
        if (pending.host.isNotBlank()) {
            setSitePermission(pending.host) {
                when (pending.permissionType) {
                    org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION ->
                        copy(geolocation = allow)
                    org.mozilla.geckoview.GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION ->
                        copy(notifications = allow)
                    else -> this
                }
            }
        }
        cb?.invoke(allow)
    }

    fun resetSitePermissions(host: String) {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        _uiState.update { st ->
            st.copy(
                sitePermissions = st.sitePermissions.filterNot { it.host == normalized },
                statusBanner = "Разрешения для $normalized сброшены",
            )
        }
        syncEngineConfig()
        persistActiveProfile()
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun siteImageCacheKey(url: String): String =
        "site_img:${sha256Hex(url.substringBefore('#'))}"

    private fun encodeCachedSiteImage(mime: String, bytes: ByteArray): ByteArray =
        "$mime\n".toByteArray(Charsets.UTF_8) + bytes

    private fun decodeCachedSiteImage(raw: ByteArray): Pair<String, ByteArray>? {
        val newlineIdx = raw.indexOf('\n'.code.toByte())
        if (newlineIdx <= 0 || newlineIdx >= 64) return null
        val mime = raw.copyOfRange(0, newlineIdx).toString(Charsets.UTF_8).trim()
        if (!mime.startsWith("image/", ignoreCase = true)) return null
        val bytes = raw.copyOfRange(newlineIdx + 1, raw.size)
        if (bytes.isEmpty()) return null
        return mime to bytes
    }

    private fun cachedSiteImageDataUrl(mime: String, bytes: ByteArray): String =
        "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"

    fun isSiteCachedImagesEnabled(host: String): Boolean {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        val list = _uiState.value.siteCachedImageHosts
        if (list.any { it.equals("!$normalized", ignoreCase = true) }) return false
        if (list.any { pattern ->
                !pattern.startsWith("!") && run {
                    val clean = pattern.trim().lowercase(Locale.ROOT).removePrefix("*.")
                    normalized == clean || normalized.endsWith(".$clean")
                }
            }) return true
        return _uiState.value.customization.cacheSiteImagesByDefault
    }

    fun setSiteUseCachedImages(host: String, enabled: Boolean) {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        _uiState.update { st ->
            val filtered = st.siteCachedImageHosts.filterNot {
                it.equals(normalized, ignoreCase = true) || it.equals("!$normalized", ignoreCase = true)
            }
            val next = if (enabled) filtered + normalized else filtered + "!$normalized"
            val updatedPoint = st.pointImageContext?.let { ctx ->
                val ctxHost = runCatching { Uri.parse(ctx.documentUrl ?: st.activeTab.url).host.orEmpty() }.getOrDefault("")
                if (ctxHost.equals(normalized, ignoreCase = true)) ctx.copy(useCachedImagesEnabled = enabled) else ctx
            }
            st.copy(
                siteCachedImageHosts = next,
                pointImageContext = updatedPoint,
                statusBanner = if (enabled) {
                    "Кэшированные изображения включены для $normalized"
                } else {
                    "Кэшированные изображения выключены для $normalized"
                },
            )
        }
        syncEngineConfig()
        persistActiveProfile()
        val activeTab = _uiState.value.activeTab
        val activeHost = runCatching { Uri.parse(activeTab.url).host.orEmpty() }.getOrDefault("")
        if (!activeTab.incognito && activeHost.equals(normalized, ignoreCase = true)) {
            geckoEngine.sendTabCommand("setSiteCachedImagesMode", activeTab.id) {
                put("enabled", enabled)
            }
        }
    }

    private fun cacheTtlMs(): Long =
        _uiState.value.concurrencySettings.cacheTtlHours.coerceAtLeast(1).toLong() * 3_600_000L

    private fun handleLookupCachedImages(
        tabId: String,
        documentId: String,
        documentUrl: String,
        images: List<Pair<String, String>>,
    ) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.incognito) return
        val host = runCatching { Uri.parse(documentUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        if (host.isBlank() || !isSiteCachedImagesEnabled(host)) return

        val ttlMs = cacheTtlMs()
        viewModelScope.launch(Dispatchers.IO) {
            val hits = JSONArray()
            for ((imgId, url) in images) {
                val raw = RustBridge.cacheGet(host, siteImageCacheKey(url), ttlMs)
                val decoded = if (raw.isNotEmpty()) decodeCachedSiteImage(raw) else null
                if (decoded != null) {
                    hits.put(
                        JSONObject()
                            .put("imageId", imgId)
                            .put("imageUrl", url)
                            .put("dataUrl", cachedSiteImageDataUrl(decoded.first, decoded.second))
                    )
                }
            }
            if (hits.length() > 0) {
                geckoEngine.sendTabCommand("applyCachedImages", tabId) {
                    put("documentId", documentId)
                    put("documentUrl", documentUrl)
                    put("items", hits)
                }
            }
        }
    }

    private fun handlePageImagesObserved(
        tabId: String,
        documentId: String,
        documentUrl: String,
        images: List<Pair<String, String>>,
    ) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.incognito) return
        val host = runCatching { Uri.parse(documentUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        if (host.isBlank()) return

        val ttlMs = cacheTtlMs()
        val cfg = _uiState.value.concurrencySettings
        viewModelScope.launch(Dispatchers.IO) {
            val useCached = isSiteCachedImagesEnabled(host)
            val hits = JSONArray()
            var storedAny = false
            for ((imgId, url) in images) {
                ensureActive()
                val key = siteImageCacheKey(url)
                val existing = RustBridge.cacheGet(host, key, ttlMs)
                if (existing.isNotEmpty()) {
                    if (useCached) {
                        decodeCachedSiteImage(existing)?.let { (mime, bytes) ->
                            hits.put(
                                JSONObject()
                                    .put("imageId", imgId)
                                    .put("imageUrl", url)
                                    .put("dataUrl", cachedSiteImageDataUrl(mime, bytes))
                            )
                        }
                    }
                    continue
                }
                siteImageCacheSemaphore.withPermit {
                    val fetched = fetchBytesWithProxy(
                        url = url,
                        incognito = false,
                        imageDocumentUrl = documentUrl,
                        maxBytes = 6 * 1024 * 1024,
                    ) ?: return@withPermit
                    val rawBytes = fetched.first
                    if (rawBytes.isEmpty()) return@withPermit
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                    val origMime = bounds.outMimeType?.takeIf { it.startsWith("image/", true) } ?: return@withPermit
                    var storeBytes = rawBytes
                    var storeMime = origMime
                    if (cfg.imageCompressionEnabled && origMime != "image/gif" && RustBridge.isNativeLoaded) {
                        val comp = RustBridge.compressImageWithOptions(
                            rawBytes = rawBytes,
                            maxDim = cfg.maxImageDimensionPx,
                            quality = cfg.webpQuality,
                            compressionEnabled = true,
                            formatPref = cfg.imageCompressionFormat,
                        )
                        val compDecoded = comp.dataBase64.takeIf { it.isNotBlank() }?.let {
                            runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
                        }
                        if (compDecoded != null && compDecoded.isNotEmpty() && compDecoded.size <= rawBytes.size) {
                            storeBytes = compDecoded
                            storeMime = comp.mimeType
                        }
                    }
                    RustBridge.cachePut(host, key, "site_image", encodeCachedSiteImage(storeMime, storeBytes))
                    storedAny = true
                }
            }
            if (useCached && hits.length() > 0) {
                geckoEngine.sendTabCommand("applyCachedImages", tabId) {
                    put("documentId", documentId)
                    put("documentUrl", documentUrl)
                    put("items", hits)
                }
            }
            if (storedAny) refreshCacheStats()
        }
    }

    fun refreshPointImageFromNetwork() {
        val state = _uiState.value
        val ctx = state.pointImageContext?.takeUnless { it.isRefreshingImage } ?: return
        val tab = state.activeTab
        val docUrl = ctx.documentUrl ?: tab.url
        val docHost = runCatching { Uri.parse(docUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        _uiState.update {
            it.copy(pointImageContext = ctx.copy(isRefreshingImage = true, errorMessage = null))
        }
        viewModelScope.launch(Dispatchers.IO) {
            fun current() = _uiState.value.let { it.activeTabId == tab.id && it.pointImageContext?.contextId == ctx.contextId }
            try {
                val limit = 12 * 1024 * 1024
                val fetched = fetchBytesWithProxy(
                    url = ctx.imageUrl,
                    incognito = tab.incognito,
                    imageDocumentUrl = docUrl,
                    maxBytes = limit,
                    bypassCache = true,
                ) ?: run {
                    val fromDom = geckoEngine.requestTabCommand("fetchImageBase64", tab.id, timeoutMs = 7600L) {
                        ctx.documentId?.let { put("documentId", it) }
                        ctx.documentUrl?.let { put("documentUrl", it) }
                        put("imageId", ctx.imageId)
                        put("imageUrl", ctx.imageUrl)
                        put("bypassCache", true)
                    }
                    val inline = fromDom?.optString("dataUrl").orEmpty().takeIf { it.startsWith("data:", true) }
                    inline?.let { fetchBytesWithProxy(it, maxBytes = limit) }
                }

                if (!current()) return@launch
                val bytes = fetched?.first?.takeIf(ByteArray::isNotEmpty)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val mime = bounds.outMimeType?.takeIf { it.startsWith("image/", true) }
                if (bytes == null || mime == null) {
                    _uiState.update { st ->
                        if (st.pointImageContext?.contextId != ctx.contextId) st
                        else st.copy(
                            pointImageContext = st.pointImageContext.copy(
                                isRefreshingImage = false,
                                errorMessage = "Не удалось заново скачать изображение.",
                            )
                        )
                    }
                    return@launch
                }

                val freshDataUrl = cachedSiteImageDataUrl(mime, bytes)
                if (!tab.incognito && docHost.isNotBlank() && ctx.imageUrl.startsWith("http", true)) {
                    RustBridge.cachePut(docHost, siteImageCacheKey(ctx.imageUrl), "site_image", encodeCachedSiteImage(mime, bytes))
                    refreshCacheStats()
                }
                val items = JSONArray().put(
                    JSONObject()
                        .put("imageId", ctx.imageId)
                        .put("imageUrl", ctx.imageUrl)
                        .put("dataUrl", freshDataUrl)
                        .put("force", true)
                )
                geckoEngine.requestTabCommand("applyCachedImages", tab.id, timeoutMs = 4000L) {
                    ctx.documentId?.let { put("documentId", it) }
                    ctx.documentUrl?.let { put("documentUrl", it) }
                    put("items", items)
                }
                if (!current()) return@launch
                _uiState.update { st ->
                    val cur = st.pointImageContext ?: return@update st
                    if (cur.contextId != ctx.contextId) return@update st
                    st.copy(
                        pointImageContext = cur.copy(
                            isRefreshingImage = false,
                            isCachedLocally = !tab.incognito && docHost.isNotBlank(),
                            showingTranslated = false,
                            originalPreviewUrl = freshDataUrl,
                            originalBytes = bytes.size.toLong(),
                            errorMessage = null,
                        ),
                        statusBanner = if (!tab.incognito && docHost.isNotBlank()) {
                            "Изображение обновлено и кэш перезаписан"
                        } else {
                            "Изображение обновлено"
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { st ->
                    if (st.pointImageContext?.contextId != ctx.contextId) st
                    else st.copy(
                        pointImageContext = st.pointImageContext.copy(
                            isRefreshingImage = false,
                            errorMessage = "Ошибка при обновлении изображения.",
                        )
                    )
                }
            }
        }
    }

    private fun pointTextPageKey(tab: BrowserTabState, lang: String): PageTranslationCache.PageKey {
        val host = runCatching { Uri.parse(tab.url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("point-text")
        return pageTranslationCache.pageKey(
            profileId = tab.profileId,
            host = host.ifBlank { "point-text" },
            sourceUrl = "point-text://${tab.url.substringBefore('#')}",
            language = lang,
            privateTabId = tab.id.takeIf { tab.incognito },
        )
    }

    fun openPointTextTranslation(selectedText: String) {
        val st = _uiState.value
        val tab = st.activeTab
        val lang = tab.targetLanguage.ifBlank { "ru" }
        val inPageId = "pt-${UUID.randomUUID().toString().take(8)}"
        _uiState.update {
            it.copy(
                activeTextSelection = null,
                pointTextState = PointTextTranslationState(
                    originalText = selectedText,
                    translatedText = null,
                    showingTranslated = false,
                    cached = false,
                    targetLanguage = lang,
                    loading = false,
                    errorMessage = null,
                    inPageId = inPageId,
                    appliedInPage = false,
                )
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val cached = if (st.translationSettings.engine(false) == TranslationEngineKind.LEGACY) {
                val pageKey = pointTextPageKey(tab, lang)
                val plan = pageTranslationCache.lookupText(pageKey, listOf(TextBlockInputDto("sel-0", selectedText)))
                plan.cached.firstOrNull()?.translatedText
            } else null
            if (!cached.isNullOrBlank()) {
                _uiState.update { cur ->
                    val pt = cur.pointTextState ?: return@update cur
                    if (pt.originalText != selectedText || pt.targetLanguage != lang) return@update cur
                    cur.copy(pointTextState = pt.copy(translatedText = cached, showingTranslated = true, cached = true))
                }
            }
        }
    }

    fun setPointTextTargetLanguage(lang: String) {
        val st = _uiState.value.pointTextState ?: return
        val tab = _uiState.value.activeTab
        val cleanLang = lang.trim().ifBlank { "ru" }
        if (st.targetLanguage == cleanLang) return
        _uiState.update {
            it.copy(
                pointTextState = st.copy(
                    targetLanguage = cleanLang,
                    translatedText = null,
                    cached = false,
                    errorMessage = null,
                    showingTranslated = false,
                )
            )
        }
        translatePointText(forceRegenerate = false)
    }

    fun translatePointText(forceRegenerate: Boolean = false) {
        val st = _uiState.value.pointTextState ?: return
        val tab = _uiState.value.activeTab
        val lang = st.targetLanguage.ifBlank { tab.targetLanguage.ifBlank { "ru" } }
        val state = _uiState.value

        if (!forceRegenerate && st.cached && st.translatedText != null) {
            _uiState.update { it.copy(pointTextState = st.copy(showingTranslated = true, errorMessage = null)) }
            return
        }
        if (state.translationSettings.engine(false) != TranslationEngineKind.LEGACY) {
            _uiState.update { it.copy(pointTextState = st.copy(loading = true, errorMessage = null)) }
            viewModelScope.launch {
                val result = translateSnippetQuick(st.originalText, useCache = !forceRegenerate)
                if (_uiState.value.activeProfileId != state.activeProfileId) return@launch
                result.onSuccess { text ->
                    _uiState.update { cur ->
                        val curPt = cur.pointTextState ?: return@update cur
                        cur.copy(pointTextState = curPt.copy(translatedText = text, showingTranslated = true, cached = true, loading = false, errorMessage = null))
                    }
                }.onFailure { error ->
                    _uiState.update { cur ->
                        val curPt = cur.pointTextState ?: return@update cur
                        cur.copy(pointTextState = curPt.copy(loading = false, errorMessage = error.message ?: "Не удалось перевести фрагмент"))
                    }
                }
            }
            return
        }
        val (llm, fallback) = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
        val (decision, _) = resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        if (llm == null) {
            _uiState.update { cur ->
                cur.copy(
                    pointTextState = cur.pointTextState?.copy(loading = false, errorMessage = "Добавьте LLM модель в разделе «Модели ИИ»"),
                    statusBanner = "Добавьте LLM модель в разделе «Модели ИИ»"
                )
            }
            return
        }
        val cfg = _uiState.value.concurrencySettings
        _uiState.update { it.copy(pointTextState = st.copy(loading = true, errorMessage = null)) }

        viewModelScope.launch(Dispatchers.IO) {
            val pageKey = pointTextPageKey(tab, lang)
            val block = TextBlockInputDto("sel-0", st.originalText)
            val plan = pageTranslationCache.lookupText(pageKey, listOf(block))
            if (!forceRegenerate && plan.cached.isNotEmpty()) {
                val cachedText = plan.cached.first().translatedText
                _uiState.update { cur ->
                    val curPt = cur.pointTextState ?: return@update cur
                    cur.copy(pointTextState = curPt.copy(translatedText = cachedText, showingTranslated = true, cached = true, loading = false, errorMessage = null))
                }
                return@launch
            }
            val payload = """
                {
                  "blocks": [{"id": "sel-0", "text": ${RustBridge.json.encodeToString(st.originalText)}}],
                  "targetLanguage": ${RustBridge.json.encodeToString(lang)},
                  "primaryModel": ${resolvedToDtoJson(llm)},
                  "fallbackModel": ${if (cfg.enableFallbackModel && fallback != null) resolvedToDtoJson(fallback) else "null"},
                  "decisionModel": ${decision?.let(::resolvedToDtoJson) ?: "null"},
                  "useDecisionGate": ${cfg.enableDecisionModelOptimization},
                  "minChars": ${cfg.textChunkMinChars},
                  "maxChars": ${cfg.textChunkMaxChars},
                  "maxParallel": 1,
                  "maxRetries": ${cfg.maxRetries}
                }
            """.trimIndent()
            val resp = RustBridge.translateChunks(payload)
            if (_uiState.value.activeProfileId != tab.profileId) return@launch
            val translated = resp.blocks.firstOrNull()?.translatedText?.takeIf { it.isNotBlank() }
            if (translated != null) {
                pageTranslationCache.storeText(pageKey, plan, resp.blocks)
            }
            val err = resp.error ?: resp.logs.firstOrNull { !it.errorMessage.isNullOrBlank() }?.errorMessage
            _uiState.update { cur ->
                val curPt = cur.pointTextState ?: return@update cur
                cur.copy(
                    aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + cur.aiLogs).take(250),
                    pointTextState = curPt.copy(
                        translatedText = translated ?: curPt.translatedText,
                        showingTranslated = translated != null,
                        cached = translated != null,
                        loading = false,
                        errorMessage = if (translated == null) (err ?: "Ошибка перевода фрагмента") else null,
                    )
                )
            }
            if (resp.logs.isNotEmpty() && _uiState.value.activeProfileId == tab.profileId) persistActiveProfile()
        }
    }

    fun applyOrRestorePointTextInPage() {
        val st = _uiState.value.pointTextState ?: return
        val tabId = _uiState.value.activeTabId
        val id = st.inPageId ?: return
        val translated = st.translatedText ?: return
        if (!st.appliedInPage) {
            geckoEngine.sendTabCommand("replaceSelectedText", tabId) {
                put("id", id)
                put("translatedText", translated)
            }
            _uiState.update {
                it.copy(
                    pointTextState = st.copy(appliedInPage = true),
                    statusBanner = "Перевод подставлен на страницу",
                )
            }
        } else {
            geckoEngine.sendTabCommand("restoreSelectedText", tabId) {
                put("id", id)
            }
            _uiState.update {
                it.copy(
                    pointTextState = st.copy(appliedInPage = false),
                    statusBanner = "Восстановлен исходный текст",
                )
            }
        }
    }

    fun togglePointTextOriginal() {
        val st = _uiState.value.pointTextState ?: return
        _uiState.update { it.copy(pointTextState = st.copy(showingTranslated = !st.showingTranslated)) }
    }

    fun dismissPointText() {
        _uiState.update { it.copy(pointTextState = null) }
    }

    fun transcribeActiveAudio() {
        val tab = _uiState.value.activeTab
        val audioState = _uiState.value.audioTranscriptState ?: return
        val (asr, fallbackAsr) = resolveFeatureModels(AiRoutingFeature.ASR)
        if (asr == null) {
            _uiState.update { it.copy(statusBanner = "Добавьте ASR модель в разделе «Модели ИИ»") }
            return
        }
        _uiState.update { it.copy(audioTranscriptState = audioState.copy(loading = true)) }

        viewModelScope.launch(Dispatchers.IO) {
            val url = audioState.audioUrl
            var bytes = ByteArray(0)
            var inferredMime = ""
            if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                val fetched = fetchBytesWithProxy(
                    url = url,
                    incognito = tab.incognito,
                    imageDocumentUrl = tab.url,
                    maxBytes = 25 * 1024 * 1024,
                )
                if (fetched != null && fetched.first.isNotEmpty()) {
                    bytes = fetched.first
                    inferredMime = fetched.second.orEmpty()
                }
            }
            if (bytes.isEmpty()) {
                val domAudio = geckoEngine.requestTabCommand("fetchMediaBase64", tab.id, timeoutMs = 15_000L) {
                    put("url", url)
                }
                val b64 = domAudio?.optString("base64").orEmpty()
                if (b64.isNotBlank()) {
                    bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrDefault(ByteArray(0))
                    inferredMime = domAudio?.optString("mimeType").orEmpty()
                }
            }

            if (bytes.isEmpty()) {
                _uiState.update { st ->
                    if (st.activeProfileId != tab.profileId) return@update st
                    st.copy(
                        audioTranscriptState = audioState.copy(
                            loading = false,
                            transcript = "Не удалось скачать аудио с учётом прокси/сессии (${url.take(60)})"
                        )
                    )
                }
                return@launch
            }

            val extFromUrl = Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")
                ?.lowercase(Locale.ROOT)?.takeIf { it in setOf("mp3", "wav", "ogg", "opus", "m4a", "mp4", "webm", "flac") }
            val extFromMime = when {
                inferredMime.contains("wav", true) -> "wav"
                inferredMime.contains("ogg", true) || inferredMime.contains("opus", true) -> "ogg"
                inferredMime.contains("webm", true) -> "webm"
                inferredMime.contains("mp4", true) || inferredMime.contains("m4a", true) -> "m4a"
                inferredMime.contains("flac", true) -> "flac"
                else -> "mp3"
            }
            val filename = "audio.${extFromUrl ?: extFromMime}"

            val resp = RustBridge.transcribeAudio(
                audioBytes = bytes,
                filename = filename,
                modelJson = resolvedToDtoJson(asr),
                fallbackJson = fallbackAsr?.let(::resolvedToDtoJson) ?: "null",
                maxRetries = _uiState.value.concurrencySettings.maxRetries,
            )
            val errDetail = resp.logs.firstOrNull { !it.errorMessage.isNullOrBlank() }?.errorMessage
            _uiState.update { st ->
                if (st.activeProfileId != tab.profileId) return@update st
                st.copy(
                    aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + st.aiLogs).take(250),
                    audioTranscriptState = audioState.copy(
                        loading = false,
                        transcript = resp.transcript.ifBlank { errDetail ?: "Не удалось получить транскрипт (проверьте API-ключ ASR модели)" }
                    )
                )
            }
            if (resp.logs.isNotEmpty() && _uiState.value.activeProfileId == tab.profileId) persistActiveProfile()
        }
    }

    fun synthesizeTranscriptSpeech() {
        val tab = _uiState.value.activeTab
        val audioState = _uiState.value.audioTranscriptState ?: return
        val (tts, _) = resolveFeatureModels(AiRoutingFeature.TTS)
        if (tts == null || audioState.transcript.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val resp = RustBridge.synthesizeSpeech(audioState.transcript, resolvedToDtoJson(tts))
            _uiState.update { st ->
                if (st.activeProfileId != tab.profileId) return@update st
                st.copy(
                    aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + st.aiLogs).take(250),
                    audioTranscriptState = audioState.copy(ttsAudioBase64 = resp.audioBase64.takeIf { it.isNotBlank() }),
                    statusBanner = if (resp.audioBase64.isNotBlank()) "Аудио озвучено через TTS модель" else "Ошибка TTS синтеза"
                )
            }
            if (resp.logs.isNotEmpty() && _uiState.value.activeProfileId == tab.profileId) persistActiveProfile()
        }
    }

    fun dismissAudioTranscript() {
        _uiState.update { it.copy(audioTranscriptState = null) }
    }

    // Browser Agent (Conversational Chat Overlay)
    fun attachQuoteToAgent(quoteText: String) {
        val tab = _uiState.value.activeTab
        val clean = RustBridge.cleanUrl(tab.url).cleanUrl
        _uiState.update {
            it.copy(
                pendingQuoteFromIncognito = it.activeTab.incognito,
                pendingQuote = AgentChatQuote(quoteText, tab.title, clean),
                activeTextSelection = null,
                showAgentSheet = true,
            )
        }
    }

    fun sendDownloadFileToAgent(item: DownloadTaskEntry) {
        val ext = item.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val image = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.startsWith("image/") == true
        val att = AgentAttachment(item.filename, item.localPath, item.totalBytes, isImage = image)
        _uiState.update { st ->
            val next = (st.agentPendingAttachments.filterNot { it.localPath == att.localPath } + att).takeLast(8)
            st.copy(
                agentPendingAttachments = next,
                activeScreen = MBrowserScreen.BROWSER,
                showAgentSheet = true,
            )
        }
    }

    fun saveDataUrlImageToDownloadsAndGallery(label: String, dataUrl: String) {
        val profileId = _uiState.value.activeProfileId
        val incognito = _uiState.value.activeTab.incognito
        viewModelScope.launch(Dispatchers.IO) {
            val saved = runCatching {
                val (bytes, mime) = decodeImageDataUrlOrBase64(dataUrl)
                    ?: error("Не удалось декодировать изображение")
                val ext = when {
                    mime.contains("jpeg", true) || mime.contains("jpg", true) -> "jpg"
                    mime.contains("webp", true) -> "webp"
                    mime.contains("gif", true) -> "gif"
                    else -> "png"
                }
                val safeBase = label.substringBeforeLast('.')
                    .replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_")
                    .trim('_')
                    .take(40)
                    .ifBlank { "ai_log_image" }
                val id = "dl-${UUID.randomUUID()}"
                val outDir = File(repo.downloadsDirectory(), id).apply { mkdirs() }
                val filename = "${safeBase}_${System.currentTimeMillis() / 1000}.$ext"
                val outFile = File(outDir, filename)
                outFile.writeBytes(bytes)
                saveBytesToPublicGallery(filename, mime, bytes)
                DownloadTaskEntry(
                    id = id,
                    filename = filename,
                    sourceUrl = "ai-log://image",
                    localPath = outFile.absolutePath,
                    kind = "image",
                    downloadedBytes = bytes.size.toLong(),
                    totalBytes = bytes.size.toLong(),
                    resumable = false,
                    completed = true,
                    summary = "Изображение из журнала ИИ",
                    notificationPrivate = incognito,
                )
            }
            if (_uiState.value.activeProfileId != profileId) return@launch
            saved.onSuccess { entry ->
                upsertDownload(entry)
                _uiState.update { it.copy(statusBanner = "Сохранено в загрузки и Галерею: ${entry.filename}") }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = err.message ?: "Не удалось сохранить изображение") }
            }
        }
    }

    fun shareDataUrlImage(label: String, dataUrl: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val decoded = decodeImageDataUrlOrBase64(dataUrl)
            if (decoded == null) {
                _uiState.update { it.copy(statusBanner = "Не удалось подготовить изображение") }
                return@launch
            }
            val (bytes, mime) = decoded
            val ext = when {
                mime.contains("jpeg", true) || mime.contains("jpg", true) -> "jpg"
                mime.contains("webp", true) -> "webp"
                else -> "png"
            }
            val safeBase = label.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "ai_image" }
            val dir = File(getApplication<Application>().cacheDir, "shared").apply { mkdirs() }
            val file = File(dir, "${safeBase}_${System.currentTimeMillis()}.$ext")
            file.writeBytes(bytes)
            withContext(Dispatchers.Main) {
                geckoEngine.shareLocalImage(file, mime)
            }
        }
    }

    fun decodeImageDataUrlOrBase64(dataUrl: String): Pair<ByteArray, String>? {
        val trimmed = dataUrl.trim()
        if (trimmed.isBlank()) return null
        val header = trimmed.substringBefore("base64,", "")
        val b64 = if (trimmed.contains("base64,")) trimmed.substringAfter("base64,") else trimmed
        val bytes = runCatching { Base64.decode(b64.trim(), Base64.DEFAULT) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val mime = header.removePrefix("data:").substringBefore(';').trim().takeIf { it.startsWith("image/") }
            ?: run {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                opts.outMimeType ?: "image/png"
            }
        return bytes to mime
    }

    internal fun saveBytesToPublicGallery(filename: String, mimeType: String, bytes: ByteArray): Uri? = runCatching {
        val resolver = getApplication<Application>().contentResolver
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MBrowser")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MBrowser").apply { mkdirs() }
            val out = File(dir, filename)
            out.writeBytes(bytes)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                @Suppress("DEPRECATION")
                put(MediaStore.Images.Media.DATA, out.absolutePath)
            }
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }
    }.getOrNull()

    fun saveAgentImageToDownloads(attachment: AgentAttachment) {
        val profileId = _uiState.value.activeProfileId
        val incognito = _uiState.value.activeTab.incognito
        viewModelScope.launch(Dispatchers.IO) {
            val saved = runCatching {
                val bytes = attachment.memoryBytes ?: File(attachment.localPath).takeIf(File::isFile)?.readBytes()
                check(bytes != null && bytes.isNotEmpty()) { "Изображение недоступно" }
                val ext = attachment.filename.substringAfterLast('.', "webp").ifBlank { "webp" }
                val safeBase = attachment.filename.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").ifBlank { "ai_image" }
                val id = "dl-${UUID.randomUUID()}"
                val outDir = File(repo.downloadsDirectory(), id).apply { mkdirs() }
                val outFile = File(outDir, "${safeBase}_${System.currentTimeMillis()}.$ext")
                outFile.writeBytes(bytes)
                DownloadTaskEntry(
                    id = id,
                    filename = outFile.name,
                    sourceUrl = "agent://generated",
                    localPath = outFile.absolutePath,
                    kind = "image",
                    downloadedBytes = bytes.size.toLong(),
                    totalBytes = bytes.size.toLong(),
                    resumable = false,
                    completed = true,
                    summary = "Изображение от ассистента",
                    notificationPrivate = incognito,
                )
            }
            if (_uiState.value.activeProfileId != profileId) return@launch
            saved.onSuccess { entry ->
                _uiState.update { st ->
                    st.copy(
                        downloads = listOf(entry) + st.downloads,
                        statusBanner = "Сохранено в загрузки · ${entry.filename}",
                    )
                }
                persistActiveProfile()
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = err.message ?: "Не удалось сохранить изображение") }
            }
        }
    }

    fun clearPendingAgentContext() {
        _uiState.update { it.copy(pendingQuote = null, pendingAttachment = null) }
    }

    fun abortAgentTask() {
        activeAgentJob?.cancel()
        activeAgentJob = null
        _uiState.value.agentConfirmation?.let { decideAgentAction(it.id, false) }
        _uiState.update { it.copy(isAgentBusy = false, agentLastError = null, agentLiveReply = null) }
        logAppEvent("Операции", "WARN", "Запрос ассистента остановлен пользователем")
    }

    fun retryAgentTask() {
        val message = _uiState.value.agentMessages.lastOrNull { it.isUser } ?: return
        runAgentTask(message.text, message.mode, message)
    }

    fun runAgentTask(userPrompt: String, explicitMode: String = "chat", retry: AgentChatMessage? = null) {
        val stNow = _uiState.value
        if (stNow.isAgentBusy) return
        val tab = stNow.activeTab
        val (llm, fallbackLlm) = resolveFeatureModels(
            feature = AiRoutingFeature.AGENT,
            explicitOverrideModelId = stNow.agentSelectedModelId,
        )
        val (decision, _) = resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        val (imgGen, _) = resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION)
        if (llm == null) {
            _uiState.update {
                it.copy(
                    agentLastError = "Нет настроенной модели ИИ. Откройте «Настройки → Модели ИИ» и добавьте провайдера, ключ и модель.",
                    statusBanner = "Добавьте Провайдера, API-ключ и LLM модель в разделе «Модели ИИ»"
                )
            }
            return
        }

        val quote = if (retry != null) retry.quote else stNow.pendingQuote.takeIf { !stNow.pendingQuoteFromIncognito || tab.incognito }
        val allAttachments = (if (retry != null) {
            retry.attachments.ifEmpty { listOfNotNull(retry.attachment) }
        } else {
            listOfNotNull(stNow.pendingAttachment) + stNow.agentPendingAttachments
        }).filter { tab.incognito || it.memoryBytes == null }.distinctBy { it.localPath }
        val userMsg = retry ?: AgentChatMessage(
            id = "msg-u-${UUID.randomUUID()}",
            isUser = true,
            mode = explicitMode,
            text = userPrompt,
            quote = quote,
            attachment = allAttachments.firstOrNull(),
            attachments = allAttachments,
        )
        val includePageContext = !stNow.showNewTabHome && stNow.agentUsePageContext
        val sourceDomain = if (includePageContext) {
            runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url }
        } else ""

        _uiState.update { st ->
            val currentList = st.currentSessionConversations
            val existing = st.activeAgentConversationId?.let { cid -> currentList.firstOrNull { it.id == cid } }
            val convId = existing?.id ?: "conv-${System.currentTimeMillis()}"
            val updatedConv = if (existing != null) {
                existing.copy(
                    messages = if (retry == null) existing.messages + userMsg else existing.messages.takeWhile { it.id != retry.id } + userMsg,
                    selectedModelId = st.agentSelectedModelId,
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                AgentConversation(
                    id = convId,
                    title = if (userPrompt.length > 56) userPrompt.take(53) + "…" else userPrompt.ifBlank { allAttachments.firstOrNull()?.filename.orEmpty() },
                    sourceDomain = sourceDomain,
                    isPrivate = tab.incognito,
                    selectedModelId = st.agentSelectedModelId,
                    messages = listOf(userMsg),
                    updatedAtMs = System.currentTimeMillis(),
                )
            }
            val nextList = listOf(updatedConv) + currentList.filterNot { it.id == convId }
            st.copy(
                isAgentBusy = true,
                agentLiveReply = AgentLiveReply(convId),
                agentLastError = null,
                activeAgentConversationId = convId,
                agentConversations = if (tab.incognito) st.agentConversations else nextList,
                privateAgentConversations = if (tab.incognito) nextList else st.privateAgentConversations,
                pendingQuote = null,
                pendingAttachment = null,
                agentPendingAttachments = emptyList(),
            )
        }

        val cfg = _uiState.value.concurrencySettings
        val convId = _uiState.value.activeAgentConversationId ?: return
        persistActiveProfile()
        val history = JSONArray()
        stNow.agentMessages.takeWhile { it.id != retry?.id }.takeLast(16).forEach { msg ->
            if (msg.text.isNotBlank()) history.put(JSONObject()
                .put("role", if (msg.isUser) "user" else "assistant")
                .put("content", msg.text.take(6000)))
        }
        activeAgentJob = viewModelScope.launch(Dispatchers.IO) {
            val attSummary = allAttachments.takeIf { it.isNotEmpty() }
                ?.joinToString(", ") { "${it.filename} (${it.sizeBytes} B)" }
            val attachmentImages = mutableListOf<PromptImageRefDto>()
            val attachmentTextParts = mutableListOf<String>()
            val textExts = setOf("txt", "md", "json", "csv", "xml", "html", "htm", "kt", "java", "rs", "py", "js", "ts", "log", "yaml", "yml", "toml", "ini")
            for (attItem in allAttachments) {
                val file = File(attItem.localPath)
                if (attItem.memoryBytes == null && !file.isFile) continue
                if (attItem.isImage) {
                    val rawBytes = attItem.memoryBytes ?: runCatching { file.readBytes() }.getOrNull() ?: continue
                    if (rawBytes.isEmpty()) continue
                    val extLower = attItem.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val (b64, mime, kb) = if (attItem.uncompressed) {
                        val rawMime = when (extLower) {
                            "png" -> "image/png"
                            "webp" -> "image/webp"
                            "gif" -> "image/gif"
                            "bmp" -> "image/bmp"
                            else -> "image/jpeg"
                        }
                        Triple(
                            Base64.encodeToString(rawBytes, Base64.NO_WRAP),
                            rawMime,
                            rawBytes.size.toDouble() / 1024.0,
                        )
                    } else {
                        val comp = RustBridge.compressImage(rawBytes, cfg.maxImageDimensionPx, cfg.webpQuality)
                        val compB64 = if (comp.dataBase64.isNotBlank()) comp.dataBase64 else Base64.encodeToString(rawBytes, Base64.NO_WRAP)
                        val compMime = if (comp.dataBase64.isNotBlank()) comp.mimeType else "image/jpeg"
                        val compKb = (if (comp.compressedBytes > 0) comp.compressedBytes else rawBytes.size.toLong()).toDouble() / 1024.0
                        Triple(compB64, compMime, compKb)
                    }
                    attachmentImages.add(
                        PromptImageRefDto(
                            label = attItem.filename,
                            dataUrl = "data:$mime;base64,$b64",
                            compressedKb = kb,
                        )
                    )
                } else {
                    val text = if (attItem.filename.endsWith(".pdf", true)) {
                        runCatching {
                            val pdfSource = LocalDocumentSource(
                                name = attItem.filename,
                                path = file.absolutePath.takeIf { attItem.memoryBytes == null },
                                bytes = attItem.memoryBytes,
                            )
                            PdfTextExtractor.extractPlainText(getApplication(), pdfSource, maxChars = 16_000)
                                .ifBlank { null }
                        }.getOrNull()
                    } else if (supportsLocalDocument(attItem.filename)) {
                        runCatching {
                            readLocalDocument(getApplication(), LocalDocumentSource(attItem.filename,
                                path = file.absolutePath.takeIf { attItem.memoryBytes == null },
                                bytes = attItem.memoryBytes)).plainText(16_000)
                        }.getOrNull()
                    } else if (attItem.sizeBytes <= 512 * 1024L) {
                        val ext = attItem.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        val bytes = attItem.memoryBytes ?: runCatching { file.readBytes() }.getOrNull()
                        bytes?.takeIf { ext in textExts || it.none { byte -> byte == 0.toByte() } }
                            ?.toString(Charsets.UTF_8)?.take(16_000)
                    } else null
                    if (!text.isNullOrBlank()) {
                        attachmentTextParts.add("=== ${attItem.filename} ===\n$text")
                    } else {
                        attachmentTextParts.add("=== ${attItem.filename} ===\n[Текст файла недоступен]")
                    }
                }
            }
            val attachmentTextContent = attachmentTextParts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
            val pageTextContext = if (includePageContext) {
                val extracted = geckoEngine.requestTabCommand("extractReader", tabId = tab.id, timeoutMs = 2000L)
                val body = extracted?.optString("text").orEmpty().trim()
                if (body.isNotEmpty()) {
                    "Active page: ${tab.title} (${tab.url})\n\n$body"
                } else {
                    "Active page: ${tab.title} (${tab.url})"
                }
            } else {
                ""
            }
            val pageDomSummary = if (includePageContext) {
                geckoEngine.requestTabCommand("extractDomSummary", tabId = tab.id, timeoutMs = 2000L)
                    ?.optString("domSummary")
                    .orEmpty()
                    .trim()
            } else {
                ""
            }
            val payload = """
                {
                  "mode": ${RustBridge.json.encodeToString(explicitMode)},
                  "prompt": ${RustBridge.json.encodeToString(userPrompt)},
                  "pageTitle": ${RustBridge.json.encodeToString(if (includePageContext) tab.title else "")},
                  "pageUrl": ${RustBridge.json.encodeToString(if (includePageContext) tab.url else "")},
                  "pageText": ${RustBridge.json.encodeToString(pageTextContext)},
                  "pageDomSummary": ${RustBridge.json.encodeToString(pageDomSummary)},
                  "quoteText": ${RustBridge.json.encodeToString(quote?.let { "${it.text}\n[${it.pageTitle}](${it.cleanSourceUrl})" })},
                  "attachmentSummary": ${RustBridge.json.encodeToString(attSummary)},
                  "attachmentImages": ${RustBridge.json.encodeToString(attachmentImages)},
                  "attachmentTextContent": ${RustBridge.json.encodeToString(attachmentTextContent)},
                  "history": $history,
                  "primaryVision": ${llm.model.supportsVision},
                  "fallbackVision": ${fallbackLlm?.model?.supportsVision == true},
                  "primaryModel": ${resolvedToDtoJson(llm)},
                  "fallbackModel": ${if (cfg.enableFallbackModel && fallbackLlm != null) resolvedToDtoJson(fallbackLlm) else "null"},
                  "decisionModel": ${decision?.let(::resolvedToDtoJson) ?: "null"},
                  "imageModel": ${imgGen?.let(::resolvedToDtoJson) ?: "null"},
                  "useDecisionGate": ${cfg.enableDecisionModelOptimization},
                  "maxRetries": ${cfg.maxRetries}
                }
            """.trimIndent()

            val job = currentCoroutineContext()[Job]!!
            var live = AgentLiveReply(convId)
            var lastPublished = 0L
            val resp = RustBridge.runAgent(payload) { raw ->
                if (!job.isActive || _uiState.value.activeProfileId != tab.profileId) return@runAgent null
                val event = JSONObject(raw)
                val kind = event.optString("kind")
                val text = event.optString("text")
                when (kind) {
                    "getSettings" -> return@runAgent agentSettings().toString()
                    "extractHtml" -> return@runAgent JSONObject().put("text", app.mbrowser.engine.readableHtmlText(text)).toString()
                    "setSetting", "confirmImage" -> return@runAgent runBlocking {
                        withContext(Dispatchers.Main.immediate) {
                            if (!job.isActive || _uiState.value.activeProfileId != tab.profileId) null
                            else handleAgentAction(event, tab, job).toString()
                        }
                    }
                    "phase" -> live = live.copy(phase = text, model = event.optString("model", live.model))
                    "text" -> live = live.copy(phase = "Пишет ответ", text = (live.text + text).take(160_000))
                    "reasoning" -> live = live.copy(phase = "Рассуждает", reasoning = (live.reasoning + text).take(32_000))
                    "usage" -> live = live.copy(
                        reasoningTokens = if (event.has("tokens") && !event.isNull("tokens")) event.optLong("tokens") else live.reasoningTokens,
                        inputTokens = event.optInt("inputTokens", -1).takeIf { it > 0 } ?: live.inputTokens,
                        outputTokens = event.optInt("outputTokens", -1).takeIf { it > 0 } ?: live.outputTokens,
                        ttftMs = event.optLong("ttftMs", -1L).takeIf { it > 0L } ?: live.ttftMs,
                    )
                    "source" -> {
                        val srcUrl = event.optString("url")
                        val srcTitle = event.optString("title").ifBlank { srcUrl }
                        if (srcUrl.isNotBlank() && live.sources.none { it.url == srcUrl }) {
                            live = live.copy(sources = (live.sources + AgentSourceLink(srcTitle, srcUrl)).take(15))
                        }
                    }
                    "reset" -> live = AgentLiveReply(convId, phase = text, startedAtMs = live.startedAtMs)
                    "tool" -> {
                        val tool = RustBridge.json.decodeFromString<AgentToolEventDto>(raw)
                        val existing = live.tools.indexOfLast { it.id == tool.id && it.name == tool.name && it.state == "running" }
                        val tools = if (existing < 0) live.tools + tool else live.tools.toMutableList().apply { set(existing, tool) }
                        live = live.copy(phase = if (tool.state == "running") "Вызов инструмента" else live.phase, tools = tools)
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (kind !in setOf("text", "reasoning", "heartbeat") || now - lastPublished >= 50) {
                    lastPublished = now
                    _uiState.update { st ->
                        if (job.isActive && st.agentLiveReply?.conversationId == convId && st.agentLiveReply != live)
                            st.copy(agentLiveReply = live) else st
                    }
                }
                "{}"
            }
            if (!isActive) return@launch

            var err = resp.error
            val outputImage = resp.generatedImageDataUrl?.let { data ->
                runCatching {
                    val ext = data.substringAfter("data:image/").substringBefore(';')
                        .takeIf { it in setOf("png", "jpeg", "webp") } ?: "webp"
                    val bytes = Base64.decode(data.substringAfter("base64,", ""), Base64.DEFAULT)
                    check(bytes.isNotEmpty())
                    val memory = AgentAttachment("Изображение.$ext", "memory:${UUID.randomUUID()}", bytes.size.toLong(),
                        isImage = true, memoryBytes = bytes)
                    if (tab.incognito) memory else repo.saveAgentAttachmentFromMemory(memory)
                }.getOrElse {
                    err = "Не удалось сохранить сгенерированное изображение"
                    null
                }
            }
            val assistantMsg = AgentChatMessage(
                id = "msg-a-${UUID.randomUUID()}",
                isUser = false,
                mode = explicitMode,
                text = resp.answerText.ifBlank { live.text },
                attachments = listOfNotNull(outputImage),
                decisionSummary = resp.decisionSummary,
                sources = resp.sources.map { AgentSourceLink(it.title, it.url) },
                domPatchCss = resp.domPatchCss,
                domPatchBanner = resp.domPatchBanner,
                domOpsJson = resp.domOpsJson,
                domPatchJs = resp.domPatchJs,
                patchPageUrl = tab.url.takeIf { includePageContext },
                reasoningTokens = resp.reasoningTokens ?: live.reasoningTokens,
                reasoningText = resp.reasoningText.ifBlank { live.reasoning }.take(32_000),
                toolEvents = resp.toolEvents,
            )

            _uiState.update { st ->
                if (st.activeProfileId != tab.profileId) return@update st
                val targetList = if (tab.incognito) st.privateAgentConversations else st.agentConversations
                val nextList = targetList.map { c ->
                    if (c.id == convId) {
                        val hasReply = assistantMsg.text.isNotBlank() || assistantMsg.attachments.isNotEmpty() || assistantMsg.toolEvents.isNotEmpty()
                        c.copy(messages = if (hasReply) c.messages + assistantMsg else c.messages, updatedAtMs = System.currentTimeMillis())
                    } else c
                }
                st.copy(
                    isAgentBusy = false,
                    agentLiveReply = null,
                    agentLastError = err.takeIf { st.activeAgentConversationId == convId },
                    agentConversations = if (tab.incognito) st.agentConversations else nextList,
                    privateAgentConversations = if (tab.incognito) nextList else st.privateAgentConversations,
                    aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + st.aiLogs).take(250),
                )
            }
            persistActiveProfile()
        }
    }

    private fun agentSettings(): JSONObject {
        val st = _uiState.value
        val cfg = st.customization
        val engines = JSONArray().apply {
            cfg.searchEngines.forEach { se ->
                put(JSONObject().put("id", se.id).put("name", se.name))
            }
        }
        return JSONObject()
            .put("profileName", st.activeProfile.name)
            .put("theme", cfg.theme.name.lowercase())
            .put("accentColor", cfg.accentColorHex)
            .put("addressSearchEngine", cfg.activeSearchEngineId)
            .put("homeSearchEngine", cfg.homeSearchEngineId)
            .put("availableSearchEngines", engines)
            .put("autoHideChrome", cfg.autoHideChrome)
            .put("chromePinned", cfg.chromePinned)
            .put("keyboardOverlaysContent", cfg.keyboardOverlaysContent)
            .put("adGuardEnabled", st.adBlockConfig.adGuardEnabled)
            .put("uBlockEnabled", st.adBlockConfig.uBlockEnabled)
            .put("blockThirdPartyCookies", st.fingerprintConfig.blockThirdPartyCookies)
            .put("readerTheme", st.readerPreferences.theme.name.lowercase())
            .put("readerFontSizeSp", st.readerPreferences.fontSizeSp)
            .put("bannerDurationSeconds", cfg.bannerDurationSeconds)
    }

    fun decideAgentAction(id: String, allowed: Boolean) {
        if (_uiState.value.agentConfirmation?.id != id) return
        _uiState.update { it.copy(agentConfirmation = null) }
        agentApproval?.complete(allowed)
        agentApproval = null
    }

    private suspend fun handleAgentAction(event: JSONObject, tab: BrowserTabState, job: Job): JSONObject {
        fun valid() = job.isActive && _uiState.value.activeProfileId == tab.profileId &&
            _uiState.value.activeTab.incognito == tab.incognito && _uiState.value.showAgentSheet
        val declined = JSONObject().put("status", "declined").put("allowed", false)
        if (!valid()) return declined
        val image = event.optString("kind") == "confirmImage"
        val args = event.optJSONObject("args")
        val setting = args?.optString("setting").orEmpty()
        val rawValue = args?.optString("value").orEmpty().trim()
        val value = rawValue.lowercase()
        val stNow = _uiState.value
        val settingLabel = when (setting) {
            "theme" -> "Тема интерфейса"
            "autoHideChrome" -> "Автоматически скрывать шапку"
            "chromePinned" -> "Закрепить шапку"
            "keyboardOverlaysContent" -> "Клавиатура поверх интерфейса"
            "addressSearchEngine" -> "Поиск в адресной строке"
            "homeSearchEngine" -> "Поиск на стартовой"
            "adGuardEnabled" -> "Блокировка рекламы (AdGuard)"
            "uBlockEnabled" -> "Защита от трекеров (uBlock)"
            "blockThirdPartyCookies" -> "Блокировка сторонних cookie"
            "readerTheme" -> "Тема режима чтения"
            else -> ""
        }
        val theme = if (setting == "theme") ThemePreference.entries.firstOrNull { it.name.equals(value, true) } else null
        val readerTheme = if (setting == "readerTheme") ReaderTheme.entries.firstOrNull { it.name.equals(value, true) } else null
        val searchEngine = if (setting == "addressSearchEngine" || setting == "homeSearchEngine") {
            stNow.customization.searchEngines.firstOrNull {
                it.id.equals(value, true) || it.name.equals(rawValue, true)
            }
        } else null
        val toggle = value.toBooleanStrictOrNull()
        val isValidSetting = when (setting) {
            "theme" -> theme != null
            "readerTheme" -> readerTheme != null
            "addressSearchEngine", "homeSearchEngine" -> searchEngine != null
            else -> settingLabel.isNotBlank() && toggle != null
        }
        if (!image && (settingLabel.isBlank() || !isValidSetting)) {
            return JSONObject().put("status", "invalid")
        }
        val isPrivacyWeakening = toggle == false && setting in setOf("adGuardEnabled", "uBlockEnabled", "blockThirdPartyCookies")
        val detail = if (image) {
            val names = event.optJSONArray("references")
            buildString {
                append("Модель ${event.optString("model")}. Провайдер может списать плату за запрос.\n\n")
                append(event.optString("text"))
                if (names != null && names.length() > 0) {
                    append("\n\nРеференсы, которые будут отправлены\n")
                    append((0 until names.length()).joinToString("\n") { names.optString(it) })
                }
            }
        } else {
            val newValue = theme?.label
                ?: readerTheme?.label
                ?: searchEngine?.name
                ?: if (toggle == true) "Включить" else "Выключить"
            buildString {
                append("$settingLabel · $newValue")
                if (isPrivacyWeakening) {
                    append("\n\nВнимание: отключение этой защиты снижает приватность на сайтах.")
                }
            }
        }
        val request = AgentConfirmation(
            UUID.randomUUID().toString(),
            when {
                image -> "Создать изображение?"
                isPrivacyWeakening -> "Отключить защиту браузера?"
                else -> "Изменить настройку браузера?"
            },
            detail,
        )
        val approval = CompletableDeferred<Boolean>(job)
        agentApproval = approval
        _uiState.update { it.copy(agentConfirmation = request) }
        val allowed = try {
            approval.await()
        } catch (_: CancellationException) {
            false
        } finally {
            if (_uiState.value.agentConfirmation?.id == request.id) decideAgentAction(request.id, false)
        }
        if (!allowed || !valid()) return declined
        if (image) return JSONObject().put("allowed", true)
        when (setting) {
            "theme", "autoHideChrome", "chromePinned", "keyboardOverlaysContent", "addressSearchEngine", "homeSearchEngine" -> {
                updateCustomization {
                    when (setting) {
                        "theme" -> copy(theme = requireNotNull(theme))
                        "autoHideChrome" -> copy(autoHideChrome = requireNotNull(toggle))
                        "chromePinned" -> copy(chromePinned = requireNotNull(toggle))
                        "keyboardOverlaysContent" -> copy(keyboardOverlaysContent = requireNotNull(toggle))
                        "addressSearchEngine" -> copy(activeSearchEngineId = requireNotNull(searchEngine).id)
                        "homeSearchEngine" -> copy(homeSearchEngineId = requireNotNull(searchEngine).id)
                        else -> this
                    }
                }
                if (setting == "chromePinned" || (setting == "autoHideChrome" && toggle == false)) restoreChrome()
            }
            "adGuardEnabled", "uBlockEnabled" -> {
                _uiState.update { st ->
                    st.copy(
                        adBlockConfig = if (setting == "adGuardEnabled") {
                            st.adBlockConfig.copy(adGuardEnabled = requireNotNull(toggle))
                        } else {
                            st.adBlockConfig.copy(uBlockEnabled = requireNotNull(toggle))
                        }
                    )
                }
                syncEngineConfig()
                persistActiveProfile()
            }
            "blockThirdPartyCookies" -> {
                _uiState.update { st ->
                    st.copy(fingerprintConfig = st.fingerprintConfig.copy(blockThirdPartyCookies = requireNotNull(toggle)))
                }
                syncEngineConfig()
                persistActiveProfile()
            }
            "readerTheme" -> {
                updateReaderPreferences { copy(theme = requireNotNull(readerTheme)) }
            }
        }
        return JSONObject().put("status", "applied").put("value", agentSettings().opt(setting))
    }

    fun applyOrUndoAgentPatch(message: AgentChatMessage, remove: Boolean) {
        val tab = _uiState.value.activeTab
        if (message.patchPageUrl != tab.url || _uiState.value.showNewTabHome) {
            _uiState.update { it.copy(statusBanner = "Откройте страницу, для которой предложена правка") }
            return
        }
        val css = message.domPatchCss.orEmpty()
        if (!remove && Regex("""(?i)url\s*\(|@import|\\|image-set\s*\(""").containsMatchIn(css)) {
            _uiState.update { it.copy(statusBanner = "Правка запрашивает внешние ресурсы") }
            return
        }
        if (remove) {
            geckoEngine.sendTabCommand("undoAgentPatch", tab.id)
        } else {
            geckoEngine.sendTabCommand("applyAgentPatch", tab.id) {
                put("css", css)
                put("banner", message.domPatchBanner.orEmpty())
                put("domOpsJson", message.domOpsJson.orEmpty())
                put("js", message.domPatchJs.orEmpty())
            }
        }
        _uiState.update { st ->
            val updateMsgs: (AgentConversation) -> AgentConversation = { conv ->
                conv.copy(messages = conv.messages.map { m ->
                    if (m.id == message.id) m.copy(domPatchApplied = !remove) else m
                })
            }
            st.copy(
                agentConversations = st.agentConversations.map(updateMsgs),
                privateAgentConversations = st.privateAgentConversations.map(updateMsgs),
                statusBanner = if (remove) "Изменения страницы отменены" else "Правка применена к странице",
            )
        }
    }

    // Background Full-Page Archive (ZIP with compressed WebP images) + In-Browser Archive Opening
    fun archiveActivePageInBackground() = archivePage(_uiState.value.activeTab)

    private fun beginArchive(tab: BrowserTabState): ArchiveProgress {
        val progress = ArchiveProgress(UUID.randomUUID().toString(), tab.id, tab.profileId, tab.title)
        _uiState.update { it.copy(archiveProgress = it.archiveProgress + (progress.id to progress)) }
        return progress
    }

    private fun updateArchive(progress: ArchiveProgress, phase: String, fraction: Float) {
        _uiState.update { state ->
            if (progress.id !in state.archiveProgress) state else state.copy(
                archiveProgress = state.archiveProgress + (progress.id to progress.copy(phase = phase, progress = fraction)),
            )
        }
    }

    private fun finishArchive(progress: ArchiveProgress) {
        _uiState.update { it.copy(archiveProgress = it.archiveProgress - progress.id) }
    }

    private fun archivePage(tab: BrowserTabState, retry: DownloadTaskEntry? = null) {
        val progress = beginArchive(tab)
        val safeTitle = tab.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(32).ifBlank { "page" }
        val filename = "${safeTitle}_${System.currentTimeMillis()}.zip"
        val pending = retry?.copy(failedMessage = null, paused = false, summary = "Архивация страницы в фоне…") ?: DownloadTaskEntry(
            id = "arch-${UUID.randomUUID()}",
            filename = filename,
            sourceUrl = tab.offlineSourceUrl ?: tab.url,
            localPath = File(repo.archivesDirectory(), filename).absolutePath,
            kind = "archive",
            downloadedBytes = 0L,
            totalBytes = 0L,
            resumable = false,
            completed = false,
            summary = "Архивация страницы в фоне…",
        )
        _uiState.update {
            it.copy(downloads = listOf(pending) + it.downloads.filterNot { entry -> entry.id == pending.id })
        }
        persistActiveProfile()

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val snapshot = captureOfflinePage(tab, progress.id, extractImagesSeparately = true)
                updateArchive(progress, "Сжатие и запись ZIP", 0.8f)
                val imagesStr = snapshot.optJSONArray("images")?.toString() ?: "[]"
                val workId = PageArchiveWorker.enqueue(
                    getApplication(),
                    ArchiveWorkInput(
                        htmlSnapshot = snapshot.getString("htmlSnapshot"),
                        stateJson = snapshot.optString("stateJson", "{}"),
                        outputPath = pending.localPath,
                        url = snapshot.optString("url", tab.url),
                        title = snapshot.optString("title", tab.title),
                        imagesJson = imagesStr,
                    ),
                )
                val info = WorkManager.getInstance(getApplication()).getWorkInfoByIdFlow(workId)
                    .onEach { info ->
                        if (info?.progress?.getInt(PageArchiveWorker.KEY_PHASE, 0) == 1) {
                            updateArchive(progress, "Запись ZIP", 0.94f)
                        }
                    }
                    .first { it?.state?.isFinished == true }
                val size = File(pending.localPath).length()
                check(info?.state == WorkInfo.State.SUCCEEDED && size > 0) {
                    info?.outputData?.getString("error") ?: "Не удалось записать ZIP-архив"
                }
                val missed = snapshot.optInt("skippedResources")
                withContext(Dispatchers.Main) {
                    if (_uiState.value.activeProfileId != tab.profileId) return@withContext
                    upsertDownload(pending.copy(
                        downloadedBytes = size,
                        totalBytes = size,
                        completed = true,
                        summary = if (missed == 0) "Офлайн-страница · HTML и ресурсы" else "Офлайн-страница · пропущено ресурсов: $missed",
                    ))
                    _uiState.update {
                        it.copy(statusBanner = if (missed == 0) "Архив сохранён" else "Архив сохранён · пропущено ресурсов: $missed")
                    }
                }
                updateArchive(progress, "Готово", 1f)
                kotlinx.coroutines.delay(900L)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (_uiState.value.activeProfileId == tab.profileId) {
                        val message = e.message ?: "Не удалось создать ZIP-архив"
                        upsertDownload(pending.copy(failedMessage = message))
                        _uiState.update { it.copy(statusBanner = message) }
                    }
                }
            } finally {
                finishArchive(progress)
            }
        }
    }

    private suspend fun captureOfflinePage(
        tab: BrowserTabState,
        operationId: String,
        extractImagesSeparately: Boolean = false,
    ): JSONObject {
        val snapshot = geckoEngine.requestTabCommand("captureSnapshot", tab.id, timeoutMs = 24000L) {
            put("includeAssets", true)
            put("operationId", operationId)
            put("extractImagesSeparately", extractImagesSeparately)
        }
        check(snapshot != null && snapshot.optString("htmlSnapshot").isNotBlank() &&
            Uri.parse(snapshot.optString("url")).let { it.scheme == "file" && tab.isOffline || it.toString() == tab.url }
        ) { "Не удалось сохранить страницу. Дождитесь загрузки и повторите попытку." }
        return snapshot
    }

    fun openDocumentFromUri(uri: Uri) {
        if (uri.scheme != "content") return
        if (!_ready.value) {
            pendingStartupDocument = uri
            return
        }
        val profileId = _uiState.value.activeProfileId
        viewModelScope.launch {
            val (name, mime) = withContext(Dispatchers.IO) {
                val resolver = getApplication<Application>().contentResolver
                val queriedName = runCatching {
                    resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull() ?: uri.lastPathSegment.orEmpty()
                val type = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
                queriedName to type
            }
            val inferredName = if ('.' !in name && mime.isNotBlank()) {
                val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                if (!ext.isNullOrBlank()) "$name.$ext" else name
            } else name

            _uiState.update {
                when {
                    it.activeProfileId != profileId -> it
                    isSupportedImageFilename(inferredName) || isSupportedImageMime(mime) -> it.copy(
                        localMedia = LocalMediaSource(
                            title = inferredName.ifBlank { "Изображение" },
                            uri = uri,
                            mimeType = mime.ifBlank { "image/jpeg" },
                        )
                    )
                    supportsLocalDocument(inferredName) -> it.copy(localDocument = LocalDocumentSource(inferredName, uri = uri))
                    mime.equals("application/pdf", true) -> it.copy(localDocument = LocalDocumentSource("$inferredName.pdf", uri = uri))
                    mime.startsWith("text/", true) -> it.copy(localDocument = LocalDocumentSource("$inferredName.txt", uri = uri))
                    else -> it.copy(statusBanner = "Этот формат нельзя открыть во встроенном просмотрщике")
                }
            }
        }
    }

    fun openAgentAttachment(attachment: AgentAttachment) {
        if (attachment.isImage || isSupportedImageFilename(attachment.filename)) {
            _uiState.update {
                it.copy(
                    localMedia = LocalMediaSource(
                        title = attachment.filename,
                        path = attachment.localPath.takeIf { attachment.memoryBytes == null },
                        bytes = attachment.memoryBytes,
                    )
                )
            }
        } else if (supportsLocalDocument(attachment.filename)) {
            _uiState.update { it.copy(localDocument = LocalDocumentSource(
                attachment.filename,
                path = attachment.localPath.takeIf { attachment.memoryBytes == null },
                bytes = attachment.memoryBytes,
            )) }
        } else if (attachment.memoryBytes == null && File(attachment.localPath).isFile) {
            geckoEngine.openLocalFile(attachment.localPath, "*/*")
        } else {
            _uiState.update { it.copy(statusBanner = "Встроенный просмотр для этого формата недоступен") }
        }
    }

    fun openLocalMedia(media: LocalMediaSource) {
        _uiState.update { it.copy(localMedia = media) }
    }

    fun closeLocalMedia() {
        _uiState.update { it.copy(localMedia = null) }
    }

    fun openNewLocalDocument(name: String, initialText: String, initialBytes: ByteArray? = null) {
        _uiState.update {
            it.copy(
                localDocument = if (initialBytes != null) {
                    LocalDocumentSource(name = name, bytes = initialBytes, startInEditMode = true)
                } else {
                    LocalDocumentSource.blank(name, initialText)
                }
            )
        }
    }

    fun closeLocalDocument() {
        _uiState.update { it.copy(localDocument = null) }
    }

    fun openDownloadedArchiveInBrowser(item: DownloadTaskEntry) {
        val origin = offlineOrigin()
        val profileId = _uiState.value.activeProfileId
        viewModelScope.launch {
            val source = File(item.localPath)
            val isHtml = item.filename.endsWith(".html", true) || item.filename.endsWith(".htm", true)
            val isZip = item.kind == "archive" || item.filename.endsWith(".zip", true)
            if (!source.isFile) {
                _uiState.update { it.copy(statusBanner = "Файл не найден: ${item.filename}") }
            } else if (isSupportedImageFilename(item.filename)) {
                _uiState.update {
                    it.copy(localMedia = LocalMediaSource(title = item.filename, path = source.absolutePath))
                }
            } else if (supportsLocalDocument(item.filename)) {
                _uiState.update { it.copy(localDocument = LocalDocumentSource(item.filename, path = source.absolutePath)) }
            } else if (!isHtml && !isZip) {
                val mime = when {
                    item.filename.endsWith(".webp", true) -> "image/webp"
                    item.filename.endsWith(".jpg", true) || item.filename.endsWith(".jpeg", true) -> "image/jpeg"
                    item.filename.endsWith(".png", true) -> "image/png"
                    else -> "*/*"
                }
                geckoEngine.openLocalFile(item.localPath, mime)
            } else {
                val file = withContext(Dispatchers.IO) {
                    runCatching {
                        OfflinePageFiles.prepare(source, offlineViewerFile(item.id), zipped = isZip && !isHtml)
                    }.getOrNull()
                }
                if (_uiState.value.activeProfileId != profileId || offlineOrigin() != origin) return@launch
                if (file == null) {
                    _uiState.update { it.copy(statusBanner = "Не удалось открыть архив: ${item.filename}") }
                } else {
                    showOfflinePage(file, item.filename, item.sourceUrl, origin)
                }
            }
        }
    }

    private fun offlineViewerFile(id: String) = File(
        repo.archivesDirectory(), "view_${id.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.html"
    )

    private fun offlineOrigin() = _uiState.value.let {
        OfflineOrigin(it.activeTabId, it.activeScreen, it.backStack, it.showNewTabHome, it.activeLibraryTab)
    }

    private fun showOfflinePage(file: File, title: String, sourceUrl: String, origin: OfflineOrigin, readingId: String? = null) {
        val tabId = "offline-${UUID.randomUUID()}"
        val tab = BrowserTabState(
            id = tabId,
            profileId = _uiState.value.activeProfileId,
            url = if (readingId != null) "offline://$readingId" else "archive://$tabId",
            title = title,
            offlineEntryId = readingId,
            offlineFilePath = file.absolutePath,
            offlineSourceUrl = sourceUrl,
        )
        geckoEngine.prepareOfflineFile(tabId, file)
        offlineOrigins[tabId] = origin
        _uiState.update { st ->
            st.copy(
                tabs = listOf(tab) + st.tabs,
                activeTabId = tabId,
                addressInput = sourceUrl,
                missingOfflineEntry = null,
                showNewTabHome = false,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                chromeManualHidden = false,
                pageProgress = 100,
            )
        }
        persistActiveProfile()
    }

    private fun prepareRestoredOffline(tab: BrowserTabState, readingList: List<ReadingListEntry>) {
        restoredOfflineFile(tab, readingList)?.let { geckoEngine.prepareOfflineFile(tab.id, it) }
    }

    private fun restoredOfflineFile(tab: BrowserTabState, readingList: List<ReadingListEntry>): File? {
        val prepared = tab.offlineFilePath?.let(::File)?.takeIf(File::isFile)
        if (prepared != null) return prepared
        val entry = readingList.firstOrNull { it.id == tab.offlineEntryId } ?: return null
        return runCatching {
            OfflinePageFiles.prepare(File(entry.offlineHtmlPath), offlineViewerFile(entry.id), zipped = false)
        }.getOrNull()
    }

    fun openOfflineReadingItemInBrowser(item: ReadingListEntry) {
        val origin = offlineOrigin()
        val profileId = _uiState.value.activeProfileId
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val source = File(item.offlineHtmlPath)
                    if (source.name.startsWith("snapshot-") && source.isFile) source
                    else OfflinePageFiles.prepare(source, offlineViewerFile(item.id), zipped = false)
                }.getOrNull()
            }
            if (_uiState.value.activeProfileId != profileId || offlineOrigin() != origin) return@launch
            if (file == null) {
                _uiState.update { st ->
                    st.copy(
                        missingOfflineEntry = item,
                        showNewTabHome = false,
                        activeScreen = MBrowserScreen.BROWSER,
                        backStack = origin.stack + origin.screen,
                        statusBanner = "Локальный файл офлайн-копии недоступен",
                    )
                }
            } else {
                showOfflinePage(file, item.title, item.url, origin, item.id)
            }
        }
    }

    fun clearMissingOfflineEntry() {
        _uiState.update { it.copy(missingOfflineEntry = null) }
    }

    // Downloads
    fun openDownloadsFromNotification() {
        if (!_ready.value) {
            openDownloadsOnStartup = true
            return
        }
        openDownloadsOnStartup = false
        selectLibraryTab(LibrarySubTab.DOWNLOADS)
        navigateScreen(MBrowserScreen.LIBRARY)
    }

    fun refreshDownloadNotifications() {
        _uiState.value.downloads.filter { !it.completed && !it.paused && it.failedMessage == null }
            .forEach(downloadNotifications::show)
    }

    fun startDownload(url: String, filenameHint: String? = null) {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            _uiState.update { it.copy(statusBanner = "Укажите HTTP- или HTTPS-адрес файла") }
            return
        }
        val fallbackName = "download_${System.currentTimeMillis()}.bin"
        val name = (filenameHint?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: fallbackName)
            .substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\p{Cntrl}:*?\"<>|]"), "_")
            .takeLast(150).trim().takeUnless { it == "." || it == ".." }.orEmpty().ifBlank { fallbackName }
        val id = "dl-${UUID.randomUUID()}"
        val entry = DownloadTaskEntry(
            id = id,
            filename = name,
            sourceUrl = url,
            localPath = File(File(repo.downloadsDirectory(), id), name).absolutePath,
            notificationPrivate = _uiState.value.activeTab.incognito,
        )
        upsertDownload(entry)
        val proxy = resolveEffectiveProxyForUrl(url, _uiState.value.activeTab.incognito)
        downloadManager.startOrResume(
            entry = entry,
            proxyHost = proxy?.host,
            proxyPort = proxy?.port ?: 0,
            isSocks = proxy?.protocol == ProxyProtocol.SOCKS5,
            proxyUser = proxy?.username,
            proxyPass = proxy?.password,
            userAgent = _uiState.value.fingerprintConfig.customUserAgent,
        )
    }

    fun retryDownload(item: DownloadTaskEntry) {
        if (item.kind == "archive") {
            val active = _uiState.value.activeTab
            if ((active.offlineSourceUrl ?: active.url) == item.sourceUrl && active.lastLoadError == null) {
                archivePage(active, item)
            } else {
                navigateToInput(item.sourceUrl)
                _uiState.update { it.copy(statusBanner = "После загрузки страницы повторите сохранение архива") }
            }
            return
        }
        val reset = item.copy(failedMessage = null, paused = false)
        upsertDownload(reset)
        val proxy = resolveEffectiveProxyForUrl(item.sourceUrl, _uiState.value.activeTab.incognito)
        downloadManager.startOrResume(
            entry = reset,
            proxyHost = proxy?.host,
            proxyPort = proxy?.port ?: 0,
            isSocks = proxy?.protocol == ProxyProtocol.SOCKS5,
            proxyUser = proxy?.username,
            proxyPass = proxy?.password,
            userAgent = _uiState.value.fingerprintConfig.customUserAgent,
        )
    }

    @Synchronized
    fun removeDownload(id: String) {
        downloadNotifications.remove(id)
        downloadCheckpointAt.remove(id)
        downloadManager.cancel(id)
        _uiState.update { st -> st.copy(downloads = st.downloads.filterNot { it.id == id }) }
        persistActiveProfile()
    }

    fun toggleDownloadPause(item: DownloadTaskEntry) {
        if (item.completed) return
        if (item.paused) {
            val proxy = resolveEffectiveProxyForUrl(item.sourceUrl, _uiState.value.activeTab.incognito)
            downloadManager.startOrResume(
                entry = item,
                proxyHost = proxy?.host,
                proxyPort = proxy?.port ?: 0,
                isSocks = proxy?.protocol == ProxyProtocol.SOCKS5,
                proxyUser = proxy?.username,
                proxyPass = proxy?.password,
                userAgent = _uiState.value.fingerprintConfig.customUserAgent,
            )
        } else {
            downloadManager.pause(item)
        }
    }

    private val downloadCheckpointAt = mutableMapOf<String, Long>()

    @Synchronized
    private fun upsertDownload(entry: DownloadTaskEntry) {
        downloadNotifications.show(entry)
        val previous = _uiState.value.downloads.firstOrNull { it.id == entry.id }
        _uiState.update { st ->
            val exists = st.downloads.any { it.id == entry.id }
            val list = if (exists) st.downloads.map { if (it.id == entry.id) entry else it } else listOf(entry) + st.downloads
            st.copy(downloads = list)
        }
        val now = SystemClock.elapsedRealtime()
        val transition = previous == null || previous.paused != entry.paused ||
            previous.completed != entry.completed || previous.failedMessage != entry.failedMessage
        val running = !entry.paused && !entry.completed && entry.failedMessage == null
        if (!running) downloadCheckpointAt.remove(entry.id)
        val lastCheckpoint = downloadCheckpointAt[entry.id]
        if (transition || (running && (lastCheckpoint == null || now - lastCheckpoint >= 15_000L))) {
            if (running) downloadCheckpointAt[entry.id] = now
            persistActiveProfile()
        }
    }

    // Bookmarks
    fun addOrUpdateBookmark(title: String, url: String, folder: String, tagsCsv: String, note: String, pinnedOnNewTab: Boolean, existingId: String? = null) {
        val tags = tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val entry = BookmarkEntry(
            id = existingId ?: "bm-${System.currentTimeMillis()}",
            title = title.ifBlank { url },
            url = url.trim(),
            folder = folder.ifBlank { "Общее" },
            tags = tags,
            note = note.trim(),
            pinnedOnNewTab = pinnedOnNewTab,
        )
        _uiState.update { st ->
            val list = if (existingId != null) st.bookmarks.map { if (it.id == existingId) entry else it } else listOf(entry) + st.bookmarks
            st.copy(bookmarks = list, statusBanner = "Закладка сохранена")
        }
        persistActiveProfile()
    }

    fun moveBookmarksToFolder(ids: Set<String>, targetFolder: String) {
        if (ids.isEmpty() || targetFolder.isBlank()) return
        _uiState.update { st ->
            st.copy(bookmarks = st.bookmarks.map { if (it.id in ids) it.copy(folder = targetFolder.trim()) else it })
        }
        persistActiveProfile()
    }

    fun deleteBookmarks(ids: Set<String>) {
        _uiState.update { st ->
            st.copy(
                deletedBookmarksBackup = st.bookmarks,
                bookmarks = st.bookmarks.filterNot { it.id in ids },
                undoBanner = UndoBannerState("Выбранные закладки удалены", "Вернуть", "undo-bookmarks"),
            )
        }
        persistActiveProfile()
    }

    fun exportBookmarksHtml(): String {
        val native = _uiState.value.bookmarks.map {
            NativeBookmarkDto(it.id, it.title, it.url, it.folder, it.tags, it.note, it.createdAtMs)
        }
        return RustBridge.exportBookmarks(native)
    }

    fun importBookmarksHtml(html: String) {
        val imported = RustBridge.importBookmarks(html)
        if (imported.isEmpty()) return
        val mapped = imported.map {
            BookmarkEntry(
                id = "bm-${System.currentTimeMillis()}-${it.url.hashCode()}",
                title = it.title,
                url = it.url,
                folder = it.folder,
                tags = it.tags,
                note = it.note,
                createdAtMs = it.createdAtMs,
            )
        }
        _uiState.update { st ->
            st.copy(
                bookmarks = mapped + st.bookmarks,
                statusBanner = "Импортировано закладок: ${mapped.size}"
            )
        }
        persistActiveProfile()
    }

    // Reading List offline
    fun saveActivePageToReadingList() {
        val tab = _uiState.value.activeTab
        val progress = beginArchive(tab)
        viewModelScope.launch {
            try {
                val item = withContext(Dispatchers.IO) {
                    val snapshot = captureOfflinePage(tab, progress.id)
                    updateArchive(progress, "Запись офлайн-копии", 0.90f)
                    val id = "rl-${UUID.randomUUID()}"
                    val file = OfflinePageFiles.write(
                        File(repo.archivesDirectory(), "snapshot-$id.html"), snapshot.getString("htmlSnapshot")
                    )
                    val plain = snapshot.optString("excerpt")
                    ReadingListEntry(
                        id = id,
                        url = tab.offlineSourceUrl ?: tab.url,
                        title = snapshot.optString("title").ifBlank { tab.title },
                        excerpt = plain.take(220),
                        offlineHtmlPath = file.absolutePath,
                        offlineText = plain,
                        offlineSizeKb = (file.length() / 1024).toInt().coerceAtLeast(1),
                    ) to snapshot.optInt("skippedResources")
                }
                if (_uiState.value.activeProfileId != tab.profileId) return@launch
                _uiState.update {
                    it.copy(
                        readingList = listOf(item.first) + it.readingList,
                        statusBanner = if (item.second == 0) "Сохранено в «Офлайн»" else "Копия сохранена · пропущено ресурсов: ${item.second}",
                    )
                }
                persistActiveProfile()
                updateArchive(progress, "Готово", 1f)
                kotlinx.coroutines.delay(900L)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { if (it.activeProfileId == tab.profileId) it.copy(statusBanner = e.message ?: "Не удалось сохранить страницу") else it }
            } finally {
                finishArchive(progress)
            }
        }
    }

    fun updateReadingProgress(id: String, scrollPct: Int, completed: Boolean? = null, scrollY: Int? = null) {
        _uiState.update { st ->
            st.copy(readingList = st.readingList.map {
                if (it.id == id) {
                    it.copy(
                        savedScrollPct = scrollPct.coerceIn(0, 100),
                        savedScrollY = scrollY ?: it.savedScrollY,
                        completed = completed ?: (scrollPct >= 95 || it.completed),
                    )
                } else it
            })
        }
        scheduleDebouncedPersist()
    }

    fun exportOfflineReadingToUri(item: ReadingListEntry, destUri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val htmlFile = File(item.offlineHtmlPath)
                ctx.contentResolver.openOutputStream(destUri)?.use { out ->
                    OfflinePageFiles.exportReadingHtmlAsZip(htmlFile, item.title, item.url, item.savedScrollPct, out)
                } ?: error("Не удалось открыть файл для записи")
            }
            withContext(Dispatchers.Main) {
                _uiState.update {
                    it.copy(
                        statusBanner = if (result.isSuccess) {
                            "Архив «${item.title}» экспортирован"
                        } else {
                            result.exceptionOrNull()?.message ?: "Не удалось экспортировать архив"
                        }
                    )
                }
            }
        }
    }

    fun shareOfflineReadingArchive(item: ReadingListEntry) {
        val ctx = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val zipFile = runCatching {
                val htmlFile = File(item.offlineHtmlPath)
                val exportsDir = File(ctx.filesDir, "exports").apply { mkdirs() }
                val safe = item.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(36).ifBlank { "offline_page" }
                val outFile = File(exportsDir, "${safe}.zip")
                outFile.outputStream().use { out ->
                    OfflinePageFiles.exportReadingHtmlAsZip(htmlFile, item.title, item.url, item.savedScrollPct, out)
                }
                outFile
            }.getOrNull()
            withContext(Dispatchers.Main) {
                if (zipFile != null && zipFile.isFile) {
                    geckoEngine.shareLocalFile(zipFile, "application/zip", item.title)
                } else {
                    _uiState.update { it.copy(statusBanner = "Не удалось подготовить ZIP-архив") }
                }
            }
        }
    }

    fun unpinBookmarkFromHome(bookmarkId: String) {
        _uiState.update { st ->
            st.copy(
                bookmarks = st.bookmarks.map { if (it.id == bookmarkId) it.copy(pinnedOnNewTab = false) else it },
                statusBanner = "Сайт убран с домашней страницы",
            )
        }
        persistActiveProfile()
    }

    fun dismissContinueReadingItem(offlineId: String? = null, tabId: String? = null) {
        if (!offlineId.isNullOrBlank()) {
            removeReadingItem(offlineId)
            _uiState.update { it.copy(statusBanner = "Запись убрана из списка чтения") }
        } else if (!tabId.isNullOrBlank()) {
            closeTab(tabId, offerUndo = true)
        }
    }

    fun dismissClosedTabRecord(tabId: String) {
        _uiState.update { st ->
            st.copy(closedTabs = st.closedTabs.filterNot { it.tab.id == tabId })
        }
        persistActiveProfile()
    }

    fun restoreClosedTabById(tabId: String) {
        val st = _uiState.value
        val record = st.closedTabs.firstOrNull { it.tab.id == tabId } ?: return
        prepareRestoredOffline(record.tab, st.readingList)
        _uiState.update {
            it.copy(
                tabs = listOf(record.tab) + it.tabs,
                closedTabs = it.closedTabs.filterNot { c -> c.tab.id == tabId },
                activeTabId = record.tab.id,
                addressInput = record.tab.url,
                showNewTabHome = false,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
            )
        }
        persistActiveProfile()
    }

    fun openCleanLinkPreview(url: String, title: String = "") {
        val clean = RustBridge.cleanUrl(url)
        _uiState.update {
            it.copy(
                cleanLinkPreview = CleanLinkPreviewState(
                    originalUrl = url,
                    cleanUrl = clean.cleanUrl.ifBlank { url },
                    removedParams = clean.removedParams,
                    title = title,
                )
            )
        }
    }

    fun dismissCleanLinkPreview() {
        _uiState.update { it.copy(cleanLinkPreview = null) }
    }

    fun copyCleanLink(url: String, stripTracking: Boolean = true) {
        val target = if (stripTracking) RustBridge.cleanUrl(url).cleanUrl.ifBlank { url } else url
        geckoEngine.copyToClipboard("Ссылка", target)
        _uiState.update {
            it.copy(
                cleanLinkPreview = null,
                statusBanner = if (stripTracking) "Очищенная ссылка скопирована" else "Ссылка скопирована",
            )
        }
    }

    fun shareDownloadedFile(item: DownloadTaskEntry) {
        val file = File(item.localPath)
        if (!file.isFile) {
            _uiState.update { it.copy(statusBanner = "Файл не найден: ${item.filename}") }
            return
        }
        val mime = app.mbrowser.ui.screens.mimeTypeForFilename(item.filename)
        geckoEngine.shareLocalFile(file, mime, item.filename)
    }

    fun removeReadingItem(id: String) {
        _uiState.update { st -> st.copy(readingList = st.readingList.filterNot { it.id == id }) }
        persistActiveProfile()
    }

    // History
    fun deleteHistoryItem(id: String) = deleteHistoryItems(setOf(id))

    fun deleteHistoryItems(ids: Set<String>) {
        _uiState.update { it.copy(history = it.history.filterNot { entry -> entry.id in ids }) }
        persistActiveProfile()
    }

    fun shareHistoryItems(ids: Set<String>) {
        val urls = _uiState.value.history.filter { it.id in ids }.map { it.url }.distinct()
        if (urls.isNotEmpty()) geckoEngine.shareLink("Ссылки из истории MBrowser", urls.joinToString("\n"))
    }

    fun clearHistory() {
        _uiState.update { it.copy(history = emptyList(), statusBanner = "История очищена") }
        persistActiveProfile()
    }

    fun clearHistoryByPeriod(period: String) {
        val now = System.currentTimeMillis()
        val cutoff = when (period) {
            "Последний час" -> now - 3600_000L
            "Сегодня" -> {
                val cal = java.util.Calendar.getInstance()
                cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
                cal.set(java.util.Calendar.MINUTE, 0)
                cal.set(java.util.Calendar.SECOND, 0)
                cal.set(java.util.Calendar.MILLISECOND, 0)
                cal.timeInMillis
            }
            else -> 0L
        }
        _uiState.update { st ->
            val next = if (cutoff == 0L) emptyList() else st.history.filter { it.visitedAtMs < cutoff }
            st.copy(history = next, statusBanner = "История за период «$period» очищена")
        }
        persistActiveProfile()
    }

    // Undo Banner & Toast
    fun performUndo() {
        val banner = _uiState.value.undoBanner ?: return
        when (banner.undoType) {
            "undo-tab" -> restoreLastClosedTab()
            "undo-bookmarks" -> {
                _uiState.update { st ->
                    val restored = st.deletedBookmarksBackup
                    if (restored.isEmpty()) st.copy(undoBanner = null)
                    else st.copy(bookmarks = restored, deletedBookmarksBackup = emptyList(), undoBanner = null, statusBanner = "Закладки восстановлены")
                }
                persistActiveProfile()
            }
            "undo-password" -> {
                val pwdId = lastUndoSavedPasswordId
                lastUndoSavedPasswordId = null
                _uiState.update { it.copy(undoBanner = null) }
                if (!pwdId.isNullOrBlank()) {
                    deletePassword(pwdId)
                }
            }
            else -> dismissUndoBanner()
        }
    }

    fun dismissUndoBanner() {
        _uiState.update { it.copy(undoBanner = null) }
    }

    // Passwords
    private fun handleCapturedCredentials(host: String, username: String, password: String) {
        val st = _uiState.value
        if (st.activeTab.incognito || password.isEmpty()) return
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        if (normalizedHost.isEmpty()) return
        val profileId = st.activeProfileId
        viewModelScope.launch {
            var changed = false
            var savedId: String? = null
            val updated = withContext(Dispatchers.IO) {
                repo.updatePasswords(profileId) { existing ->
                    val exact = existing.firstOrNull {
                        it.domain.equals(normalizedHost, ignoreCase = true) &&
                            it.username.equals(username, ignoreCase = true)
                    }
                    if (exact != null) {
                        if (exact.password == password) {
                            existing
                        } else {
                            changed = true
                            savedId = exact.id
                            existing.map { if (it.id == exact.id) it.copy(password = password) else it }
                        }
                    } else {
                        changed = true
                        val newEntry = PasswordVaultEntry(
                            id = "pwd-${System.currentTimeMillis()}",
                            domain = normalizedHost,
                            username = username,
                            password = password,
                            note = "Сохранено автоматически",
                        )
                        savedId = newEntry.id
                        listOf(newEntry) + existing
                    }
                }
            }
            if (changed && _uiState.value.activeProfileId == profileId) {
                lastUndoSavedPasswordId = savedId
                _uiState.update { cur ->
                    cur.copy(
                        passwords = updated,
                        undoBanner = UndoBannerState("Пароль для $normalizedHost сохранён", "Отменить", "undo-password"),
                    )
                }
            }
        }
    }

    fun savePassword(domain: String, username: String, password: String, note: String, existingId: String? = null) {
        val profileId = _uiState.value.activeProfileId
        val entry = PasswordVaultEntry(
            id = existingId ?: "pwd-${System.currentTimeMillis()}",
            domain = domain.trim().lowercase(),
            username = username.trim(),
            password = password,
            note = note.trim(),
        )
        viewModelScope.launch {
            val passwords = withContext(Dispatchers.IO) {
                repo.updatePasswords(profileId) { existing ->
                    if (existingId == null) listOf(entry) + existing
                    else existing.map { if (it.id == existingId) entry else it }
                }
            }
            if (_uiState.value.activeProfileId == profileId) {
                _uiState.update { it.copy(passwords = passwords, statusBanner = "Пароль сохранён в зашифрованное хранилище") }
            }
        }
    }

    fun deletePassword(id: String) {
        val profileId = _uiState.value.activeProfileId
        viewModelScope.launch {
            val passwords = withContext(Dispatchers.IO) {
                repo.updatePasswords(profileId) { entries -> entries.filterNot { it.id == id } }
            }
            if (_uiState.value.activeProfileId == profileId) {
                _uiState.update { it.copy(passwords = passwords) }
            }
        }
    }

    fun autofillPassword(entry: PasswordVaultEntry, forceMismatch: Boolean = false) {
        val activeUrl = _uiState.value.activeTab.url
        val activeHost = runCatching { Uri.parse(activeUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val domainMatches = entry.domain.isBlank() ||
            activeHost == entry.domain ||
            activeHost.endsWith(".${entry.domain}") ||
            entry.domain.endsWith(".$activeHost")
        if (!forceMismatch && activeHost.isNotBlank() && !domainMatches) {
            _uiState.update {
                it.copy(statusBanner = "Домен страницы ($activeHost) не совпадает с ${entry.domain}")
            }
            return
        }
        geckoEngine.sendTabCommand("autofill", _uiState.value.activeTabId) {
            put("username", entry.username)
            put("password", entry.password)
        }
        _uiState.update { it.copy(statusBanner = "Данные для ${entry.domain} подставлены") }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    // Developer Tools: Logs (zero private/secret leak), Local Stress Test, Diagnostics
    fun logAppEvent(
        source: String,
        level: String,
        message: String,
        details: Map<String, String> = emptyMap(),
    ) {
        if (_uiState.value.activeTab.incognito) return
        val safeDetails = details.filterKeys { k ->
            val low = k.lowercase()
            !low.contains("key") && !low.contains("password") && !low.contains("token") && !low.contains("secret")
        }
        val entry = AppLogEntry(
            id = "ev-${++appLogCounter}",
            timestampMs = System.currentTimeMillis(),
            source = source,
            level = level,
            message = message,
            details = safeDetails,
        )
        _uiState.update { st ->
            st.copy(appLogs = (listOf(entry) + st.appLogs).take(500))
        }
    }

    fun clearAppLogs() {
        _uiState.update { it.copy(appLogs = emptyList(), statusBanner = "Журнал приложения очищен") }
    }

    fun exportAppLogsTxt(events: List<AppLogEntry>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val header = listOf(
            "MBrowser · Журнал приложения · ${fmt.format(Date())}",
            "Записей: ${events.size}",
        )
        val lines = events.map { ev ->
            "${fmt.format(Date(ev.timestampMs))}\t${ev.level}\t${ev.source}\t${ev.id}\t${ev.message}\t${ev.details}"
        }
        return (header + lines).joinToString("\n") + "\n"
    }

    fun exportAppLogsJson(events: List<AppLogEntry>): String {
        val rows = events.joinToString(",\n    ") { ev ->
            val detailsJson = ev.details.entries.joinToString(", ") { (k, v) ->
                "${RustBridge.json.encodeToString(k)}: ${RustBridge.json.encodeToString(v)}"
            }
            """{"id": ${RustBridge.json.encodeToString(ev.id)}, "timestampMs": ${ev.timestampMs}, "level": ${RustBridge.json.encodeToString(ev.level)}, "source": ${RustBridge.json.encodeToString(ev.source)}, "message": ${RustBridge.json.encodeToString(ev.message)}, "details": {$detailsJson}}"""
        }
        return """
            {
              "application": "MBrowser",
              "version": "1.0.0",
              "generatedAtMs": ${System.currentTimeMillis()},
              "count": ${events.size},
              "events": [
                $rows
              ]
            }
        """.trimIndent()
    }

    fun startStressTest(scenario: String, load: String, rounds: Int) {
        if (_uiState.value.stressRunning) return
        val safeRounds = rounds.coerceIn(1, 240)
        val opsPerRound = if (load == "Высокая") 200 else 50
        _uiState.update { it.copy(stressRunning = true, stressProgress = 0f, stressResult = null) }
        logAppEvent("Стресс-тест", "INFO", "Запущена локальная нагрузка", mapOf("scenario" to scenario, "load" to load, "rounds" to safeRounds.toString()))

        stressJob = viewModelScope.launch(Dispatchers.Default) {
            val samples = mutableListOf<Double>()
            var errors = 0
            val startedAt = System.nanoTime()
            var stopped = false

            for (i in 0 until safeRounds) {
                if (!isActive) {
                    stopped = true
                    break
                }
                val t0 = System.nanoTime()
                runCatching {
                    val mode = if (scenario == "Смешанный") listOf("Фильтр AdGuard/uBlock", "Очистка ссылок", "Бенчмарк моделей", "Кэш-индекс")[i % 4] else scenario
                    repeat(opsPerRound) { j ->
                        when (mode) {
                            "Фильтр AdGuard/uBlock" -> RustBridge.checkAdblock("https://metrics.example.com/pixel?i=$j", "https://atlas.example/", "script")
                            "Очистка ссылок" -> RustBridge.cleanUrl("https://atlas.example/article?utm_source=test&fbclid=$j&page=1")
                            "Бенчмарк моделей" -> RustBridge.lookupBenchmarks("gemini-2.5-flash", "llm")
                            else -> RustBridge.cacheStats()
                        }
                    }
                }.onFailure { errors++ }
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
                samples.add(elapsedMs)
                if ((i + 1) % 4 == 0 || i + 1 == safeRounds) {
                    _uiState.update { it.copy(stressProgress = (i + 1).toFloat() / safeRounds.toFloat()) }
                }
            }

            val totalElapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            val sorted = samples.sorted()
            val avg = if (sorted.isEmpty()) 0.0 else sorted.average()
            val p95 = if (sorted.isEmpty()) 0.0 else sorted[(ceil(sorted.size * 0.95).toInt() - 1).coerceIn(0, sorted.lastIndex)]
            val max = sorted.lastOrNull() ?: 0.0
            val result = StressRunResult(
                scenario = scenario,
                load = load,
                rounds = safeRounds,
                completedOps = samples.size * opsPerRound,
                avgMs = avg,
                p95Ms = p95,
                maxMs = max,
                elapsedMs = totalElapsedMs,
                errors = errors,
                stoppedEarly = stopped,
                finishedAtMs = System.currentTimeMillis(),
            )
            _uiState.update { it.copy(stressRunning = false, stressResult = result, statusBanner = if (stopped) "Стресс-тест остановлен" else "Стресс-тест завершён") }
            logAppEvent("Стресс-тест", if (errors > 0) "WARN" else "INFO", if (stopped) "Тест остановлен" else "Тест завершён", mapOf("ops" to result.completedOps.toString(), "errors" to errors.toString()))
        }
    }

    fun stopStressTest() {
        stressJob?.cancel()
        stressJob = null
    }

    fun buildStressReportJson(): String? {
        val r = _uiState.value.stressResult ?: return null
        return """
            {
              "scenario": ${RustBridge.json.encodeToString(r.scenario)},
              "load": ${RustBridge.json.encodeToString(r.load)},
              "rounds": ${r.rounds},
              "completedOps": ${r.completedOps},
              "avgMs": ${String.format(Locale.US, "%.2f", r.avgMs)},
              "p95Ms": ${String.format(Locale.US, "%.2f", r.p95Ms)},
              "maxMs": ${String.format(Locale.US, "%.2f", r.maxMs)},
              "elapsedMs": ${r.elapsedMs},
              "errors": ${r.errors},
              "stoppedEarly": ${r.stoppedEarly},
              "finishedAtMs": ${r.finishedAtMs}
            }
        """.trimIndent()
    }

    fun runDiagnosticsChecks() {
        viewModelScope.launch(Dispatchers.Default) {
            val rustOk = RustBridge.isNativeLoaded && RustBridge.cleanUrl("https://a.example/?utm_source=x").cleanUrl == "https://a.example/"
            val cacheDir = File(repo.cacheDirectoryPath(_uiState.value.activeProfileId))
            val cacheOk = cacheDir.exists() && cacheDir.canWrite()
            val geckoOk = runCatching { geckoEngine.runtime; true }.getOrDefault(false)
            val utf8Ok = "Проверка UTF-8 · MBrowser".toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == "Проверка UTF-8 · MBrowser"

            val checks = listOf(
                DiagnosticCheckItem("rust", "Ядро Rust JNI и очистка URL", rustOk, if (rustOk) "libmbrowser_core загружена" else "Работает Kotlin fallback"),
                DiagnosticCheckItem("cache", "Доступ к каталогу кэша", cacheOk, cacheDir.absolutePath),
                DiagnosticCheckItem("gecko", "Движок Mozilla GeckoView 161", geckoOk, if (geckoOk) "Runtime инициализирован" else "Не инициализирован"),
                DiagnosticCheckItem("utf8", "Кодировка UTF-8 и снимки JSON", utf8Ok, "Проверка сериализации"),
            )
            _uiState.update {
                it.copy(
                    diagnosticChecks = checks,
                    statusBanner = "Проверки пройдены: ${checks.count { c -> c.passed }} из ${checks.size}"
                )
            }
            logAppEvent("Диагностика", "INFO", "Самопроверка выполнена", mapOf("passed" to "${checks.count { c -> c.passed }}/${checks.size}"))
        }
    }

    fun buildDiagnosticsSnapshotJson(): String {
        val st = _uiState.value
        val checksJson = st.diagnosticChecks.joinToString(",\n    ") { c ->
            """{"id": ${RustBridge.json.encodeToString(c.id)}, "title": ${RustBridge.json.encodeToString(c.title)}, "passed": ${c.passed}}"""
        }
        return """
            {
              "application": "MBrowser",
              "version": "1.0.0",
              "generatedAtMs": ${System.currentTimeMillis()},
              "android": {
                "sdkInt": ${Build.VERSION.SDK_INT},
                "model": ${RustBridge.json.encodeToString(Build.MODEL)},
                "abis": ${RustBridge.json.encodeToString(Build.SUPPORTED_ABIS.joinToString(", "))}
              },
              "engines": {
                "geckoView": "161.0.20261118180411",
                "rustNativeLoaded": ${RustBridge.isNativeLoaded}
              },
              "session": {
                "tabs": ${st.tabs.size},
                "aiModels": ${st.aiModels.size},
                "aiLogs": ${st.aiLogs.size},
                "appEvents": ${st.appLogs.size}
              },
              "checks": [
                $checksJson
              ]
            }
        """.trimIndent()
    }

    fun openOcrSettings() {
        _uiState.update { it.copy(showOcrSettingsSheet = true) }
    }

    fun closeOcrSettings() {
        _uiState.update { it.copy(showOcrSettingsSheet = false) }
    }

    fun updateOcrSettings(next: OcrSettings) {
        ocrManager.clearCache()
        _uiState.update { it.copy(ocrSettings = next) }
        persistActiveProfile()
    }

    fun notifyStatus(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
    }

    fun resolveOcrJavaProxy(): Proxy {
        val st = _uiState.value
        val tab = st.activeTab
        val proxy = resolveEffectiveProxyForUrl("https://huggingface.co", tab.incognito) ?: return Proxy.NO_PROXY
        return Proxy(
            if (proxy.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress(proxy.host, proxy.port),
        )
    }

    fun resolveOcrVisionFallback(): XiaomiOcrEngine.EndpointConfig? {
        val st = _uiState.value
        val (visionRt, _) = resolveFeatureModels(AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION)
        val rt = visionRt ?: resolveFeatureModels(AiRoutingFeature.AGENT).first?.takeIf { it.model.supportsVision } ?: return null
        val p = when (rt.effectiveProxyProfileId) {
            "direct" -> null
            "global" -> st.proxyProfiles.firstOrNull { it.id == st.globalProxyId }
            else -> st.proxyProfiles.firstOrNull { it.id == rt.effectiveProxyProfileId }
        }
        val javaProxy = p?.let {
            Proxy(if (it.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP, InetSocketAddress(it.host, it.port))
        } ?: Proxy.NO_PROXY
        return XiaomiOcrEngine.EndpointConfig(
            baseUrl = rt.effectiveBaseUrl,
            modelName = rt.model.modelId,
            apiKey = rt.effectiveSecretKey,
            proxy = javaProxy,
        )
    }

    suspend fun translateSnippetQuick(text: String): Result<String> = translateSnippetQuick(text, useCache = true)

    private suspend fun translateSnippetQuick(text: String, useCache: Boolean): Result<String> = withContext(Dispatchers.IO) {
        val state = _uiState.value
        val settings = state.translationSettings
        val engine = settings.engine(false)
        if (engine != TranslationEngineKind.LEGACY) {
            return@withContext translationResult {
                val tab = state.activeTab
                val clean = text.trim().takeIf(String::isNotEmpty) ?: error("Пустой фрагмент")
                val cache = pageTranslationCache.pageKey(
                    tab.profileId, "translation-selection", "selection", tab.targetLanguage,
                    tab.id.takeIf { tab.incognito },
                )
                val model = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
                translationEngine.translate(
                    listOf(TranslationBlock("selection", clean)), tab.targetLanguage, engine, settings, cache,
                    model?.let(::resolvedToDtoJson), useCache = useCache, onLogs = { saveTranslationLogs(tab, it) },
                ).blocks.single().translatedText
            }
        }
        runCatching {
            val clean = text.trim()
            check(clean.isNotEmpty()) { "Пустой фрагмент" }
            val (llm, fallback) = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
            val (decision, _) = resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
            checkNotNull(llm) { "Добавьте LLM модель в разделе «Модели ИИ»" }
            val st = _uiState.value
            val cfg = st.concurrencySettings
            val tab = st.activeTab
            val payload = """
                {
                  "blocks": [{"id": "ocr-0", "text": ${RustBridge.json.encodeToString(clean)}}],
                  "targetLanguage": ${RustBridge.json.encodeToString(tab.targetLanguage)},
                  "primaryModel": ${resolvedToDtoJson(llm)},
                  "fallbackModel": ${if (cfg.enableFallbackModel && fallback != null) resolvedToDtoJson(fallback) else "null"},
                  "decisionModel": ${decision?.let(::resolvedToDtoJson) ?: "null"},
                  "useDecisionGate": ${cfg.enableDecisionModelOptimization},
                  "minChars": ${cfg.textChunkMinChars},
                  "maxChars": ${cfg.textChunkMaxChars},
                  "maxParallel": 1,
                  "maxRetries": ${cfg.maxRetries}
                }
            """.trimIndent()
            val resp = RustBridge.translateChunks(payload)
            if (resp.logs.isNotEmpty()) {
                _uiState.update { cur ->
                    cur.copy(aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + cur.aiLogs).take(250))
                }
                persistActiveProfile()
            }
            resp.blocks.firstOrNull()?.translatedText?.takeIf { it.isNotBlank() }
                ?: error("Не удалось получить перевод фрагмента")
        }
    }

    fun openAgentWithSnippet(prompt: String) {
        _uiState.update {
            it.copy(
                localDocument = null,
                localMedia = null,
                agentDraftSeed = prompt,
                showAgentSheet = true,
            )
        }
    }

    suspend fun saveEditedPhotoBytesToGalleryAndDownloads(
        filename: String,
        bytes: ByteArray,
        mimeType: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanName = filename.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").ifBlank { "photo.jpg" }
            val destFile = File(repo.downloadsDirectory(), cleanName)
            destFile.parentFile?.mkdirs()
            destFile.writeBytes(bytes)
            saveBytesToPublicGallery(cleanName, mimeType, bytes)

            val incognito = _uiState.value.activeTab.incognito
            val entry = DownloadTaskEntry(
                id = "dl-${UUID.randomUUID()}",
                filename = cleanName,
                sourceUrl = "local://photo-editor/$cleanName",
                localPath = destFile.absolutePath,
                kind = "image",
                totalBytes = bytes.size.toLong(),
                downloadedBytes = bytes.size.toLong(),
                completed = true,
                notificationPrivate = incognito,
            )
            upsertDownload(entry)
            "Изображение сохранено в Галерею и Загрузки"
        }
    }

    fun openActiveWebPdfInViewer() {
        val tab = _uiState.value.activeTab
        val rawName = Uri.parse(tab.url).lastPathSegment?.takeIf { it.endsWith(".pdf", true) }
            ?: "${tab.title.replace(Regex("[^a-zA-Z0-9а-яА-Я._-]"), "_").ifBlank { "document" }}.pdf"
        val outFile = File(getApplication<Application>().cacheDir, "web_pdfs/${tab.id}_${System.currentTimeMillis()}.pdf")
        _uiState.update { it.copy(statusBanner = "Подготовка PDF для просмотра и OCR...") }
        geckoEngine.saveActivePdfToFile(tab.id, outFile) { res ->
            res.onSuccess { saved ->
                _uiState.update {
                    it.copy(
                        statusBanner = null,
                        localDocument = LocalDocumentSource(name = rawName, path = saved.absolutePath),
                    )
                }
            }.onFailure {
                viewModelScope.launch(Dispatchers.IO) {
                    val fetched = if (tab.url.startsWith("http", true)) {
                        runCatching { fetchBytesWithProxy(tab.url, tab.incognito)?.first }.getOrNull()
                    } else null
                    if (fetched != null && fetched.isNotEmpty()) {
                        outFile.parentFile?.mkdirs()
                        outFile.writeBytes(fetched)
                        _uiState.update {
                            it.copy(
                                statusBanner = null,
                                localDocument = LocalDocumentSource(name = rawName, path = outFile.absolutePath),
                            )
                        }
                    } else {
                        _uiState.update { it.copy(statusBanner = "Не удалось открыть веб-PDF во встроенном просмотрщике") }
                    }
                }
            }
        }
    }
}
