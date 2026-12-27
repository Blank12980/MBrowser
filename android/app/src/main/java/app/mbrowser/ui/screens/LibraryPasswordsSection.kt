@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.findActivity
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun PasswordsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
    showAddSheet: Boolean,
    onDismissAddSheet: () -> Unit,
) {
    val c = MBrowserColors
    val biometric by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context.findActivity()
    val locked = state.customization.biometricLockPasswords && !biometric.passwordsUnlocked

    var editTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }
    var detailTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }

    if (locked) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.screen_library)) }
            item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
            item { Spacer(Modifier.height(16.dp)) }
            item {
                BiometricLockGate(
                    title = stringResource(R.string.pass_locked_title),
                    subtitle = stringResource(R.string.pass_locked_sub),
                    onUnlock = { activity?.let(viewModel.integrations::unlockPasswords) },
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader(stringResource(R.string.screen_library)) }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.pass_vault_header),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            Spacer(Modifier.height(10.dp))
        }
        if (state.passwords.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Key,
                    title = stringResource(R.string.pass_empty_title),
                    detail = stringResource(R.string.pass_empty_sub),
                )
            }
        } else {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.passwords, key = { it.id }) { pwd ->
                RuleListRow(
                    title = pwd.domain,
                    detail = pwd.username.ifBlank { stringResource(R.string.pass_saved_login_fallback) },
                    leadingIcon = MBrowserIcons.Key,
                    onClick = { detailTarget = pwd },
                )
            }
        }
    }

    detailTarget?.let { pwd ->
        PasswordDetailSheet(
            pwd = pwd,
            viewModel = viewModel,
            onDismiss = { detailTarget = null },
            onEdit = {
                editTarget = pwd
                detailTarget = null
            },
        )
    }

    if (showAddSheet || editTarget != null) {
        PasswordEditSheet(
            editTarget = editTarget,
            viewModel = viewModel,
            onDismiss = {
                editTarget = null
                onDismissAddSheet()
            },
        )
    }
}

@Composable
private fun PasswordDetailSheet(
    pwd: PasswordVaultEntry,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
) {
    val c = MBrowserColors
    var confirmDelete by remember(pwd.id) { mutableStateOf(false) }
    var revealPassword by remember(pwd.id) { mutableStateOf(false) }
    MBrowserBottomSheet(title = stringResource(R.string.pass_actions_title), onDismiss = onDismiss) {
        Text(pwd.domain, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        if (pwd.username.isNotBlank()) {
            Text(stringResource(R.string.pass_login_detail, pwd.username), style = MaterialTheme.typography.bodyMedium, color = c.ink)
        }
        MBrowserTextField(
            label = stringResource(R.string.prompt_password_label),
            value = pwd.password,
            onValueChange = {},
            readOnly = true,
            visualTransformation = if (revealPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                MBrowserTextButton(
                    label = stringResource(if (revealPassword) R.string.pass_hide else R.string.pass_show),
                    onClick = { revealPassword = !revealPassword },
                )
            },
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.pass_autofill_btn),
                onClick = {
                    viewModel.library.autofillPassword(pwd)
                    onDismiss()
                },
            )
            MBrowserTextButton(
                label = stringResource(R.string.common_copy),
                onClick = {
                    viewModel.geckoEngine.actions.copyToClipboard(
                        appStr(R.string.prompt_password_label, "Password"),
                        pwd.password,
                        sensitive = true,
                    )
                },
            )
            MBrowserTextButton(label = stringResource(R.string.common_edit), onClick = onEdit)
            MBrowserDangerButton(
                label = stringResource(R.string.common_delete),
                onClick = { confirmDelete = true },
            )
        }
    }
    if (confirmDelete) {
        ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            detail = pwd.domain,
            onConfirm = {
                viewModel.library.deletePassword(pwd.id)
                onDismiss()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun PasswordEditSheet(
    editTarget: PasswordVaultEntry?,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    var domain by remember(editTarget) { mutableStateOf(editTarget?.domain ?: "") }
    var user by remember(editTarget) { mutableStateOf(editTarget?.username ?: "") }
    var pass by remember(editTarget) { mutableStateOf(editTarget?.password ?: "") }
    var note by remember(editTarget) { mutableStateOf(editTarget?.note ?: "") }

    MBrowserBottomSheet(title = stringResource(R.string.pass_entry_title), onDismiss = onDismiss) {
        MBrowserTextField(label = stringResource(R.string.pass_domain_label), value = domain, onValueChange = { domain = it })
        MBrowserTextField(label = stringResource(R.string.opds_username_short), value = user, onValueChange = { user = it })
        MBrowserTextField(
            label = stringResource(R.string.prompt_password_label),
            value = pass,
            onValueChange = { pass = it },
            visualTransformation = PasswordVisualTransformation(),
        )
        MBrowserTextField(label = stringResource(R.string.bm_note_label), value = note, onValueChange = { note = it })
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
                enabled = domain.isNotBlank() && pass.isNotBlank(),
                onClick = {
                    viewModel.library.savePassword(domain, user, pass, note, editTarget?.id)
                    onDismiss()
                },
            )
        }
    }
}
