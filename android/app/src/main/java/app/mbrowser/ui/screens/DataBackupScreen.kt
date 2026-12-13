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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.engine.BackupProgress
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
import app.mbrowser.viewmodel.DataBackupUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LIST_TOP_PAD = 10.dp
private val LIST_BOTTOM_PAD = 28.dp
private val SECTION_GAP = 12.dp
private val SMALL_GAP = 8.dp
private const val PASSPHRASE_MIN_CHARS = 4
private const val FLOAT_PERCENT = 1f

@Composable
fun DataBackupScreen(
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val backupState by viewModel.dataBackupState.collectAsStateWithLifecycle()
    val uiState by viewModel.stableUiState.collectAsStateWithLifecycle()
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
                if (needPass && exportPass.length < PASSPHRASE_MIN_CHARS) {
                    localError = "Задайте пароль шифрования не короче $PASSPHRASE_MIN_CHARS символов."
                } else { localError = null; exportLauncher.launch(null) }
            },
            onPickImportFolder = { importLauncher.launch(null) },
            onRequestImport = {
                val needPass = backupState.inspectedManifest?.let {
                    it.hasEncryptedVault || it.payloadEncrypted
                } == true
                if (needPass && importPass.isEmpty()) localError = "Введите пароль шифрования, указанный при экспорте."
                else { localError = null; showConfirmImport = true }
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
                "Резервная копия и перенос",
                "Полный перенос профилей, cookies, паролей и моделей через папку Android",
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
                    title = "Импорт завершён — нужен перезапуск",
                    detail = state.lastSuccessMessage ?: "Нажмите «Перезапустить браузер», чтобы открыть данные.",
                    tone = SemanticTone.POSITIVE,
                )
                MBrowserPrimaryButton(
                    label = "Перезапустить браузер",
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
                MBrowserSecondaryButton(label = "Отменить", icon = MBrowserIcons.Close, onClick = onCancel)
            }
            activeError != null -> StatusBox("Ошибка операции", activeError, SemanticTone.ERROR)
            state.lastSuccessMessage != null -> StatusBox("Готово", state.lastSuccessMessage, SemanticTone.POSITIVE)
            else -> StatusBox(
                title = "Перенос между debug и релизом",
                detail = "Выберите общую папку Android для экспорта, затем импортируйте её в другой сборке.",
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
        SubheadTitle("Экспорт (создать копию)")
        MBrowserMetricGrid(
            items = listOf(
                "Профили и медиа" to (est?.let { formatFileSizeRu(it.profilesAndMediaBytes) } ?: "—"),
                "Cookies и GeckoView" to (est?.let { formatFileSizeRu(it.geckoBytes) } ?: "—"),
                "Модели ИИ и OCR" to (est?.let { formatFileSizeRu(it.modelsBytes) } ?: "—"),
                "Пароли и ключи" to (est?.let { "${it.vaultEntryCount} запис." } ?: "—"),
            ),
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = "Пароли и API-ключи",
                subtitle = "Шифруются отдельным мастер-паролем (AES-256-GCM)",
                checked = state.options.includeVault,
                onCheckedChange = onToggleVault,
            )
            MBrowserToggleRow(
                title = "Сессия и cookies GeckoView",
                subtitle = "Входы на сайтах, localStorage и кэш разрешений",
                checked = state.options.includeGeckoSession,
                onCheckedChange = onToggleGecko,
            )
            MBrowserToggleRow(
                title = "Модели перевода и OCR",
                subtitle = "Скачанные пакеты (включая офлайн-агента и ML Kit)",
                checked = state.options.includeModels,
                showBottomDivider = false,
                onCheckedChange = onToggleModels,
            )
        }
        if (state.options.includeVault || state.options.includeGeckoSession) {
            BackupPassphraseField(
                label = "Пароль шифрования резервной копии (AES-256-GCM)",
                value = passphrase,
                enabled = !state.isBusy,
                onValueChange = onPassphraseChange,
            )
        }
        MBrowserPrimaryButton(
            label = "Выбрать папку и создать копию",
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
        SubheadTitle("Импорт (восстановление)")
        MBrowserSecondaryButton(
            label = if (manifest == null) "Выбрать папку с копией" else "Выбрать другую папку",
            icon = MBrowserIcons.File,
            enabled = !state.isBusy,
            onClick = onPickFolder,
        )
        if (manifest != null) {
            MBrowserMetricGrid(
                items = listOf(
                    "Источник" to manifest.sourcePackageName,
                    "Версия" to "v${manifest.appVersionName} (${manifest.appVersionCode})",
                    "Размер" to "${manifest.totalFiles} ф. · ${formatFileSizeRu(manifest.totalBytes)}",
                    "Создана" to formatBackupTimestamp(manifest.createdAtMs),
                ),
            )
            val folderLabel = state.inspectedFolderName ?: "—"
            val sectionsLabel = manifest.includedSections.joinToString(", ")
            Text(
                text = "Папка: $folderLabel\nСостав: $sectionsLabel",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            if (manifest.hasEncryptedVault || manifest.payloadEncrypted) {
                BackupPassphraseField(
                    label = "Пароль резервной копии (AES-256-GCM)",
                    value = passphrase,
                    enabled = !state.isBusy,
                    onValueChange = onPassphraseChange,
                )
            }
            MBrowserPrimaryButton(
                label = "Импортировать данные",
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
        placeholder = "Не менее $PASSPHRASE_MIN_CHARS символов",
        enabled = enabled,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = {
            MBrowserTextButton(
                label = if (visible) "Скрыть" else "Показать",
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
        title = "Подтвердить импорт",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Текущие профили, вкладки, пароли, cookies GeckoView и выбранные модели в этом приложении будут " +
                "заменены данными из ${manifest.sourcePackageName} (v${manifest.appVersionName}). " +
                "После распаковки потребуется перезапустить браузер.",
            style = MaterialTheme.typography.bodyMedium,
            color = c.inkSecondary,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(label = "Отмена", onClick = onDismiss)
            MBrowserPrimaryButton(label = "Импортировать", onClick = onConfirm)
        }
    }
}

private fun formatBackupProgressDetail(progress: BackupProgress): String {
    val filesPart = if (progress.totalFiles > 0) "${progress.processedFiles} / ${progress.totalFiles} файлов" else ""
    val sizePart = if (progress.totalBytes > 0L) {
        "${formatFileSizeRu(progress.processedBytes)} из ${formatFileSizeRu(progress.totalBytes)}"
    } else ""
    return listOf(filesPart, sizePart).filter { it.isNotEmpty() }.joinToString(" · ")
        .ifEmpty { "Подождите…" }
}

private fun formatBackupTimestamp(timeMs: Long): String {
    if (timeMs <= 0L) return "—"
    return SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timeMs))
}
