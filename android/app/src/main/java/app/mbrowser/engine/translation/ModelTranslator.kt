package app.mbrowser.engine.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.mbrowser.rust.RustBridge
import com.google.mlkit.nl.languageid.LanguageIdentification
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.util.Locale

internal fun hasRepetitionLoop(tokens: List<Int>): Boolean {
    val n = tokens.size
    if (n >= 5 && (1..4).all { tokens[n - 1 - it] == tokens[n - 1] }) return true
    if (n >= 8) {
        val a = tokens[n - 2]
        val b = tokens[n - 1]
        if (tokens[n - 4] == a && tokens[n - 3] == b &&
            tokens[n - 6] == a && tokens[n - 5] == b &&
            tokens[n - 8] == a && tokens[n - 7] == b
        ) return true
    }
    if (n >= 12) {
        val a = tokens[n - 3]
        val b = tokens[n - 2]
        val c = tokens[n - 1]
        if (tokens[n - 6] == a && tokens[n - 5] == b && tokens[n - 4] == c &&
            tokens[n - 9] == a && tokens[n - 8] == b && tokens[n - 7] == c &&
            tokens[n - 12] == a && tokens[n - 11] == b && tokens[n - 10] == c
        ) return true
    }
    return false
}

internal fun trimRepetitionLoop(tokens: List<Int>): List<Int> {
    val n = tokens.size
    if (n >= 5 && (1..4).all { tokens[n - 1 - it] == tokens[n - 1] }) {
        val rep = tokens.last()
        var cut = n - 1
        while (cut > 0 && tokens[cut - 1] == rep) cut--
        return tokens.subList(0, cut + 1)
    }
    if (n >= 8) {
        val a = tokens[n - 2]
        val b = tokens[n - 1]
        if (tokens[n - 4] == a && tokens[n - 3] == b &&
            tokens[n - 6] == a && tokens[n - 5] == b
        ) return tokens.subList(0, n - 4)
    }
    if (n >= 12) {
        val a = tokens[n - 3]
        val b = tokens[n - 2]
        val c = tokens[n - 1]
        if (tokens[n - 6] == a && tokens[n - 5] == b && tokens[n - 4] == c &&
            tokens[n - 9] == a && tokens[n - 8] == b && tokens[n - 7] == c
        ) return tokens.subList(0, n - 6)
    }
    return tokens
}

internal class ModelTranslator private constructor(
    private val pack: TranslationModelPackage,
    private val directory: File,
    private val release: () -> Unit,
) : Closeable {
    val cacheIdentity = "${pack.id}@${pack.revision}"
    private val vocabulary by lazy { Vocabulary(directory, pack.runtime == "nllb") }
    private val tiny = lazy { TinyDecoder(directory, vocabulary) }
    private val onnx = lazy { OrtDecoder(directory, vocabulary, pack.runtime == "nllb") }

    suspend fun translate(
        blocks: List<TranslationBlock>,
        target: String,
        explicitSourceLanguage: String = "",
    ): List<String> {
        return when (pack.runtime) {
            "tflite" -> {
                val decoder = tiny.value
                blocks.map { block ->
                    checkSource(explicitSourceLanguage)
                    runCatching {
                        translateSegments(vocabulary, block.text, decoder.inputLimit) { decoder.generate(it) }
                    }.getOrElse { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        block.text
                    }
                }
            }
            "marian", "nllb" -> {
                val decoder = onnx.value
                val languageId = if (pack.runtime == "nllb") LanguageIdentification.getClient() else null
                try {
                    translateOnnx(blocks, target, explicitSourceLanguage, decoder, languageId)
                } finally {
                    languageId?.close()
                }
            }
            else -> error("Неизвестный формат модели")
        }
    }

    private suspend fun translateOnnx(
        blocks: List<TranslationBlock>,
        target: String,
        explicitSourceLanguage: String,
        decoder: OrtDecoder,
        identifier: com.google.mlkit.nl.languageid.LanguageIdentifier?,
    ): List<String> {
        data class Segment(val index: Int, val rawText: String, val tokens: IntArray, val language: String)
        val outputs = Array(blocks.size) { mutableListOf<String>() }
        val pending = mutableListOf<Segment>()
        if (pack.runtime == "marian") checkSource(explicitSourceLanguage)
        for ((index, block) in blocks.withIndex()) {
            currentCoroutineContext().ensureActive()
            val source = block.sourceLanguage.takeUnless { it == "und" }
                ?: identifier?.identifyLanguage(block.text)?.await() ?: pack.source
            val tokens = vocabulary.encode(block.text)
            if (tokens.isEmpty() || source == target) {
                outputs[index].add(block.text)
            } else {
                for (piece in tokens.toList().chunked(254)) {
                    pending += Segment(index, block.text, piece.toIntArray(), source)
                }
            }
        }
        for ((source, segments) in pending.groupBy { it.language }) {
            for (group in segments.chunked(if (pack.runtime == "nllb") 2 else 4)) {
                val translated = runCatching {
                    decoder.generate(group.map { it.tokens }, source, target)
                }.getOrElse { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    null
                }
                if (translated != null) {
                    group.zip(translated).forEach { (segment, tokens) ->
                        val text = vocabulary.decode(tokens).takeIf { it.isNotBlank() } ?: segment.rawText
                        outputs[segment.index] += text
                    }
                } else if (group.size > 1) {
                    for (segment in group) {
                        val single = runCatching { decoder.generate(listOf(segment.tokens), source, target).firstOrNull() }.getOrNull()
                        val text = single?.let { vocabulary.decode(it) }?.takeIf { it.isNotBlank() } ?: segment.rawText
                        outputs[segment.index] += text
                    }
                } else {
                    group.forEach { segment -> outputs[segment.index] += segment.rawText }
                }
            }
        }
        return outputs.mapIndexed { idx, list ->
            list.joinToString(" ").trim().ifBlank { blocks[idx].text }
        }
    }

    private fun checkSource(explicitSourceLanguage: String) {
        val source = explicitSourceLanguage.trim().substringBefore('-')
        check(source.isBlank() || source == "und" || source == pack.source) {
            "Пакет ${pack.label} не поддерживает язык $explicitSourceLanguage"
        }
    }

    override fun close() {
        try {
            if (tiny.isInitialized()) tiny.value.close()
            if (onnx.isInitialized()) onnx.value.close()
        } finally {
            release()
        }
    }

    companion object {
        fun open(pack: TranslationModelPackage, directory: File, release: () -> Unit): ModelTranslator =
            ModelTranslator(pack, directory, release)
    }
}

