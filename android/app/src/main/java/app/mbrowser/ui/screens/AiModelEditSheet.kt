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
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelMetadata
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiProvider
import app.mbrowser.data.FISH_AUDIO_DEFAULT_SKILL_MD
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.engine.appStr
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

    val effortLow = stringResource(R.string.ai_effort_low)
    val reasoningOptions = listOf(
        "low" to effortLow,
        "medium" to stringResource(R.string.ai_effort_medium),
        "high" to stringResource(R.string.ai_effort_high),
        "none" to stringResource(R.string.ai_effort_off),
        "auto" to stringResource(R.string.ai_effort_auto),
    )
    val inheritLabel = stringResource(R.string.site_inherit)
    val routeOptions = listOf("" to inheritLabel, "direct" to stringResource(R.string.proxy_route_direct_label)) +
        state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

    MBrowserBottomSheet(title = stringResource(R.string.ai_model_config_title), onDismiss = onDismiss) {
        MBrowserSelectField(
            label = stringResource(R.string.ai_key_label),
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
            label = stringResource(R.string.ai_role_label),
            options = AiModelRole.entries,
            selected = role,
            optionLabel = { it.label },
            onSelect = { role = it },
        )
        MBrowserTextField(
            label = stringResource(R.string.ai_model_name_label),
            value = displayName,
            onValueChange = { displayName = it },
        )
        MBrowserTextField(
            label = stringResource(R.string.ai_model_id_label),
            value = modelId,
            onValueChange = { modelId = it },
            placeholder = if (role == AiModelRole.TTS) {
                stringResource(R.string.ai_tts_id_hint)
            } else "google/gemini-2.5-flash",
        )
        val primaryRoleLabel = stringResource(R.string.ai_role_primary)
        val fallbackRoleLabel = stringResource(R.string.ai_role_fallback)
        MBrowserSelectField(
            label = stringResource(R.string.ai_priority_label),
            options = listOf(1, 2),
            selected = priority,
            optionLabel = { p -> if (p == 1) primaryRoleLabel else fallbackRoleLabel },
            onSelect = { priority = it },
        )
        MBrowserSelectField(
            label = stringResource(R.string.loader_route),
            options = routeOptions.map { it.first },
            selected = proxyOverride,
            optionLabel = { key -> routeOptions.firstOrNull { it.first == key }?.second ?: inheritLabel },
            onSelect = { proxyOverride = it },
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
                label = stringResource(R.string.ai_subprovider_opt),
                value = preferredSubProvider,
                onValueChange = { preferredSubProvider = it },
            )
            if (role == AiModelRole.LLM || role == AiModelRole.DECISION || role == AiModelRole.IMAGE_GENERATE) {
                MBrowserSelectField(
                    label = stringResource(R.string.ai_reasoning_level),
                    options = reasoningOptions.map { it.second },
                    selected = reasoningOptions.firstOrNull { it.first == reasoningEffort }?.second ?: effortLow,
                    onSelect = { chosen ->
                        reasoningEffort = reasoningOptions.firstOrNull { it.second == chosen }?.first ?: "low"
                    },
                )
            }
            MBrowserToggleRow(
                title = stringResource(R.string.ai_vision_support),
                checked = supportsVision,
                onCheckedChange = { supportsVision = it },
                showBottomDivider = false,
            )
        }
        editingModel?.let { edited ->
            val latestModel = state.aiModels.firstOrNull { it.id == edited.id } ?: edited
            StatusBox(title = stringResource(R.string.ai_benchmarks_pricing), detail = buildModelBenchmarkSummary(latestModel))
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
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
                    label = stringResource(R.string.ai_refresh_benchmarks),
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
    val ttsAutoLabel = stringResource(R.string.ai_tts_auto_rec)
    val ttsFormatOptions = listOf(
        "auto" to ttsAutoLabel,
        "openai" to "OpenAI / OpenRouter (/audio/speech)",
        "fish_audio" to stringResource(R.string.ai_tts_fish_direct),
        "elevenlabs" to "ElevenLabs",
    )
    val autoLlmLabel = stringResource(R.string.ai_auto_select_llm)
    val llmOptions = listOf("" to autoLlmLabel) +
        state.aiModels.filter { it.enabled && it.role == AiModelRole.LLM }.map { it.id to it.displayName }
    val chunkMediumLabel = stringResource(R.string.ai_chunk_medium)
    val chunkSizeOptions = listOf(
        (200 to 450) to stringResource(R.string.ai_chunk_short),
        (250 to 600) to chunkMediumLabel,
        (500 to 1000) to stringResource(R.string.ai_chunk_long),
    )
    val bufferAheadOptions = listOf(
        1 to stringResource(R.string.ai_buf_1m),
        2 to stringResource(R.string.ai_buf_2m),
        3 to stringResource(R.string.ai_buf_3m),
        5 to stringResource(R.string.ai_buf_5m),
        10 to stringResource(R.string.ai_buf_10m),
        15 to stringResource(R.string.ai_buf_15m),
    )

    MBrowserSelectField(
        label = stringResource(R.string.ai_tts_api_format),
        options = ttsFormatOptions.map { it.second },
        selected = ttsFormatOptions.firstOrNull { it.first == ttsApiFormat }?.second ?: ttsAutoLabel,
        onSelect = { chosen ->
            onTtsApiFormatChange(ttsFormatOptions.firstOrNull { it.second == chosen }?.first ?: "auto")
        },
    )
    val effectiveBaseUrl = selectedKey?.baseUrlOverride ?: selectedProv?.baseUrl.orEmpty()
    if ("openrouter.ai" in effectiveBaseUrl.lowercase() && ttsApiFormat == "fish_audio") {
        Text(
            text = stringResource(R.string.ai_tts_openrouter_note),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
    val compatibleVoices = remember(state.ttsVoices, editingModel?.id) {
        editingModel?.let { voicesForTtsModel(state.ttsVoices, it.id) }.orEmpty()
    }
    if (compatibleVoices.isNotEmpty()) {
        val noneOption = stringResource(R.string.ai_voice_not_selected)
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
            label = stringResource(R.string.ai_voice_default),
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
                label = stringResource(R.string.ai_add_voice_for_model),
                icon = MBrowserIcons.Plus,
                onClick = { onAddVoiceForModel(editingModel.id) },
            )
        }
    }
    if (ttsDefaultVoiceEntityId.isBlank() || ttsVoiceId.isNotBlank()) {
        MBrowserTextField(
            label = stringResource(
                if (compatibleVoices.isNotEmpty()) R.string.ai_voice_ref_manual else R.string.ai_voice_ref_label,
            ),
            value = ttsVoiceId,
            onValueChange = onTtsVoiceIdChange,
            placeholder = stringResource(R.string.ai_voice_ref_hint),
        )
    }
    StatusBox(
        title = stringResource(R.string.ai_tts_skill_label),
        detail = if (ttsSkillContent.isNotBlank()) {
            stringResource(
                R.string.ai_tts_skill_attached,
                ttsSkillName.ifBlank { "tts_skill.md" },
                ttsSkillContent.length,
            )
        } else {
            stringResource(R.string.ai_tts_skill_none)
        },
        tone = if (ttsSkillContent.isNotBlank()) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
    )
    MBrowserActionsRow {
        MBrowserSecondaryButton(label = stringResource(R.string.ai_pick_md), icon = MBrowserIcons.File, onClick = onPickSkill)
        MBrowserTextButton(
            label = stringResource(if (ttsSkillContent.isNotBlank()) R.string.common_edit else R.string.ai_create_md),
            onClick = onOpenSkillEditor,
        )
        MBrowserTextButton(label = stringResource(R.string.ai_fish_template), onClick = onApplyFishTemplate)
        if (ttsSkillContent.isNotBlank()) {
            MBrowserTextButton(label = stringResource(R.string.home_remove_item), onClick = onClearSkill)
        }
    }
    MBrowserSelectField(
        label = stringResource(R.string.ai_tts_llm_label),
        options = llmOptions.map { it.second },
        selected = llmOptions.firstOrNull { it.first == ttsMarkupLlmId }?.second ?: autoLlmLabel,
        onSelect = { chosen ->
            onTtsMarkupLlmChange(llmOptions.firstOrNull { it.second == chosen }?.first ?: "")
        },
    )
    MBrowserSelectField(
        label = stringResource(R.string.ai_tts_chunk_size),
        options = chunkSizeOptions.map { it.second },
        selected = chunkSizeOptions.firstOrNull { it.first == (ttsChunkMin to ttsChunkMax) }?.second
            ?: chunkMediumLabel,
        onSelect = { chosen ->
            val pair = chunkSizeOptions.firstOrNull { it.second == chosen }?.first ?: (250 to 600)
            onTtsChunkRangeChange(pair.first, pair.second)
        },
    )
    MBrowserSelectField(
        label = stringResource(R.string.ai_tts_preload_buffer),
        options = bufferAheadOptions.map { it.second },
        selected = bufferAheadOptions.firstOrNull { it.first == ttsBufferAheadMinutes }?.second
            ?: stringResource(R.string.ai_mins_short, ttsBufferAheadMinutes),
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
    MBrowserBottomSheet(title = stringResource(R.string.ai_skill_editor_title), onDismiss = onDismiss) {
        MBrowserTextField(
            label = stringResource(R.string.ai_skill_filename),
            value = draftName,
            onValueChange = { draftName = it },
            placeholder = "fish_audio_skill.md",
        )
        MBrowserTextField(
            label = stringResource(R.string.ai_skill_markdown),
            value = draftContent,
            onValueChange = { draftContent = it },
            singleLine = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.ai_apply_skill),
                enabled = draftContent.isNotBlank(),
                onClick = {
                    val (savedName, savedPath) = viewModel.aiModels.tts.saveTtsSkillMarkdown(draftName, draftContent)
                    onApply(savedName, savedPath, draftContent)
                },
            )
            MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}

private fun buildModelBenchmarkSummary(model: AiModelConfig): String = buildString {
    val b = model.benchmark
    appendLine(
        appStr(
            R.string.ai_benchmark_meta,
            "Source: %1\$s · Provider: %2\$s · Context: %3\$d",
            b.source,
            b.provider,
            b.contextWindow,
        ),
    )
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
    append(
        appStr(
            R.string.ai_pricing_line,
            "Pricing /1M: in \$%1\$s, out \$%2\$s, cache \$%3\$s · TTFT %4\$d ms · %5\$d t/s",
            inCost,
            outCost,
            cacheCost,
            b.medianTtftMs,
            b.medianTps.toInt(),
        ),
    )
}
