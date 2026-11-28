package app.mbrowser.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.mbrowser.data.*
import app.mbrowser.engine.ArchiveWorkInput
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.PageArchiveWorker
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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
    val isArchiving: Boolean = false,
    val showNewTabHome: Boolean = true,
    val pointImageContext: PointImageContextState? = null,
    val pointLinkContext: PointLinkContextState? = null,
    val pointTextState: PointTextTranslationState? = null,
    val audioTranscriptState: AudioTranscriptState? = null,
    val pendingWebFilePrompt: MBrowserGeckoEngine.WebFilePromptRequest? = null,
    val pendingMediaPermission: MBrowserGeckoEngine.MediaPermissionRequest? = null,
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
    private val downloadManager by lazy { DownloadManagerEngine(
        scope = viewModelScope,
        downloadsDir = repo.downloadsDirectory(),
        onUpdate = { updated -> upsertDownload(updated) }
    ) }

    private val _uiState = MutableStateFlow(MBrowserUiState())
    val uiState: StateFlow<MBrowserUiState> = _uiState.asStateFlow()

    private val pointTextCache = mutableMapOf<String, String>()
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
    private val pageTranslationCache = PageTranslationCache()
    private val siteImageCacheSemaphore = Semaphore(3)
    private var activeTranslationJob: Job? = null
    private var stressJob: Job? = null
    private var debouncedPersistJob: Job? = null
    private val sessionStateSaveJobs = mutableMapOf<String, Job>()
    private var appLogCounter = 0L

    private val _ready = MutableStateFlow(false)
    val ready = _ready.asStateFlow()
    private var pendingStartupUrl: String? = null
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
        val (profiles, activeProf, profileState, activeTab, offlineFile, sessionState) = withContext(Dispatchers.IO) {
            val profiles = repo.loadProfiles().ifEmpty { DefaultData.defaultProfiles }
            val activeProfId = runCatching { repo.loadActiveProfileId() }.getOrDefault(profiles.first().id)
            val activeProf = profiles.firstOrNull { it.id == activeProfId } ?: profiles.first()
            val profileState = repo.loadProfileState(activeProf)

            RustBridge.initKernel(
                adguardRules = DefaultData.defaultAdGuardRules + profileState.adBlockConfig.customRules,
                ublockRules = DefaultData.defaultUBlockRules,
                adguardEnabled = profileState.adBlockConfig.adGuardEnabled,
                ublockEnabled = profileState.adBlockConfig.uBlockEnabled,
                maxCacheBytes = profileState.concurrencySettings.maxCacheBudgetMb.toLong() * 1024L * 1024L,
                perSiteQuotaBytes = profileState.concurrencySettings.perSiteQuotaMb.toLong() * 1024L * 1024L,
                cacheDir = repo.cacheDirectoryPath(),
            )

            val tab = profileState.tabs.firstOrNull { it.id == profileState.activeTabId }
                ?: profileState.tabs.first()
            val sessionState = if (!tab.isOffline && tab.title != "Новая вкладка") {
                repo.loadTabSessionState(activeProf.id, tab.id)
            } else null
            StartupProfile(profiles, activeProf, profileState, tab, restoredOfflineFile(tab, profileState.readingList), sessionState)
        }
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
            agentConversations = profileState.agentConversations,
            activeAgentConversationId = profileState.activeConversationId,
            siteCachedImageHosts = profileState.siteCachedImageHosts,
        )

        appliedAdBlockRules = adBlockRules(_uiState.value.adBlockConfig)
        logAppEvent("Интерфейс", "INFO", "Сессия браузера запущена", mapOf("profile" to activeProf.name))
        syncEngineConfig()
        _ready.value = true
        pendingStartupUrl?.let { url ->
            pendingStartupUrl = null
            navigateToInput(url)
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
    }

    private fun bumpSessionVersion(tabId: String) {
        _uiState.update { st ->
            st.copy(sessionVersions = st.sessionVersions + (tabId to (st.sessionVersions[tabId] ?: 0) + 1))
        }
    }

    fun onAppForegrounded() {
        if (!_ready.value) return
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
                if (stalledLoad != null && System.currentTimeMillis() - stalledLoad.startedAtMs > 8_000L) {
                    geckoEngine.loadUrl(
                        tabId = tab.id,
                        url = stalledLoad.targetUrl,
                        replaceHistory = false,
                        tabHint = tab,
                        fingerprintHint = st.fingerprintConfig,
                    )
                }
            }
        }
    }

    fun onAppBackgrounded() {
        if (!_ready.value) return
        debouncedPersistJob?.cancel()
        persistActiveProfile()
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

    private fun wireEngineCallbacks() {
        geckoEngine.onAdsBlocked = { events, count ->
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
        geckoEngine.onPageStarted = { tabId, url ->
            beginOrUpdatePageLoad(tabId, url, "Установка соединения", "Запрос ресурса: $url")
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
                    addressInput = if (active && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR && !st.showNewTabHome) nextUrl else st.addressInput,
                )
            }
            scheduleDebouncedPersist()
        }
        geckoEngine.onFirstPaint = { tabId ->
            finishPageLoad(tabId, "FirstContentfulPaint")
        }
        geckoEngine.onPageLoaded = { tabId ->
            finishPageLoad(tabId, "PageStop")
            val tab = _uiState.value.tabs.firstOrNull { it.id == tabId }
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
                    sessionStateSaveJobs.remove(tabId)?.cancel()
                    sessionStateSaveJobs[tabId] = viewModelScope.launch(Dispatchers.IO) {
                        delay(350L)
                        repo.saveTabSessionState(profileId, tabId, serialized)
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
        geckoEngine.onPageScrollDirection = { tabId, direction, _ ->
            _uiState.update { st ->
                val tab = st.activeTab
                if (tab.id != tabId) return@update st
                val canAutoHide = st.activeScreen == MBrowserScreen.BROWSER &&
                    !st.showNewTabHome && !tab.readerMode && !tab.isOffline && tab.lastLoadError == null &&
                    !tab.sleeping && !tab.frozen && !st.showAgentSheet && st.activePageLoad == null
                val hide = canAutoHide && when (direction) {
                    "down" -> true
                    "up", "top" -> false
                    else -> st.chromeHidden
                }
                if (hide == st.chromeHidden) st else st.copy(chromeHidden = hide)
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
        geckoEngine.onLookupCachedImages = { tabId, documentId, documentUrl, images ->
            handleLookupCachedImages(tabId, documentId, documentUrl, images)
        }
        geckoEngine.onPageImagesObserved = { tabId, documentId, documentUrl, images ->
            handlePageImagesObserved(tabId, documentId, documentUrl, images)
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
    private fun persistActiveProfile() {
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
            agentConversations = st.agentConversations.take(40),
            activeConversationId = st.activeAgentConversationId.takeIf { id -> st.agentConversations.any { it.id == id } },
            siteCachedImageHosts = st.siteCachedImageHosts,
        )
        profileStateWriter.enqueue(st.activeProfileId, snapshot)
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
            )
        }
    }

    fun restoreChrome() {
        _uiState.update { it.copy(chromeHidden = false) }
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
        _uiState.update { it.copy(showAgentSheet = true, showAgentHistory = false, chromeHidden = false) }
    }

    fun closeAgentSheet() {
        _uiState.update { it.copy(showAgentSheet = false, showAgentHistory = false) }
    }

    fun openAgentHistory() {
        _uiState.update { it.copy(showAgentHistory = true) }
    }

    fun closeAgentHistory() {
        _uiState.update { it.copy(showAgentHistory = false) }
    }

    fun startNewAgentConversation() {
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
                        LibrarySubTab.PASSWORDS -> before.copy(passwords = repo.loadPasswords())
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

    fun openExternalUrl(url: String) {
        if (_ready.value) navigateToInput(url) else pendingStartupUrl = url
    }

    fun navigateToInput(raw: String = _uiState.value.addressInput, searchEngineOverride: SearchEngineEntry? = null) {
        val st = _uiState.value
        val normalized = normalizeUrl(raw, searchEngineOverride ?: st.activeSearchEngine)
        navigateToUrl(normalized, replaceHistory = st.activeTab.isOffline)
    }

    fun reloadActivePage() {
        val tab = _uiState.value.activeTab
        if (!tab.isOffline && tab.url.startsWith("http", true)) {
            navigateToUrl(tab.url, replaceHistory = tab.lastLoadError == null)
        }
    }

    private fun navigateToUrl(url: String, replaceHistory: Boolean = false) {
        val state = _uiState.value
        val activeId = state.activeTab.id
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
                pageProgress = 5,
                activeTextSelection = null,
                tabs = st.tabs.map { if (it.id == tab.id) tab else it },
            )
        }
        beginOrUpdatePageLoad(activeId, url, "Подготовка перехода", "Старт перехода → $url")
        geckoEngine.loadUrl(tab.id, url, replaceHistory, tabHint = tab, fingerprintHint = _uiState.value.fingerprintConfig)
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
                addressInput = "",
            )
        }
    }

    fun goHome() = openNewTabHome()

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
                activeTabsCollection = if (incognito) 1 else 0,
            )
        }
        if (!isHome && url.startsWith("http", true)) {
            beginOrUpdatePageLoad(next.id, url, "Открытие новой вкладки", "Новая вкладка → $url")
        }
        syncEngineConfig()
        persistActiveProfile()
    }

    fun selectTab(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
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
            )
        }
        persistActiveProfile()
    }

    fun closeTab(tabId: String, offerUndo: Boolean = true) {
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
        geckoEngine.setTabSuspended(tab.id, nextFrozen)
        _uiState.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(frozen = nextFrozen) else it }) }
        persistActiveProfile()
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
                    conn.connectTimeout = if (imageDocumentUrl != null) 5500 else 9000
                    conn.readTimeout = if (imageDocumentUrl != null) 7000 else 14000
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
                delay(1500)
                val host = Uri.parse(tab.url).host.orEmpty()
                if (host.isBlank() || _uiState.value.tabs.none { it.id == tab.id && it.url == tab.url }) return@launch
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
        persistActiveProfile()
        val profile = _uiState.value.profiles.firstOrNull { it.id == profileId } ?: return
        abortTranslation()
        val loaded = loadLatestProfileState(profile)
        val tabs = loaded.tabs.ifEmpty { DefaultData.initialProfileState(profile).tabs }
        val activeTab = tabs.firstOrNull { it.id == loaded.activeTabId } ?: tabs.first()
        prepareRestoredOffline(activeTab, loaded.readingList)
        _uiState.update { st ->
            st.copy(
                activeProfileId = profile.id,
                tabs = tabs,
                closedTabs = loaded.closedTabs,
                activeTabId = activeTab.id,
                tabGroups = loaded.tabGroups,
                addressInput = activeTab.url,
                bookmarks = loaded.bookmarks,
                readingList = loaded.readingList,
                history = loaded.history,
                downloads = loaded.downloads,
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
        repo.saveProfiles(_uiState.value.profiles, profile.id)
        viewModelScope.launch(Dispatchers.IO) {
            repo.pruneTabSessionStates(profile.id, tabs.map { it.id }.toSet())
        }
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
    }

    fun clearSiteCacheAndData(host: String, clearSiteData: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            pageTranslationCache.clear(host) { RustBridge.cacheClearSite(host) }
            if (clearSiteData) geckoEngine.clearSiteStorage(host)
            val stats = RustBridge.cacheStats()
            _uiState.update {
                it.copy(
                    cacheTotalBytes = stats.totalBytes,
                    siteStorageUsage = stats.sites,
                    statusBanner = if (clearSiteData) "Кэш и данные сайта $host очищены" else "Кэш сайта $host очищен"
                )
            }
        }
    }

    fun clearAllCache() {
        viewModelScope.launch(Dispatchers.IO) {
            pageTranslationCache.clear { RustBridge.cacheClearAll() }
            val stats = RustBridge.cacheStats()
            _uiState.update { it.copy(cacheTotalBytes = stats.totalBytes, siteStorageUsage = stats.sites, statusBanner = "Весь кэш очищен") }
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
        val model = AiModelConfig(
            id = existingId ?: "model-${System.currentTimeMillis()}",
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
                statusBanner = "Модель ${model.modelId} сохранена · бенчмарки подтянуты",
            )
        }
        persistActiveProfile()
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
        _uiState.update { it.copy(isTranslating = false, translationError = null) }
    }

    fun toggleActiveTabTranslationOriginal() {
        val tab = _uiState.value.activeTab
        val showOriginal = !tab.translationShowingOriginal
        viewModelScope.launch {
            val result = geckoEngine.requestTabCommand(
                if (showOriginal) "restoreOriginalText" else "showTranslatedText", tab.id
            )
            if (_uiState.value.activeTabId != tab.id || _uiState.value.activeTab.url != tab.url) return@launch
            if (result?.optBoolean("ok") == true) {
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

        activeTranslationJob?.cancel()
        _uiState.update { st ->
            st.copy(
                isTranslating = true,
                translationError = null,
                tabs = st.tabs.map {
                    if (it.id == tab.id) it.copy(
                        translationMode = mode,
                        targetLanguage = language,
                        translationShowingOriginal = false,
                    ) else it
                },
            )
        }

        activeTranslationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val extracted = geckoEngine.requestTabCommand("extractTextBlocks", tab.id) {
                    put("includeImages", mode != TranslationMode.MODE_A_TEXT_CHUNKS)
                }
                val documentId = extracted?.optString("documentId").orEmpty()
                val documentUrl = extracted?.optString("url").orEmpty()
                if (documentId.isBlank() || documentUrl.isBlank()) {
                    finishPageTranslation(tab, error = "Вкладка ещё загружается или не поддерживает перевод. Повторите попытку.")
                    return@launch
                }

                val blocksJson = extracted?.optJSONArray("blocks")
                val pageBlocks = buildList {
                    for (i in 0 until (blocksJson?.length() ?: 0)) {
                        val obj = blocksJson?.optJSONObject(i) ?: continue
                        val id = obj.optString("id")
                        val text = obj.optString("text").trim()
                        if (id.isNotBlank() && text.isNotEmpty()) add(TextBlockInputDto(id, text))
                    }
                }
                val images = extracted?.optJSONArray("images")
                if (pageBlocks.isEmpty() && (images?.length() ?: 0) == 0) {
                    finishPageTranslation(tab, error = "На странице не найдено содержимое для перевода.")
                    return@launch
                }

                val sourceUrl = if (tab.isOffline) offlineSource ?: tab.url else documentUrl
                val host = Uri.parse(sourceUrl).host.orEmpty().lowercase(Locale.ROOT).ifBlank { "offline" }
                val page = pageTranslationCache.pageKey(
                    tab.profileId, host, sourceUrl, language, tab.id.takeIf { tab.incognito },
                )
                val lookupStart = SystemClock.elapsedRealtime()
                val plan = pageTranslationCache.lookupText(page, pageBlocks)
                val missing = plan.missing
                val lookupMs = SystemClock.elapsedRealtime() - lookupStart
                var error: String? = null
                val textResult = when {
                    missing.isEmpty() -> TextTranslationBatchResponseDto()
                    llm == null -> {
                        error = "Добавьте провайдера, API-ключ и LLM в разделе «Модели ИИ», чтобы перевести новые фрагменты."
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
                    val applied = geckoEngine.requestTabCommand("applyTextTranslations", tab.id, timeoutMs = 3000L) {
                        put("documentId", documentId)
                        put("documentUrl", documentUrl)
                        put("items", items)
                    }?.optInt("appliedCount") ?: 0
                    if (applied != translated.size) {
                        error = "Текст страницы изменился во время перевода. Повторите перевод текущей версии."
                    }
                    if (fresh.isNotEmpty()) pageTranslationCache.storeText(page, plan, fresh)
                }
                if (!textResult.skippedByDecision && fresh.size < missing.size) {
                    error = error ?: textResult.logs.firstOrNull {
                        it.feature == "translate_text" && it.errorMessage != null
                    }?.errorMessage ?: "Модель вернула перевод не для всех фрагментов."
                }

                val imageResult = if (images != null && images.length() > 0 && error == null) {
                    translatePageImages(
                        tab, documentId, documentUrl, mode, language, images, cfg,
                        if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) overlayLlm else imgGen,
                        if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) fallbackOverlayLlm else fallbackImg,
                        decision,
                    )
                } else PageImageTranslation()
                ensureActive()
                error = error ?: imageResult.error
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
                finishPageTranslation(tab, error = "Не удалось обработать перевод. Повторите попытку.")
            }
        }
    }

    private fun finishPageTranslation(
        tab: BrowserTabState,
        error: String? = null,
        banner: String? = null,
        logs: List<AiRequestTelemetryDto> = emptyList(),
    ) {
        _uiState.update { st ->
            if (st.activeProfileId != tab.profileId) return@update st
            st.copy(
                isTranslating = false,
                translationError = error,
                translationResultVersion = if (error == null) st.translationResultVersion + 1 else st.translationResultVersion,
                aiLogs = (logs.withoutPrivatePayload(tab.incognito) + st.aiLogs).take(250),
                statusBanner = error?.let { "Ошибка перевода: $it" } ?: banner,
            )
        }
        if (logs.isNotEmpty() && _uiState.value.activeProfileId == tab.profileId) persistActiveProfile()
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

    private fun redrawPayload(
        images: List<PageImageInput>,
        host: String,
        language: String,
        model: ResolvedAiModelRuntime,
        fallback: ResolvedAiModelRuntime?,
        cfg: ConcurrencyAndCacheSettings,
    ): JSONObject = imageBatchPayload(images, host, language, fallback, cfg)
        .put("imageModel", JSONObject(resolvedToDtoJson(model)))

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
        val overlay = mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS
        val scope = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito })
        val prepared = mutableListOf<PageImageInput>()
        val sources = mutableMapOf<String, CapturedImage>()
        for (i in 0 until minOf(images.length(), if (overlay) 6 else 4)) {
            val img = images.optJSONObject(i) ?: continue
            val id = img.optString("id")
            val src = img.optString("src")
            val alt = img.optString("alt")
            val fetched = captureImage(id, src, tab, documentId, documentUrl) ?: continue
            val key = pageTranslationCache.imageKey(mode, fetched.bytes, alt, cfg.maxImageDimensionPx, cfg.webpQuality)
            prepared.add(PageImageInput(id, key, alt, fetched.bytes, fetched.mimeType))
            sources[id] = fetched
        }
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
        var logs = emptyList<AiRequestTelemetryDto>()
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
                val byId = inputs.associateBy { it.id }
                if (overlay) {
                    val payload = imageBatchPayload(inputs, scope.host, language, fallback, cfg)
                        .put("visionModel", JSONObject(resolvedToDtoJson(model)))
                        .put("decisionModel", decision?.let { JSONObject(resolvedToDtoJson(it)) } ?: JSONObject.NULL)
                        .put("useDecisionGate", cfg.enableDecisionModelOptimization)
                    val result = RustBridge.translateImageBlocks(payload.toString())
                    currentCoroutineContext().ensureActive()
                    logs = result.logs
                    for (item in result.results) {
                        val img = byId[item.imageId] ?: continue
                        if (item.cacheable) {
                            pageTranslationCache.storeOverlay(scope, img.key, item.blocks)
                            overlayByKey[img.key] = item.blocks
                        }
                    }
                } else {
                    val result = RustBridge.translateImageRedraw(
                        redrawPayload(inputs, scope.host, language, model, fallback, cfg).toString()
                    )
                    currentCoroutineContext().ensureActive()
                    logs = result.logs
                    for (item in result.results) {
                        val img = byId[item.imageId] ?: continue
                        if (item.dataUrl.startsWith("data:image/")) {
                            pageTranslationCache.storeRedraw(scope, img.key, item.dataUrl)
                            redrawByKey[img.key] = item.dataUrl
                        }
                    }
                }
                error = logs.firstOrNull { it.feature == "translate_image" && it.errorMessage != null }?.errorMessage
            }
        }

        if (overlayByKey.isNotEmpty()) {
            val items = prepared.mapNotNull { img -> overlayByKey[img.key]?.let { ImageOverlayItemResultDto(img.id, it) } }
            geckoEngine.sendTabCommand("applyImageOverlays", tab.id) {
                put("documentId", documentId)
                put("documentUrl", documentUrl)
                put("results", JSONArray(RustBridge.json.encodeToString(items)))
            }
        }
        for (img in prepared) {
            val dataUrl = redrawByKey[img.key] ?: continue
            val source = sources[img.id] ?: continue
            val applied = geckoEngine.requestTabCommand("swapImageSrc", tab.id, timeoutMs = 4000L) {
                source.message(this, true)
                put("dataUrl", dataUrl)
            }?.optBoolean("ok") == true
            if (!applied && error == null) error = "Не удалось подставить переведённое изображение на страницу."
        }
        return PageImageTranslation(logs, cachedCount, missing.isNotEmpty(), error)
    }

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
        val fromDom = geckoEngine.requestTabCommand("fetchImageBase64", tab.id, timeoutMs = 7600L) {
            if (documentId != null) put("documentId", documentId)
            if (documentUrl != null) put("documentUrl", documentUrl)
            put("imageId", imageId)
            put("imageUrl", imageUrl)
        }
        if (fromDom?.optString("error") == "document_changed") return null
        val sourceUrl = fromDom?.optString("sourceUrl")?.takeIf(String::isNotBlank) ?: imageUrl
        val actualDocumentUrl = fromDom?.optString("documentUrl")?.takeIf(String::isNotBlank) ?: documentUrl
        val limit = 12 * 1024 * 1024
        val inline = fromDom?.optString("dataUrl").orEmpty().takeIf { it.startsWith("data:", true) }
        val result = inline?.let { fetchBytesWithProxy(it, maxBytes = limit) } ?: when {
            sourceUrl.startsWith("data:", true) -> fetchBytesWithProxy(sourceUrl, maxBytes = limit)
            tab.incognito -> null
            else -> fetchBytesWithProxy(
                sourceUrl,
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
        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > maxDimension.coerceIn(256, 2048) * 2) {
            sampleSize *= 2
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
                complete(error = "Не удалось обработать изображение.")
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
                    val scaled = if (maxDimPx > 0 && (bmp.width > maxDimPx || bmp.height > maxDimPx)) {
                        val scale = maxDimPx.toFloat() / max(bmp.width, bmp.height).toFloat()
                        Bitmap.createScaledBitmap(
                            bmp,
                            (bmp.width * scale).roundToInt().coerceAtLeast(1),
                            (bmp.height * scale).roundToInt().coerceAtLeast(1),
                            true
                        )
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
        return _uiState.value.siteCachedImageHosts.any { pattern ->
            val clean = pattern.trim().lowercase(Locale.ROOT).removePrefix("*.")
            normalized == clean || normalized.endsWith(".$clean")
        }
    }

    fun setSiteUseCachedImages(host: String, enabled: Boolean) {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        _uiState.update { st ->
            val filtered = st.siteCachedImageHosts.filterNot { it.equals(normalized, ignoreCase = true) }
            val next = if (enabled) filtered + normalized else filtered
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

        viewModelScope.launch(Dispatchers.IO) {
            val hits = JSONArray()
            for ((imgId, url) in images) {
                val raw = RustBridge.cacheGet(host, siteImageCacheKey(url))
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

        viewModelScope.launch(Dispatchers.IO) {
            val useCached = isSiteCachedImagesEnabled(host)
            val hits = JSONArray()
            var storedAny = false
            for ((imgId, url) in images) {
                ensureActive()
                val key = siteImageCacheKey(url)
                val existing = RustBridge.cacheGet(host, key)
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
                        maxBytes = 4 * 1024 * 1024,
                    ) ?: return@withPermit
                    val bytes = fetched.first
                    if (bytes.isEmpty()) return@withPermit
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val mime = bounds.outMimeType?.takeIf { it.startsWith("image/", true) } ?: return@withPermit
                    RustBridge.cachePut(host, key, "site_image", encodeCachedSiteImage(mime, bytes))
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

    fun openPointTextTranslation(selectedText: String) {
        val cached = pointTextCache[selectedText]
        _uiState.update {
            it.copy(
                activeTextSelection = null,
                pointTextState = PointTextTranslationState(
                    originalText = selectedText,
                    translatedText = cached,
                    showingTranslated = false,
                    cached = cached != null,
                )
            )
        }
    }

    fun translatePointText(forceRegenerate: Boolean = false) {
        val st = _uiState.value.pointTextState ?: return
        if (!forceRegenerate && st.cached && st.translatedText != null) {
            _uiState.update { it.copy(pointTextState = st.copy(showingTranslated = true)) }
            return
        }
        val (llm, fallback) = resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
        val (decision, _) = resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        if (llm == null) {
            _uiState.update { it.copy(statusBanner = "Добавьте LLM модель в разделе «Модели ИИ»") }
            return
        }
        val cfg = _uiState.value.concurrencySettings
        val tab = _uiState.value.activeTab
        val lang = tab.targetLanguage

        viewModelScope.launch(Dispatchers.IO) {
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
            val translated = resp.blocks.firstOrNull()?.translatedText ?: st.originalText
            pointTextCache[st.originalText] = translated
            _uiState.update { cur ->
                cur.copy(
                    aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + cur.aiLogs).take(250),
                    pointTextState = st.copy(translatedText = translated, showingTranslated = true, cached = true)
                )
            }
            if (resp.logs.isNotEmpty() && _uiState.value.activeProfileId == tab.profileId) persistActiveProfile()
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
            val bytes = runCatching {
                val conn = URL(audioState.audioUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 15000
                conn.inputStream.use { it.readBytes() }
            }.getOrDefault(ByteArray(0))

            val resp = RustBridge.transcribeAudio(
                audioBytes = bytes,
                filename = "audio.mp3",
                modelJson = resolvedToDtoJson(asr),
                fallbackJson = fallbackAsr?.let(::resolvedToDtoJson) ?: "null",
                maxRetries = _uiState.value.concurrencySettings.maxRetries,
            )
            _uiState.update { st ->
                if (st.activeProfileId != tab.profileId) return@update st
                st.copy(
                    aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + st.aiLogs).take(250),
                    audioTranscriptState = audioState.copy(
                        loading = false,
                        transcript = resp.transcript.ifBlank { "Не удалось получить транскрипт (проверьте API-ключ ASR модели)" }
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
        _uiState.update {
            it.copy(
                pendingAttachment = AgentAttachment(item.filename, item.localPath, item.totalBytes),
                activeScreen = MBrowserScreen.BROWSER,
                showAgentSheet = true,
            )
        }
    }

    fun clearPendingAgentContext() {
        _uiState.update { it.copy(pendingQuote = null, pendingAttachment = null) }
    }

    fun abortAgentTask() {
        activeAgentJob?.cancel()
        activeAgentJob = null
        _uiState.update { it.copy(isAgentBusy = false, agentLastError = null) }
        logAppEvent("Операции", "WARN", "Запрос ассистента остановлен пользователем")
    }

    fun runAgentTask(userPrompt: String, explicitMode: String = "chat") {
        val stNow = _uiState.value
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

        val quote = stNow.pendingQuote.takeIf { !stNow.pendingQuoteFromIncognito || tab.incognito }
        val att = stNow.pendingAttachment
        val allAttachments = (listOfNotNull(att) + stNow.agentPendingAttachments)
            .filter { tab.incognito || it.memoryBytes == null }
            .distinctBy { it.localPath }
        val userMsg = AgentChatMessage(
            id = "msg-u-${System.currentTimeMillis()}",
            isUser = true,
            mode = explicitMode,
            text = userPrompt,
            quote = quote,
            attachment = allAttachments.firstOrNull(),
            attachments = allAttachments,
        )
        val sourceDomain = if (!stNow.showNewTabHome && stNow.agentUsePageContext) {
            runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url }
        } else ""

        _uiState.update { st ->
            val currentList = st.currentSessionConversations
            val existing = st.activeAgentConversationId?.let { cid -> currentList.firstOrNull { it.id == cid } }
            val convId = existing?.id ?: "conv-${System.currentTimeMillis()}"
            val updatedConv = if (existing != null) {
                existing.copy(
                    messages = existing.messages + userMsg,
                    selectedModelId = st.agentSelectedModelId,
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                AgentConversation(
                    id = convId,
                    title = if (userPrompt.length > 56) userPrompt.take(53) + "…" else userPrompt,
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
        activeAgentJob?.cancel()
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
                } else if (attItem.sizeBytes <= 512 * 1024L) {
                    val ext = attItem.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val rawBytes = attItem.memoryBytes ?: runCatching { file.readBytes() }.getOrNull() ?: continue
                    val looksText = ext in textExts || rawBytes.none { it == 0.toByte() }
                    if (looksText) {
                        val text = rawBytes.toString(Charsets.UTF_8).take(16_000)
                        if (text.isNotBlank()) {
                            attachmentTextParts.add("=== ${attItem.filename} ===\n$text")
                        }
                    }
                }
            }
            val attachmentTextContent = attachmentTextParts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
            val pageTextContext = if (stNow.agentUsePageContext && !stNow.showNewTabHome) {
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
            val payload = """
                {
                  "mode": ${RustBridge.json.encodeToString(explicitMode)},
                  "prompt": ${RustBridge.json.encodeToString(userPrompt)},
                  "pageTitle": ${RustBridge.json.encodeToString(if (stNow.agentUsePageContext) tab.title else "")},
                  "pageUrl": ${RustBridge.json.encodeToString(if (stNow.agentUsePageContext) tab.url else "")},
                  "pageText": ${RustBridge.json.encodeToString(pageTextContext)},
                  "quoteText": ${RustBridge.json.encodeToString(quote?.let { "${it.text}\n[${it.pageTitle}](${it.cleanSourceUrl})" })},
                  "attachmentSummary": ${RustBridge.json.encodeToString(attSummary)},
                  "attachmentImages": ${RustBridge.json.encodeToString(attachmentImages)},
                  "attachmentTextContent": ${RustBridge.json.encodeToString(attachmentTextContent)},
                  "primaryModel": ${resolvedToDtoJson(llm)},
                  "fallbackModel": ${if (cfg.enableFallbackModel && fallbackLlm != null) resolvedToDtoJson(fallbackLlm) else "null"},
                  "decisionModel": ${decision?.let(::resolvedToDtoJson) ?: "null"},
                  "imageModel": ${imgGen?.let(::resolvedToDtoJson) ?: "null"},
                  "useDecisionGate": ${cfg.enableDecisionModelOptimization},
                  "maxRetries": ${cfg.maxRetries}
                }
            """.trimIndent()

            val resp = RustBridge.runAgent(payload)
            if (!isActive) return@launch

            val err = resp.logs.firstOrNull { it.errorMessage != null }?.errorMessage
            val assistantMsg = AgentChatMessage(
                id = "msg-a-${System.currentTimeMillis()}",
                isUser = false,
                mode = explicitMode,
                text = resp.answerText.ifBlank { err ?: "Ответ не получен." },
                decisionSummary = resp.decisionSummary,
                sources = resp.sources.map { AgentSourceLink(it.title, it.url) },
                domPatchCss = resp.domPatchCss,
                domPatchBanner = resp.domPatchBanner,
                domPatchApplied = false,
            )

            _uiState.update { st ->
                if (st.activeProfileId != tab.profileId) return@update st
                val targetList = if (tab.incognito) st.privateAgentConversations else st.agentConversations
                val nextList = targetList.map { c ->
                    if (c.id == convId) {
                        c.copy(messages = c.messages + assistantMsg, updatedAtMs = System.currentTimeMillis())
                    } else c
                }
                st.copy(
                    isAgentBusy = false,
                    agentLastError = err,
                    agentConversations = if (tab.incognito) st.agentConversations else nextList,
                    privateAgentConversations = if (tab.incognito) nextList else st.privateAgentConversations,
                    aiLogs = (resp.logs.withoutPrivatePayload(tab.incognito) + st.aiLogs).take(250),
                )
            }
            persistActiveProfile()
        }
    }

    fun applyOrUndoAgentPatch(messageId: String, css: String?, banner: String?, remove: Boolean) {
        geckoEngine.sendTabCommand("applyAgentPatch", _uiState.value.activeTabId) {
            put("css", if (remove) "" else (css ?: ""))
            put("banner", if (remove) "" else (banner ?: ""))
        }
        _uiState.update { st ->
            val updateMsgs: (AgentConversation) -> AgentConversation = { conv ->
                conv.copy(messages = conv.messages.map { m ->
                    if (m.id == messageId) m.copy(domPatchApplied = !remove) else m
                })
            }
            st.copy(
                agentConversations = st.agentConversations.map(updateMsgs),
                privateAgentConversations = st.privateAgentConversations.map(updateMsgs),
                statusBanner = if (remove) "Исходный текст восстановлен" else "Правка применена к странице",
            )
        }
    }

    // Background Full-Page Archive (ZIP with compressed WebP images) + In-Browser Archive Opening
    fun archiveActivePageInBackground() = archivePage(_uiState.value.activeTab)

    private fun archivePage(tab: BrowserTabState, retry: DownloadTaskEntry? = null) {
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
            it.copy(isArchiving = true, downloads = listOf(pending) + it.downloads.filterNot { entry -> entry.id == pending.id }, statusBanner = pending.summary)
        }
        persistActiveProfile()

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val snapshot = captureOfflinePage(tab)
                val workId = PageArchiveWorker.enqueue(
                    getApplication(),
                    ArchiveWorkInput(snapshot.getString("htmlSnapshot"), snapshot.optString("stateJson", "{}"), pending.localPath),
                )
                val info = WorkManager.getInstance(getApplication()).getWorkInfoByIdFlow(workId)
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
                        it.copy(isArchiving = false, statusBanner = if (missed == 0) "Архив сохранён" else "Архив сохранён · пропущено ресурсов: $missed")
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (_uiState.value.activeProfileId == tab.profileId) {
                        val message = e.message ?: "Не удалось создать ZIP-архив"
                        upsertDownload(pending.copy(failedMessage = message))
                        _uiState.update { it.copy(isArchiving = false, statusBanner = message) }
                    }
                }
            }
        }
    }

    private suspend fun captureOfflinePage(tab: BrowserTabState): JSONObject {
        val snapshot = geckoEngine.requestTabCommand("captureSnapshot", tab.id, timeoutMs = 24000L) {
            put("includeAssets", true)
        }
        check(snapshot != null && snapshot.optString("htmlSnapshot").isNotBlank() &&
            Uri.parse(snapshot.optString("url")).let { it.scheme == "file" && tab.isOffline || it.toString() == tab.url }
        ) { "Не удалось сохранить страницу. Дождитесь загрузки и повторите попытку." }
        return snapshot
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
    fun startDownload(url: String, filenameHint: String? = null) {
        val name = filenameHint?.takeIf { it.isNotBlank() }
            ?: Uri.parse(url).lastPathSegment?.takeIf { it.isNotBlank() }
            ?: "download_${System.currentTimeMillis()}.bin"
        val entry = DownloadTaskEntry(
            id = "dl-${System.currentTimeMillis()}",
            filename = name,
            sourceUrl = url,
            localPath = File(repo.downloadsDirectory(), name).absolutePath,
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
        )
    }

    @Synchronized
    fun removeDownload(id: String) {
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
            )
        } else {
            downloadManager.pause(item)
        }
    }

    private val downloadCheckpointAt = mutableMapOf<String, Long>()

    @Synchronized
    private fun upsertDownload(entry: DownloadTaskEntry) {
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
        viewModelScope.launch {
            try {
                val item = withContext(Dispatchers.IO) {
                    val snapshot = captureOfflinePage(tab)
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(statusBanner = e.message ?: "Не удалось сохранить страницу") }
            }
        }
    }

    fun updateReadingProgress(id: String, scrollPct: Int, completed: Boolean? = null) {
        _uiState.update { st ->
            st.copy(readingList = st.readingList.map {
                if (it.id == id) it.copy(savedScrollPct = scrollPct, completed = completed ?: it.completed) else it
            })
        }
        persistActiveProfile()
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
            else -> dismissUndoBanner()
        }
    }

    fun dismissUndoBanner() {
        _uiState.update { it.copy(undoBanner = null) }
    }

    // Passwords
    fun savePassword(domain: String, username: String, password: String, note: String, existingId: String? = null) {
        val entry = PasswordVaultEntry(
            id = existingId ?: "pwd-${System.currentTimeMillis()}",
            domain = domain.trim().lowercase(),
            username = username.trim(),
            password = password,
            note = note.trim(),
        )
        viewModelScope.launch {
            val passwords = withContext(Dispatchers.IO) {
                repo.updatePasswords { existing ->
                    if (existingId == null) listOf(entry) + existing
                    else existing.map { if (it.id == existingId) entry else it }
                }
            }
            _uiState.update { it.copy(passwords = passwords, statusBanner = "Пароль сохранён в зашифрованное хранилище") }
        }
    }

    fun deletePassword(id: String) {
        viewModelScope.launch {
            val passwords = withContext(Dispatchers.IO) {
                repo.updatePasswords { entries -> entries.filterNot { it.id == id } }
            }
            _uiState.update { it.copy(passwords = passwords) }
        }
    }

    fun autofillPassword(entry: PasswordVaultEntry) {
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
            val cacheDir = File(repo.cacheDirectoryPath())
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
}
