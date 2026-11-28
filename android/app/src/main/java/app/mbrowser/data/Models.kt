package app.mbrowser.data

import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ModelBenchmarkDto
import kotlinx.serialization.Serializable

@Serializable
enum class TranslationMode(val label: String, val detail: String) {
    OFF("Выкл", "Оригинальная страница"),
    MODE_A_TEXT_CHUNKS("Только текст", "Переводит заголовки и абзацы. Провайдеру отправится текст страницы."),
    MODE_B_TEXT_AND_BLOCKS("С сохранением вёрстки", "Блочный перевод с сохранением расположения и подписей на схеме."),
    MODE_C_TEXT_AND_IMAGE_GEN("Текст и изображения", "Текст страницы и подписи на иллюстрациях. Провайдеру отправятся текст и изображения страницы."),
}

@Serializable
enum class AiModelRole(val wire: String, val label: String) {
    LLM("llm", "LLM"),
    IMAGE_GENERATE("image_generate", "Генерация фото"),
    DECISION("decision", "Decision Model"),
    ASR("asr", "ASR (Речь в текст)"),
    TTS("tts", "TTS (Текст в речь)"),
}

@Serializable
enum class ThemePreference(val label: String) {
    LIGHT("Светлая"),
    DARK("Тёмная"),
    SYSTEM("Системная"),
}

@Serializable
enum class ReaderTheme(val label: String) {
    PAPER("Бумага"),
    SEPIA("Сепия"),
    SLATE("Сланец"),
    INK("Чернила"),
}

@Serializable
enum class ProxyProtocol(val label: String) {
    DIRECT("Прямое"),
    SOCKS5("SOCKS5"),
    HTTP("HTTP"),
}

@Serializable
enum class HomeBackgroundType(val label: String) {
    THEME_SURFACE("Из темы"),
    CUSTOM_COLOR("Цвет"),
    IMAGE_FILE("Рисунок"),
}

@Serializable
data class SearchEngineEntry(
    val id: String,
    val name: String,
    val urlTemplate: String, // e.g. "https://www.google.com/search?q={query}" or "%s"
    val isBuiltIn: Boolean = false,
) {
    fun buildSearchUrl(query: String, encodedQuery: String): String {
        return when {
            urlTemplate.contains("{query}") -> urlTemplate.replace("{query}", encodedQuery)
            urlTemplate.contains("%s") -> urlTemplate.replace("%s", encodedQuery)
            else -> urlTemplate + encodedQuery
        }
    }
}

/**
 * OOP AI Hierarchy:
 * 1) AiProvider — holds provider identity, baseUrl, default proxy & sub-provider support.
 * 2) AiApiKey — references AiProvider, stores encrypted secretKey & optional overrides.
 * 3) AiModelConfig — references AiApiKey, holds modelId, metadata, benchmarks & optional preferredSubProvider.
 */
@Serializable
data class AiProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val defaultProxyProfileId: String = "global",
    val supportsSubProviders: Boolean = false,
    val notes: String = "",
)

@Serializable
data class AiApiKey(
    val id: String,
    val label: String,
    val providerId: String,
    val secretKey: String = "",
    val baseUrlOverride: String? = null,
    val proxyProfileIdOverride: String? = null,
)

@Serializable
data class AiModelMetadata(
    val contextWindow: String = "",
    val maxOutputTokens: Int? = null,
    val description: String = "",
    val tags: List<String> = emptyList(),
)

@Serializable
data class AiModelConfig(
    val id: String,
    val modelId: String,
    val displayName: String,
    val apiKeyId: String,
    val role: AiModelRole,
    val supportsVision: Boolean = false,
    val preferredSubProvider: String? = null,
    val priority: Int = 1,
    val enabled: Boolean = true,
    val proxyProfileIdOverride: String? = null,
    val metadata: AiModelMetadata = AiModelMetadata(),
    val benchmark: ModelBenchmarkDto = ModelBenchmarkDto(),
)

