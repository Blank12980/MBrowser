package app.mbrowser.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.engine.BackupProgress
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.findActivity
import app.mbrowser.viewmodel.DataBackupUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LIST_TOP_PAD = 10.dp
private val LIST_BOTTOM_PAD = 28.dp
private val SECTION_GAP = 12.dp
private val SMALL_GAP = 8.dp
private const val PASSPHRASE_MIN_CHARS = 12
private const val FLOAT_PERCENT = 1f

@Composable
fun DataBackupScreen(
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val backupState by viewModel.dataBackupState.collectAsStateWithLifecycle()
    val uiState by viewModel.stableUiState.collectAsStateWithLifecycle()
    val biometricState by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    var exportPass by remember { mutableStateOf("") }
    var importPass by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var showConfirmImport by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.updates.refreshBackupEstimate() }

    val grantUri = { uri: Uri ->
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { grantUri(uri); viewModel.updates.exportBrowserData(uri, exportPass) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { grantUri(uri); localError = null; viewModel.updates.inspectBackupFolder(uri) }
    }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        DataBackupListContent(
            hPad = hPad,
            state = uiState,
            viewModel = viewModel,
            backupState = backupState,
            exportPassphrase = exportPass,
            importPassphrase = importPass,
            localError = localError,
            onExportPassphraseChange = { exportPass = it; localError = null },
            onImportPassphraseChange = { importPass = it; localError = null },
            onUpdateOptions = viewModel.updates::updateBackupOptions,
            onCancel = viewModel.updates::cancelBackupOperation,
            onRestart = { viewModel.updates.restartForRestoredData(context) },
            onStartExport = {
                val needPass = backupState.options.includeGeckoSession ||
                    (backupState.options.includeVault && (backupState.estimate?.vaultEntryCount ?: 1) > 0)
                val vaultLocked = backupState.options.includeVault &&
                    uiState.customization.biometricLockPasswords &&
                    !biometricState.passwordsUnlocked
                if (vaultLocked) {
                    if (activity != null) viewModel.integrations.unlockPasswords(activity)
                    else {
                        localError = appStr(
                            R.string.backup_unlock_passwords_first,
                            "Unlock passwords with biometrics before exporting vault.",
                        )
                    }
                } else if (needPass && exportPass.length < PASSPHRASE_MIN_CHARS) {
                    localError = appStr(
                        R.string.backup_passphrase_short_err,
                        "Set an encryption passphrase of at least %1\$d characters.",
                        PASSPHRASE_MIN_CHARS,
                    )
                } else {
                    localError = null
                    viewModel.integrations.suppressNextBackgroundLockForSystemPicker()
                    exportLauncher.launch(null)
                }
            },
            onPickImportFolder = {
                viewModel.integrations.suppressNextBackgroundLockForSystemPicker()
                importLauncher.launch(null)
            },
            onRequestImport = {
                val needPass = backupState.inspectedManifest?.let {
                    it.hasEncryptedVault || it.payloadEncrypted
                } == true
                if (needPass && importPass.isEmpty()) {
                    localError = appStr(
                        R.string.backup_enter_export_pass,
                        "Enter the encryption passphrase used during export.",
                    )
                } else { localError = null; showConfirmImport = true }
            },
        )
    }

    if (showConfirmImport) {
        BackupConfirmImportSheet(backupState, onDismiss = { showConfirmImport = false }) {
            showConfirmImport = false
            viewModel.updates.importBrowserData(importPass)
        }
    }
}

@Composable
private fun DataBackupListContent(
    hPad: androidx.compose.ui.unit.Dp,
    state: app.mbrowser.viewmodel.MBrowserUiState,
    viewModel: MBrowserViewModel,
    backupState: DataBackupUiState,
    exportPassphrase: String,
    importPassphrase: String,
    localError: String?,
    onExportPassphraseChange: (String) -> Unit,
    onImportPassphraseChange: (String) -> Unit,
    onUpdateOptions: (app.mbrowser.engine.BackupOptions) -> Unit,
    onCancel: () -> Unit,
    onRestart: () -> Unit,
    onStartExport: () -> Unit,
    onPickImportFolder: () -> Unit,
    onRequestImport: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
        contentPadding = PaddingValues(top = LIST_TOP_PAD, bottom = LIST_BOTTOM_PAD),
        verticalArrangement = Arrangement.spacedBy(SMALL_GAP),
    ) {
        item {
            SectionIntroHeader(
                stringResource(R.string.screen_backup),
                stringResource(R.string.backup_lead),
            )
        }
        item {
            BackupStatusBannerSection(backupState, localError, onCancel, onRestart)
        }
        item {
            BackupExportSection(
                state = backupState,
                passphrase = exportPassphrase,
                onPassphraseChange = onExportPassphraseChange,
                onToggleVault = { v -> onUpdateOptions(backupState.options.copy(includeVault = v)) },
                onToggleGecko = { v -> onUpdateOptions(backupState.options.copy(includeGeckoSession = v)) },
                onToggleModels = { v -> onUpdateOptions(backupState.options.copy(includeModels = v)) },
                onStartExport = onStartExport,
            )
        }
        item {
            BackupImportSection(
                state = backupState,
                passphrase = importPassphrase,
                onPassphraseChange = onImportPassphraseChange,
                onPickFolder = onPickImportFolder,
                onRequestImport = onRequestImport,
            )
        }
        item {
            CloudSyncSection(state = state, viewModel = viewModel)
        }
    }
}

