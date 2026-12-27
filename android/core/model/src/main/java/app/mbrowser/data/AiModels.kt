package app.mbrowser.data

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
        enabledResolvable
            .filter { it.role == AiModelRole.LLM && !isDecisionOnlySlug(it.modelId) }
            .sortedBy { it.priority }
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

