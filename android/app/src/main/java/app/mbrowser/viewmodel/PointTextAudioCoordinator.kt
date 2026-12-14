package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.webkit.MimeTypeMap
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatQuote
import app.mbrowser.data.AiRoutingFeature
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.Locale
import java.util.UUID

class PointTextAudioCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val repo: MBrowserRepository,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val aiResolver: AiRuntimeResolverPort,
    private val pageTranslationCache: PageTranslationCache,
    private val geckoEngine: MBrowserGeckoEngine,
    private val translateSnippetQuick: suspend (String, Boolean) -> Result<String>,
    private val upsertDownload: (DownloadTaskEntry) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val offlineTranscribeBytes: (suspend (ByteArray) -> Result<String>)? = null,
    private val isOfflineTranscribeReady: () -> Boolean = { false },
) {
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
        val st = state.value
        val tab = st.activeTab
        val lang = tab.targetLanguage.ifBlank { "ru" }
        val inPageId = "pt-${UUID.randomUUID().toString().take(SHORT_ID_LEN)}"
        state.update {
            it.copy(
                activeTextSelection = null,
                pointTextState = PointTextTranslationState(
                    originalText = selectedText,
                    translatedText = null,
                    showingTranslated = false,
                    cached = false,
                    targetLanguage = lang,
                    loading = false,
                    errorMessage = null,
                    inPageId = inPageId,
                    appliedInPage = false,
                ),
            )
        }
        scope.launch(ioDispatcher) {
            val cached = if (st.translationSettings.engine(false) == TranslationEngineKind.LEGACY) {
                pageTranslationCache.lookupText(pointTextPageKey(tab, lang), listOf(TextBlockInputDto("sel-0", selectedText)))
                    .cached.firstOrNull()?.translatedText
            } else null
            if (!cached.isNullOrBlank()) {
                state.update { cur ->
                    val pt = cur.pointTextState ?: return@update cur
                    if (pt.originalText != selectedText || pt.targetLanguage != lang) return@update cur
                    cur.copy(pointTextState = pt.copy(translatedText = cached, showingTranslated = true, cached = true))
                }
            }
        }
    }

    fun setPointTextTargetLanguage(lang: String) {
        val st = state.value.pointTextState ?: return
        val cleanLang = lang.trim().ifBlank { "ru" }
        if (st.targetLanguage == cleanLang) return
        state.update {
            it.copy(
                pointTextState = st.copy(
                    targetLanguage = cleanLang,
                    translatedText = null,
                    cached = false,
                    errorMessage = null,
                    showingTranslated = false,
                ),
            )
        }
        translatePointText(forceRegenerate = false)
    }

    fun translatePointText(forceRegenerate: Boolean = false) {
        val st = state.value.pointTextState ?: return
        val tab = state.value.activeTab
        val lang = st.targetLanguage.ifBlank { tab.targetLanguage.ifBlank { "ru" } }
        val snapshot = state.value
        when {
            !forceRegenerate && st.cached && st.translatedText != null ->
                state.update { it.copy(pointTextState = st.copy(showingTranslated = true, errorMessage = null)) }
            snapshot.translationSettings.engine(false) != TranslationEngineKind.LEGACY ->
                translateQuickPointSnippet(st, snapshot.activeProfileId, forceRegenerate)
            else -> translateLegacyPointSnippet(st, tab, snapshot, lang, forceRegenerate)
        }
    }

    private fun translateQuickPointSnippet(
        st: PointTextTranslationState,
        activeProfileId: String,
        forceRegenerate: Boolean,
    ) {
        state.update { it.copy(pointTextState = st.copy(loading = true, errorMessage = null)) }
        scope.launch {
            val result = translateSnippetQuick(st.originalText, !forceRegenerate)
            if (state.value.activeProfileId != activeProfileId) return@launch
            result.onSuccess { text ->
                updatePointText {
                    copy(translatedText = text, showingTranslated = true, cached = true, loading = false, errorMessage = null)
                }
            }.onFailure { error ->
                updatePointText {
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
        val cfg = snapshot.concurrencySettings
        state.update { it.copy(pointTextState = st.copy(loading = true, errorMessage = null)) }
        scope.launch(ioDispatcher) {
            executeLegacyPointRequest(st, tab, cfg, lang, forceRegenerate, llm, fallback, decision)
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
    ) {
        val pageKey = pointTextPageKey(tab, lang)
        val plan = pageTranslationCache.lookupText(pageKey, listOf(TextBlockInputDto("sel-0", st.originalText)))
        if (!forceRegenerate && plan.cached.isNotEmpty()) {
            val cachedText = plan.cached.first().translatedText
            updatePointText {
                copy(translatedText = cachedText, showingTranslated = true, cached = true, loading = false, errorMessage = null)
            }
            return
        }
        val fallbackJson = if (cfg.enableFallbackModel && fallback != null) AiModelsCoordinator.resolvedToDtoJson(fallback) else "null"
        val payload = """
            {
              "blocks": [{"id": "sel-0", "text": ${RustBridge.json.encodeToString(st.originalText)}}],
              "targetLanguage": ${RustBridge.json.encodeToString(lang)},
              "primaryModel": ${AiModelsCoordinator.resolvedToDtoJson(llm)},
              "fallbackModel": $fallbackJson,
              "decisionModel": ${decision?.let(AiModelsCoordinator::resolvedToDtoJson) ?: "null"},
              "useDecisionGate": ${cfg.enableDecisionModelOptimization},
              "minChars": ${cfg.textChunkMinChars},
              "maxChars": ${cfg.textChunkMaxChars},
              "maxParallel": 1,
              "maxRetries": ${cfg.maxRetries}
            }
        """.trimIndent()
        val resp = RustBridge.translateChunks(payload)
        applyLegacyPointResponse(tab, pageKey, plan, resp)
    }

    private fun applyLegacyPointResponse(
        tab: BrowserTabState,
        pageKey: PageTranslationCache.PageKey,
        plan: PageTranslationCache.TextPlan,
        resp: TextTranslationBatchResponseDto,
    ) {
        if (state.value.activeProfileId != tab.profileId) return
        val translated = resp.blocks.firstOrNull()?.translatedText?.takeIf { it.isNotBlank() }
        if (translated != null) pageTranslationCache.storeText(pageKey, plan, resp.blocks)
        val err = resp.error ?: resp.logs.firstOrNull { !it.errorMessage.isNullOrBlank() }?.errorMessage
        state.update { cur ->
            val curPt = cur.pointTextState ?: return@update cur
            AiModelsCoordinator.appendLogsToState(cur, resp.logs, tab.incognito).copy(
                pointTextState = curPt.copy(
                    translatedText = translated ?: curPt.translatedText,
                    showingTranslated = translated != null,
                    cached = translated != null,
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

    private fun updatePointText(transform: PointTextTranslationState.() -> PointTextTranslationState) {
        state.update { cur ->
            val curPt = cur.pointTextState ?: return@update cur
            cur.copy(pointTextState = curPt.transform())
        }
    }

    fun applyOrRestorePointTextInPage() {
        val st = state.value.pointTextState ?: return
        val tabId = state.value.activeTabId
        val id = st.inPageId ?: return
        val translated = st.translatedText ?: return
        if (!st.appliedInPage) {
            geckoEngine.sendTabCommand("replaceSelectedText", tabId) {
                put("id", id)
                put("translatedText", translated)
            }
            state.update {
                it.copy(
                    pointTextState = st.copy(appliedInPage = true),
                    statusBanner = appStr(R.string.point_translation_applied, "Translation applied to page"),
                )
            }
        } else {
            geckoEngine.sendTabCommand("restoreSelectedText", tabId) { put("id", id) }
            state.update {
                it.copy(
                    pointTextState = st.copy(appliedInPage = false),
                    statusBanner = appStr(R.string.point_original_restored, "Original text restored"),
                )
            }
        }
    }

    fun togglePointTextOriginal() {
        val st = state.value.pointTextState ?: return
        state.update { it.copy(pointTextState = st.copy(showingTranslated = !st.showingTranslated)) }
    }

    fun dismissPointText() {
        state.update { it.copy(pointTextState = null) }
    }

    fun transcribeActiveAudio() {
        val stNow = state.value
        val tab = stNow.activeTab
        val audioState = stNow.audioTranscriptState ?: return
        val useOffline = stNow.translationSettings.offlineOnly && isOfflineTranscribeReady()
        val (asr, fallbackAsr) = if (useOffline) null to null else aiResolver.resolveFeatureModels(AiRoutingFeature.ASR, stNow)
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
            executeAudioTranscription(tab, audioState, asr, fallbackAsr)
        }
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
            AiModelsCoordinator.appendLogsToState(st, resp.logs, tab.incognito).copy(
                audioTranscriptState = audioState.copy(
                    loading = false,
                    transcript = resp.transcript.ifBlank {
                        errDetail ?: appStr(R.string.point_transcript_failed, "Could not obtain transcript")
                    },
                ),
            )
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
            st.copy(audioTranscriptState = audioState.copy(loading = false, transcript = transcript))
        }
    }

    private suspend fun fetchAudioBytes(url: String, tab: BrowserTabState): Pair<ByteArray, String> {
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
            val fetched = proxyPort.fetchBytesWithProxy(
                url = url, incognito = tab.incognito, imageDocumentUrl = tab.url, maxBytes = MAX_AUDIO_BYTES,
            )
            if (fetched != null && fetched.first.isNotEmpty()) return fetched.first to fetched.second
        }
        val domAudio = geckoEngine.requestTabCommand("fetchMediaBase64", tab.id, timeoutMs = MEDIA_FETCH_TIMEOUT_MS) { put("url", url) }
        val b64 = domAudio?.optString("base64").orEmpty()
        if (b64.isNotBlank()) {
            val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrDefault(ByteArray(0))
            return bytes to domAudio?.optString("mimeType").orEmpty()
        }
        return ByteArray(0) to ""
    }

    private fun inferAudioExt(url: String, inferredMime: String): String {
        val extFromUrl = Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)?.takeIf { it in AUDIO_EXTS }
        val extFromMime = when {
            inferredMime.contains("wav", true) -> "wav"
            inferredMime.contains("ogg", true) || inferredMime.contains("opus", true) -> "ogg"
            inferredMime.contains("webm", true) -> "webm"
            inferredMime.contains("mp4", true) || inferredMime.contains("m4a", true) -> "m4a"
            inferredMime.contains("flac", true) -> "flac"
            else -> "mp3"
        }
        return extFromUrl ?: extFromMime
    }

    fun synthesizeTranscriptSpeech() {
        val stNow = state.value
        val tab = stNow.activeTab
        val audioState = stNow.audioTranscriptState ?: return
        val (tts, _) = aiResolver.resolveFeatureModels(AiRoutingFeature.TTS, stNow)
        if (tts == null || audioState.transcript.isBlank()) return
        scope.launch(ioDispatcher) {
            val (proxy, creds) = aiResolver.resolveJavaProxyForRuntime(tts)
            val cfg = tts.model.ttsConfig
            val resolvedVoice = resolveEffectiveTtsVoice(tts.model, state.value.ttsVoices)
            val endpoint = TtsEndpointConfig(
                providerName = tts.provider.name,
                baseUrl = tts.effectiveBaseUrl,
                apiKey = tts.effectiveSecretKey,
                modelId = tts.model.modelId,
                apiFormat = cfg.apiFormat,
                voiceId = resolvedVoice.effectiveVoiceId,
                audioFormat = cfg.audioFormat,
                proxy = proxy,
                proxyCredentials = creds,
                proxyLabel = tts.effectiveProxyProfileId,
            )
            val result = TtsSynthesisClient.synthesize(audioState.transcript, endpoint, featureTag = "tts")
            val b64 = result.getOrNull()?.audioBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }.orEmpty()
            val logs = result.fold(
                onSuccess = { listOf(it.telemetryLog) },
                onFailure = { err -> if (err is TtsSynthesisException) listOf(err.telemetryLog) else emptyList() },
            )
            state.update { st ->
                if (st.activeProfileId != tab.profileId) return@update st
                AiModelsCoordinator.appendLogsToState(st, logs, tab.incognito).copy(
                    audioTranscriptState = audioState.copy(ttsAudioBase64 = b64.takeIf { it.isNotBlank() }),
                    statusBanner = if (b64.isNotBlank()) {
                        appStr(R.string.point_tts_spoken, "Audio spoken via TTS model")
                    } else {
                        appStr(R.string.point_tts_error, "TTS synthesis error")
                    },
                )
            }
            if (!tab.incognito && logs.isNotEmpty() && state.value.activeProfileId == tab.profileId) {
                persistence.persistActiveProfile()
            }
        }
    }

    fun dismissAudioTranscript() {
        state.update { it.copy(audioTranscriptState = null) }
    }

    fun attachQuoteToAgent(quoteText: String) {
        val tab = state.value.activeTab
        val clean = RustBridge.cleanUrl(tab.url).cleanUrl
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

    fun saveDataUrlImageToDownloadsAndGallery(label: String, dataUrl: String) {
        val profileId = state.value.activeProfileId
        val incognito = state.value.activeTab.incognito
        scope.launch(ioDispatcher) {
            val saved = runCatching {
                val (bytes, mime) = PublicMediaStore.decodeImageDataUrlOrBase64(dataUrl)
                    ?: error(appStr(R.string.point_decode_image_failed, "Could not decode image"))
                val ext = imageExtensionFromMime(mime)
                val safeBase = label.substringBeforeLast('.')
                    .replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").trim('_').take(MAX_LABEL_CHARS).ifBlank { "ai_log_image" }
                val id = "dl-${UUID.randomUUID()}"
                val outDir = File(repo.downloadsDirectory(), id).apply { mkdirs() }
                val filename = "${safeBase}_${System.currentTimeMillis() / MILLIS_PER_SEC}.$ext"
                val outFile = File(outDir, filename).apply { writeBytes(bytes) }
                PublicMediaStore.saveBytesToPublicGallery(appContext.contentResolver, filename, mime, bytes)
                DownloadTaskEntry(
                    id = id, filename = filename, sourceUrl = "ai-log://image", localPath = outFile.absolutePath,
                    kind = "image", downloadedBytes = bytes.size.toLong(), totalBytes = bytes.size.toLong(),
                    resumable = false, completed = true,
                    summary = appStr(R.string.ai_log_image_label, "Image from AI log"),
                    notificationPrivate = incognito,
                )
            }
            if (state.value.activeProfileId != profileId) return@launch
            saved.onSuccess { entry ->
                upsertDownload(entry)
                state.setStatus(
                    appStr(R.string.ai_image_saved_downloads_gallery, "Saved to Downloads and Gallery: %1\$s", entry.filename),
                )
            }.onFailure { err ->
                state.setStatus(err.message ?: appStr(R.string.ai_image_save_failed, "Could not save image"))
            }
        }
    }

    fun shareDataUrlImage(label: String, dataUrl: String) {
        scope.launch(ioDispatcher) {
            val decoded = PublicMediaStore.decodeImageDataUrlOrBase64(dataUrl)
            if (decoded == null) {
                state.setStatus(appStr(R.string.point_prepare_image_failed, "Could not prepare image"))
                return@launch
            }
            val (bytes, mime) = decoded
            val ext = imageExtensionFromMime(mime)
            val safeBase = label.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(MAX_SAFE_BASE).ifBlank { "ai_image" }
            val dir = File(appContext.cacheDir, "shared").apply { mkdirs() }
            val file = File(dir, "${safeBase}_${System.currentTimeMillis()}.$ext").apply { writeBytes(bytes) }
            withContext(mainDispatcher) { geckoEngine.actions.shareLocalImage(file, mime) }
        }
    }

    fun saveAgentImageToDownloads(attachment: AgentAttachment) {
        val profileId = state.value.activeProfileId
        val incognito = state.value.activeTab.incognito
        scope.launch(ioDispatcher) {
            val saved = runCatching {
                val bytes = attachment.memoryBytes ?: File(attachment.localPath).takeIf(File::isFile)?.readBytes()
                check(bytes != null && bytes.isNotEmpty()) {
                    appStr(R.string.ai_image_unavailable, "Image unavailable")
                }
                val rawExt = attachment.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val ext = if (rawExt in ALLOWED_IMAGE_EXTS) rawExt else "png"
                val safeBase = attachment.filename.substringBeforeLast('.')
                    .replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").ifBlank { "ai_image" }
                val id = "dl-${UUID.randomUUID()}"
                val outDir = File(repo.downloadsDirectory(), id).apply { mkdirs() }
                val outFile = File(outDir, "${safeBase}_${System.currentTimeMillis()}.$ext").apply { writeBytes(bytes) }
                DownloadTaskEntry(
                    id = id, filename = outFile.name, sourceUrl = "agent://generated", localPath = outFile.absolutePath,
                    kind = "image", downloadedBytes = bytes.size.toLong(), totalBytes = bytes.size.toLong(),
                    resumable = false, completed = true,
                    summary = appStr(R.string.ai_assistant_image_label, "Image from assistant"),
                    notificationPrivate = incognito,
                )
            }
            if (state.value.activeProfileId != profileId) return@launch
            saved.onSuccess { entry ->
                state.update { st ->
                    st.copy(
                        downloads = listOf(entry) + st.downloads,
                        statusBanner = appStr(R.string.ai_image_saved_downloads, "Saved to Downloads · %1\$s", entry.filename),
                    )
                }
                persistence.persistActiveProfile()
            }.onFailure { err ->
                state.setStatus(err.message ?: appStr(R.string.ai_image_save_failed, "Could not save image"))
            }
        }
    }

    private fun imageExtensionFromMime(mime: String): String = when {
        mime.contains("jpeg", true) || mime.contains("jpg", true) -> "jpg"
        mime.contains("webp", true) -> "webp"
        mime.contains("gif", true) -> "gif"
        else -> "png"
    }

    private companion object {
        const val SHORT_ID_LEN = 8
        const val MAX_ERR_URL_CHARS = 60
        const val MAX_AUDIO_BYTES = 25 * 1024 * 1024
        const val MEDIA_FETCH_TIMEOUT_MS = 15_000L
        const val MAX_PENDING_ATTACHMENTS = 8
        const val MAX_LABEL_CHARS = 40
        const val MAX_SAFE_BASE = 32
        const val MILLIS_PER_SEC = 1000L
        val AUDIO_EXTS = setOf("mp3", "wav", "ogg", "opus", "m4a", "mp4", "webm", "flac")
        val ALLOWED_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp")
    }
}
