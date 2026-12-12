package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.engine.sts.StsMode
import app.mbrowser.engine.sts.StsOptions
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.DubbingCoordinator
import app.mbrowser.viewmodel.DubbingState
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun DubbingSheet(state: MBrowserUiState, viewModel: MBrowserViewModel) {
    val coordinator = viewModel.dubbing
    val ui by coordinator.ui.collectAsStateWithLifecycle()
    if (!ui.visible) return
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) coordinator.chooseFile(it)
    }
    val movie = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) {
        if (it != null) coordinator.save(it, false)
    }
    val subtitles = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) {
        if (it != null) coordinator.save(it, true)
    }
    MBrowserBottomSheet(title = "Перевод речи", onDismiss = coordinator::dismiss) {
        val source = ui.file?.lastPathSegment?.substringAfterLast('/') ?: ui.selected?.title ?: "Плеер на открытой странице"
        Text(source, style = MaterialTheme.typography.titleMedium, color = MBrowserColors.ink, maxLines = 2)
        if (ui.error.isNotBlank()) StatusBox("Не удалось завершить операцию", ui.error, SemanticTone.ERROR)
        when {
            ui.running -> DubbingProgressContent(ui, coordinator)
            ui.done -> {
                StatusBox(ui.message, "Сохраните нужные файлы до закрытия этого окна", SemanticTone.POSITIVE)
                MBrowserActionsRow {
                    MBrowserPrimaryButton("Сохранить MP4", enabled = !ui.saving, onClick = { movie.launch("Перевод.mp4") })
                    MBrowserSecondaryButton("Субтитры SRT", enabled = !ui.saving, onClick = { subtitles.launch("Перевод.srt") })
                }
            }
            else -> {
                MBrowserActionsRow {
                    MBrowserSecondaryButton("Выбрать файл", onClick = { picker.launch(arrayOf("audio/*", "video/*")) })
                    if (ui.file != null) MBrowserTextButton("На странице", onClick = { coordinator.chooseFile(null) })
                }
                DubbingForm(
                    state = state,
                    file = ui.file != null,
                    onStart = coordinator::start,
                    initialOptions = ui.options,
                    initialLlmId = ui.llmId,
                ) {
                    coordinator.dismiss()
                    viewModel.downloads.openModelCatalogFromNotification()
                }
            }
        }
    }
}

@Composable
private fun DubbingProgressContent(ui: DubbingState, coordinator: DubbingCoordinator) {
    Text(ui.message, style = MaterialTheme.typography.bodyMedium, color = MBrowserColors.ink)
    if (ui.progress == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = MBrowserColors.accent)
    else LinearProgressIndicator(progress = { ui.progress }, modifier = Modifier.fillMaxWidth(), color = MBrowserColors.accent)
    val detail = if (ui.file == null) "Для прослушивания нажмите «Воспроизвести» на странице."
    else "Во время обработки можно свернуть окно. Оставьте браузер открытым."
    StatusBox("Меню → Перевод речи", detail)
    MBrowserActionsRow {
        MBrowserPrimaryButton("Свернуть", onClick = coordinator::dismiss)
        MBrowserSecondaryButton("Остановить", onClick = coordinator::stop)
    }
}

