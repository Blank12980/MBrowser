package app.mbrowser.engine.sts

import androidx.annotation.StringRes
import app.mbrowser.engine.book.TtsEndpointConfig
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.ModelTranslator
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.Closeable
import java.io.File

enum class StsMode(
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    CLOUD(R.string.ml_sts_mode_cloud, "Cloud"),
    HYBRID(R.string.ml_sts_mode_hybrid, "Hybrid"),
    OFFLINE(R.string.ml_sts_mode_offline, "Offline"),
    TRANSCRIBE_ONLY(R.string.ml_sts_mode_transcribe, "Transcription");

    val label: String
        get() = mlStr(labelRes, fallbackLabel)
}

data class StsOptions(
    val mode: StsMode = StsMode.OFFLINE,
    val source: String = "en",
    val target: String = "ru",
    val voice: String = "dmitri",
    val reduceCenter: Boolean = false,
    val keepOriginal: Boolean = false,
)

data class StsCloud(val translation: TtsEndpointConfig, val speech: TtsEndpointConfig, val skill: String)

internal data class Line(val subtitle: String, val speech: String)

internal interface DubbingEngine {
    suspend fun translate(phrases: List<Phrase>): List<Line?>
    suspend fun speak(line: Line): FloatArray
}

internal class StsPipeline(
    private val engine: DubbingEngine,
    private val detector: ((FloatArray) -> Boolean)? = null,
    private val onDetectorSeekBack: (() -> Unit)? = null,
) {
    private val synthesis = Semaphore(4)
    private val translation = Semaphore(3)
    private var carry = emptyList<Dub>()

    suspend fun run(windows: Flow<AudioWindow>, output: suspend (AudioWindow, List<Dub>) -> Unit) = coroutineScope {
        // One window is playing/writing, one can be translating and one decoding. No unbounded media queues.
        var previousEndMs = 0L
        windows.map { window ->
            if (window.startMs < previousEndMs) onDetectorSeekBack?.invoke()
            previousEndMs = window.startMs + window.durationMs
            val phrases = detectSpeech(window.mono(), detector)
            async {
                val spoken = phrases.chunked(MAX_BATCH).map { batch -> async { render(batch) } }.flatMap { it.await() }
                window to spoken
            }
        }.buffer(0).collect { pending ->
            val (window, spoken) = pending.await()
            val length = (window.durationMs * PER_MS).toInt()
            val clips = position(spoken, length)
            output(window, clips)
        }
    }

    private suspend fun render(batch: List<Phrase>) = coroutineScope {
        val lines = translation.withPermit { engine.translate(batch) }
        check(lines.size == batch.size) {
            mlStr(R.string.ml_sts_incomplete_lines, "Incomplete line translation")
        }
        lines.mapIndexedNotNull { index, line ->
            line?.let { entry ->
                async {
                    val pcm = synthesis.withPermit { engine.speak(entry) }
                    pcm.takeIf { it.isNotEmpty() }?.let { audio -> Spoken(batch[index], entry.subtitle, audio) }
                }
            }
        }.mapNotNull { it.await() }
    }

    // Finish overlong final utterances on a silent bed when exporting the file.
    fun remaining(): List<Dub> = carry

    private data class Spoken(val phrase: Phrase, val text: String, val pcm: FloatArray)

    private fun position(spoken: List<Spoken>, length: Int): List<Dub> {
        val clips = carry.toMutableList()
        spoken.forEachIndexed { index, part ->
            val next = spoken.getOrNull(index + 1)?.phrase?.offset ?: length
            val earliest = clips.lastOrNull()?.end ?: 0
            SpeechTiming.fitOrNull(part.pcm, part.phrase, next, earliest, part.text)?.let { clips += it }
        }
        carry = clips.filter { it.end > length }.map {
            it.copy(offset = it.offset - length, text = if (it.offset >= length) it.text else "")
        }
        check((carry.lastOrNull()?.end ?: 0) < MAX_DELAY) {
            mlStr(R.string.ml_sts_dub_too_long, "Dubbing is too long. Choose a faster voice")
        }
        return clips.filter { it.offset < length }
    }

    private companion object {
        const val MAX_BATCH = 3
        const val MAX_DELAY = RATE * 10
    }
}

