package app.mbrowser.data

object DefaultData {
    val defaultProfiles = listOf(
        BrowserProfile(
            id = "profile-personal",
            name = "Личный",
            initials = "ЛИ",
            homepageUrl = "https://duckduckgo.com",
            themePreference = ThemePreference.SYSTEM,
            defaultProxyId = "direct",
        ),
        BrowserProfile(
            id = "profile-work",
            name = "Работа",
            initials = "РБ",
            homepageUrl = "https://duckduckgo.com",
            themePreference = ThemePreference.LIGHT,
            defaultProxyId = "socks-nl",
        ),
        BrowserProfile(
            id = "profile-research",
            name = "Исследования",
            initials = "ИС",
            homepageUrl = "https://duckduckgo.com",
            themePreference = ThemePreference.DARK,
            defaultProxyId = "http-edge",
        ),
    )

    val defaultSearchEngines = listOf(
        SearchEngineEntry(id = "duckduckgo", name = "DuckDuckGo", urlTemplate = "https://duckduckgo.com/?q={query}", isBuiltIn = true),
        SearchEngineEntry(id = "yandex", name = "Поиск Яндекса", urlTemplate = "https://yandex.ru/search/?text={query}", isBuiltIn = true),
        SearchEngineEntry(id = "google", name = "Google", urlTemplate = "https://www.google.com/search?q={query}", isBuiltIn = true),
        SearchEngineEntry(id = "bing", name = "Bing", urlTemplate = "https://www.bing.com/search?q={query}", isBuiltIn = true),
    )

    data class AccentColorPreset(val name: String, val hex: String)

    val accentPresets = listOf(
        AccentColorPreset("Морской", "#155B5D"),
        AccentColorPreset("Кобальт", "#0A66C2"),
        AccentColorPreset("Шалфей", "#365F3D"),
        AccentColorPreset("Слива", "#54436E"),
        AccentColorPreset("Охра", "#825313"),
        AccentColorPreset("Терракота", "#922E2C"),
    )

    data class ProviderTemplate(val name: String, val baseUrl: String, val supportsSubProviders: Boolean)

    // Optional helpers inside "Add Provider"; zero template models are pre-installed.
    val providerPresets = listOf(
        ProviderTemplate("OpenRouter", "https://openrouter.ai/api/v1", supportsSubProviders = true),
        ProviderTemplate("OpenAI", "https://api.openai.com/v1", supportsSubProviders = false),
        ProviderTemplate("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", supportsSubProviders = false),
        ProviderTemplate("Anthropic (OpenAI-compat)", "https://api.anthropic.com/v1", supportsSubProviders = false),
        ProviderTemplate("DeepSeek", "https://api.deepseek.com/v1", supportsSubProviders = false),
    )

    val defaultAdGuardRules = listOf(
        "||doubleclick.net^\$third-party",
        "||googlesyndication.com^",
        "||googleadservices.com^",
        "||adservice.google.com^",
        "||mc.yandex.ru^",
        "||an.yandex.ru^",
        "||adfox.yandex.ru^",
        "||criteo.com^\$third-party",
        "||outbrain.com^\$third-party",
        "||taboola.com^\$third-party",
        "##.ad-banner",
        "##.sponsored-content",
    )

    val defaultUBlockRules = listOf(
        "||google-analytics.com^",
        "||googletagmanager.com^",
        "||connect.facebook.net^\$third-party",
        "||pixel.facebook.com^",
        "||hotjar.com^\$third-party",
        "||cdn.segment.com^",
        "||mixpanel.com^\$third-party",
        "||amplitude.com^\$third-party",
        "||clarity.ms^\$third-party",
    )

    val defaultProxyProfiles = listOf(
        ProxyProfile(
            id = "direct",
            name = "Прямой",
            protocol = ProxyProtocol.DIRECT,
            host = "—",
            port = 0,
            countryCode = "DIRECT",
            latencyMs = 10,
            reachable = true,
            testStatus = "Прямой",
        ),
        ProxyProfile(
            id = "socks-nl",
            name = "Север",
            protocol = ProxyProtocol.SOCKS5,
            host = "127.0.0.1",
            port = 1080,
            countryCode = "SOCKS5",
            latencyMs = 0,
            reachable = false,
            testStatus = "Настроен",
        ),
        ProxyProfile(
            id = "http-edge",
            name = "HTTP Edge",
            protocol = ProxyProtocol.HTTP,
            host = "127.0.0.1",
            port = 8080,
            countryCode = "HTTP",
            latencyMs = 0,
            reachable = false,
            testStatus = "Настроен",
        ),
    )

    fun defaultAiProviders(): List<AiProvider> = emptyList()
    fun defaultAiApiKeys(): List<AiApiKey> = emptyList()
    fun defaultAiModels(): List<AiModelConfig> = emptyList()

    fun initialProfileState(profile: BrowserProfile): PersistedProfileState {
        val tab1 = BrowserTabState(
            id = "tab-home-${profile.id}",
            profileId = profile.id,
            url = profile.homepageUrl,
            title = "Новая вкладка",
            pinned = true,
        )
        return PersistedProfileState(
            tabs = listOf(tab1),
            activeTabId = tab1.id,
            tabGroups = listOf(
                TabGroup(id = "grp-general", name = "Основное", colorKey = "blue"),
            ),
            bookmarks = listOf(
                BookmarkEntry(
                    id = "bm-ddg",
                    title = "DuckDuckGo",
                    url = "https://duckduckgo.com",
                    folder = "Стартовые",
                    tags = listOf("поиск"),
                    note = "Приватный поиск по умолчанию",
                    pinnedOnNewTab = true,
                ),
                BookmarkEntry(
                    id = "bm-rust",
                    title = "Документация Rust",
                    url = "https://doc.rust-lang.org/",
                    folder = "Разработка",
                    tags = listOf("rust", "docs"),
                    note = "Справочник по языку Rust",
                    pinnedOnNewTab = true,
                ),
                BookmarkEntry(
                    id = "bm-gecko",
                    title = "GeckoView",
                    url = "https://mozilla.github.io/geckoview/",
                    folder = "Разработка",
                    tags = listOf("mozilla", "engine"),
                    note = "Документация движка GeckoView",
                    pinnedOnNewTab = true,
                ),
            ),
            proxyProfiles = defaultProxyProfiles,
            globalProxyId = profile.defaultProxyId,
            incognitoDefaultProxyId = "socks-nl",
            aiProviders = emptyList(),
            aiApiKeys = emptyList(),
            aiModels = emptyList(),
            customization = CustomizationConfig(
                homepageUrl = profile.homepageUrl,
                theme = profile.themePreference,
                searchEngines = defaultSearchEngines,
            ),
        )
    }
}