data class ResolvedAiModelRuntime(
    val model: AiModelConfig,
    val apiKey: AiApiKey,
    val provider: AiProvider,
    val effectiveBaseUrl: String,
    val effectiveSecretKey: String,
    val effectiveProxyProfileId: String,
    val effectiveProxyUri: String?,
)

@Serializable
data class BrowserProfile(
    val id: String,
    val name: String,
    val initials: String,
    val homepageUrl: String = "https://www.google.com",
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val defaultProxyId: String = "direct",
)

@Serializable
data class TabGroup(
    val id: String,
    val name: String,
    val colorKey: String = "blue",
    val collapsed: Boolean = false,
)

@Serializable
data class BrowserTabState(
    val id: String,
    val profileId: String,
    val url: String = "https://www.google.com",
    val title: String = "Новая вкладка",
    val groupId: String? = null,
    val pinned: Boolean = false,
    val sleeping: Boolean = false,
    val frozen: Boolean = false,
    val desktopMode: Boolean = false,
    val readerMode: Boolean = false,
    val incognito: Boolean = false,
    val incognitoProxyEnabled: Boolean = true,
    val scrollPositionY: Int = 0,
    val translationMode: TranslationMode = TranslationMode.OFF,
    val targetLanguage: String = "ru",
    val translationShowingOriginal: Boolean = false,
    val lastLoadError: String? = null,
    val lastErrorIsProxy: Boolean = false,
    val offlineEntryId: String? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val customAgentCss: String? = null,
    val customAgentBanner: String? = null,
    val lastActiveAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ClosedTabRecord(
    val tab: BrowserTabState,
    val closedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class BookmarkEntry(
    val id: String,
    val title: String,
    val url: String,
    val folder: String = "Общее",
    val tags: List<String> = emptyList(),
    val note: String = "",
    val pinnedOnNewTab: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ReadingListEntry(
    val id: String,
    val url: String,
    val title: String,
    val excerpt: String = "",
    val offlineHtmlPath: String = "",
    val offlineText: String = "",
    val savedScrollPct: Int = 0,
    val offlineSizeKb: Int = 0,
    val completed: Boolean = false,
    val savedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class HistoryEntry(
    val id: String,
    val title: String,
    val url: String,
    val host: String,
    val visitedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class DownloadTaskEntry(
    val id: String,
    val filename: String,
    val sourceUrl: String,
    val localPath: String,
    val kind: String = "file",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val resumable: Boolean = true,
    val paused: Boolean = false,
    val completed: Boolean = false,
    val failedMessage: String? = null,
    val summary: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class PasswordVaultEntry(
    val id: String,
    val domain: String,
    val username: String,
    val password: String,
    val note: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ProxyProfile(
    val id: String,
    val name: String,
    val protocol: ProxyProtocol,
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
    val countryCode: String = "DIRECT",
    val latencyMs: Long = 0,
    val reachable: Boolean = true,
    val testStatus: String = "Настроен",
) {
    fun toUri(): String? = when (protocol) {
        ProxyProtocol.DIRECT -> null
        ProxyProtocol.SOCKS5 -> {
            val auth = if (username.isNotBlank()) "${username}:${password}@" else ""
            "socks5h://$auth$host:$port"
        }
        ProxyProtocol.HTTP -> {
            val auth = if (username.isNotBlank()) "${username}:${password}@" else ""
            "http://$auth$host:$port"
        }
    }
}

@Serializable
data class SiteProxyRule(
    val id: String,
    val domainPattern: String,
    val proxyProfileId: String,
    val proxyAllSubresources: Boolean = true,
    val enabled: Boolean = true,
)

@Serializable
data class AdBlockConfig(
    val adGuardEnabled: Boolean = true,
    val uBlockEnabled: Boolean = true,
    val stripTrackingParams: Boolean = true,
    val adGuardBase: Boolean = true,
    val adGuardTracking: Boolean = true,
    val adGuardAnnoyances: Boolean = true,
    val uBlockFilters: Boolean = true,
    val uBlockPrivacy: Boolean = true,
    val easyListRu: Boolean = true,
    val customRules: List<String> = emptyList(),
    val totalBlockedCount: Long = 0L,
)

@Serializable
data class BlockedTrackerEvent(
    val id: String,
    val domain: String,
    val url: String,
    val rule: String,
    val engine: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

@Serializable
data class FingerprintConfig(
    val userAgentPreset: String = "android_chrome",
    val customUserAgent: String =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
    val acceptLanguage: String = "ru-RU,ru;q=0.9,en-US;q=0.7",
    val sendClientHints: Boolean = false,
    val canvasNoise: Boolean = true,
    val audioContextNoise: Boolean = true,
    val webglSpoof: Boolean = true,
    val webglVendor: String = "ARM Mali-G715 (Normalized)",
    val webrtcPolicy: String = "disable_non_proxied",
    val hardwareConcurrency: Int = 8,
    val deviceMemoryGb: Int = 8,
    val referrerPolicy: String = "strict-origin",
    val sendDnt: Boolean = true,
    val sendGpc: Boolean = true,
    val blockThirdPartyCookies: Boolean = true,
)

@Serializable
data class SitePermissionEntry(
    val host: String,
    val camera: Boolean = false,
    val microphone: Boolean = false,
    val geolocation: Boolean = false,
    val notifications: Boolean = false,
    val clipboard: Boolean = false,
)

@Serializable
data class ConcurrencyAndCacheSettings(
    val maxParallelAiRequests: Int = 4,
    val textChunkMinChars: Int = 25_000,
    val textChunkMaxChars: Int = 30_000,
    val maxRetries: Int = 2,
    val enableFallbackModel: Boolean = true,
    val enableDecisionModelOptimization: Boolean = true,
    val imageCompressionEnabled: Boolean = true,
    val imageCompressionFormat: String = "WebP",
    val webpQuality: Int = 78,
    val maxImageDimensionPx: Int = 1280,
    val maxCacheBudgetMb: Int = 512,
    val perSiteQuotaMb: Int = 64,
    val cacheTtlHours: Int = 48,
    val autoSleepTabsMinutes: Int = 15,
)

@Serializable
data class AiLogVisibilityConfig(
    // Identity & cost group
    val showProviderAndProxy: Boolean = true,
    val showModel: Boolean = true,
    val showProxy: Boolean = true,
    val showCost: Boolean = true,
    val showSavings: Boolean = true,
    // Tokens group
    val showTokens: Boolean = true,
    val showInputTokens: Boolean = true,
    val showCachedTokens: Boolean = true,
    val showOutputTokens: Boolean = true,
    val showTotalTokens: Boolean = true,
    // Speed group
    val showTtftAndSpeed: Boolean = true,
    val showDuration: Boolean = true,
    val showStageTimings: Boolean = true,
    // Request content group
    val showPromptTextBlocks: Boolean = true,
    val showPromptImages: Boolean = true,
    val showProvidedTools: Boolean = true,
    // Response content group
    val showResponse: Boolean = true,
    val showReasoning: Boolean = true,
    val showCalledTools: Boolean = true,
    val showToolDescriptions: Boolean = true,
    val showErrorMessages: Boolean = true,
) {
    companion object {
        fun allFields(): AiLogVisibilityConfig = AiLogVisibilityConfig()

        fun metricsOnly(): AiLogVisibilityConfig = AiLogVisibilityConfig(
            showPromptTextBlocks = false,
            showPromptImages = false,
            showProvidedTools = false,
            showResponse = false,
            showReasoning = false,
            showCalledTools = false,
            showToolDescriptions = false,
            showErrorMessages = false,
        )
    }
}

@Serializable
data class ReaderPreferences(
    val fontFamily: String = "serif",
    val fontSizeSp: Int = 19,
    val lineWidthDp: Int = 680,
    val narrowColumn: Boolean = false,
    val compactText: Boolean = false,
    val theme: ReaderTheme = ReaderTheme.PAPER,
)

@Serializable
data class CustomizationConfig(
    val homepageUrl: String = "https://www.google.com",
    val theme: ThemePreference = ThemePreference.SYSTEM,
    val accentColorHex: String = "#155B5D",
    val activeSearchEngineId: String = "duckduckgo",
    val homeSearchEngineId: String = "duckduckgo",
    val searchEngines: List<SearchEngineEntry> = DefaultData.defaultSearchEngines,
    val homeBackgroundType: HomeBackgroundType = HomeBackgroundType.THEME_SURFACE,
    val homeBackgroundColorHex: String = "#E3EADF",
    val homeBackgroundImagePath: String? = null,
    val homeWallpaperPreset: String = "Берег",
    val homeWallpaperPosition: String = "По центру",
    val homeBackgroundDimAlpha: Float = 0.20f,
    val homeTextPanelStyle: String = "Из темы",
    val homeTextPanelOpacity: Int = 94,
    val homeConfigured: Boolean = false,
    val showHomeClockWidget: Boolean = false,
    val showHomeSearchWidget: Boolean = false,
    val showHomePinnedWidget: Boolean = true,
    val showRecentOnNewTab: Boolean = true,
    val showShieldStatsOnNewTab: Boolean = false,
    val translationBarHidden: Boolean = false,
)

@Serializable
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
    val domPatchApplied: Boolean = false,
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
    val alt: String = "",
    val hasCachedTranslation: Boolean = false,
    val showingTranslated: Boolean = false,
    val cachedDataUrl: String? = null,
    val originalBytes: Long = 0L,
    val compressedBytes: Long = 0L,
)

@Serializable
data class PointTextTranslationState(
    val originalText: String,
    val translatedText: String? = null,
    val showingTranslated: Boolean = false,
    val cached: Boolean = false,
)

@Serializable
data class AudioTranscriptState(
    val audioUrl: String,
    val title: String,
    val transcript: String = "",
    val loading: Boolean = false,
    val ttsAudioBase64: String? = null,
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

data class UndoBannerState(
    val message: String,
    val undoLabel: String? = null,
    val undoType: String? = null,
)

@Serializable
data class PersistedProfileState(
    val tabs: List<BrowserTabState> = emptyList(),
    val closedTabs: List<ClosedTabRecord> = emptyList(),
    val activeTabId: String = "",
    val tabGroups: List<TabGroup> = emptyList(),
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val readingList: List<ReadingListEntry> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val downloads: List<DownloadTaskEntry> = emptyList(),
    val proxyProfiles: List<ProxyProfile> = emptyList(),
    val siteProxyRules: List<SiteProxyRule> = emptyList(),
    val globalProxyId: String = "direct",
    val incognitoDefaultProxyId: String = "socks-nl",
    val adBlockConfig: AdBlockConfig = AdBlockConfig(),
    val fingerprintConfig: FingerprintConfig = FingerprintConfig(),
    val sitePermissions: List<SitePermissionEntry> = emptyList(),
    val aiProviders: List<AiProvider> = emptyList(),
    val aiApiKeys: List<AiApiKey> = emptyList(),
    val aiModels: List<AiModelConfig> = emptyList(),
    val concurrencySettings: ConcurrencyAndCacheSettings = ConcurrencyAndCacheSettings(),
    val aiLogs: List<AiRequestTelemetryDto> = emptyList(),
    val logVisibility: AiLogVisibilityConfig = AiLogVisibilityConfig(),
    val readerPreferences: ReaderPreferences = ReaderPreferences(),
    val customization: CustomizationConfig = CustomizationConfig(),
    val agentMessages: List<AgentChatMessage> = emptyList(),
    val agentConversations: List<AgentConversation> = emptyList(),
    val activeConversationId: String? = null,
)
