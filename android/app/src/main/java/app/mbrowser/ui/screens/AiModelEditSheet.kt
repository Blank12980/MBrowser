@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelMetadata
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.FISH_AUDIO_DEFAULT_SKILL_MD
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.util.Locale

@Composable
internal fun ModelEditSheet(
    state: MBrowserUiState,
    editingModel: AiModelConfig?,
    pendingSelectedVoiceForModel: Pair<String, String>?,
    onConsumePendingVoice: () -> Unit,
    viewModel: MBrowserViewModel,
    onAddVoiceForModel: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    var selectedKeyId by remember(editingModel) {
        mutableStateOf(editingModel?.apiKeyId ?: state.aiApiKeys.firstOrNull()?.id.orEmpty())
    }
    val selectedKey = state.aiApiKeys.firstOrNull { it.id == selectedKeyId }
    val selectedProv = state.aiProviders.firstOrNull { it.id == selectedKey?.providerId }

    var modelId by remember(editingModel) { mutableStateOf(editingModel?.modelId ?: "") }
    var displayName by remember(editingModel) { mutableStateOf(editingModel?.displayName ?: "") }
    var role by remember(editingModel) { mutableStateOf(editingModel?.role ?: AiModelRole.LLM) }
    var supportsVision by remember(editingModel) { mutableStateOf(editingModel?.supportsVision ?: true) }
    var preferredSubProvider by remember(editingModel) { mutableStateOf(editingModel?.preferredSubProvider ?: "") }
    var priority by remember(editingModel) { mutableIntStateOf(editingModel?.priority ?: 1) }
    var proxyOverride by remember(editingModel) { mutableStateOf(editingModel?.proxyProfileIdOverride ?: "") }
    var reasoningEffort by remember(editingModel) { mutableStateOf(editingModel?.reasoningEffort ?: "low") }

    val initialTts = editingModel?.ttsConfig ?: TtsModelConfig()
    var ttsApiFormat by remember(editingModel) { mutableStateOf(initialTts.apiFormat) }
    var ttsVoiceId by remember(editingModel) { mutableStateOf(initialTts.voiceId) }
    var ttsDefaultVoiceEntityId by remember(editingModel) {
        mutableStateOf(initialTts.defaultVoiceEntityId ?: "")
    }
    LaunchedEffect(pendingSelectedVoiceForModel, editingModel?.id) {
        val pending = pendingSelectedVoiceForModel ?: return@LaunchedEffect
        if (editingModel?.id == pending.first) {
            ttsDefaultVoiceEntityId = pending.second
            onConsumePendingVoice()
        }
    }
    var ttsSkillName by remember(editingModel) { mutableStateOf(initialTts.skillName) }
    var ttsSkillFilePath by remember(editingModel) { mutableStateOf(initialTts.skillFilePath) }
    var ttsSkillContent by remember(editingModel) {
        mutableStateOf(
            if (initialTts.skillFilePath.isNotBlank() || initialTts.skillContent.isNotBlank()) {
                viewModel.aiModels.tts.readTtsSkillMarkdown(initialTts)
            } else ""
        )
    }
    var ttsMarkupLlmId by remember(editingModel) { mutableStateOf(initialTts.markupLlmModelId ?: "") }
    var ttsChunkMin by remember(editingModel) { mutableIntStateOf(initialTts.chunkMinChars) }
    var ttsChunkMax by remember(editingModel) { mutableIntStateOf(initialTts.chunkMaxChars) }
    var ttsBufferAheadMinutes by remember(editingModel) {
        mutableIntStateOf(initialTts.bufferAheadMinutes.coerceIn(1, 15))
    }
    var showSkillEditor by remember(editingModel) { mutableStateOf(false) }

    val pickSkillLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.aiModels.tts.importTtsSkillFile(uri)?.let { (name, path, content) ->
                ttsSkillName = name
                ttsSkillFilePath = path
                ttsSkillContent = content
            }
        }
    }

    val reasoningOptions = listOf(
        "low" to "Низкий (по умолчанию)",
        "medium" to "Средний",
        "high" to "Высокий",
        "none" to "Выкл",
        "auto" to "Авто (провайдер)",
    )
    val routeOptions = listOf("" to "Наследовать", "direct" to "Прямой") +
        state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

    MBrowserBottomSheet(title = "Настройка модели", onDismiss = onDismiss) {
        MBrowserSelectField(
            label = "Ключ",
            options = state.aiApiKeys.map { it.label },
            selected = selectedKey?.label ?: "",
            onSelect = { chosen ->
                state.aiApiKeys.firstOrNull { it.label == chosen }?.let { selectedKeyId = it.id }
            },
        )
        selectedProv?.let {
            Text(
                text = "Base URL: ${selectedKey?.baseUrlOverride ?: it.baseUrl}",
                style = MaterialTheme.typography.labelMedium,
                color = c.accent,
            )
        }
        MBrowserSelectField(
            label = "Роль",
            options = AiModelRole.entries.map { it.label },
            selected = role.label,
            onSelect = { chosen ->
                role = AiModelRole.entries.firstOrNull { it.label == chosen } ?: AiModelRole.LLM
            },
        )
        MBrowserTextField(label = "Название модели", value = displayName, onValueChange = { displayName = it })
        MBrowserTextField(
            label = "Идентификатор модели",
            value = modelId,
            onValueChange = { modelId = it },
            placeholder = if (role == AiModelRole.TTS) "fish-audio/s3-pro:free, s1 или tts-1" else "google/gemini-2.5-flash",
        )
        MBrowserSelectField(
            label = "Приоритет",
            options = listOf("Основная", "Резервная"),
            selected = if (priority == 1) "Основная" else "Резервная",
            onSelect = { chosen -> priority = if (chosen == "Основная") 1 else 2 },
        )
        MBrowserSelectField(
            label = "Маршрут",
            options = routeOptions.map { it.second },
            selected = routeOptions.firstOrNull { it.first == proxyOverride }?.second ?: "Наследовать",
            onSelect = { chosen ->
                proxyOverride = routeOptions.firstOrNull { it.second == chosen }?.first ?: ""
            },
        )
        if (role == AiModelRole.TTS) {
            TtsModelConfigFields(
                state = state,
                editingModel = editingModel,
                selectedKey = selectedKey,
                selectedProv = selectedProv,
                ttsApiFormat = ttsApiFormat,
                onTtsApiFormatChange = { ttsApiFormat = it },
                ttsDefaultVoiceEntityId = ttsDefaultVoiceEntityId,
                onTtsDefaultVoiceChange = { ttsDefaultVoiceEntityId = it },
                ttsVoiceId = ttsVoiceId,
                onTtsVoiceIdChange = { ttsVoiceId = it },
                ttsSkillName = ttsSkillName,
                ttsSkillContent = ttsSkillContent,
                onPickSkill = {
                    pickSkillLauncher.launch(arrayOf("text/markdown", "text/plain", "application/octet-stream", "*/*"))
                },
                onOpenSkillEditor = { showSkillEditor = true },
                onApplyFishTemplate = {
                    val (savedName, savedPath) = viewModel.aiModels.tts.saveTtsSkillMarkdown(
                        ttsSkillName.ifBlank { "fish_audio_skill.md" },
                        FISH_AUDIO_DEFAULT_SKILL_MD,
                    )
                    ttsSkillName = savedName
                    ttsSkillFilePath = savedPath
                    ttsSkillContent = FISH_AUDIO_DEFAULT_SKILL_MD
                },
                onClearSkill = {
                    ttsSkillName = ""
                    ttsSkillFilePath = ""
                    ttsSkillContent = ""
                },
                ttsMarkupLlmId = ttsMarkupLlmId,
                onTtsMarkupLlmChange = { ttsMarkupLlmId = it },
                ttsChunkMin = ttsChunkMin,
                ttsChunkMax = ttsChunkMax,
                onTtsChunkRangeChange = { min, max -> ttsChunkMin = min; ttsChunkMax = max },
                ttsBufferAheadMinutes = ttsBufferAheadMinutes,
                onTtsBufferAheadChange = { ttsBufferAheadMinutes = it },
                onAddVoiceForModel = onAddVoiceForModel,
            )
        } else {
            MBrowserTextField(
                label = "Подпровайдер (опционально)",
                value = preferredSubProvider,
                onValueChange = { preferredSubProvider = it },
            )
            if (role == AiModelRole.LLM || role == AiModelRole.DECISION || role == AiModelRole.IMAGE_GENERATE) {
                MBrowserSelectField(
                    label = "Уровень рассуждения (Reasoning)",
                    options = reasoningOptions.map { it.second },
                    selected = reasoningOptions.firstOrNull { it.first == reasoningEffort }?.second ?: "Низкий (по умолчанию)",
                    onSelect = { chosen ->
                        reasoningEffort = reasoningOptions.firstOrNull { it.second == chosen }?.first ?: "low"
                    },
                )
            }
            MBrowserToggleRow(
                title = "Поддержка Vision",
                checked = supportsVision,
                onCheckedChange = { supportsVision = it },
                showBottomDivider = false,
            )
        }
        editingModel?.let { edited ->
            val latestModel = state.aiModels.firstOrNull { it.id == edited.id } ?: edited
            StatusBox(title = "Бенчмарки и цены", detail = buildModelBenchmarkSummary(latestModel))
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Сохранить",
                enabled = selectedKeyId.isNotBlank() && modelId.isNotBlank(),
                onClick = {
                    val finalTtsConfig = if (role == AiModelRole.TTS) {
                        val persistedSkill = if (ttsSkillContent.isNotBlank()) {
                            val (sName, sPath) = viewModel.aiModels.tts.saveTtsSkillMarkdown(
                                ttsSkillName.ifBlank { "tts_skill.md" },
                                ttsSkillContent,
                            )
                            Triple(sName, sPath, ttsSkillContent)
                        } else Triple("", "", "")
                        TtsModelConfig(
                            apiFormat = ttsApiFormat,
                            voiceId = ttsVoiceId.trim(),
                            defaultVoiceEntityId = ttsDefaultVoiceEntityId.ifBlank { null },
                            audioFormat = "mp3",
                            skillName = persistedSkill.first,
                            skillFilePath = persistedSkill.second,
                            skillContent = persistedSkill.third,
                            markupLlmModelId = ttsMarkupLlmId.ifBlank { null },
                            chunkMinChars = ttsChunkMin,
                            chunkMaxChars = ttsChunkMax,
                            bufferAheadMinutes = ttsBufferAheadMinutes,
                        )
                    } else TtsModelConfig()

                    viewModel.aiModels.addOrUpdateAiModel(
                        modelId = modelId,
                        displayName = displayName,
                        apiKeyId = selectedKeyId,
                        role = role,
                        supportsVision = if (role == AiModelRole.TTS) false else supportsVision,
                        preferredSubProvider = preferredSubProvider.ifBlank { null },
                        priority = priority,
                        proxyProfileIdOverride = proxyOverride.ifBlank { null },
                        reasoningEffort = reasoningEffort,
                        metadata = editingModel?.metadata ?: AiModelMetadata(),
                        existingId = editingModel?.id,
                        ttsConfig = finalTtsConfig,
                    )
                    onDismiss()
                },
            )
            editingModel?.let { edited ->
                MBrowserSecondaryButton(
                    label = "Обновить бенчмарки",
                    onClick = { viewModel.aiModels.refreshModelBenchmarks(edited.id) },
                )
            }
        }
    }

    if (showSkillEditor) {
        TtsSkillEditorSheet(
            initialName = ttsSkillName,
            initialContent = ttsSkillContent,
            viewModel = viewModel,
            onApply = { savedName, savedPath, draftContent ->
                ttsSkillName = savedName
                ttsSkillFilePath = savedPath
                ttsSkillContent = draftContent
                showSkillEditor = false
            },
            onDismiss = { showSkillEditor = false },
        )
    }
}

