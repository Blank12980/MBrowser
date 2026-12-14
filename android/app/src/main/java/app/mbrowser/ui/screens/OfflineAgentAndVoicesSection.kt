@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

private const val VOICE_ID_PREVIEW_LEN = 10

internal fun buildVoiceOptionLabels(voices: List<TtsVoice>): Map<String, String> {
    val nameCounts = voices.groupingBy { it.name }.eachCount()
    return voices.associate { v ->
        val label = if ((nameCounts[v.name] ?: 0) > 1) {
            "${v.name} (${v.voiceId.take(VOICE_ID_PREVIEW_LEN)})"
        } else {
            v.name
        }
        v.id to label
    }
}

@Composable
internal fun OfflineAgentModelCard(state: MBrowserUiState, viewModel: MBrowserViewModel) {
    val pack = viewModel.translation.offlineAgentPack
    val active by viewModel.translation.modelDownloads.collectAsStateWithLifecycle()
    val imports by viewModel.translation.modelImports.collectAsStateWithLifecycle()
    val revision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
    val installed = remember(revision) { viewModel.translation.isOfflineAgentInstalled() }
    val pending = remember(revision) { viewModel.translation.translationModels.hasPendingDownload(pack) }
    val transfer = active[OFFLINE_AGENT_ID] ?: imports[OFFLINE_AGENT_ID]
    val busy = state.isAgentBusy && state.agentSelectedModelId == OFFLINE_AGENT_ID
    val pickWeights = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.translation.importOfflineAgentWeights(uri)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SubheadTitle(stringResource(R.string.offline_assistant_label))
        MBrowserRuleList {
            RuleListRow(
                title = pack.displayTitle,
                detail = stringResource(if (installed) R.string.mod_offline_ready else R.string.mod_offline_size_sub),
                showChevron = false,
                showBottomDivider = false,
            )
        }
        if (transfer != null) ModelDownloadProgressTelemetry(transfer)
        MBrowserActionsRow {
            when {
                transfer != null -> MBrowserSecondaryButton(
                    label = stringResource(if (transfer.isImport) R.string.common_stop else R.string.common_pause),
                    onClick = { viewModel.translation.pauseModelTransfer(OFFLINE_AGENT_ID) },
                )
                installed -> {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.mod_open_assistant),
                        enabled = !state.isAgentBusy,
                        onClick = {
                            viewModel.agent.setAgentSelectedModel(OFFLINE_AGENT_ID)
                            viewModel.agent.openAgentSheet()
                        },
                    )
                    MBrowserDangerButton(
                        label = stringResource(R.string.mod_delete_weights),
                        enabled = !busy,
                        onClick = { viewModel.translation.deleteTranslationModel(OFFLINE_AGENT_ID) },
                    )
                }
                else -> {
                    MBrowserPrimaryButton(
                        label = stringResource(if (pending) R.string.common_resume else R.string.mod_download_model),
                        icon = MBrowserIcons.Download,
                        onClick = { viewModel.translation.downloadTranslationModel(OFFLINE_AGENT_ID) },
                    )
                    MBrowserTextButton(
                        label = stringResource(R.string.mod_import_gguf),
                        onClick = { pickWeights.launch(arrayOf("*/*")) },
                    )
                }
            }
        }
    }
}

internal fun LazyListScope.voicesTabItems(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    c: MBrowserExtendedColors,
    onEditVoice: (TtsVoice?) -> Unit,
) {
    val ttsModels = state.aiModels.filter { it.role == AiModelRole.TTS }
    if (ttsModels.isEmpty()) {
        item { NoTtsModelsWarningBox() }
    }
    if (state.ttsVoices.isEmpty()) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Headphones,
                title = stringResource(R.string.mod_voices_empty_title),
                detail = stringResource(R.string.mod_voices_empty_sub),
                actionLabel = stringResource(R.string.mod_add_voice),
                onAction = { onEditVoice(null) },
            )
        }
    } else {
        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
        items(state.ttsVoices, key = { it.id }) { voice ->
            RuleListRow(
                title = voice.name,
                detail = formatVoiceDetail(voice, ttsModels),
                leadingIcon = MBrowserIcons.Headphones,
                onClick = { onEditVoice(voice) },
                trailing = {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Close,
                        contentDescription = stringResource(R.string.mod_delete_voice_desc),
                        onClick = { viewModel.aiModels.tts.deleteTtsVoice(voice.id) },
                    )
                },
            )
        }
        item {
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.mod_add_voice),
                    icon = MBrowserIcons.Plus,
                    onClick = { onEditVoice(null) },
                )
            }
        }
    }
}

@Composable
private fun NoTtsModelsWarningBox() {
    Spacer(Modifier.height(12.dp))
    StatusBox(
        title = stringResource(R.string.mod_no_tts_models_title),
        detail = stringResource(R.string.mod_no_tts_models_sub),
        tone = SemanticTone.WARNING,
    )
}