@Composable
private fun BackupStatusBannerSection(
    state: DataBackupUiState,
    localError: String?,
    onCancel: () -> Unit,
    onRestart: () -> Unit,
) {
    val activeError = localError ?: state.errorMessage
    val progress = state.progress
    Column(verticalArrangement = Arrangement.spacedBy(SECTION_GAP)) {
        when {
            state.restartRequired -> {
                StatusBox(
                    title = stringResource(R.string.backup_restart_required_title),
                    detail = state.lastSuccessMessage ?: stringResource(R.string.backup_restart_required_sub),
                    tone = SemanticTone.POSITIVE,
                )
                MBrowserPrimaryButton(
                    label = stringResource(R.string.backup_restart_browser),
                    icon = MBrowserIcons.Refresh,
                    onClick = onRestart,
                )
            }
            state.isBusy && progress != null -> {
                StatusBox(
                    title = progress.stage,
                    detail = formatBackupProgressDetail(progress),
                    tone = SemanticTone.NEUTRAL,
                )
                val fraction = if (progress.totalBytes > 0L) {
                    (progress.processedBytes.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, FLOAT_PERCENT)
                } else null
                MBrowserProgressBar(progress = fraction)
                MBrowserSecondaryButton(label = stringResource(R.string.common_cancel), icon = MBrowserIcons.Close, onClick = onCancel)
            }
            activeError != null -> StatusBox(stringResource(R.string.backup_op_error), activeError, SemanticTone.ERROR)
            state.lastSuccessMessage != null -> StatusBox(
                stringResource(R.string.common_done),
                state.lastSuccessMessage,
                SemanticTone.POSITIVE,
            )
            else -> StatusBox(
                title = stringResource(R.string.backup_transfer_title),
                detail = stringResource(R.string.backup_transfer_detail),
                tone = SemanticTone.NEUTRAL,
            )
        }
    }
}

@Composable
private fun BackupExportSection(
    state: DataBackupUiState,
    passphrase: String,
    onPassphraseChange: (String) -> Unit,
    onToggleVault: (Boolean) -> Unit,
    onToggleGecko: (Boolean) -> Unit,
    onToggleModels: (Boolean) -> Unit,
    onStartExport: () -> Unit,
) {
    val est = state.estimate
    Column(verticalArrangement = Arrangement.spacedBy(SECTION_GAP)) {
        SubheadTitle(stringResource(R.string.backup_export_title))
        MBrowserMetricGrid(
            items = listOf(
                stringResource(R.string.backup_stat_profiles_media) to (est?.let { formatFileSizeRu(it.profilesAndMediaBytes) } ?: "—"),
                stringResource(R.string.backup_stat_cookies_gecko) to (est?.let { formatFileSizeRu(it.geckoBytes) } ?: "—"),
                stringResource(R.string.backup_stat_ai_ocr) to (est?.let { formatFileSizeRu(it.modelsBytes) } ?: "—"),
                stringResource(R.string.backup_stat_passwords_keys) to (
                    est?.let { stringResource(R.string.backup_vault_entries, it.vaultEntryCount) } ?: "—"
                    ),
            ),
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = stringResource(R.string.backup_toggle_vault_title),
                subtitle = stringResource(R.string.backup_toggle_vault_sub),
                checked = state.options.includeVault,
                onCheckedChange = onToggleVault,
            )
            MBrowserToggleRow(
                title = stringResource(R.string.backup_toggle_gecko_title),
                subtitle = stringResource(R.string.backup_toggle_gecko_sub),
                checked = state.options.includeGeckoSession,
                onCheckedChange = onToggleGecko,
            )
            MBrowserToggleRow(
                title = stringResource(R.string.backup_toggle_models_title),
                subtitle = stringResource(R.string.backup_toggle_models_sub),
                checked = state.options.includeModels,
                showBottomDivider = false,
                onCheckedChange = onToggleModels,
            )
        }
        if (state.options.includeVault || state.options.includeGeckoSession) {
            BackupPassphraseField(
                label = stringResource(R.string.backup_export_pass_label),
                value = passphrase,
                enabled = !state.isBusy,
                onValueChange = onPassphraseChange,
            )
        }
        MBrowserPrimaryButton(
            label = stringResource(R.string.backup_choose_folder_export),
            icon = MBrowserIcons.Archive,
            enabled = !state.isBusy,
            onClick = onStartExport,
        )
    }
}

