@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.TranslationMode
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationProgressState
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun TranslatorSheetDialog(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onOpenTranslationSettings: () -> Unit = {
        onDismiss()
        viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS)
    },
    onOpenModelCatalog: () -> Unit = {
        onDismiss()
        viewModel.downloads.openModelCatalogFromNotification()
    },
    onOpenAiModels: () -> Unit = {
        onDismiss()
        viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
    },
) {
    val c = MBrowserColors
    val tab = state.activeTab
    val isOffline = tab.isOffline
    val sourceUrl = tab.offlineSourceUrl ?: tab.url
    val sourceLabel = remember(sourceUrl, isOffline, tab.title) {
        val domain = if (isOffline && !sourceUrl.startsWith("http")) tab.title
        else Uri.parse(sourceUrl).host.orEmpty().ifBlank { tab.title }
        if (isOffline) "Офлайн-копия · $domain" else domain
    }
    var translationStarted by remember { mutableStateOf(false) }
    val initialResultVersion = remember { state.translationResultVersion }
    LaunchedEffect(state.isTranslating, state.translationError, state.translationResultVersion) {
        if (state.translationResultVersion != initialResultVersion && state.translationError == null) onDismiss()
        else if (state.isTranslating) translationStarted = true
        else if (translationStarted && state.translationError == null) onDismiss()
        else translationStarted = false
    }
    var lang by remember(tab.targetLanguage) { mutableStateOf(tab.targetLanguage) }
    val pipelineMode = state.translationSettings.effectivePipelineMode()
    var selectedMode by remember(tab.translationMode, pipelineMode) {
        mutableStateOf(
            if (tab.translationMode != TranslationMode.OFF) tab.translationMode
            else if (pipelineMode == TranslationPipelineMode.CUSTOM) TranslationMode.MODE_A_TEXT_CHUNKS
            else TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN,
        )
    }
    val selectedLangLabel = TranslationLanguagePresets.firstOrNull { it.first.equals(lang, true) }?.second ?: "Другой код ($lang)"

    MBrowserBottomSheet(
        title = when {
            state.isTranslating -> "Идёт перевод"
            !state.translationError.isNullOrBlank() -> "Ошибка перевода"
            else -> "Перевод страницы"
        },
        onDismiss = onDismiss,
        extraHeaderActions = if (!state.isTranslating) {
            {
                MBrowserIconButton(
                    icon = MBrowserIcons.Settings,
                    contentDescription = "Все настройки перевода",
                    onClick = onOpenTranslationSettings,
                )
            }
        } else null,
        footer = {
            TranslatorSheetFooter(
                state = state,
                pipelineMode = pipelineMode,
                selectedMode = selectedMode,
                lang = lang,
                onDismiss = onDismiss,
                viewModel = viewModel,
            )
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(MBrowserTestTags.TRANSLATOR_SHEET)
                .clip(MBrowserTokens.ControlShape)
                .background(c.surfaceQuiet)
                .padding(horizontal = 11.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(if (isOffline) MBrowserIcons.Archive else MBrowserIcons.Globe, null, tint = c.accent, modifier = Modifier.size(21.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(sourceLabel, style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text("Исходная страница", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
        }

        when {
            state.isTranslating -> TranslatorProgressBody(
                state = state,
                translationProgressFlow = viewModel.translationProgress,
                selectedLangLabel = selectedLangLabel,
            )
            !state.translationError.isNullOrBlank() -> {
                Text("Язык → $selectedLangLabel", style = MaterialTheme.typography.titleMedium, color = c.ink)
                StatusBox(
                    title = "Перевод не завершён",
                    detail = "${state.translationError}\nСтраница доступна. Язык и режим сохранены для повторной попытки.",
                    tone = SemanticTone.ERROR,
                )
            }
            else -> TranslatorConfigBody(
                state = state,
                viewModel = viewModel,
                lang = lang,
                onLangChange = { lang = it },
                selectedLangLabel = selectedLangLabel,
                pipelineMode = pipelineMode,
                selectedMode = selectedMode,
                onModeSelect = { selectedMode = it },
                onOpenAiModels = onOpenAiModels,
                onOpenModelCatalog = onOpenModelCatalog,
            )
        }
    }
}

@Composable
private fun TranslatorSheetFooter(
    state: MBrowserUiState,
    pipelineMode: TranslationPipelineMode,
    selectedMode: TranslationMode,
    lang: String,
    onDismiss: () -> Unit,
    viewModel: MBrowserViewModel,
) {
    val tab = state.activeTab
    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
        when {
            state.isTranslating -> {
                MBrowserSecondaryButton("Остановить перевод", { viewModel.pageTranslation.abortTranslation() }, icon = MBrowserIcons.Stop)
                MBrowserTextButton("В фоне", onClick = onDismiss)
            }
            !state.translationError.isNullOrBlank() -> {
                MBrowserPrimaryButton("Повторить", onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) })
                MBrowserTextButton("Изменить параметры", onClick = { viewModel.pageTranslation.abortTranslation() })
            }
            else -> {
                val customUsesMlKit = pipelineMode == TranslationPipelineMode.CUSTOM && (
                    state.translationSettings.engine(false) == TranslationEngineKind.ML_KIT ||
                        (selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS &&
                            state.translationSettings.engine(true) == TranslationEngineKind.ML_KIT)
                    )
                MBrowserPrimaryButton(
                    label = if (customUsesMlKit) "Перевести с помощью Google" else "Перевести страницу",
                    onClick = { viewModel.pageTranslation.runPageTranslation(selectedMode, lang) },
                )
                if (tab.translationMode != TranslationMode.OFF) {
                    MBrowserTextButton(
                        label = "Оригинал",
                        onClick = { viewModel.pageTranslation.runPageTranslation(TranslationMode.OFF, lang); onDismiss() },
                    )
                }
            }
        }
    }
}

@Composable
private fun TranslatorProgressBody(
    state: MBrowserUiState,
    translationProgressFlow: kotlinx.coroutines.flow.StateFlow<TranslationProgressState>,
    selectedLangLabel: String,
) {
    val c = MBrowserColors
    val prog by translationProgressFlow.collectAsStateWithLifecycle()
    var elapsedMs by remember(prog.startedAtMs) {
        mutableLongStateOf(if (prog.startedAtMs > 0L) (SystemClock.elapsedRealtime() - prog.startedAtMs).coerceAtLeast(0L) else 0L)
    }
    LaunchedEffect(prog.startedAtMs, state.isTranslating) {
        while (state.isTranslating) {
            elapsedMs = if (prog.startedAtMs > 0L) (SystemClock.elapsedRealtime() - prog.startedAtMs).coerceAtLeast(0L) else 0L
            delay(250L)
        }
    }
    val elapsedStr = String.format(Locale.US, "%.1f с", elapsedMs / 1000.0)
    val totalWorkers = prog.activeTextWorkers + prog.activeImageWorkers

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("Язык → $selectedLangLabel", style = MaterialTheme.typography.titleMedium, color = c.ink)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(elapsedStr, style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace), color = c.inkSecondary)
            StatusTag(text = if (prog.overallFraction != null) "${prog.percent}%" else "Подготовка", tone = SemanticTone.NEUTRAL)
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
            if (totalWorkers > 0) StatusTag(text = "Потоков: $totalWorkers", tone = SemanticTone.POSITIVE)
        }
        if (prog.totalTextBlocks > 0) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Текст: ${prog.completedTextBlocks} / ${prog.totalTextBlocks} блоков",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.ink,
                )
                val batchNote = buildString {
                    if (prog.totalTextBatches > 0) append("Пакеты ${prog.completedTextBatches}/${prog.totalTextBatches}")
                    if (prog.cachedTextBlocks > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("кэш ${prog.cachedTextBlocks}")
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
                    text = "Изображения: ${prog.completedImages} / ${prog.totalImages}",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.ink,
                )
                Text(
                    "В работе: ${prog.activeImageWorkers} · Очередь: ${prog.queuedImages}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = c.inkSecondary,
                )
            }
            MBrowserProgressBar(progress = prog.imageFraction, height = 5.dp)
            val extraImgDetails = buildList {
                if (prog.cachedImages > 0) add("из кэша: ${prog.cachedImages}")
                if (prog.noTextImages > 0) add("без текста: ${prog.noTextImages}")
                if (prog.failedImages > 0) add("ошибок: ${prog.failedImages}")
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
private fun TranslatorConfigBody(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    lang: String,
    onLangChange: (String) -> Unit,
    selectedLangLabel: String,
    pipelineMode: TranslationPipelineMode,
    selectedMode: TranslationMode,
    onModeSelect: (TranslationMode) -> Unit,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    val c = MBrowserColors
    val modes = listOf(
        Triple(TranslationMode.MODE_A_TEXT_CHUNKS, "Только текст", MBrowserIcons.Text),
        Triple(TranslationMode.MODE_B_TEXT_AND_BLOCKS, "С сохранением вёрстки", MBrowserIcons.Layout),
        Triple(TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN, "Текст и изображения", MBrowserIcons.Image),
    )

    MBrowserSelectField(
        label = "Перевести на",
        options = TranslationLanguagePresets.map { it.second } + "Другой код",
        selected = if (TranslationLanguagePresets.any { it.first.equals(lang, true) }) selectedLangLabel else "Другой код",
        onSelect = { label ->
            val matched = TranslationLanguagePresets.firstOrNull { it.second == label }
            if (matched != null) onLangChange(matched.first)
            else if (TranslationLanguagePresets.any { it.first.equals(lang, true) }) onLangChange("fr")
        },
    )
    if (TranslationLanguagePresets.none { it.first.equals(lang, true) }) {
        MBrowserTextField(label = "Код языка (ISO)", value = lang, onValueChange = onLangChange, placeholder = "fr, es, zh")
    }

    Text("Способ перевода", style = MaterialTheme.typography.titleSmall, color = c.ink)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            TranslationPipelineMode.HYBRID to MBrowserIcons.Agent,
            TranslationPipelineMode.OFFLINE to MBrowserIcons.Archive,
            TranslationPipelineMode.CUSTOM to MBrowserIcons.Settings,
        ).forEach { (pMode, iconVec) ->
            val active = pipelineMode == pMode
            val shape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .weight(if (pMode == TranslationPipelineMode.CUSTOM) 0.72f else 1f)
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .clip(shape)
                    .background(if (active) c.accentQuiet else c.canvas)
                    .border(if (active) 1.5.dp else c.controlBorderWidth, if (active) c.accent else c.divider, shape)
                    .clickable { viewModel.translation.setTranslationPipelineMode(pMode) }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(iconVec, null, tint = if (active) c.accent else c.inkSecondary, modifier = Modifier.size(18.dp))
                Text(
                    text = pMode.shortLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) c.accent else c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (active) Icon(MBrowserIcons.Check, "Выбрано", tint = c.accent, modifier = Modifier.size(16.dp))
            }
        }
    }
    Text(pipelineMode.subtitle, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)

    Text("Что перевести", style = MaterialTheme.typography.titleSmall, color = c.ink)
    modes.forEach { (mode, title, iconVec) ->
        val checked = selectedMode == mode
        val modeShape = RoundedCornerShape(14.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .clip(modeShape)
                .background(if (checked) c.accentQuiet else c.canvas)
                .border(if (checked) 1.5.dp else c.controlBorderWidth, if (checked) c.accent else c.divider, modeShape)
                .clickable { onModeSelect(mode) }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(iconVec, null, tint = c.accent, modifier = Modifier.size(21.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = c.ink)
                Text(mode.detail, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            RadioButton(
                selected = checked,
                onClick = { onModeSelect(mode) },
                colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.controlOutline),
            )
        }
    }

    val catalogRev by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val missingCoreCount = remember(catalogRev, pipelineMode) {
        if (pipelineMode == TranslationPipelineMode.CUSTOM) 0
        else viewModel.translation.translationModels.recommendedCorePackageIds().count { id ->
            viewModel.translation.translationModels.installedPath(id) == null
        }
    }
    if (pipelineMode != TranslationPipelineMode.CUSTOM && missingCoreCount > 0 && !state.translationSettings.offlineOnly) {
        StatusBox(
            title = "Ускорьте комиксы и изображения ($missingCoreCount/3)",
            detail = "Скачайте компактный набор (~42 МБ): INT8-детектор облачков, Tiny OCR и нейро-очистку MI-GAN.",
            tone = SemanticTone.NEUTRAL,
        )
        MBrowserActionsRow(modifier = Modifier.fillMaxWidth()) {
            MBrowserSecondaryButton("Скачать набор (~42 МБ)", onClick = { viewModel.translation.downloadRecommendedTranslationBundle() })
        }
    }

    if (pipelineMode == TranslationPipelineMode.CUSTOM) {
        TranslatorCustomPipelineSection(
            state = state,
            viewModel = viewModel,
            selectedMode = selectedMode,
            onOpenAiModels = onOpenAiModels,
            onOpenModelCatalog = onOpenModelCatalog,
        )
    }

    Text(translatorPrivacySummary(state, pipelineMode, selectedMode), style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
}

@Composable
private fun TranslatorCustomPipelineSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    selectedMode: TranslationMode,
    onOpenAiModels: () -> Unit,
    onOpenModelCatalog: () -> Unit,
) {
    MBrowserRuleList {
        MBrowserToggleRow(
            title = "Полностью офлайн",
            subtitle = "Только модели на устройстве, без отправки данных и повторной загрузки из сети",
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
            title = "Manga OCR работает только с японским текстом",
            detail = "Для выбранного языка ($declaredSource) на изображениях будет автоматически " +
                "использоваться латинский/многоязычный OCR (PaddleOCR или ML Kit) с сохранением детектора облачков.",
            tone = SemanticTone.WARNING,
        )
    }

    SubheadTitle("Модели для операций")
    TranslationOperationModelsSection(
        state = state,
        viewModel = viewModel,
        selectedMode = selectedMode,
        onOpenAiModels = onOpenAiModels,
        onOpenModelCatalog = onOpenModelCatalog,
    )
}

