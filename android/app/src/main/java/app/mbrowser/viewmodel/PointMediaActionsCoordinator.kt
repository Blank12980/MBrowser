package app.mbrowser.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.decodeOcrBitmap
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.translateImageRedraw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

class PointMediaActionsCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val repo: MBrowserRepository,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val aiResolver: AiRuntimeResolverPort,
    private val pageTranslationCache: PageTranslationCache,
    private val geckoEngine: MBrowserGeckoEngine,
    private val activeWebPrompt: MutableStateFlow<WebPromptRequest?>,
    private val refreshCacheStats: () -> Unit,
    private val translationBridge: PointMediaTranslationBridge,
    private val navHooks: PointNavigationHooks,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private data class PointCompletionOutcome(
        val error: String? = null,
        val dataUrl: String? = null,
        val source: CapturedImage? = null,
        val applied: Boolean = false,
        val cached: Boolean = false,
        val outputBytes: Long = 0L,
        val logs: List<AiRequestTelemetryDto> = emptyList(),
    )

    fun setPointImageTargetLanguage(language: String) {
        val clean = language.trim().lowercase(Locale.ROOT)
        state.update { st ->
            val ctx = st.pointImageContext ?: return@update st
            val changedTranslated = clean != ctx.translatedLanguage
            st.copy(
                pointImageContext = ctx.copy(
                    targetLanguage = clean,
                    showingTranslated = if (changedTranslated) false else ctx.showingTranslated,
                    hasCachedTranslation = if (changedTranslated) false else ctx.hasCachedTranslation,
                    errorMessage = if (changedTranslated) null else ctx.errorMessage,
                ),
                tabs = if (clean.isNotBlank()) st.tabs.map { if (it.id == st.activeTabId) it.copy(targetLanguage = clean) else it }
                else st.tabs,
            )
        }
    }

    fun pointTranslateImage(forceRegenerate: Boolean = false, targetLanguage: String? = null) {
        val st = state.value
        val ctx = st.pointImageContext?.takeUnless { it.isTranslating } ?: return
        val tab = st.activeTab
        val language = (targetLanguage ?: ctx.targetLanguage).trim().lowercase(Locale.ROOT)
            .ifBlank { tab.targetLanguage.trim().lowercase(Locale.ROOT).ifBlank { "ru" } }
        val (model, fallback) = aiResolver.resolveFeatureModels(AiRoutingFeature.IMAGE_GENERATION, st)
        state.update { it.copy(pointImageContext = ctx.copy(targetLanguage = language, isTranslating = true, errorMessage = null)) }
        scope.launch(ioDispatcher) {
            executePointImageTranslation(st, ctx, tab, st.concurrencySettings, language, forceRegenerate, model, fallback)
        }
    }

    private suspend fun executePointImageTranslation(
        snapshot: MBrowserUiState,
        ctx: PointImageContextState,
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        language: String,
        forceRegenerate: Boolean,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
    ) {
        try {
            runPointTranslationPipeline(snapshot, ctx, tab, cfg, language, forceRegenerate, model, fallback)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            val detail = e.message.takeIf { snapshot.translationSettings.engine(true) != TranslationEngineKind.LEGACY }
            completePointTranslation(
                ctx,
                tab,
                language,
                PointCompletionOutcome(error = detail ?: appStr(R.string.point_image_process_failed, "Could not process image.")),
            )
        } catch (e: IOException) {
            val detail = e.message.takeIf { snapshot.translationSettings.engine(true) != TranslationEngineKind.LEGACY }
            completePointTranslation(
                ctx,
                tab,
                language,
                PointCompletionOutcome(error = detail ?: appStr(R.string.point_image_process_failed, "Could not process image.")),
            )
        }
    }

    private suspend fun runPointTranslationPipeline(
        snapshot: MBrowserUiState,
        ctx: PointImageContextState,
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        language: String,
        forceRegenerate: Boolean,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
    ) {
        reportImageStage(
            ctx,
            tab,
            ImageTranslationStage.CAPTURING,
            CAPTURE_PCT,
            appStr(R.string.point_loading_image, "Loading image from page…"),
        )
        val source = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
        if (!isPointImageCurrent(tab.id, ctx.contextId)) return
        if (source == null) {
            val missingOutcome = PointCompletionOutcome(
                error = appStr(
                    R.string.point_no_source_image,
                    "Browser did not receive the source image from page.",
                ),
            )
            completePointTranslation(ctx, tab, language, missingOutcome)
            return
        }
        val engine = snapshot.translationSettings.engine(true)
        if (engine != TranslationEngineKind.LEGACY) {
            val (dataUrl, outBytes) = runNativePointRasterTranslation(
                ctx, source, tab, cfg, language, engine, snapshot.translationSettings, forceRegenerate,
            )
            currentCoroutineContext().ensureActive()
            if (!isPointImageCurrent(tab.id, ctx.contextId)) return
            reportImageStage(
                ctx,
                tab,
                ImageTranslationStage.APPLYING,
                APPLY_PCT,
                appStr(R.string.point_applying_page_translation, "Applying translation on page…"),
                source,
            )
            val applied = swapImageOnPage(tab.id, source, dataUrl, SWAP_NATIVE_TIMEOUT_MS)
            val outcome = PointCompletionOutcome(dataUrl = dataUrl, source = source, applied = applied, outputBytes = outBytes)
            completePointTranslation(ctx, tab, language, outcome)
        } else {
            runLegacyPointImageRedraw(ctx, source, tab, cfg, language, forceRegenerate, model, fallback)
        }
    }

    private fun isPointImageCurrent(tabId: String, contextId: String): Boolean =
        state.value.let { it.activeTabId == tabId && it.pointImageContext?.contextId == contextId }

    private fun reportImageStage(
        ctx: PointImageContextState,
        tab: BrowserTabState,
        stage: ImageTranslationStage,
        progress: Int,
        detail: String,
        src: CapturedImage? = null,
    ) {
        val id = (src?.imageId ?: ctx.imageId).takeIf(String::isNotBlank) ?: return
        translationBridge.emitImageStatuses(
            tab = tab,
            documentId = src?.documentId ?: ctx.documentId,
            documentUrl = src?.documentUrl ?: ctx.documentUrl,
            updates = listOf(ImageTranslationStatus(id, src?.sourceUrl ?: ctx.imageUrl, stage, progress, detail)),
        )
    }

    private fun completePointTranslation(
        ctx: PointImageContextState,
        tab: BrowserTabState,
        language: String,
        outcome: PointCompletionOutcome,
    ) {
        if (outcome.error != null) {
            reportImageStage(ctx, tab, ImageTranslationStage.FAILED, 0, outcome.error, outcome.source)
        } else if (outcome.dataUrl != null && outcome.applied) {
            val msg = if (outcome.cached) {
                appStr(R.string.tr_translated_from_cache, "Translated from cache")
            } else {
                appStr(R.string.point_image_translated, "Image translated")
            }
            reportImageStage(ctx, tab, ImageTranslationStage.DONE, FULL_PCT, msg, outcome.source)
        }
        val originalPreview = outcome.source?.takeIf { it.bytes.size <= MAX_PREVIEW_BYTES }?.let {
            SiteImageCacheCodec.dataUrl(it.mimeType, it.bytes)
        }
        applyPointImageCompletionState(ctx, tab, language, outcome, originalPreview)
        if (outcome.logs.isNotEmpty() && isPointImageCurrent(tab.id, ctx.contextId)) persistence.persistActiveProfile()
    }

    private fun applyPointImageCompletionState(
        ctx: PointImageContextState,
        tab: BrowserTabState,
        language: String,
        outcome: PointCompletionOutcome,
        originalPreview: String?,
    ) {
        state.update { ui ->
            PointMediaExportHelper.applyCompletedPointTranslationState(
                ui = ui,
                tab = tab,
                contextId = ctx.contextId,
                language = language,
                dataUrl = outcome.dataUrl,
                source = outcome.source,
                applied = outcome.applied,
                cached = outcome.cached,
                outputBytes = outcome.outputBytes,
                error = outcome.error,
                logs = outcome.logs,
                originalPreview = originalPreview,
            )
        }
    }

    private suspend fun runNativePointRasterTranslation(
        ctx: PointImageContextState,
        source: CapturedImage,
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        language: String,
        engine: TranslationEngineKind,
        settings: TranslationSettings,
        forceRegenerate: Boolean,
    ): Pair<String, Long> = PointMediaExportHelper.runNativeRasterTranslation(
        bridge = translationBridge,
        source = source,
        tab = tab,
        cfg = cfg,
        language = language,
        engine = engine,
        settings = settings,
        forceRegenerate = forceRegenerate,
        computeDispatcher = computeDispatcher,
    ) { stage, pct, detail -> reportImageStage(ctx, tab, stage, pct, detail, source) }

    private suspend fun runLegacyPointImageRedraw(
        ctx: PointImageContextState,
        source: CapturedImage,
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        language: String,
        forceRegenerate: Boolean,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
    ) {
        reportImageStage(
            ctx,
            tab,
            ImageTranslationStage.CHECKING_CACHE,
            CHECK_CACHE_PCT,
            appStr(R.string.tr_checking_cache, "Checking cache…"),
            source,
        )
        val scopeKey = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito })
        val key = pageTranslationCache.imageKey(
            TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN, source.bytes, "", cfg.maxImageDimensionPx, cfg.webpQuality,
        )
        val lookupStarted = SystemClock.elapsedRealtime()
        val cachedUrl = if (forceRegenerate) null else pageTranslationCache.lookupRedraw(scopeKey, key)
        if (cachedUrl != null) {
            completeCachedLegacyRedraw(ctx, source, tab, language, cachedUrl, lookupStarted)
        } else {
            val freshOutcome = executeFreshLegacyRedraw(ctx, source, tab, cfg, language, scopeKey, key, model, fallback)
            if (freshOutcome != null && isPointImageCurrent(tab.id, ctx.contextId)) {
                reportImageStage(
                    ctx,
                    tab,
                    ImageTranslationStage.APPLYING,
                    APPLY_LEGACY_PCT,
                    appStr(R.string.point_applying_image, "Applying image on page…"),
                    source,
                )
                val applied = swapImageOnPage(tab.id, source, freshOutcome.dataUrl.orEmpty(), SWAP_LEGACY_TIMEOUT_MS)
                refreshCacheStats()
                completePointTranslation(ctx, tab, language, freshOutcome.copy(applied = applied))
            }
        }
    }

    private suspend fun completeCachedLegacyRedraw(
        ctx: PointImageContextState,
        source: CapturedImage,
        tab: BrowserTabState,
        language: String,
        cachedUrl: String,
        lookupStarted: Long,
    ) {
        val outputBytes = proxyPort.fetchBytesWithProxy(cachedUrl)?.first?.size?.toLong() ?: 0L
        val logs = listOf(
            PointMediaExportHelper.buildCachedImageTelemetry(
                ctx.imageId, cachedUrl, outputBytes, SystemClock.elapsedRealtime() - lookupStarted,
            ),
        )
        if (!isPointImageCurrent(tab.id, ctx.contextId)) return
        reportImageStage(
            ctx,
            tab,
            ImageTranslationStage.APPLYING,
            APPLY_LEGACY_PCT,
            appStr(R.string.point_applying_image, "Applying image on page…"),
            source,
        )
        val applied = swapImageOnPage(tab.id, source, cachedUrl, SWAP_LEGACY_TIMEOUT_MS)
        val outcome = PointCompletionOutcome(
            dataUrl = cachedUrl, source = source, applied = applied, cached = true, outputBytes = outputBytes, logs = logs,
        )
        completePointTranslation(ctx, tab, language, outcome)
    }

    private suspend fun executeFreshLegacyRedraw(
        ctx: PointImageContextState,
        source: CapturedImage,
        tab: BrowserTabState,
        cfg: ConcurrencyAndCacheSettings,
        language: String,
        scopeKey: PageTranslationCache.PageKey,
        key: String,
        model: ResolvedAiModelRuntime?,
        fallback: ResolvedAiModelRuntime?,
    ): PointCompletionOutcome? {
        if (model == null) {
            completePointTranslation(
                ctx,
                tab,
                language,
                PointCompletionOutcome(
                    error = appStr(R.string.point_add_image_gen_model, "Add an Image Generate model in AI Models."),
                    source = source,
                ),
            )
            return null
        }
        val modelInput = withContext(computeDispatcher) { PointMediaExportHelper.toModelInput(source, cfg.maxImageDimensionPx) }
        if (modelInput == null) {
            completePointTranslation(
                ctx,
                tab,
                language,
                PointCompletionOutcome(
                    error = appStr(
                        R.string.point_source_format_unsupported,
                        "Source image format is not supported for translation.",
                    ),
                    source = source,
                ),
            )
            return null
        }
        reportImageStage(
            ctx,
            tab,
            ImageTranslationStage.COMPOSING,
            REDRAW_PCT,
            appStr(R.string.point_translating_rendering_model, "Translating & rendering (%1\$s)…", model.model.displayName),
            source,
        )
        val image = PageImageInput(source.imageId.ifBlank { "selected" }, key, ctx.alt, modelInput.first, modelInput.second)
        val redrawJson = translationBridge.redrawPayload(listOf(image), scopeKey.host, language, model, fallback, cfg).toString()
        val response = RustBridge.translateImageRedraw(redrawJson)
        val translated = response.results.firstOrNull()?.takeIf { it.dataUrl.startsWith("data:image/") }
        if (translated == null) {
            val errMsg = response.logs.firstOrNull { it.errorMessage != null }?.errorMessage
                ?: appStr(R.string.point_model_no_image, "Model did not return an image.")
            completePointTranslation(ctx, tab, language, PointCompletionOutcome(error = errMsg, source = source, logs = response.logs))
            return null
        }
        pageTranslationCache.storeRedraw(scopeKey, key, translated.dataUrl)
        return PointCompletionOutcome(
            dataUrl = translated.dataUrl,
            source = source,
            outputBytes = translated.compressedBytes,
            logs = response.logs,
        )
    }

    private suspend fun swapImageOnPage(tabId: String, source: CapturedImage, dataUrl: String, timeoutMs: Long): Boolean =
        geckoEngine.requestTabCommand("swapImageSrc", tabId, timeoutMs = timeoutMs) {
            source.message(this, true)
            put("dataUrl", dataUrl)
        }?.optBoolean("ok") == true

    fun showOriginalPointImage() {
        val ctx = state.value.pointImageContext ?: return
        val tabId = state.value.activeTabId
        geckoEngine.sendTabCommand("swapImageSrc", tabId) {
            put("imageId", ctx.imageId)
            put("imageUrl", ctx.imageUrl)
            ctx.documentId?.let { put("documentId", it) }
            ctx.documentUrl?.let { put("documentUrl", it) }
            put("showTranslated", false)
        }
        if (ctx.imageId.isNotBlank()) {
            geckoEngine.sendTabCommand("updateImageTranslationBadges", tabId) {
                ctx.documentId?.let { put("documentId", it) }
                ctx.documentUrl?.let { put("documentUrl", it) }
                put("updates", JSONArray().put(JSONObject().put("imageId", ctx.imageId).put("stage", "clear")))
            }
        }
        state.update {
            it.copy(
                pointImageContext = ctx.copy(showingTranslated = false, appliedToPage = false),
                imageTranslationStatuses = it.imageTranslationStatuses - ctx.imageId,
            )
        }
    }

    fun downloadPointImage(format: String, quality: Int, maxDimPx: Int) {
        val ctx = state.value.pointImageContext ?: return
        val tab = state.value.activeTab
        state.update { it.copy(pointImageContext = ctx.copy(isDownloading = true, errorMessage = null)) }
        scope.launch(ioDispatcher) {
            val fetched = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
            val rawBytes = fetched?.bytes ?: ByteArray(0)
            if (rawBytes.isEmpty()) {
                state.update { st ->
                    val errText = appStr(R.string.point_download_image_failed, "Could not download image")
                    st.copy(
                        pointImageContext = st.pointImageContext?.copy(isDownloading = false, errorMessage = errText),
                        statusBanner = errText,
                    )
                }
                return@launch
            }
            val (file, outBytes) = PointMediaExportHelper.saveDownloadedPointImage(
                downloadsDir = repo.downloadsDirectory(),
                imageUrl = ctx.imageUrl,
                rawBytes = rawBytes,
                origMime = fetched?.mimeType,
                format = format,
                quality = quality,
                maxDimPx = maxDimPx,
                maxNameChars = MAX_NAME_CHARS,
            )
            recordDownloadedPointImage(navHooks, state, ctx.imageUrl, format, file, rawBytes.size, outBytes.size, tab.incognito)
        }
    }

    fun sharePointImage() {
        val ctx = state.value.pointImageContext ?: return
        val tab = state.value.activeTab
        scope.launch(ioDispatcher) {
            val fetched = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
            val bytes = fetched?.bytes ?: ByteArray(0)
            if (bytes.isEmpty()) {
                state.setStatus(appStr(R.string.point_prepare_image_failed, "Could not prepare image"))
                return@launch
            }
            val mime = fetched?.mimeType?.takeIf { it.startsWith("image/") } ?: "image/png"
            val file = PointMediaExportHelper.writeSharedPointImage(appContext.cacheDir, bytes, mime)
            withContext(mainDispatcher) { geckoEngine.actions.shareLocalImage(file, mime) }
        }
    }

    fun openPointImageInEditor() {
        val ctx = state.value.pointImageContext ?: return
        val tab = state.value.activeTab
        state.setStatus(appStr(R.string.point_loading_image_ellipsis, "Loading image…"))
        scope.launch(ioDispatcher) {
            val fetched = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
            val bytes = fetched?.bytes ?: ByteArray(0)
            if (bytes.isEmpty()) {
                state.setStatus(appStr(R.string.point_open_editor_failed, "Could not open image in editor"))
                return@launch
            }
            val mime = fetched?.mimeType?.takeIf { it.startsWith("image/") } ?: "image/png"
            val title = ctx.alt.takeIf { it.isNotBlank() }?.take(MAX_TITLE_ALT)
                ?: Uri.parse(ctx.imageUrl).lastPathSegment?.takeIf { it.isNotBlank() }
                ?: appStr(R.string.common_image, "Image")
            state.update {
                it.copy(
                    statusBanner = null,
                    pointImageContext = null,
                    localMedia = LocalMediaSource(title = title, bytes = bytes, mimeType = mime),
                )
            }
        }
    }

    fun openPointImageAsBlob() {
        val ctx = state.value.pointImageContext ?: return
        val tab = state.value.activeTab
        scope.launch(ioDispatcher) {
            val fetched = translationBridge.captureImage(ctx.imageId, ctx.imageUrl, tab, ctx.documentId, ctx.documentUrl)
            val bytes = fetched?.bytes ?: ByteArray(0)
            if (bytes.isEmpty()) {
                state.setStatus(appStr(R.string.point_open_blob_failed, "Could not open image as blob"))
                return@launch
            }
            val mime = fetched?.mimeType?.takeIf { it.startsWith("image/") } ?: "image/png"
            val viewerHtml = PointMediaExportHelper.buildBlobViewerHtml(Base64.encodeToString(bytes, Base64.NO_WRAP), mime)
            val tabId = "blob-tab-${System.currentTimeMillis()}"
            val newTab = PointMediaExportHelper.buildOpenBlobTabState(tabId, state.value.activeProfileId, tab.incognito)
            geckoEngine.offline.prepareOfflineHtml(tabId, viewerHtml)
            state.update { PointMediaExportHelper.applyOpenBlobTabUiState(it, newTab, tabId) }
        }
    }

    fun openPointImageInNewTab(incognito: Boolean) {
        val ctx = state.value.pointImageContext ?: return
        state.update { it.copy(pointImageContext = null) }
        navHooks.createTab(incognito, ctx.imageUrl)
    }

    fun dismissPointImageContext() = state.update { it.copy(pointImageContext = null) }

    fun openLinkContextFromImage(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http://", true) && !clean.startsWith("https://", true)) return
        state.update { st ->
            st.copy(
                pointImageContext = null,
                pointLinkContext = PointLinkContextState(url = clean, text = st.pointImageContext?.alt.orEmpty()),
            )
        }
    }

    fun dismissPointLinkContext() = state.update { it.copy(pointLinkContext = null) }

    fun openPointLinkInCurrentTab(url: String) {
        state.update { it.copy(pointLinkContext = null) }
        navHooks.navigateToUrl(url)
    }

    fun openPointLinkInNewTab(url: String, incognito: Boolean) {
        state.update { it.copy(pointLinkContext = null) }
        navHooks.createTab(incognito, url)
    }

    fun copyPointLink(url: String) {
        geckoEngine.actions.copyToClipboard(appStr(R.string.common_link, "Link"), url)
        state.update {
            it.copy(pointLinkContext = null, statusBanner = appStr(R.string.common_link_copied, "Link copied"))
        }
    }

    fun sharePointLink(title: String, url: String) {
        state.update { it.copy(pointLinkContext = null) }
        geckoEngine.actions.shareLink(title.ifBlank { url }, url)
    }

    fun shareQrBitmap(bitmap: Bitmap, url: String) {
        scope.launch(ioDispatcher) {
            val file = PointMediaExportHelper.buildQrShareFile(appContext.cacheDir, bitmap, ONE_HOUR_MS)
            if (file != null) geckoEngine.actions.shareLocalImage(file, "image/png")
            else state.setStatus(appStr(R.string.point_qr_prepare_failed, "Could not prepare QR code to share"))
        }
    }

    fun saveQrBitmapToDownloads(bitmap: Bitmap, url: String) {
        val isIncognito = state.value.activeTab.incognito
        scope.launch(ioDispatcher) {
            val saved = PointMediaExportHelper.saveQrBitmapFile(repo.downloadsDirectory(), url, bitmap, MAX_QR_HOST)
            if (saved != null) {
                val (filename, dest) = saved
                recordDownloadedQrBitmap(navHooks, state, url, filename, dest, isIncognito)
            } else {
                state.setStatus(appStr(R.string.point_qr_save_failed, "Could not save QR code"))
            }
        }
    }

    fun clearWebPromptIfMatches(promptId: String) {
        if (activeWebPrompt.value?.id == promptId) activeWebPrompt.value = null
    }

    fun dismissActiveWebPrompt() {
        val cur = activeWebPrompt.value ?: return
        activeWebPrompt.value = null
        cur.onDismiss()
    }

    fun completeWebFilePrompt(uris: List<Uri>?) {
        val pending = state.value.pendingWebFilePrompt ?: return
        state.update { it.copy(pendingWebFilePrompt = null) }
        pending.onComplete(uris)
    }

    fun refreshPointImageFromNetwork() {
        val st = state.value
        val ctx = st.pointImageContext?.takeUnless { it.isRefreshingImage } ?: return
        val tab = st.activeTab
        state.update { it.copy(pointImageContext = ctx.copy(isRefreshingImage = true, errorMessage = null)) }
        scope.launch(ioDispatcher) { executePointImageRefresh(ctx, tab) }
    }

    private suspend fun executePointImageRefresh(ctx: PointImageContextState, tab: BrowserTabState) {
        val docUrl = ctx.documentUrl ?: tab.url
        runCatching {
            val fetched = PointMediaExportHelper.fetchFreshPointImageBytes(proxyPort, geckoEngine, ctx, tab, docUrl)
            if (!isPointImageCurrent(tab.id, ctx.contextId)) return
            val bytes = fetched?.takeIf(ByteArray::isNotEmpty)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (bytes != null) BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val mime = bounds.outMimeType?.takeIf { it.startsWith("image/", true) }
            if (bytes == null || mime == null) {
                updateRefreshError(state, ctx.contextId, appStr(R.string.point_redownload_failed, "Could not re-download image."))
                return
            }
            val freshDataUrl = SiteImageCacheCodec.dataUrl(mime, bytes)
            PointMediaExportHelper.pushRefreshedImageToTab(geckoEngine, ctx, tab.id, freshDataUrl)
            applyRefreshedImageState(state, ctx, tab.id, freshDataUrl, bytes.size.toLong())
        }.onFailure { err ->
            if (err is CancellationException) throw err
            updateRefreshError(state, ctx.contextId, appStr(R.string.point_refresh_image_error, "Error refreshing image."))
        }
    }

    private companion object {
        const val FULL_PCT = 100
        const val CAPTURE_PCT = 20
        const val CHECK_CACHE_PCT = 30
        const val REDRAW_PCT = 65
        const val APPLY_LEGACY_PCT = 95
        const val APPLY_PCT = 96
        const val MAX_PREVIEW_BYTES = 2 * 1024 * 1024
        const val SWAP_NATIVE_TIMEOUT_MS = 6_000L
        const val SWAP_LEGACY_TIMEOUT_MS = 4_000L
        const val MAX_NAME_CHARS = 32
        const val MAX_TITLE_ALT = 36
        const val ONE_HOUR_MS = 3_600_000L
        const val MAX_QR_HOST = 28
    }
}

