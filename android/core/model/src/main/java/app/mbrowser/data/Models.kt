package app.mbrowser.data

import app.mbrowser.engine.translation.TranslationSettings

import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.ModelBenchmarkDto
import kotlinx.serialization.Serializable

@Serializable
enum class TranslationMode(
    private val enLabel: String,
    private val ruLabel: String,
    private val enDetail: String,
    private val ruDetail: String,
) {
    OFF("Off", "Выкл", "Original page", "Оригинальная страница"),
    MODE_A_TEXT_CHUNKS(
        "Text only",
        "Только текст",
        "Translates headings and paragraphs. Page text will be sent to the provider.",
        "Переводит заголовки и абзацы. Провайдеру отправится текст страницы.",
    ),
    MODE_B_TEXT_AND_BLOCKS(
        "Preserve layout",
        "С сохранением вёрстки",
        "Block translation preserving caption positions on diagrams.",
        "Блочный перевод с сохранением расположения и подписей на схеме.",
    ),
    MODE_C_TEXT_AND_IMAGE_GEN(
        "Text & images",
        "Текст и изображения",
        "Page text and captions inside illustrations. Text and images will be sent to the provider.",
        "Текст страницы и подписи на иллюстрациях. Провайдеру отправятся текст и изображения страницы.",
    ),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
    val detail: String get() = biStr(enDetail, ruDetail)
}

