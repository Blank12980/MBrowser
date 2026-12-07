package app.mbrowser.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
import app.mbrowser.engine.AppReleaseInfo
import app.mbrowser.engine.AppUpdateEngine
import app.mbrowser.engine.AppUpdateInstaller
import app.mbrowser.engine.GITHUB_RELEASES_PAGE_URL
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.AppUpdateUiState
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LIST_TOP_PAD = 10.dp
private val LIST_BOTTOM_PAD = 28.dp
private val SECTION_GAP = 12.dp
private val SMALL_GAP = 8.dp
private const val HASH_PREVIEW_LEN = 12
private const val MARKDOWN_FONT_SP = 14
private const val ISO_DATE_PREFIX_LEN = 10
private const val ISO_DATE_PARTS = 3

@Composable
fun UpdateCenterScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val updateState by viewModel.appUpdateState.collectAsStateWithLifecycle()
    var expandedTag by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (updateState.releases.isEmpty() && !updateState.isChecking && updateState.errorMessage == null) {
            viewModel.updates.checkForAppUpdates(manual = false)
        }
    }
    LaunchedEffect(updateState.latestRelease?.tagName) {
        if (expandedTag == null) expandedTag = updateState.latestRelease?.tagName
    }

    val showTransfer = updateState.downloadingTag != null ||
        updateState.downloadedApkPath != null ||
        updateState.needsInstallPermission
    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = LIST_TOP_PAD, bottom = LIST_BOTTOM_PAD),
            verticalArrangement = Arrangement.spacedBy(SMALL_GAP),
        ) {
            item { SectionIntroHeader("Центр обновлений", "Официальные релизы MBrowser из GitHub") }
            item {
                UpdateStatusSection(
                    updateState = updateState,
                    onCheck = { viewModel.updates.checkForAppUpdates(manual = true) },
                    onDownload = viewModel.updates::downloadReleaseUpdate,
                    onInstall = { viewModel.updates.installDownloadedUpdate(context) },
                    onDeleteApk = viewModel.updates::deleteDownloadedUpdateApk,
                    onOpenUrl = viewModel.updates::openReleaseUrlInBrowser,
                )
            }
            if (showTransfer) {
                item {
                    UpdateTransferSection(
                        updateState = updateState,
                        onCancel = viewModel.updates::cancelUpdateDownload,
                        onInstall = { viewModel.updates.installDownloadedUpdate(context) },
                        onOpenSettings = { AppUpdateInstaller.openUnknownSourcesSettings(context) },
                    )
                }
            }
            item { UpdatePreferencesSection(state = state, viewModel = viewModel) }
            updateReleasesItems(
                updateState = updateState,
                expandedTag = expandedTag,
                onToggleTag = { tag -> expandedTag = if (expandedTag == tag) null else tag },
                onCheck = { viewModel.updates.checkForAppUpdates(manual = true) },
                onDownload = viewModel.updates::downloadReleaseUpdate,
                onInstall = { viewModel.updates.installDownloadedUpdate(context) },
                onOpenUrl = viewModel.updates::openReleaseUrlInBrowser,
            )
        }
    }
}

private fun LazyListScope.updateReleasesItems(
    updateState: AppUpdateUiState,
    expandedTag: String?,
    onToggleTag: (String) -> Unit,
    onCheck: () -> Unit,
    onDownload: (AppReleaseInfo) -> Unit,
    onInstall: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    item { SubheadTitle("Релизы GitHub") }
    if (updateState.releases.isEmpty() && !updateState.isChecking) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Download,
                title = "Список релизов не загружен",
                detail = "Нажмите «Проверить обновления», чтобы загрузить список с GitHub.",
                actionLabel = "Проверить",
                onAction = onCheck,
            )
        }
    } else {
        items(updateState.releases, key = { it.tagName }) { release ->
            val downloaded = updateState.downloadedApkTag == release.tagName &&
                updateState.downloadedApkPath != null
            ReleaseDisclosureItem(
                release = release,
                expanded = expandedTag == release.tagName,
                isDownloaded = downloaded,
                isDownloading = updateState.downloadingTag == release.tagName,
                onToggle = { onToggleTag(release.tagName) },
                onDownload = { onDownload(release) },
                onInstall = onInstall,
                onOpenUrl = onOpenUrl,
            )
        }
    }
}