private fun translatorPrivacySummary(
    state: MBrowserUiState,
    pipelineMode: TranslationPipelineMode,
    selectedMode: TranslationMode,
): String {
    val textEngine = state.translationSettings.engine(false)
    val imageEngine = state.translationSettings.engine(true)
    val effectiveOcr = state.translationSettings.effectiveOcr()
    val sendsText = pipelineMode == TranslationPipelineMode.HYBRID || (
        pipelineMode == TranslationPipelineMode.CUSTOM && !state.translationSettings.offlineOnly && (
            textEngine in setOf(TranslationEngineKind.LEGACY, TranslationEngineKind.LLM) ||
                (selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS && imageEngine == TranslationEngineKind.LLM)
            )
        )
    val hybridWithImages = pipelineMode == TranslationPipelineMode.HYBRID && selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS
    val sendsImages = hybridWithImages || (
        pipelineMode == TranslationPipelineMode.CUSTOM && !state.translationSettings.offlineOnly &&
            selectedMode != TranslationMode.MODE_A_TEXT_CHUNKS && (
            imageEngine == TranslationEngineKind.LEGACY || effectiveOcr == TranslationOcr.PADDLE_VL
            )
        )
    return when {
        pipelineMode == TranslationPipelineMode.HYBRID && sendsImages ->
            "Вырезки баблов в SoM-атласах и текст отправляются ИИ; разметка и очистка фона — на устройстве (авто-офлайн без ключа)."
        pipelineMode == TranslationPipelineMode.OFFLINE ->
            "Перевод выполняется полностью на устройстве без отправки текста или изображений в сеть."
        sendsText && sendsImages -> "Провайдеру отправятся текст и изображения страницы."
        sendsImages -> "Провайдеру отправятся изображения страницы, текст переводится на устройстве."
        sendsText -> "Провайдеру отправится текст страницы."
        else -> "Перевод выполняется локально на устройстве без отправки данных провайдеру."
    }
}
