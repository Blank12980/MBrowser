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
import app.mbrowser.viewmodel.DubbingCoordinator.ExportKind
import app.mbrowser.viewmodel.DubbingState
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

private const val SUMMARY_MAX_CHARS = 4_000

@Composable
internal fun DubbingSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    suppressed: Boolean = false,
) {
    val coordinator = viewModel.dubbing
    val ui by coordinator.ui.collectAsStateWithLifecycle()
    if (!ui.visible || suppressed) return
    MBrowserBottomSheet(title = "Перевод и транскрибация речи", onDismiss = coordinator::dismiss) {
        DubbingPanelContent(
            state = state,
            viewModel = viewModel,
            onDismissHost = coordinator::dismiss,
            inlineMode = false,
        )
    }
}

@Composable
internal fun DubbingPanelContent(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismissHost: () -> Unit,
    inlineMode: Boolean = false,
) {
    val coordinator = viewModel.dubbing
    val ui by coordinator.ui.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) coordinator.chooseFile(it)
    }
    val movie = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) {
        if (it != null) coordinator.save(it, ExportKind.MOVIE)
    }
    val subtitles = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) {
        if (it != null) coordinator.save(it, ExportKind.SRT)
    }
    val markdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) {
        if (it != null) coordinator.save(it, ExportKind.MARKDOWN)
    }
    val source = ui.file?.lastPathSegment?.substringAfterLast('/') ?: ui.selected?.title ?: "Плеер на открытой странице"
    Text(source, style = MaterialTheme.typography.titleMedium, color = MBrowserColors.ink, maxLines = 2)
    if (ui.error.isNotBlank()) StatusBox("Не удалось завершить операцию", ui.error, SemanticTone.ERROR)
    when {
        ui.running -> DubbingProgressContent(
            ui = ui,
            onHide = {
                if (inlineMode) coordinator.dismissInline() else coordinator.dismiss()
                onDismissHost()
            },
            onStop = coordinator::stop,
        )
        ui.done -> DubbingDoneContent(
            ui = ui,
            onSaveMovie = { movie.launch("Перевод.mp4") },
            onSaveSrt = { subtitles.launch("Расшифровка.srt") },
            onSaveMd = { markdown.launch("Расшифровка.md") },
            onSummarize = {
                val snippet = ui.transcriptText.take(SUMMARY_MAX_CHARS)
                coordinator.stop()
                if (inlineMode) onDismissHost()
                viewModel.pointText.openAgentWithSnippet("Сделай краткую структурированную сводку этой расшифровки:\n\n$snippet")
            },
        )
        else -> {
            MBrowserActionsRow {
                MBrowserSecondaryButton("Выбрать файл", onClick = { picker.launch(arrayOf("audio/*", "video/*")) })
                if (ui.file != null) MBrowserTextButton("На странице", onClick = { coordinator.chooseFile(null) })
            }
            DubbingForm(
                state = state,
                file = ui.file != null,
                onStart = { opts, llmId -> coordinator.start(opts, llmId, allowHiddenHost = inlineMode) },
                initialOptions = ui.options,
                initialLlmId = ui.llmId,
            ) {
                if (inlineMode) onDismissHost() else coordinator.dismiss()
                viewModel.downloads.openModelCatalogFromNotification()
            }
        }
    }
}

@Composable
private fun DubbingDoneContent(
    ui: DubbingState,
    onSaveMovie: () -> Unit,
    onSaveSrt: () -> Unit,
    onSaveMd: () -> Unit,
    onSummarize: () -> Unit,
) {
    StatusBox(ui.message, "Сохраните нужные файлы до закрытия этого окна", SemanticTone.POSITIVE)
    if (ui.transcriptMode && ui.transcriptText.isNotBlank()) {
        Text(
            text = ui.transcriptText.take(400),
            style = MaterialTheme.typography.bodySmall,
            color = MBrowserColors.inkSecondary,
            maxLines = 6,
        )
    }
    MBrowserActionsRow {
        if (ui.transcriptMode) {
            MBrowserPrimaryButton("Сводка ИИ", enabled = ui.transcriptText.isNotBlank(), onClick = onSummarize)
            MBrowserSecondaryButton("Markdown", enabled = !ui.saving, onClick = onSaveMd)
            MBrowserSecondaryButton("Субтитры SRT", enabled = !ui.saving, onClick = onSaveSrt)
        } else {
            MBrowserPrimaryButton("Сохранить MP4", enabled = !ui.saving, onClick = onSaveMovie)
            MBrowserSecondaryButton("Субтитры SRT", enabled = !ui.saving, onClick = onSaveSrt)
        }
    }
}