@Composable
private fun UpdateStatusSection(
    updateState: AppUpdateUiState,
    onCheck: () -> Unit,
    onDownload: (AppReleaseInfo) -> Unit,
    onInstall: () -> Unit,
    onDeleteApk: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val latest = updateState.latestRelease
    val status = resolveStatusBanner(updateState, latest)
    Column(verticalArrangement = Arrangement.spacedBy(SECTION_GAP)) {
        StatusBox(title = status.first, detail = status.second, tone = status.third)
        MBrowserMetricGrid(
            items = listOf(
                "Текущая версия" to "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                "На GitHub" to (latest?.tagName ?: "—"),
                "Архитектура" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "—"),
                "Проверка" to formatUpdateTimestamp(updateState.lastCheckedAtMs),
            ),
        )
        UpdateStatusActions(
            updateState = updateState,
            latest = latest,
            onCheck = onCheck,
            onDownload = onDownload,
            onInstall = onInstall,
            onDeleteApk = onDeleteApk,
            onOpenUrl = onOpenUrl,
        )
    }
}

private fun resolveStatusBanner(
    updateState: AppUpdateUiState,
    latest: AppReleaseInfo?,
): Triple<String, String, SemanticTone> = when {
    updateState.isChecking -> Triple(
        "Проверка обновлений…",
        "Запрашиваем список релизов на GitHub…",
        SemanticTone.NEUTRAL,
    )
    updateState.errorMessage != null -> Triple(
        "Ошибка проверки обновлений",
        updateState.errorMessage,
        SemanticTone.ERROR,
    )
    updateState.updateAvailable && latest != null -> Triple(
        "Доступна новая версия ${latest.tagName}",
        "${latest.apkAsset.name} · ${formatFileSizeRu(latest.apkAsset.sizeBytes)}",
        SemanticTone.POSITIVE,
    )
    latest != null -> Triple(
        "Установлена актуальная версия",
        "Текущая сборка v${BuildConfig.VERSION_NAME} соответствует релизу ${latest.tagName}.",
        SemanticTone.NEUTRAL,
    )
    else -> Triple(
        "Статус обновлений неизвестен",
        "Нажмите «Проверить обновления» для связи с GitHub Releases.",
        SemanticTone.NEUTRAL,
    )
}

@Composable
private fun UpdateStatusActions(
    updateState: AppUpdateUiState,
    latest: AppReleaseInfo?,
    onCheck: () -> Unit,
    onDownload: (AppReleaseInfo) -> Unit,
    onInstall: () -> Unit,
    onDeleteApk: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val latestDownloaded = latest != null &&
        updateState.downloadedApkTag == latest.tagName &&
        updateState.downloadedApkPath != null
    val hasPrimaryUpdateAction = latestDownloaded || (updateState.updateAvailable && latest != null)
    MBrowserActionsRow {
        if (latestDownloaded && latest != null) {
            MBrowserPrimaryButton(
                label = "Установить ${latest.tagName}",
                icon = MBrowserIcons.Download,
                onClick = onInstall,
            )
            MBrowserTextButton(label = "Удалить файл", onClick = onDeleteApk)
        } else if (updateState.updateAvailable && latest != null && updateState.downloadingTag == null) {
            MBrowserPrimaryButton(
                label = "Скачать ${latest.tagName}",
                icon = MBrowserIcons.Download,
                onClick = { onDownload(latest) },
            )
        }
        if (hasPrimaryUpdateAction) {
            MBrowserSecondaryButton(
                label = "Проверить обновления",
                icon = MBrowserIcons.Refresh,
                enabled = !updateState.isChecking,
                onClick = onCheck,
            )
        } else {
            MBrowserPrimaryButton(
                label = "Проверить обновления",
                icon = MBrowserIcons.Refresh,
                enabled = !updateState.isChecking,
                onClick = onCheck,
            )
        }
        MBrowserTextButton(label = "GitHub Releases", onClick = { onOpenUrl(GITHUB_RELEASES_PAGE_URL) })
    }
}

@Composable
private fun UpdateTransferSection(
    updateState: AppUpdateUiState,
    onCancel: () -> Unit,
    onInstall: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(SMALL_GAP)) {
        if (updateState.downloadingTag != null) {
            val fraction = if (updateState.verifyingSha256 || updateState.totalBytes <= 0L) {
                null
            } else {
                (updateState.downloadedBytes.toFloat() / updateState.totalBytes.toFloat()).coerceIn(0f, 1f)
            }
            val label = if (updateState.verifyingSha256) {
                "Проверка SHA-256…"
            } else {
                val speed = if (updateState.speedBytesPerSec > 0L) {
                    " · ${formatFileSizeRu(updateState.speedBytesPerSec)}/с"
                } else ""
                val totalStr = if (updateState.totalBytes > 0L) {
                    " / ${formatFileSizeRu(updateState.totalBytes)}"
                } else ""
                "Загрузка ${updateState.downloadingTag}: ${formatFileSizeRu(updateState.downloadedBytes)}$totalStr$speed"
            }
            Text(text = label, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            MBrowserProgressBar(progress = fraction)
            MBrowserActionsRow {
                MBrowserSecondaryButton(label = "Отменить", icon = MBrowserIcons.Stop, onClick = onCancel)
            }
        }
        if (updateState.downloadedApkPath != null) {
            val shaLabel = when {
                updateState.sha256Verified ->
                    "Контрольная сумма SHA-256 подтверждена (${updateState.sha256Hash.orEmpty().take(HASH_PREVIEW_LEN)})"
                updateState.sha256Hash != null ->
                    "Файл загружен (SHA-256: ${updateState.sha256Hash.take(HASH_PREVIEW_LEN)}…)"
                else -> "Файл APK готов к установке"
            }
            StatusBox(
                title = "APK ${updateState.downloadedApkTag.orEmpty()} загружен",
                detail = shaLabel,
                tone = SemanticTone.POSITIVE,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Установить обновление",
                    icon = MBrowserIcons.Download,
                    onClick = onInstall,
                )
            }
        }
        if (updateState.needsInstallPermission) {
            StatusBox(
                title = "Требуется разрешение на установку APK",
                detail = "Разрешите установку приложений из этого источника в настройках Android.",
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton(label = "Открыть разрешение", onClick = onOpenSettings)
            }
        }
    }
}