private suspend fun translateSegments(
    vocabulary: Vocabulary,
    text: String,
    inputLimit: Int,
    generate: suspend (IntArray) -> List<Int>,
): String {
    val ids = vocabulary.encode(text)
    if (ids.isEmpty()) return text
    return ids.toList().chunked(inputLimit).map {
        currentCoroutineContext().ensureActive()
        vocabulary.decode(generate(it.toIntArray()))
    }.joinToString(" ").trim().ifBlank { text }
}

private class Vocabulary(directory: File, private val nllb: Boolean) {
    val config = JSONObject(File(directory, "config.json").readText())
    private val generation = File(directory, "generation_config.json").takeIf(File::isFile)
        ?.let { JSONObject(it.readText()) } ?: config
    val eos = config.getInt("eos_token_id")
    val pad = config.getInt("pad_token_id")
    val start = generation.optInt("decoder_start_token_id", config.optInt("decoder_start_token_id", pad))
    private val unknown = config.optInt("unk_token_id", if (nllb) 3 else 1)
    private val from = File(directory, if (nllb) "sentencepiece.bpe.model" else "source.spm").absolutePath
    private val to = if (nllb) from else File(directory, "target.spm").absolutePath
    private val pieces = if (nllb) {
        val tokenizer = JSONObject(File(directory, "tokenizer.json").readText())
        val model = tokenizer.getJSONObject("model")
        buildMap {
            val objectVocabulary = model.optJSONObject("vocab")
            val arrayVocabulary = model.optJSONArray("vocab")
            when {
                objectVocabulary != null -> objectVocabulary.keys().forEach { put(it, objectVocabulary.getInt(it)) }
                arrayVocabulary != null -> for (i in 0 until arrayVocabulary.length()) {
                    put(arrayVocabulary.getJSONArray(i).getString(0), i)
                }
                else -> error("В пакете NLLB отсутствует словарь")
            }
            val special = tokenizer.getJSONArray("added_tokens")
            for (i in 0 until special.length()) {
                val item = special.getJSONObject(i)
                put(item.getString("content"), item.getInt("id"))
            }
        }
    } else {
        val vocab = JSONObject(File(directory, "vocab.json").readText())
        vocab.keys().asSequence().associateWith(vocab::getInt)
    }
    private val inverse = pieces.entries.associate { it.value to it.key }
    private val languageCodes by lazy {
        val code = Regex("[a-z]{3}_[A-Z][a-z]{3}")
        pieces.keys.filter(code::matches)
    }

    fun encode(text: String): IntArray =
        RustBridge.tokenizeSentencePiece(from, text).map { pieces[it] ?: unknown }.toIntArray()

    fun decode(ids: List<Int>): String = RustBridge.decodeSentencePiece(
        to, ids.asSequence().filter { it != pad && it != eos }.mapNotNull(inverse::get).toList(),
    ).trim()

