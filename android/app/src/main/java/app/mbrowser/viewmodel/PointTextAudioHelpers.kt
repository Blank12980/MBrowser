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

internal data class PointTextRequestToken(
    val generation: Long,
    val profileId: String,
    val inPageId: String?,
    val originalText: String,
    val targetLanguage: String,
)


internal object PointTextAudioMediaHelper {
    private const val MAX_AUDIO_BYTES = 25 * 1024 * 1024
    private const val MEDIA_FETCH_TIMEOUT_MS = 15_000L
    private val AUDIO_EXTS = setOf("mp3", "wav", "ogg", "opus", "m4a", "mp4", "webm", "flac")

    suspend fun fetchAudioBytes(
        url: String,
        tab: BrowserTabState,
        proxyPort: ProxyResolutionPort,
        geckoEngine: MBrowserGeckoEngine,
    ): Pair<ByteArray, String> {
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

    fun inferAudioExt(url: String, inferredMime: String): String {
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

    fun saveDataUrlImage(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        appContext: Context,
        repo: MBrowserRepository,
        state: UiStateHolder,
        upsertDownload: (DownloadTaskEntry) -> Unit,
        label: String,
        dataUrl: String,
    ) {
        val profileId = state.value.activeProfileId
        val incognito = state.value.activeTab.incognito
        scope.launch(ioDispatcher) {
            saveDataUrlImageTask(
                label = label,
                dataUrl = dataUrl,
                profileId = profileId,
                incognito = incognito,
                cacheDir = appContext.cacheDir,
                downloadsDir = repo.downloadsDirectory(),
                contentResolver = appContext.contentResolver,
                state = state,
                onUpsertDownload = upsertDownload,
            )
        }
    }

    fun shareDataUrlImage(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        mainDispatcher: CoroutineDispatcher,
        appContext: Context,
        state: UiStateHolder,
        onShareImage: (File, String) -> Unit,
        label: String,
        dataUrl: String,
    ) {
        scope.launch(ioDispatcher) {
            shareDataUrlImageTask(
                label = label,
                dataUrl = dataUrl,
                cacheDir = appContext.cacheDir,
                state = state,
                mainDispatcher = mainDispatcher,
                onShareImage = onShareImage,
            )
        }
    }

    fun saveAgentImage(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        appContext: Context,
        repo: MBrowserRepository,
        state: UiStateHolder,
        onPersistProfile: () -> Unit,
        attachment: AgentAttachment,
    ) {
        val profileId = state.value.activeProfileId
        val incognito = state.value.activeTab.incognito
        scope.launch(ioDispatcher) {
            saveAgentImageTask(
                attachment = attachment,
                profileId = profileId,
                incognito = incognito,
                cacheDir = appContext.cacheDir,
                downloadsDir = repo.downloadsDirectory(),
                state = state,
                onPersistProfile = onPersistProfile,
            )
        }
    }

    fun synthesizeTranscriptSpeech(
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher,
        state: UiStateHolder,
        aiResolver: AiRuntimeResolverPort,
        persistence: ProfilePersistencePort,
    ) {
        val stNow = state.value
        val tab = stNow.activeTab
        val audioState = stNow.audioTranscriptState ?: return
        if (stNow.translationSettings.offlineOnly) {
            state.setStatus(
                appStr(
                    R.string.point_install_sensevoice,
                    "Install SenseVoice model for offline transcription",
                ),
            )
            return
        }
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
                val withLogs = AiModelsCoordinator.appendLogsToState(st, logs, tab.incognito)
                val curAudio = withLogs.audioTranscriptState
                val nextAudio = if (curAudio != null && curAudio.audioUrl == audioState.audioUrl && curAudio.tabId == audioState.tabId) {
                    curAudio.copy(ttsAudioBase64 = b64.takeIf { it.isNotBlank() })
                } else {
                    curAudio
                }
                withLogs.copy(
                    audioTranscriptState = nextAudio,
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
}

internal fun resolvePointApplyMessage(apply: Boolean, ok: Boolean): String = when {
    ok && apply -> appStr(R.string.point_translation_applied, "Translation applied to page")
    ok -> appStr(R.string.point_original_restored, "Original text restored")
    apply -> appStr(R.string.point_apply_to_page_failed, "Could not apply translation to page")
    else -> appStr(R.string.point_restore_original_failed, "Could not restore original text on page")
}

internal fun buildLegacyPointPayload(
    originalText: String,
    lang: String,
    cfg: ConcurrencyAndCacheSettings,
    llm: ResolvedAiModelRuntime,
    fallback: ResolvedAiModelRuntime?,
    decision: ResolvedAiModelRuntime?,
): String {
    val fallbackJson = if (cfg.enableFallbackModel && fallback != null) AiModelsCoordinator.resolvedToDtoJson(fallback) else "null"
    return """
        {
          "blocks": [{"id": "sel-0", "text": ${RustBridge.json.encodeToString(originalText)}}],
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
}

private const val MAX_LABEL_CHARS = 40
private const val MAX_SAFE_BASE = 32
private const val MILLIS_PER_SEC = 1000L
private val ALLOWED_AGENT_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp")

internal suspend fun saveDataUrlImageTask(
    label: String,
    dataUrl: String,
    profileId: String,
    incognito: Boolean,
    cacheDir: File,
    downloadsDir: File,
    contentResolver: android.content.ContentResolver,
    state: UiStateHolder,
    onUpsertDownload: (DownloadTaskEntry) -> Unit,
) {
    val saved = runCatching {
        val (bytes, mime) = PublicMediaStore.decodeImageDataUrlOrBase64(dataUrl)
            ?: error(appStr(R.string.point_decode_image_failed, "Could not decode image"))
        val ext = imageExtensionFromMime(mime)
        val safeBase = label.substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").trim('_').take(MAX_LABEL_CHARS).ifBlank { "ai_log_image" }
        val id = "dl-${UUID.randomUUID()}"
        val targetRoot = if (incognito) File(cacheDir, "incognito_media") else downloadsDir
        val outDir = File(targetRoot, id).apply { mkdirs() }
        val filename = "${safeBase}_${System.currentTimeMillis() / MILLIS_PER_SEC}.$ext"
        val outFile = File(outDir, filename).apply { writeBytes(bytes) }
        if (!incognito) {
            PublicMediaStore.saveBytesToPublicGallery(contentResolver, filename, mime, bytes)
        }
        DownloadTaskEntry(
            id = id, filename = filename, sourceUrl = "ai-log://image", localPath = outFile.absolutePath,
            kind = "image", downloadedBytes = bytes.size.toLong(), totalBytes = bytes.size.toLong(),
            resumable = false, completed = true,
            summary = appStr(R.string.ai_log_image_label, "Image from AI log"),
            notificationPrivate = incognito,
        )
    }
    if (state.value.activeProfileId != profileId) return
    saved.onSuccess { entry ->
        if (!incognito) onUpsertDownload(entry)
        state.setStatus(
            appStr(R.string.ai_image_saved_downloads_gallery, "Saved to Downloads and Gallery: %1\$s", entry.filename),
        )
    }.onFailure { err ->
        state.setStatus(err.message ?: appStr(R.string.ai_image_save_failed, "Could not save image"))
    }
}

internal suspend fun shareDataUrlImageTask(
    label: String,
    dataUrl: String,
    cacheDir: File,
    state: UiStateHolder,
    mainDispatcher: CoroutineDispatcher,
    onShareImage: (File, String) -> Unit,
) {
    val decoded = PublicMediaStore.decodeImageDataUrlOrBase64(dataUrl)
    if (decoded == null) {
        state.setStatus(appStr(R.string.point_prepare_image_failed, "Could not prepare image"))
        return
    }
    val (bytes, mime) = decoded
    val ext = imageExtensionFromMime(mime)
    val safeBase = label.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(MAX_SAFE_BASE).ifBlank { "ai_image" }
    val dir = File(cacheDir, "shared").apply { mkdirs() }
    val file = File(dir, "${safeBase}_${System.currentTimeMillis()}.$ext").apply { writeBytes(bytes) }
    withContext(mainDispatcher) { onShareImage(file, mime) }
}

internal suspend fun saveAgentImageTask(
    attachment: AgentAttachment,
    profileId: String,
    incognito: Boolean,
    cacheDir: File,
    downloadsDir: File,
    state: UiStateHolder,
    onPersistProfile: () -> Unit,
) {
    val saved = runCatching {
        val targetRoot = if (incognito) File(cacheDir, "incognito_media") else downloadsDir
        saveAgentImageEntry(attachment, targetRoot, incognito)
    }
    if (state.value.activeProfileId != profileId) return
    saved.onSuccess { entry ->
        state.update { st ->
            st.copy(
                downloads = if (incognito) st.downloads else listOf(entry) + st.downloads,
                statusBanner = appStr(R.string.ai_image_saved_downloads, "Saved to Downloads · %1\$s", entry.filename),
            )
        }
        if (!incognito) onPersistProfile()
    }.onFailure { err ->
        state.setStatus(err.message ?: appStr(R.string.ai_image_save_failed, "Could not save image"))
    }
}

private fun saveAgentImageEntry(
    attachment: AgentAttachment,
    downloadsRoot: File,
    incognito: Boolean,
): DownloadTaskEntry {
    val bytes = attachment.memoryBytes ?: File(attachment.localPath).takeIf(File::isFile)?.readBytes()
    check(bytes != null && bytes.isNotEmpty()) {
        appStr(R.string.ai_image_unavailable, "Image unavailable")
    }
    val rawExt = attachment.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val ext = if (rawExt in ALLOWED_AGENT_IMAGE_EXTS) rawExt else "png"
    val safeBase = attachment.filename.substringBeforeLast('.')
        .replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").ifBlank { "ai_image" }
    val id = "dl-${UUID.randomUUID()}"
    val outDir = File(downloadsRoot, id).apply { mkdirs() }
    val outFile = File(outDir, "${safeBase}_${System.currentTimeMillis()}.$ext").apply { writeBytes(bytes) }
    return DownloadTaskEntry(
        id = id, filename = outFile.name, sourceUrl = "agent://generated", localPath = outFile.absolutePath,
        kind = "image", downloadedBytes = bytes.size.toLong(), totalBytes = bytes.size.toLong(),
        resumable = false, completed = true,
        summary = appStr(R.string.ai_assistant_image_label, "Image from assistant"),
        notificationPrivate = incognito,
    )
}

private fun imageExtensionFromMime(mime: String): String = when {
    mime.contains("jpeg", true) || mime.contains("jpg", true) -> "jpg"
    mime.contains("webp", true) -> "webp"
    mime.contains("gif", true) -> "gif"
    else -> "png"
}

