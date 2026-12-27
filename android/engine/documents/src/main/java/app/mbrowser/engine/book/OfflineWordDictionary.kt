package app.mbrowser.engine.book

import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R
import app.mbrowser.engine.writeTextAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private const val MAX_CUSTOM_DICT_BYTES = 16 * 1024 * 1024
private const val MIN_WORD_LEN = 2
private const val MAX_WORD_LEN = 48
private const val MIN_STEM_LEN = 3
private const val SUFFIX_LEN_2 = 2
private const val SUFFIX_LEN_3 = 3
private const val UTF16_BOM_HI = 0xFF
private const val UTF16_BOM_LO = 0xFE

data class DictionaryLookupResult(
    val queryWord: String,
    val matchedLemma: String,
    val definition: String,
    val sourceLabel: String,
)

/**
 * Offline tap-word dictionary providing:
 * 1) Built-in high-frequency EN->RU lexicon + English morphological lemmatizer/irregular table;
 * 2) Persistent user-imported `.tsv` / `.txt` / ABBYY Lingvo `.dsl` custom dictionaries stored in app filesDir.
 */
object OfflineWordDictionary {
    private val dslTagRegex = Regex("""\[[^\]]*]""")
    private val sepLineRegex = Regex("""^\s*([^\t:=]{1,64}?)\s*(?:\t|\s+-\s+|:\s+)(.+?)\s*$""")
    private val cacheLock = Any()

    @Volatile
    private var cachedCustomDir: String? = null
    private val customEntries = ConcurrentHashMap<String, String>()

    fun customDictionaryFile(filesDir: File): File {
        val dir = File(filesDir, "dictionaries").apply { if (!exists()) mkdirs() }
        return File(dir, "custom_dict.tsv")
    }

    suspend fun preload(filesDir: File) = withContext(Dispatchers.IO) {
        ensureCustomLoaded(filesDir)
    }

    suspend fun customEntryCountAsync(filesDir: File): Int = withContext(Dispatchers.IO) {
        customEntryCount(filesDir)
    }

    suspend fun lookupAsync(filesDir: File, rawWord: String): DictionaryLookupResult? = withContext(Dispatchers.IO) {
        lookup(filesDir, rawWord)
    }

    fun customEntryCount(filesDir: File): Int {
        ensureCustomLoaded(filesDir)
        return customEntries.size
    }

    fun lookup(filesDir: File, rawWord: String): DictionaryLookupResult? {
        val clean = normalizeWord(rawWord) ?: return null
        ensureCustomLoaded(filesDir)
        for (candidate in candidateForms(clean)) {
            customEntries[candidate]?.let { def ->
                return DictionaryLookupResult(
                    clean,
                    candidate,
                    def,
                    docStr(R.string.doc_dict_custom, "Personal dictionary"),
                )
            }
        }
        for (candidate in candidateForms(clean)) {
            builtInEnRuLexicon[candidate]?.let { def ->
                return DictionaryLookupResult(
                    clean,
                    candidate,
                    def,
                    docStr(R.string.doc_dict_builtin, "Built-in EN→RU dictionary"),
                )
            }
        }
        return null
    }

    fun importDictionaryBytes(filesDir: File, filename: String, bytes: ByteArray): Int {
        check(bytes.size <= MAX_CUSTOM_DICT_BYTES) {
            docStr(R.string.doc_dict_err_size, "Dictionary file exceeds 16 MB")
        }
        val text = decodeDictText(bytes)
        val parsed = if (filename.endsWith(".dsl", ignoreCase = true)) {
            parseDsl(text)
        } else {
            parseTsvOrTxt(text)
        }
        check(parsed.isNotEmpty()) {
            docStr(R.string.doc_dict_err_empty, "No dictionary entries found (.tsv, .txt, or .dsl)")
        }
        synchronized(cacheLock) {
            ensureCustomLoadedLocked(filesDir)
            val merged = LinkedHashMap(customEntries)
            parsed.forEach { (k, v) -> merged[k] = v }
            val serialized = merged.entries.joinToString("\n") {
                it.key + '\t' + it.value.replace('\t', ' ').replace('\n', ' ')
            }
            check(serialized.toByteArray(Charsets.UTF_8).size <= MAX_CUSTOM_DICT_BYTES) {
                docStr(R.string.doc_dict_err_size, "Dictionary file exceeds 16 MB")
            }
            writeTextAtomically(customDictionaryFile(filesDir), serialized, Charsets.UTF_8)
            customEntries.clear()
            customEntries.putAll(merged)
            cachedCustomDir = filesDir.absolutePath
        }
        return parsed.size
    }

    fun clearCustomDictionary(filesDir: File) {
        synchronized(cacheLock) {
            customEntries.clear()
            cachedCustomDir = filesDir.absolutePath
            customDictionaryFile(filesDir).delete()
        }
    }

    fun extractWordAtOffset(text: String, offset: Int): String? {
        if (text.isEmpty() || offset !in text.indices) return null
        if (!isWordBodyChar(text[offset])) return null
        var start = offset
        while (start > 0 && isWordBodyChar(text[start - 1])) start--
        var end = offset + 1
        while (end < text.length && isWordBodyChar(text[end])) end++
        return normalizeWord(text.substring(start, end))
    }

    private fun isWordBodyChar(ch: Char): Boolean =
        ch.isLetter() || ch == '-' || ch == '\'' || ch == '’'

