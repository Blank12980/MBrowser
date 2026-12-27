package app.mbrowser.engine.sts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.mbrowser.engine.translation.configureOrtSessionOptions
import app.mbrowser.rust.RustSpeechBridge
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max

private const val PIPER_SENTENCE_MAX_CHARS = 240
private const val PIPER_PAUSE_MS = 110
private const val MILLIS_PER_SECOND = 1000
private const val SILERO_CONTEXT_SAMPLES = 64
private const val SILERO_STATE_WIDTH = 128
private const val SILERO_THRESHOLD = 0.45f
private const val MIN_PIPER_SAMPLE_RATE = 8_000
private const val MAX_PIPER_SAMPLE_RATE = 96_000
private const val MAX_PIPER_TOTAL_SAMPLES = 96_000L * 600L
private const val TEN = 10
private const val ELEVEN = 11
private const val TWENTY = 20
private const val HUNDRED = 100
private const val THOUSAND = 1000

internal class SpeechSession(file: File) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        configureOrtSessionOptions(it, lowMemory = true)
        it.setMemoryPatternOptimization(false)
        env.createSession(file.absolutePath, it)
    }
    val metadata: Map<String, String> get() = session.metadata.customMetadata

    fun <T> infer(vararg inputs: Pair<String, Any>, read: (OrtSession.Result) -> T): T {
        val tensors = mutableMapOf<String, OnnxTensor>()
        return try {
            for ((name, value) in inputs) tensors[name] = OnnxTensor.createTensor(env, value)
            session.run(tensors).use(read)
        } finally {
            tensors.values.forEach(OnnxTensor::close)
        }
    }

    override fun close() = session.close()
}

private fun OrtSession.Result.floats(index: Int) = (get(index) as OnnxTensor).floatBuffer

internal class Silero(private val session: SpeechSession) {
    private val context = FloatArray(SILERO_CONTEXT_SAMPLES)
    private val state = Array(2) { arrayOf(FloatArray(SILERO_STATE_WIDTH)) }

    fun reset() {
        context.fill(0f)
        state.forEach { layer -> layer.forEach { it.fill(0f) } }
    }

    fun active(frame: FloatArray): Boolean {
        val samples = context + frame
        frame.copyInto(context, 0, frame.size - context.size)
        return session.infer("input" to arrayOf(samples), "sr" to RATE.toLong(), "state" to state) { result ->
            val updated = result.floats(1)
            for (layer in state) updated.get(layer.single())
            result.floats(0).get() >= SILERO_THRESHOLD
        }
    }
}

internal class SenseVoice(private val session: SpeechSession, directory: File) {
    private val meta = session.metadata
    private val features = SenseVoiceFeatures(meta)
    private val tokens = File(directory, "tokens.txt").useLines { lines ->
        lines.filter(String::isNotBlank).associate { it.substringAfterLast(' ').toInt() to it.substringBeforeLast(' ') }
    }
    private val tags = Regex("<\\|[^|]+\\|>")
    private val langTag = Regex("<\\|(en|zh|ja|ko|yue)\\|>")

    fun recognize(samples: FloatArray, lang: String): String = recognizeWithLanguage(samples, lang).first

    fun recognizeWithLanguage(samples: FloatArray, lang: String): Pair<String, String> {
        val x = features.extract(samples)
        val langKey = "lang_$lang"
        val langId = (meta[langKey] ?: meta["lang_auto"] ?: meta.getValue("lang_en")).toInt()
        val result = session.infer(
            "x" to arrayOf(x),
            "x_length" to intArrayOf(x.size),
            "language" to intArrayOf(langId),
            "text_norm" to intArrayOf(meta.getValue("with_itn").toInt()),
        ) { output ->
            val width = (output[0] as OnnxTensor).info.shape.last().toInt()
            decodeCtc(output.floats(0), width, tokens)
        }
        if ("<|nospeech|>" in result) return "" to ""
        val detected = langTag.find(result)?.groupValues?.getOrNull(1).orEmpty()
        return result.replace(tags, "").trim() to detected
    }
}

internal fun decodeCtc(logits: FloatBuffer, width: Int, tokens: Map<Int, String>): String = buildString {
    var previous = 0
    while (logits.hasRemaining()) {
        var best = Float.NEGATIVE_INFINITY
        var id = 0
        for (i in 0 until width) {
            val next = logits.get()
            if (next > best) {
                id = i
                best = next
            }
        }
        if (id != previous && id != 0) tokens[id]?.let { append(it.replace('▁', ' ')) }
        previous = id
    }
}

