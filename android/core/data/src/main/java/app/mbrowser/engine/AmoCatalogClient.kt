package app.mbrowser.engine

import app.mbrowser.core.data.R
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

    private val trustedAmoHosts = setOf(
        "addons.mozilla.org",
        "addons.cdn.mozilla.net",
    )

    val curatedAddons: List<AmoAddonEntry>
        get() = listOf(
            AmoAddonEntry(
                slug = "ublock-origin",
                guid = "uBlock0@raymondhill.net",
                name = "uBlock Origin",
                summary = dataStr(
                    R.string.amo_ublock_summary,
                    "Efficient blocker for ads, trackers, and unwanted scripts",
                ),
                category = dataStr(R.string.amo_cat_privacy, "Privacy"),
                isCurated = true,
            ),
            AmoAddonEntry(
                slug = "darkreader",
                guid = "addon@darkreader.org",
                name = "Dark Reader",
                summary = dataStr(
                    R.string.amo_darkreader_summary,
                    "Automatic dark mode for any website with brightness tuning",
                ),
                category = dataStr(R.string.amo_cat_appearance, "Appearance"),
                isCurated = true,
            ),
            AmoAddonEntry(
                slug = "bitwarden-password-manager",
                guid = "{446900e4-71c2-419f-a6a7-df9c091e268b}",
                name = "Bitwarden Password Manager",
                summary = dataStr(R.string.amo_bitwarden_summary, "Open-source password manager with autofill"),
                category = dataStr(R.string.amo_cat_security, "Security"),
                isCurated = true,
            ),
            AmoAddonEntry(
                slug = "privacy-badger17",
                guid = "jid1-MnnxcxisBPnSXQ@jetpack",
                name = "Privacy Badger",
                summary = dataStr(
                    R.string.amo_privacy_badger_summary,
                    "Automatically detects and blocks hidden EFF trackers",
                ),
                category = dataStr(R.string.amo_cat_privacy, "Privacy"),
                isCurated = true,
            ),
            AmoAddonEntry(
                slug = "tampermonkey",
                guid = "firefox@tampermonkey.net",
                name = "Tampermonkey",
                summary = dataStr(R.string.amo_tampermonkey_summary, "Userscript manager for web pages"),
                category = dataStr(R.string.amo_cat_scripts, "Scripts"),
                isCurated = true,
            ),
            AmoAddonEntry(
                slug = "violentmonkey",
                guid = "{aecec67f-0d10-4fa7-b7c7-609a2db280cf}",
                name = "Violentmonkey",
                summary = dataStr(R.string.amo_violentmonkey_summary, "Lightweight open-source userscript manager"),
                category = dataStr(R.string.amo_cat_scripts, "Scripts"),
                isCurated = true,
            ),
            AmoAddonEntry(
                slug = "decentraleyes",
                guid = "jid1-BoFifL9Vbdl2zQ@jetpack",
                name = "Decentraleyes",
                summary = dataStr(
                    R.string.amo_decentraleyes_summary,
                    "Local emulation of popular CDN libraries without extra requests",
                ),
                category = dataStr(R.string.amo_cat_privacy, "Privacy"),
                isCurated = true,
            ),
            AmoAddonEntry(
                slug = "sponsorblock",
                guid = "sponsorBlocker@ajay.app",
                name = "SponsorBlock",
                summary = dataStr(
                    R.string.amo_sponsorblock_summary,
                    "Automatically skips sponsor segments and intros in videos",
                ),
                category = dataStr(R.string.amo_cat_media, "Media"),
                isCurated = true,
            ),
        )

    fun buildAddonDetailUrl(slug: String): String {
        val raw = slug.trim()
        require(raw.isNotEmpty() && ".." !in raw && '/' !in raw && '\\' !in raw) {
            "Invalid AMO addon slug"
        }
        val cleanSlug = URLEncoder.encode(raw, "UTF-8")
        val lang = AppLocaleManager.effectiveLanguageCode()
        return "$AMO_API_BASE/addon/$cleanSlug/?lang=$lang"
    }

    fun buildSearchUrl(query: String): String {
        val cleanQuery = URLEncoder.encode(query.trim(), "UTF-8")
        val lang = AppLocaleManager.effectiveLanguageCode()
        return "$AMO_API_BASE/search/?q=$cleanQuery&app=android&type=extension&page_size=$AMO_PAGE_SIZE&lang=$lang"
    }

    fun isTrustedAmoXpiUrl(url: String): Boolean {
        val parsed = runCatching { URL(url.trim()) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true) || parsed.userInfo != null) return false
        val host = parsed.host.orEmpty().lowercase(Locale.ROOT)
        val path = parsed.path.orEmpty().lowercase(Locale.ROOT)
        return host in trustedAmoHosts && path.endsWith(".xpi")
    }

    fun isAllowedCustomXpiUrl(url: String): Boolean {
        val parsed = runCatching { URL(url.trim()) }.getOrNull() ?: return false
        val httpsOk = parsed.protocol.equals("https", ignoreCase = true)
        val hostOk = !parsed.host.isNullOrBlank() && parsed.userInfo == null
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
        val rawHomepage = extractLocalizedString(obj, "homepage")
        val homepageUrl = rawHomepage.takeIf(::isSafeHttpUrlNoUserInfo).orEmpty()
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

    private fun isSafeHttpUrlNoUserInfo(url: String): Boolean {
        val parsed = runCatching { URL(url.trim()) }.getOrNull() ?: return false
        val proto = parsed.protocol.lowercase(Locale.ROOT)
        return (proto == "https" || proto == "http") && !parsed.host.isNullOrBlank() && parsed.userInfo == null
    }

    private fun extractLocalizedString(obj: JsonObject, key: String): String {
        val raw = obj[key] ?: return ""
        if (raw is JsonPrimitive) return raw.contentOrNull?.trim().orEmpty()
        val map = raw as? JsonObject ?: return ""
        val preferred = if (AppLocaleManager.isRussian()) {
            listOf("ru", "en-US", "en")
        } else {
            listOf("en-US", "en", "ru")
        }
        return preferred.firstNotNullOfOrNull { lang ->
            map.optStr(lang).takeIf(String::isNotEmpty)
        } ?: map.keys.asSequence()
            .map { k -> map.optStr(k) }
            .firstOrNull(String::isNotEmpty)
            .orEmpty()
    }
}
