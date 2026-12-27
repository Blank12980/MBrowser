package app.mbrowser.engine

import app.mbrowser.core.data.R
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.DefaultData
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

private const val MAX_SUBSCRIPTION_BYTES = 8 * 1024 * 1024
private const val ADBLOCK_ENGINE_FINGERPRINT_VERSION = "v2"
private const val HEX_RADIX = 16
private const val BYTE_MASK = 0xff
private val adBlockStoreWriteLock = Any()

enum class AdBlockEngineGroup {
    ADGUARD,
    UBLOCK,
}

enum class AdBlockListId(val key: String) {
    ADGUARD_BASE("adguard_base"),
    ADGUARD_TRACKING("adguard_tracking"),
    ADGUARD_ANNOYANCES("adguard_annoyances"),
    UBLOCK_FILTERS("ublock_filters"),
    UBLOCK_PRIVACY("ublock_privacy"),
    EASYLIST_RU("easylist_ru"),
    ;

    fun isEnabled(config: AdBlockConfig): Boolean = when (this) {
        ADGUARD_BASE -> config.adGuardBase
        ADGUARD_TRACKING -> config.adGuardTracking
        ADGUARD_ANNOYANCES -> config.adGuardAnnoyances
        UBLOCK_FILTERS -> config.uBlockFilters
        UBLOCK_PRIVACY -> config.uBlockPrivacy
        EASYLIST_RU -> config.easyListRu
    }
}

data class AdBlockSubscriptionSpec(
    val id: AdBlockListId,
    val title: String,
    val description: String,
    val url: String,
    val engineGroup: AdBlockEngineGroup,
    val bundledRules: List<String>,
)

object AdBlockSubscriptionCatalog {
    private val ruDomains = setOf(
        "mc.yandex.ru",
        "an.yandex.ru",
        "adfox.yandex.ru",
        "bs.yandex.ru",
        "yabs.yandex.ru",
        "awaps.yandex.net",
        "ads.vk.com",
        "r.vk.com",
        "ad.mail.ru",
        "rs.mail.ru",
        "top-fwz1.mail.ru",
        "counter.yadro.ru",
        "ssp.rambler.ru",
        "ads.rambler.ru",
        "smi2.ru",
        "smi2.net",
        "mgid.com",
        "adservice.google.ru",
    )

    private val adGuardTrackingDomains = setOf(
        "scorecardresearch.com",
        "quantserve.com",
        "moatads.com",
        "doubleverify.com",
        "adsafeprotected.com",
    )

    private val uBlockPrivacyDomains = setOf(
        "google-analytics.com",
        "ssl.google-analytics.com",
        "googletagmanager.com",
        "hotjar.com",
        "static.hotjar.com",
        "script.hotjar.com",
        "cdn.segment.com",
        "api.segment.io",
        "mixpanel.com",
        "api-js.mixpanel.com",
        "amplitude.com",
        "api2.amplitude.com",
        "sentry.io",
        "browser.sentry-cdn.com",
        "browser-intake-datadoghq.com",
        "clarity.ms",
        "fullstory.com",
        "mouseflow.com",
        "logrocket.com",
        "cdn.lr-ingest.io",
        "heapanalytics.com",
        "mc.webvisor.org",
    )

    private val annoyancesRules = listOf(
        "##.cookie-banner",
        "##.cookie-consent",
        "##.cookie-notice",
        "##[id*=\"cookie-banner\"]",
        "##[aria-label=\"Реклама\"]",
        "##[aria-label=\"Advertisement\"]",
        "||consent.cookiebot.com^",
        "||cdn.cookielaw.org^",
    )

    private val extraRuRules = listOf(
        "##[id^=\"yandex_rtb\"]",
        "##[id*=\"yandex_rtb\"]",
        "##[id^=\"adfox_\"]",
        "##[id*=\"adfox_\"]",
        "##.ya-direct",
        "||an.yandex.ru/system/context.js",
        "||tass.ru/ads/*",
    )

