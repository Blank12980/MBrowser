package app.mbrowser.data

import kotlinx.serialization.Serializable

enum class PluginCapabilityRisk(private val enLabel: String, private val ruLabel: String) {
    STANDARD("Standard", "Обычный"),
    ELEVATED("Elevated", "Повышенный"),
    HIGH("High", "Высокий"),
    ;

    val label: String get() = biStr(enLabel, ruLabel)
}

data class PluginCapabilityMeta(
    val wireId: String,
    val risk: PluginCapabilityRisk,
    private val enLabel: String,
    private val ruLabel: String,
    private val enDetail: String,
    private val ruDetail: String,
) {
    val label: String get() = biStr(enLabel, ruLabel)
    val detail: String get() = biStr(enDetail, ruDetail)
}

object PluginCapabilities {
    private val entries: Map<String, PluginCapabilityMeta> = listOf(
        cap("network.intercept", PluginCapabilityRisk.HIGH, "Network interception", "Перехват сети",
            "Block, redirect, or clean network requests", "Блокировка, перенаправление и очистка сетевых запросов"),
        cap("network.headers", PluginCapabilityRisk.HIGH, "HTTP headers", "HTTP-заголовки",
            "Modify safe request and response headers", "Изменение безопасных заголовков запросов и ответов"),
        cap("proxy.override", PluginCapabilityRisk.HIGH, "Proxy routing", "Маршруты прокси",
            "Override per-site proxy decisions", "Переопределение правил прокси для сайтов"),
        cap("fingerprint.override", PluginCapabilityRisk.HIGH, "Anti-fingerprint policy", "Политика анти-фингерпринта",
            "Append fingerprint hardening scripts", "Добавление скриптов защиты от отпечатка браузера"),
        cap("dom.js", PluginCapabilityRisk.HIGH, "Page JavaScript", "JavaScript на страницах",
            "Execute custom JS inside loaded web pages", "Выполнение пользовательского JS на открытых страницах"),
        cap("http.fetch", PluginCapabilityRisk.HIGH, "External HTTPS fetch", "Внешние HTTPS-запросы",
            "Fetch public HTTPS endpoints outside Incognito", "Выполнение HTTPS-запросов вне режима инкогнито"),
        cap("adblock.override", PluginCapabilityRisk.ELEVATED, "AdBlock override", "Переопределение AdBlock",
            "Force block or allow requests in AdBlock", "Принудительная блокировка или пропуск запросов в AdBlock"),
        cap("dom.read", PluginCapabilityRisk.ELEVATED, "Read page info", "Чтение данных страницы",
            "Observe active page URL, title, and selection", "Получение URL, заголовка и выделения страницы"),
        cap("dom.write", PluginCapabilityRisk.ELEVATED, "Page CSS & DOM ops", "CSS и DOM-операции",
            "Inject declarative CSS and allowlisted DOM operations", "Применение декларативного CSS и безопасных DOM-правок"),
        cap("navigation.intercept", PluginCapabilityRisk.ELEVATED, "Navigation rules", "Перехват навигации",
            "Rewrite, cancel, or redirect omnibox commands", "Переписывание и отмена переходов из адресной строки"),
        cap("tabs.write", PluginCapabilityRisk.ELEVATED, "Manage tabs", "Управление вкладками",
            "Open, reload, or close browser tabs", "Открытие, перезагрузка и закрытие вкладок"),
        cap("bookmarks.write", PluginCapabilityRisk.ELEVATED, "Edit bookmarks", "Изменение закладок",
            "Add or remove bookmarks", "Добавление и удаление закладок"),
        cap("downloads.intercept", PluginCapabilityRisk.ELEVATED, "Download hooks", "Перехват загрузок",
            "Block or rename outgoing downloads", "Блокировка или переименование загружаемых файлов"),
        cap("settings.write", PluginCapabilityRisk.ELEVATED, "Browser settings", "Изменение настроек",
            "Update safe allowlisted appearance/reader settings", "Изменение безопасных настроек темы и чтения"),
        cap("ai.hooks", PluginCapabilityRisk.ELEVATED, "AI prompt/response", "Хуки ИИ-ассистента",
            "Modify assistant prompts, context, and replies", "Коррекция промптов, контекста и ответов ассистента"),
        cap("ai.tools", PluginCapabilityRisk.ELEVATED, "AI agent tools", "Инструменты ИИ-агента",
            "Expose callable tools to the AI assistant", "Добавление инструментов для вызова ИИ-агентом"),
        cap("ai.models", PluginCapabilityRisk.ELEVATED, "AI model packs", "Паки моделей ИИ",
            "Contribute cloud providers, presets, and SHA-256 local model packs",
            "Добавление облачных провайдеров, пресетов и локальных паков моделей с SHA-256"),
        cap("ai.routing", PluginCapabilityRisk.ELEVATED, "AI routing", "Маршрутизация ИИ",
            "Select primary/fallback models and generation limits (respects offline-only)",
            "Выбор основной/резервной модели и лимитов генерации с соблюдением офлайн-режима"),
        cap("ai.transport", PluginCapabilityRisk.HIGH, "AI network transport", "Сетевой доступ ИИ",
            "Override AI HTTPS gateway, proxy, auth headers, and request fields",
            "Переопределение HTTPS-шлюза ИИ, прокси, заголовков авторизации и параметров запроса"),
        cap("translation.hooks", PluginCapabilityRisk.ELEVATED, "Translation hooks", "Хуки перевода",
            "Transform text blocks before/after translation", "Обработка блоков до и после перевода"),
        cap("documents.hooks", PluginCapabilityRisk.ELEVATED, "Reader & documents", "Читалка и документы",
            "Modify Reader mode, book, PDF, and TTS text", "Коррекция текста в режиме чтения, книгах и TTS"),
        cap("tabs.read", PluginCapabilityRisk.STANDARD, "Read tab events", "События вкладок",
            "Observe tab lifecycle events", "Наблюдение за жизненным циклом вкладок"),
        cap("bookmarks.read", PluginCapabilityRisk.STANDARD, "Read bookmarks", "Чтение закладок",
            "Read bookmark metadata", "Чтение списка закладок"),
        cap("settings.read", PluginCapabilityRisk.STANDARD, "Read settings", "Чтение настроек",
            "Read non-sensitive browser settings", "Чтение несекретных настроек браузера"),
        cap("ui.menu", PluginCapabilityRisk.STANDARD, "Browser menu items", "Пункты меню",
            "Add action entries to the browser menu", "Добавление кнопок в меню браузера"),
        cap("ui.settings", PluginCapabilityRisk.STANDARD, "Plugin settings UI", "Настройки плагина",
            "Display declarative configuration screen", "Отображение экрана настроек плагина"),
        cap("ui.theme", PluginCapabilityRisk.STANDARD, "Theme accent override", "Акцент темы",
            "Suggest a WCAG-checked theme accent color", "Предложение акцентного цвета темы с проверкой WCAG"),
        cap("ui.widgets", PluginCapabilityRisk.STANDARD, "Start-page widgets", "Виджеты стартовой",
            "Display declarative cards on the New Tab page", "Показ карточек на стартовой странице"),
        cap("storage.kv", PluginCapabilityRisk.STANDARD, "Isolated KV storage", "Изолированное хранилище",
            "Persist up to 2 MiB private to this plugin (no SecureVault access)",
            "Хранение до 2 МиБ внутри плагина без доступа к паролям и SecureVault"),
    ).associateBy { it.wireId }

