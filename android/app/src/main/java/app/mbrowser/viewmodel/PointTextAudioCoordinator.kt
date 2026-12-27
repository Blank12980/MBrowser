package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.MimeTypeMap
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatQuote
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PointTextTranslationState
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.resolveEffectiveTtsVoice
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.TtsEndpointConfig
import app.mbrowser.engine.book.TtsSynthesisClient
import app.mbrowser.engine.book.TtsSynthesisException
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.TextTranslationBatchResponseDto
import app.mbrowser.rust.transcribeAudio
import app.mbrowser.rust.translateChunks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private const val POINT_TEXT_DOM_TIMEOUT_MS = 4_500L

class PointTextAudioCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val repo: MBrowserRepository,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val aiResolver: AiRuntimeResolverPort,
    private val pageTranslationCache: PageTranslationCache,
    private val geckoEngine: MBrowserGeckoEngine,
    private val translateSnippetQuick: suspend (String, Boolean, String) -> Result<QuickSnippetTranslation>,
    private val upsertDownload: (DownloadTaskEntry) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val offlineTranscribeBytes: (suspend (ByteArray) -> Result<String>)? = null,
    private val isOfflineTranscribeReady: () -> Boolean = { false },
    private val requestTabCommand: suspend (String, String, Long, JSONObject.() -> Unit) -> JSONObject? = geckoEngine::requestTabCommand,
    private val legacyTranslateChunks: (String) -> TextTranslationBatchResponseDto = RustBridge::translateChunks,
) {
    private val pointTextRequestGen = AtomicLong(0L)
    private var pointTextJob: Job? = null
    private var pointTextApplyJob: Job? = null

    private fun bumpPointTextGeneration(cancelApply: Boolean = false): Long {
        pointTextJob?.cancel()
        pointTextJob = null
        if (cancelApply) {
            pointTextApplyJob?.cancel()
            pointTextApplyJob = null
        }
        return pointTextRequestGen.incrementAndGet()
    }

    private fun tokenFor(generation: Long, profileId: String, pt: PointTextTranslationState) = PointTextRequestToken(
        generation = generation,
        profileId = profileId,
        inPageId = pt.inPageId,
        originalText = pt.originalText,
        targetLanguage = pt.targetLanguage,
    )

    private fun matchesPointText(cur: MBrowserUiState, token: PointTextRequestToken): Boolean {
        if (pointTextRequestGen.get() != token.generation || cur.activeProfileId != token.profileId) return false
        val pt = cur.pointTextState ?: return false
        return pt.inPageId == token.inPageId && pt.originalText == token.originalText && pt.targetLanguage == token.targetLanguage
    }

    private fun pointTextPageKey(tab: BrowserTabState, lang: String): PageTranslationCache.PageKey {
        val host = runCatching { Uri.parse(tab.url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("point-text")
        return pageTranslationCache.pageKey(
            profileId = tab.profileId,
            host = host.ifBlank { "point-text" },
            sourceUrl = "point-text://${tab.url.substringBefore('#')}",
            language = lang,
            privateTabId = tab.id.takeIf { tab.incognito },
        )
    }

    fun openPointTextTranslation(selectedText: String) {
        val gen = bumpPointTextGeneration(cancelApply = true)
        val st = state.value
        val tab = st.activeTab
        val lang = tab.targetLanguage.trim().lowercase(Locale.ROOT).ifBlank { "ru" }
        val inPageId = "pt-${UUID.randomUUID().toString().take(SHORT_ID_LEN)}"
        val initialPt = PointTextTranslationState(
            originalText = selectedText,
            translatedText = null,
            showingTranslated = false,
            cached = false,
            targetLanguage = lang,
            loading = false,
            errorMessage = null,
            inPageId = inPageId,
            appliedInPage = false,
        )
        state.update {
            it.copy(
                activeTextSelection = null,
                pointTextState = initialPt,
            )
        }
        if (st.translationSettings.engine(false) != TranslationEngineKind.LEGACY) return
        val token = tokenFor(gen, st.activeProfileId, initialPt)
        pointTextJob = scope.launch(ioDispatcher) {
            val cached = pageTranslationCache.lookupText(pointTextPageKey(tab, lang), listOf(TextBlockInputDto("sel-0", selectedText)))
                .cached.firstOrNull()?.translatedText
            if (!cached.isNullOrBlank()) {
                state.update { cur ->
                    if (!matchesPointText(cur, token)) return@update cur
                    val pt = cur.pointTextState ?: return@update cur
                    cur.copy(pointTextState = pt.copy(translatedText = cached, showingTranslated = true, cached = true))
                }
            }
        }
    }

    fun setPointTextTargetLanguage(lang: String) {
        val st = state.value.pointTextState ?: return
        val cleanLang = lang.trim().lowercase(Locale.ROOT).ifBlank { "ru" }
        if (st.targetLanguage == cleanLang) return
        bumpPointTextGeneration(cancelApply = true)
        state.update { cur ->
            val pt = cur.pointTextState ?: return@update cur
            cur.copy(
                pointTextState = pt.copy(
                    targetLanguage = cleanLang,
                    translatedText = null,
                    cached = false,
                    errorMessage = null,
                    showingTranslated = false,
                    loading = false,
                    appliedInPage = false,
                ),
            )
        }
        translatePointText(forceRegenerate = false)
    }

    fun translatePointText(forceRegenerate: Boolean = false) {
        val snapshot = state.value
        val st = snapshot.pointTextState ?: return
        val tab = snapshot.activeTab
        val lang = st.targetLanguage.trim().lowercase(Locale.ROOT).ifBlank { tab.targetLanguage.ifBlank { "ru" } }
        when {
            !forceRegenerate && st.translatedText != null ->
                state.update { cur ->
                    val pt = cur.pointTextState ?: return@update cur
                    cur.copy(pointTextState = pt.copy(showingTranslated = true, errorMessage = null))
                }
            snapshot.translationSettings.engine(false) != TranslationEngineKind.LEGACY ->
                translateQuickPointSnippet(st.copy(targetLanguage = lang), snapshot.activeProfileId, lang, forceRegenerate)
            else -> translateLegacyPointSnippet(st.copy(targetLanguage = lang), tab, snapshot, lang, forceRegenerate)
        }
    }

    private fun translateQuickPointSnippet(
        st: PointTextTranslationState,
        activeProfileId: String,
        lang: String,
        forceRegenerate: Boolean,
    ) {
        val gen = bumpPointTextGeneration()
        val token = tokenFor(gen, activeProfileId, st)
        state.update { cur ->
            val pt = cur.pointTextState ?: return@update cur
            if (!matchesPointText(cur, token)) return@update cur
            cur.copy(pointTextState = pt.copy(loading = true, errorMessage = null))
        }
        pointTextJob = scope.launch {
            val result = translateSnippetQuick(st.originalText, !forceRegenerate, lang)
            result.onSuccess { res ->
                updatePointTextIfMatched(token) {
                    copy(translatedText = res.text, showingTranslated = true, cached = res.fromCache, loading = false, errorMessage = null)
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                updatePointTextIfMatched(token) {
                    copy(
                        loading = false,
                        errorMessage = error.message ?: appStr(R.string.point_snippet_translate_failed, "Could not translate fragment"),
                    )
                }
            }
        }
    }

    private fun translateLegacyPointSnippet(
        st: PointTextTranslationState,
        tab: BrowserTabState,
        snapshot: MBrowserUiState,
        lang: String,
        forceRegenerate: Boolean,
    ) {
        val (llm, fallback) = aiResolver.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION, snapshot)
        val (decision, _) = aiResolver.resolveFeatureModels(AiRoutingFeature.DECISION_GATE, snapshot)
        if (llm == null) {
            val errMsg = appStr(R.string.point_add_llm_model, "Add an LLM model in AI Models")
            state.update { cur ->
                cur.copy(
                    pointTextState = cur.pointTextState?.copy(loading = false, errorMessage = errMsg),
                    statusBanner = errMsg,
                )
            }
            return
        }
        val gen = bumpPointTextGeneration()
        val token = tokenFor(gen, snapshot.activeProfileId, st)
        val cfg = snapshot.concurrencySettings
        state.update { cur ->
            val pt = cur.pointTextState ?: return@update cur
            if (!matchesPointText(cur, token)) return@update cur
            cur.copy(pointTextState = pt.copy(loading = true, errorMessage = null))
        }
        pointTextJob = scope.launch(ioDispatcher) {
            executeLegacyPointRequest(st, tab, cfg, lang, forceRegenerate, llm, fallback, decision, token)
        }
    }

    private suspend fun executeLegacyPointRequest(
        st: PointTextTranslationState,
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        lang: String,
        forceRegenerate: Boolean,
        llm: ResolvedAiModelRuntime,
        fallback: ResolvedAiModelRuntime?,
        decision: ResolvedAiModelRuntime?,
        token: PointTextRequestToken,
    ) {
        val pageKey = pointTextPageKey(tab, lang)
        val plan = pageTranslationCache.lookupText(pageKey, listOf(TextBlockInputDto("sel-0", st.originalText)))
        if (!forceRegenerate && plan.cached.isNotEmpty()) {
            val cachedText = plan.cached.first().translatedText
            updatePointTextIfMatched(token) {
                copy(translatedText = cachedText, showingTranslated = true, cached = true, loading = false, errorMessage = null)
            }
            return
        }
        val payload = buildLegacyPointPayload(st.originalText, lang, cfg, llm, fallback, decision)
        val resp = legacyTranslateChunks(payload)
        applyLegacyPointResponse(tab, pageKey, plan, resp, token)
    }

    private fun applyLegacyPointResponse(
        tab: BrowserTabState,
        pageKey: PageTranslationCache.PageKey,
        plan: PageTranslationCache.TextPlan,
        resp: TextTranslationBatchResponseDto,
        token: PointTextRequestToken,
    ) {
        if (state.value.activeProfileId != tab.profileId) return
        val translated = resp.blocks.firstOrNull()?.translatedText?.takeIf { it.isNotBlank() }
        if (translated != null) pageTranslationCache.storeText(pageKey, plan, resp.blocks)
        val err = resp.error ?: resp.logs.firstOrNull { !it.errorMessage.isNullOrBlank() }?.errorMessage
        state.update { cur ->
            val withLogs = AiModelsCoordinator.appendLogsToState(cur, resp.logs, tab.incognito)
            val curPt = withLogs.pointTextState
            if (curPt == null || !matchesPointText(withLogs, token)) return@update withLogs
            withLogs.copy(
                pointTextState = curPt.copy(
                    translatedText = translated ?: curPt.translatedText,
                    showingTranslated = translated != null,
                    cached = false,
                    loading = false,
                    errorMessage = if (translated == null) {
                        err ?: appStr(R.string.point_snippet_translate_error, "Fragment translation error")
                    } else {
                        null
                    },
                ),
            )
        }
        if (!tab.incognito && resp.logs.isNotEmpty() && state.value.activeProfileId == tab.profileId) {
            persistence.persistActiveProfile()
        }
    }

    private fun updatePointTextIfMatched(
        token: PointTextRequestToken,
        transform: PointTextTranslationState.() -> PointTextTranslationState,
    ) {
        state.update { cur ->
            if (!matchesPointText(cur, token)) return@update cur
            val curPt = cur.pointTextState ?: return@update cur
            cur.copy(pointTextState = curPt.transform())
        }
    }

    fun applyOrRestorePointTextInPage() {
        val snapshot = state.value
        val st = snapshot.pointTextState ?: return
        if (st.loading || pointTextApplyJob?.isActive == true) return
        val tabId = snapshot.activeTabId
        val profileId = snapshot.activeProfileId
        val id = st.inPageId ?: return
        val translated = st.translatedText ?: return
        val apply = !st.appliedInPage
        pointTextApplyJob = scope.launch {
            val resp = requestTabCommand(
                if (apply) "replaceSelectedText" else "restoreSelectedText",
                tabId,
                POINT_TEXT_DOM_TIMEOUT_MS,
            ) {
                put("id", id)
                if (apply) put("translatedText", translated)
            }
            val ok = resp?.optBoolean("ok") == true
            val msg = resolvePointApplyMessage(apply, ok)
            state.update { cur ->
                val pt = cur.pointTextState ?: return@update cur
                if (cur.activeProfileId != profileId || cur.activeTabId != tabId || pt.inPageId != id) return@update cur
                cur.copy(
                    pointTextState = if (ok) pt.copy(appliedInPage = apply, errorMessage = null) else pt.copy(errorMessage = msg),
                    statusBanner = msg,
                )
            }
        }
    }

    fun togglePointTextOriginal() {
        val st = state.value.pointTextState ?: return
        state.update { it.copy(pointTextState = st.copy(showingTranslated = !st.showingTranslated)) }
    }

    fun dismissPointText() {
        bumpPointTextGeneration(cancelApply = true)
        state.update { it.copy(pointTextState = null) }
    }

    fun transcribeActiveAudio() {
        val stNow = state.value
        val tab = stNow.activeTab
        val audioState = stNow.audioTranscriptState ?: return
        val offlineOnly = stNow.translationSettings.offlineOnly
        val (asr, fallbackAsr) = if (offlineOnly) null to null else aiResolver.resolveFeatureModels(AiRoutingFeature.ASR, stNow)
        val offlineReady = offlineTranscribeBytes != null && isOfflineTranscribeReady()
        if (asr == null && !offlineReady) {
            state.setStatus(
                if (stNow.translationSettings.offlineOnly) {
                    appStr(R.string.point_install_sensevoice, "Install SenseVoice model for offline transcription")
                } else {
                    appStr(R.string.point_add_asr_or_sensevoice, "Add an ASR model in AI Models or install SenseVoice")
                },
            )
            return
        }
        state.update { it.copy(audioTranscriptState = audioState.copy(loading = true)) }
        scope.launch(ioDispatcher) {
            runAudioTranscriptionWithCleanup(tab, audioState, asr, fallbackAsr)
        }
    }

    private suspend fun runAudioTranscriptionWithCleanup(
        tab: BrowserTabState,
        audioState: AudioTranscriptState,
        asr: ResolvedAiModelRuntime?,
        fallbackAsr: ResolvedAiModelRuntime?,
    ) {
        try {
            val error = catchTranscriptionError {
                executeAudioTranscription(tab, audioState, asr, fallbackAsr)
            }
            if (error != null) publishTranscriptResult(tab, audioState, error)
        } finally {
            state.update { st ->
                val cur = st.audioTranscriptState
                val sameAudio = st.activeProfileId == tab.profileId && cur?.audioUrl == audioState.audioUrl
                if (sameAudio && cur?.loading == true) {
                    st.copy(audioTranscriptState = cur.copy(loading = false))
                } else {
                    st
                }
            }
        }
    }

    private suspend fun catchTranscriptionError(block: suspend () -> Unit): String? = try {
        block()
        null
    } catch (ce: CancellationException) {
        throw ce
    } catch (err: IOException) {
        err.message ?: appStr(R.string.point_transcript_failed, "Could not obtain transcript")
    } catch (err: IllegalStateException) {
        err.message ?: appStr(R.string.point_transcript_failed, "Could not obtain transcript")
    } catch (err: IllegalArgumentException) {
        err.message ?: appStr(R.string.point_transcript_failed, "Could not obtain transcript")
    } catch (err: SecurityException) {
        err.message ?: appStr(R.string.point_transcript_failed, "Could not obtain transcript")
    } catch (err: org.json.JSONException) {
        err.message ?: appStr(R.string.point_transcript_failed, "Could not obtain transcript")
    }

    private suspend fun executeAudioTranscription(
        tab: BrowserTabState,
        audioState: app.mbrowser.data.AudioTranscriptState,
        asr: ResolvedAiModelRuntime?,
        fallbackAsr: ResolvedAiModelRuntime?,
    ) {
        val (bytes, inferredMime) = fetchAudioBytes(audioState.audioUrl, tab)
        if (bytes.isEmpty()) {
            val urlPreview = audioState.audioUrl.take(MAX_ERR_URL_CHARS)
            publishTranscriptResult(
                tab,
                audioState,
                appStr(
                    R.string.point_audio_download_failed,
                    "Could not download audio via proxy/session (%1\$s)",
                    urlPreview,
                ),
            )
            return
        }
        if (asr == null && offlineTranscribeBytes != null) {
            val localText = offlineTranscribeBytes.invoke(bytes).getOrElse {
                it.message ?: appStr(R.string.point_audio_transcribe_local_failed, "Could not transcribe audio locally")
            }
            publishTranscriptResult(
                tab,
                audioState,
                localText.ifBlank { appStr(R.string.point_no_speech_detected, "No speech detected") },
            )
            return
        }
        val activeAsr = checkNotNull(asr)
        val filename = "audio.${inferAudioExt(audioState.audioUrl, inferredMime)}"
        val resp = RustBridge.transcribeAudio(
            audioBytes = bytes,
            filename = filename,
            modelJson = AiModelsCoordinator.resolvedToDtoJson(activeAsr),
            fallbackJson = fallbackAsr?.let(AiModelsCoordinator::resolvedToDtoJson) ?: "null",
            maxRetries = state.value.concurrencySettings.maxRetries,
        )
        val errDetail = resp.logs.firstOrNull { !it.errorMessage.isNullOrBlank() }?.errorMessage
        state.update { st ->
            if (st.activeProfileId != tab.profileId) return@update st
            val withLogs = AiModelsCoordinator.appendLogsToState(st, resp.logs, tab.incognito)
            val curAudio = withLogs.audioTranscriptState
            if (curAudio == null || curAudio.audioUrl != audioState.audioUrl || curAudio.tabId != audioState.tabId) {
                withLogs
            } else {
                withLogs.copy(
                    audioTranscriptState = curAudio.copy(
                        loading = false,
                        transcript = resp.transcript.ifBlank {
                            errDetail ?: appStr(R.string.point_transcript_failed, "Could not obtain transcript")
                        },
                    ),
                )
            }
        }
        if (!tab.incognito && resp.logs.isNotEmpty() && state.value.activeProfileId == tab.profileId) {
            persistence.persistActiveProfile()
        }
    }

    private fun publishTranscriptResult(
        tab: BrowserTabState,
        audioState: app.mbrowser.data.AudioTranscriptState,
        transcript: String,
    ) {
        state.update { st ->
            if (st.activeProfileId != tab.profileId) return@update st
            val curAudio = st.audioTranscriptState ?: return@update st
            if (curAudio.audioUrl != audioState.audioUrl || curAudio.tabId != audioState.tabId) return@update st
            st.copy(audioTranscriptState = curAudio.copy(loading = false, transcript = transcript))
        }
    }

    private suspend fun fetchAudioBytes(url: String, tab: BrowserTabState): Pair<ByteArray, String> =
        PointTextAudioMediaHelper.fetchAudioBytes(url, tab, proxyPort, geckoEngine)

    private fun inferAudioExt(url: String, inferredMime: String): String =
        PointTextAudioMediaHelper.inferAudioExt(url, inferredMime)

    fun synthesizeTranscriptSpeech() = PointTextAudioMediaHelper.synthesizeTranscriptSpeech(
        scope, ioDispatcher, state, aiResolver, persistence,
    )

    fun dismissAudioTranscript() {
        state.update { it.copy(audioTranscriptState = null) }
    }

    fun attachQuoteToAgent(quoteText: String) {
        val tab = state.value.activeTab
        val clean = RustBridge.cleanUrl(tab.url, tab.incognito).cleanUrl
        state.update {
            it.copy(
                pendingQuoteFromIncognito = it.activeTab.incognito,
                pendingQuote = AgentChatQuote(quoteText, tab.title, clean),
                activeTextSelection = null,
                showAgentSheet = true,
            )
        }
    }

    fun sendDownloadFileToAgent(item: DownloadTaskEntry) {
        val ext = item.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val image = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.startsWith("image/") == true
        val att = AgentAttachment(item.filename, item.localPath, item.totalBytes, isImage = image)
        state.update { st ->
            val next = (st.agentPendingAttachments.filterNot { it.localPath == att.localPath } + att).takeLast(MAX_PENDING_ATTACHMENTS)
            st.copy(agentPendingAttachments = next, activeScreen = MBrowserScreen.BROWSER, showAgentSheet = true)
        }
    }

    fun openAgentWithSnippet(prompt: String) {
        state.update {
            it.copy(localDocument = null, localMedia = null, agentDraftSeed = prompt, showAgentSheet = true)
        }
    }

    fun decodeImageDataUrlOrBase64(dataUrl: String): Pair<ByteArray, String>? =
        PublicMediaStore.decodeImageDataUrlOrBase64(dataUrl)

    fun saveDataUrlImageToDownloadsAndGallery(label: String, dataUrl: String) =
        PointTextAudioMediaHelper.saveDataUrlImage(
            scope, ioDispatcher, appContext, repo, state, upsertDownload, label, dataUrl,
        )

    fun shareDataUrlImage(label: String, dataUrl: String) =
        PointTextAudioMediaHelper.shareDataUrlImage(
            scope, ioDispatcher, mainDispatcher, appContext, state, geckoEngine.actions::shareLocalImage, label, dataUrl,
        )

    fun saveAgentImageToDownloads(attachment: AgentAttachment) =
        PointTextAudioMediaHelper.saveAgentImage(
            scope, ioDispatcher, appContext, repo, state, persistence::persistActiveProfile, attachment,
        )

    private companion object {
        const val SHORT_ID_LEN = 8
        const val MAX_ERR_URL_CHARS = 60
        const val MAX_AUDIO_BYTES = 25 * 1024 * 1024
        const val MEDIA_FETCH_TIMEOUT_MS = 15_000L
        const val MAX_PENDING_ATTACHMENTS = 8
        val AUDIO_EXTS = setOf("mp3", "wav", "ogg", "opus", "m4a", "mp4", "webm", "flac")
    }
}
