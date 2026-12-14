@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import app.mbrowser.data.ImageExportFormat
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.PointImageContextState
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.ImageTranslationStage
import app.mbrowser.engine.translation.ImageTranslationStatus
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun PointImageDialog(
    contextState: PointImageContextState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    var downloadMode by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf(ImageExportFormat.WEBP) }
    var quality by remember { mutableIntStateOf(85) }
    var resolutionMaxDim by remember { mutableIntStateOf(0) }
    val resolutionOptions = listOf(0, 2048, 1600, 1280, 800, 512)
    val resolvedMaxDim = resolutionMaxDim
    var customLangInput by remember(contextState.contextId, contextState.targetLanguage) {
        mutableStateOf(contextState.targetLanguage)
    }
    val isPresetLanguage = TranslationLanguagePresets.any { it.first.equals(contextState.targetLanguage, true) }
    val selectedLangCode = TranslationLanguagePresets
        .firstOrNull { it.first.equals(contextState.targetLanguage, true) }?.first ?: "__custom__"

    val imageStatuses by viewModel.imageTranslationStatuses.collectAsStateWithLifecycle()
    val liveImageStatus: ImageTranslationStatus? = remember(
        imageStatuses,
        contextState.imageId,
        contextState.imageUrl,
    ) {
        imageStatuses[contextState.imageId]
            ?: imageStatuses.values.firstOrNull {
                contextState.imageUrl.isNotBlank() && it.imageUrl == contextState.imageUrl
            }
    }

    MBrowserBottomSheet(
        title = stringResource(if (downloadMode) R.string.ai_download_image else R.string.common_image),
        onDismiss = { viewModel.pointActions.dismissPointImageContext() },
    ) {
        if (!downloadMode && (liveImageStatus != null || contextState.isTranslating)) {
            val status = liveImageStatus ?: ImageTranslationStatus(
                imageId = contextState.imageId,
                imageUrl = contextState.imageUrl,
                stage = ImageTranslationStage.TRANSLATING,
                progress = ImageTranslationStage.TRANSLATING.defaultProgress,
                detail = stringResource(
                    R.string.pt_translating_to,
                    translationLanguageLabel(contextState.targetLanguage),
                ),
            )
            ImageTranslationProgressCard(status = status)
        }
        Text(
            text = contextState.imageUrl,
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            maxLines = 2,
        )

        if (downloadMode) {
            val originalLabel = stringResource(R.string.dock_original)
            MBrowserSelectField(
                label = stringResource(R.string.storage_format_label),
                options = ImageExportFormat.entries,
                selected = format,
                optionLabel = { f ->
                    when (f) {
                        ImageExportFormat.WEBP -> "WebP"
                        ImageExportFormat.JPEG -> "JPEG"
                        ImageExportFormat.PNG -> "PNG"
                        ImageExportFormat.ORIGINAL -> originalLabel
                    }
                },
                onSelect = { format = it },
            )
            MBrowserSelectField(
                label = stringResource(R.string.pt_resolution_label),
                options = resolutionOptions,
                selected = resolutionMaxDim,
                optionLabel = { px -> if (px == 0) originalLabel else "$px px" },
                onSelect = { resolutionMaxDim = it },
            )
            if (format != ImageExportFormat.PNG && format != ImageExportFormat.ORIGINAL) {
                Text(
                    text = stringResource(R.string.pt_compression_quality_pct, quality),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                Slider(
                    value = quality.toFloat(),
                    onValueChange = { quality = it.toInt() },
                    valueRange = 10f..100f,
                    colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                )
            }
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(if (contextState.isDownloading) R.string.pt_saving_btn else R.string.ag_save_to_downloads),
                    icon = MBrowserIcons.Download,
                    enabled = !contextState.isDownloading,
                    onClick = { viewModel.pointActions.downloadPointImage(format.name, quality, resolvedMaxDim) },
                )
                MBrowserTextButton(label = stringResource(R.string.common_back), onClick = { downloadMode = false })
            }
        } else {
            PointImageInspectionBody(
                contextState = contextState,
                liveImageStatus = liveImageStatus,
                customLangInput = customLangInput,
                onCustomLangInputChange = { customLangInput = it },
                isPresetLanguage = isPresetLanguage,
                selectedLangCode = selectedLangCode,
                viewModel = viewModel,
                onOpenDownloadMode = { downloadMode = true },
            )
        }
    }
}

