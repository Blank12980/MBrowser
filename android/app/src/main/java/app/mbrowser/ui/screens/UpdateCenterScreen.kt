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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
import app.mbrowser.R
import app.mbrowser.engine.AppReleaseInfo
import app.mbrowser.engine.AppUpdateEngine
import app.mbrowser.engine.AppUpdateInstaller
import app.mbrowser.engine.GITHUB_RELEASES_PAGE_URL
import app.mbrowser.engine.appStr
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
            item { SectionIntroHeader(stringResource(R.string.screen_updates), stringResource(R.string.updates_subtitle)) }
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
    item { SubheadTitle(stringResource(R.string.updates_github_releases)) }
    if (updateState.releases.isEmpty() && !updateState.isChecking) {
        item {
            EmptyStateView(
                icon = MBrowserIcons.Download,
                title = stringResource(R.string.updates_list_empty_title),
                detail = stringResource(R.string.updates_list_empty_sub),
                actionLabel = stringResource(R.string.updates_check_short),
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
                stringResource(R.string.updates_current_ver) to "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                stringResource(R.string.updates_on_github) to (latest?.tagName ?: "—"),
                stringResource(R.string.updates_arch) to (Build.SUPPORTED_ABIS.firstOrNull() ?: "—"),
                stringResource(R.string.updates_checked_col) to formatUpdateTimestamp(updateState.lastCheckedAtMs),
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

@Composable
private fun resolveStatusBanner(
    updateState: AppUpdateUiState,
    latest: AppReleaseInfo?,
): Triple<String, String, SemanticTone> = when {
    updateState.isChecking -> Triple(
        stringResource(R.string.updates_checking_title),
        stringResource(R.string.updates_checking_sub),
        SemanticTone.NEUTRAL,
    )
    updateState.errorMessage != null -> Triple(
        stringResource(R.string.updates_check_err_title),
        updateState.errorMessage,
        SemanticTone.ERROR,
    )
    updateState.updateAvailable && latest != null -> Triple(
        stringResource(R.string.updates_new_available, latest.tagName),
        "${latest.apkAsset.name} · ${formatFileSizeRu(latest.apkAsset.sizeBytes)}",
        SemanticTone.POSITIVE,
    )
    latest != null -> Triple(
        stringResource(R.string.updates_latest_installed),
        stringResource(R.string.updates_latest_sub, BuildConfig.VERSION_NAME, latest.tagName),
        SemanticTone.NEUTRAL,
    )
    else -> Triple(
        stringResource(R.string.updates_unknown_title),
        stringResource(R.string.updates_unknown_sub),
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
                label = stringResource(R.string.updates_install_tag, latest.tagName),
                icon = MBrowserIcons.Download,
                onClick = onInstall,
            )
            MBrowserTextButton(label = stringResource(R.string.updates_delete_file), onClick = onDeleteApk)
        } else if (updateState.updateAvailable && latest != null && updateState.downloadingTag == null) {
            MBrowserPrimaryButton(
                label = stringResource(R.string.updates_download_tag, latest.tagName),
                icon = MBrowserIcons.Download,
                onClick = { onDownload(latest) },
            )
        }
        if (hasPrimaryUpdateAction) {
            MBrowserSecondaryButton(
                label = stringResource(R.string.updates_check_btn),
                icon = MBrowserIcons.Refresh,
                enabled = !updateState.isChecking,
                onClick = onCheck,
            )
        } else {
            MBrowserPrimaryButton(
                label = stringResource(R.string.updates_check_btn),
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
                stringResource(R.string.updates_verifying_sha256)
            } else {
                val speed = if (updateState.speedBytesPerSec > 0L) {
                    stringResource(R.string.updates_speed_suffix, formatFileSizeRu(updateState.speedBytesPerSec))
                } else ""
                val totalStr = if (updateState.totalBytes > 0L) {
                    " / ${formatFileSizeRu(updateState.totalBytes)}"
                } else ""
                stringResource(
                    R.string.updates_downloading_tag,
                    updateState.downloadingTag,
                    formatFileSizeRu(updateState.downloadedBytes),
                    totalStr,
                    speed,
                )
            }
            Text(text = label, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            MBrowserProgressBar(progress = fraction)
            MBrowserActionsRow {
                MBrowserSecondaryButton(label = stringResource(R.string.common_cancel), icon = MBrowserIcons.Stop, onClick = onCancel)
            }
        }
        if (updateState.downloadedApkPath != null) {
            val shaLabel = when {
                updateState.sha256Verified ->
                    stringResource(R.string.updates_sha256_verified, updateState.sha256Hash.orEmpty().take(HASH_PREVIEW_LEN))
                updateState.sha256Hash != null ->
                    stringResource(R.string.updates_file_downloaded_sha, updateState.sha256Hash.take(HASH_PREVIEW_LEN))
                else -> stringResource(R.string.updates_apk_ready_title)
            }
            StatusBox(
                title = stringResource(R.string.updates_apk_downloaded, updateState.downloadedApkTag.orEmpty()),
                detail = shaLabel,
                tone = SemanticTone.POSITIVE,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.updates_install_btn),
                    icon = MBrowserIcons.Download,
                    onClick = onInstall,
                )
            }
        }
        if (updateState.needsInstallPermission) {
            StatusBox(
                title = stringResource(R.string.updates_perm_title),
                detail = stringResource(R.string.updates_perm_sub),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton(label = stringResource(R.string.updates_open_perm), onClick = onOpenSettings)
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
        SubheadTitle(stringResource(R.string.updates_options_title))
        MBrowserRuleList {
            MBrowserToggleRow(
                title = stringResource(R.string.updates_auto_check_title),
                subtitle = stringResource(R.string.updates_auto_check_sub),
                checked = state.customization.autoCheckUpdates,
                onCheckedChange = { enabled ->
                    viewModel.profiles.updateCustomization { copy(autoCheckUpdates = enabled) }
                },
            )
            MBrowserToggleRow(
                title = stringResource(R.string.updates_prerelease_title),
                subtitle = stringResource(R.string.updates_prerelease_sub),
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
                    if (isCurrent) StatusTag(stringResource(R.string.updates_installed_badge), SemanticTone.NEUTRAL)
                    if (isNewer) StatusTag(stringResource(R.string.settings_badge_new), SemanticTone.POSITIVE)
                    if (release.isPrerelease) StatusTag(stringResource(R.string.updates_prerelease_badge), SemanticTone.WARNING)
                }
            },
        ) {
            MarkdownContent(
                text = release.notes.ifBlank { stringResource(R.string.updates_no_changelog) },
                fontSizeSp = MARKDOWN_FONT_SP,
                onOpenUrl = onOpenUrl,
            )
            Spacer(Modifier.height(SMALL_GAP))
            MBrowserActionsRow {
                if (isDownloaded) {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.common_install),
                        icon = MBrowserIcons.Download,
                        onClick = onInstall,
                    )
                } else {
                    MBrowserSecondaryButton(
                        label = stringResource(if (isDownloading) R.string.updates_downloading_btn else R.string.updates_download_apk),
                        icon = MBrowserIcons.Download,
                        enabled = !isDownloading,
                        onClick = onDownload,
                    )
                }
                MBrowserTextButton(label = stringResource(R.string.updates_release_page), onClick = { onOpenUrl(release.htmlUrl) })
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

private fun formatUpdateTimestamp(epochMs: Long): String =
    if (epochMs <= 0L) {
        appStr(R.string.updates_not_checked, "Not checked")
    } else {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(epochMs))
    }

private fun formatReleaseIsoDate(raw: String): String {
    val datePart = raw.take(ISO_DATE_PREFIX_LEN)
    val parts = datePart.split('-')
    return if (parts.size == ISO_DATE_PARTS) "${parts[2]}.${parts[1]}.${parts[0]}" else datePart
}
