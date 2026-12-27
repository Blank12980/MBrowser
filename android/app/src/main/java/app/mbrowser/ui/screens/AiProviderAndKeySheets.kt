@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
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

    val manualLabel = stringResource(R.string.ai_provider_manual)
    val presetNames = listOf(manualLabel) + DefaultData.providerPresets.map { it.name }
    val inheritLabel = stringResource(R.string.site_inherit)
    val routeOptions = listOf(
        "global" to inheritLabel,
        "direct" to stringResource(R.string.proxy_route_direct_label),
    ) + state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

    MBrowserBottomSheet(
        title = stringResource(R.string.ai_provider_setup_title),
        onDismiss = onDismiss,
    ) {
        if (editingProvider == null) {
            MBrowserSelectField(
                label = stringResource(R.string.ai_provider_template),
                options = presetNames,
                selected = DefaultData.providerPresets.firstOrNull { it.name == name }?.name ?: manualLabel,
                onSelect = { chosen ->
                    DefaultData.providerPresets.firstOrNull { it.name == chosen }?.let { tpl ->
                        name = tpl.name
                        baseUrl = tpl.baseUrl
                        supportsSub = tpl.supportsSubProviders
                    }
                },
            )
        }
        MBrowserTextField(label = stringResource(R.string.search_name_label), value = name, onValueChange = { name = it })
        MBrowserTextField(
            label = stringResource(R.string.ai_base_url),
            value = baseUrl,
            onValueChange = { baseUrl = it },
            placeholder = "https://openrouter.ai/api/v1",
        )
        MBrowserSelectField(
            label = stringResource(R.string.loader_route),
            options = routeOptions.map { it.first },
            selected = proxyId,
            optionLabel = { key -> routeOptions.firstOrNull { it.first == key }?.second ?: inheritLabel },
            onSelect = { proxyId = it },
        )
        MBrowserToggleRow(
            title = stringResource(R.string.ai_subproviders),
            subtitle = stringResource(R.string.ai_subproviders_hint),
            checked = supportsSub,
            onCheckedChange = { supportsSub = it },
            showBottomDivider = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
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
    var baseUrlOverride by remember(editingKey) {
        mutableStateOf(editingKey?.baseUrlOverride ?: selectedProvider?.baseUrl.orEmpty())
    }
    var proxyOverride by remember(editingKey) { mutableStateOf(editingKey?.proxyProfileIdOverride ?: "") }

    val inheritLabel = stringResource(R.string.site_inherit)
    val routeOptions = listOf(
        "" to inheritLabel,
        "direct" to stringResource(R.string.proxy_route_direct_label),
    ) + state.proxyProfiles.filter { it.id != "direct" }.map { it.id to it.name }

    MBrowserBottomSheet(
        title = stringResource(R.string.ai_key_setup_title),
        onDismiss = onDismiss,
    ) {
        MBrowserSelectField(
            label = stringResource(R.string.ai_provider_label),
            options = state.aiProviders.map { it.id },
            selected = selectedProvId,
            optionLabel = { id -> state.aiProviders.firstOrNull { it.id == id }?.name ?: id },
            onSelect = { chosenId ->
                if (chosenId != selectedProvId) {
                    selectedProvId = chosenId
                    baseUrlOverride = state.aiProviders.firstOrNull { it.id == chosenId }?.baseUrl.orEmpty()
                }
            },
        )
        MBrowserTextField(label = stringResource(R.string.ai_key_name_label), value = label, onValueChange = { label = it })
        MBrowserTextField(
            label = stringResource(R.string.ai_api_key_label),
            value = secret,
            onValueChange = { secret = it },
            visualTransformation = PasswordVisualTransformation(),
        )
        MBrowserTextField(
            label = stringResource(R.string.ai_base_url_opt),
            value = baseUrlOverride,
            onValueChange = { baseUrlOverride = it },
        )
        MBrowserSelectField(
            label = stringResource(R.string.loader_route),
            options = routeOptions.map { it.first },
            selected = proxyOverride,
            optionLabel = { key -> routeOptions.firstOrNull { it.first == key }?.second ?: inheritLabel },
            onSelect = { proxyOverride = it },
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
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