internal class SpeechModels(
    private val store: TranslationModelStore,
    private val options: StsOptions,
    cloud: StsCloud?,
) : Closeable, DubbingEngine {
    private val sessions = mutableListOf<SpeechSession>()
    private val modelLeases = mutableListOf<() -> Unit>()
    private val network = cloud?.let { CloudSpeech(it, options) }
    private val localAsr = Mutex()
    private val localTranslation = Mutex()
    private val localSpeech = Mutex()
    private var recognizer: SenseVoice? = null
    private var piper: Piper? = null
    private var translator: ModelTranslator? = null

    private fun session(file: File) = SpeechSession(file).also { sessions += it }

    private fun model(id: String): File {
        val (dir, release) = store.leaseInstalledPath(id) ?: error(missingModelMessage(id))
        modelLeases += release
        return dir
    }

    private fun missingModelMessage(id: String): String {
        val label = store.packages.firstOrNull { it.id == id }?.displayTitle ?: id
        return mlStr(R.string.ml_sts_install_pack, "Install \"%1\$s\" in the translation model catalog", label)
    }

    fun prepare(): StsPipeline {
        app.mbrowser.engine.translation.OfflineMlRuntimePool.tryEvictIdle()
        require(options.mode == StsMode.CLOUD || options.source in SOURCES)
        val needsTarget = options.mode != StsMode.TRANSCRIBE_ONLY
        if (needsTarget) require(options.target in TARGETS)
        val offlineCapable = options.mode == StsMode.OFFLINE || options.mode == StsMode.TRANSCRIBE_ONLY
        require((network == null) == offlineCapable)
        if (options.mode == StsMode.OFFLINE) {
            check(options.source != "auto") {
                mlStr(R.string.ml_sts_source_needed, "Specify source language for offline translation")
            }
            require(options.target == "ru" && options.voice in setOf("dmitri", "irina"))
            val id = "marian-${options.source}-ru"
            model(id)
            val voice = File(model("sts-${options.voice}"), "ru_RU-${options.voice}-medium.onnx")
            translator = store.installedTranslator(TranslationEngineKind.MARIAN, id, options.target)
            piper = Piper(session(voice), voice)
        }
        if (options.mode != StsMode.CLOUD) {
            val directory = model("sts-sensevoice")
            recognizer = SenseVoice(session(File(directory, "model.int8.onnx")), directory)
        }
        val vad = store.leaseInstalledPath("sts-silero")?.let { (dir, release) ->
            modelLeases += release
            Silero(session(File(dir, "silero_vad_v5.onnx")))
        }
        return StsPipeline(this, vad?.let { it::active }, vad?.let { it::reset })
    }

    fun prepareTranscriber(): LocalTranscriber {
        app.mbrowser.engine.translation.OfflineMlRuntimePool.tryEvictIdle()
        require(options.source in SOURCES)
        val directory = model("sts-sensevoice")
        val asr = SenseVoice(session(File(directory, "model.int8.onnx")), directory)
        recognizer = asr
        val vad = store.leaseInstalledPath("sts-silero")?.let { (dir, release) ->
            modelLeases += release
            Silero(session(File(dir, "silero_vad_v5.onnx")))
        }
        return LocalTranscriber(asr, vad?.let { it::active }, vad?.let { it::reset })
    }

    internal class LocalTranscriber(
        private val asr: SenseVoice,
        private val detector: ((FloatArray) -> Boolean)?,
        private val onDetectorSeekBack: (() -> Unit)? = null,
    ) {
        private var previousEndMs = 0L

        fun transcribeWindow(window: AudioWindow, sourceLang: String): List<TranscriptCue> {
            if (window.startMs < previousEndMs) onDetectorSeekBack?.invoke()
            previousEndMs = window.startMs + window.durationMs
            val phrases = detectSpeech(window.mono(), detector)
            return phrases.mapNotNull { phrase ->
                val (text, detectedLang) = asr.recognizeWithLanguage(phrase.pcm, sourceLang)
                val clean = text.trim()
                if (clean.isEmpty()) {
                    null
                } else {
                    TranscriptCue(
                        startMs = window.startMs + phrase.offset / PER_MS,
                        endMs = window.startMs + phrase.end / PER_MS,
                        text = clean,
                        language = detectedLang,
                    )
                }
            }
        }
    }

    override suspend fun translate(phrases: List<Phrase>): List<Line?> {
        currentCoroutineContext().ensureActive()
        val asr = recognizer ?: return checkNotNull(network).translate(phrases, null)
        val texts = localAsr.withLock { phrases.map { asr.recognize(it.pcm, options.source) } }
        val indices = texts.indices.filter { texts[it].isNotBlank() }
        val lines = MutableList<Line?>(texts.size) { null }
        if (indices.isEmpty()) return lines
        val translated = if (network != null) {
            network.translate(indices.map(phrases::get), indices.map(texts::get))
        } else {
            val blocks = indices.map { TranslationBlock(it.toString(), texts[it], options.source) }
            localTranslation.withLock {
                checkNotNull(translator).translate(blocks, options.target, options.source).map { Line(it, it) }
            }
        }
        indices.forEachIndexed { i, key -> lines[key] = translated[i] }
        return lines
    }

    override suspend fun speak(line: Line): FloatArray {
        currentCoroutineContext().ensureActive()
        return network?.speak(line) ?: localSpeech.withLock { checkNotNull(piper).synthesize(line.subtitle) }
    }

    override fun close() {
        try {
            runCatching { translator?.close() }
            sessions.asReversed().forEach { s -> runCatching { s.close() } }
            sessions.clear()
        } finally {
            modelLeases.asReversed().forEach { release -> runCatching { release() } }
            modelLeases.clear()
        }
    }

    private companion object {
        val SOURCES = setOf("auto", "en", "ja", "ko", "zh", "yue")
        val TARGETS = setOf("en", "ja", "ko", "zh", "ru", "fr", "de", "es")
    }
}
