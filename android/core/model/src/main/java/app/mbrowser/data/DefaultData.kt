package app.mbrowser.data

object DefaultData {
    const val TOR_ORBOT_PROXY_ID = "tor-orbot"

    val defaultProfiles: List<BrowserProfile>
        get() = listOf(
            BrowserProfile(
                id = "profile-personal",
                name = biStr("Personal", "Личный"),
                initials = biStr("PE", "ЛИ"),
                homepageUrl = "https://www.google.com",
                themePreference = ThemePreference.SYSTEM,
                defaultProxyId = "direct",
            ),
            BrowserProfile(
                id = "profile-work",
                name = biStr("Work", "Работа"),
                initials = biStr("WK", "РБ"),
                homepageUrl = "https://www.google.com",
                themePreference = ThemePreference.LIGHT,
                defaultProxyId = "socks-nl",
            ),
            BrowserProfile(
                id = "profile-research",
                name = biStr("Research", "Исследования"),
                initials = biStr("RS", "ИС"),
                homepageUrl = "https://www.google.com",
                themePreference = ThemePreference.DARK,
                defaultProxyId = "http-edge",
            ),
        )

    val defaultSearchEngines: List<SearchEngineEntry>
        get() = listOf(
            SearchEngineEntry(
                id = "duckduckgo",
                name = "DuckDuckGo",
                urlTemplate = "https://duckduckgo.com/?q={query}",
                isBuiltIn = true,
                suggestUrlTemplate = "https://duckduckgo.com/ac/?q={query}&type=list",
            ),
            SearchEngineEntry(
                id = "yandex",
                name = biStr("Yandex Search", "Поиск Яндекса"),
                urlTemplate = "https://yandex.ru/search/?text={query}",
                isBuiltIn = true,
                suggestUrlTemplate = "https://suggest.yandex.ru/suggest-ff.cgi?part={query}",
            ),
            SearchEngineEntry(
                id = "google",
                name = "Google",
                urlTemplate = "https://www.google.com/search?q={query}",
                isBuiltIn = true,
                suggestUrlTemplate = "https://suggestqueries.google.com/complete/search?client=firefox&q={query}",
            ),
            SearchEngineEntry(
                id = "bing",
                name = "Bing",
                urlTemplate = "https://www.bing.com/search?q={query}",
                isBuiltIn = true,
                suggestUrlTemplate = "https://api.bing.com/osjson.aspx?query={query}",
            ),
        )

    data class AccentColorPreset(val name: String, val hex: String)

    val accentPresets: List<AccentColorPreset>
        get() = listOf(
            AccentColorPreset(biStr("Teal", "Морской"), "#155B5D"),
            AccentColorPreset(biStr("Cobalt", "Кобальт"), "#0A66C2"),
            AccentColorPreset(biStr("Sage", "Шалфей"), "#365F3D"),
            AccentColorPreset(biStr("Plum", "Слива"), "#54436E"),
            AccentColorPreset(biStr("Ochre", "Охра"), "#825313"),
            AccentColorPreset(biStr("Terracotta", "Терракота"), "#922E2C"),
        )

    fun accentPresetsForTheme(isDark: Boolean, isHighContrast: Boolean): List<AccentColorPreset> = when {
        isDark && isHighContrast -> listOf(
            AccentColorPreset(biStr("Teal", "Морской"), "#C4F4EC"),
            AccentColorPreset(biStr("Cobalt", "Кобальт"), "#B8DEFF"),
            AccentColorPreset(biStr("Sage", "Шалфей"), "#C4F0CA"),
            AccentColorPreset(biStr("Plum", "Слива"), "#E8DCFF"),
            AccentColorPreset(biStr("Ochre", "Охра"), "#FFE09E"),
            AccentColorPreset(biStr("Terracotta", "Терракота"), "#FFD0C9"),
        )
        isDark -> listOf(
            AccentColorPreset(biStr("Teal", "Морской"), "#A2DDD4"),
            AccentColorPreset(biStr("Cobalt", "Кобальт"), "#99CFFF"),
            AccentColorPreset(biStr("Sage", "Шалфей"), "#A8D8AE"),
            AccentColorPreset(biStr("Plum", "Слива"), "#D4C0F9"),
            AccentColorPreset(biStr("Ochre", "Охра"), "#F2C678"),
            AccentColorPreset(biStr("Terracotta", "Терракота"), "#FFB4AA"),
        )
        isHighContrast -> listOf(
            AccentColorPreset(biStr("Teal", "Морской"), "#0A4042"),
            AccentColorPreset(biStr("Cobalt", "Кобальт"), "#003B7A"),
            AccentColorPreset(biStr("Sage", "Шалфей"), "#1A4622"),
            AccentColorPreset(biStr("Plum", "Слива"), "#372357"),
            AccentColorPreset(biStr("Ochre", "Охра"), "#5B3400"),
            AccentColorPreset(biStr("Terracotta", "Терракота"), "#6E1413"),
        )
        else -> listOf(
            AccentColorPreset(biStr("Teal", "Морской"), "#155B5D"),
            AccentColorPreset(biStr("Cobalt", "Кобальт"), "#0A58B2"),
            AccentColorPreset(biStr("Sage", "Шалфей"), "#365F3D"),
            AccentColorPreset(biStr("Plum", "Слива"), "#54436E"),
            AccentColorPreset(biStr("Ochre", "Охра"), "#764B0F"),
            AccentColorPreset(biStr("Terracotta", "Терракота"), "#922E2C"),
        )
    }

