@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.LocalLlmConfig
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.viewmodel.MBrowserViewModel

private const val DEFAULT_CTX_SIZE = 4096
private const val MIN_CTX_SIZE = 512
private const val MAX_CTX_SIZE = 32768
private const val MIN_TOKENS = 32
private const val MAX_TOKENS = 4096
private const val DEFAULT_TOKENS = 768
private const val MAX_THREADS = 16
private const val DEFAULT_TEMP = 0.6f
private const val MAX_TEMP = 2.0f
private const val DEFAULT_TOP_P = 0.9f
private const val MIN_TOP_P = 0.05f
private const val DEFAULT_REPEAT = 1.08f
private const val MAX_REPEAT = 1.5f

@Composable
internal fun LocalModelConfigSheet(
    entry: LocalLlmEntry,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val cfg = entry.config
    var ctxInput by remember(entry.id) { mutableStateOf(cfg.ctxSize.toString()) }
    var threadsInput by remember(entry.id) { mutableStateOf(cfg.threads.toString()) }
    var maxTokensInput by remember(entry.id) { mutableStateOf(cfg.maxTokens.toString()) }
    var tempInput by remember(entry.id) { mutableStateOf(cfg.temperature.toString()) }
    var topPInput by remember(entry.id) { mutableStateOf(cfg.topP.toString()) }
    var repeatInput by remember(entry.id) { mutableStateOf(cfg.repeatPenalty.toString()) }
    var kvQuantized by remember(entry.id) { mutableStateOf(cfg.kvQuantized) }
    var systemPrompt by remember(entry.id) { mutableStateOf(cfg.systemPrompt) }

    MBrowserBottomSheet(title = entry.displayName, onDismiss = onDismiss) {
        Text(
            text = stringResource(R.string.llm_config_lead),
            style = MaterialTheme.typography.bodySmall,
            color = MBrowserColors.inkSecondary,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MBrowserTextField(
                value = ctxInput,
                onValueChange = { ctxInput = it.filter(Char::isDigit) },
                label = stringResource(R.string.llm_ctx_size),
                modifier = Modifier.weight(1f),
            )
            MBrowserTextField(
                value = threadsInput,
                onValueChange = { threadsInput = it.filter(Char::isDigit) },
                label = stringResource(R.string.llm_threads),
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MBrowserTextField(
                value = maxTokensInput,
                onValueChange = { maxTokensInput = it.filter(Char::isDigit) },
                label = stringResource(R.string.llm_max_tokens),
                modifier = Modifier.weight(1f),
            )
            MBrowserTextField(
                value = tempInput,
                onValueChange = { tempInput = it },
                label = stringResource(R.string.llm_temperature),
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MBrowserTextField(
                value = topPInput,
                onValueChange = { topPInput = it },
                label = stringResource(R.string.llm_top_p_label),
                modifier = Modifier.weight(1f),
            )
            MBrowserTextField(
                value = repeatInput,
                onValueChange = { repeatInput = it },
                label = stringResource(R.string.llm_repeat_penalty_label),
                modifier = Modifier.weight(1f),
            )
        }
        MBrowserToggleRow(
            title = stringResource(R.string.llm_kv_q8),
            subtitle = stringResource(R.string.llm_kv_q8_sub),
            checked = kvQuantized,
            onCheckedChange = { kvQuantized = it },
        )
        MBrowserTextField(
            value = systemPrompt,
            onValueChange = { systemPrompt = it },
            label = stringResource(R.string.llm_extra_prompt),
            singleLine = false,
            minLines = 2,
            maxLines = 4,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
                onClick = {
                    val updated = LocalLlmConfig(
                        ctxSize = (ctxInput.toIntOrNull() ?: DEFAULT_CTX_SIZE).coerceIn(MIN_CTX_SIZE, MAX_CTX_SIZE),
                        threads = (threadsInput.toIntOrNull() ?: 0).coerceIn(0, MAX_THREADS),
                        maxTokens = (maxTokensInput.toIntOrNull() ?: DEFAULT_TOKENS).coerceIn(MIN_TOKENS, MAX_TOKENS),
                        temperature = (tempInput.replace(',', '.').toFloatOrNull() ?: DEFAULT_TEMP).coerceIn(0f, MAX_TEMP),
                        topP = (topPInput.replace(',', '.').toFloatOrNull() ?: DEFAULT_TOP_P).coerceIn(MIN_TOP_P, 1f),
                        repeatPenalty = (repeatInput.replace(',', '.').toFloatOrNull() ?: DEFAULT_REPEAT).coerceIn(1f, MAX_REPEAT),
                        kvQuantized = kvQuantized,
                        systemPrompt = systemPrompt.trim(),
                        chatTemplateOverride = cfg.chatTemplateOverride,
                    )
                    viewModel.translation.localLlms.updateConfig(entry.id, updated)
                    onDismiss()
                },
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.llm_open_in_assistant),
                onClick = {
                    viewModel.agent.setAgentSelectedModel(entry.routingId)
                    onDismiss()
                    viewModel.agent.openAgentSheet()
                },
            )
            MBrowserTextButton(
                label = stringResource(R.string.common_reset),
                onClick = {
                    viewModel.translation.localLlms.updateConfig(entry.id, LocalLlmConfig())
                    onDismiss()
                },
            )
        }
    }
}
