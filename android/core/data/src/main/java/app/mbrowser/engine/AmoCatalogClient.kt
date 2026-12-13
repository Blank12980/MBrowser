package app.mbrowser.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

private const val AMO_PAGE_SIZE = 15

data class AmoAddonEntry(
    val slug: String,
    val guid: String,
    val name: String,
    val summary: String,
    val version: String = "",
    val downloadUrl: String = "",
    val homepageUrl: String = "",
    val averageRating: Double = 0.0,
    val usersCount: Long = 0L,
    val category: String = "",
    val isCurated: Boolean = false,
)

/**
 * Mozilla Add-ons (AMO) API v5 client and strict URL/JSON parser for Android WebExtensions.
 */
object AmoCatalogClient {
    const val AMO_API_BASE = "https://addons.mozilla.org/api/v5/addons"

    private val trustedAmoHostSuffixes = listOf(
        "addons.mozilla.org",
        "addons.cdn.mozilla.net",
        "mozilla.org",
    )

    val curatedAddons: List<AmoAddonEntry> = listOf(
        AmoAddonEntry(
            slug = "ublock-origin",
            guid = "uBlock0@raymondhill.net",
            name = "uBlock Origin",
            summary = "Эффективный блокировщик рекламы, трекеров и нежелательных скриптов",
            category = "Приватность",
            isCurated = true,
        ),
        AmoAddonEntry(
            slug = "darkreader",
            guid = "addon@darkreader.org",
            name = "Dark Reader",
            summary = "Автоматическая тёмная тема для любого сайта с настройкой яркости",
            category = "Оформление",
            isCurated = true,
        ),
        AmoAddonEntry(
            slug = "bitwarden-password-manager",
            guid = "{446900e4-71c2-419f-a6a7-df9c091e268b}",
            name = "Bitwarden Password Manager",
            summary = "Менеджер паролей с открытым исходным кодом и автозаполнением",
            category = "Безопасность",
            isCurated = true,
        ),
        AmoAddonEntry(
            slug = "privacy-badger17",
            guid = "jid1-MnnxcxisBPnSXQ@jetpack",
            name = "Privacy Badger",
            summary = "Автоматически обнаруживает и блокирует скрытых трекеров EFF",
            category = "Приватность",
            isCurated = true,
        ),
        AmoAddonEntry(
            slug = "tampermonkey",
            guid = "firefox@tampermonkey.net",
            name = "Tampermonkey",
            summary = "Менеджер пользовательских скриптов (userscripts) для веб-страниц",
            category = "Скрипты",
            isCurated = true,
        ),
        AmoAddonEntry(
            slug = "violentmonkey",
            guid = "{aecec67f-0d10-4fa7-b7c7-609a2db280cf}",
            name = "Violentmonkey",
            summary = "Лёгкий открытый менеджер пользовательских скриптов",
            category = "Скрипты",
            isCurated = true,
        ),
        AmoAddonEntry(
            slug = "decentraleyes",
            guid = "jid1-BoFifL9Vbdl2zQ@jetpack",
            name = "Decentraleyes",
            summary = "Локальная подмена популярных CDN-библиотек без лишних запросов",
            category = "Приватность",
            isCurated = true,
        ),
        AmoAddonEntry(
            slug = "sponsorblock",
            guid = "sponsorBlocker@ajay.app",
            name = "SponsorBlock",
            summary = "Автопропуск спонсорских вставок и интро в видео",
            category = "Медиа",
            isCurated = true,
        ),
    )

    fun buildAddonDetailUrl(slug: String): String {
        val cleanSlug = URLEncoder.encode(slug.trim(), "UTF-8")
        return "$AMO_API_BASE/addon/$cleanSlug/?lang=ru"
    }

    fun buildSearchUrl(query: String): String {
        val cleanQuery = URLEncoder.encode(query.trim(), "UTF-8")
        return "$AMO_API_BASE/search/?q=$cleanQuery&app=android&type=extension&page_size=$AMO_PAGE_SIZE&lang=ru"
    }

    fun isTrustedAmoXpiUrl(url: String): Boolean {
        val parsed = runCatching { URL(url.trim()) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.orEmpty().lowercase(Locale.ROOT)
        val path = parsed.path.orEmpty().lowercase(Locale.ROOT)
        val hostOk = trustedAmoHostSuffixes.any { suffix -> host == suffix || host.endsWith(".$suffix") }
        return hostOk && path.endsWith(".xpi")
    }

    fun isAllowedCustomXpiUrl(url: String): Boolean {
        val parsed = runCatching { URL(url.trim()) }.getOrNull() ?: return false
        val httpsOk = parsed.protocol.equals("https", ignoreCase = true)
        val hostOk = !parsed.host.isNullOrBlank()
        return httpsOk && hostOk
    }

    fun parseAddonDetailJson(rawJson: String): AmoAddonEntry? = runCatching {
        val obj = Json.parseToJsonElement(rawJson) as? JsonObject ?: return null
        parseAddonObject(obj)
    }.getOrNull()

    fun parseSearchResultsJson(rawJson: String): List<AmoAddonEntry> = runCatching {
        val root = Json.parseToJsonElement(rawJson) as? JsonObject ?: return emptyList()
        val results = root["results"] as? JsonArray ?: return emptyList()
        results.mapNotNull { elem ->
            (elem as? JsonObject)?.let(::parseAddonObject)
        }
    }.getOrDefault(emptyList())

    private fun parseAddonObject(obj: JsonObject): AmoAddonEntry? {
        val slug = obj.optStr("slug")
        val guid = obj.optStr("guid")
        val name = extractLocalizedString(obj, "name").ifBlank { slug }
        if (slug.isBlank() && guid.isBlank()) return null
        val summary = extractLocalizedString(obj, "summary")
        val currentVersion = obj["current_version"] as? JsonObject
        val versionStr = currentVersion?.optStr("version").orEmpty()
        val fileObj = currentVersion?.get("file") as? JsonObject
        val downloadUrl = fileObj?.optStr("url").orEmpty()
        val homepageUrl = extractLocalizedString(obj, "homepage")
        val ratings = obj["ratings"] as? JsonObject
        val avgRating = (ratings?.get("average") as? JsonPrimitive)?.doubleOrNull?.takeIf { !it.isNaN() } ?: 0.0
        val usersCount = (obj["average_daily_users"] as? JsonPrimitive)?.longOrNull ?: 0L
        return AmoAddonEntry(
            slug = slug,
            guid = guid,
            name = name,
            summary = summary,
            version = versionStr,
            downloadUrl = downloadUrl,
            homepageUrl = homepageUrl,
            averageRating = avgRating,
            usersCount = usersCount,
            isCurated = curatedAddons.any { it.slug == slug || (guid.isNotBlank() && it.guid == guid) },
        )
    }

    private fun JsonObject.optStr(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun extractLocalizedString(obj: JsonObject, key: String): String {
        val raw = obj[key] ?: return ""
        if (raw is JsonPrimitive) return raw.contentOrNull?.trim().orEmpty()
        val map = raw as? JsonObject ?: return ""
        val preferred = listOf("ru", "en-US", "en")
        return preferred.firstNotNullOfOrNull { lang ->
            map.optStr(lang).takeIf(String::isNotEmpty)
        } ?: map.keys.asSequence()
            .map { k -> map.optStr(k) }
            .firstOrNull(String::isNotEmpty)
            .orEmpty()
    }
}