    val all: List<AdBlockSubscriptionSpec>
        get() = buildAdGuardSpecs() + buildUBlockSpecs()

    private fun buildAdGuardSpecs(): List<AdBlockSubscriptionSpec> {
        val agDefault = DefaultData.defaultAdGuardRules
        val agRu = agDefault.filter { rule -> ruDomains.any { rule.contains(it) } }
        val agTracking = agDefault.filter { rule -> adGuardTrackingDomains.any { rule.contains(it) } }
        val agAnnoyances = agDefault.filter {
            it.contains("aria-label=") || it.contains("promo") || it.contains("sponsored")
        }
        val agBase = agDefault.filterNot { it in agRu || it in agTracking || it in agAnnoyances }
        return listOf(
            AdBlockSubscriptionSpec(
                id = AdBlockListId.ADGUARD_BASE,
                title = dataStr(R.string.adblock_ag_base_title, "AdGuard Base Filter"),
                description = dataStr(
                    R.string.adblock_ag_base_desc,
                    "Core protection against banners and ad networks",
                ),
                url = "https://filters.adtidy.org/android/filters/2_optimized.txt",
                engineGroup = AdBlockEngineGroup.ADGUARD,
                bundledRules = agBase,
            ),
            AdBlockSubscriptionSpec(
                id = AdBlockListId.ADGUARD_TRACKING,
                title = dataStr(R.string.adblock_ag_tracking_title, "AdGuard Tracking Protection"),
                description = dataStr(
                    R.string.adblock_ag_tracking_desc,
                    "Analytics counters and tracking scripts",
                ),
                url = "https://filters.adtidy.org/android/filters/3_optimized.txt",
                engineGroup = AdBlockEngineGroup.ADGUARD,
                bundledRules = agTracking,
            ),
            AdBlockSubscriptionSpec(
                id = AdBlockListId.ADGUARD_ANNOYANCES,
                title = dataStr(R.string.adblock_ag_annoyances_title, "Cookie banners & annoyances"),
                description = dataStr(
                    R.string.adblock_ag_annoyances_desc,
                    "Hides intrusive cookie notices and promo overlays",
                ),
                url = "https://filters.adtidy.org/android/filters/18_optimized.txt",
                engineGroup = AdBlockEngineGroup.ADGUARD,
                bundledRules = (agAnnoyances + annoyancesRules).distinct(),
            ),
            AdBlockSubscriptionSpec(
                id = AdBlockListId.EASYLIST_RU,
                title = "EasyList + RUAdList (AdGuard RU)",
                description = dataStr(
                    R.string.adblock_ru_desc,
                    "Filter for Russian-language sites and ad networks",
                ),
                url = "https://filters.adtidy.org/android/filters/1_optimized.txt",
                engineGroup = AdBlockEngineGroup.ADGUARD,
                bundledRules = (agRu + extraRuRules).distinct(),
            ),
        )
    }

    private fun buildUBlockSpecs(): List<AdBlockSubscriptionSpec> {
        val ubDefault = DefaultData.defaultUBlockRules
        val ubPrivacy = ubDefault.filter { rule -> uBlockPrivacyDomains.any { rule.contains(it) } }
        val ubFilters = ubDefault.filterNot { it in ubPrivacy }
        return listOf(
            AdBlockSubscriptionSpec(
                id = AdBlockListId.UBLOCK_FILTERS,
                title = dataStr(R.string.adblock_ub_filters_title, "uBlock Origin Filters"),
                description = dataStr(
                    R.string.adblock_ub_filters_desc,
                    "General filtering rules and cosmetic selectors",
                ),
                url = "https://ublockorigin.github.io/uAssets/filters/filters.min.txt",
                engineGroup = AdBlockEngineGroup.UBLOCK,
                bundledRules = ubFilters,
            ),
            AdBlockSubscriptionSpec(
                id = AdBlockListId.UBLOCK_PRIVACY,
                title = dataStr(R.string.adblock_ub_privacy_title, "uBlock Origin Privacy"),
                description = dataStr(
                    R.string.adblock_ub_privacy_desc,
                    "Blocks telemetry, tracking pixels, and profiling",
                ),
                url = "https://ublockorigin.github.io/uAssets/filters/privacy.min.txt",
                engineGroup = AdBlockEngineGroup.UBLOCK,
                bundledRules = ubPrivacy,
            ),
        )
    }
}