@Composable
private fun UpdatePreferencesSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    Column {
        SubheadTitle("Параметры")
        MBrowserRuleList {
            MBrowserToggleRow(
                title = "Проверять обновления автоматически",
                subtitle = "Раз в сутки через GitHub Releases без телеметрии",
                checked = state.customization.autoCheckUpdates,
                onCheckedChange = { enabled ->
                    viewModel.profiles.updateCustomization { copy(autoCheckUpdates = enabled) }
                },
            )
            MBrowserToggleRow(
                title = "Предварительные релизы",
                subtitle = "Показывать pre-release сборки (beta / rc)",
                checked = state.customization.includePrereleaseUpdates,
                showBottomDivider = false,
                onCheckedChange = { enabled ->
                    viewModel.profiles.updateCustomization { copy(includePrereleaseUpdates = enabled) }
                    viewModel.updates.checkForAppUpdates(manual = true)
                },
            )
        }
    }
}

@Composable
private fun ReleaseDisclosureItem(
    release: AppReleaseInfo,
    expanded: Boolean,
    isDownloaded: Boolean,
    isDownloading: Boolean,
    onToggle: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val c = MBrowserColors
    val isCurrent = AppUpdateEngine.parseSemVer(release.tagName) ==
        AppUpdateEngine.parseSemVer(BuildConfig.VERSION_NAME)
    val isNewer = AppUpdateEngine.isNewerVersion(release.tagName, BuildConfig.VERSION_NAME)
    val dateLabel = formatReleaseIsoDate(release.publishedAt)
    val subtitle = listOfNotNull(
        release.tagName,
        dateLabel.takeIf { it.isNotBlank() },
        formatFileSizeRu(release.apkAsset.sizeBytes).takeIf { release.apkAsset.sizeBytes > 0L },
    ).joinToString(" · ")

    Column {
        MBrowserControlledDisclosure(
            title = release.title,
            subtitle = subtitle,
            expanded = expanded,
            onToggle = onToggle,
            badge = {
                Row(horizontalArrangement = Arrangement.spacedBy(SMALL_GAP)) {
                    if (isCurrent) StatusTag("Установлена", SemanticTone.NEUTRAL)
                    if (isNewer) StatusTag("Новая", SemanticTone.POSITIVE)
                    if (release.isPrerelease) StatusTag("Pre-release", SemanticTone.WARNING)
                }
            },
        ) {
            MarkdownContent(
                text = release.notes.ifBlank { "Описание изменений не указано." },
                fontSizeSp = MARKDOWN_FONT_SP,
                onOpenUrl = onOpenUrl,
            )
            Spacer(Modifier.height(SMALL_GAP))
            MBrowserActionsRow {
                if (isDownloaded) {
                    MBrowserPrimaryButton(label = "Установить", icon = MBrowserIcons.Download, onClick = onInstall)
                } else {
                    MBrowserSecondaryButton(
                        label = if (isDownloading) "Загрузка…" else "Скачать APK",
                        icon = MBrowserIcons.Download,
                        enabled = !isDownloading,
                        onClick = onDownload,
                    )
                }
                MBrowserTextButton(label = "Страница релиза", onClick = { onOpenUrl(release.htmlUrl) })
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

private fun formatUpdateTimestamp(epochMs: Long): String =
    if (epochMs <= 0L) {
        "Не проверялось"
    } else {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(epochMs))
    }

private fun formatReleaseIsoDate(raw: String): String {
    val datePart = raw.take(ISO_DATE_PREFIX_LEN)
    val parts = datePart.split('-')
    return if (parts.size == ISO_DATE_PARTS) "${parts[2]}.${parts[1]}.${parts[0]}" else datePart
}
