package app.mbrowser.engine.sts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.mbrowser.engine.translation.configureOrtSessionOptions
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer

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
    private val context = FloatArray(64)
    private val state = Array(2) { arrayOf(FloatArray(128)) }

    fun active(frame: FloatArray): Boolean {
        val samples = context + frame
        frame.copyInto(context, 0, frame.size - context.size)
        return session.infer("input" to arrayOf(samples), "sr" to RATE.toLong(), "state" to state) { result ->
            val updated = result.floats(1)
            for (layer in state) updated.get(layer.single())
            val threshold = .45f
            result.floats(0).get() >= threshold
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

    fun recognize(samples: FloatArray, lang: String): String {
        val x = features.extract(samples)
        val result = session.infer(
            "x" to arrayOf(x),
            "x_length" to intArrayOf(x.size),
            "language" to intArrayOf(meta.getValue("lang_$lang").toInt()),
            "text_norm" to intArrayOf(meta.getValue("with_itn").toInt()),
        ) { output ->
            val width = (output[0] as OnnxTensor).info.shape.last().toInt()
            decodeCtc(output.floats(0), width, tokens)
        }
        return if ("<|nospeech|>" in result) "" else result.replace(tags, "").trim()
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
        if (id != previous && id != 0) append(tokens.getValue(id).replace('▁', ' '))
        previous = id
    }
}

internal class Piper(private val session: SpeechSession, file: File) {
    private val config = JSONObject(File(file.path + ".json").readText())
    private val phonemes = config.getJSONObject("phoneme_id_map")
    private val rate = config.getJSONObject("audio").getInt("sample_rate")
    private val scales = listOf("noise_scale", "length_scale", "noise_w").map {
        config.getJSONObject("inference").getDouble(it).toFloat()
    }.toFloatArray()

    fun synthesize(text: String): FloatArray {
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
            resample(pcm, rate, RATE)
        }
    }
}

private val phones = mapOf(
    'а' to "a", 'б' to "b", 'в' to "v", 'г' to "ɡ", 'д' to "d", 'е' to "e", 'ё' to "o", 'ж' to "ʐ",
    'з' to "z", 'и' to "i", 'й' to "j", 'к' to "k", 'л' to "ɫ", 'м' to "m", 'н' to "n", 'о' to "o",
    'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "x", 'ц' to "ts",
    'ч' to "tɕ", 'ш' to "ʂ", 'щ' to "ɕː", 'ы' to "ɨ", 'э' to "ɛ", 'ю' to "u", 'я' to "a",
    'ь' to "", 'ъ' to "",
)
private val digits = listOf("ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять")
private val devoiced = mapOf('б' to 'п', 'в' to 'ф', 'г' to 'к', 'д' to 'т', 'ж' to 'ш', 'з' to 'с')

// Lightweight Russian grapheme-to-phoneme rules. Piper consumes IPA symbols, not Cyrillic.
internal fun russianPhones(text: String): String = buildString {
    val words = text.lowercase().replace(Regex("[0-9]")) { " " + digits[it.value.toInt()] + " " }
        .replace(Regex("\\s+"), " ").replace("что", "што")
    for ((i, letter) in words.withIndex()) {
        val next = words.getOrNull(i + 1) ?: ' '
        val prev = words.getOrNull(i - 1) ?: ' '
        val ch = if (!next.isLetter()) devoiced[letter] ?: letter else letter
        val soft = ch in "бвгдзклмнпрстфх" && next in "еёиюяь"
        if (ch in "еёюя" && (!prev.isLetter() || prev in "аеёиоуыэюяьъ")) append('j')
        if (ch == 'ё') append('ˈ')
        append(if (soft && ch == 'л') "l" else phones[ch] ?: ch.toString())
        if (soft) append('ʲ')
    }
}
