package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.data.ActiveTextSelection
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentChatQuote
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.AgentSourceLink
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiLogVisibilityConfig
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiProvider
import app.mbrowser.data.AppLogEntry
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.data.CleanLinkPreviewState
import app.mbrowser.data.ClosedTabRecord
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.ContentPermissionPromptState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DataMemoryReport
import app.mbrowser.data.DefaultData
import app.mbrowser.data.DeviceStorageBreakdown
import app.mbrowser.data.DiagnosticCheckItem
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.PageLoadState
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.PointTextTranslationState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ReaderArticleContent
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.data.SitePermissionEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.data.StressRunResult
import app.mbrowser.data.TabGroup
import app.mbrowser.data.TtsVoice
import app.mbrowser.data.UndoBannerState
import app.mbrowser.engine.AppReleaseInfo
import app.mbrowser.engine.BackupManifest
import app.mbrowser.engine.BackupOptions
import app.mbrowser.engine.BackupProgress
import app.mbrowser.engine.BackupSizeEstimate
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.SiteStorageUsageDto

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
    AI_HUB("ИИ и перевод"),
    TRANSLATION_SETTINGS("Перевод и распознавание"),
    DATA_MEMORY("Данные и память"),
    BACKUP("Резервная копия и перенос"),
    STORAGE("Лимиты и потоки"),
    MODELS("Модели ИИ"),
    EXTENSIONS("Расширения AMO"),
    AI_STATS("Статистика ИИ"),
    AI_REQUEST_DETAIL("Детали запроса ИИ"),
    HELP_FAQ("Справка"),
    UPDATES("Центр обновлений"),
    DEVELOPER_HUB("Для разработчиков"),
    DEVELOPER_LOGS("Журнал приложения"),
    DEVELOPER_STRESS("Стресс-тест"),
    DEVELOPER_DIAGNOSTICS("Диагностика"),
}

enum class LibrarySubTab(val label: String) {
    BOOKMARKS("Закладки"),
    BOOKS("Книги"),
    OPDS("OPDS"),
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

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val lastCheckedAtMs: Long = 0L,
    val latestRelease: AppReleaseInfo? = null,
    val releases: List<AppReleaseInfo> = emptyList(),
    val updateAvailable: Boolean = false,
    val errorMessage: String? = null,
    val downloadingTag: String? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val verifyingSha256: Boolean = false,
    val downloadedApkPath: String? = null,
    val downloadedApkTag: String? = null,
    val sha256Verified: Boolean = false,
    val sha256Hash: String? = null,
    val needsInstallPermission: Boolean = false,
)

data class DataBackupUiState(
    val options: BackupOptions = BackupOptions(),
    val estimate: BackupSizeEstimate? = null,
    val isBusy: Boolean = false,
    val activeOperation: String? = null,
    val progress: BackupProgress? = null,
    val inspectedFolderName: String? = null,
    val inspectedTreeUri: Uri? = null,
    val inspectedManifest: BackupManifest? = null,
    val lastSuccessMessage: String? = null,
    val errorMessage: String? = null,
    val restartRequired: Boolean = false,
)

data class MBrowserUiState(
    val activeScreen: MBrowserScreen = MBrowserScreen.BROWSER,
    val backStack: List<MBrowserScreen> = emptyList(),
    val cloudSyncConfig: app.mbrowser.data.CloudSyncConfig = app.mbrowser.data.CloudSyncConfig(),
    val activeLibraryTab: LibrarySubTab = LibrarySubTab.BOOKMARKS,
    val refreshingLibraryTab: LibrarySubTab? = null,
    val libraryRefreshVersion: Int = 0,
    val activePrivacyTab: Int = 0,
    val activeTabsCollection: Int = 0,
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
    val libraryBooks: List<LibraryBookEntry> = emptyList(),
    val opdsCatalogs: List<OpdsCatalogEntry> = emptyList(),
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
    val proxyKillSwitch: Boolean = true,
    val adBlockConfig: AdBlockConfig = AdBlockConfig(),
    val blockedEvents: List<BlockedTrackerEvent> = emptyList(),
    val fingerprintConfig: FingerprintConfig = FingerprintConfig(),
    val cameraPrivacyConfig: CameraPrivacyConfig = CameraPrivacyConfig(),
    val sitePermissions: List<SitePermissionEntry> = emptyList(),
    val aiProviders: List<AiProvider> = emptyList(),
    val aiApiKeys: List<AiApiKey> = emptyList(),
    val aiModels: List<AiModelConfig> = emptyList(),
    val ttsVoices: List<TtsVoice> = emptyList(),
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
    val translationProgress: TranslationProgressState = TranslationProgressState(),
    val imageTranslationStatuses: Map<String, ImageTranslationStatus> = emptyMap(),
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
    val dataMemory: DataMemoryReport = DataMemoryReport(),
    val siteCachedImageHosts: List<String> = emptyList(),
    val siteZoomLevels: Map<String, Int> = emptyMap(),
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