@Composable
private fun BackupImportSection(
    state: DataBackupUiState,
    passphrase: String,
    onPassphraseChange: (String) -> Unit,
    onPickFolder: () -> Unit,
    onRequestImport: () -> Unit,
) {
    val c = MBrowserColors
    val manifest = state.inspectedManifest
    Column(verticalArrangement = Arrangement.spacedBy(SECTION_GAP)) {
        SubheadTitle(stringResource(R.string.backup_import_title))
        MBrowserSecondaryButton(
            label = stringResource(if (manifest == null) R.string.backup_pick_folder else R.string.backup_pick_other_folder),
            icon = MBrowserIcons.File,
            enabled = !state.isBusy,
            onClick = onPickFolder,
        )
        if (manifest != null) {
            MBrowserMetricGrid(
                items = listOf(
                    stringResource(R.string.backup_manifest_source) to manifest.sourcePackageName,
                    stringResource(R.string.backup_manifest_version) to "v${manifest.appVersionName} (${manifest.appVersionCode})",
                    stringResource(R.string.backup_manifest_size) to stringResource(
                        R.string.backup_manifest_size_val,
                        manifest.totalFiles,
                        formatFileSizeRu(manifest.totalBytes),
                    ),
                    stringResource(R.string.backup_manifest_created) to formatBackupTimestamp(manifest.createdAtMs),
                ),
            )
            val folderLabel = state.inspectedFolderName ?: "—"
            val sectionsLabel = manifest.includedSections.joinToString(", ")
            Text(
                text = stringResource(R.string.backup_manifest_summary, folderLabel, sectionsLabel),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            if (manifest.hasEncryptedVault || manifest.payloadEncrypted) {
                BackupPassphraseField(
                    label = stringResource(R.string.backup_import_pass_label),
                    value = passphrase,
                    enabled = !state.isBusy,
                    onValueChange = onPassphraseChange,
                )
            }
            MBrowserPrimaryButton(
                label = stringResource(R.string.backup_import_data_btn),
                icon = MBrowserIcons.Download,
                enabled = !state.isBusy,
                onClick = onRequestImport,
            )
        }
    }
}

@Composable
private fun BackupPassphraseField(
    label: String,
    value: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    MBrowserTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        placeholder = stringResource(R.string.backup_min_chars_hint, PASSPHRASE_MIN_CHARS),
        enabled = enabled,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = {
            MBrowserTextButton(
                label = stringResource(if (visible) R.string.pass_hide else R.string.pass_show),
                onClick = { visible = !visible },
            )
        },
    )
}

@Composable
private fun BackupConfirmImportSheet(
    state: DataBackupUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = MBrowserColors
    val manifest = state.inspectedManifest ?: return
    MBrowserBottomSheet(
        title = stringResource(R.string.backup_confirm_title),
        onDismiss = onDismiss,
    ) {
        Text(
            text = stringResource(R.string.backup_confirm_detail, manifest.sourcePackageName, manifest.appVersionName),
            style = MaterialTheme.typography.bodyMedium,
            color = c.inkSecondary,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(label = stringResource(R.string.common_cancel), onClick = onDismiss)
            MBrowserPrimaryButton(label = stringResource(R.string.backup_import_btn), onClick = onConfirm)
        }
    }
}

private fun formatBackupProgressDetail(progress: BackupProgress): String {
    val filesPart = if (progress.totalFiles > 0) {
        appStr(R.string.backup_progress_files, "%1\$d / %2\$d files", progress.processedFiles, progress.totalFiles)
    } else ""
    val sizePart = if (progress.totalBytes > 0L) {
        appStr(
            R.string.backup_progress_bytes,
            "%1\$s of %2\$s",
            formatFileSizeRu(progress.processedBytes),
            formatFileSizeRu(progress.totalBytes),
        )
    } else ""
    return listOf(filesPart, sizePart).filter { it.isNotEmpty() }.joinToString(" · ")
        .ifEmpty { appStr(R.string.backup_wait, "Please wait…") }
}

private fun formatBackupTimestamp(timeMs: Long): String {
    if (timeMs <= 0L) return "—"
    return SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timeMs))
}
