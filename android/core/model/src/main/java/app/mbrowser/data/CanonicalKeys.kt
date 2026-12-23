package app.mbrowser.data

/** Canonical sentinel/normalization helpers decoupling business logic from localized labels. */
object NewTabTitleUtil {
    fun isDefaultNewTabTitle(title: String, incognito: Boolean = false): Boolean {
        val trimmed = title.trim()
        return trimmed.isEmpty() ||
            trimmed.equals("Новая вкладка", ignoreCase = true) ||
            trimmed.equals("New tab", ignoreCase = true) ||
            (incognito && (trimmed.equals("Инкогнито", ignoreCase = true) || trimmed.equals("Incognito", ignoreCase = true)))
    }

    fun isNewTabHome(tab: BrowserTabState, homepageUrl: String): Boolean =
        tab.isNewTabHome || (isDefaultNewTabTitle(tab.title, tab.incognito) && tab.url == homepageUrl)
}

object HomeWallpaperPresets {
    const val COAST = "coast"
    const val CONTOURS = "contours"
    const val CUSTOM_IMAGE = "custom"

    fun normalize(raw: String): String = when (raw.trim().lowercase()) {
        "берег", COAST -> COAST
        "контуры", CONTOURS -> CONTOURS
        "своё изображение", "custom image", CUSTOM_IMAGE -> CUSTOM_IMAGE
        else -> COAST
    }
}

object HomeWallpaperPositions {
    const val TOP = "top"
    const val CENTER = "center"
    const val BOTTOM = "bottom"

    fun normalize(raw: String): String = when (raw.trim().lowercase()) {
        "сверху", TOP -> TOP
        "по центру", CENTER -> CENTER
        "снизу", BOTTOM -> BOTTOM
        else -> CENTER
    }
}

object HomeTextPanelStyles {
    const val FROM_THEME = "theme"
    const val LIGHT = "light"
    const val DARK = "dark"
    const val HIDDEN = "hidden"

    fun normalize(raw: String): String = when (raw.trim().lowercase()) {
        "из темы", "from theme", FROM_THEME -> FROM_THEME
        "светлая", LIGHT -> LIGHT
        "тёмная", "темная", DARK -> DARK
        "скрыта", HIDDEN -> HIDDEN
        else -> FROM_THEME
    }
}

object BookShelves {
    const val READING = "Читаю"
    const val WANT_TO_READ = "Хочу прочитать"
    const val READ = "Прочитано"

    fun canonicalKey(raw: String): String = when (raw.trim().lowercase()) {
        "читаю", "reading" -> "reading"
        "хочу прочитать", "want to read" -> "want_to_read"
        "прочитано", "finished", "read" -> "read"
        else -> raw.trim().lowercase()
    }

    fun matches(a: String, b: String): Boolean = canonicalKey(a) == canonicalKey(b)
}

private const val AI_STATS_HOURS_24 = 24L
private const val AI_STATS_HOURS_7_DAYS = 168L
private const val AI_STATS_HOURS_30_DAYS = 720L

enum class AiStatsPeriod(val hours: Long?) {
    ALL_TIME(null),
    LAST_24H(AI_STATS_HOURS_24),
    LAST_7D(AI_STATS_HOURS_7_DAYS),
    LAST_30D(AI_STATS_HOURS_30_DAYS),
}

enum class AiLogStatusFilter {
    ALL,
    OK,
    ERROR,
}

object AiLogStatusHelper {
    fun isError(status: String): Boolean =
        status.equals("error", ignoreCase = true) || status == "Ошибка"

    fun isCached(status: String): Boolean =
        status.equals("cached", ignoreCase = true) || status == "Из кэша"
}

enum class HistoryClearPeriod {
    LAST_HOUR,
    TODAY,
    ALL,
    ;

    companion object {
        fun fromRaw(raw: String): HistoryClearPeriod = when (raw.trim().lowercase()) {
            "last_hour", "последний час", "last hour" -> LAST_HOUR
            "today", "сегодня" -> TODAY
            else -> ALL
        }
    }
}

enum class StressScenario(val wireKey: String) {
    MIXED("mixed"),
    ADBLOCK("adblock"),
    CLEAN_URL("clean_url"),
    BENCHMARK("benchmark"),
    CACHE_INDEX("cache_index"),
    ;

    companion object {
        fun fromWireOrLegacy(raw: String): StressScenario = when (raw.trim().lowercase()) {
            "mixed", "смешанный" -> MIXED
            "adblock", "фильтр adguard/ublock" -> ADBLOCK
            "clean_url", "очистка ссылок" -> CLEAN_URL
            "benchmark", "бенчмарк моделей" -> BENCHMARK
            else -> CACHE_INDEX
        }
    }
}

enum class StressLoadLevel(val wireKey: String) {
    NORMAL("normal"),
    HIGH("high"),
    ;

    companion object {
        fun fromWireOrLegacy(raw: String): StressLoadLevel = when (raw.trim().lowercase()) {
            "high", "высокая" -> HIGH
            else -> NORMAL
        }
    }
}

enum class ProxyStatusKind {
    VERIFIED,
    DIRECT,
    ERROR,
    CHECKING,
    UNKNOWN,
    ;

    companion object {
        fun fromStatus(raw: String): ProxyStatusKind = when (raw.trim().lowercase()) {
            "проверен", "verified", "ok" -> VERIFIED
            "прямой", "direct" -> DIRECT
            "ошибка", "error" -> ERROR
            "проверяется", "checking" -> CHECKING
            else -> UNKNOWN
        }
    }
}

enum class ImageExportFormat(val extension: String?) {
    WEBP("webp"),
    JPEG("jpg"),
    PNG("png"),
    ORIGINAL(null),
    ;

    companion object {
        fun fromWireOrLegacy(raw: String): ImageExportFormat = when (raw.trim().lowercase()) {
            "webp" -> WEBP
            "jpeg", "jpg" -> JPEG
            "png" -> PNG
            else -> ORIGINAL
        }
    }
}