@Serializable
enum class AiModelRole(
    val wire: String,
    private val enLabel: String,
    private val ruLabel: String,
) {
    LLM("llm", "LLM", "LLM"),
    IMAGE_GENERATE("image_generate", "Image generation", "Генерация фото"),
    DECISION("decision", "Decision Model", "Decision Model"),
    ASR("asr", "ASR (Speech to text)", "ASR (Речь в текст)"),
    TTS("tts", "TTS (Text to speech)", "TTS (Текст в речь)"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class ThemePreference(
    private val enLabel: String,
    private val ruLabel: String,
) {
    SYSTEM("System", "Системная"),
    LIGHT("Light", "Светлая"),
    LIGHT_HIGH_CONTRAST("Light high contrast", "Светлая с повышенным контрастом"),
    DARK("Dark", "Тёмная"),
    DARK_HIGH_CONTRAST("Dark high contrast", "Тёмная с повышенным контрастом"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class ReaderTheme(
    private val enLabel: String,
    private val ruLabel: String,
) {
    PAPER("Paper", "Бумага"),
    SEPIA("Sepia", "Сепия"),
    SLATE("Slate", "Сланец"),
    INK("Ink", "Чернила"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class ProxyProtocol(
    private val enLabel: String,
    private val ruLabel: String,
) {
    DIRECT("Direct", "Прямое"),
    SOCKS5("SOCKS5", "SOCKS5"),
    HTTP("HTTP", "HTTP"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
enum class HomeBackgroundType(
    private val enLabel: String,
    private val ruLabel: String,
) {
    THEME_SURFACE("From theme", "Из темы"),
    CUSTOM_COLOR("Color", "Цвет"),
    IMAGE_FILE("Image", "Рисунок"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

@Serializable
data class SearchEngineEntry(
    val id: String,
    val name: String,
    val urlTemplate: String, // e.g. "https://www.google.com/search?q={query}" or "%s"
    val isBuiltIn: Boolean = false,
    val suggestUrlTemplate: String = "",
) {
    fun buildSearchUrl(query: String, encodedQuery: String): String {
        return when {
            urlTemplate.contains("{query}") -> urlTemplate.replace("{query}", encodedQuery)
            urlTemplate.contains("%s") -> urlTemplate.replace("%s", encodedQuery)
            else -> urlTemplate + encodedQuery
        }
    }

    fun buildSuggestUrl(encodedQuery: String): String? {
        if (suggestUrlTemplate.isBlank()) return null
        return when {
            suggestUrlTemplate.contains("{query}") -> suggestUrlTemplate.replace("{query}", encodedQuery)
            suggestUrlTemplate.contains("%s") -> suggestUrlTemplate.replace("%s", encodedQuery)
            else -> suggestUrlTemplate + encodedQuery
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
data class TtsVoice(
    val id: String,
    val name: String,
    val description: String = "",
    val voiceId: String,
    val supportedModelIds: List<String> = emptyList(),
)

data class ResolvedTtsVoice(
    val voice: TtsVoice?,
    val effectiveVoiceId: String,
    val displayName: String,
)

fun voicesForTtsModel(voices: List<TtsVoice>, modelConfigId: String): List<TtsVoice> =
    voices.filter { modelConfigId in it.supportedModelIds }

fun pruneTtsVoices(voices: List<TtsVoice>, models: List<AiModelConfig>): List<TtsVoice> {
    val validTtsModelIds = models.filter { it.role == AiModelRole.TTS }.map { it.id }.toSet()
    return voices.map { v ->
        val cleaned = v.supportedModelIds.filter { it in validTtsModelIds }.distinct()
        if (cleaned == v.supportedModelIds) v else v.copy(supportedModelIds = cleaned)
    }
}

fun resolveEffectiveTtsVoice(
    model: AiModelConfig,
    voices: List<TtsVoice>,
    explicitVoiceEntityId: String? = null,
): ResolvedTtsVoice {
    val compatible = voicesForTtsModel(voices, model.id)
    val explicit = explicitVoiceEntityId?.takeIf { it.isNotBlank() }?.let { id ->
        compatible.firstOrNull { it.id == id }
    }
    val modelDefault = model.ttsConfig.defaultVoiceEntityId?.takeIf { it.isNotBlank() }?.let { id ->
        compatible.firstOrNull { it.id == id }
    }
    val fallbackFirst = if (model.ttsConfig.voiceId.isBlank()) compatible.firstOrNull() else null
    val picked = explicit ?: modelDefault ?: fallbackFirst
    val effectiveId = picked?.voiceId?.trim() ?: model.ttsConfig.voiceId.trim()
    val label = picked?.name?.takeIf { it.isNotBlank() } ?: effectiveId
    return ResolvedTtsVoice(
        voice = picked,
        effectiveVoiceId = effectiveId,
        displayName = label,
    )
}

@Serializable
data class TtsModelConfig(
    val apiFormat: String = "auto", // "auto" | "fish_audio" | "openai" | "elevenlabs"
    val voiceId: String = "",
    val defaultVoiceEntityId: String? = null,
    val audioFormat: String = "mp3",
    val skillName: String = "",
    val skillFilePath: String = "",
    val skillContent: String = "",
    val markupLlmModelId: String? = null,
    val chunkMinChars: Int = 250,
    val chunkMaxChars: Int = 600,
    val bufferAheadMinutes: Int = 3,
)

const val FISH_AUDIO_DEFAULT_SKILL_MD: String = """# Скилл разметки речи для Fish Audio (TTS)

Ты — режиссёр озвучивания аудиокниг. Твоя задача — подготовить фрагмент книги для синтеза речи моделью Fish Audio, расставив теги эмоций, тона и пауз, и вызвать инструмент `synthesize_tts_chunk`.

## Правила разметки
1. **Не изменяй, не сокращай и не перефразируй слова исходного текста.** Все слова книги, имена и знаки препинания должны остаться на месте.
2. Ставь теги строго в круглых скобках на английском языке перед репликой или фразой, к которой они относятся.
3. Не злоупотребляй тегами: 1–3 уместных тега на чанк достаточно, чтобы речь звучала живо и естественно.
4. Для авторского повествования используй нейтральный тон без лишних тегов или `(soft tone)` / `(calm)` при лирическом отступлении.
5. Учитывай контекст предыдущего чанка (если передан), чтобы сохранять интонационную связность, но **никогда не включай текст предыдущего чанка** в `marked_text`.

## Доступные теги Fish Audio
- Эмоции: `(happy)`, `(sad)`, `(angry)`, `(excited)`, `(surprised)`, `(nervous)`, `(confident)`, `(serious)`, `(calm)`
- Подача и интонация: `(whispering)`, `(soft tone)`, `(shouting)`, `(empathetic)`
- Естественные звуки и паузы: `(breath)`, `(sigh)`, `(laughing)`, `(chuckling)`, `(paused)`

## Диалоги
- Реплики персонажей размечай по смыслу сцены (например: `(whispering)` для шёпота, `(angry)` для резкой реплики, `(soft tone)` для утешения).
- Перед важной сменой мысли или паузой допустимо `(breath)` или `(paused)`.

## Вызов инструмента
Всегда вызывай `synthesize_tts_chunk` и передавай полный размеченный текст в `marked_text`, а краткую сводку выбранного тона (на русском, 2–5 слов) в `emotion_summary`."""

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
    val reasoningEffort: String = "low",
    val metadata: AiModelMetadata = AiModelMetadata(),
    val benchmark: ModelBenchmarkDto = ModelBenchmarkDto(),
    val ttsConfig: TtsModelConfig = TtsModelConfig(),
)

data class ResolvedAiModelRuntime(
    val model: AiModelConfig,
    val apiKey: AiApiKey,
    val provider: AiProvider,
    val effectiveBaseUrl: String,
    val effectiveSecretKey: String,
    val effectiveProxyProfileId: String,
    val effectiveProxyUri: String?,
    val connectionScope: String? = null,
)

@Serializable
enum class AiRoutingFeature(
    val wire: String,
    private val enTitle: String,
    private val ruTitle: String,
    private val enDescription: String,
    private val ruDescription: String,
    val defaultRole: AiModelRole,
    val requiresVision: Boolean = false,
    val supportsFallback: Boolean = true,
) {
    TEXT_TRANSLATION(
        wire = "text_translation",
        enTitle = "Text translation",
        ruTitle = "Перевод текста",
        enDescription = "Web pages and selected text snippets",
        ruDescription = "Перевод текста страниц и выделенных фрагментов",
        defaultRole = AiModelRole.LLM,
    ),
    IMAGE_OVERLAY_TRANSLATION(
        wire = "image_overlay",
        enTitle = "Diagrams & layout",
        ruTitle = "Перевод схем и вёрстки",
        enDescription = "Block translation preserving layout (Vision)",
        ruDescription = "Блочный перевод с сохранением вёрстки (Vision)",
        defaultRole = AiModelRole.LLM,
        requiresVision = true,
    ),
    IMAGE_GENERATION(
        wire = "image_generation",
        enTitle = "Image generation & translation",
        ruTitle = "Генерация и перевод изображений",
        enDescription = "Assistant, \"Text & images\" mode & point photo translation",
        ruDescription = "Ассистент, режим «Текст и изображения» и точечный перевод фото",
        defaultRole = AiModelRole.IMAGE_GENERATE,
    ),
    AGENT(
        wire = "agent",
        enTitle = "Assistant",
        ruTitle = "Ассистент",
        enDescription = "Default chat model (auto selection)",
        ruDescription = "Модель по умолчанию для чата (автовыбор)",
        defaultRole = AiModelRole.LLM,
    ),
    DECISION_GATE(
        wire = "decision_gate",
        enTitle = "Decision model",
        ruTitle = "Модель принятия решений",
        enDescription = "Optimizes translation gating & tool selection",
        ruDescription = "Оптимизация запуска перевода и выбора инструментов",
        defaultRole = AiModelRole.DECISION,
        supportsFallback = false,
    ),
    ASR(
        wire = "asr",
        enTitle = "Speech recognition (ASR)",
        ruTitle = "Распознавание речи (ASR)",
        enDescription = "Transcribe audio on the page",
        ruDescription = "Расшифровка аудио со страницы",
        defaultRole = AiModelRole.ASR,
    ),
    TTS(
        wire = "tts",
        enTitle = "Text to speech (TTS)",
        ruTitle = "Озвучивание текста (TTS)",
        enDescription = "Synthesize speech from transcript",
        ruDescription = "Синтез речи по расшифровке",
        defaultRole = AiModelRole.TTS,
        supportsFallback = false,
    ),
    ;

    val title: String get() = biStr(enTitle, ruTitle)
    val description: String get() = biStr(enDescription, ruDescription)
}

data class AiModelRouteResolution(
    val primary: AiModelConfig?,
    val fallback: AiModelConfig?,
    val routedModelId: String?,
    val usingExplicitRoute: Boolean,
    val configuredModelDisabled: Boolean,
)

fun isDecisionOnlySlug(modelId: String): Boolean {
    val slug = modelId.trim().lowercase()
    return slug.contains("pplx-decider") ||
        slug.startsWith("typesafe/jev") ||
        slug.startsWith("cloudflare/clef") ||
        slug.contains("-decider") ||
        slug.contains("/decider")
}

fun isModelSelectableForFeature(feature: AiRoutingFeature, model: AiModelConfig): Boolean {
    if (!model.enabled) return false
    if (isDecisionOnlySlug(model.modelId)) return feature == AiRoutingFeature.DECISION_GATE
    return when (feature) {
        AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> model.role == AiModelRole.LLM && model.supportsVision
        AiRoutingFeature.DECISION_GATE -> model.role == AiModelRole.DECISION || model.role == AiModelRole.LLM
        else -> model.role == feature.defaultRole
    }
}

fun selectableModelsForFeature(
    feature: AiRoutingFeature,
    models: List<AiModelConfig>,
    canResolve: (AiModelConfig) -> Boolean = { true },
): List<AiModelConfig> {
    val eligible = models.filter { isModelSelectableForFeature(feature, it) && canResolve(it) }
    return when (feature) {
        AiRoutingFeature.DECISION_GATE -> eligible.sortedWith(
            compareBy<AiModelConfig> { if (it.role == AiModelRole.DECISION) 0 else 1 }
                .thenBy { it.priority }
        )
        else -> eligible.sortedBy { it.priority }
    }
}

/**
 * Resolves the primary and fallback model configs for an AI feature.
 * Explicit per-feature or per-chat routing overrides only the primary pick
 * while keeping fallback selection non-colliding and preferring reserve models.
 */
fun resolveFeatureModelConfigs(
    feature: AiRoutingFeature,
    models: List<AiModelConfig>,
    routing: Map<String, String>,
    explicitOverrideModelId: String? = null,
    enableFallbackModel: Boolean = true,
    canResolve: (AiModelConfig) -> Boolean = { true },
): AiModelRouteResolution {
    val enabledResolvable = models.filter { it.enabled && canResolve(it) }
    val selectable = selectableModelsForFeature(feature, enabledResolvable)

    val autoPool = resolveAutoPool(feature, enabledResolvable, selectable)

    val routedId = routing[feature.wire]
    val overrideModel = explicitOverrideModelId?.let { id -> selectable.firstOrNull { it.id == id } }
    val routedModel = routedId?.let { id -> selectable.firstOrNull { it.id == id } }
    val configuredModelDisabled = overrideModel == null && routedId != null && routedModel == null &&
        models.any { it.id == routedId }

    val primary = overrideModel ?: routedModel ?: autoPool.firstOrNull()
    val fallback = if (enableFallbackModel && feature.supportsFallback && primary != null) {
        resolveFallbackModel(feature, primary, enabledResolvable)
    } else null

    return AiModelRouteResolution(
        primary = primary,
        fallback = fallback,
        routedModelId = routedId,
        usingExplicitRoute = overrideModel == null && routedModel != null,
        configuredModelDisabled = configuredModelDisabled,
    )
}

private fun resolveAutoPool(
    feature: AiRoutingFeature,
    enabledResolvable: List<AiModelConfig>,
    selectable: List<AiModelConfig>,
): List<AiModelConfig> = when (feature) {
    AiRoutingFeature.DECISION_GATE -> enabledResolvable
        .filter { it.role == AiModelRole.DECISION || isDecisionOnlySlug(it.modelId) }
        .sortedBy { it.priority }
    AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> selectable.ifEmpty {
        enabledResolvable.filter { it.role == AiModelRole.LLM }.sortedBy { it.priority }
    }
    else -> selectable
}

private fun resolveFallbackModel(
    feature: AiRoutingFeature,
    primary: AiModelConfig,
    enabledResolvable: List<AiModelConfig>,
): AiModelConfig? {
    val fallbackCandidates = if (feature == AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION) {
        val visionOthers = enabledResolvable.filter {
            it.id != primary.id && it.role == AiModelRole.LLM && it.supportsVision
        }
        if (primary.supportsVision) visionOthers
        else visionOthers.ifEmpty { enabledResolvable.filter { it.id != primary.id && it.role == AiModelRole.LLM } }
    } else {
        enabledResolvable.filter { it.id != primary.id && it.role == primary.role }
    }
    return fallbackCandidates
        .sortedWith(compareBy<AiModelConfig> { if (it.priority > 1) 0 else 1 }.thenBy { it.priority })
        .firstOrNull()
}

@Serializable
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

    fun sanitized(): ConcurrencyAndCacheSettings = copy(
        autoSleepTabsMinutes = autoSleepTabsMinutes.coerceAtLeast(1),
        maxParallelAiRequests = maxParallelAiRequests.coerceAtLeast(1),
    )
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