private const val BYTES_PER_KB_INT = 1024

private fun recordDownloadedPointImage(
    navHooks: PointNavigationHooks,
    state: UiStateHolder,
    imageUrl: String,
    format: String,
    file: java.io.File,
    rawSize: Int,
    outSize: Int,
    isIncognito: Boolean,
) {
    navHooks.upsertDownload(
        DownloadTaskEntry(
            id = "dl-img-${System.currentTimeMillis()}",
            filename = file.name,
            sourceUrl = imageUrl,
            localPath = file.absolutePath,
            kind = "image",
            downloadedBytes = file.length(),
            totalBytes = file.length(),
            resumable = false,
            completed = true,
            notificationPrivate = isIncognito,
            summary = appStr(
                R.string.point_compress_ratio_info,
                "%1\$s · %2\$d KB (was %3\$d KB)",
                format,
                outSize / BYTES_PER_KB_INT,
                rawSize / BYTES_PER_KB_INT,
            ),
        ),
    )
    state.update {
        it.copy(
            pointImageContext = null,
            statusBanner = appStr(
                R.string.point_saved_compressed_info,
                "Saved: %1\$s (%2\$d → %3\$d KB)",
                file.name,
                rawSize / BYTES_PER_KB_INT,
                outSize / BYTES_PER_KB_INT,
            ),
        )
    }
}

