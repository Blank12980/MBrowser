package app.mbrowser.engine.translation

import app.mbrowser.rust.RustBridge
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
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
private val CYRILLIC_ANY_CAP_REGEX = Regex(
    """(?<![А-ЯЁа-яё-])([А-ЯЁ][а-яё]{2,20}(?:-[а-яё]{2,8})?)(?![А-ЯЁа-яё])""",
)
private val KATAKANA_NAME_REGEX = Regex("""([\u30A0-\u30FFー]{2,12})""")
private val KANJI_NAME_REGEX = Regex("""([\u4E00-\u9FFF]{2,4})(?:さん|くん|ちゃん|様|殿|先生)?""")
private val HANGUL_NAME_REGEX = Regex("""([\uAC00-\uD7A3]{2,4})(?:씨|님|군|양|은|는|이|가|을|를|에게|한테)""")

private val CJK_STOP_WORDS = setOf(
    "ゴゴゴ", "ドドド", "ザザザ", "バン", "ドン", "ドキ", "パン",
    "今日", "明日", "昨日", "自分", "世界", "人間", "時間", "本当", "大丈夫", "問題",
    "그녀", "우리", "사람", "오늘", "지금", "여기", "저기",
)
private val CYRILLIC_STOP_WORDS = setOf(
    "Это", "Она", "Они", "Нет", "Как", "Что", "Где", "Когда", "Почему", "Привет",
    "Спасибо", "Подожди", "Давай", "Здесь", "Теперь", "Потом", "Тогда", "Просто", "Очень", "Только", "Если",
)

private const val MIN_TERM_LENGTH = 3
private const val MIN_CJK_TERM_LENGTH = 2
private const val MAX_GLOSSARY_ITEMS = 80
private const val MIN_NAME_FREQUENCY = 2
private const val KEY_HASH_BYTES = 8
private const val HAN_CJK_START = '\u4E00'
private const val HAN_CJK_END = '\u9FFF'
private const val HIRAGANA_START = '\u3040'
private const val KATAKANA_END = '\u30FF'
private const val HANGUL_START = '\uAC00'
private const val HANGUL_END = '\uD7AF'

private fun containsCjk(text: String): Boolean = text.any { ch ->
    ch in HIRAGANA_START..KATAKANA_END ||
        ch in HAN_CJK_START..HAN_CJK_END ||
        ch in HANGUL_START..HANGUL_END
}

private fun minTermLengthFor(term: String): Int =
    if (containsCjk(term)) MIN_CJK_TERM_LENGTH else MIN_TERM_LENGTH

private val EPHEMERAL_QUERY_PARAMS = setOf("ch", "chapter", "ep", "episode", "page", "p", "part", "vol", "volume")
private val SAFE_HOST_CHARS_REGEX = Regex("[^a-z0-9.-]")

/** Computes a stable per-series cache key by stripping chapter/episode path segments while preserving series identity. */
fun seriesKeyForUrl(url: String): String {
    val trimmed = url.trim().ifBlank { "https://offline.local/default" }
    val parsed = runCatching { URI(trimmed) }.getOrNull()
    val scheme = (parsed?.scheme ?: "offline").lowercase(Locale.ROOT)
    val rawHost = (parsed?.host ?: parsed?.rawAuthority ?: "offline").lowercase(Locale.ROOT)
    val hostSlug = rawHost.replace(SAFE_HOST_CHARS_REGEX, "_").ifBlank { "offline" }
    val rawPath = (parsed?.rawPath ?: trimmed).ifBlank { "/" }
    val stripped = rawPath.replace(CHAPTER_SUFFIX_REGEX, "").replace(TRAILING_NUM_REGEX, "")
    val canonicalQuery = canonicalSeriesQuery(parsed?.rawQuery)
    val canonicalKey = "$scheme://$rawHost$stripped$canonicalQuery"
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(canonicalKey.toByteArray(Charsets.UTF_8))
        .take(KEY_HASH_BYTES)
        .joinToString("") { "%02x".format(it) }
    return "${hostSlug}_$digest"
}

private fun canonicalSeriesQuery(rawQuery: String?): String {
    if (rawQuery.isNullOrBlank()) return ""
    val kept = rawQuery.split('&')
        .filter { it.isNotBlank() }
        .filter { part ->
            val key = part.substringBefore('=').lowercase(Locale.ROOT)
            key !in EPHEMERAL_QUERY_PARAMS
        }
        .sorted()
    return if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
}

/**
 * Per-series character/terminology consistency cache.
 * Normal sessions persist JSON in [rootDir]; Incognito sessions keep entries purely in RAM.
 */
class SeriesGlossaryCache(private val rootDir: File) {
    private val incognitoMemory = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val diskLock = Any()

    fun load(url: String, incognito: Boolean = false): Map<String, String> {
        val key = seriesKeyForUrl(url)
        if (incognito) return incognitoMemory[key]?.toMap().orEmpty()
        return synchronized(diskLock) { loadDiskLocked(key) }
    }

