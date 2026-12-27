package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.resolveEffectiveTtsVoice
import app.mbrowser.engine.LocalDubbingStreamServer
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.TtsEndpointConfig
import app.mbrowser.engine.sts.SpeechMedia
import app.mbrowser.engine.sts.SpeechProcessor
import app.mbrowser.engine.sts.StsCloud
import app.mbrowser.engine.sts.StsMode
import app.mbrowser.engine.sts.StsOptions
import app.mbrowser.engine.sts.TranscriptCue
import app.mbrowser.engine.sts.TranscriptFormatter
import app.mbrowser.engine.translation.TranslationModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal data class DubbingState(
    val visible: Boolean = false,
    val selected: AudioTranscriptState? = null,
    val file: Uri? = null,
    val running: Boolean = false,
    val message: String = "",
    val error: String = "",
    val done: Boolean = false,
    val progress: Float? = null,
    val saving: Boolean = false,
    val options: StsOptions = StsOptions(),
    val llmId: String = "",
    val transcriptMode: Boolean = false,
    val transcriptText: String = "",
)

internal class DubbingCoordinator(
    private val context: Context,
    private val state: UiStateHolder,
    private val models: TranslationModelStore,
    private val ai: AiRuntimeResolverPort,
    private val gecko: MBrowserGeckoEngine,
    private val scope: CoroutineScope,
    private val streamServer: LocalDubbingStreamServer = LocalDubbingStreamServer(),
    private val readTtsSkillContent: (filePath: String, inlineFallback: String) -> String = { _, fallback -> fallback },
) {
    private val current = MutableStateFlow(DubbingState())
    val ui = current.asStateFlow()
    private var task: Job? = null
    private var saving: Job? = null
    private var page: WebDubbing? = null
    private var result: File? = null
    @Volatile private var generation = 0L
    private var owner: String? = null
    private var tab: String? = null
    private var online = false

    init {
        scope.launch {
            state.flow.collect { snapshot ->
                val changed = owner != null && owner != snapshot.activeProfileId
                val switched = tab != null && tab != snapshot.activeTabId
                val blocked = online && snapshot.translationSettings.offlineOnly
                if (changed || switched || blocked) stop()
            }
        }
    }

    fun prepareInline() {
        val snapshot = state.value
        owner = snapshot.activeProfileId
        val cur = current.value
        if (!cur.running && !cur.done) {
            current.update { it.copy(error = "") }
        }
    }

    fun dismissInline() {
        if (current.value.saving) return
        if (current.value.running) {
            current.update { it.copy(visible = false) }
        } else {
            stop()
        }
    }

    fun open(selected: AudioTranscriptState? = null) {
        if (selected != null && selected.tabId.isNotBlank() && selected.tabId != state.value.activeTabId) return
        owner = state.value.activeProfileId
        current.update {
            if (it.running || it.done) it.copy(visible = true)
            else it.copy(visible = true, selected = selected, file = null, error = "", transcriptText = "")
        }
        if (selected != null) {
            if (current.value.file == null) tab = state.value.activeTabId
            state.update { it.copy(audioTranscriptState = null) }
        }
    }

    fun chooseFile(uri: Uri?) {
        if (current.value.running || current.value.done) return
        tab = null
        current.update { it.copy(selected = null, file = uri, error = "") }
    }

    fun dismiss() {
        if (current.value.saving) return
        if (current.value.running) current.update { it.copy(visible = false) } else stop()
    }

    fun stop() {
        generation++
        saving?.cancel()
        saving = null
        task?.cancel()
        task = null
        page?.stop()
        page = null
        owner = null
        tab = null
        online = false
        result = null
        current.value = DubbingState()
    }

    fun close() {
        stop()
        streamServer.close()
    }

    fun start(options: StsOptions, llmId: String, allowHiddenHost: Boolean = false) {
        val initial = current.value
        if (!initial.visible && !allowHiddenHost) return
        if (initial.running || initial.done) return
        val snapshot = state.value
        if (owner == null) owner = snapshot.activeProfileId
        val id = ++generation
        if (initial.file == null) tab = snapshot.activeTabId
        online = options.mode == StsMode.CLOUD || options.mode == StsMode.HYBRID
        val isTranscript = options.mode == StsMode.TRANSCRIBE_ONLY
        current.update {
            it.copy(
                running = true,
                error = "",
                message = appStr(R.string.dub_preparing_models, "Preparing models…"),
                progress = null,
                options = options,
                llmId = llmId,
                transcriptMode = isTranscript,
                transcriptText = "",
            )
        }
        task = scope.launch {
            runCatching {
                val cloud = if (online) endpoints(snapshot, options, llmId) else null
                val processor = SpeechProcessor(models, options, cloud)
                if (isTranscript) {
                    runTranscription(processor, initial, snapshot.activeTabId, id, snapshot.activeTab.url)
                } else if (initial.file != null) {
                    export(processor, initial.file, id)
                } else {
                    val session = WebDubbing(gecko, snapshot.activeTabId, initial.selected, streamServer, snapshot.activeTab.url)
                    page = session
                    session.play(processor) { text -> updateIfCurrent(id) { it.copy(message = text) } }
                    if (generation == id) stop()
                }
            }.onFailure { failure ->
                if (failure is CancellationException) throw failure
                if (generation == id) {
                    page = null
                    current.update {
                        it.copy(visible = true, running = false, error = describe(failure), message = "", progress = null)
                    }
                }
            }
        }
    }

    private suspend fun runTranscription(
        processor: SpeechProcessor,
        initial: DubbingState,
        activeTabId: String,
        id: Long,
        pageUrl: String = "",
    ) {
        val dir = File(File(context.cacheDir, "dubbing"), UUID.randomUUID().toString())
        try {
            withContext(Dispatchers.IO) {
                check(dir.mkdirs()) { appStr(R.string.dub_temp_dir_failed, "Could not create temporary folder") }
            }
            val transcriptTitle = initial.file?.lastPathSegment?.substringAfterLast('/')
                ?: initial.selected?.title ?: appStr(R.string.dub_web_stream, "Web stream")
            val resultSummary = if (initial.file != null) {
                val transcriptRes = processor.exportTranscript(
                    source = SpeechMedia.Document(context, initial.file),
                    title = transcriptTitle,
                    subtitlesSrt = File(dir, SRT),
                    markdownFile = File(dir, MARKDOWN),
                ) { progress ->
                    val ratio = progress.totalMs.takeIf { it > 0 }?.let { (progress.positionMs.toFloat() / it).coerceIn(0f, 1f) }
                    updateIfCurrent(id) {
                        it.copy(
                            message = appStr(R.string.dub_transcribed_lines, "Transcribed lines — %1\$d", progress.phrases),
                            progress = ratio,
                        )
                    }
                }
                transcriptRes.cues.joinToString("\n") { it.text }
            } else {
                val session = WebDubbing(gecko, activeTabId, initial.selected, streamServer, pageUrl)
                page = session
                val cues = mutableListOf<TranscriptCue>()
                val webRes = session.transcribe(
                    processor = processor,
                    onCue = { cue ->
                        cues.add(cue)
                        val live = cues.takeLast(MAX_LIVE_LINES).joinToString("\n") { it.text }
                        updateIfCurrent(id) { it.copy(transcriptText = live) }
                    },
                    status = { text -> updateIfCurrent(id) { it.copy(message = text) } },
                )
                withContext(Dispatchers.IO) {
                    File(dir, SRT).writeText(TranscriptFormatter.toSrt(webRes.cues))
                    File(dir, MARKDOWN).writeText(TranscriptFormatter.toMarkdown(transcriptTitle, webRes.cues, webRes.detectedLanguage))
                }
                webRes.cues.joinToString("\n") { it.text }
            }
            currentCoroutineContext().ensureActive()
            result = dir
            current.update {
                it.copy(
                    visible = true,
                    message = appStr(R.string.dub_transcription_ready, "Transcription ready"),
                    running = false,
                    done = true,
                    transcriptMode = true,
                    transcriptText = resultSummary,
                )
            }
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { removeResult(dir) }
        }
    }

    private fun endpoints(snapshot: MBrowserUiState, options: StsOptions, llmId: String): StsCloud {
        if (snapshot.translationSettings.offlineOnly) {
            throw DubbingUserError(appStr(R.string.dub_offline_only_enabled, "Offline-only mode is enabled"))
        }
        val llm = snapshot.aiModels.firstOrNull { it.enabled && it.id == llmId }
            ?.let { ai.resolveModelRuntime(it, snapshot) }
            ?: throw DubbingUserError(appStr(R.string.dub_add_translation_model, "Add a translation model in AI Models"))
        val tts = ai.resolveFeatureModels(AiRoutingFeature.TTS, snapshot).first
            ?: throw DubbingUserError(appStr(R.string.dub_add_tts_model, "Add a TTS model in AI Models"))
        val voice = resolveEffectiveTtsVoice(tts.model, snapshot.ttsVoices, options.voice)
        val skillPath = tts.model.ttsConfig.skillFilePath
        val skillText = if (skillPath.isNotBlank()) {
            readTtsSkillContent(skillPath, tts.model.ttsConfig.skillContent)
        } else {
            tts.model.ttsConfig.skillContent
        }
        return StsCloud(endpoint(llm), endpoint(tts).copy(voiceId = voice.effectiveVoiceId), skillText)
    }

    private fun endpoint(runtime: ResolvedAiModelRuntime): TtsEndpointConfig {
        val (proxy, credentials) = ai.resolveJavaProxyForRuntime(runtime)
        if (runtime.effectiveSecretKey.isBlank()) {
            throw DubbingUserError(appStr(R.string.dub_check_api_key, "Check your API key in AI Models"))
        }
        return TtsEndpointConfig(
            runtime.provider.name, runtime.effectiveBaseUrl, runtime.effectiveSecretKey, runtime.model.modelId,
            apiFormat = runtime.model.ttsConfig.apiFormat, audioFormat = runtime.model.ttsConfig.audioFormat,
            proxy = proxy, proxyCredentials = credentials, proxyLabel = runtime.effectiveProxyProfileId,
        )
    }

    private suspend fun export(processor: SpeechProcessor, uri: Uri, id: Long) {
        val dir = File(File(context.cacheDir, "dubbing"), UUID.randomUUID().toString())
        try {
            withContext(Dispatchers.IO) {
                check(dir.mkdirs()) { appStr(R.string.dub_temp_dir_failed, "Could not create temporary folder") }
                processor.export(SpeechMedia.Document(context, uri), File(dir, MOVIE), File(dir, SRT)) { progress ->
                    val ratio = progress.totalMs.takeIf { it > 0 }?.let { (progress.positionMs.toFloat() / it).coerceIn(0f, 1f) }
                    updateIfCurrent(id) {
                        it.copy(
                            message = appStr(R.string.dub_translated_lines, "Translated lines — %1\$d", progress.phrases),
                            progress = ratio,
                        )
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            result = dir
            current.update {
                it.copy(
                    visible = true,
                    message = appStr(R.string.dub_translation_ready, "Translation ready"),
                    running = false,
                    done = true,
                )
            }
            // Keep the files for both SAF exports. Closing the sheet or the ViewModel cancels this job.
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { removeResult(dir) }
        }
    }

    fun save(uri: Uri, target: ExportKind) {
        val dir = result ?: return
        if (current.value.saving) return
        val fileName = when (target) {
            ExportKind.MOVIE -> MOVIE
            ExportKind.SRT -> SRT
            ExportKind.MARKDOWN -> MARKDOWN
        }
        val source = File(dir, fileName)
        val id = generation
        current.update { it.copy(saving = true, error = "") }
        saving = scope.launch {
            val saved = runCatching {
                withContext(Dispatchers.IO) {
                    val stream = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    stream.use { output ->
                        source.inputStream().use { input ->
                            val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                            }
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            updateIfCurrent(id) {
                if (saved.isSuccess) {
                    it.copy(saving = false, message = appStr(R.string.dub_file_saved, "File saved"))
                } else {
                    it.copy(
                        saving = false,
                        error = appStr(R.string.dub_save_choose_another, "Could not save. Choose another folder"),
                    )
                }
            }
        }
    }

    private fun updateIfCurrent(id: Long, change: (DubbingState) -> DubbingState) {
        current.update { if (generation == id) change(it) else it }
    }

    private fun removeResult(dir: File) {
        if (dir.exists()) dir.deleteRecursively()
    }

    private fun describe(failure: Throwable): String = when (failure) {
        is DubbingUserError -> failure.message.orEmpty()
        is IllegalStateException -> appStr(
            R.string.dub_track_process_failed,
            "Could not process audio track. Check media format and model settings",
        )
        is java.io.IOException -> appStr(
            R.string.dub_io_read_failed,
            "Could not read data. Check source, network, and proxy settings",
        )
        is org.json.JSONException -> appStr(
            R.string.dub_invalid_model_response,
            "Invalid model response format. Verify audio & JSON support",
        )
        else -> appStr(R.string.dub_generic_failed, "Check the file format, free storage, and installed models")
    }

    private class DubbingUserError(message: String) : IllegalStateException(message)

    internal enum class ExportKind { MOVIE, SRT, MARKDOWN }

    private companion object {
        const val MOVIE = "dub.mp4"
        const val SRT = "dub.srt"
        const val MARKDOWN = "transcript.md"
        const val MAX_LIVE_LINES = 6
    }
}