private fun recordDownloadedQrBitmap(
    navHooks: PointNavigationHooks,
    state: UiStateHolder,
    url: String,
    filename: String,
    dest: java.io.File,
    isIncognito: Boolean,
) {
    navHooks.upsertDownload(
        DownloadTaskEntry(
            id = "dl-qr-${System.currentTimeMillis()}",
            filename = filename,
            sourceUrl = url,
            localPath = dest.absolutePath,
            totalBytes = dest.length(),
            downloadedBytes = dest.length(),
            completed = true,
            notificationPrivate = isIncognito,
            kind = "image",
        ),
    )
    state.setStatus(appStr(R.string.point_qr_saved, "QR code saved to Downloads"))
}

private fun applyRefreshedImageState(
    state: UiStateHolder,
    ctx: PointImageContextState,
    tabId: String,
    freshDataUrl: String,
    sizeBytes: Long,
) {
    val isCurrent = state.value.let { it.activeTabId == tabId && it.pointImageContext?.contextId == ctx.contextId }
    if (!isCurrent) return
    state.update { curState ->
        val cur = curState.pointImageContext ?: return@update curState
        if (cur.contextId != ctx.contextId) return@update curState
        curState.copy(
            pointImageContext = cur.copy(
                isRefreshingImage = false,
                isCachedLocally = false,
                showingTranslated = false,
                originalPreviewUrl = freshDataUrl,
                originalBytes = sizeBytes,
                errorMessage = null,
            ),
            statusBanner = appStr(R.string.point_image_refreshed, "Image refreshed"),
        )
    }
}

private fun updateRefreshError(state: UiStateHolder, contextId: String, message: String) {
    state.update { st ->
        if (st.pointImageContext?.contextId != contextId) st
        else st.copy(pointImageContext = st.pointImageContext.copy(isRefreshingImage = false, errorMessage = message))
    }
}