    fun languageId(language: String): Int {
        val lang = language.lowercase(Locale.ROOT)
        val tag = when (lang) {
            "zh", "zh-cn", "zh-hans" -> "zho_Hans"
            "zh-tw", "zh-hant" -> "zho_Hant"
            "en" -> "eng_Latn"
            "ru" -> "rus_Cyrl"
            "ja" -> "jpn_Jpan"
            "ko" -> "kor_Hang"
            else -> {
                val locale = Locale.forLanguageTag(language)
                val iso3 = runCatching { locale.isO3Language }.getOrDefault("")
                languageCodes.firstOrNull { it.equals(language, ignoreCase = true) } ?: languageCodes.singleOrNull {
                    it.startsWith("${iso3}_") && (locale.script.isBlank() || it.substringAfter('_') == locale.script)
                } ?: language
            }
        }
        return pieces[tag] ?: error("Язык $language недоступен в NLLB. Укажите язык документа.")
    }
}

private class TinyDecoder(directory: File, private val vocabulary: Vocabulary) : Closeable {
    private val interpreter = Interpreter(File(directory, "model.tflite"), Interpreter.Options().setNumThreads(2))
    private val steps = interpreter.getInputTensorFromSignature("input_ids", "encode").shape()[1]
    val inputLimit = steps - 1

    suspend fun generate(ids: IntArray): List<Int> {
        val tokens = IntArray(steps) { i -> ids.getOrNull(i) ?: if (i == ids.size) vocabulary.eos else vocabulary.pad }
        val mask = FloatArray(steps) { i -> if (i <= ids.size) 0f else -1e9f }
        val encoderOutputs = outputs("encode")
        interpreter.runSignature(
            mapOf("input_ids" to arrayOf(tokens), "input_pos" to IntArray(steps) { it }, "pad_mask" to mask),
            encoderOutputs, "encode",
        )
        val hidden = encoderOutputs.values.single() as ByteBuffer
        val prefill = outputs("prefill")
        val buffers = arrayOf(outputs("decode"), outputs("decode"))
        val state = interpreter.getSignatureInputs("prefill").filter { it.contains("kv_cache") }
            .associateWith { key -> allocate(interpreter.getInputTensorFromSignature(key, "prefill").numBytes()) }
        val result = mutableListOf<Int>()
        var previous = vocabulary.start
        var prior: Map<String, Any> = state
        val selfLengths = state.keys.filter { it.startsWith("self_") }.map {
            interpreter.getInputTensorFromSignature(it, "prefill").shape()[1]
        }
        val limit = selfLengths.minOrNull() ?: 256
        repeat(limit) { index ->
            currentCoroutineContext().ensureActive()
            val signature = if (index == 0) "prefill" else "decode"
            val output = if (index == 0) prefill else buffers[index % 2]
            val input = HashMap<String, Any>()
            input["encoder_hidden_states"] = hidden.rewindBuffer()
            input["decoder_input_ids"] = arrayOf(intArrayOf(previous))
            input["decoder_input_pos"] = intArrayOf(index)
            input["pad_mask"] = mask
            for (key in state.keys) input[key] = (prior.getValue(key) as ByteBuffer).rewindBuffer()
            output.values.forEach { (it as ByteBuffer).rewind() }
            interpreter.runSignature(input, output, signature)
            val scores = (output.getValue("logits") as ByteBuffer).rewindBuffer().asFloatBuffer()
            previous = bestToken(scores.capacity()) { candidate ->
                if (candidate == vocabulary.pad) Float.NEGATIVE_INFINITY else scores[candidate]
            }
            if (previous == vocabulary.eos) return result
            result += previous
            if (hasRepetitionLoop(result)) return trimRepetitionLoop(result)
            prior = output
        }
        return trimRepetitionLoop(result)
    }

    private fun outputs(signature: String): MutableMap<String, Any> =
        interpreter.getSignatureOutputs(signature).associateWithTo(linkedMapOf()) {
            allocate(interpreter.getOutputTensorFromSignature(it, signature).numBytes())
        }

    override fun close() = interpreter.close()
}

