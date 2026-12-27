package app.mbrowser.viewmodel

import android.net.Uri
import android.os.SystemClock
import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.DomBlockInput
import app.mbrowser.engine.translation.ImageJobInput
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.PageTranslationPipelines
import app.mbrowser.engine.translation.TranslationBlock
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationEngine
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.engine.translation.TranslationReply
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.engine.translation.TranslationSourceKind
import app.mbrowser.engine.translation.TranslationSourceRef
import app.mbrowser.engine.translation.TranslationStage
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.TranslatedBlockResultDto
import app.mbrowser.rust.withinImageBudget
import app.mbrowser.rust.withoutPrivatePayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Coordinates 3-mode webpage translation, dynamic scroll text/image discovery,
 * and toggle-original DOM commands.
 */

internal object WebPageTranslationDispatchHelpers {
    fun reportInitialExtractionCounts(
        updateTranslationProgress: (BrowserTabState, (TranslationProgressState) -> TranslationProgressState) -> Unit,
        tab: BrowserTabState, blocksCount: Int, imagesCount: Int,
    ) {
        updateTranslationProgress(tab) {
            it.copy(
                stage = if (blocksCount > 0) TranslationStage.TRANSLATING else TranslationStage.OCR,
                totalTextBlocks = blocksCount,
                totalImages = imagesCount,
                currentDetail = buildString {
                    if (blocksCount > 0) append(appStr(R.string.web_tr_text_blocks_count, "Text blocks: %1\$d", blocksCount))
                    if (blocksCount > 0 && imagesCount > 0) append(" · ")
                    if (imagesCount > 0) append(appStr(R.string.web_tr_images_count, "Images: %1\$d", imagesCount))
                },
            )
        }
    }

    fun handleEmptyExtraction(
        settings: TranslationSettings,
        geckoEngine: MBrowserGeckoEngine,
        finishPageTranslation: (BrowserTabState, String?, String?, TranslationStage) -> Unit,
        enablePageImageWatch: (String, JSONArray?) -> Unit,
        tab: BrowserTabState, mode: TranslationMode, textEngine: TranslationEngineKind, images: JSONArray?,
    ) {
        val watchText = settings.effectivePipelineMode() != TranslationPipelineMode.CUSTOM ||
            textEngine != TranslationEngineKind.LEGACY
        val watchImages = mode != TranslationMode.MODE_A_TEXT_CHUNKS
        if (watchText || watchImages) {
            finishPageTranslation(
                tab,
                appStr(R.string.web_tr_waiting_content, "Translation active · waiting for page content"),
                null,
                TranslationStage.WAITING,
            )
            if (watchText) {
                geckoEngine.sendTabCommand("watchTextTranslation", tab.id) {
                    put("enabled", true)
                    put("initial", JSONArray())
                }
            }
            if (watchImages) enablePageImageWatch(tab.id, images)
        } else {
            finishPageTranslation(
                tab,
                null,
                appStr(R.string.web_tr_no_content_found, "No translatable content found on page."),
                TranslationStage.FAILED,
            )
        }
    }

    fun registerInitialImageQueue(
        captureHelper: WebImageCaptureHelper,
        tab: BrowserTabState,
        documentId: String,
        documentUrl: String,
        images: JSONArray?,
        totalImagesCount: Int,
    ) {
        if (totalImagesCount <= 0 || images == null) {
            captureHelper.emitImageStatuses(tab, documentId, documentUrl, emptyList(), clearAll = true)
            return
        }
        val initialStatuses = WebPageTranslationHelpers.buildInitialImageStatuses(images, totalImagesCount)
        captureHelper.emitImageStatuses(tab, documentId, documentUrl, initialStatuses, clearAll = true)
    }

    fun finishPageTranslation(
        state: UiStateHolder,
        persistence: ProfilePersistencePort,
        markActivity: () -> Unit,
        tab: BrowserTabState,
        error: String? = null,
        banner: String? = null,
        logs: List<AiRequestTelemetryDto> = emptyList(),
        stage: TranslationStage = TranslationStage.READY,
    ) {
        markActivity()
        state.update { WebPageTranslationHelpers.applyFinishedTranslationUiState(it, tab, error, banner, logs, stage) }
        if (logs.isNotEmpty() && state.value.activeProfileId == tab.profileId) persistence.persistActiveProfile()
    }

    suspend fun setPageTranslationStage(state: UiStateHolder, tab: BrowserTabState, stage: TranslationStage) {
        currentCoroutineContext().ensureActive()
        state.update { st ->
            if (st.isTranslating && st.activeTabId == tab.id && st.activeProfileId == tab.profileId) {
                st.copy(translationStage = stage, translationProgress = st.translationProgress.copy(stage = stage))
            } else {
                st
            }
        }
    }

    fun updateTranslationProgress(
        state: UiStateHolder,
        tab: BrowserTabState,
        allowWhenIdle: Boolean = false,
        transform: (TranslationProgressState) -> TranslationProgressState,
    ) {
        state.update { st ->
            if (st.activeTabId != tab.id || st.activeProfileId != tab.profileId) return@update st
            if (!allowWhenIdle && !st.isTranslating && !st.translationProgress.active) return@update st
            val next = transform(st.translationProgress)
            st.copy(translationStage = next.stage, translationProgress = next)
        }
    }

    suspend fun applyWebTranslation(
        geckoEngine: MBrowserGeckoEngine,
        timeoutMs: Long,
        tabId: String,
        documentId: String,
        documentUrl: String,
        source: Map<String, String>,
        batch: List<TranslatedBlockResultDto>,
    ) {
        currentCoroutineContext().ensureActive()
        val items = JSONArray(
            batch.map {
                JSONObject().put("id", it.id).put("sourceText", source.getValue(it.id)).put("translatedText", it.translatedText)
            },
        )
        geckoEngine.requestTabCommand("applyTextTranslations", tabId, timeoutMs = timeoutMs) {
            put("documentId", documentId)
            put("documentUrl", documentUrl)
            put("items", items)
        }
    }
}
