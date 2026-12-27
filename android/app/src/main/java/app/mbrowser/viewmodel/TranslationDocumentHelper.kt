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

internal object TranslationDocumentHelper {
    private const val MIN_PDF_RASTER_PX = 24
    private const val RASTER_OVERLAP_THRESHOLD = 0.45f
    private const val MAX_DOC_PARALLEL = 4

    suspend fun translatePdfRegions(
        state: UiStateHolder,
        aiModels: AiModelsCoordinator,
        pageTranslationCache: PageTranslationCache,
        translationEngine: TranslationEngine,
        captureHelper: WebImageCaptureHelper,
        saveTranslationLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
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
            recognizePdfRasterAreas(captureHelper, tab, bitmap, layer, settings, documentId, native)
        } else {
            emptyList()
        }
        val nativeTranslations = translateDocumentBlocks(
            state, aiModels, pageTranslationCache, translationEngine, saveTranslationLogs,
            tab, native.map { it.block }, settings,
        )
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
        captureHelper: WebImageCaptureHelper,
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


    suspend fun translateDocumentBlocks(
        state: UiStateHolder,
        aiModels: AiModelsCoordinator,
        pageTranslationCache: PageTranslationCache,
        translationEngine: TranslationEngine,
        saveTranslationLogs: (BrowserTabState, List<AiRequestTelemetryDto>) -> Unit,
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

}

internal data class QuickSnippetTranslation(
    val text: String,
    val fromCache: Boolean,
)
