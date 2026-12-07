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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.PointImageContextState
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
    var format by remember { mutableStateOf("WebP") }
    var quality by remember { mutableIntStateOf(85) }
    var resolutionLabel by remember { mutableStateOf("Оригинал") }
    val resolutionOptions = listOf("Оригинал", "2048 px", "1600 px", "1280 px", "800 px", "512 px")
    val resolvedMaxDim = when (resolutionLabel) {
        "2048 px" -> 2048
        "1600 px" -> 1600
        "1280 px" -> 1280
        "800 px" -> 800
        "512 px" -> 512
        else -> 0
    }
    var customLangInput by remember(contextState.contextId, contextState.targetLanguage) {
        mutableStateOf(contextState.targetLanguage)
    }
    val isPresetLanguage = TranslationLanguagePresets.any { it.first.equals(contextState.targetLanguage, true) }
    val selectedLangLabel = TranslationLanguagePresets
        .firstOrNull { it.first.equals(contextState.targetLanguage, true) }?.second ?: "Другой код"

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val liveImageStatus: ImageTranslationStatus? = remember(
        uiState.imageTranslationStatuses,
        contextState.imageId,
        contextState.imageUrl,
    ) {
        uiState.imageTranslationStatuses[contextState.imageId]
            ?: uiState.imageTranslationStatuses.values.firstOrNull {
                contextState.imageUrl.isNotBlank() && it.imageUrl == contextState.imageUrl
            }
    }

    MBrowserBottomSheet(
        title = if (downloadMode) "Скачать изображение" else "Изображение",
        onDismiss = { viewModel.pointActions.dismissPointImageContext() },
    ) {
        if (!downloadMode && (liveImageStatus != null || contextState.isTranslating)) {
            val status = liveImageStatus ?: ImageTranslationStatus(
                imageId = contextState.imageId,
                imageUrl = contextState.imageUrl,
                stage = ImageTranslationStage.TRANSLATING,
                progress = ImageTranslationStage.TRANSLATING.defaultProgress,
                detail = "Переводим на ${translationLanguageLabel(contextState.targetLanguage)}…",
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
            MBrowserSelectField(
                label = "Формат",
                options = listOf("WebP", "JPEG", "PNG", "Оригинал"),
                selected = format,
                onSelect = { format = it },
            )
            MBrowserSelectField(
                label = "Разрешение",
                options = resolutionOptions,
                selected = resolutionLabel,
                onSelect = { resolutionLabel = it },
            )
            if (format != "PNG" && format != "Оригинал") {
                Text(
                    text = "Качество сжатия: $quality%",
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
                    label = if (contextState.isDownloading) "Сохранение..." else "Сохранить в загрузки",
                    icon = MBrowserIcons.Download,
                    enabled = !contextState.isDownloading,
                    onClick = { viewModel.pointActions.downloadPointImage(format, quality, resolvedMaxDim) },
                )
                MBrowserTextButton(label = "Назад", onClick = { downloadMode = false })
            }
        } else {
            PointImageInspectionBody(
                contextState = contextState,
                liveImageStatus = liveImageStatus,
                customLangInput = customLangInput,
                onCustomLangInputChange = { customLangInput = it },
                isPresetLanguage = isPresetLanguage,
                selectedLangLabel = selectedLangLabel,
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
    selectedLangLabel: String,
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
            contentDescription = if (contextState.showingTranslated) "Перевод изображения" else "Оригинал изображения",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)),
        )
        Text(
            text = if (contextState.showingTranslated) {
                "Перевод → ${translationLanguageLabel(contextState.translatedLanguage ?: contextState.targetLanguage)}"
            } else {
                "Оригинал"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (contextState.showingTranslated) c.accent else c.inkSecondary,
        )
    }
    if (contextState.showingTranslated && contextState.cachedDataUrl != null && !contextState.appliedToPage) {
        Text("Перевод доступен в предпросмотре", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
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
    MBrowserSelectField(
        label = "Язык перевода",
        options = TranslationLanguagePresets.map { it.second } + "Другой код",
        selected = selectedLangLabel,
        onSelect = { label ->
            val matched = TranslationLanguagePresets.firstOrNull { it.second == label }
            if (matched != null) {
                onCustomLangInputChange(matched.first)
                viewModel.pointActions.setPointImageTargetLanguage(matched.first)
            } else if (isPresetLanguage) {
                onCustomLangInputChange("fr")
                viewModel.pointActions.setPointImageTargetLanguage("fr")
            }
        },
    )
    if (!isPresetLanguage) {
        MBrowserTextField(
            label = "Код языка (ISO)",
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
            title = "Перевод изображения...",
            detail = "Переводим на ${translationLanguageLabel(contextState.targetLanguage)}.",
            tone = SemanticTone.NEUTRAL,
        )
    }
    if (contextState.isRefreshingImage) {
        StatusBox(
            title = "Обновление изображения...",
            detail = "Скачиваем свежую версию с сайта и обновляем кэш.",
            tone = SemanticTone.NEUTRAL,
        )
    }
    if (!contextState.errorMessage.isNullOrBlank()) {
        StatusBox(title = "Не удалось перевести изображение", detail = contextState.errorMessage, tone = SemanticTone.ERROR)
    }
    if (contextState.compressedBytes > 0) {
        Text(
            text = "Сжатие: ${contextState.originalBytes / 1024} КБ → ${contextState.compressedBytes / 1024} КБ",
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
        if (contextState.showingTranslated) {
            RuleListRow(
                title = "Показать оригинал",
                leadingIcon = MBrowserIcons.Image,
                onClick = { viewModel.pointActions.showOriginalPointImage() },
            )
            RuleListRow(
                title = "Повторить перевод",
                detail = "Язык → ${translationLanguageLabel(contextState.targetLanguage)}",
                leadingIcon = MBrowserIcons.Refresh,
                onClick = {
                    if (!contextState.isTranslating) {
                        viewModel.pointActions.pointTranslateImage(forceRegenerate = true, targetLanguage = contextState.targetLanguage)
                    }
                },
            )
        } else {
            RuleListRow(
                title = if (contextState.hasCachedTranslation) "Показать перевод (из кэша)" else "Перевести изображение",
                detail = "Язык → ${translationLanguageLabel(contextState.targetLanguage)}",
                leadingIcon = MBrowserIcons.Lang,
                onClick = {
                    if (!contextState.isTranslating) {
                        viewModel.pointActions.pointTranslateImage(forceRegenerate = false, targetLanguage = contextState.targetLanguage)
                    }
                },
            )
            if (contextState.hasCachedTranslation) {
                RuleListRow(
                    title = "Повторить перевод",
                    detail = "Язык → ${translationLanguageLabel(contextState.targetLanguage)}",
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
                title = if (contextState.isRefreshingImage) "Обновление изображения..." else "Обновить изображение",
                detail = "Скачать заново и обновить кэш",
                leadingIcon = MBrowserIcons.Refresh,
                onClick = { if (!contextState.isRefreshingImage) viewModel.pointActions.refreshPointImageFromNetwork() },
            )
        }
        RuleListRow(
            title = "Редактировать и текст (OCR)",
            detail = "Выделить текст с фото, обрезать или разметить",
            leadingIcon = MBrowserIcons.TextScan,
            onClick = { viewModel.pointActions.openPointImageInEditor() },
        )
        RuleListRow(
            title = "Скачать изображение",
            detail = "Выбрать формат, сжатие и разрешение",
            leadingIcon = MBrowserIcons.Download,
            onClick = onOpenDownloadMode,
        )
        RuleListRow("Поделиться изображением", leadingIcon = MBrowserIcons.Share, onClick = { viewModel.pointActions.sharePointImage() })
        RuleListRow(
            title = "Открыть изображение (blob)",
            leadingIcon = MBrowserIcons.Image,
            onClick = { viewModel.pointActions.openPointImageAsBlob() },
        )
        RuleListRow(
            title = "Открыть в новой вкладке",
            leadingIcon = MBrowserIcons.Plus,
            onClick = { viewModel.pointActions.openPointImageInNewTab(false) },
        )
        RuleListRow(
            title = "Открыть в Инкогнито",
            leadingIcon = MBrowserIcons.Private,
            privateHighlight = true,
            showBottomDivider = !contextState.linkUrl.isNullOrBlank(),
            onClick = { viewModel.pointActions.openPointImageInNewTab(incognito = true) },
        )
        val linkUrl = contextState.linkUrl
        if (!linkUrl.isNullOrBlank()) {
            RuleListRow(
                title = "Действия со ссылкой",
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
    val steps = listOf("Очередь", "Загрузка", "OCR", "Перевод", "Отрисовка", "Готово")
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
                    ImageTranslationStage.DONE -> "Готово · 100%"
                    ImageTranslationStage.FAILED -> "Ошибка"
                    ImageTranslationStage.NO_TEXT -> "Без текста"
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
                append("Изображение ${status.queuePosition} из ${status.queueTotal}")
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