@Composable
private fun DubbingProgressContent(
    ui: DubbingState,
    onHide: () -> Unit,
    onStop: () -> Unit,
) {
    Text(ui.message, style = MaterialTheme.typography.bodyMedium, color = MBrowserColors.ink)
    if (ui.progress == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = MBrowserColors.accent)
    else LinearProgressIndicator(progress = { ui.progress }, modifier = Modifier.fillMaxWidth(), color = MBrowserColors.accent)
    if (ui.transcriptMode && ui.transcriptText.isNotBlank()) {
        Text(ui.transcriptText, style = MaterialTheme.typography.bodySmall, color = MBrowserColors.inkSecondary, maxLines = 4)
    }
    val detail = if (ui.file == null) "Для прослушивания нажмите «Воспроизвести» на странице."
    else "Во время обработки можно свернуть окно. Оставьте браузер открытым."
    StatusBox("Меню → Перевод → Речь", detail)
    MBrowserActionsRow {
        MBrowserPrimaryButton("Свернуть", onClick = onHide)
        MBrowserSecondaryButton("Остановить", onClick = onStop)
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
    val startingOptions = if (offlineOnly && initialOptions.mode !in setOf(StsMode.OFFLINE, StsMode.TRANSCRIBE_ONLY)) {
        initialOptions.copy(mode = StsMode.OFFLINE, target = "ru", voice = "dmitri")
    } else {
        initialOptions
    }
    var config by remember(offlineOnly, initialOptions) { mutableStateOf(startingOptions) }
    val modes = if (offlineOnly) listOf(StsMode.OFFLINE, StsMode.TRANSCRIBE_ONLY) else StsMode.entries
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
    val needsCloud = config.mode == StsMode.CLOUD || config.mode == StsMode.HYBRID
    val isTranscript = config.mode == StsMode.TRANSCRIBE_ONLY
    val autoCapable = config.mode == StsMode.HYBRID || isTranscript
    val baseSources = TranslationLanguagePresets.filter { it.first in listOf("en", "ja", "ko", "zh") }
    val sourceLanguages = if (autoCapable) listOf("auto" to "Авто") + baseSources else baseSources
    MBrowserSelectField("Режим", modes.map { it.label }, config.mode.label, { choice ->
        val mode = modes.first { it.label == choice }
        val voice = when {
            mode == config.mode -> config.voice
            mode == StsMode.OFFLINE -> "dmitri"
            config.mode == StsMode.OFFLINE -> ""
            else -> config.voice
        }
        val target = if (mode == StsMode.OFFLINE) "ru" else config.target
        val src = if (mode == StsMode.OFFLINE && config.source == "auto") "en" else config.source
        config = config.copy(mode = mode, voice = voice, target = target, source = src)
    })
    if (config.mode != StsMode.CLOUD) {
        SpeechSelect("Язык записи", sourceLanguages, config.source) { config = config.copy(source = it) }
    }
    if (needsCloud) {
        SpeechSelect("Язык перевода", TranslationLanguagePresets, config.target) { config = config.copy(target = it) }
        SpeechSelect("Переводчик", llms.map { it.id to it.displayName.ifBlank { it.modelId } }, llm) { llm = it }
        val voices = voicesForTtsModel(state.ttsVoices, tts?.id.orEmpty()).map { it.id to it.name }
        SpeechSelect("Голос · ${tts?.displayName ?: "Нет TTS"}", listOf("" to "Из настроек TTS") + voices, config.voice) {
            config = config.copy(voice = it)
        }
    } else if (!isTranscript) {
        SpeechSelect("Русский голос", listOf("dmitri" to "Дмитрий", "irina" to "Ирина"), config.voice) {
            config = config.copy(voice = it)
        }
    }
    if (file && !isTranscript) {
        MBrowserToggleRow("Ослабить центральный канал", "Для стерео с речью в центре", config.reduceCenter) {
            config = config.copy(reduceCenter = it)
        }
        MBrowserToggleRow("Добавить оригинальную дорожку", checked = config.keepOriginal) {
            config = config.copy(keepOriginal = it)
        }
    }
    val ready = !needsCloud || (llms.any { it.id == llm } && tts != null)
    if (!ready) StatusBox("Добавьте LLM и TTS в настройках «Модели ИИ»", tone = SemanticTone.WARNING)
    val detail = when (config.mode) {
        StsMode.CLOUD -> "Аудио получит выбранная LLM с поддержкой звука. Перевод получит TTS. Возможна плата за оба запроса."
        StsMode.HYBRID -> "SenseVoice распознаёт речь на устройстве. LLM и TTS получат только текст. Возможна плата за запросы."
        StsMode.OFFLINE -> "Для перевода на устройстве установите SenseVoice, MarianMT (${config.source} → ru) и выбранный голос Piper."
        StsMode.TRANSCRIBE_ONLY ->
            "Распознавание речи офлайн (SenseVoice + Silero VAD) в субтитры SRT, Markdown и ИИ-сводку."
    }
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MBrowserColors.inkSecondary)
    if (config.mode != StsMode.CLOUD) MBrowserTextButton("Каталог моделей", onClick = onCatalog)
    val startLabel = when {
        isTranscript && file -> "Транскрибировать файл"
        isTranscript -> "Субтитры на странице"
        file -> "Перевести файл"
        else -> "Перевести на странице"
    }
    MBrowserPrimaryButton(
        startLabel,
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