    data class ProviderTemplate(val name: String, val baseUrl: String, val supportsSubProviders: Boolean)

    // Optional helpers inside "Add Provider"; zero template models are pre-installed.
    val providerPresets = listOf(
        ProviderTemplate("OpenRouter", "https://openrouter.ai/api/v1", supportsSubProviders = true),
        ProviderTemplate("OpenAI", "https://api.openai.com/v1", supportsSubProviders = false),
        ProviderTemplate("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", supportsSubProviders = false),
        ProviderTemplate("Anthropic (OpenAI-compat)", "https://api.anthropic.com/v1", supportsSubProviders = false),
        ProviderTemplate("DeepSeek", "https://api.deepseek.com/v1", supportsSubProviders = false),
        ProviderTemplate("Fish Audio", "https://api.fish.audio", supportsSubProviders = false),
    )

    val defaultAdGuardRules = listOf(
        "||doubleclick.net^\$third-party",
        "||googlesyndication.com^",
        "||googleadservices.com^",
        "||adservice.google.com^",
        "||adservice.google.ru^",
        "||pagead2.googlesyndication.com^",
        "||tpc.googlesyndication.com^",
        "||mc.yandex.ru^",
        "||an.yandex.ru^",
        "||adfox.yandex.ru^",
        "||bs.yandex.ru^",
        "||yabs.yandex.ru^",
        "||awaps.yandex.net^",
        "||ads.vk.com^",
        "||r.vk.com^",
        "||ad.mail.ru^",
        "||rs.mail.ru^",
        "||top-fwz1.mail.ru^",
        "||counter.yadro.ru^",
        "||ssp.rambler.ru^",
        "||ads.rambler.ru^",
        "||smi2.ru^\$third-party",
        "||smi2.net^\$third-party",
        "||mgid.com^\$third-party",
        "||propellerads.com^",
        "||ads.yahoo.com^",
        "||criteo.com^\$third-party",
        "||criteo.net^\$third-party",
        "||outbrain.com^\$third-party",
        "||taboola.com^\$third-party",
        "||adnxs.com^\$third-party",
        "||rubiconproject.com^\$third-party",
        "||pubmatic.com^\$third-party",
        "||openx.net^\$third-party",
        "||casalemedia.com^\$third-party",
        "||amazon-adsystem.com^\$third-party",
        "||aax-eu.amazon-adsystem.com^",
        "||teads.tv^\$third-party",
        "||sharethrough.com^\$third-party",
        "||smartadserver.com^\$third-party",
        "||3lift.com^\$third-party",
        "||indexww.com^\$third-party",
        "||bidswitch.net^\$third-party",
        "||media.net^\$third-party",
        "||scorecardresearch.com^",
        "||quantserve.com^",
        "||moatads.com^",
        "||doubleverify.com^\$third-party",
        "||adsafeprotected.com^\$third-party",
        "##.ad-banner",
        "##.sponsored-content",
        "##.adsbygoogle",
        "##ins.adsbygoogle",
        "##[id^=\"yandex_rtb\"]",
        "##[id*=\"yandex_rtb\"]",
        "##[id^=\"adfox_\"]",
        "##[id*=\"adfox_\"]",
        "##[id^=\"google_ads_iframe\"]",
        "##.ya-direct",
        "##.ad-slot",
        "##.ad-container",
        "##.ad-wrapper",
        "##.advert-block",
        "##.advertisement",
        "##.banner-ad",
        "##.promo-banner",
        "##.sponsored-post",
        "##[data-ad-slot]",
        "##[data-ad-unit]",
        "##[data-google-query-id]",
        "##[id^=\"div-gpt-ad\"]",
        "##[data-ad-status=\"unfilled\"]",
        "##ins[data-ad-client]",
        "##[aria-label=\"Реклама\"]",
        "##[aria-label=\"Advertisement\"]",
    )