    const val AI_TRANSPORT_CAPABILITY = "ai.transport"
    val AI_MODEL_ROUTING_CAPABILITIES: Set<String> = setOf("ai.models", "ai.routing", "ai.transport")
    val AI_CAPABILITIES: Set<String> = setOf("ai.models", "ai.routing", "ai.transport", "ai.hooks", "ai.tools")

    fun describe(wireId: String): PluginCapabilityMeta = entries[wireId] ?: PluginCapabilityMeta(
        wireId = wireId,
        risk = PluginCapabilityRisk.HIGH,
        enLabel = wireId,
        ruLabel = wireId,
        enDetail = "Custom plugin capability",
        ruDetail = "Нестандартное разрешение плагина",
    )

    private fun cap(
        wireId: String,
        risk: PluginCapabilityRisk,
        enLabel: String,
        ruLabel: String,
        enDetail: String,
        ruDetail: String,
    ) = PluginCapabilityMeta(wireId, risk, enLabel, ruLabel, enDetail, ruDetail)
}

@Serializable
data class BundledPluginCatalogEntry(
    val id: String = "",
    val name: String = "",
    val version: String = "",
    val author: String = "",
    val description: String = "",
    val descriptionRu: String = "",
    val assetFile: String = "",
    val packageSha256: String = "",
    val wasmSha256: String = "",
    val sizeBytes: Long = 0L,
    val capabilities: List<String> = emptyList(),
    val hooks: List<String> = emptyList(),
)

data class PluginUiMenuItem(
    val pluginId: String,
    val actionId: String,
    val label: String,
    val labelRu: String,
    val subtitle: String,
    val subtitleRu: String,
    val icon: String,
    val badge: String,
) {
    fun localizedLabel(): String = biStr(label, labelRu.ifBlank { label })
    fun localizedSubtitle(): String = biStr(subtitle, subtitleRu.ifBlank { subtitle })
}

data class PluginUiWidgetCard(
    val pluginId: String,
    val widgetId: String,
    val title: String,
    val titleRu: String,
    val body: String,
    val bodyRu: String,
    val badge: String,
    val actionId: String,
    val actionLabel: String,
    val actionLabelRu: String,
) {
    fun localizedTitle(): String = biStr(title, titleRu.ifBlank { title })
    fun localizedBody(): String = biStr(body, bodyRu.ifBlank { body })
    fun localizedActionLabel(): String = biStr(actionLabel, actionLabelRu.ifBlank { actionLabel })
}

data class PluginThemeOverride(
    val accentColorHex: String,
    val pluginId: String,
)

data class PluginProxyRuleOverride(
    val domainPattern: String,
    val proxyUri: String,
    val proxyAllSubresources: Boolean,
    val pluginId: String,
)

data class PluginUiContributionState(
    val menuItems: List<PluginUiMenuItem> = emptyList(),
    val widgets: List<PluginUiWidgetCard> = emptyList(),
    val themeOverride: PluginThemeOverride? = null,
    val extraCosmeticCss: String = "",
    val proxyRules: List<PluginProxyRuleOverride> = emptyList(),
)
