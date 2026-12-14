@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

private const val MS_PER_SECOND = 1000.0
private const val PROGRESS_TICK_MS = 250L

@Composable
internal fun TranslatorProgressBody(
    state: MBrowserUiState,
    translationProgressFlow: StateFlow<TranslationProgressState>,
    selectedLangLabel: String,
) {
    val c = MBrowserColors
    val prog by translationProgressFlow.collectAsStateWithLifecycle()
    var elapsedMs by remember(prog.startedAtMs) {
        mutableLongStateOf(
            if (prog.startedAtMs > 0L) (SystemClock.elapsedRealtime() - prog.startedAtMs).coerceAtLeast(0L) else 0L,
        )
    }
    LaunchedEffect(prog.startedAtMs, state.isTranslating) {
        while (state.isTranslating) {
            elapsedMs = if (prog.startedAtMs > 0L) {
                (SystemClock.elapsedRealtime() - prog.startedAtMs).coerceAtLeast(0L)
            } else {
                0L
            }
            delay(PROGRESS_TICK_MS)
        }
    }
    val elapsedSec = String.format(LocalLocale.current.platformLocale, "%.1f", elapsedMs / MS_PER_SECOND)
    val elapsedStr = stringResource(R.string.tr_elapsed_sec, elapsedSec)
    val totalWorkers = prog.activeTextWorkers + prog.activeImageWorkers

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.pt_lang_arrow, selectedLangLabel),
            style = MaterialTheme.typography.titleMedium,
            color = c.ink,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                elapsedStr,
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = c.inkSecondary,
            )
            StatusTag(
                text = if (prog.overallFraction != null) "${prog.percent}%" else stringResource(R.string.tr_prep_label),
                tone = SemanticTone.NEUTRAL,
            )
        }
    }
    MBrowserProgressBar(progress = prog.overallFraction, height = 8.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceQuiet)
            .border(1.dp, c.divider, RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(state.translationStage?.label ?: prog.stage.label, style = MaterialTheme.typography.titleSmall, color = c.ink)
        if (prog.currentDetail.isNotBlank()) {
            Text(prog.currentDetail, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (prog.engineLabel.isNotBlank()) StatusTag(text = prog.engineLabel, tone = SemanticTone.NEUTRAL)
            if (prog.imageEngineLabel.isNotBlank()) StatusTag(text = prog.imageEngineLabel, tone = SemanticTone.NEUTRAL)
            if (totalWorkers > 0) {
                StatusTag(
                    text = stringResource(R.string.tr_workers_count, totalWorkers),
                    tone = SemanticTone.POSITIVE,
                )
            }
        }
        if (prog.totalTextBlocks > 0) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.tr_text_blocks_prog,
                        prog.completedTextBlocks,
                        prog.totalTextBlocks,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.ink,
                )
                val batchNote = buildString {
                    if (prog.totalTextBatches > 0) {
                        append(
                            stringResource(
                                R.string.tr_batches_prog,
                                prog.completedTextBatches,
                                prog.totalTextBatches,
                            ),
                        )
                    }
                    if (prog.cachedTextBlocks > 0) {
                        if (isNotEmpty()) append(" · ")
                        append(stringResource(R.string.tr_cache_count, prog.cachedTextBlocks))
                    }
                }
                if (batchNote.isNotBlank()) {
                    Text(
                        text = batchNote,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = c.inkSecondary,
                    )
                }
            }
            MBrowserProgressBar(progress = prog.textFraction, height = 5.dp)
        }
        if (prog.totalImages > 0) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.tr_images_prog, prog.completedImages, prog.totalImages),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.ink,
                )
                Text(
                    text = stringResource(
                        R.string.tr_images_queue_detail,
                        prog.activeImageWorkers,
                        prog.queuedImages,
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = c.inkSecondary,
                )
            }
            MBrowserProgressBar(progress = prog.imageFraction, height = 5.dp)
            val extraImgDetails = buildList {
                if (prog.cachedImages > 0) add(stringResource(R.string.tr_from_cache_count, prog.cachedImages))
                if (prog.noTextImages > 0) add(stringResource(R.string.tr_no_text_count, prog.noTextImages))
                if (prog.failedImages > 0) add(stringResource(R.string.tr_failed_count, prog.failedImages))
            }
            if (extraImgDetails.isNotEmpty()) {
                Text(
                    extraImgDetails.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (prog.failedImages > 0) c.warning else c.inkSecondary,
                )
            }
        }
    }
}