    val defaultUBlockRules = listOf(
        "||google-analytics.com^",
        "||ssl.google-analytics.com^",
        "||googletagmanager.com^",
        "||googletagservices.com^",
        "||connect.facebook.net^\$third-party",
        "||pixel.facebook.com^",
        "||an.facebook.com^",
        "||hotjar.com^\$third-party",
        "||static.hotjar.com^",
        "||script.hotjar.com^",
        "||cdn.segment.com^",
        "||api.segment.io^",
        "||mixpanel.com^\$third-party",
        "||api-js.mixpanel.com^",
        "||amplitude.com^\$third-party",
        "||api2.amplitude.com^",
        "||sentry.io^\$third-party",
        "||browser.sentry-cdn.com^",
        "||browser-intake-datadoghq.com^",
        "||clarity.ms^\$third-party",
        "||analytics.tiktok.com^",
        "||tiktok.com/i18n/pixel/^",
        "||snap.licdn.com^\$third-party",
        "||px.ads.linkedin.com^",
        "||bat.bing.com^",
        "||ads-twitter.com^",
        "||analytics.twitter.com^",
        "||ct.pinterest.com^",
        "||sc-static.net^\$third-party",
        "||omtrdc.net^",
        "||demdex.net^",
        "||fullstory.com^\$third-party",
        "||mouseflow.com^\$third-party",
        "||logrocket.com^\$third-party",
        "||cdn.lr-ingest.io^",
        "||app.link^\$third-party",
        "||appsflyer.com^\$third-party",
        "||adjust.com^\$third-party",
        "||js-agent.newrelic.com^",
        "||bam.nr-data.net^",
        "||notify.bugsnag.com^",
        "||heapanalytics.com^\$third-party",
        "||mc.webvisor.org^",
        "##.cookie-banner-ads",
        "##.popup-advert",
        "##.mgbox",
        "##.taboola-widget",
        "##.outbrain-widget",
    )

    val defaultProxyProfiles: List<ProxyProfile>
        get() = listOf(
            ProxyProfile(
                id = "direct",
                name = biStr("Direct", "Прямой"),
                protocol = ProxyProtocol.DIRECT,
                host = "—",
                port = 0,
                countryCode = "DIRECT",
                latencyMs = 10,
                reachable = true,
                testStatus = biStr("Direct", "Прямой"),
            ),
            ProxyProfile(
                id = "socks-nl",
                name = biStr("North", "Север"),
                protocol = ProxyProtocol.SOCKS5,
                host = "127.0.0.1",
                port = 1080,
                countryCode = "SOCKS5",
                latencyMs = 0,
                reachable = false,
                testStatus = biStr("Configured", "Настроен"),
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
                testStatus = biStr("Configured", "Настроен"),
            ),
            ProxyProfile(
                id = TOR_ORBOT_PROXY_ID,
                name = "Tor (Orbot SOCKS5)",
                protocol = ProxyProtocol.SOCKS5,
                host = "127.0.0.1",
                port = 9050,
                countryCode = "TOR",
                latencyMs = 0,
                reachable = false,
                testStatus = "Orbot 127.0.0.1:9050",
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
            title = biStr("New tab", "Новая вкладка"),
            pinned = true,
            isNewTabHome = true,
        )
        return PersistedProfileState(
            tabs = listOf(tab1),
            activeTabId = tab1.id,
            tabGroups = listOf(
                TabGroup(id = "grp-general", name = biStr("General", "Основное"), colorKey = "blue"),
            ),
            bookmarks = listOf(
                BookmarkEntry(
                    id = "bm-ddg",
                    title = "DuckDuckGo",
                    url = "https://duckduckgo.com",
                    folder = biStr("Starter", "Стартовые"),
                    tags = listOf(biStr("search", "поиск")),
                    note = biStr("Private search by default", "Приватный поиск по умолчанию"),
                    pinnedOnNewTab = true,
                ),
                BookmarkEntry(
                    id = "bm-rust",
                    title = biStr("Rust Documentation", "Документация Rust"),
                    url = "https://doc.rust-lang.org/",
                    folder = biStr("Dev", "Разработка"),
                    tags = listOf("rust", "docs"),
                    note = biStr("Rust language reference", "Справочник по языку Rust"),
                    pinnedOnNewTab = true,
                ),
                BookmarkEntry(
                    id = "bm-gecko",
                    title = "GeckoView",
                    url = "https://mozilla.github.io/geckoview/",
                    folder = biStr("Dev", "Разработка"),
                    tags = listOf("mozilla", "engine"),
                    note = biStr("GeckoView engine documentation", "Документация движка GeckoView"),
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
