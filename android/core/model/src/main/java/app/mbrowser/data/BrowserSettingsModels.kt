package app.mbrowser.data

import app.mbrowser.engine.translation.TranslationSettings
import kotlinx.serialization.Serializable

data class BrowserProfile(
    val id: String,
    val name: String,
    val initials: String,
    val homepageUrl: String = "https://www.google.com",
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val defaultProxyId: String = "direct",
    val avatarPath: String? = null,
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
    val translationUsesGoogle: Boolean = false,
    val lastLoadError: String? = null,
    val lastErrorIsProxy: Boolean = false,
    val insecureConnectionWarning: String? = null,
    val isConnectionSecure: Boolean = true,
    val savedSessionState: String? = null,
    val offlineEntryId: String? = null,
    val offlineFilePath: String? = null,
    val offlineSourceUrl: String? = null,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isPdfPage: Boolean = false,
    val customAgentCss: String? = null,
    val customAgentBanner: String? = null,
    val lastActiveAtMs: Long = System.currentTimeMillis(),
    val isNewTabHome: Boolean = false,
) {
    val isOffline: Boolean
        get() = offlineEntryId != null || url.startsWith("offline://") || url.startsWith("archive://")
}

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
    val updatedAtMs: Long = 0L,
) {
    val effectiveUpdatedAtMs: Long
        get() = maxOf(updatedAtMs, createdAtMs)
}

@Serializable
data class ReadingListEntry(
    val id: String,
    val url: String,
    val title: String,
    val excerpt: String = "",
    val offlineHtmlPath: String = "",
    val offlineText: String = "",
    val savedScrollPct: Int = 0,
    val savedScrollY: Int = 0,
    val offlineSizeKb: Int = 0,
    val completed: Boolean = false,
    val savedAtMs: Long = System.currentTimeMillis(),
    val progressUpdatedAtMs: Long = 0L,
)

@Serializable
data class HistoryEntry(
    val id: String,
    val title: String,
    val url: String,
    val host: String,
    val visitedAtMs: Long = System.currentTimeMillis(),
)