private fun formatVoiceDetail(
    voice: TtsVoice,
    ttsModels: List<app.mbrowser.data.AiModelConfig>,
): String = buildString {
    val supportedModels = ttsModels.filter { it.id in voice.supportedModelIds }
    append("ID: ")
    append(voice.voiceId)
    append(" · ")
    append(
        if (supportedModels.isNotEmpty()) {
            supportedModels.joinToString(", ") { it.displayName }
        } else {
            appStr(R.string.mod_no_models_selected, "No models selected")
        },
    )
    if (voice.description.isNotBlank()) {
        append("\n")
        append(voice.description)
    }
}

@Composable
internal fun VoiceEditSheet(
    state: MBrowserUiState,
    editingVoice: TtsVoice?,
    voicePreselectedModelId: String?,
    activeEditingModelId: String?,
    viewModel: MBrowserViewModel,
    onLinkVoiceToModel: (modelId: String, voiceId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val ttsModels = remember(state.aiModels) {
        state.aiModels.filter { it.role == AiModelRole.TTS }
    }
    var voiceName by remember(editingVoice) { mutableStateOf(editingVoice?.name ?: "") }
    var voiceProviderId by remember(editingVoice) { mutableStateOf(editingVoice?.voiceId ?: "") }
    var voiceDescription by remember(editingVoice) { mutableStateOf(editingVoice?.description ?: "") }
    var selectedModelIds by remember(editingVoice, voicePreselectedModelId, ttsModels) {
        val initialIds = when {
            editingVoice != null -> editingVoice.supportedModelIds.filter { id -> ttsModels.any { it.id == id } }.toSet()
            voicePreselectedModelId != null -> setOf(voicePreselectedModelId).filter { id -> ttsModels.any { it.id == id } }.toSet()
            ttsModels.size == 1 -> setOf(ttsModels.first().id)
            else -> emptySet()
        }
        mutableStateOf(initialIds)
    }

    MBrowserBottomSheet(
        title = stringResource(if (editingVoice != null) R.string.mod_edit_voice else R.string.mod_new_voice),
        onDismiss = onDismiss,
    ) {
        MBrowserTextField(
            label = stringResource(R.string.search_name_label),
            value = voiceName,
            onValueChange = { voiceName = it },
            placeholder = stringResource(R.string.mod_voice_name_hint),
        )
        MBrowserTextField(
            label = stringResource(R.string.mod_voice_id_label),
            value = voiceProviderId,
            onValueChange = { voiceProviderId = it },
            placeholder = stringResource(R.string.mod_voice_id_hint),
        )
        MBrowserTextField(
            label = stringResource(R.string.mod_description_label),
            value = voiceDescription,
            onValueChange = { voiceDescription = it },
            singleLine = false,
            placeholder = stringResource(R.string.mod_voice_desc_hint),
        )

        if (ttsModels.isEmpty()) {
            StatusBox(
                title = stringResource(R.string.mod_no_tts_added_title),
                detail = stringResource(R.string.mod_no_tts_added_sub),
                tone = SemanticTone.NEUTRAL,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.mod_supported_models_count, selectedModelIds.size, ttsModels.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = c.ink,
                )
                if (ttsModels.size > 1) {
                    val allSelected = selectedModelIds.size == ttsModels.size
                    MBrowserTextButton(
                        label = stringResource(if (allSelected) R.string.mod_clear_all_sel else R.string.mod_select_all),
                        onClick = {
                            selectedModelIds = if (allSelected) emptySet() else ttsModels.map { it.id }.toSet()
                        },
                    )
                }
            }
            MBrowserRuleList {
                ttsModels.forEachIndexed { idx, model ->
                    val provName = viewModel.aiModels.resolveModelRuntime(model)?.provider?.name
                    val disabledSuffix = stringResource(R.string.mod_disabled_suffix)
                    val subtitle = buildString {
                        append(model.modelId)
                        if (!provName.isNullOrBlank()) {
                            append(" · ")
                            append(provName)
                        }
                        if (!model.enabled) append(disabledSuffix)
                    }
                    MBrowserToggleRow(
                        title = model.displayName,
                        subtitle = subtitle,
                        checked = model.id in selectedModelIds,
                        onCheckedChange = { checked ->
                            selectedModelIds = if (checked) selectedModelIds + model.id else selectedModelIds - model.id
                        },
                        showBottomDivider = idx < ttsModels.lastIndex,
                    )
                }
            }
            if (selectedModelIds.isEmpty()) {
                Text(
                    text = stringResource(R.string.mod_pick_one_model_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }

        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
                enabled = voiceName.isNotBlank() && voiceProviderId.isNotBlank(),
                onClick = {
                    val savedVoice = viewModel.aiModels.tts.addOrUpdateTtsVoice(
                        name = voiceName,
                        description = voiceDescription,
                        voiceId = voiceProviderId,
                        supportedModelIds = ttsModels.map { it.id }.filter { it in selectedModelIds },
                        existingId = editingVoice?.id,
                    )
                    if (activeEditingModelId != null && activeEditingModelId in savedVoice.supportedModelIds) {
                        onLinkVoiceToModel(activeEditingModelId, savedVoice.id)
                    }
                    onDismiss()
                },
            )
            MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}