@Composable
private fun TtsModelConfigFields(
    state: MBrowserUiState,
    editingModel: AiModelConfig?,
    selectedKey: AiApiKey?,
    selectedProv: AiProvider?,
    ttsApiFormat: String,
    onTtsApiFormatChange: (String) -> Unit,
    ttsDefaultVoiceEntityId: String,
    onTtsDefaultVoiceChange: (String) -> Unit,
    ttsVoiceId: String,
    onTtsVoiceIdChange: (String) -> Unit,
    ttsSkillName: String,
    ttsSkillContent: String,
    onPickSkill: () -> Unit,
    onOpenSkillEditor: () -> Unit,
    onApplyFishTemplate: () -> Unit,
    onClearSkill: () -> Unit,
    ttsMarkupLlmId: String,
    onTtsMarkupLlmChange: (String) -> Unit,
    ttsChunkMin: Int,
    ttsChunkMax: Int,
    onTtsChunkRangeChange: (Int, Int) -> Unit,
    ttsBufferAheadMinutes: Int,
    onTtsBufferAheadChange: (Int) -> Unit,
    onAddVoiceForModel: (String) -> Unit,
) {
    val c = MBrowserColors
    val ttsFormatOptions = listOf(
        "auto" to "Авто (рекомендуется)",
        "openai" to "OpenAI / OpenRouter (/audio/speech)",
        "fish_audio" to "Fish Audio напрямую (api.fish.audio)",
        "elevenlabs" to "ElevenLabs",
    )
    val llmOptions = listOf("" to "Автовыбор (LLM)") +
        state.aiModels.filter { it.enabled && it.role == AiModelRole.LLM }.map { it.id to it.displayName }
    val chunkSizeOptions = listOf(
        (200 to 450) to "Короткие (200–450 симв.)",
        (250 to 600) to "Средние (250–600 симв.)",
        (500 to 1000) to "Длинные (500–1000 симв.)",
    )
    val bufferAheadOptions = listOf(
        1 to "1 минута",
        2 to "2 минуты",
        3 to "3 минуты (по умолчанию)",
        5 to "5 минут",
        10 to "10 минут",
        15 to "15 минут",
    )

    MBrowserSelectField(
        label = "API формат TTS",
        options = ttsFormatOptions.map { it.second },
        selected = ttsFormatOptions.firstOrNull { it.first == ttsApiFormat }?.second ?: "Авто (рекомендуется)",
        onSelect = { chosen ->
            onTtsApiFormatChange(ttsFormatOptions.firstOrNull { it.second == chosen }?.first ?: "auto")
        },
    )
    val effectiveBaseUrl = selectedKey?.baseUrlOverride ?: selectedProv?.baseUrl.orEmpty()
    if ("openrouter.ai" in effectiveBaseUrl.lowercase() && ttsApiFormat == "fish_audio") {
        Text(
            text = "Для OpenRouter автоматически используется совместимый эндпоинт /audio/speech " +
                "(в том числе для моделей Fish Audio).",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
    val compatibleVoices = remember(state.ttsVoices, editingModel?.id) {
        editingModel?.let { voicesForTtsModel(state.ttsVoices, it.id) }.orEmpty()
    }
    if (compatibleVoices.isNotEmpty()) {
        val noneOption = "Не выбран (или ID вручную)"
        val voiceLabels = buildVoiceOptionLabels(compatibleVoices)
        val voiceOptions = listOf(noneOption) + compatibleVoices.map { voiceLabels.getValue(it.id) }
        val voiceSubtitles = compatibleVoices.associate { v ->
            val label = voiceLabels.getValue(v.id)
            val sub = buildString {
                append("ID: ")
                append(v.voiceId)
                if (v.description.isNotBlank()) {
                    append(" · ")
                    append(v.description)
                }
            }
            label to sub
        }
        val selectedLabel = compatibleVoices.firstOrNull { it.id == ttsDefaultVoiceEntityId }
            ?.let { voiceLabels.getValue(it.id) } ?: noneOption
        MBrowserSelectField(
            label = "Голос по умолчанию",
            options = voiceOptions,
            selected = selectedLabel,
            optionSubtitles = voiceSubtitles,
            onSelect = { chosen ->
                val chosenId = if (chosen == noneOption) ""
                else compatibleVoices.firstOrNull { voiceLabels[it.id] == chosen }?.id ?: ""
                onTtsDefaultVoiceChange(chosenId)
            },
        )
    }
    if (editingModel != null) {
        MBrowserActionsRow {
            MBrowserTextButton(
                label = "Добавить голос для модели",
                icon = MBrowserIcons.Plus,
                onClick = { onAddVoiceForModel(editingModel.id) },
            )
        }
    }
    if (ttsDefaultVoiceEntityId.isBlank() || ttsVoiceId.isNotBlank()) {
        MBrowserTextField(
            label = if (compatibleVoices.isNotEmpty()) "Голос / Reference ID (вручную)" else "Голос / Reference ID",
            value = ttsVoiceId,
            onValueChange = onTtsVoiceIdChange,
            placeholder = "reference_id для Fish Audio или alloy для OpenAI",
        )
    }
    StatusBox(
        title = "Скилл разметки (*.md)",
        detail = if (ttsSkillContent.isNotBlank()) {
            "Файл: ${ttsSkillName.ifBlank { "tts_skill.md" }} (${ttsSkillContent.length} симв.) — " +
                "текстовая модель будет расставлять теги и вызывать TTS как инструмент."
        } else {
            "Скилл не прикреплён — текст будет отправляться напрямую без разметки тегами."
        },
        tone = if (ttsSkillContent.isNotBlank()) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
    )
    MBrowserActionsRow {
        MBrowserSecondaryButton(label = "Выбрать .md", icon = MBrowserIcons.File, onClick = onPickSkill)
        MBrowserTextButton(
            label = if (ttsSkillContent.isNotBlank()) "Редактировать" else "Создать .md",
            onClick = onOpenSkillEditor,
        )
        MBrowserTextButton(label = "Шаблон Fish Audio", onClick = onApplyFishTemplate)
        if (ttsSkillContent.isNotBlank()) {
            MBrowserTextButton(label = "Убрать", onClick = onClearSkill)
        }
    }
    MBrowserSelectField(
        label = "Текстовая модель для разметки (LLM)",
        options = llmOptions.map { it.second },
        selected = llmOptions.firstOrNull { it.first == ttsMarkupLlmId }?.second ?: "Автовыбор (LLM)",
        onSelect = { chosen ->
            onTtsMarkupLlmChange(llmOptions.firstOrNull { it.second == chosen }?.first ?: "")
        },
    )
    MBrowserSelectField(
        label = "Размер чанка озвучки",
        options = chunkSizeOptions.map { it.second },
        selected = chunkSizeOptions.firstOrNull { it.first == (ttsChunkMin to ttsChunkMax) }?.second
            ?: "Средние (250–600 симв.)",
        onSelect = { chosen ->
            val pair = chunkSizeOptions.firstOrNull { it.second == chosen }?.first ?: (250 to 600)
            onTtsChunkRangeChange(pair.first, pair.second)
        },
    )
    MBrowserSelectField(
        label = "Запас предзагрузки озвучки",
        options = bufferAheadOptions.map { it.second },
        selected = bufferAheadOptions.firstOrNull { it.first == ttsBufferAheadMinutes }?.second
            ?: "$ttsBufferAheadMinutes мин",
        onSelect = { chosen ->
            onTtsBufferAheadChange(bufferAheadOptions.firstOrNull { it.second == chosen }?.first ?: 3)
        },
    )
}

@Composable
private fun TtsSkillEditorSheet(
    initialName: String,
    initialContent: String,
    viewModel: MBrowserViewModel,
    onApply: (savedName: String, savedPath: String, draftContent: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draftName by remember(initialName) { mutableStateOf(initialName.ifBlank { "fish_audio_skill.md" }) }
    var draftContent by remember(initialContent) {
        mutableStateOf(initialContent.ifBlank { FISH_AUDIO_DEFAULT_SKILL_MD })
    }
    MBrowserBottomSheet(title = "Редактор скилла (*.md)", onDismiss = onDismiss) {
        MBrowserTextField(
            label = "Имя файла скилла",
            value = draftName,
            onValueChange = { draftName = it },
            placeholder = "fish_audio_skill.md",
        )
        MBrowserTextField(
            label = "Инструкция и теги Markdown",
            value = draftContent,
            onValueChange = { draftContent = it },
            singleLine = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Применить скилл",
                enabled = draftContent.isNotBlank(),
                onClick = {
                    val (savedName, savedPath) = viewModel.aiModels.tts.saveTtsSkillMarkdown(draftName, draftContent)
                    onApply(savedName, savedPath, draftContent)
                },
            )
            MBrowserTextButton(label = "Отмена", onClick = onDismiss)
        }
    }
}

private fun buildModelBenchmarkSummary(model: AiModelConfig): String = buildString {
    val b = model.benchmark
    appendLine("Источник: ${b.source} · Провайдер: ${b.provider} · Контекст: ${b.contextWindow}")
    val scoreLines = buildList {
        b.arenaElo?.let { add("Arena ELO: ${it.toInt()}") }
        b.mmluPro?.let { add("MMLU-Pro: ${String.format(Locale.US, "%.1f", it)}%") }
        b.liveBench?.let { add("LiveBench: ${String.format(Locale.US, "%.1f", it)}") }
        b.mmmuVision?.let { add("MMMU: ${String.format(Locale.US, "%.1f", it)}%") }
        b.genEval?.let { add("GenEval: ${String.format(Locale.US, "%.2f", it)}") }
        b.werPercent?.let { add("WER: ${String.format(Locale.US, "%.1f", it)}%") }
        b.mosScore?.let { add("MOS: ${String.format(Locale.US, "%.2f", it)}") }
    }
    if (scoreLines.isNotEmpty()) appendLine(scoreLines.joinToString(" · "))
    val inCost = String.format(Locale.US, "%.2f", b.inputCostPer1m)
    val outCost = String.format(Locale.US, "%.2f", b.outputCostPer1m)
    val cacheCost = String.format(Locale.US, "%.3f", b.cachedCostPer1m)
    append("Цены /1M: вх $$inCost, исх $$outCost, кэш $$cacheCost · ")
    append("TTFT ${b.medianTtftMs} мс · ${b.medianTps.toInt()} т/с")
}
