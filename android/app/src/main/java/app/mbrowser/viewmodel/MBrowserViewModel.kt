package app.mbrowser.viewmodel

import android.app.Application
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import app.mbrowser.data.*
import app.mbrowser.engine.ArchiveWorkInput
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.PageArchiveWorker
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.NativeBookmarkDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.SiteStorageUsageDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.math.ceil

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
    val activeAgentConversationId: String? = null,
    val agentUsePageContext: Boolean = true,
    val agentSelectedModelId: String? = null,
    val pendingQuote: AgentChatQuote? = null,
    val pendingAttachment: AgentAttachment? = null,
    val agentPendingAttachments: List<AgentAttachment> = emptyList(),
    val agentLastError: String? = null,
    val activeTextSelection: ActiveTextSelection? = null,
    val isTranslating: Boolean = false,
    val translationError: String? = null,
    val isAgentBusy: Boolean = false,
    val isArchiving: Boolean = false,
    val showNewTabHome: Boolean = true,
    val pointImageContext: PointImageContextState? = null,
    val pointTextState: PointTextTranslationState? = null,
    val audioTranscriptState: AudioTranscriptState? = null,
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
    private val downloadManager = DownloadManagerEngine(
        scope = viewModelScope,
        downloadsDir = repo.downloadsDirectory(),
        onUpdate = { updated -> upsertDownload(updated) }
    )

    private val _uiState = MutableStateFlow(MBrowserUiState())
    val uiState: StateFlow<MBrowserUiState> = _uiState.asStateFlow()

    private val pointTextCache = mutableMapOf<String, String>()
    private val pointImageCache = mutableMapOf<String, Triple<String, Long, Long>>()
    private var activeAgentJob: Job? = null
    private var activeTranslationJob: Job? = null
    private var stressJob: Job? = null
    private var appLogCounter = 0L

    init {
        val profiles = repo.loadProfiles()
        val activeProfId = repo.loadActiveProfileId()
        val activeProf = profiles.firstOrNull { it.id == activeProfId } ?: profiles.first()
        val profileState = repo.loadProfileState(activeProf)
        val passwords = repo.loadPasswords()

        RustBridge.initKernel(
            adguardRules = DefaultData.defaultAdGuardRules + profileState.adBlockConfig.customRules,
            ublockRules = DefaultData.defaultUBlockRules,
            adguardEnabled = profileState.adBlockConfig.adGuardEnabled,
            ublockEnabled = profileState.adBlockConfig.uBlockEnabled,
            maxCacheBytes = profileState.concurrencySettings.maxCacheBudgetMb.toLong() * 1024L * 1024L,
            perSiteQuotaBytes = profileState.concurrencySettings.perSiteQuotaMb.toLong() * 1024L * 1024L,
            cacheDir = repo.cacheDirectoryPath(),
        )

        val activeTab = profileState.tabs.firstOrNull { it.id == profileState.activeTabId }
            ?: profileState.tabs.first()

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
            passwords = passwords,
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
            concurrencySettings = profileState.concurrencySettings,
            aiLogs = profileState.aiLogs,
            logVisibility = profileState.logVisibility,
            readerPreferences = profileState.readerPreferences,
            customization = profileState.customization,
            agentConversations = profileState.agentConversations,
            activeAgentConversationId = profileState.activeConversationId,
        )

        logAppEvent("Интерфейс", "INFO", "Сессия браузера запущена", mapOf("profile" to activeProf.name))
        wireEngineCallbacks()
        syncEngineConfig()
        refreshCacheStats()
    }

    private fun wireEngineCallbacks() {
        geckoEngine.onAdBlocked = { domain, url, rule, engine ->
            _uiState.update { st ->
                val evt = BlockedTrackerEvent(
                    id = "blk-${System.currentTimeMillis()}-${domain.hashCode()}",
                    domain = domain,
                    url = url,
                    rule = rule,
                    engine = engine,
                )
                st.copy(
                    adBlockConfig = st.adBlockConfig.copy(totalBlockedCount = st.adBlockConfig.totalBlockedCount + 1),
                    blockedEvents = (listOf(evt) + st.blockedEvents).take(80),
                )
            }
        }
        geckoEngine.onPageNavigated = { tabId, url, title ->
            _uiState.update { st ->
                var updatedUrl = url
                val nextTabs = st.tabs.map { t ->
                    if (t.id == tabId) {
                        val nextUrl = if (url.isNotBlank() && !t.url.startsWith("archive://") && !t.url.startsWith("offline://")) url else t.url
                        val nextTitle = if (!title.isNullOrBlank()) title else t.title
                        updatedUrl = nextUrl
                        t.copy(
                            url = nextUrl,
                            title = nextTitle,
                            lastLoadError = if (url.isNotBlank()) null else t.lastLoadError,
                            lastErrorIsProxy = if (url.isNotBlank()) false else t.lastErrorIsProxy,
                            lastActiveAtMs = System.currentTimeMillis()
                        )
                    } else t
                }
                val tab = nextTabs.firstOrNull { it.id == tabId }
                val nextHistory = if (tab != null && !tab.incognito && url.startsWith("http")) {
                    val host = Uri.parse(url).host.orEmpty()
                    val entry = HistoryEntry(
                        id = "hist-${System.currentTimeMillis()}",
                        title = tab.title.ifBlank { host },
                        url = url,
                        host = host,
                    )
                    (listOf(entry) + st.history.filterNot { it.url == url && (System.currentTimeMillis() - it.visitedAtMs) < 5000 }).take(400)
                } else st.history
                st.copy(
                    tabs = nextTabs,
                    history = nextHistory,
                    chromeHidden = if (url.isNotBlank()) false else st.chromeHidden,
                    addressInput = if (st.activeTabId == tabId && updatedUrl.isNotBlank()) updatedUrl else st.addressInput,
                )
            }
            persistActiveProfile()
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
        geckoEngine.onLoadError = { tabId, uri, msg, isProxyError ->
            logAppEvent("Ошибки", "ERROR", msg, mapOf("proxy" to isProxyError.toString()))
            _uiState.update { st ->
                st.copy(
                    pageProgress = 100,
                    chromeHidden = false,
                    tabs = st.tabs.map { t ->
                        if (t.id == tabId) {
                            t.copy(
                                url = uri?.takeIf { it.isNotBlank() } ?: t.url,
                                lastLoadError = msg,
                                lastErrorIsProxy = isProxyError,
                            )
                        } else t
                    }
                )
            }
        }
        geckoEngine.onReaderArticleExtracted = { title, url, blocks ->
            _uiState.update {
                it.copy(readerArticle = ReaderArticleContent(title = title, url = url, blocks = blocks))
            }
        }
        geckoEngine.onPageScrollDirection = { direction, _ ->
            _uiState.update { st ->
                val tab = st.activeTab
                val canAutoHide = st.activeScreen == MBrowserScreen.BROWSER &&
                    !st.showNewTabHome && !tab.readerMode && !tab.sleeping && !tab.frozen && !st.showAgentSheet
                if (!canAutoHide) {
                    st.copy(chromeHidden = false)
                } else when (direction) {
                    "down" -> st.copy(chromeHidden = true)
                    "up", "top" -> st.copy(chromeHidden = false)
                    else -> st
                }
            }
        }
        geckoEngine.onProgressChanged = { tabId, progress ->
            if (_uiState.value.activeTabId == tabId) {
                _uiState.update { it.copy(pageProgress = progress) }
            }
        }
        geckoEngine.onTextSelectionChanged = { sel ->
            _uiState.update { it.copy(activeTextSelection = sel) }
        }
        geckoEngine.onLongPressImage = { imageId, imageUrl, alt, hasCached, showingTranslated ->
            val cached = pointImageCache[imageId]
            _uiState.update {
                it.copy(
                    pointImageContext = PointImageContextState(
                        imageId = imageId,
                        imageUrl = imageUrl,
                        alt = alt,
                        hasCachedTranslation = hasCached || cached != null,
                        showingTranslated = showingTranslated,
                        cachedDataUrl = cached?.first,
                        originalBytes = cached?.second ?: 0L,
                        compressedBytes = cached?.third ?: 0L,
                    )
                )
            }
        }
        geckoEngine.onLongPressAudio = { audioUrl, title ->
            _uiState.update {
                it.copy(audioTranscriptState = AudioTranscriptState(audioUrl = audioUrl, title = title))
            }
        }
    }

    private fun persistActiveProfile() {
        val st = _uiState.value
        val snapshot = PersistedProfileState(
            tabs = st.tabs,
            closedTabs = st.closedTabs,
            activeTabId = st.activeTabId,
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
            concurrencySettings = st.concurrencySettings,
            aiLogs = st.aiLogs.take(250),
            logVisibility = st.logVisibility,
            readerPreferences = st.readerPreferences,
            customization = st.customization,
            agentMessages = st.agentMessages.takeLast(120),
            agentConversations = st.agentConversations.take(40),
            activeConversationId = st.activeAgentConversationId,
        )
        repo.saveProfileState(st.activeProfileId, snapshot)
        repo.saveProfiles(st.profiles, st.activeProfileId)
    }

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
        )
        RustBridge.reloadAdblockRules(
            adguardRules = DefaultData.defaultAdGuardRules + st.adBlockConfig.customRules,
            ublockRules = DefaultData.defaultUBlockRules,
            adguardEnabled = st.adBlockConfig.adGuardEnabled,
            ublockEnabled = st.adBlockConfig.uBlockEnabled,
        )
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

    fun addAgentAttachmentFromUri(uri: Uri, isImage: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val attachment = repo.saveAgentAttachmentFromUri(uri, isImage) ?: return@launch
            _uiState.update { st ->
                st.copy(agentPendingAttachments = st.agentPendingAttachments + attachment)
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
    }

    fun setAddressInput(value: String) {
        _uiState.update { it.copy(addressInput = value) }
    }

    fun navigateToInput(raw: String = _uiState.value.addressInput, searchEngineOverride: SearchEngineEntry? = null) {
        val engine = searchEngineOverride ?: _uiState.value.activeSearchEngine
        val normalized = normalizeUrl(raw, engine)
        val tabId = _uiState.value.activeTabId
        _uiState.update { st ->
            st.copy(
                showNewTabHome = false,
                missingOfflineEntry = null,
                addressInput = normalized,
                activeScreen = MBrowserScreen.BROWSER,
                backStack = emptyList(),
                showAgentSheet = false,
                chromeHidden = false,
                activeTextSelection = null,
                tabs = st.tabs.map {
                    if (it.id == tabId) it.copy(
                        url = normalized,
                        sleeping = false,
                        frozen = false,
                        lastLoadError = null,
                        lastErrorIsProxy = false,
                        offlineEntryId = null,
                    ) else it
                }
            )
        }
        geckoEngine.loadUrl(tabId, normalized)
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
        if (!trimmed.contains(' ') && trimmed.contains('.')) return "https://$trimmed"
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
        syncEngineConfig()
        persistActiveProfile()
    }

    fun selectTab(tabId: String) {
        val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val woken = if (target.sleeping) target.copy(sleeping = false) else target
        if (target.sleeping) geckoEngine.setTabSuspended(tabId, false)
        val isHome = woken.title == "Новая вкладка" && woken.url == _uiState.value.customization.homepageUrl
        _uiState.update { st ->
            st.copy(
                tabs = st.tabs.map { if (it.id == tabId) woken else it },
                activeTabId = tabId,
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

    fun closeTab(tabId: String) {
        val st = _uiState.value
        val target = st.tabs.firstOrNull { it.id == tabId } ?: return
        if (target.pinned) return
        geckoEngine.closeTabSession(tabId, target.incognito)
        val remaining = st.tabs.filterNot { it.id == tabId }.ifEmpty {
            listOf(BrowserTabState(id = "tab-new-${System.currentTimeMillis()}", profileId = st.activeProfileId, url = st.customization.homepageUrl))
        }
        val nextActive = if (st.activeTabId == tabId) remaining.first() else remaining.first { it.id == st.activeTabId }
        val nextClosed = if (target.incognito) st.closedTabs else (listOf(ClosedTabRecord(target)) + st.closedTabs).take(25)
        val clearPrivateChats = target.incognito && remaining.none { it.incognito }
        _uiState.update {
            it.copy(
                tabs = remaining,
                closedTabs = nextClosed,
                activeTabId = nextActive.id,
                addressInput = nextActive.url,
                privateAgentConversations = if (clearPrivateChats) emptyList() else it.privateAgentConversations,
                undoBanner = if (!target.incognito) UndoBannerState("Вкладка закрыта", "Вернуть", "undo-tab") else UndoBannerState("Приватная вкладка закрыта"),
            )
        }
        persistActiveProfile()
    }

    fun closeUnpinnedTabs() {
        val st = _uiState.value
        val toClose = st.tabs.filterNot { it.pinned || it.incognito }
        toClose.forEach { geckoEngine.closeTabSession(it.id, false) }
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
                statusBanner = "Незакреплённые обычные вкладки закрыты",
            )
        }
        persistActiveProfile()
    }

    fun restoreLastClosedTab() {
        val st = _uiState.value
        val first = st.closedTabs.firstOrNull() ?: return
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
        geckoEngine.setTabSuspended(tabId, nextSleep)
        _uiState.update { st -> st.copy(tabs = st.tabs.map { if (it.id == tabId) it.copy(sleeping = nextSleep) else it }) }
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

    fun toggleReaderMode() {
        val tab = _uiState.value.activeTab
        val entering = !tab.readerMode
        if (entering) {
            val offlineItem = tab.offlineEntryId?.let { id -> _uiState.value.readingList.firstOrNull { it.id == id } }
            val fallbackBlocks = offlineItem?.offlineText
                ?.split("\n")
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?: emptyList()
            _uiState.update { st ->
                st.copy(
                    readerArticle = ReaderArticleContent(title = tab.title, url = tab.url, blocks = fallbackBlocks),
                    chromeHidden = false,
                    tabs = st.tabs.map { if (it.id == tab.id) it.copy(readerMode = true) else it }
                )
            }
            geckoEngine.requestReaderArticle()
        } else {
            _uiState.update { st ->
                st.copy(tabs = st.tabs.map { if (it.id == tab.id) it.copy(readerMode = false) else it })
            }
        }
        persistActiveProfile()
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
        val loaded = repo.loadProfileState(profile)
        val activeTab = loaded.tabs.firstOrNull { it.id == loaded.activeTabId } ?: loaded.tabs.first()
        _uiState.update { st ->
            st.copy(
                activeProfileId = profile.id,
                tabs = loaded.tabs,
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
                concurrencySettings = loaded.concurrencySettings,
                aiLogs = loaded.aiLogs,
                logVisibility = loaded.logVisibility,
                readerPreferences = loaded.readerPreferences,
                customization = loaded.customization,
                agentConversations = loaded.agentConversations,
                privateAgentConversations = emptyList(),
                activeAgentConversationId = loaded.activeConversationId,
                backStack = emptyList(),
                statusBanner = "Активный профиль · ${profile.name}",
            )
        }
        syncEngineConfig()
        repo.saveProfiles(_uiState.value.profiles, profile.id)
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
                    statusBanner = "Прокси для $domainPattern отключено (прямое соединение)"
                )
            }
            syncEngineConfig()
            persistActiveProfile()
            return
        }

        addSiteProxyRule(domainPattern, targetProfileId, proxyAllSubresources)
        val profName = _uiState.value.proxyProfiles.firstOrNull { it.id == targetProfileId }?.name ?: targetProfileId
        _uiState.update { it.copy(statusBanner = "Сайт $domainPattern проксируется через $profName") }
        geckoEngine.reload(_uiState.value.activeTabId)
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
            RustBridge.cacheClearSite(host)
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
            RustBridge.cacheClearAll()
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

    fun deleteProvider(providerId: String) {
        _uiState.update { st ->
            val removedKeyIds = st.aiApiKeys.filter { it.providerId == providerId }.map { it.id }.toSet()
            st.copy(
                aiProviders = st.aiProviders.filterNot { it.id == providerId },
                aiApiKeys = st.aiApiKeys.filterNot { it.providerId == providerId },
                aiModels = st.aiModels.filterNot { it.apiKeyId in removedKeyIds },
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
            st.copy(
                aiApiKeys = st.aiApiKeys.filterNot { it.id == keyId },
                aiModels = st.aiModels.filterNot { it.apiKeyId == keyId },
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
            metadata = metadata,
            benchmark = bench,
        )
        _uiState.update { st ->
            val next = if (existingId != null) st.aiModels.map { if (it.id == existingId) model else it }
            else st.aiModels + model
            st.copy(aiModels = next, statusBanner = "Модель ${model.modelId} сохранена · бенчмарки подтянуты")
        }
        persistActiveProfile()
    }

    fun deleteAiModel(modelId: String) {
        _uiState.update { st -> st.copy(aiModels = st.aiModels.filterNot { it.id == modelId }) }
        persistActiveProfile()
    }

    fun toggleAiModelEnabled(modelId: String) {
        _uiState.update { st ->
            st.copy(aiModels = st.aiModels.map { if (it.id == modelId) it.copy(enabled = !it.enabled) else it })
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
              "preferredSubProvider": ${RustBridge.json.encodeToString(m.preferredSubProvider)}
            }
        """.trimIndent()
    }

    private fun pickResolvedModels(role: AiModelRole): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?> {
        val sorted = _uiState.value.aiModels
            .filter { it.enabled && it.role == role }
            .sortedBy { it.priority }
            .mapNotNull { resolveModelRuntime(it) }
        return sorted.firstOrNull() to sorted.getOrNull(1)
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
        if (showOriginal) {
            geckoEngine.sendTabCommand("restoreOriginalText")
        } else {
            runPageTranslation(tab.translationMode, tab.targetLanguage)
            return
        }
        _uiState.update { st ->
            st.copy(
                tabs = st.tabs.map { if (it.id == tab.id) it.copy(translationShowingOriginal = true) else it }
            )
        }
    }

    fun runPageTranslation(mode: TranslationMode, targetLanguage: String) {
        val tab = _uiState.value.activeTab
        if (mode == TranslationMode.OFF) {
            geckoEngine.sendTabCommand("restoreOriginalText")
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

        val (llm, fallbackLlm) = pickResolvedModels(AiModelRole.LLM)
        val (decision, _) = pickResolvedModels(AiModelRole.DECISION)
        val (imgGen, fallbackImg) = pickResolvedModels(AiModelRole.IMAGE_GENERATE)
        val cfg = _uiState.value.concurrencySettings

        if (llm == null) {
            _uiState.update {
                it.copy(
                    translationError = "Добавьте провайдера, API-ключ и LLM модель в разделе «Модели ИИ».",
                    statusBanner = "Добавьте Провайдера, API-ключ и LLM модель в разделе «Модели ИИ»"
                )
            }
            return
        }

        _uiState.update { st ->
            st.copy(
                isTranslating = true,
                translationError = null,
                tabs = st.tabs.map {
                    if (it.id == tab.id) it.copy(
                        translationMode = mode,
                        targetLanguage = targetLanguage,
                        translationShowingOriginal = false,
                    ) else it
                }
            )
        }

        activeTranslationJob?.cancel()
        activeTranslationJob = viewModelScope.launch(Dispatchers.IO) {
            val sampleBlocks = listOf(
                mapOf("id" to "blk-0", "text" to "Page title: ${tab.title}. URL: ${tab.url}")
            )
            val payload = """
                {
                  "blocks": ${RustBridge.json.encodeToString(sampleBlocks)},
                  "targetLanguage": ${RustBridge.json.encodeToString(targetLanguage)},
                  "primaryModel": ${resolvedToDtoJson(llm)},
                  "fallbackModel": ${if (cfg.enableFallbackModel && fallbackLlm != null) resolvedToDtoJson(fallbackLlm) else "null"},
                  "decisionModel": ${decision?.let(::resolvedToDtoJson) ?: "null"},
                  "useDecisionGate": ${cfg.enableDecisionModelOptimization},
                  "minChars": ${cfg.textChunkMinChars},
                  "maxChars": ${cfg.textChunkMaxChars},
                  "maxParallel": ${cfg.maxParallelAiRequests},
                  "maxRetries": ${cfg.maxRetries}
                }
            """.trimIndent()

            val textResp = RustBridge.translateChunks(payload)
            if (textResp.blocks.isNotEmpty()) {
                val itemsArr = textResp.blocks.map { mapOf("id" to it.id, "translatedText" to it.translatedText) }
                geckoEngine.sendTabCommand("applyTextTranslations") {
                    put("items", org.json.JSONArray(RustBridge.json.encodeToString(itemsArr)))
                }
            }

            if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) {
                geckoEngine.sendTabCommand("extractTextBlocks")
            } else if (mode == TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN && imgGen == null && fallbackImg == null) {
                _uiState.update { it.copy(statusBanner = "Для режима C добавьте модель Image Generate") }
            }

            val err = textResp.logs.firstOrNull { it.errorMessage != null }?.errorMessage
            _uiState.update { st ->
                st.copy(
                    isTranslating = false,
                    translationError = err,
                    aiLogs = (textResp.logs + st.aiLogs).take(250),
                    statusBanner = when {
                        err != null -> "Ошибка перевода: $err"
                        textResp.skippedByDecision -> "Decision Model: перевод не требуется"
                        else -> "Перевод готов и показан на странице"
                    }
                )
            }
            persistActiveProfile()
        }
    }

    fun pointTranslateImage(forceRegenerate: Boolean = false) {
        val ctx = _uiState.value.pointImageContext ?: return
        val host = Uri.parse(ctx.imageUrl).host.orEmpty().ifBlank { "page" }

        if (!forceRegenerate && !ctx.showingTranslated && ctx.cachedDataUrl != null) {
            geckoEngine.sendTabCommand("swapImageSrc") {
                put("imageId", ctx.imageId)
                put("dataUrl", ctx.cachedDataUrl)
                put("showTranslated", true)
            }
            _uiState.update {
                it.copy(
                    pointImageContext = ctx.copy(showingTranslated = true),
                    statusBanner = "Показан перевод изображения из кэша"
                )
            }
            return
        }

        val (imgModel, fallbackImg) = pickResolvedModels(AiModelRole.IMAGE_GENERATE)
        if (imgModel == null) {
            _uiState.update { it.copy(statusBanner = "Добавьте Image Generate модель для перевода фото") }
            return
        }

        val cfg = _uiState.value.concurrencySettings
        val targetLang = _uiState.value.activeTab.targetLanguage

        viewModelScope.launch(Dispatchers.IO) {
            val rawBytes = runCatching {
                val conn = URL(ctx.imageUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 10000
                conn.inputStream.use { it.readBytes() }
            }.getOrDefault(ByteArray(0))

            val b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
            val payload = """
                {
                  "images": [{
                    "id": ${RustBridge.json.encodeToString(ctx.imageId)},
                    "host": ${RustBridge.json.encodeToString(host)},
                    "mimeType": "image/png",
                    "dataBase64": ${RustBridge.json.encodeToString(b64)},
                    "alt": ${RustBridge.json.encodeToString(ctx.alt)}
                  }],
                  "targetLanguage": ${RustBridge.json.encodeToString(targetLang)},
                  "imageModel": ${resolvedToDtoJson(imgModel)},
                  "fallbackModel": ${if (cfg.enableFallbackModel && fallbackImg != null) resolvedToDtoJson(fallbackImg) else "null"},
                  "forceRegenerate": $forceRegenerate,
                  "maxImageDim": ${cfg.maxImageDimensionPx},
                  "webpQuality": ${cfg.webpQuality},
                  "maxParallel": ${cfg.maxParallelAiRequests},
                  "maxRetries": ${cfg.maxRetries}
                }
            """.trimIndent()

            val resp = RustBridge.translateImageRedraw(payload)
            val first = resp.results.firstOrNull()
            if (first != null && first.dataUrl.isNotBlank()) {
                pointImageCache[ctx.imageId] = Triple(first.dataUrl, first.originalBytes, first.compressedBytes)
                geckoEngine.sendTabCommand("swapImageSrc") {
                    put("imageId", ctx.imageId)
                    put("dataUrl", first.dataUrl)
                    put("showTranslated", true)
                }
            }
            _uiState.update { st ->
                st.copy(
                    aiLogs = (resp.logs + st.aiLogs).take(250),
                    pointImageContext = first?.let {
                        ctx.copy(
                            hasCachedTranslation = true,
                            showingTranslated = true,
                            cachedDataUrl = it.dataUrl,
                            originalBytes = it.originalBytes,
                            compressedBytes = it.compressedBytes,
                        )
                    } ?: ctx,
                    statusBanner = if (first?.fromCache == true) "Изображение взято из кэша" else "Изображение переведено и сжато"
                )
            }
            refreshCacheStats()
        }
    }

    fun showOriginalPointImage() {
        val ctx = _uiState.value.pointImageContext ?: return
        geckoEngine.sendTabCommand("swapImageSrc") {
            put("imageId", ctx.imageId)
            put("dataUrl", "")
            put("showTranslated", false)
        }
        _uiState.update { it.copy(pointImageContext = ctx.copy(showingTranslated = false)) }
    }

    fun dismissPointImageContext() {
        _uiState.update { it.copy(pointImageContext = null) }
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
        val (llm, fallback) = pickResolvedModels(AiModelRole.LLM)
        val (decision, _) = pickResolvedModels(AiModelRole.DECISION)
        if (llm == null) {
            _uiState.update { it.copy(statusBanner = "Добавьте LLM модель в разделе «Модели ИИ»") }
            return
        }
        val cfg = _uiState.value.concurrencySettings
        val lang = _uiState.value.activeTab.targetLanguage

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
            val translated = resp.blocks.firstOrNull()?.translatedText ?: st.originalText
            pointTextCache[st.originalText] = translated
            _uiState.update { cur ->
                cur.copy(
                    aiLogs = (resp.logs + cur.aiLogs).take(250),
                    pointTextState = st.copy(translatedText = translated, showingTranslated = true, cached = true)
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
        val audioState = _uiState.value.audioTranscriptState ?: return
        val (asr, fallbackAsr) = pickResolvedModels(AiModelRole.ASR)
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
                st.copy(
                    aiLogs = (resp.logs + st.aiLogs).take(250),
                    audioTranscriptState = audioState.copy(
                        loading = false,
                        transcript = resp.transcript.ifBlank { "Не удалось получить транскрипт (проверьте API-ключ ASR модели)" }
                    )
                )
            }
        }
    }

    fun synthesizeTranscriptSpeech() {
        val audioState = _uiState.value.audioTranscriptState ?: return
        val (tts, _) = pickResolvedModels(AiModelRole.TTS)
        if (tts == null || audioState.transcript.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val resp = RustBridge.synthesizeSpeech(audioState.transcript, resolvedToDtoJson(tts))
            _uiState.update { st ->
                st.copy(
                    aiLogs = (resp.logs + st.aiLogs).take(250),
                    audioTranscriptState = audioState.copy(ttsAudioBase64 = resp.audioBase64.takeIf { it.isNotBlank() }),
                    statusBanner = if (resp.audioBase64.isNotBlank()) "Аудио озвучено через TTS модель" else "Ошибка TTS синтеза"
                )
            }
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
        val preferred = stNow.agentSelectedModelId?.let { id ->
            stNow.aiModels.firstOrNull { it.id == id && it.enabled }?.let(::resolveModelRuntime)
        }
        val (autoLlm, fallbackLlm) = pickResolvedModels(AiModelRole.LLM)
        val llm = preferred ?: autoLlm
        val (decision, _) = pickResolvedModels(AiModelRole.DECISION)
        val (imgGen, _) = pickResolvedModels(AiModelRole.IMAGE_GENERATE)
        if (llm == null) {
            _uiState.update {
                it.copy(
                    agentLastError = "Нет настроенной модели ИИ. Откройте «Настройки → Модели ИИ» и добавьте провайдера, ключ и модель.",
                    statusBanner = "Добавьте Провайдера, API-ключ и LLM модель в разделе «Модели ИИ»"
                )
            }
            return
        }

        val quote = stNow.pendingQuote
        val att = stNow.pendingAttachment
        val allAttachments = (listOfNotNull(att) + stNow.agentPendingAttachments).distinctBy { it.localPath }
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
            val pageTextContext = if (stNow.agentUsePageContext && !stNow.showNewTabHome) {
                "Active page: ${tab.title} (${tab.url})"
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
                    aiLogs = (resp.logs + st.aiLogs).take(250),
                )
            }
            persistActiveProfile()
        }
    }

    fun applyOrUndoAgentPatch(messageId: String, css: String?, banner: String?, remove: Boolean) {
        geckoEngine.sendTabCommand("applyAgentPatch") {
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
    fun archiveActivePageInBackground() {
        val tab = _uiState.value.activeTab
        val cfg = _uiState.value.concurrencySettings
        val safeTitle = tab.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(32).ifBlank { "page" }
        val filename = "${safeTitle}_${System.currentTimeMillis() / 1000}.zip"
        val outPath = File(repo.archivesDirectory(), filename).absolutePath
        val dlId = "arch-${System.currentTimeMillis()}"

        val pendingEntry = DownloadTaskEntry(
            id = dlId,
            filename = filename,
            sourceUrl = tab.url,
            localPath = outPath,
            kind = "archive",
            downloadedBytes = 0L,
            totalBytes = 0L,
            resumable = false,
            completed = false,
            summary = "Архивация страницы в фоне...",
        )
        _uiState.update {
            it.copy(
                isArchiving = true,
                downloads = listOf(pendingEntry) + it.downloads,
                statusBanner = "Архивация страницы в фоне..."
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val html = runCatching {
                val conn = URL(tab.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 6000
                conn.readTimeout = 10000
                conn.inputStream.bufferedReader().readText()
            }.getOrElse {
                "<!doctype html><html><head><meta charset=\"utf-8\"><title>${tab.title}</title></head><body><h1>${tab.title}</h1><p><a href=\"${tab.url}\">${tab.url}</a></p></body></html>"
            }

            val imgUrls = Regex("<img[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .findAll(html)
                .mapNotNull { m ->
                    val raw = m.groupValues[1]
                    runCatching { URL(URL(tab.url), raw).toString() }.getOrNull()
                }
                .distinct()
                .take(20)
                .toList()

            val workId = PageArchiveWorker.enqueue(
                getApplication(),
                ArchiveWorkInput(
                    url = tab.url,
                    title = tab.title,
                    htmlSnapshot = html,
                    inlineCss = tab.customAgentCss ?: "",
                    stateJson = "{\"scrollY\":${tab.scrollPositionY},\"title\":${RustBridge.json.encodeToString(tab.title)}}",
                    imageUrls = imgUrls,
                    maxImageDim = cfg.maxImageDimensionPx,
                    webpQuality = cfg.webpQuality,
                    outputPath = outPath,
                )
            )

            // Wait for WorkManager worker completion so DownloadTaskEntry reflects real ZIP size
            runCatching {
                WorkManager.getInstance(getApplication())
                    .getWorkInfoByIdFlow(workId)
                    .first { info -> info != null && info.state.isFinished }
            }

            val fileSize = File(outPath).let { if (it.exists()) it.length() else html.length.toLong() }
            val completedEntry = pendingEntry.copy(
                downloadedBytes = fileSize,
                totalBytes = fileSize,
                completed = true,
                summary = "ZIP-архив: HTML + CSS + состояние + сжатые WebP фото (${imgUrls.size} шт.)",
            )
            upsertDownload(completedEntry)
            _uiState.update {
                it.copy(
                    isArchiving = false,
                    statusBanner = "Архив $filename сохранён (${fileSize / 1024} KB)"
                )
            }
        }
    }

    fun openDownloadedArchiveInBrowser(item: DownloadTaskEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(item.localPath)
            if (!file.exists()) {
                _uiState.update { it.copy(statusBanner = "Файл не найден: ${item.filename}") }
                return@launch
            }

            val isArchiveOrHtml = item.kind == "archive" ||
                item.filename.endsWith(".zip", true) ||
                item.filename.endsWith(".html", true) ||
                item.filename.endsWith(".htm", true)

            if (!isArchiveOrHtml) {
                geckoEngine.openLocalFile(item.localPath)
                return@launch
            }

            val selfContainedHtml = if (item.filename.endsWith(".html", true) || item.filename.endsWith(".htm", true)) {
                file.readText()
            } else {
                extractSelfContainedHtmlFromZip(file, item.filename)
            }

            val tabId = "arch-tab-${System.currentTimeMillis()}"
            val archiveUrl = "archive://${item.filename}"
            val tab = BrowserTabState(
                id = tabId,
                profileId = _uiState.value.activeProfileId,
                url = archiveUrl,
                title = item.filename,
            )
            _uiState.update { st ->
                st.copy(
                    tabs = listOf(tab) + st.tabs,
                    activeTabId = tabId,
                    addressInput = archiveUrl,
                    showNewTabHome = false,
                    activeScreen = MBrowserScreen.BROWSER,
                    showAgentSheet = false,
                    statusBanner = "Открыта сохранённая страница: ${item.filename}",
                )
            }
            geckoEngine.openOfflineArchiveHtml(tabId, selfContainedHtml)
        }
    }

    private fun extractSelfContainedHtmlFromZip(zipFile: File, fallbackTitle: String): String {
        var html = ""
        var css = ""
        val images = mutableListOf<Pair<String, String>>()

        runCatching {
            ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name
                    val bytes = zis.readBytes()
                    when {
                        name == "index.html" -> html = bytes.toString(Charsets.UTF_8)
                        name == "styles.css" -> css = bytes.toString(Charsets.UTF_8)
                        name.startsWith("assets/") -> {
                            val mime = if (name.endsWith(".jpg", true)) "image/jpeg" else "image/webp"
                            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                            images.add(name to "data:$mime;base64,$b64")
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }

        if (html.isBlank()) {
            // Fallback in case the file was plain HTML saved without zip wrapper
            val raw = runCatching { zipFile.readText() }.getOrDefault("")
            if (raw.contains("<html", ignoreCase = true) || raw.contains("<body", ignoreCase = true)) {
                return raw
            }
            return "<!doctype html><html><head><meta charset=\"utf-8\"><title>$fallbackTitle</title></head><body><h2>$fallbackTitle</h2><p>Архив не содержит index.html</p></body></html>"
        }

        val galleryHtml = if (images.isNotEmpty()) {
            buildString {
                append("<section style=\"margin:24px 0;padding:16px;border-top:1px solid #E6E5E0;\">")
                append("<h3 style=\"font-family:sans-serif;font-size:14px;\">Сохранённые сжатые изображения (${images.size})</h3>")
                images.forEach { (name, dataUrl) ->
                    append("<figure style=\"margin:12px 0;\"><img src=\"$dataUrl\" style=\"max-width:100%;height:auto;border-radius:6px;\"/><figcaption style=\"font-size:11px;color:#63625E;\">$name</figcaption></figure>")
                }
                append("</section>")
            }
        } else ""

        val injectedCss = if (css.isNotBlank()) "<style>$css</style>" else ""
        val banner = "<div style=\"padding:10px 14px;background:#F7F6F3;border-bottom:1px solid #E6E5E0;font:12px/1.4 sans-serif;color:#1A1A19;\">Офлайн-архив MBrowser · $fallbackTitle</div>"

        return html
            .replace("</head>", "$injectedCss</head>", ignoreCase = true)
            .replace("</body>", "$galleryHtml</body>", ignoreCase = true)
            .let { doc ->
                val bodyMatch = Regex("<body[^>]*>", RegexOption.IGNORE_CASE).find(doc)
                if (bodyMatch != null) {
                    doc.replaceRange(bodyMatch.range, "${bodyMatch.value}$banner")
                } else {
                    "$injectedCss$banner$doc$galleryHtml"
                }
            }
    }

    fun openOfflineReadingItemInBrowser(item: ReadingListEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(item.offlineHtmlPath)
            if (item.offlineHtmlPath.isBlank() || !file.exists()) {
                _uiState.update { st ->
                    st.copy(
                        missingOfflineEntry = item,
                        showNewTabHome = false,
                        activeScreen = MBrowserScreen.BROWSER,
                        backStack = emptyList(),
                        statusBanner = "Локальный файл офлайн-копии недоступен"
                    )
                }
                return@launch
            }
            val html = file.readText()
            val tabId = "read-tab-${System.currentTimeMillis()}"
            val url = "offline://${item.title}"
            val tab = BrowserTabState(
                id = tabId,
                profileId = _uiState.value.activeProfileId,
                url = url,
                title = item.title,
                offlineEntryId = item.id,
            )
            _uiState.update { st ->
                st.copy(
                    tabs = listOf(tab) + st.tabs,
                    activeTabId = tabId,
                    addressInput = url,
                    missingOfflineEntry = null,
                    showNewTabHome = false,
                    activeScreen = MBrowserScreen.BROWSER,
                    backStack = emptyList(),
                )
            }
            geckoEngine.openOfflineArchiveHtml(tabId, html)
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
        downloadManager.startOrResume(entry)
    }

    fun toggleDownloadPause(item: DownloadTaskEntry) {
        if (item.completed) return
        if (item.paused) downloadManager.startOrResume(item) else downloadManager.pause(item)
    }

    private fun upsertDownload(entry: DownloadTaskEntry) {
        _uiState.update { st ->
            val exists = st.downloads.any { it.id == entry.id }
            val list = if (exists) st.downloads.map { if (it.id == entry.id) entry else it } else listOf(entry) + st.downloads
            st.copy(downloads = list)
        }
        persistActiveProfile()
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
        viewModelScope.launch(Dispatchers.IO) {
            val html = runCatching {
                val conn = URL(tab.url).openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 8000
                conn.inputStream.bufferedReader().readText()
            }.getOrElse { "<article><h1>${tab.title}</h1><p>${tab.url}</p></article>" }
            val file = File(repo.archivesDirectory(), "read_${System.currentTimeMillis()}.html")
            file.writeText(html)
            val plain = html.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
            val item = ReadingListEntry(
                id = "rl-${System.currentTimeMillis()}",
                url = tab.url,
                title = tab.title,
                excerpt = plain.take(220),
                offlineHtmlPath = file.absolutePath,
                offlineText = plain.take(20_000),
                offlineSizeKb = (html.length / 1024).coerceAtLeast(1),
            )
            _uiState.update {
                it.copy(
                    readingList = listOf(item) + it.readingList,
                    statusBanner = "Сохранено в «Прочитать позже»"
                )
            }
            persistActiveProfile()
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
    fun deleteHistoryItem(id: String) {
        _uiState.update { it.copy(history = stOrDrop(it.history, id)) }
        persistActiveProfile()
    }

    private fun stOrDrop(list: List<HistoryEntry>, id: String) = list.filterNot { it.id == id }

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
        _uiState.update { st ->
            val next = if (existingId != null) st.passwords.map { if (it.id == existingId) entry else it } else listOf(entry) + st.passwords
            repo.savePasswords(next)
            st.copy(passwords = next, statusBanner = "Пароль сохранён в зашифрованное хранилище")
        }
    }

    fun deletePassword(id: String) {
        _uiState.update { st ->
            val next = st.passwords.filterNot { it.id == id }
            repo.savePasswords(next)
            st.copy(passwords = next)
        }
    }

    fun autofillPassword(entry: PasswordVaultEntry) {
        geckoEngine.sendTabCommand("autofill") {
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
                DiagnosticCheckItem("gecko", "Движок Mozilla GeckoView 134", geckoOk, if (geckoOk) "Runtime инициализирован" else "Не инициализирован"),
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
                "geckoView": "134.0.20250113121357",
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
