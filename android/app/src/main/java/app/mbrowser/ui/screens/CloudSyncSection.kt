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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val SYNC_SECTION_GAP = 10.dp

@Composable
internal fun CloudSyncSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val syncState by viewModel.cloudSync.syncState.collectAsStateWithLifecycle()
    val cfg = state.cloudSyncConfig
    var urlDraft by remember(cfg.endpointUrl) { mutableStateOf(cfg.endpointUrl) }
    var slotDraft by remember(cfg.slotId) { mutableStateOf(cfg.slotId) }
    var tokenDraft by remember { mutableStateOf("") }
    var passDraft by remember { mutableStateOf("") }
    var secretsVisible by remember { mutableStateOf(false) }

    LaunchedEffect(state.activeProfileId) { viewModel.cloudSync.refreshSecretsStatus() }

    Column(verticalArrangement = Arrangement.spacedBy(SYNC_SECTION_GAP)) {
        SubheadTitle("Облачная E2EE-синхронизация (Cloudflare Workers)")
        HairlineCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Сервер хранит только зашифрованный блоб MBVK (AES-256-GCM + PBKDF2-SHA256). " +
                        "Запросы проходят через настроенный прокси MBrowser.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                MBrowserMetricGrid(
                    items = listOf(
                        "Токен доступа" to if (syncState.hasSavedToken) "В SecureVault" else "Не задан",
                        "Ключ E2EE" to if (syncState.hasSavedPassphrase) "В SecureVault" else "Не задан",
                        "Ревизия" to cfg.lastRevision.take(8).ifBlank { "—" },
                        "Синхронизация" to formatSyncStamp(cfg.lastSyncedAtMs),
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
            label = "URL Sync Worker",
            placeholder = "https://mbrowser-sync.<subdomain>.workers.dev",
            enabled = !syncState.isBusy,
        )
        MBrowserTextField(
            value = slotDraft,
            onValueChange = { slotDraft = it },
            label = "Идентификатор слота (a-z, 0-9, -, _)",
            placeholder = "default",
            enabled = !syncState.isBusy,
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = "Сохранить адрес и слот",
                icon = MBrowserIcons.Check,
                enabled = !syncState.isBusy,
                onClick = {
                    viewModel.cloudSync.updateConfig {
                        copy(endpointUrl = urlDraft.trim(), slotId = slotDraft.trim().ifBlank { "default" })
                    }
                },
            )
            MBrowserSecondaryButton(
                label = "Проверить Worker",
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
            label = "Bearer-токен Worker (SYNC_BEARER_TOKEN)",
            placeholder = if (syncState.hasSavedToken) "Сохранён (введите для замены)" else "Вставьте секретный токен",
            enabled = !syncState.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (secretsVisible) VisualTransformation.None else PasswordVisualTransformation(),
        )
        MBrowserTextField(
            value = passDraft,
            onValueChange = { passDraft = it },
            label = "Ключ шифрования E2EE (не передаётся на сервер)",
            placeholder = if (syncState.hasSavedPassphrase) "Сохранён (введите для замены)" else "От 4 символов",
            enabled = !syncState.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = if (secretsVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                MBrowserTextButton(
                    label = if (secretsVisible) "Скрыть" else "Показать",
                    onClick = { secretsVisible = !secretsVisible },
                )
            },
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = "Сохранить ключи в Vault",
                icon = MBrowserIcons.Key,
                enabled = !syncState.isBusy && (tokenDraft.isNotBlank() || passDraft.isNotBlank()),
                onClick = {
                    viewModel.cloudSync.saveSecrets(tokenDraft, passDraft)
                    tokenDraft = ""
                    passDraft = ""
                },
            )
            if (syncState.hasSavedToken || syncState.hasSavedPassphrase) {
                MBrowserDangerButton(
                    label = "Очистить ключи",
                    enabled = !syncState.isBusy,
                    onClick = { viewModel.cloudSync.clearSecrets() },
                )
            }
        }

        MBrowserRuleList {
            MBrowserToggleRow(
                title = "Закладки и группы вкладок",
                checked = cfg.includeBookmarks,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeBookmarks = v) } },
            )
            MBrowserToggleRow(
                title = "Список офлайн-чтения",
                checked = cfg.includeReadingList,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeReadingList = v) } },
            )
            MBrowserToggleRow(
                title = "Прогресс книг и полки библиотеки",
                checked = cfg.includeLibraryMetadata,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeLibraryMetadata = v) } },
            )
            MBrowserToggleRow(
                title = "Каталоги OPDS",
                checked = cfg.includeOpdsCatalogs,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeOpdsCatalogs = v) } },
            )
            MBrowserToggleRow(
                title = "Правила прокси сайтов и масштаб",
                checked = cfg.includeProxyAndZoomRules,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeProxyAndZoomRules = v) } },
            )
            MBrowserToggleRow(
                title = "Пользовательские правила AdBlock",
                checked = cfg.includeAdBlockCustomRules,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includeAdBlockCustomRules = v) } },
            )
            MBrowserToggleRow(
                title = "Сохранённые пароли (E2EE)",
                subtitle = "Дополнительно шифруются вашим ключом перед отправкой",
                checked = cfg.includePasswords,
                showBottomDivider = false,
                onCheckedChange = { v -> viewModel.cloudSync.updateConfig { copy(includePasswords = v) } },
            )
        }

        MBrowserPrimaryButton(
            label = if (syncState.isBusy) "Синхронизация…" else "Синхронизировать сейчас",
            icon = MBrowserIcons.Refresh,
            enabled = !syncState.isBusy,
            onClick = { viewModel.cloudSync.syncNow() },
        )
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = "Загрузить и объединить",
                icon = MBrowserIcons.Download,
                enabled = !syncState.isBusy,
                onClick = { viewModel.cloudSync.pullAndMerge() },
            )
            MBrowserSecondaryButton(
                label = "Отправить в облако",
                icon = MBrowserIcons.Share,
                enabled = !syncState.isBusy,
                onClick = { viewModel.cloudSync.pushOnly() },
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
        errorMessage != null -> StatusBox("Ошибка синхронизации", errorMessage, SemanticTone.ERROR)
        lastStatus != null -> StatusBox("Синхронизация", lastStatus, SemanticTone.POSITIVE)
        healthSummary != null -> StatusBox("Подключение проверено", healthSummary, SemanticTone.POSITIVE)
    }
}

private fun formatSyncStamp(timeMs: Long): String {
    if (timeMs <= 0L) return "Никогда"
    return SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(timeMs))
}