fun List<HistoryEntry>.consecutiveVisits(): List<List<HistoryEntry>> {
    val groups = mutableListOf<MutableList<HistoryEntry>>()
    for (entry in this) {
        val previous = groups.lastOrNull()
        if (previous?.first()?.url == entry.url) previous.add(entry)
        else groups.add(mutableListOf(entry))
    }
    return groups
}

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
    val notificationPrivate: Boolean = false,
    val requiredProxyId: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    @kotlinx.serialization.Transient val speedBytesPerSec: Long = 0L,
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
    fun toUri(): String? {
        val scheme = when (protocol) {
            ProxyProtocol.DIRECT -> return null
            ProxyProtocol.SOCKS5 -> "socks5h"
            ProxyProtocol.HTTP -> "http"
        }
        val server = host.removeSurrounding("[", "]").let { if (':' in it) "[$it]" else it }
        fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        val credentials = if (username.isNotBlank()) "${encode(username)}:${encode(password)}@" else ""
        return "$scheme://$credentials$server:$port"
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
    val autoUpdateSubscriptions: Boolean = true,
    val lastSubscriptionsUpdateMs: Long = 0L,
    val subscriptionRuleCounts: Map<String, Int> = emptyMap(),
    val subscriptionUpdatedAtMs: Map<String, Long> = emptyMap(),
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
    val userAgentPreset: String = "default",
    val customUserAgent: String = "",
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
    val timezoneOverride: String = "",
    val screenWidthOverride: Int = 0,
    val screenHeightOverride: Int = 0,
    val devicePixelRatioOverride: Double = 0.0,
    val spoofFonts: Boolean = false,
    val platformOverride: String = "",
    val customHeadersJson: String = "",
    val spoofWebgl2: Boolean = true,
    val spoofCanvasReadback: Boolean = true,
) {
    companion object {
        const val LEGACY_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}

@Serializable
enum class CameraLocationMode(
    private val enLabel: String,
    private val ruLabel: String,
) {
    NONE("No geolocation", "Без геолокации"),
    PRESET("Selected city", "Выбранный город"),
    CUSTOM("Custom coordinates", "Свои координаты"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
data class CameraPrivacyConfig(
    val locationMode: CameraLocationMode = CameraLocationMode.NONE,
    val presetId: String = "amsterdam",
    val customLatitude: Double = 52.3676,
    val customLongitude: Double = 4.9041,
    val customPlaceLabel: String = "",
    val stripDeviceMetadata: Boolean = true,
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
    val autoSleepTabsMinutes: Int = 5,
    val downloadConnections: Int = 4,
    val modelDownloadsUnmeteredOnly: Boolean = false,
    val downloadOverWifiAndMobile: Boolean = false,
    val browserHttp3Experiment: Boolean = false,
    val browserDohResolver: String = "",
) {
    fun withRecommendedLimits(): ConcurrencyAndCacheSettings {
        val defaults = ConcurrencyAndCacheSettings()
        return copy(
            maxParallelAiRequests = defaults.maxParallelAiRequests,
            textChunkMinChars = defaults.textChunkMinChars,
            textChunkMaxChars = defaults.textChunkMaxChars,
            maxRetries = defaults.maxRetries,
            webpQuality = defaults.webpQuality,
            maxImageDimensionPx = defaults.maxImageDimensionPx,
            maxCacheBudgetMb = defaults.maxCacheBudgetMb,
            perSiteQuotaMb = defaults.perSiteQuotaMb,
            cacheTtlHours = defaults.cacheTtlHours,
            autoSleepTabsMinutes = defaults.autoSleepTabsMinutes,
            downloadConnections = defaults.downloadConnections,
        )
    }

    fun sanitized(): ConcurrencyAndCacheSettings {
        val safeMinChunk = textChunkMinChars.coerceIn(1, MAX_TEXT_CHUNK_CHARS)
        val safeMaxChunk = textChunkMaxChars.coerceIn(safeMinChunk, MAX_TEXT_CHUNK_CHARS)
        val safeBudget = maxCacheBudgetMb.coerceIn(1, MAX_CACHE_BUDGET_MB)
        return copy(
            maxParallelAiRequests = maxParallelAiRequests.coerceIn(1, MAX_PARALLEL_AI_REQUESTS),
            textChunkMinChars = safeMinChunk,
            textChunkMaxChars = safeMaxChunk,
            maxRetries = maxRetries.coerceIn(0, MAX_AI_RETRIES),
            webpQuality = webpQuality.coerceIn(1, MAX_WEBP_QUALITY),
            maxImageDimensionPx = maxImageDimensionPx.coerceIn(MIN_IMAGE_DIMENSION_PX, MAX_IMAGE_DIMENSION_PX),
            maxCacheBudgetMb = safeBudget,
            perSiteQuotaMb = perSiteQuotaMb.coerceIn(1, safeBudget),
            cacheTtlHours = cacheTtlHours.coerceIn(1, MAX_CACHE_TTL_HOURS),
            autoSleepTabsMinutes = autoSleepTabsMinutes.coerceIn(1, MAX_AUTO_SLEEP_MINUTES),
            downloadConnections = downloadConnections.coerceIn(1, MAX_DOWNLOAD_CONNECTIONS),
        )
    }

    private companion object {
        const val MAX_PARALLEL_AI_REQUESTS = 32
        const val MAX_TEXT_CHUNK_CHARS = 500_000
        const val MAX_AI_RETRIES = 10
        const val MAX_WEBP_QUALITY = 100
        const val MIN_IMAGE_DIMENSION_PX = 64
        const val MAX_IMAGE_DIMENSION_PX = 8_192
        const val MAX_CACHE_BUDGET_MB = 65_536
        const val MAX_CACHE_TTL_HOURS = 8_760
        const val MAX_AUTO_SLEEP_MINUTES = 10_080
        const val MAX_DOWNLOAD_CONNECTIONS = 16
    }
}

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
    val showResponseImages: Boolean = true,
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
            showResponseImages = false,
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
enum class ChromeRevealMode(
    private val enLabel: String,
    private val ruLabel: String,
    private val enShortLabel: String,
    private val ruShortLabel: String,
    private val enSubtitle: String,
    private val ruSubtitle: String,
) {
    SCROLL_OR_DOUBLE_TAP(
        enLabel = "Scroll up or double-tap",
        ruLabel = "Прокрутка вверх или двойной тап",
        enShortLabel = "Scroll / 2× tap",
        ruShortLabel = "Прокрутка / 2× тап",
        enSubtitle = "Toolbar returns on scroll up, double-tap, or Back button",
        ruSubtitle = "Шапка возвращается при прокрутке вверх, двойном нажатии или кнопке «Назад»",
    ),
    DOUBLE_TAP_ONLY(
        enLabel = "Double-tap only",
        ruLabel = "Только двойной тап",
        enShortLabel = "2× tap",
        ruShortLabel = "2× тап",
        enSubtitle = "Scrolling up won't reveal the toolbar — great for manga & long feeds",
        ruSubtitle = "Прокрутка вверх не открывает шапку — удобно для манги и длинных лент",
    ),
    TRIPLE_TAP_ONLY(
        enLabel = "Triple-tap only",
        ruLabel = "Только тройной тап",
        enShortLabel = "3× tap",
        ruShortLabel = "3× тап",
        enSubtitle = "Toolbar returns only on triple-tap or Back button",
        ruSubtitle = "Шапка возвращается только по тройному тапу или кнопке «Назад»",
    ),
    MANUAL_ONLY(
        enLabel = "Back button only",
        ruLabel = "Только кнопка «Назад»",
        enShortLabel = "Back button",
        ruShortLabel = "Кнопка «Назад»",
        enSubtitle = "Page gestures never show the toolbar; restore with Back button",
        ruSubtitle = "Жесты по странице не открывают шапку; вернуть можно кнопкой «Назад»",
    ),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
    val shortLabel: String get() = biStr(enShortLabel, ruShortLabel)
    val subtitle: String get() = biStr(enSubtitle, ruSubtitle)
}

private const val SCROLL_LOW_HIDE_DP = 112
private const val SCROLL_LOW_SHOW_DP = 136
private const val SCROLL_MEDIUM_HIDE_DP = 72
private const val SCROLL_MEDIUM_SHOW_DP = 92
private const val SCROLL_HIGH_HIDE_DP = 48
private const val SCROLL_HIGH_SHOW_DP = 60

@Serializable
enum class ChromeScrollSensitivity(
    private val enLabel: String,
    private val ruLabel: String,
    val hideThresholdDp: Int,
    val showThresholdDp: Int,
) {
    LOW("Low (reading)", "Низкая (для чтения)", SCROLL_LOW_HIDE_DP, SCROLL_LOW_SHOW_DP),
    MEDIUM("Standard", "Обычная", SCROLL_MEDIUM_HIDE_DP, SCROLL_MEDIUM_SHOW_DP),
    HIGH("High", "Высокая", SCROLL_HIGH_HIDE_DP, SCROLL_HIGH_SHOW_DP),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
data class CustomizationConfig(
    val homepageUrl: String = "https://www.google.com",
    val theme: ThemePreference = ThemePreference.SYSTEM,
    val accentColorHex: String = "",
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
    val bannerDurationSeconds: Int = 5,
    val autoHideChrome: Boolean = true,
    val chromePinned: Boolean = false,
    val chromeRevealMode: ChromeRevealMode = ChromeRevealMode.SCROLL_OR_DOUBLE_TAP,
    val chromeToggleCooldownMs: Int = 750,
    val chromeScrollSensitivity: ChromeScrollSensitivity = ChromeScrollSensitivity.MEDIUM,
    val chromeHideOnSingleTap: Boolean = true,
    val keepChromeHiddenOnSameHostNavigation: Boolean = true,
    val keyboardOverlaysContent: Boolean = false,
    val pullToRefreshEnabled: Boolean = false,
    val openHomepageUrlOnHomeButton: Boolean = false,
    val cacheSiteImagesByDefault: Boolean = false,
    val autoCheckUpdates: Boolean = true,
    val includePrereleaseUpdates: Boolean = false,
    val lastUpdateCheckAtMs: Long = 0L,
    val lastKnownRemoteVersion: String = "",
    val searchSuggestionsEnabled: Boolean = false,
    val biometricLockPasswords: Boolean = false,
    val biometricLockIncognito: Boolean = false,
)

