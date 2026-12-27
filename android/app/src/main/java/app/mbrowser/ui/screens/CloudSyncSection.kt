package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.findActivity
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val CLOUD_SYNC_MIN_KEY_LEN = 12

private val SYNC_SECTION_GAP = 10.dp

@Composable
internal fun CloudSyncSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val activity = LocalContext.current.findActivity()
    val syncState by viewModel.cloudSync.syncState.collectAsStateWithLifecycle()
    val biometricState by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val cfg = state.cloudSyncConfig
    var urlDraft by remember(cfg.endpointUrl) { mutableStateOf(cfg.endpointUrl) }
    var slotDraft by remember(cfg.slotId) { mutableStateOf(cfg.slotId) }
    var tokenDraft by remember { mutableStateOf("") }
    var passDraft by remember { mutableStateOf("") }
    var secretsVisible by remember { mutableStateOf(false) }

    LaunchedEffect(state.activeProfileId) { viewModel.cloudSync.refreshSecretsStatus() }

    Column(verticalArrangement = Arrangement.spacedBy(SYNC_SECTION_GAP)) {
        SubheadTitle(stringResource(R.string.sync_title))
        HairlineCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.sync_lead),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                val inVault = stringResource(R.string.sync_in_vault)
                val notSet = stringResource(R.string.sync_not_set)
                MBrowserMetricGrid(
                    items = listOf(
                        stringResource(R.string.sync_token_label) to if (syncState.hasSavedToken) inVault else notSet,
                        stringResource(R.string.sync_key_label) to if (syncState.hasSavedPassphrase) inVault else notSet,
                        stringResource(R.string.sync_revision_label) to cfg.lastRevision.take(8).ifBlank { "—" },
                        stringResource(R.string.sync_category_label) to formatSyncStamp(cfg.lastSyncedAtMs),
                    ),
                )
            }
        }

        CloudSyncStatusBanner(
            errorMessage = syncState.errorMessage,
            healthSummary = syncState.healthSummary,
            lastStatus = syncState.lastStatus,
        )

        MBrowserTextField(
            value = urlDraft,
            onValueChange = { urlDraft = it },
            label = stringResource(R.string.sync_worker_url_label),
            placeholder = "https://mbrowser-sync.<subdomain>.workers.dev",
            enabled = !syncState.isBusy,
        )
        MBrowserTextField(
            value = slotDraft,
            onValueChange = { slotDraft = it },
            label = stringResource(R.string.sync_slot_id_label),
            placeholder = "default",
            enabled = !syncState.isBusy,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.sync_save_url_slot),
                icon = MBrowserIcons.Check,
                enabled = !syncState.isBusy,
                onClick = {
                    viewModel.cloudSync.updateConfig {
                        copy(endpointUrl = urlDraft.trim(), slotId = slotDraft.trim().ifBlank { "default" })
                    }
                },
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.sync_check_worker),
                icon = MBrowserIcons.Globe,
                enabled = !syncState.isBusy,
                onClick = {
                    viewModel.cloudSync.updateConfig {
                        copy(endpointUrl = urlDraft.trim(), slotId = slotDraft.trim().ifBlank { "default" })
                    }
                    viewModel.cloudSync.testConnection()
                },
            )
        }

        MBrowserTextField(
            value = tokenDraft,
            onValueChange = { tokenDraft = it },
            label = stringResource(R.string.sync_bearer_token_field),
            placeholder = stringResource(
                if (syncState.hasSavedToken) R.string.sync_saved_replace_hint else R.string.sync_paste_token_hint,
            ),
            enabled = !syncState.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (secretsVisible) VisualTransformation.None else PasswordVisualTransformation(),
        )
        MBrowserTextField(
            value = passDraft,
            onValueChange = { passDraft = it },
            label = stringResource(R.string.sync_e2ee_key_field),
            placeholder = stringResource(
                if (syncState.hasSavedPassphrase) R.string.sync_saved_replace_hint else R.string.sync_min_12_chars,
            ),
            enabled = !syncState.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (secretsVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                MBrowserTextButton(
                    label = stringResource(if (secretsVisible) R.string.pass_hide else R.string.pass_show),
                    onClick = { secretsVisible = !secretsVisible },
                )
            },
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.sync_save_keys_vault),
                icon = MBrowserIcons.Key,
                enabled = !syncState.isBusy && (tokenDraft.isNotBlank() || passDraft.isNotBlank()),
                onClick = {
                    val cleanPass = passDraft
                    viewModel.cloudSync.saveSecrets(tokenDraft, passDraft)
                    if (cleanPass.isEmpty() || cleanPass.length >= CLOUD_SYNC_MIN_KEY_LEN) {
                        tokenDraft = ""
                        passDraft = ""
                    }
                },
            )
            if (syncState.hasSavedToken || syncState.hasSavedPassphrase) {
                MBrowserDangerButton(
                    label = stringResource(R.string.sync_clear_keys),
                    enabled = !syncState.isBusy,
                    onClick = { viewModel.cloudSync.clearSecrets() },
                )
            }
        }

        MBrowserRuleList {
            MBrowserToggleRow(
                title = stringResource(R.string.sync_scope_bookmarks_tabs),
                checked = cfg.includeBookmarks,
                enabled = !syncState.isBusy,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeBookmarks = v) } },
            )
            MBrowserToggleRow(
                title = stringResource(R.string.sync_scope_reading_list),
                checked = cfg.includeReadingList,
                enabled = !syncState.isBusy,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeReadingList = v) } },
            )
            MBrowserToggleRow(
                title = stringResource(R.string.sync_scope_books_shelves),
                checked = cfg.includeLibraryMetadata,
                enabled = !syncState.isBusy,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeLibraryMetadata = v) } },
            )
            MBrowserToggleRow(
                title = stringResource(R.string.sync_scope_opds),
                checked = cfg.includeOpdsCatalogs,
                enabled = !syncState.isBusy,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeOpdsCatalogs = v) } },
            )
            MBrowserToggleRow(
                title = stringResource(R.string.sync_scope_site_proxy_zoom),
                checked = cfg.includeProxyAndZoomRules,
                enabled = !syncState.isBusy,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeProxyAndZoomRules = v) } },
            )
            MBrowserToggleRow(
                title = stringResource(R.string.sync_scope_adblock_rules),
                checked = cfg.includeAdBlockCustomRules,
                enabled = !syncState.isBusy,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeAdBlockCustomRules = v) } },
            )
            MBrowserToggleRow(
                title = stringResource(R.string.sync_scope_passwords),
                subtitle = stringResource(R.string.sync_scope_passwords_sub),
                checked = cfg.includePasswords,
                enabled = !syncState.isBusy,
                showBottomDivider = false,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includePasswords = v) } },
            )
        }

        if (cfg.includePasswords && state.customization.biometricLockPasswords && !biometricState.passwordsUnlocked) {
            StatusBox(
                title = stringResource(R.string.sync_passwords_locked_title),
                detail = stringResource(R.string.sync_passwords_locked_sub),
                tone = SemanticTone.WARNING,
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.tabs_unlock_to_view),
                onClick = { activity?.let(viewModel.integrations::unlockPasswords) },
            )
        }

        MBrowserPrimaryButton(
            label = stringResource(if (syncState.isBusy) R.string.sync_syncing else R.string.sync_now),
            icon = MBrowserIcons.Refresh,
            enabled = !syncState.isBusy,
            onClick = {
                viewModel.cloudSync.updateConfig {
                    copy(endpointUrl = urlDraft.trim(), slotId = slotDraft.trim().ifBlank { "default" })
                }
                viewModel.cloudSync.syncNow()
            },
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.sync_pull_merge),
                icon = MBrowserIcons.Download,
                enabled = !syncState.isBusy,
                onClick = {
                    viewModel.cloudSync.updateConfig {
                        copy(endpointUrl = urlDraft.trim(), slotId = slotDraft.trim().ifBlank { "default" })
                    }
                    viewModel.cloudSync.pullAndMerge()
                },
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.sync_push_cloud),
                icon = MBrowserIcons.Share,
                enabled = !syncState.isBusy,
                onClick = {
                    viewModel.cloudSync.updateConfig {
                        copy(endpointUrl = urlDraft.trim(), slotId = slotDraft.trim().ifBlank { "default" })
                    }
                    viewModel.cloudSync.pushOnly()
                },
            )
        }
    }
}

@Composable
private fun CloudSyncStatusBanner(
    errorMessage: String?,
    healthSummary: String?,
    lastStatus: String?,
) {
    when {
        errorMessage != null -> StatusBox(stringResource(R.string.sync_error_title), errorMessage, SemanticTone.ERROR)
        lastStatus != null -> StatusBox(stringResource(R.string.sync_category_label), lastStatus, SemanticTone.POSITIVE)
        healthSummary != null -> StatusBox(stringResource(R.string.sync_connection_checked), healthSummary, SemanticTone.POSITIVE)
    }
}

private fun formatSyncStamp(timeMs: Long): String {
    if (timeMs <= 0L) return appStr(R.string.sync_never, "Never")
    return SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(timeMs))
}