    fun update(url: String, entries: Map<String, String>, incognito: Boolean = false): Map<String, String> {
        val key = seriesKeyForUrl(url)
        if (incognito) {
            return synchronized(incognitoMemory) {
                val base = incognitoMemory[key]?.toMutableMap() ?: mutableMapOf()
                val capped = mergeAndCapGlossary(base, entries)
                if (entries.isNotEmpty()) incognitoMemory[key] = capped.toMutableMap()
                capped
            }
        }
        return synchronized(diskLock) {
            val base = loadDiskLocked(key).toMutableMap()
            val capped = mergeAndCapGlossary(base, entries)
            if (entries.isNotEmpty()) {
                writeDiskAtomicallyLocked(key, url, capped)
            }
            capped
        }
    }

    private fun mergeAndCapGlossary(
        base: MutableMap<String, String>,
        entries: Map<String, String>,
    ): Map<String, String> {
        for ((k, v) in entries) {
            val ks = k.trim()
            val vs = v.trim()
            if (isEligibleTerm(ks, vs)) {
                base[ks] = vs
            }
        }
        return if (base.size > MAX_GLOSSARY_ITEMS) {
            base.entries.toList().takeLast(MAX_GLOSSARY_ITEMS).associate { it.key to it.value }
        } else {
            base.toMap()
        }
    }

    private fun writeDiskAtomicallyLocked(key: String, url: String, entries: Map<String, String>) {
        rootDir.mkdirs()
        val file = File(rootDir, "$key.json")
        val tmp = File(rootDir, ".$key.${UUID.randomUUID()}.tmp")
        var moved = false
        try {
            tmp.writeText(RustBridge.json.encodeToString(StoredSeriesGlossary(url, entries)), Charsets.UTF_8)
            try {
                Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), REPLACE_EXISTING)
            }
            moved = true
        } finally {
            if (!moved) tmp.delete()
        }
    }

    fun clearIncognito() {
        synchronized(incognitoMemory) {
            incognitoMemory.clear()
        }
    }

    fun clearAll() {
        clearIncognito()
        synchronized(diskLock) {
            rootDir.listFiles()?.forEach { it.delete() }
        }
    }

    fun extractProperNouns(sources: List<String>, translated: List<String>): Map<String, String> {
        if (sources.isEmpty() || translated.isEmpty()) return emptyMap()
        val frequentNames = collectFrequentTitlecaseNames(sources) + collectFrequentCjkNames(sources)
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

    private fun collectFrequentCjkNames(sources: List<String>): Set<String> {
        val counts = LinkedHashMap<String, Int>()
        val patterns = listOf(KATAKANA_NAME_REGEX, KANJI_NAME_REGEX, HANGUL_NAME_REGEX)
        for (src in sources) {
            for (pattern in patterns) {
                pattern.findAll(src).forEach { m ->
                    val tok = m.groupValues[1].trim()
                    if (tok.length >= MIN_CJK_TERM_LENGTH && tok !in CJK_STOP_WORDS) {
                        counts[tok] = (counts[tok] ?: 0) + 1
                    }
                }
            }
        }
        return counts.filterValues { it >= MIN_NAME_FREQUENCY }.keys
    }

    private fun findCyrillicCounterpart(name: String, pairs: List<Pair<String, String>>): String? {
        val matchingTranslations = pairs.filter { (src, tr) -> name in src && tr.isNotBlank() }.map { it.second }
        val midSentence = matchingTranslations.firstNotNullOfOrNull { tr ->
            CYRILLIC_CAP_REGEX.find(tr)?.groupValues?.get(1)?.takeUnless { it in CYRILLIC_STOP_WORDS }
        }
        if (midSentence != null) return midSentence
        val candidates = LinkedHashMap<String, Int>()
        for (tr in matchingTranslations) {
            CYRILLIC_ANY_CAP_REGEX.findAll(tr).forEach { m ->
                val word = m.groupValues[1]
                if (word !in CYRILLIC_STOP_WORDS) candidates[word] = (candidates[word] ?: 0) + 1
            }
        }
        return candidates.maxByOrNull { it.value }?.key
    }

    fun formatPromptBlock(entries: Map<String, String>, maxItems: Int = 20): String {
        if (entries.isEmpty()) return ""
        return "Glossary (keep consistent names/terms):\n" + entries.entries.take(maxItems)
            .joinToString("\n") { (k, v) -> "- $k -> $v" }
    }

    private fun isEligibleTerm(key: String, value: String): Boolean {
        val longEnough = key.length >= minTermLengthFor(key) && value.isNotEmpty()
        return longEnough && key !in STOP_WORDS && key !in CJK_STOP_WORDS
    }

    private fun loadDiskLocked(key: String): Map<String, String> {
        val file = File(rootDir, "$key.json")
        if (!file.isFile) return emptyMap()
        return runCatching {
            RustBridge.json.decodeFromString<StoredSeriesGlossary>(file.readText(Charsets.UTF_8)).entries
        }.getOrDefault(emptyMap())
    }
}