    private fun normalizeWord(raw: String): String? {
        val cleaned = raw.trim { !it.isLetter() }.lowercase(Locale.ROOT)
        return cleaned.takeIf { it.length in MIN_WORD_LEN..MAX_WORD_LEN }
    }

    private fun ensureCustomLoaded(filesDir: File) {
        val dirKey = filesDir.absolutePath
        if (cachedCustomDir == dirKey) return
        synchronized(cacheLock) {
            ensureCustomLoadedLocked(filesDir)
        }
    }

    private fun ensureCustomLoadedLocked(filesDir: File) {
        val dirKey = filesDir.absolutePath
        if (cachedCustomDir == dirKey) return
        customEntries.clear()
        val file = customDictionaryFile(filesDir)
        if (file.isFile && file.length() <= MAX_CUSTOM_DICT_BYTES.toLong()) {
            parseTsvOrTxt(file.readText(Charsets.UTF_8)).forEach { (k, v) ->
                customEntries[k] = v
            }
        }
        cachedCustomDir = dirKey
    }

    internal fun parseTsvOrTxt(text: String): Map<String, String> = buildMap {
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val match = sepLineRegex.find(line) ?: return@forEach
            val word = normalizeWord(match.groupValues[1]) ?: return@forEach
            val def = match.groupValues[2].trim()
            if (def.isNotEmpty()) put(word, def)
        }
    }

    internal fun parseDsl(text: String): Map<String, String> = buildMap {
        var currentHeads = emptyList<String>()
        val defLines = mutableListOf<String>()
        fun flushEntry() {
            if (currentHeads.isNotEmpty() && defLines.isNotEmpty()) {
                val cleanDef = defLines.joinToString("; ").trim()
                if (cleanDef.isNotEmpty()) {
                    currentHeads.forEach { head -> normalizeWord(head)?.let { put(it, cleanDef) } }
                }
            }
            currentHeads = emptyList()
            defLines.clear()
        }
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trimEnd()
            if (line.startsWith("#")) return@forEach
            if (line.isBlank()) {
                flushEntry()
            } else if (!line[0].isWhitespace()) {
                if (defLines.isNotEmpty()) flushEntry()
                currentHeads = currentHeads + line.trim()
            } else if (currentHeads.isNotEmpty()) {
                val stripped = line.replace(dslTagRegex, "").trim()
                if (stripped.isNotEmpty()) defLines += stripped
            }
        }
        flushEntry()
    }

    private fun decodeDictText(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == UTF16_BOM_HI.toByte() && bytes[1] == UTF16_BOM_LO.toByte() ->
            bytes.toString(Charsets.UTF_16LE).removePrefix("\uFEFF")
        bytes.size >= 2 && bytes[0] == UTF16_BOM_LO.toByte() && bytes[1] == UTF16_BOM_HI.toByte() ->
            bytes.toString(Charsets.UTF_16BE).removePrefix("\uFEFF")
        else -> runCatching {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        }.getOrElse { bytes.toString(Charset.forName("windows-1251")) }
    }

    private fun candidateForms(word: String): List<String> = linkedSetOf<String>().apply {
        add(word)
        irregularEnglishVerbs[word]?.let(::add)
        addInflectedStems(word, this)
    }.toList()

    private fun addInflectedStems(word: String, out: MutableSet<String>) {
        addPluralStems(word, out)
        addGerundAndPastStems(word, out)
        addModifierStems(word, out)
    }

    private fun addPluralStems(word: String, out: MutableSet<String>) {
        if (word.endsWith("ies") && word.length > MIN_STEM_LEN + SUFFIX_LEN_2) out += word.dropLast(SUFFIX_LEN_3) + "y"
        if (word.endsWith("ied") && word.length > MIN_STEM_LEN + SUFFIX_LEN_2) out += word.dropLast(SUFFIX_LEN_3) + "y"
        if (word.endsWith("es") && word.length > MIN_STEM_LEN + SUFFIX_LEN_2) out += word.dropLast(SUFFIX_LEN_2)
        if (word.endsWith("s") && word.length > MIN_STEM_LEN + 1 && !word.endsWith("ss")) out += word.dropLast(1)
    }

    private fun addGerundAndPastStems(word: String, out: MutableSet<String>) {
        if (word.endsWith("ing") && word.length > MIN_STEM_LEN + SUFFIX_LEN_3) {
            val stem = word.dropLast(SUFFIX_LEN_3)
            out += stem
            out += stem + "e"
            if (stem.length >= 2 && stem.last() == stem[stem.length - 2]) out += stem.dropLast(1)
        }
        if (word.endsWith("ed") && word.length > MIN_STEM_LEN + SUFFIX_LEN_2) {
            val stem = word.dropLast(SUFFIX_LEN_2)
            out += stem
            out += word.dropLast(1)
            if (stem.length >= 2 && stem.last() == stem[stem.length - 2]) out += stem.dropLast(1)
        }
    }

    private fun addModifierStems(word: String, out: MutableSet<String>) {
        if (word.endsWith("er") && word.length > MIN_STEM_LEN + SUFFIX_LEN_2) out += word.dropLast(SUFFIX_LEN_2)
        if (word.endsWith("est") && word.length > MIN_STEM_LEN + SUFFIX_LEN_3) out += word.dropLast(SUFFIX_LEN_3)
        if (word.endsWith("ly") && word.length > MIN_STEM_LEN + SUFFIX_LEN_2) out += word.dropLast(SUFFIX_LEN_2)
    }
}
