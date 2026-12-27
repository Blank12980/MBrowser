package app.mbrowser.data

import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ModelBenchmarkDto
import kotlinx.serialization.Serializable

data class ActiveTextSelection(
    val text: String,
    val rectLeft: Float = 0f,
    val rectTop: Float = 0f,
    val rectRight: Float = 0f,
    val rectBottom: Float = 0f,
    val isEditable: Boolean = false,
)

@Serializable
data class AgentChatQuote(
    val text: String,
    val pageTitle: String,
    val cleanSourceUrl: String,
)

@Serializable
data class AgentAttachment(
    val filename: String,
    val localPath: String,
    val sizeBytes: Long,
    val isImage: Boolean = false,
    val uncompressed: Boolean = false,
    @kotlinx.serialization.Transient val memoryBytes: ByteArray? = null,
)

@Serializable
data class AgentSourceLink(
    val title: String,
    val url: String,
)

@Serializable
data class AgentChatMessage(
    val id: String,
    val isUser: Boolean,
    val mode: String = "chat",
    val text: String,
    val quote: AgentChatQuote? = null,
    val attachment: AgentAttachment? = null,
    val attachments: List<AgentAttachment> = emptyList(),
    val decisionSummary: String? = null,
    val sources: List<AgentSourceLink> = emptyList(),
    val domPatchCss: String? = null,
    val domPatchBanner: String? = null,
    val domOpsJson: String? = null,
    val domPatchJs: String? = null,
    val domPatchApplied: Boolean = false,
    val patchPageUrl: String? = null,
    val patchTabId: String? = null,
    val reasoningText: String = "",
    val reasoningTokens: Long? = null,
    val toolEvents: List<app.mbrowser.rust.AgentToolEventDto> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class AgentConversation(
    val id: String,
    val title: String,
    val sourceDomain: String = "",
    val isPrivate: Boolean = false,
    val selectedModelId: String? = null,
    val messages: List<AgentChatMessage> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class PointImageContextState(
    val imageId: String,
    val imageUrl: String,
    val contextId: String = "",
    val documentId: String? = null,
    val documentUrl: String? = null,
    val alt: String = "",
    val targetLanguage: String = "ru",
    val translatedLanguage: String? = null,
    val hasCachedTranslation: Boolean = false,
    val showingTranslated: Boolean = false,
    val cachedDataUrl: String? = null,
    val originalPreviewUrl: String? = null,
    val appliedToPage: Boolean = false,
    val originalBytes: Long = 0L,
    val compressedBytes: Long = 0L,
    val isTranslating: Boolean = false,
    val isDownloading: Boolean = false,
    val useCachedImagesEnabled: Boolean = false,
    val isCachedLocally: Boolean = false,
    val isRefreshingImage: Boolean = false,
    val linkUrl: String? = null,
    val errorMessage: String? = null,
)

@Serializable
data class PointLinkContextState(
    val url: String,
    val title: String = "",
    val text: String = "",
)

data class PageLoadLogEntry(
    val elapsedMs: Long,
    val stage: String,
    val message: String,
    val isWarning: Boolean = false,
)

data class PageLoadState(
    val tabId: String,
    val targetUrl: String,
    val host: String,
    val routeLabel: String,
    val startedAtMs: Long,
    val progress: Int = 5,
    val stageLabel: String = biStr("Preparing navigation", "Подготовка перехода"),
    val protocolLabel: String = "HTTPS",
    val blockedCount: Int = 0,
    val redirectedCount: Int = 0,
    val isInsecureWarning: Boolean = false,
    val logs: List<PageLoadLogEntry> = emptyList(),
)

@Serializable
data class PointTextTranslationState(
    val originalText: String,
    val translatedText: String? = null,
    val showingTranslated: Boolean = false,
    val cached: Boolean = false,
    val targetLanguage: String = "ru",
    val loading: Boolean = false,
    val errorMessage: String? = null,
    val inPageId: String? = null,
    val appliedInPage: Boolean = false,
)

data class CleanLinkPreviewState(
    val originalUrl: String,
    val cleanUrl: String,
    val removedParams: List<String> = emptyList(),
    val title: String = "",
)

data class ContentPermissionPromptState(
    val id: String,
    val host: String,
    val permissionType: Int,
    val title: String,
    val detail: String,
    val originKey: String = host,
    val isIncognito: Boolean = false,
)

data class PendingCredentialSave(
    val tabId: String,
    val pageUrl: String,
    val host: String,
    val username: String,
    val password: String,
)

data class DeviceStorageBreakdown(
    val deviceTotalBytes: Long = 0L,
    val deviceFreeBytes: Long = 0L,
    val rustCacheBytes: Long = 0L,
    val geckoBytes: Long = 0L,
    val archivesBytes: Long = 0L,
    val downloadsBytes: Long = 0L,
    val ocrModelsBytes: Long = 0L,
)

@Serializable
data class AudioTranscriptState(
    val audioUrl: String,
    val title: String,
    val transcript: String = "",
    val loading: Boolean = false,
    val ttsAudioBase64: String? = null,
    val documentId: String = "",
    val tabId: String = "",
)

data class ReaderArticleContent(
    val title: String,
    val url: String,
    val blocks: List<String>,
)

data class AppLogEntry(
    val id: String,
    val timestampMs: Long,
    val source: String,
    val level: String,
    val message: String,
    val details: Map<String, String> = emptyMap(),
)

data class StressRunResult(
    val scenario: String,
    val load: String,
    val rounds: Int,
    val completedOps: Int,
    val avgMs: Double,
    val p95Ms: Double,
    val maxMs: Double,
    val elapsedMs: Long,
    val errors: Int,
    val stoppedEarly: Boolean,
    val finishedAtMs: Long,
)

data class DiagnosticCheckItem(
    val id: String,
    val title: String,
    val passed: Boolean,
    val detail: String,
)

@Serializable
data class OcrSettings(
    val preferredEngine: String = "AUTO",
    val languages: List<String> = listOf("rus", "eng"),
    val xiaomiBaseUrl: String = "http://127.0.0.1:8000/v1",
    val xiaomiModel: String = "xiaomi-ocr-0",
    val xiaomiApiKey: String = "",
    val allowVisionFallback: Boolean = true,
)

@Serializable
data class UndoBannerState(
    val message: String,
    val undoLabel: String? = null,
    val undoType: String? = null,
    val targetId: String? = null,
)

@Serializable
data class LibraryBookEntry(
    val id: String,
    val bookStateId: String = "",
    val title: String,
    val author: String = "",
    val filename: String,
    val format: String,
    val localPath: String,
    val coverPath: String? = null,
    val fileSizeBytes: Long = 0L,
    val shelf: String = "Читаю",
    val favorite: Boolean = false,
    val progressFraction: Float = 0f,
    val currentLocationLabel: String = "",
    val notesCount: Int = 0,
    val bookmarksCount: Int = 0,
    val contentHash: String = "",
    val addedAtMs: Long = System.currentTimeMillis(),
    val lastOpenedAtMs: Long = 0L,
    val metadataUpdatedAtMs: Long = 0L,
)

@Serializable
data class OpdsCatalogEntry(
    val id: String,
    val title: String,
    val url: String,
    val subtitle: String = "",
    val hasCredentials: Boolean = false,
    val addedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class PersistedProfileState(
    val tabs: List<BrowserTabState> = emptyList(),
    val closedTabs: List<ClosedTabRecord> = emptyList(),
    val activeTabId: String = "",
    val tabGroups: List<TabGroup> = emptyList(),
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val libraryBooks: List<LibraryBookEntry> = emptyList(),
    val readingList: List<ReadingListEntry> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val downloads: List<DownloadTaskEntry> = emptyList(),
    val proxyProfiles: List<ProxyProfile> = emptyList(),
    val siteProxyRules: List<SiteProxyRule> = emptyList(),
    val globalProxyId: String = "direct",
    val incognitoDefaultProxyId: String = "socks-nl",
    val proxyKillSwitch: Boolean = true,
    val adBlockConfig: AdBlockConfig = AdBlockConfig(),
    val fingerprintConfig: FingerprintConfig = FingerprintConfig(),
    val cameraPrivacyConfig: CameraPrivacyConfig = CameraPrivacyConfig(),
    val sitePermissions: List<SitePermissionEntry> = emptyList(),
    val aiProviders: List<AiProvider> = emptyList(),
    val aiApiKeys: List<AiApiKey> = emptyList(),
    val aiModels: List<AiModelConfig> = emptyList(),
    val ttsVoices: List<TtsVoice> = emptyList(),
    val aiFeatureRouting: Map<String, String> = emptyMap(),
    val concurrencySettings: ConcurrencyAndCacheSettings = ConcurrencyAndCacheSettings(),
    val aiLogs: List<AiRequestTelemetryDto> = emptyList(),
    val logVisibility: AiLogVisibilityConfig = AiLogVisibilityConfig(),
    val readerPreferences: ReaderPreferences = ReaderPreferences(),
    val customization: CustomizationConfig = CustomizationConfig(),
    val ocrSettings: OcrSettings = OcrSettings(),
    val translationSettings: TranslationSettings = TranslationSettings(),
    val agentMessages: List<AgentChatMessage> = emptyList(),
    val agentConversations: List<AgentConversation> = emptyList(),
    val activeConversationId: String? = null,
    val siteCachedImageHosts: List<String> = emptyList(),
    val siteZoomLevels: Map<String, Int> = emptyMap(),
    val opdsCatalogs: List<OpdsCatalogEntry> = emptyList(),
    val cloudSyncConfig: CloudSyncConfig = CloudSyncConfig(),
)
