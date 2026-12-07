@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.AiProvider
import app.mbrowser.data.DefaultData
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun ProviderEditSheet(
    state: MBrowserUiState,
    editingProvider: AiProvider?,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    var name by remember(editingProvider) { mutableStateOf(editingProvider?.name ?: "") }
    var baseUrl by remember(editingProvider) { mutableStateOf(editingProvider?.baseUrl ?: "") }
    var proxyId by remember(editingProvider) { mutableStateOf(editingProvider?.defaultProxyProfileId ?: "global") }
    var supportsSub by remember(editingProvider) { mutableStateOf(editingProvider?.supportsSubProviders ?: false) }
    var notes by remember(editingProvider) { mutableStateOf(editingProvider?.notes ?: "") }

    val presetNames = listOf("Вручную") + DefaultData.providerPresets.map { it.name }
    val routeOptions = listOf("global" to "Наследовать", "direct" to "Прямой") +
        state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

    MBrowserBottomSheet(
        title = "Настройка провайдера",
        onDismiss = onDismiss,
    ) {
        if (editingProvider == null) {
            MBrowserSelectField(
                label = "Шаблон провайдера",
                options = presetNames,
                selected = DefaultData.providerPresets.firstOrNull { it.name == name }?.name ?: "Вручную",
                onSelect = { chosen ->
                    DefaultData.providerPresets.firstOrNull { it.name == chosen }?.let { tpl ->
                        name = tpl.name
                        baseUrl = tpl.baseUrl
                        supportsSub = tpl.supportsSubProviders
                    }
                },
            )
        }
        MBrowserTextField(label = "Название", value = name, onValueChange = { name = it })
        MBrowserTextField(
            label = "Базовый URL",
            value = baseUrl,
            onValueChange = { baseUrl = it },
            placeholder = "https://openrouter.ai/api/v1",
        )
        MBrowserSelectField(
            label = "Маршрут",
            options = routeOptions.map { it.second },
            selected = routeOptions.firstOrNull { it.first == proxyId }?.second ?: "Наследовать",
            onSelect = { chosen ->
                proxyId = routeOptions.firstOrNull { it.second == chosen }?.first ?: "global"
            },
        )
        MBrowserToggleRow(
            title = "Подпровайдеры",
            subtitle = "Например, через OpenRouter",
            checked = supportsSub,
            onCheckedChange = { supportsSub = it },
            showBottomDivider = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Сохранить",
                enabled = name.isNotBlank() && baseUrl.isNotBlank(),
                onClick = {
                    viewModel.aiModels.addOrUpdateProvider(
                        name,
                        baseUrl,
                        proxyId,
                        supportsSub,
                        notes,
                        editingProvider?.id,
                    )
                    onDismiss()
                },
            )
        }
    }
}

@Composable
internal fun ApiKeyEditSheet(
    state: MBrowserUiState,
    editingKey: AiApiKey?,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    var selectedProvId by remember(editingKey) {
        mutableStateOf(editingKey?.providerId ?: state.aiProviders.firstOrNull()?.id.orEmpty())
    }
    val selectedProvider = state.aiProviders.firstOrNull { it.id == selectedProvId }
    var label by remember(editingKey) { mutableStateOf(editingKey?.label ?: "") }
    var secret by remember(editingKey) { mutableStateOf(editingKey?.secretKey ?: "") }
    var baseUrlOverride by remember(selectedProvId, editingKey) {
        mutableStateOf(editingKey?.baseUrlOverride ?: selectedProvider?.baseUrl.orEmpty())
    }
    var proxyOverride by remember(editingKey) { mutableStateOf(editingKey?.proxyProfileIdOverride ?: "") }

    val routeOptions = listOf("" to "Наследовать", "direct" to "Прямой") +
        state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

    MBrowserBottomSheet(
        title = "Настройка ключа",
        onDismiss = onDismiss,
    ) {
        MBrowserSelectField(
            label = "Провайдер",
            options = state.aiProviders.map { it.name },
            selected = selectedProvider?.name ?: "",
            onSelect = { chosen ->
                state.aiProviders.firstOrNull { it.name == chosen }?.let { selectedProvId = it.id }
            },
        )
        MBrowserTextField(label = "Название ключа", value = label, onValueChange = { label = it })
        MBrowserTextField(
            label = "Ключ API",
            value = secret,
            onValueChange = { secret = it },
            visualTransformation = PasswordVisualTransformation(),
        )
        MBrowserTextField(
            label = "Base URL (опционально)",
            value = baseUrlOverride,
            onValueChange = { baseUrlOverride = it },
        )
        MBrowserSelectField(
            label = "Маршрут",
            options = routeOptions.map { it.second },
            selected = routeOptions.firstOrNull { it.first == proxyOverride }?.second ?: "Наследовать",
            onSelect = { chosen ->
                proxyOverride = routeOptions.firstOrNull { it.second == chosen }?.first ?: ""
            },
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Сохранить",
                enabled = selectedProvId.isNotBlank() && secret.isNotBlank(),
                onClick = {
                    viewModel.aiModels.addOrUpdateApiKey(
                        label = label,
                        providerId = selectedProvId,
                        secretKey = secret,
                        baseUrlOverride = baseUrlOverride,
                        proxyProfileIdOverride = proxyOverride.ifBlank { null },
                        existingId = editingKey?.id,
                    )
                    onDismiss()
                },
            )
        }
    }
}