@Composable
internal fun DubbingForm(
    state: MBrowserUiState,
    file: Boolean,
    onStart: (StsOptions, String) -> Unit,
    initialOptions: StsOptions = StsOptions(),
    initialLlmId: String = "",
    onCatalog: () -> Unit,
) {
    val offlineOnly = state.translationSettings.offlineOnly
    val startingOptions = if (offlineOnly && initialOptions.mode != StsMode.OFFLINE) {
        initialOptions.copy(mode = StsMode.OFFLINE, target = "ru", voice = "dmitri")
    } else {
        initialOptions
    }
    var config by remember(offlineOnly, initialOptions) { mutableStateOf(startingOptions) }
    val modes = if (offlineOnly) listOf(StsMode.OFFLINE) else StsMode.entries
    val routing = state.aiFeatureRouting
    val feature = AiRoutingFeature.TEXT_TRANSLATION
    val validKeys = state.aiApiKeys.map { it.id }.toSet()
    val available = state.aiModels.filter { it.enabled && it.apiKeyId in validKeys }
    val llms = selectableModelsForFeature(feature, available)
    val primary = resolveFeatureModelConfigs(feature, available, routing).primary
    val tts = resolveFeatureModelConfigs(AiRoutingFeature.TTS, available, routing).primary
    var llm by remember(primary, llms, initialLlmId) {
        mutableStateOf(initialLlmId.takeIf { id -> llms.any { it.id == id } } ?: primary?.id.orEmpty())
    }
    val network = config.mode != StsMode.OFFLINE
    val supported = listOf("en", "ja", "ko", "zh")
    val sourceLanguages = TranslationLanguagePresets.filter { it.first in supported }
    MBrowserSelectField("Режим", modes.map { it.label }, config.mode.label, { choice ->
        val mode = modes.first { it.label == choice }
        val voice = when {
            mode == config.mode -> config.voice
            mode == StsMode.OFFLINE -> "dmitri"
            config.mode == StsMode.OFFLINE -> ""
            else -> config.voice
        }
        val target = if (mode == StsMode.OFFLINE) "ru" else config.target
        config = config.copy(mode = mode, voice = voice, target = target)
    })
    if (config.mode != StsMode.CLOUD) {
        SpeechSelect("Язык записи", sourceLanguages, config.source) { config = config.copy(source = it) }
    }
    if (network) {
        SpeechSelect("Язык перевода", TranslationLanguagePresets, config.target) { config = config.copy(target = it) }
        SpeechSelect("Переводчик", llms.map { it.id to it.displayName.ifBlank { it.modelId } }, llm) { llm = it }
        val voices = voicesForTtsModel(state.ttsVoices, tts?.id.orEmpty()).map { it.id to it.name }
        SpeechSelect("Голос · ${tts?.displayName ?: "Нет TTS"}", listOf("" to "Из настроек TTS") + voices, config.voice) {
            config = config.copy(voice = it)
        }
    } else {
        SpeechSelect("Русский голос", listOf("dmitri" to "Дмитрий", "irina" to "Ирина"), config.voice) {
            config = config.copy(voice = it)
        }
    }
    if (file) {
        MBrowserToggleRow("Ослабить центральный канал", "Для стерео с речью в центре", config.reduceCenter) {
            config = config.copy(reduceCenter = it)
        }
        MBrowserToggleRow("Добавить оригинальную дорожку", checked = config.keepOriginal) {
            config = config.copy(keepOriginal = it)
        }
    }
    val ready = !network || (llms.any { it.id == llm } && tts != null)
    if (!ready) StatusBox("Добавьте LLM и TTS в настройках «Модели ИИ»", tone = SemanticTone.WARNING)
    val detail = when (config.mode) {
        StsMode.CLOUD -> "Аудио получит выбранная LLM с поддержкой звука. Перевод получит TTS. Возможна плата за оба запроса."
        StsMode.HYBRID -> "SenseVoice распознаёт речь на устройстве. LLM и TTS получат только текст. Возможна плата за запросы."
        StsMode.OFFLINE -> "Для перевода на устройстве установите SenseVoice, MarianMT (${config.source} → ru) и выбранный голос Piper."
    }
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MBrowserColors.inkSecondary)
    if (config.mode != StsMode.CLOUD) MBrowserTextButton("Каталог моделей", onClick = onCatalog)
    MBrowserPrimaryButton(
        if (file) "Перевести файл" else "Перевести на странице",
        enabled = ready && (file || !state.showNewTabHome),
        onClick = { onStart(config, llm) },
    )
}

@Composable
private fun SpeechSelect(label: String, items: List<Pair<String, String>>, id: String, onPick: (String) -> Unit) {
    val values = items.mapIndexed { index, entry ->
        if (items.count { it.second == entry.second } > 1) "${entry.second} · ${index + 1}" else entry.second
    }
    val selected = values.getOrNull(items.indexOfFirst { it.first == id }) ?: "Не выбрано"
    MBrowserSelectField(label, values, selected, { picked ->
        items.getOrNull(values.indexOf(picked))?.first?.let(onPick)
    })
}