internal class Piper(private val session: SpeechSession, file: File) {
    private val config = JSONObject(File(file.path + ".json").readText())
    private val phonemes = config.getJSONObject("phoneme_id_map")
    private val rate = config.getJSONObject("audio").getInt("sample_rate").also {
        require(it in MIN_PIPER_SAMPLE_RATE..MAX_PIPER_SAMPLE_RATE) { "Invalid Piper sample rate: $it" }
    }
    private val scales = listOf("noise_scale", "length_scale", "noise_w").map {
        config.getJSONObject("inference").getDouble(it).toFloat()
    }.toFloatArray()

    val sampleRate: Int get() = rate

    fun synthesize(text: String): FloatArray = resample(synthesizeNative(text), rate, RATE)

    fun synthesizeNative(text: String, shouldCancel: () -> Boolean = { false }): FloatArray {
        val chunks = splitIntoPiperChunks(text, PIPER_SENTENCE_MAX_CHARS)
        if (chunks.isEmpty()) return FloatArray(0)
        if (shouldCancel()) throw CancellationException("Piper synthesis cancelled")
        if (chunks.size == 1) return synthesizeChunk(chunks[0])
        val pauseSamples = (rate * PIPER_PAUSE_MS) / MILLIS_PER_SECOND
        val parts = mutableListOf<FloatArray>()
        for (chunk in chunks) {
            if (shouldCancel()) throw CancellationException("Piper synthesis cancelled")
            synthesizeChunk(chunk).takeIf { it.isNotEmpty() }?.let { parts += it }
        }
        if (parts.isEmpty()) return FloatArray(0)
        val totalLong = parts.fold(0L) { acc, pcm -> acc + pcm.size } + pauseSamples.toLong() * max(0, parts.size - 1)
        check(totalLong in 0L..MAX_PIPER_TOTAL_SAMPLES) { "Piper synthesized audio exceeds size limit" }
        val out = FloatArray(totalLong.toInt())
        var offset = 0
        parts.forEachIndexed { idx, pcm ->
            pcm.copyInto(out, offset)
            offset += pcm.size
            if (idx < parts.lastIndex) offset += pauseSamples
        }
        return out
    }

    private fun synthesizeChunk(text: String): FloatArray {
        val ids = buildList<Long> {
            add(1L)
            for (ch in russianPhones(text)) {
                val values = phonemes.optJSONArray(ch.toString()) ?: continue
                for (i in 0 until values.length()) add(values.getLong(i))
                add(0L)
            }
            add(2L)
        }.toLongArray()
        if (ids.size <= 2) return FloatArray(0)
        return session.infer(
            "input" to arrayOf(ids),
            "input_lengths" to longArrayOf(ids.size.toLong()),
            "scales" to scales,
        ) { output ->
            val values = output.floats(0)
            val pcm = FloatArray(values.remaining())
            values.get(pcm)
            pcm
        }
    }
}

internal fun splitIntoPiperChunks(text: String, maxChars: Int = PIPER_SENTENCE_MAX_CHARS): List<String> {
    val clean = text.trim()
    if (clean.isEmpty()) return emptyList()
    if (clean.length <= maxChars) return listOf(clean)
    val sentences = clean.split(Regex("(?<=[.!?…])\\s+")).filter { it.isNotBlank() }
    val out = mutableListOf<String>()
    val current = StringBuilder()
    for (sentence in sentences) {
        if (sentence.length > maxChars) {
            if (current.isNotEmpty()) {
                out.add(current.toString().trim())
                current.clear()
            }
            out.addAll(splitByWhitespace(sentence, maxChars))
        } else if (current.isNotEmpty() && current.length + 1 + sentence.length > maxChars) {
            out.add(current.toString().trim())
            current.clear()
            current.append(sentence)
        } else {
            if (current.isNotEmpty()) current.append(' ')
            current.append(sentence)
        }
    }
    if (current.isNotEmpty()) out.add(current.toString().trim())
    return out
}

private fun splitByWhitespace(text: String, maxChars: Int): List<String> {
    val out = mutableListOf<String>()
    val buf = StringBuilder()
    for (word in text.split(Regex("\\s+"))) {
        if (word.isEmpty()) continue
        if (buf.isNotEmpty() && buf.length + 1 + word.length > maxChars) {
            out.add(buf.toString())
            buf.clear()
        }
        if (buf.isNotEmpty()) buf.append(' ')
        buf.append(word)
    }
    if (buf.isNotEmpty()) out.add(buf.toString())
    return out
}