@Composable
private fun PointImageInspectionBody(
    contextState: PointImageContextState,
    liveImageStatus: ImageTranslationStatus?,
    customLangInput: String,
    onCustomLangInputChange: (String) -> Unit,
    isPresetLanguage: Boolean,
    selectedLangCode: String,
    viewModel: MBrowserViewModel,
    onOpenDownloadMode: () -> Unit,
) {
    val c = MBrowserColors
    val preview = if (contextState.showingTranslated) contextState.cachedDataUrl else contextState.originalPreviewUrl
    val bitmap by produceState<Bitmap?>(null, preview) {
        value = preview?.let { url ->
            withContext(Dispatchers.Default) { decodeSampledBase64Bitmap(url) }
        }
    }
    bitmap?.let { image ->
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = stringResource(
                if (contextState.showingTranslated) R.string.pt_image_translation_title else R.string.pt_image_original_title,
            ),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)),
        )
        Text(
            text = if (contextState.showingTranslated) {
                stringResource(
                    R.string.pt_translation_arrow,
                    translationLanguageLabel(contextState.translatedLanguage ?: contextState.targetLanguage),
                )
            } else {
                stringResource(R.string.dock_original)
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (contextState.showingTranslated) c.accent else c.inkSecondary,
        )
    }
    if (contextState.showingTranslated && contextState.cachedDataUrl != null && !contextState.appliedToPage) {
        Text(
            text = stringResource(R.string.pt_translation_in_preview),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
    if (contextState.alt.isNotBlank()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (contextState.showingTranslated) c.accentQuiet else c.surfaceQuiet)
                .padding(12.dp),
        ) {
            Text(contextState.alt, style = MaterialTheme.typography.bodyMedium, color = c.ink)
        }
    }
    val otherCodeLabel = stringResource(R.string.pt_other_code)
    val presetCodes = TranslationLanguagePresets.map { it.first } + "__custom__"
    MBrowserSelectField(
        label = stringResource(R.string.pt_target_lang_label),
        options = presetCodes,
        selected = selectedLangCode,
        optionLabel = { code ->
            if (code == "__custom__") otherCodeLabel else translationLanguageLabel(code)
        },
        onSelect = { code ->
            if (code != "__custom__") {
                onCustomLangInputChange(code)
                viewModel.pointActions.setPointImageTargetLanguage(code)
            } else if (isPresetLanguage) {
                onCustomLangInputChange("fr")
                viewModel.pointActions.setPointImageTargetLanguage("fr")
            }
        },
    )
    if (!isPresetLanguage) {
        MBrowserTextField(
            label = stringResource(R.string.pt_lang_code_iso),
            value = customLangInput,
            onValueChange = {
                onCustomLangInputChange(it)
                viewModel.pointActions.setPointImageTargetLanguage(it)
            },
            placeholder = "it, pt, uk, tr",
        )
    }
    if (contextState.isTranslating && liveImageStatus == null) {
        StatusBox(
            title = stringResource(R.string.pt_translating_image_title),
            detail = stringResource(
                R.string.pt_translating_image_sub,
                translationLanguageLabel(contextState.targetLanguage),
            ),
            tone = SemanticTone.NEUTRAL,
        )
    }
    if (contextState.isRefreshingImage) {
        StatusBox(
            title = stringResource(R.string.pt_refreshing_image_title),
            detail = stringResource(R.string.pt_refreshing_image_sub),
            tone = SemanticTone.NEUTRAL,
        )
    }
    if (!contextState.errorMessage.isNullOrBlank()) {
        StatusBox(
            title = stringResource(R.string.pt_image_translate_failed),
            detail = contextState.errorMessage,
            tone = SemanticTone.ERROR,
        )
    }
    if (contextState.compressedBytes > 0) {
        Text(
            text = stringResource(
                R.string.pt_compression_bytes,
                contextState.originalBytes / 1024,
                contextState.compressedBytes / 1024,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
    PointImageActionsList(contextState = contextState, viewModel = viewModel, onOpenDownloadMode = onOpenDownloadMode)
}

@Composable
private fun PointImageActionsList(
    contextState: PointImageContextState,
    viewModel: MBrowserViewModel,
    onOpenDownloadMode: () -> Unit,
) {
    MBrowserRuleList {
        val langArrow = stringResource(R.string.pt_lang_arrow, translationLanguageLabel(contextState.targetLanguage))
        if (contextState.showingTranslated) {
            RuleListRow(
                title = stringResource(R.string.pt_show_original),
                leadingIcon = MBrowserIcons.Image,
                onClick = { viewModel.pointActions.showOriginalPointImage() },
            )
            RuleListRow(
                title = stringResource(R.string.pt_retranslate),
                detail = langArrow,
                leadingIcon = MBrowserIcons.Refresh,
                onClick = {
                    if (!contextState.isTranslating) {
                        viewModel.pointActions.pointTranslateImage(forceRegenerate = true, targetLanguage = contextState.targetLanguage)
                    }
                },
            )
        } else {
            RuleListRow(
                title = stringResource(
                    if (contextState.hasCachedTranslation) R.string.pt_show_cached_translation else R.string.pt_translate_image,
                ),
                detail = langArrow,
                leadingIcon = MBrowserIcons.Lang,
                onClick = {
                    if (!contextState.isTranslating) {
                        viewModel.pointActions.pointTranslateImage(forceRegenerate = false, targetLanguage = contextState.targetLanguage)
                    }
                },
            )
            if (contextState.hasCachedTranslation) {
                RuleListRow(
                    title = stringResource(R.string.pt_retranslate),
                    detail = langArrow,
                    leadingIcon = MBrowserIcons.Refresh,
                    onClick = {
                        if (!contextState.isTranslating) {
                            viewModel.pointActions.pointTranslateImage(forceRegenerate = true, targetLanguage = contextState.targetLanguage)
                        }
                    },
                )
            }
        }
        if (contextState.useCachedImagesEnabled || contextState.isCachedLocally) {
            RuleListRow(
                title = stringResource(
                    if (contextState.isRefreshingImage) R.string.pt_refreshing_image_title else R.string.pt_refresh_image,
                ),
                detail = stringResource(R.string.pt_refresh_image_sub),
                leadingIcon = MBrowserIcons.Refresh,
                onClick = { if (!contextState.isRefreshingImage) viewModel.pointActions.refreshPointImageFromNetwork() },
            )
        }
        RuleListRow(
            title = stringResource(R.string.pt_edit_ocr),
            detail = stringResource(R.string.pt_edit_ocr_sub),
            leadingIcon = MBrowserIcons.TextScan,
            onClick = { viewModel.pointActions.openPointImageInEditor() },
        )
        RuleListRow(
            title = stringResource(R.string.ai_download_image),
            detail = stringResource(R.string.pt_download_image_sub),
            leadingIcon = MBrowserIcons.Download,
            onClick = onOpenDownloadMode,
        )
        RuleListRow(
            title = stringResource(R.string.pt_share_image),
            leadingIcon = MBrowserIcons.Share,
            onClick = { viewModel.pointActions.sharePointImage() },
        )
        RuleListRow(
            title = stringResource(R.string.pt_open_blob),
            leadingIcon = MBrowserIcons.Image,
            onClick = { viewModel.pointActions.openPointImageAsBlob() },
        )
        RuleListRow(
            title = stringResource(R.string.pt_open_new_tab),
            leadingIcon = MBrowserIcons.Plus,
            onClick = { viewModel.pointActions.openPointImageInNewTab(false) },
        )
        RuleListRow(
            title = stringResource(R.string.pt_open_incognito),
            leadingIcon = MBrowserIcons.Private,
            privateHighlight = true,
            showBottomDivider = !contextState.linkUrl.isNullOrBlank(),
            onClick = { viewModel.pointActions.openPointImageInNewTab(incognito = true) },
        )
        val linkUrl = contextState.linkUrl
        if (!linkUrl.isNullOrBlank()) {
            RuleListRow(
                title = stringResource(R.string.pt_link_actions),
                detail = linkUrl,
                leadingIcon = MBrowserIcons.Globe,
                showBottomDivider = false,
                onClick = { viewModel.pointActions.openLinkContextFromImage(linkUrl) },
            )
        }
    }
}

private const val EXTREME_ASPECT_RATIO = 2.2f
private const val TARGET_EXTREME_SHORT_SIDE = 1400
private const val MAX_EXTREME_PIXELS = 6_000_000
private const val TARGET_STANDARD_LONG_SIDE = 1600

private fun decodeSampledBase64Bitmap(dataUrl: String): Bitmap? = runCatching {
    val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val w = options.outWidth
    val h = options.outHeight
    val longSide = maxOf(w, h)
    val shortSide = minOf(w, h).coerceAtLeast(1)
    var sample = 1
    if (longSide > shortSide * EXTREME_ASPECT_RATIO) {
        while (shortSide / sample > TARGET_EXTREME_SHORT_SIDE && (w / sample) * (h / sample) > MAX_EXTREME_PIXELS) {
            sample *= 2
        }
    } else {
        while (longSide / sample > TARGET_STANDARD_LONG_SIDE) sample *= 2
    }
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}.getOrNull()

@Composable
private fun ImageTranslationProgressCard(status: ImageTranslationStatus) {
    val c = MBrowserColors
    val stage = status.stage
    val barColor = when (stage) {
        ImageTranslationStage.DONE -> c.positive
        ImageTranslationStage.FAILED -> c.error
        ImageTranslationStage.NO_TEXT -> c.inkSecondary
        else -> c.accent
    }
    val badgeTone = when (stage) {
        ImageTranslationStage.DONE -> SemanticTone.POSITIVE
        ImageTranslationStage.FAILED -> SemanticTone.ERROR
        ImageTranslationStage.NO_TEXT -> SemanticTone.NEUTRAL
        else -> SemanticTone.WARNING
    }
    val steps = listOf(
        stringResource(R.string.pt_stage_queue),
        stringResource(R.string.pt_stage_loading),
        "OCR",
        stringResource(R.string.pt_stage_translating),
        stringResource(R.string.pt_stage_rendering),
        stringResource(R.string.common_done),
    )
    val activeIdx = stage.stepIndex

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceQuiet)
            .border(1.dp, c.divider, RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stage.label,
                style = MaterialTheme.typography.titleSmall,
                color = if (stage == ImageTranslationStage.FAILED) c.error else c.ink,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            StatusTag(
                text = when (stage) {
                    ImageTranslationStage.DONE -> stringResource(R.string.pt_done_100)
                    ImageTranslationStage.FAILED -> stringResource(R.string.common_error)
                    ImageTranslationStage.NO_TEXT -> stringResource(R.string.pt_no_text)
                    else -> "${status.progress.coerceIn(0, 100)}%"
                },
                tone = badgeTone,
            )
        }
        MBrowserProgressBar(
            progress = if (stage == ImageTranslationStage.FAILED) 0f else (status.progress / 100f).coerceIn(0f, 1f),
            height = 7.dp,
            color = barColor,
        )
        val detailText = buildString {
            if (status.detail.isNotBlank() && status.detail != stage.label) {
                append(status.detail)
            } else if (status.queuePosition > 0 && status.queueTotal > 0) {
                append(
                    stringResource(
                        R.string.pt_image_queue_pos,
                        status.queuePosition,
                        status.queueTotal,
                    ),
                )
            }
        }
        if (detailText.isNotBlank()) {
            Text(
                text = detailText,
                style = MaterialTheme.typography.bodySmall,
                color = if (stage == ImageTranslationStage.FAILED) c.error else c.inkSecondary,
            )
        }
        if (stage != ImageTranslationStage.FAILED && stage != ImageTranslationStage.NO_TEXT) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                steps.forEachIndexed { idx, label ->
                    val completed = activeIdx > idx || stage == ImageTranslationStage.DONE
                    val current = activeIdx == idx && stage != ImageTranslationStage.DONE
                    val chipBg = when {
                        current -> c.accent
                        completed -> c.accentQuiet
                        else -> c.surface
                    }
                    val chipFg = when {
                        current -> c.onAccent
                        completed -> c.accent
                        else -> c.inkSecondary
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(chipBg)
                            .border(
                                width = 0.75.dp,
                                color = if (current || completed) c.accent.copy(alpha = 0.45f) else c.divider,
                                shape = RoundedCornerShape(8.dp),
                            )
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = if (completed && !current) "✓ $label" else label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = chipFg,
                        )
                    }
                }
            }
        }
    }
}
