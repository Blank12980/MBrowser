package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.R
import app.mbrowser.data.AiLogStatusHelper
import app.mbrowser.engine.LocalMediaSource
import app.mbrowser.rust.PRIVATE_AI_PAYLOAD
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

@Composable
fun AiRequestDetailScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
    onOpenLogOptions: () -> Unit,
) {
    val c = MBrowserColors
    val vis = state.logVisibility
    val log = state.visibleAiLogs.firstOrNull { it.id == state.selectedAiLogId }
    val locale = LocalLocale.current.platformLocale
    val timeFmt = remember(locale) {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM, locale)
    }
    val currencyFmt = remember(locale) {
        java.text.NumberFormat.getCurrencyInstance(locale).apply {
            currency = java.util.Currency.getInstance("USD")
            minimumFractionDigits = 6
            maximumFractionDigits = 6
        }
    }

    MBrowserSectionScaffold(
        onBack = onBack,
        trailingAction = {
            MBrowserIconButton(
                icon = MBrowserIcons.Settings,
                contentDescription = stringResource(R.string.stat_log_fields_btn),
                onClick = onOpenLogOptions,
            )
        },
    ) { hPad ->
        if (log == null) {
            Box(Modifier.fillMaxSize().padding(horizontal = hPad)) {
                EmptyStateView(
                    icon = MBrowserIcons.History,
                    title = stringResource(R.string.stat_no_entries),
                    detail = stringResource(R.string.stat_no_entries_sub),
                    actionLabel = stringResource(R.string.common_back),
                    onAction = onBack,
                )
            }
            return@MBrowserSectionScaffold
        }

        val isErr = AiLogStatusHelper.isError(log.status)
        var showStages by remember(log.id) { mutableStateOf(true) }
        var showTexts by remember(log.id) { mutableStateOf(false) }
        var showImages by remember(log.id) { mutableStateOf(log.promptImages.isNotEmpty()) }
        var showProvidedTools by remember(log.id) { mutableStateOf(false) }
        var showResponse by remember(log.id) { mutableStateOf(false) }
        var showResponseImages by remember(log.id) { mutableStateOf(log.responseImages.isNotEmpty()) }
        var showReasoning by remember(log.id) { mutableStateOf(false) }
        var showCalledTools by remember(log.id) { mutableStateOf(false) }
        val allLogImages = remember(log.id, log.redacted, vis.showPromptImages, vis.showResponseImages) {
            if (log.redacted) emptyList()
            else buildList {
                if (vis.showPromptImages) addAll(log.promptImages)
                if (vis.showResponseImages) addAll(log.responseImages)
            }
        }
        var inspectedImageIndex by remember(log.id) { mutableStateOf<Int?>(null) }

        val visibleMetrics = buildList {
            if (vis.showProviderAndProxy) add(stringResource(R.string.ai_provider_label) to log.provider.ifBlank { "—" })
            if (vis.showModel) add(stringResource(R.string.ag_model_label) to log.modelName.ifBlank { "—" })
            if (vis.showProxy) add(stringResource(R.string.loader_route) to log.proxyUsed.ifBlank { "—" })
            if (vis.showCost) add(stringResource(R.string.stat_cost) to currencyFmt.format(log.costUsd))
            if (vis.showSavings) add(stringResource(R.string.stat_savings) to currencyFmt.format(log.decisionSavingsUsd))
            if (vis.showTokens && vis.showInputTokens) add(stringResource(R.string.stat_input_short) to "${log.inputTokens}")
            if (vis.showTokens && vis.showCachedTokens) add(stringResource(R.string.stat_cached_short) to "${log.cachedTokens}")
            if (vis.showTokens && vis.showOutputTokens) add(stringResource(R.string.stat_output_short) to "${log.outputTokens}")
            if (vis.showTokens && vis.showTotalTokens) add(stringResource(R.string.stat_total_tokens_short) to "${log.totalTokens}")
            if (vis.showTtftAndSpeed) {
                add(
                    stringResource(R.string.stat_ttft_label) to if (log.ttftMs > 0) {
                        stringResource(R.string.dev_metric_ms_int, log.ttftMs)
                    } else "—",
                )
                add(
                    stringResource(R.string.stat_avg_speed) to if (log.tokensPerSec > 0) {
                        String.format(locale, stringResource(R.string.stat_tok_per_sec), log.tokensPerSec)
                    } else "—",
                )
            }
            if (vis.showDuration) {
                add(
                    stringResource(R.string.stat_total_duration) to if (log.totalDurationMs > 0) {
                        stringResource(R.string.dev_metric_ms_int, log.totalDurationMs)
                    } else "—",
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = log.feature,
                    lead = log.provider.ifBlank { stringResource(R.string.stat_local_cache) },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusTag(
                        stringResource(if (isErr) R.string.common_error else R.string.common_done),
                        if (isErr) SemanticTone.ERROR else SemanticTone.POSITIVE,
                    )
                    Text(
                        text = "${log.id} · ${timeFmt.format(Date(log.timestampMs))}",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                    )
                }
            }

            if (log.redacted) {
                item { Text(stringResource(R.string.stat_private_payload, PRIVATE_AI_PAYLOAD), color = c.inkSecondary) }
            }

            if (!log.redacted && vis.showErrorMessages && !log.errorMessage.isNullOrBlank()) {
                item {
                    StatusBox(title = stringResource(R.string.stat_request_error), detail = log.errorMessage, tone = SemanticTone.ERROR)
                }
            }

            if (visibleMetrics.isNotEmpty()) {
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        visibleMetrics.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                pair.forEach { (label, valStr) ->
                                    Column(
                                        modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(label, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                        Text(
                                            text = valStr,
                                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp),
                                            color = c.ink,
                                        )
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                        }
                    }
                }
            }

            if (vis.showStageTimings && log.stageTimings.isNotEmpty()) {
                item {
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_stage_timings),
                        expanded = showStages,
                        onToggle = { showStages = !showStages },
                    ) {
                        val maxMs = log.stageTimings.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            log.stageTimings.forEach { st ->
                                val ratio = (st.durationMs.toFloat() / maxMs.toFloat()).coerceIn(0.05f, 1f)
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(st.stage, style = MaterialTheme.typography.bodySmall, color = c.ink)
                                        Text(
                                            stringResource(R.string.dev_metric_ms_int, st.durationMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = c.inkSecondary,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(c.surfaceQuiet),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(ratio)
                                                .fillMaxHeight()
                                                .background(c.accent),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showPromptTextBlocks) {
                item {
                    val promptCount = log.promptTextBlocks.size
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_prompt_blocks) + if (promptCount > 0) " · $promptCount" else "",
                        expanded = showTexts,
                        onToggle = { showTexts = !showTexts },
                    ) {
                        if (log.promptTextBlocks.isEmpty()) {
                            Text(
                                stringResource(R.string.stat_no_text_blocks),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        } else {
                            log.promptTextBlocks.forEachIndexed { idx, blk ->
                                PromptTextBlockBox(
                                    label = stringResource(R.string.stat_block_numbered, idx + 1),
                                    content = blk,
                                )
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showPromptImages) {
                item {
                    val countSuffix = if (log.promptImages.isNotEmpty()) " · ${log.promptImages.size}" else ""
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_prompt_images_count, countSuffix),
                        expanded = showImages,
                        onToggle = { showImages = !showImages },
                    ) {
                        if (log.promptImages.isEmpty()) {
                            Text(
                                stringResource(R.string.stat_no_prompt_images),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        } else {
                            log.promptImages.forEachIndexed { idx, imgRef ->
                                val viewerIdx = allLogImages.indexOfFirst { it === imgRef }.takeIf { it >= 0 } ?: idx
                                LogImagePreviewItem(
                                    imgRef = imgRef,
                                    onInspect = { inspectedImageIndex = viewerIdx },
                                    onDownload = {
                                        viewModel.pointText.saveDataUrlImageToDownloadsAndGallery(imgRef.label, imgRef.dataUrl)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showProvidedTools) {
                item {
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_provided_tools),
                        expanded = showProvidedTools,
                        onToggle = { showProvidedTools = !showProvidedTools },
                    ) {
                        if (log.providedTools.isEmpty()) {
                            Text(
                                stringResource(R.string.stat_empty_list_req),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        } else {
                            log.providedTools.forEach { t ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(c.surfaceQuiet)
                                        .padding(horizontal = 11.dp, vertical = 9.dp),
                                ) {
                                    Text(t.name, style = MaterialTheme.typography.labelMedium, color = c.ink)
                                    if (vis.showToolDescriptions) {
                                        Text(t.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showResponse) {
                item {
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_model_response),
                        expanded = showResponse,
                        onToggle = { showResponse = !showResponse },
                    ) {
                        if (log.responsePreview.isBlank()) {
                            Text(
                                stringResource(R.string.stat_no_response),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        } else {
                            PromptTextBlockBox(
                                label = stringResource(R.string.stat_response_label),
                                content = log.responsePreview,
                            )
                        }
                    }
                }
            }

            val canShowResponseImages = !log.redacted && vis.showResponseImages
            if (canShowResponseImages && (log.responseImages.isNotEmpty() || log.role == "image_generate")) {
                item {
                    val countSuffix = if (log.responseImages.isNotEmpty()) " · ${log.responseImages.size}" else ""
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_resp_images_count, countSuffix),
                        expanded = showResponseImages,
                        onToggle = { showResponseImages = !showResponseImages },
                    ) {
                        if (log.responseImages.isEmpty()) {
                            Text(
                                stringResource(R.string.stat_no_resp_images),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        } else {
                            log.responseImages.forEachIndexed { idx, imgRef ->
                                val baseOffset = if (vis.showPromptImages) log.promptImages.size else 0
                                val viewerIdx = (baseOffset + idx).coerceIn(0, (allLogImages.size - 1).coerceAtLeast(0))
                                LogImagePreviewItem(
                                    imgRef = imgRef,
                                    onInspect = { inspectedImageIndex = viewerIdx },
                                    onDownload = {
                                        viewModel.pointText.saveDataUrlImageToDownloadsAndGallery(imgRef.label, imgRef.dataUrl)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (!log.redacted && vis.showReasoning) {
                item {
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_provider_reasoning),
                        expanded = showReasoning,
                        onToggle = { showReasoning = !showReasoning },
                    ) {
                        if (log.reasoningBlock.isBlank()) {
                            Text(
                                stringResource(R.string.stat_no_reasoning),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        } else {
                            PromptTextBlockBox(label = stringResource(R.string.stat_provider_data), content = log.reasoningBlock)
                        }
                    }
                }
            }

            if (!log.redacted && vis.showCalledTools) {
                item {
                    MBrowserControlledDisclosure(
                        title = stringResource(R.string.stat_called_tools),
                        expanded = showCalledTools,
                        onToggle = { showCalledTools = !showCalledTools },
                    ) {
                        if (log.calledTools.isEmpty()) {
                            Text(
                                stringResource(R.string.stat_empty_list_req),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.inkSecondary,
                            )
                        } else {
                            val argsLabel = stringResource(R.string.stat_tool_args)
                            val resultLabel = stringResource(R.string.stat_tool_result)
                            log.calledTools.forEach { ct ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(c.surfaceQuiet)
                                        .padding(horizontal = 11.dp, vertical = 9.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(ct.name, style = MaterialTheme.typography.labelMedium, color = c.ink)
                                    if (vis.showToolDescriptions && ct.description.isNotBlank()) {
                                        Text(ct.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                    }
                                    PromptTextBlockBox(label = argsLabel, content = ct.argumentsJson)
                                    PromptTextBlockBox(label = resultLabel, content = ct.resultSummary)
                                }
                            }
                        }
                    }
                }
            }
        }

        val fallbackImgTitle = stringResource(R.string.stat_ai_image_desc)
        inspectedImageIndex?.let { startIdx ->
            if (allLogImages.isNotEmpty()) {
                AiLogImageFullscreenViewer(
                    images = allLogImages,
                    currentIndex = startIdx.coerceIn(0, allLogImages.lastIndex),
                    onSelectIndex = { inspectedImageIndex = it },
                    onDownload = { imgRef ->
                        viewModel.pointText.saveDataUrlImageToDownloadsAndGallery(imgRef.label, imgRef.dataUrl)
                    },
                    onShare = { imgRef -> viewModel.pointText.shareDataUrlImage(imgRef.label, imgRef.dataUrl) },
                    onDecodeBytes = { imgRef -> viewModel.pointText.decodeImageDataUrlOrBase64(imgRef.dataUrl) },
                    onEditAndOcr = { imgRef ->
                        val decoded = viewModel.pointText.decodeImageDataUrlOrBase64(imgRef.dataUrl)
                        if (decoded != null) {
                            inspectedImageIndex = null
                            viewModel.docs.openLocalMedia(
                                LocalMediaSource(
                                    title = imgRef.label.ifBlank { fallbackImgTitle },
                                    bytes = decoded.first,
                                    mimeType = decoded.second,
                                ),
                            )
                        }
                    },
                    onDismiss = { inspectedImageIndex = null },
                )
            }
        }
    }
}

@Composable
private fun PromptTextBlockBox(label: String, content: String) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(c.surfaceQuiet)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = c.ink,
        )
        Text(
            text = content,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            ),
            color = c.ink,
        )
    }
}