private val phones = mapOf(
    'а' to "a", 'б' to "b", 'в' to "v", 'г' to "ɡ", 'д' to "d", 'е' to "e", 'ё' to "o", 'ж' to "ʐ",
    'з' to "z", 'и' to "i", 'й' to "j", 'к' to "k", 'л' to "ɫ", 'м' to "m", 'н' to "n", 'о' to "o",
    'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "x", 'ц' to "ts",
    'ч' to "tɕ", 'ш' to "ʂ", 'щ' to "ɕː", 'ы' to "ɨ", 'э' to "ɛ", 'ю' to "u", 'я' to "a",
    'ь' to "", 'ъ' to "",
)
private val digits = listOf("ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять")
private val teens = listOf(
    "десять", "одиннадцать", "двенадцать", "тринадцать", "четырнадцать",
    "пятнадцать", "шестнадцать", "семнадцать", "восемнадцать", "девятнадцать",
)
private val tensWords = listOf("", "", "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят", "семьдесят", "восемьдесят", "девяносто")
private val hundredsWords = listOf("", "сто", "двести", "триста", "четыреста", "пятьсот", "шестьсот", "семьсот", "восемьсот", "девятьсот")
private val devoiced = mapOf('б' to 'п', 'в' to 'ф', 'г' to 'к', 'д' to 'т', 'ж' to 'ш', 'з' to 'с')
private val ruVowels = setOf('а', 'е', 'ё', 'и', 'о', 'у', 'ы', 'э', 'ю', 'я')

/** Russian grapheme-to-phoneme entry point: delegates to Rust native G2P on device with Kotlin JVM fallback. */
internal fun russianPhones(text: String): String =
    RustSpeechBridge.russianToIpa(text) ?: kotlinRussianPhonesFallback(text)

internal fun kotlinRussianPhonesFallback(text: String): String {
    val expanded = text.lowercase()
        .replace(Regex("\\d+")) { " " + verbalizeSmallInt(it.value) + " " }
        .replace("что", "што")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (expanded.isEmpty()) return ""
    return expanded.split(' ').joinToString(" ") { word -> fallbackWordIpa(word) }
}

private fun fallbackWordIpa(word: String): String = buildString {
    val stressIdx = fallbackStressIndex(word)
    var currentVowel = 0
    for ((i, letter) in word.withIndex()) {
        val next = word.getOrNull(i + 1) ?: ' '
        val prev = word.getOrNull(i - 1) ?: ' '
        val ch = if (!next.isLetter()) devoiced[letter] ?: letter else letter
        val needJ = ch in "еёюя" && (!prev.isLetter() || prev in "аеёиоуыэюяьъ")
        val isVowel = ch in ruVowels
        val stressed = isVowel && currentVowel == stressIdx
        if (isVowel) currentVowel++
        appendFallbackSymbol(ch, next, needJ, stressed)
    }
}

private val fallbackStressDict = mapOf(
    "привет" to 1,
    "двенадцать" to 1,
    "тысячи" to 0,
    "двадцать" to 0,
)

private fun fallbackStressIndex(word: String): Int {
    val vowelCount = word.count { it in ruVowels }
    return when {
        'ё' in word -> word.filter { it in ruVowels }.indexOf('ё')
        word in fallbackStressDict -> fallbackStressDict.getValue(word).coerceIn(0, (vowelCount - 1).coerceAtLeast(0))
        vowelCount <= 1 -> 0
        else -> (vowelCount - 2).coerceAtLeast(0)
    }
}

private fun StringBuilder.appendFallbackSymbol(ch: Char, next: Char, needJ: Boolean, stressed: Boolean) {
    val soft = ch in "бвгдзклмнпрстфх" && next in "еёиюяь"
    if (needJ) append('j')
    if (ch in ruVowels && stressed) append('ˈ')
    val ipa = when {
        ch == 'о' && !stressed -> "a"
        ch == 'е' && !stressed && !needJ -> "i"
        soft && ch == 'л' -> "l"
        else -> phones[ch] ?: ch.toString()
    }
    append(ipa)
    if (soft) append('ʲ')
}

private fun verbalizeSmallInt(raw: String): String {
    val num = raw.toIntOrNull()
    if (num == null || num >= THOUSAND * THOUSAND) return raw.map { digits.getOrNull(it - '0') ?: "" }.joinToString(" ")
    if (num == 0) return "ноль"
    val parts = mutableListOf<String>()
    val thousands = num / THOUSAND
    if (thousands > 0) {
        parts += underThousandWords(thousands)
        parts += if (thousands % TEN == 1 && thousands % HUNDRED != ELEVEN) "тысяча" else "тысяч"
    }
    val rem = num % THOUSAND
    if (rem > 0) parts += underThousandWords(rem)
    return parts.joinToString(" ")
}

private fun underThousandWords(n: Int): List<String> {
    val out = mutableListOf<String>()
    val h = n / HUNDRED
    if (h > 0) out += hundredsWords[h]
    val rem = n % HUNDRED
    if (rem >= TWENTY) {
        out += tensWords[rem / TEN]
        if (rem % TEN > 0) out += digits[rem % TEN]
    } else if (rem >= TEN) {
        out += teens[rem - TEN]
    } else if (rem > 0) {
        out += digits[rem]
    }
    return out
}