@Composable
internal fun TranslatorCustomPipelineSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    selectedMode: TranslationMode,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    MBrowserRuleList {
        MBrowserToggleRow(
            title = stringResource(R.string.tr_full_offline_title),
            subtitle = stringResource(R.string.tr_full_offline_sub),
            checked = state.translationSettings.offlineOnly,
            showBottomDivider = false,
            onCheckedChange = { offline ->
                val cur = state.translationSettings
                val isRemoteText = cur.nativeEngine == TranslationEngineKind.LEGACY ||
                    cur.nativeEngine == TranslationEngineKind.LLM
                val nextTextEngine = if (offline && isRemoteText) {
                    if (cur.effectiveMarianModelId(false).isNotBlank()) TranslationEngineKind.MARIAN
                    else TranslationEngineKind.ML_KIT
                } else cur.nativeEngine
                val isRemoteImg = cur.imageEngine == TranslationEngineKind.LEGACY ||
                    cur.imageEngine == TranslationEngineKind.LLM
                val nextImgEngine = if (offline && isRemoteImg) {
                    if (cur.effectiveMarianModelId(true).isNotBlank()) TranslationEngineKind.MARIAN
                    else TranslationEngineKind.ML_KIT
                } else cur.imageEngine
                val nextOcr = if (offline && cur.ocr == TranslationOcr.PADDLE_VL) TranslationOcr.PADDLE else cur.ocr
                viewModel.translation.updateTranslationSettings(
                    cur.copy(offlineOnly = offline, nativeEngine = nextTextEngine, imageEngine = nextImgEngine, ocr = nextOcr),
                )
            },
        )
    }

    val packSource = remember(state.translationSettings.imageModelId, state.translationSettings.modelId) {
        val mId = state.translationSettings.effectiveMarianModelId(images = true)
        viewModel.translation.translationModels.packages.firstOrNull { it.id == mId }?.source.orEmpty()
    }
    val declaredSource = state.translationSettings.sourceLanguage.ifBlank { packSource }.lowercase()
    val isNonJaSource = declaredSource.isNotBlank() && declaredSource != "und" && !declaredSource.startsWith("ja")
    if (selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS &&
        state.translationSettings.effectiveOcr() == TranslationOcr.MANGA &&
        isNonJaSource
    ) {
        StatusBox(
            title = stringResource(R.string.tr_manga_ocr_warn_title),
            detail = stringResource(R.string.tr_manga_ocr_warn_sub, declaredSource),
            tone = SemanticTone.WARNING,
        )
    }

    SubheadTitle(stringResource(R.string.tr_ops_models_title))
    TranslationOperationModelsSection(
        state = state,
        viewModel = viewModel,
        selectedMode = selectedMode,
        onOpenAiModels = onOpenAiModels,
        onOpenModelCatalog = onOpenModelCatalog,
    )
}

internal fun translatorPrivacySummary(
    state: MBrowserUiState,
    pipelineMode: TranslationPipelineMode,
    selectedMode: TranslationMode,
): String {
    val textEngine = state.translationSettings.engine(false)
    val imageEngine = state.translationSettings.engine(true)
    val effectiveOcr = state.translationSettings.effectiveOcr()
    val customOnline = pipelineMode == TranslationPipelineMode.CUSTOM && !state.translationSettings.offlineOnly
    val hasImages = selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS
    val textSentByCustom = textEngine in setOf(TranslationEngineKind.LEGACY, TranslationEngineKind.LLM) ||
        (hasImages && imageEngine == TranslationEngineKind.LLM)
    val sendsText = pipelineMode == TranslationPipelineMode.HYBRID || (customOnline && textSentByCustom)
    val hybridWithImages = pipelineMode == TranslationPipelineMode.HYBRID && hasImages
    val imgSentByCustom = imageEngine == TranslationEngineKind.LEGACY || effectiveOcr == TranslationOcr.PADDLE_VL
    val sendsImages = hybridWithImages || (customOnline && hasImages && imgSentByCustom)
    return when {
        pipelineMode == TranslationPipelineMode.HYBRID && sendsImages -> appStr(
            R.string.tr_notice_layout,
            "Bubble crops in SoM atlases and text are sent to AI; detection & background cleanup stay on device.",
        )
        pipelineMode == TranslationPipelineMode.OFFLINE -> appStr(
            R.string.tr_notice_local,
            "Translation runs entirely on device without sending text or images over the network.",
        )
        sendsText && sendsImages -> appStr(
            R.string.tr_notice_ai_both,
            "Page text and images will be sent to the provider.",
        )
        sendsImages -> appStr(
            R.string.tr_notice_img_cloud_text_local,
            "Page images will be sent to the provider; text is translated on device.",
        )
        sendsText -> appStr(R.string.tr_notice_text_cloud, "Page text will be sent to the provider.")
        else -> appStr(
            R.string.tr_notice_fully_local,
            "Translation runs locally on device with no data sent to a provider.",
        )
    }
}
