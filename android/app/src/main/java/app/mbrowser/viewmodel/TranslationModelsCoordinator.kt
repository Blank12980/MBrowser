package app.mbrowser.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfPageTextLayer
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.MlKitTranslation
import app.mbrowser.engine.translation.ModelDownloads
import app.mbrowser.engine.translation.ModelTransferPhase
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.PdfPageTranslation
import app.mbrowser.engine.translation.SeriesGlossaryCache
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.composeTranslationImage
import app.mbrowser.engine.translation.decodeOcrBitmap
import app.mbrowser.engine.translation.imagePixelBounds
import app.mbrowser.engine.translation.intersectionFraction
import app.mbrowser.engine.translation.nativeTranslationRegions
import app.mbrowser.engine.translation.translatePackagedDocument as engineTranslatePackagedDocument
import app.mbrowser.engine.translation.exportTranslatedPdf as engineExportTranslatedPdf
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TranslatedBlockResultDto
import app.mbrowser.rust.translateChunks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.util.Locale
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Coordinates local & MLKit translation model management, packaged document/PDF/photo/comic
 * translation, and quick snippet translation.
 */
class TranslationModelsCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val logger: AppEventLogger,
    private val proxyPort: ProxyResolutionPort,
    private val aiModels: AiModelsCoordinator,
    private val pageTranslationCache: PageTranslationCache,
    val translationModels: TranslationModelStore,
    internal val translationEngine: TranslationEngine,
    internal val seriesGlossaryCache: SeriesGlossaryCache,
    private val captureHelper: WebImageCaptureHelper,
    private val abortWebTranslation: () -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _modelImports = MutableStateFlow<Map<String, ModelTransferProgress>>(emptyMap())
    val modelImports = _modelImports.asStateFlow()
    val modelDownloads = ModelDownloads.active
    val hasModelDownloads = modelDownloads.mapState { it.isNotEmpty() }
    val modelCatalogRevision = ModelDownloads.revision
    private val localModelJobs = mutableMapOf<String, Job>()
    val localLlms: LocalLlmCoordinator = LocalLlmCoordinator(
        appContext = appContext,
        state = state,
        logger = logger,
        proxyPort = proxyPort,
        translationModels = translationModels,
        scope = scope,
        ioDispatcher = ioDispatcher,
    )

    val offlineAgentPack: TranslationModelPackage
        get() = translationModels.packages.single { it.id == OFFLINE_AGENT_ID }

    fun isOfflineAgentInstalled(): Boolean = translationModels.installed(offlineAgentPack)

    internal fun offlineAgentModelFile(): File? {
        val directory = translationModels.installedPath(OFFLINE_AGENT_ID) ?: return null
        return File(directory, offlineAgentPack.files.single().name)
    }

    internal fun saveTranslationLogs(tab: BrowserTabState, logs: List<AiRequestTelemetryDto>) {
        if (logs.isEmpty()) return
        state.update { current ->
            if (current.activeProfileId != tab.profileId) {
                current
            } else {
                AiModelsCoordinator.appendLogsToState(current, logs, tab.incognito)
            }
        }
        if (!tab.incognito && state.value.activeProfileId == tab.profileId) persistence.persistActiveProfile()
    }

    fun updateTranslationSettings(settings: TranslationSettings) {
        abortWebTranslation()
        state.update { it.copy(translationSettings = settings) }
        persistence.persistActiveProfile()
    }

    fun setTranslationPipelineMode(pipelineMode: TranslationPipelineMode) {
        val cur = state.value.translationSettings
        val next = when (pipelineMode) {
            TranslationPipelineMode.HYBRID -> cur.copy(pipelineMode = TranslationPipelineMode.HYBRID, offlineOnly = false)
            TranslationPipelineMode.OFFLINE -> cur.copy(pipelineMode = TranslationPipelineMode.OFFLINE, offlineOnly = true)
            TranslationPipelineMode.CUSTOM -> cur.copy(pipelineMode = TranslationPipelineMode.CUSTOM)
        }
        updateTranslationSettings(next)
    }

    fun downloadRecommendedTranslationBundle() {
        val ids = translationModels.recommendedCorePackageIds()
        var started = 0
        for (id in ids) {
            val pack = translationModels.packages.firstOrNull { it.id == id } ?: continue
            if (!translationModels.installed(pack) && !isModelBusy(id)) {
                downloadTranslationModel(id)
                started++
            }
        }
        if (started > 0) {
            logger.notifyStatus(appStr(R.string.tr_downloading_base_pack, "Downloading base translation pack (%1\$d pkgs)…", started))
        } else {
            logger.notifyStatus(
                appStr(R.string.tr_base_pack_already_installed, "Base pack for fast translation is already installed"),
            )
        }
    }

    fun clearSeriesGlossaries() {
        scope.launch(ioDispatcher) {
            seriesGlossaryCache.clearAll()
            logger.notifyStatus(appStr(R.string.tr_glossaries_cleared, "Series name & term glossaries cleared"))
        }
    }

    private fun isModelBusy(packageId: String): Boolean =
        packageId in localModelJobs || packageId in modelDownloads.value

    fun downloadTranslationModel(packageId: String) {
        if (isModelBusy(packageId)) return
        val store = translationModels
        val pack = store.packages.firstOrNull { it.id == packageId } ?: return
        val profile = state.value
        val urls = pack.archiveUrl?.let(::listOf) ?: pack.files.map { it.url }
        ModelDownloads.start(
            appContext,
            ModelTransferProgress(
                pack.id,
                pack.displayTitle,
                ModelTransferPhase.CONNECTING,
                totalBytes = pack.bytes,
                totalFiles = pack.files.size,
            ),
        ) { onProgress ->
            val options = urls.distinct().associateWith { proxyPort.modelTransferOptions(it, profile) }
            store.downloadDetailed(pack.id, options::getValue, onProgress)
        }
    }

    fun importTranslationModelZip(packageId: String, uri: Uri) = importModelFile(packageId, uri, archive = true)

    fun importOfflineAgentWeights(uri: Uri) = importModelFile(OFFLINE_AGENT_ID, uri, archive = false)

    private fun importModelFile(packageId: String, uri: Uri, archive: Boolean) {
        val pack = translationModels.packages.firstOrNull { it.id == packageId } ?: return
        runLocalModelOperation(packageId, appStr(R.string.tr_model_import_failed, "Could not import model")) {
            _modelImports.update {
                it + (packageId to ModelTransferProgress(
                    pack.id,
                    pack.displayTitle,
                    if (archive) ModelTransferPhase.EXTRACTING else ModelTransferPhase.VERIFYING,
                    totalBytes = pack.bytes,
                    totalFiles = 1,
                    isImport = true,
                ))
            }
            withContext(ioDispatcher) {
                val stream = checkNotNull(appContext.contentResolver.openInputStream(uri)) {
                    appStr(R.string.tr_model_file_open_failed, "Could not open model file")
                }
                stream.use {
                    val publish: (ModelTransferProgress) -> Unit = { progress ->
                        _modelImports.update { transfers -> transfers + (packageId to progress) }
                    }
                    if (archive) translationModels.importZipDetailed(pack.id, it, publish)
                    else translationModels.importSingleFileDetailed(pack.id, it, publish)
                }
            }
            logger.notifyStatus(appStr(R.string.tr_model_imported_named, "Model imported: %1\$s", pack.displayTitle))
        }
    }

    fun deleteTranslationModel(packageId: String) {
        if (packageId == OFFLINE_AGENT_ID && state.value.isAgentBusy && state.value.agentSelectedModelId == OFFLINE_AGENT_ID) return
        val pack = translationModels.packages.firstOrNull { it.id == packageId } ?: return
        runLocalModelOperation(packageId, appStr(R.string.tr_model_delete_failed, "Could not delete model package")) {
            translationModels.delete(pack.id)
            logger.notifyStatus(appStr(R.string.tr_model_deleted_named, "Model deleted: %1\$s", pack.displayTitle))
        }
    }

    fun downloadMlKitLanguage(code: String, displayName: String) {
        val packageId = "mlkit:$code"
        if (isModelBusy(packageId)) return
        val wifiOnly = state.value.translationSettings.mlKitWifiOnly
        ModelDownloads.start(
            appContext,
            ModelTransferProgress(
                packageId,
                appStr(R.string.tr_mlkit_lang_label, "Google ML Kit language · %1\$s", displayName),
                ModelTransferPhase.DOWNLOADING,
                indeterminate = true,
            ),
        ) {
            MlKitTranslation.download(code, wifiOnly)
        }
    }

    fun deleteMlKitLanguage(code: String, displayName: String) {
        runLocalModelOperation("mlkit:$code", appStr(R.string.tr_mlkit_delete_failed, "Could not delete language pack")) {
            MlKitTranslation.delete(code)
            logger.notifyStatus(appStr(R.string.tr_mlkit_deleted_named, "Language pack deleted: %1\$s", displayName))
        }
    }

    fun pauseModelTransfer(packageId: String) {
        if (packageId in _modelImports.value) {
            localModelJobs[packageId]?.cancel()
            logger.notifyStatus(appStr(R.string.tr_model_import_stopped, "Model import stopped"))
        } else {
            ModelDownloads.pause(packageId)
            logger.notifyStatus(appStr(R.string.tr_model_download_paused, "Model download paused"))
        }
    }

    private fun runLocalModelOperation(packageId: String, errorMessage: String, action: suspend () -> Unit) {
        if (isModelBusy(packageId)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runCatching { action() }.onFailure { failure ->
                    if (failure is CancellationException) throw failure
                    logger.notifyStatus(failure.message ?: errorMessage)
                }
            } finally {
                _modelImports.update { it - packageId }
                localModelJobs.remove(packageId)
                ModelDownloads.catalogChanged()
            }
        }
        localModelJobs[packageId] = job
        job.start()
    }

    suspend fun testTranslationApi(settings: TranslationSettings): String = withContext(ioDispatcher) {
        val model = checkNotNull(aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first) {
            appStr(R.string.tr_add_llm_hint, "Add an LLM in AI Models")
        }
        val tab = state.value.activeTab
        val scope = pageTranslationCache.pageKey(
            tab.profileId,
            "translation-test",
            "translation-test",
            "ru",
            tab.id.takeIf { tab.incognito },
        )
        translationEngine.translate(
            listOf(TranslationBlock("test", "Good morning!", "en")),
            "ru",
            TranslationEngineKind.LLM,
            settings.copy(sourceLanguage = "en"),
            scope,
            AiModelsCoordinator.resolvedToDtoJson(model),
            useCache = false,
        ).blocks.single().translatedText
    }

    internal suspend fun <T> translationResult(block: suspend () -> T): Result<T> =
        runCatching { block() }.recoverCatching { failure ->
            when (failure) {
                is CancellationException -> throw failure
                is OutOfMemoryError -> {
                    OfflineMlRuntimePool.evictHeavyOnMemoryPressure()
                    throw IllegalStateException(appStr(R.string.tr_model_oom, "Not enough memory for translation model"), failure)
                }
                else -> throw failure
            }
        }

    suspend fun translatePhoto(bitmap: Bitmap): Result<Bitmap> = translateRaster(bitmap, allowNoText = false)

    suspend fun translateComicPage(bitmap: Bitmap): Result<Bitmap> = translateRaster(bitmap, allowNoText = true)

    private suspend fun translateRaster(bitmap: Bitmap, allowNoText: Boolean): Result<Bitmap> = withContext(ioDispatcher) {
        translationResult {
            val st = state.value
            val settings = st.translationSettings
            val tab = st.activeTab
            val engine = settings.engine(true).let { if (it == TranslationEngineKind.LEGACY) TranslationEngineKind.LLM else it }
            translateRasterWithEngine(bitmap, tab, tab.targetLanguage, engine, settings, allowNoText)
        }
    }

    internal suspend fun translateRasterWithEngine(
        bitmap: Bitmap,
        tab: BrowserTabState,
        language: String,
        engine: TranslationEngineKind,
        settings: TranslationSettings,
        allowNoText: Boolean,
        useCache: Boolean = true,
    ): Bitmap {
        val regions = captureHelper.recognizeTranslationBitmap(bitmap, "photo", tab, settings)
        if (regions.isEmpty() && allowNoText) return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        check(regions.isNotEmpty()) { appStr(R.string.tr_no_image_text_to_translate, "No translatable text found on image") }
        val scope = pageTranslationCache.imageScope(tab.profileId, language, tab.id.takeIf { tab.incognito })
        val model = aiModels.resolveImageTextLlm(settings)
        val effectiveSettings = settings.copy(modelId = settings.effectiveMarianModelId(images = true))
        val result = translationEngine.translate(
            regions.map { it.block },
            language,
            engine,
            effectiveSettings,
            scope,
            model?.let(AiModelsCoordinator::resolvedToDtoJson),
            useCache = useCache,
            onLogs = { saveTranslationLogs(tab, it) },
        )
        currentCoroutineContext().ensureActive()
        check(state.value.activeProfileId == tab.profileId) { appStr(R.string.tr_profile_changed, "Profile changed") }
        return composeTranslationImage(
            bitmap,
            regions,
            result.blocks.associate { it.id to it.translatedText },
            settings.retouch,
            translationModels.installedPath("lama"),
            migan = translationModels.installedMiganPath(),
        )
    }

    suspend fun translatePackagedDocument(source: LocalDocumentSource): Result<File> = withContext(ioDispatcher) {
        translationResult {
            val tab = state.value.activeTab
            val directory = File(appContext.cacheDir, "translation-documents").apply { mkdirs() }
            val destination = File.createTempFile("translated-", ".${source.extension}", directory)
            var finished = false
            try {
                val settings = state.value.translationSettings
                engineTranslatePackagedDocument(
                    appContext,
                    source,
                    destination,
                    translateImage = { extension, bytes -> translateDocumentImage(tab, settings, extension, bytes) },
                ) {
                    translateDocumentBlocks(tab, it)
                }
                ensureActive()
                finished = true
                destination
            } finally {
                if (!finished) destination.delete()
            }
        }
    }

    private suspend fun translateDocumentImage(
        tab: BrowserTabState,
        settings: TranslationSettings,
        extension: String,
        bytes: ByteArray,
    ): ByteArray? {
        val engine = settings.engine(true)
        if (engine == TranslationEngineKind.LEGACY) return null
        val original = decodeOcrBitmap(bytes, DOC_IMAGE_MAX_DIM) ?: return null
        val translated = try {
            translateRasterWithEngine(original, tab, tab.targetLanguage, engine, settings, allowNoText = true)
        } finally {
            original.recycle()
        }
        try {
            val format = when (extension) {
                "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
                "webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                else -> Bitmap.CompressFormat.PNG
            }
            return ByteArrayOutputStream().use { stream ->
                check(translated.compress(format, DOC_IMAGE_QUALITY, stream)) {
                    appStr(R.string.tr_save_illustration_failed, "Could not save illustration")
                }
                stream.toByteArray()
            }
        } finally {
            translated.recycle()
        }
    }

    suspend fun translatePdfPage(bitmap: Bitmap, layer: PdfPageTextLayer): Result<Bitmap> = withContext(ioDispatcher) {
        translationResult {
            val st = state.value
            val translated = translatePdfRegions(st.activeTab, bitmap, layer, st.translationSettings)
            composeTranslationImage(
                bitmap,
                translated.all,
                translated.texts,
                st.translationSettings.retouch,
                translationModels.installedPath("lama"),
            )
        }
    }

    private suspend fun translatePdfRegions(
        tab: BrowserTabState,
        bitmap: Bitmap?,
        layer: PdfPageTextLayer,
        settings: TranslationSettings,
        documentId: String = tab.id,
    ): PdfPageTranslation {
        check(state.value.activeProfileId == tab.profileId) { appStr(R.string.tr_profile_changed, "Profile changed") }
        val native = layer.nativeTranslationRegions(documentId)
        val imageEngine = settings.engine(true)
        val raster = if (bitmap != null && (native.isEmpty() || layer.hasRaster)) {
            recognizePdfRasterAreas(tab, bitmap, layer, settings, documentId, native)
        } else {
            emptyList()
        }
        val nativeTranslations = translateDocumentBlocks(tab, native.map { it.block }, settings)
        val imageTranslations = if (raster.isNotEmpty()) {
            val model = aiModels.resolveImageTextLlm(settings)
            val effectiveSettings = settings.copy(modelId = settings.effectiveMarianModelId(images = true))
            val key = pageTranslationCache.imageScope(tab.profileId, tab.targetLanguage, tab.id.takeIf { tab.incognito })
            val engine = if (imageEngine == TranslationEngineKind.LEGACY) TranslationEngineKind.LLM else imageEngine
            translationEngine.translate(
                raster.map { it.block },
                tab.targetLanguage,
                engine,
                effectiveSettings,
                key,
                model?.let(AiModelsCoordinator::resolvedToDtoJson),
                onLogs = { saveTranslationLogs(tab, it) },
            ).blocks
        } else {
            emptyList()
        }
        return PdfPageTranslation(native, raster, (nativeTranslations + imageTranslations).associate { it.id to it.translatedText })
    }

    private suspend fun recognizePdfRasterAreas(
        tab: BrowserTabState,
        bitmap: Bitmap,
        layer: PdfPageTextLayer,
        settings: TranslationSettings,
        documentId: String,
        native: List<app.mbrowser.engine.translation.ImageTextRegion>,
    ): List<app.mbrowser.engine.translation.ImageTextRegion> {
        val candidates = layer.rasterAreas.ifEmpty { listOf(NormalizedRect(0f, 0f, 1f, 1f)) }
        val recognized = mutableListOf<app.mbrowser.engine.translation.ImageTextRegion>()
        for ((index, area) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val sampled = imagePixelBounds(bitmap, area)
            if (sampled.width() < MIN_PDF_RASTER_PX || sampled.height() < MIN_PDF_RASTER_PX) continue
            val tile = Bitmap.createBitmap(bitmap, sampled.left, sampled.top, sampled.width(), sampled.height())
            try {
                val crop = NormalizedRect(
                    sampled.left.toFloat() / bitmap.width,
                    sampled.top.toFloat() / bitmap.height,
                    sampled.right.toFloat() / bitmap.width,
                    sampled.bottom.toFloat() / bitmap.height,
                )
                appendUniqueRasterRegions(
                    recognized = recognized,
                    detected = captureHelper.recognizeTranslationBitmap(tile, "pdf-raster-$index", tab, settings),
                    crop = crop,
                    documentId = documentId,
                    pageIndex = layer.pageIndex.toString(),
                    sourceName = "image-$index",
                    native = native,
                )
            } finally {
                if (tile !== bitmap) tile.recycle()
            }
        }
        return recognized.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
    }

    private fun appendUniqueRasterRegions(
        recognized: MutableList<app.mbrowser.engine.translation.ImageTextRegion>,
        detected: List<app.mbrowser.engine.translation.ImageTextRegion>,
        crop: NormalizedRect,
        documentId: String,
        pageIndex: String,
        sourceName: String,
        native: List<app.mbrowser.engine.translation.ImageTextRegion>,
    ) {
        for (region in detected) {
            val mapped = region.inPage(crop).atSource(documentId, pageIndex, sourceName)
            val overlapsNative = native.any { intersectionFraction(it.bounds, mapped.bounds) > RASTER_OVERLAP_THRESHOLD }
            val duplicatesRecognized = recognized.any {
                it.block.text == mapped.block.text && intersectionFraction(it.bounds, mapped.bounds) > RASTER_OVERLAP_THRESHOLD
            }
            if (!overlapsNative && !duplicatesRecognized) {
                recognized += mapped
            }
        }
    }

    suspend fun exportTranslatedPdf(
        source: LocalDocumentSource,
        password: String?,
        raster: Boolean,
        destination: Uri,
    ): Result<Unit> = withContext(ioDispatcher) {
        translationResult {
            val st = state.value
            val tab = st.activeTab
            val temp = File.createTempFile("translated-pdf-", ".pdf", appContext.cacheDir)
            try {
                engineExportTranslatedPdf(
                    appContext,
                    source,
                    password,
                    temp,
                    raster,
                    retouch = st.translationSettings.retouch,
                    lama = translationModels.installedPath("lama"),
                    translate = { bitmap, layer ->
                        val docId = source.path ?: source.uri?.toString() ?: source.name
                        translatePdfRegions(tab, bitmap, layer, st.translationSettings, docId)
                    },
                )
                ensureActive()
                check(state.value.activeProfileId == tab.profileId) { appStr(R.string.tr_profile_changed, "Profile changed") }
                checkNotNull(appContext.contentResolver.openOutputStream(destination)).use { output ->
                    temp.inputStream().use { input -> input.copyTo(output) }
                    Unit
                }
            } finally {
                temp.delete()
            }
        }
    }

    private suspend fun translateDocumentBlocks(
        tab: BrowserTabState,
        blocks: List<TranslationBlock>,
        settings: TranslationSettings = state.value.translationSettings,
    ): List<TranslatedBlockResultDto> {
        val st = state.value
        check(st.activeProfileId == tab.profileId) { appStr(R.string.tr_profile_changed, "Profile changed") }
        val engine = settings.engine(false).let { if (it == TranslationEngineKind.LEGACY) TranslationEngineKind.LLM else it }
        val scope = pageTranslationCache.pageKey(
            tab.profileId, "translation-document", "translation-document", tab.targetLanguage, tab.id.takeIf { tab.incognito },
        )
        val model = aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
        return translationEngine.translate(
            blocks = blocks,
            target = tab.targetLanguage,
            kind = engine,
            settings = settings,
            scope = scope,
            modelJson = model?.let(AiModelsCoordinator::resolvedToDtoJson),
            maxParallelRequests = st.concurrencySettings.maxParallelAiRequests.coerceIn(1, MAX_DOC_PARALLEL),
            onLogs = { saveTranslationLogs(tab, it) },
        ).blocks
    }

    suspend fun translateSnippetQuick(text: String, targetLanguage: String? = null): Result<String> =
        translateSnippetQuick(text, useCache = true, targetLanguage = targetLanguage)

    suspend fun translateSnippetQuick(
        text: String,
        useCache: Boolean,
        targetLanguage: String? = null,
    ): Result<String> = translateSnippetQuickDetailed(text, useCache, targetLanguage).map { it.text }

    internal suspend fun translateSnippetQuickDetailed(
        text: String,
        useCache: Boolean,
        targetLanguage: String? = null,
        storeCache: Boolean = true,
    ): Result<QuickSnippetTranslation> = withContext(ioDispatcher) {
        val st = state.value
        val settings = st.translationSettings
        val engine = settings.engine(false)
        val tab = st.activeTab
        val effectiveTarget = targetLanguage?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: tab.targetLanguage.ifBlank { "ru" }
        if (engine != TranslationEngineKind.LEGACY) {
            return@withContext translateNonLegacyQuickSnippet(text, effectiveTarget, engine, settings, tab, useCache, storeCache)
        }
        return@withContext translateLegacyQuickSnippet(text, effectiveTarget, st, tab)
    }

    private suspend fun translateNonLegacyQuickSnippet(
        text: String,
        effectiveTarget: String,
        engine: TranslationEngineKind,
        settings: TranslationSettings,
        tab: BrowserTabState,
        useCache: Boolean,
        storeCache: Boolean,
    ): Result<QuickSnippetTranslation> = translationResult {
        val clean = text.trim().takeIf(String::isNotEmpty)
            ?: error(appStr(R.string.tr_empty_fragment, "Empty fragment"))
        val cache = pageTranslationCache.pageKey(
            tab.profileId,
            "translation-selection",
            "selection",
            effectiveTarget,
            tab.id.takeIf { tab.incognito },
        )
        val model = aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION).first
        val reply = translationEngine.translate(
            listOf(TranslationBlock("selection", clean)),
            effectiveTarget,
            engine,
            settings,
            cache,
            model?.let(AiModelsCoordinator::resolvedToDtoJson),
            useCache = useCache,
            storeCache = storeCache,
            onLogs = { saveTranslationLogs(tab, it) },
        )
        QuickSnippetTranslation(
            text = reply.blocks.single().translatedText,
            fromCache = useCache && reply.allFromCache,
        )
    }

    private suspend fun translateLegacyQuickSnippet(
        text: String,
        effectiveTarget: String,
        st: MBrowserUiState,
        tab: BrowserTabState,
    ): Result<QuickSnippetTranslation> = translationResult {
        val clean = text.trim()
        check(clean.isNotEmpty()) { appStr(R.string.tr_empty_fragment, "Empty fragment") }
        val (llm, fallback) = aiModels.resolveFeatureModels(AiRoutingFeature.TEXT_TRANSLATION)
        val (decision, _) = aiModels.resolveFeatureModels(AiRoutingFeature.DECISION_GATE)
        checkNotNull(llm) { appStr(R.string.point_add_llm_model, "Add an LLM model in AI Models") }
        val cfg = st.concurrencySettings
        val toDto = AiModelsCoordinator::resolvedToDtoJson
        val payload = """
            {
              "blocks": [{"id": "ocr-0", "text": ${RustBridge.json.encodeToString(clean)}}],
              "targetLanguage": ${RustBridge.json.encodeToString(effectiveTarget)},
              "primaryModel": ${toDto(llm)},
              "fallbackModel": ${if (cfg.enableFallbackModel && fallback != null) toDto(fallback) else "null"},
              "decisionModel": ${decision?.let(toDto) ?: "null"},
              "useDecisionGate": ${cfg.enableDecisionModelOptimization},
              "minChars": ${cfg.textChunkMinChars},
              "maxChars": ${cfg.textChunkMaxChars},
              "maxParallel": 1,
              "maxRetries": ${cfg.maxRetries}
            }
        """.trimIndent()
        val resp = RustBridge.translateChunks(payload)
        if (resp.logs.isNotEmpty()) saveTranslationLogs(tab, resp.logs)
        val translated = resp.blocks.firstOrNull()?.translatedText?.takeIf { it.isNotBlank() }
            ?: error(appStr(R.string.point_snippet_translate_failed, "Could not translate fragment"))
        QuickSnippetTranslation(text = translated, fromCache = false)
    }

    private companion object {
        const val DOC_IMAGE_MAX_DIM = 2000
        const val DOC_IMAGE_QUALITY = 94
        const val MIN_PDF_RASTER_PX = 22
        const val RASTER_OVERLAP_THRESHOLD = 0.65f
        const val MAX_DOC_PARALLEL = 8
    }
}

internal data class QuickSnippetTranslation(
    val text: String,
    val fromCache: Boolean,
)
