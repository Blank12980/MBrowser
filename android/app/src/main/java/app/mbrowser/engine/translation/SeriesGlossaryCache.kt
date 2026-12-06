package app.mbrowser.engine.translation

import app.mbrowser.rust.RustBridge
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Serializable
private data class StoredSeriesGlossary(
    val seriesUrl: String,
    val entries: Map<String, String> = emptyMap(),
)

private val STOP_WORDS = setOf(
    "The", "This", "That", "There", "Here", "What", "When", "Where", "Why", "Who", "How",
    "Please", "Sorry", "Thanks", "Thank", "Hello", "Hey", "Wait", "Stop", "Look", "Come",
    "Well", "Now", "Then", "Just", "Really", "Right", "Alright", "Okay", "Yeah", "Yes", "No",
    "Chapter", "Episode", "Next", "Prev", "Previous", "Home", "Sign", "Login", "Manga", "Manhwa",
)

private val CHAPTER_SUFFIX_REGEX = Regex("/(?:chapter|ch|ep|episode)[-_\\s/]*\\d+.*$", RegexOption.IGNORE_CASE)
private val TRAILING_NUM_REGEX = Regex("/\\d+/?$")
private val TITLECASE_WORD_REGEX = Regex("""(?<!^)(?<![.!?]\s)\b([A-Z][a-z]{2,18}(?:-[a-z]{2,6})?)\b""")
private val CYRILLIC_CAP_REGEX = Regex(
    """(?<!^)(?<![.!?]\s)(?<![А-ЯЁа-яё])([А-ЯЁ][а-яё]{2,20}(?:-[а-яё]{2,8})?)(?![А-ЯЁа-яё])""",
)
private const val MIN_TERM_LENGTH = 3
private const val MAX_GLOSSARY_ITEMS = 80
private const val MIN_NAME_FREQUENCY = 2

/** Computes a stable per-series cache key by stripping chapter/episode path segments. */
internal fun seriesKeyForUrl(url: String): String {
    val parsed = runCatching { URI(url.trim().ifBlank { "https://offline.local/default" }) }.getOrNull()
    val host = (parsed?.host ?: "offline").lowercase(Locale.ROOT)
    val rawPath = (parsed?.path ?: "/").ifBlank { "/" }
    val stripped = rawPath.replace(CHAPTER_SUFFIX_REGEX, "").replace(TRAILING_NUM_REGEX, "")
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$host$stripped".toByteArray(Charsets.UTF_8))
        .take(8)
        .joinToString("") { "%02x".format(it) }
    return "${host}_$digest"
}

/**
 * Per-series character/terminology consistency cache.
 * Normal sessions persist JSON in [rootDir]; Incognito sessions keep entries purely in RAM.
 */
internal class SeriesGlossaryCache(private val rootDir: File) {
    private val incognitoMemory = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val diskLock = Any()

    fun load(url: String, incognito: Boolean = false): Map<String, String> {
        val key = seriesKeyForUrl(url)
        if (incognito) return incognitoMemory[key]?.toMap().orEmpty()
        return synchronized(diskLock) { loadDiskLocked(key) }
    }

    fun update(url: String, entries: Map<String, String>, incognito: Boolean = false): Map<String, String> {
        val key = seriesKeyForUrl(url)
        val base = load(url, incognito).toMutableMap()
        if (entries.isNotEmpty()) {
            for ((k, v) in entries) {
                val ks = k.trim()
                val vs = v.trim()
                if (ks.length >= MIN_TERM_LENGTH && vs.isNotEmpty() && ks !in STOP_WORDS) {
                    base[ks] = vs
                }
            }
        }
        val capped = if (base.size > MAX_GLOSSARY_ITEMS) {
            base.entries.toList().takeLast(MAX_GLOSSARY_ITEMS).associate { it.key to it.value }
        } else {
            base.toMap()
        }
        if (entries.isNotEmpty()) {
            if (incognito) {
                incognitoMemory[key] = capped.toMutableMap()
            } else {
                synchronized(diskLock) {
                    rootDir.mkdirs()
                    val file = File(rootDir, "$key.json")
                    file.writeText(RustBridge.json.encodeToString(StoredSeriesGlossary(url, capped)), Charsets.UTF_8)
                }
            }
        }
        return capped
    }

    fun clearAll() {
        incognitoMemory.clear()
        synchronized(diskLock) {
            rootDir.listFiles()?.forEach { it.delete() }
        }
    }

    fun extractProperNouns(sources: List<String>, translated: List<String>): Map<String, String> {
        if (sources.isEmpty() || translated.isEmpty()) return emptyMap()
        val frequentNames = collectFrequentTitlecaseNames(sources)
        val pairs = sources.zip(translated)
        val out = LinkedHashMap<String, String>()
        for (name in frequentNames) {
            findCyrillicCounterpart(name, pairs)?.let { out[name] = it }
        }
        return out
    }

    private fun collectFrequentTitlecaseNames(sources: List<String>): Set<String> {
        val counts = LinkedHashMap<String, Int>()
        for (src in sources) {
            for (match in TITLECASE_WORD_REGEX.findAll(src)) {
                val tok = match.groupValues[1]
                if (tok !in STOP_WORDS) counts[tok] = (counts[tok] ?: 0) + 1
            }
        }
        return counts.filterValues { it >= MIN_NAME_FREQUENCY }.keys
    }

    private fun findCyrillicCounterpart(name: String, pairs: List<Pair<String, String>>): String? =
        pairs.firstOrNull { (src, tr) -> name in src && tr.isNotBlank() }
            ?.second
            ?.let { CYRILLIC_CAP_REGEX.find(it)?.groupValues?.get(1) }

    fun formatPromptBlock(entries: Map<String, String>, maxItems: Int = 20): String {
        if (entries.isEmpty()) return ""
        return "Glossary (keep consistent names/terms):\n" + entries.entries.take(maxItems)
            .joinToString("\n") { (k, v) -> "- $k -> $v" }
    }

    private fun loadDiskLocked(key: String): Map<String, String> {
        val file = File(rootDir, "$key.json")
        if (!file.isFile) return emptyMap()
        return runCatching {
            RustBridge.json.decodeFromString<StoredSeriesGlossary>(file.readText(Charsets.UTF_8)).entries
        }.getOrDefault(emptyMap())
    }
}