@Serializable
data class AdBlockListMeta(
    val ruleCount: Int = 0,
    val updatedAtMs: Long = 0L,
    val byteSize: Long = 0L,
)

data class AdBlockActiveBundle(
    val adguardRules: List<String>,
    val ublockRules: List<String>,
    val adguardFiles: List<String>,
    val ublockFiles: List<String>,
    val hasDownloadedLists: Boolean,
    val fingerprint: String,
    val cacheDirPath: String,
)

class AdBlockSubscriptionStore(
    private val filesDir: File,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val rootDir: File get() = File(filesDir, "adblock")
    val listsDir: File get() = File(rootDir, "lists")
    val cacheDir: File get() = File(rootDir, "cache")
    private val metaFile: File get() = File(rootDir, "meta.json")

    fun listFile(id: AdBlockListId): File = File(listsDir, "${id.key}.txt")

    fun loadMetadata(): Map<String, AdBlockListMeta> {
        if (!metaFile.exists()) return emptyMap()
        return try {
            json.decodeFromString<Map<String, AdBlockListMeta>>(metaFile.readText(Charsets.UTF_8))
        } catch (_: SerializationException) {
            quarantineCorruptMeta()
            rebuildMetadataFromDisk()
        } catch (_: IllegalArgumentException) {
            quarantineCorruptMeta()
            rebuildMetadataFromDisk()
        }
    }

    private fun quarantineCorruptMeta() {
        runCatching {
            val backup = File(rootDir, "meta.json.corrupt.${System.currentTimeMillis()}")
            if (!metaFile.renameTo(backup)) {
                metaFile.copyTo(backup, overwrite = true)
            }
        }
    }

    private fun rebuildMetadataFromDisk(): Map<String, AdBlockListMeta> {
        val rebuilt = linkedMapOf<String, AdBlockListMeta>()
        for (id in AdBlockListId.entries) {
            val file = listFile(id)
            if (!file.isFile || file.length() !in 1L..MAX_SUBSCRIPTION_BYTES) continue
            runCatching {
                val text = file.readText(Charsets.UTF_8)
                rebuilt[id.key] = AdBlockListMeta(
                    ruleCount = countActiveRules(text),
                    updatedAtMs = file.lastModified(),
                    byteSize = file.length(),
                )
            }
        }
        return rebuilt
    }

    fun activeRulesAndFiles(config: AdBlockConfig): AdBlockActiveBundle {
        val agRules = mutableListOf<String>()
        val ubRules = mutableListOf<String>()
        val agFiles = mutableListOf<String>()
        val ubFiles = mutableListOf<String>()

        for (spec in AdBlockSubscriptionCatalog.all) {
            if (!spec.id.isEnabled(config)) continue
            val downloaded = listFile(spec.id).takeIf { it.isFile && it.length() in 1L..MAX_SUBSCRIPTION_BYTES }
            when (spec.engineGroup) {
                AdBlockEngineGroup.ADGUARD -> {
                    if (config.adGuardEnabled) {
                        agRules.addAll(spec.bundledRules)
                        if (downloaded != null) agFiles.add(downloaded.absolutePath)
                    }
                }
                AdBlockEngineGroup.UBLOCK -> {
                    if (config.uBlockEnabled) {
                        ubRules.addAll(spec.bundledRules)
                        if (downloaded != null) ubFiles.add(downloaded.absolutePath)
                    }
                }
            }
        }

        val cleanAgRules = agRules.distinct()
        val cleanUbRules = ubRules.distinct()
        val fp = computeFingerprint(config, cleanAgRules, cleanUbRules, agFiles, ubFiles)
        cacheDir.mkdirs()
        return AdBlockActiveBundle(
            adguardRules = cleanAgRules,
            ublockRules = cleanUbRules,
            adguardFiles = agFiles,
            ublockFiles = ubFiles,
            hasDownloadedLists = agFiles.isNotEmpty() || ubFiles.isNotEmpty(),
            fingerprint = fp,
            cacheDirPath = cacheDir.absolutePath,
        )
    }

    fun saveDownloadedList(
        id: AdBlockListId,
        contentBytes: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<Int> {
        if (contentBytes.isEmpty()) {
            return Result.failure(IllegalArgumentException(dataStr(R.string.adblock_err_empty, "Filter list response is empty")))
        }
        if (contentBytes.size > MAX_SUBSCRIPTION_BYTES) {
            val msg = dataStr(R.string.adblock_err_too_large, "Filter list exceeds maximum allowed size")
            return Result.failure(IllegalArgumentException(msg))
        }
        val text = contentBytes.toString(Charsets.UTF_8)
        val trimmedStart = text.trimStart()
        val looksLikeHtml = trimmedStart.startsWith("<!DOCTYPE", ignoreCase = true) ||
            trimmedStart.startsWith("<html", ignoreCase = true)
        if (looksLikeHtml) {
            val msg = dataStr(R.string.adblock_err_html, "Server returned HTML instead of a filter list")
            return Result.failure(IllegalArgumentException(msg))
        }
        val ruleCount = countActiveRules(text)
        if (ruleCount == 0) {
            return Result.failure(IllegalArgumentException(dataStr(R.string.adblock_err_no_rules, "Filter list contains no active rules")))
        }
        return runCatching {
            synchronized(adBlockStoreWriteLock) {
                val target = listFile(id)
                writeAtomic(target, contentBytes)
                val updatedMeta = loadMetadata().toMutableMap()
                updatedMeta[id.key] = AdBlockListMeta(
                    ruleCount = ruleCount,
                    updatedAtMs = nowMs,
                    byteSize = contentBytes.size.toLong(),
                )
                writeAtomic(metaFile, json.encodeToString(updatedMeta).toByteArray(Charsets.UTF_8))
                ruleCount
            }
        }
    }

    private fun countActiveRules(text: String): Int {
        var count = 0
        text.lineSequence().forEach { line ->
            val t = line.trim()
            if (t.isNotEmpty() && !t.startsWith("!") && !t.startsWith("[Adblock")) {
                count += 1
            }
        }
        return count
    }

    private fun computeFingerprint(
        config: AdBlockConfig,
        agRules: List<String>,
        ubRules: List<String>,
        agFiles: List<String>,
        ubFiles: List<String>,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun feed(value: String) {
            digest.update(value.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        feed("ev=$ADBLOCK_ENGINE_FINGERPRINT_VERSION")
        feed("ag=${config.adGuardEnabled}")
        feed("ub=${config.uBlockEnabled}")
        feed(
            listOf(
                config.adGuardBase,
                config.adGuardTracking,
                config.adGuardAnnoyances,
                config.uBlockFilters,
                config.uBlockPrivacy,
                config.easyListRu,
            ).joinToString(","),
        )
        agRules.forEach { feed("ar:$it") }
        ubRules.forEach { feed("ur:$it") }
        config.customRules.forEach { feed("c:$it") }
        (agFiles + ubFiles).forEach { path ->
            val file = File(path)
            feed("f:$path:${file.length()}:${file.lastModified()}")
        }
        return digest.digest().joinToString("") { byte ->
            (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
        }
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        var moved = false
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            val atomicOk = runCatching {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }.getOrDefault(false)
            if (!atomicOk) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            moved = true
        } finally {
            if (!moved) runCatching { tmp.delete() }
        }
    }
}