private class OrtDecoder(directory: File, private val vocab: Vocabulary, private val nllb: Boolean) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val opened = mutableListOf<OrtSession>()
    private val graphDir = if (nllb) File(directory, "onnx") else directory
    private val variant = if (nllb) "quantized" else "int8"
    private val encoderGraph = "encoder_model_$variant.onnx"
    private val decoderGraph = "decoder_model_$variant.onnx"
    private val encoder by lazy { open(encoderGraph).also(opened::add) }
    private val decoder by lazy { open(decoderGraph).also(opened::add) }
    private val nextDecoder by lazy { open("decoder_with_past_model_$variant.onnx").also(opened::add) }

    suspend fun generate(inputs: List<IntArray>, source: String, target: String): List<List<Int>> {
        val sentences = inputs.map { input ->
            if (nllb) intArrayOf(vocab.languageId(source), *input, vocab.eos) else input + vocab.eos
        }
        val count = sentences.size
        val width = sentences.maxOf { it.size }
        val ids = IntArray(count * width) { index -> sentences[index / width].getOrNull(index % width) ?: vocab.pad }
        val attention = IntArray(count * width) { index -> if (index % width < sentences[index / width].size) 1 else 0 }
        tensor(ids, count, width).use { inputTensor ->
            tensor(attention, count, width).use { mask ->
                val feeds = mapOf("input_ids" to inputTensor, "attention_mask" to mask)
                // NLLB's graphs exceed a gigabyte in total. Keep the one-shot sessions short-lived.
                val encoded = if (nllb) open(encoderGraph).use { it.run(feeds) } else encoder.run(feeds)
                encoded.use {
                    val hidden = encoded.get("last_hidden_state").orElseThrow() as OnnxTensor
                    return decode(hidden, mask, count, if (nllb) vocab.languageId(target) else null)
                }
            }
        }
    }

    private suspend fun decode(hidden: OnnxTensor, mask: OnnxTensor, count: Int, forced: Int?): List<List<Int>> {
        val previous = IntArray(count) { vocab.start }
        val completed = BooleanArray(count)
        var first: OrtSession.Result? = null
        var previousStep: OrtSession.Result? = null
        val result = List(count) { mutableListOf<Int>() }
        try {
            repeat(384) { index ->
                currentCoroutineContext().ensureActive()
                val step = tensor(previous, count, 1).use { token ->
                    fun runStep(session: OrtSession): OrtSession.Result {
                        val feeds = session.inputNames.associateWith { name ->
                            when (name) {
                                "input_ids", "decoder_input_ids" -> token
                                "encoder_attention_mask", "attention_mask" -> mask
                                "encoder_hidden_states" -> hidden
                                else -> {
                                    check(name.startsWith("past_key_values.")) { "Неизвестный вход модели $name" }
                                    val present = name.replaceFirst("past_key_values.", "present.")
                                    (previousStep?.get(present)?.orElse(null) ?: first?.get(present)?.orElse(null))
                                        as? OnnxTensor ?: error("В декодере отсутствует кэш $name")
                                }
                            }
                        }
                        return session.run(feeds)
                    }
                    if (index == 0 && nllb) open(decoderGraph).use(::runStep)
                    else runStep(if (index == 0) decoder else nextDecoder)
                }
                val old = previousStep
                previousStep = step
                if (index == 0) first = step else if (old !== first) old?.close()
                val logits = (step.get("logits").orElseThrow() as OnnxTensor).floatBuffer
                val width = logits.remaining() / count
                for (row in 0 until count) {
                    if (completed[row]) continue
                    val token = if (index == 0 && forced != null) forced else bestToken(width) {
                        if (it == vocab.pad || it == forced) Float.NEGATIVE_INFINITY else logits[row * width + it]
                    }
                    previous[row] = token
                    if (token == vocab.eos) {
                        completed[row] = true
                    } else if (index > 0 || forced == null) {
                        result[row] += token
                        if (hasRepetitionLoop(result[row])) {
                            val trimmed = trimRepetitionLoop(result[row])
                            result[row].clear()
                            result[row].addAll(trimmed)
                            completed[row] = true
                        }
                    }
                }
                if (completed.all { it }) return result
            }
        } finally {
            if (previousStep !== first) previousStep?.close()
            first?.close()
        }
        return result.map { trimRepetitionLoop(it) }
    }

    private fun open(name: String): OrtSession = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(2)
        if (nllb) {
            it.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            it.setMemoryPatternOptimization(false)
            it.setCPUArenaAllocator(false)
            it.addConfigEntry("session.disable_prepacking", "1")
        }
        env.createSession(File(graphDir, name).absolutePath, it)
    }

    private fun tensor(ids: IntArray, count: Int, columns: Int): OnnxTensor =
        OnnxTensor.createTensor(
            env, LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() }), longArrayOf(count.toLong(), columns.toLong()),
        )

    override fun close() = opened.asReversed().forEach { it.close() }
}

private fun allocate(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
private fun ByteBuffer.rewindBuffer(): ByteBuffer = apply { rewind() }

private inline fun bestToken(size: Int, scoreAt: (Int) -> Float): Int {
    var best = -1
    var score = Float.NEGATIVE_INFINITY
    for (index in 0 until size) {
        val value = scoreAt(index)
        if (value > score) {
            best = index
            score = value
        }
    }
    check(best >= 0) { "Модель вернула некорректные оценки токенов" }
    return best
}
