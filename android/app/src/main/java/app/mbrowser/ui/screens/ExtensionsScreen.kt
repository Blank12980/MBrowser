package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.engine.AmoAddonEntry
import app.mbrowser.engine.InstalledWebExtensionInfo
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.ExtensionsUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.util.Locale

private val LIST_TOP_PAD = 10.dp
private val LIST_BOTTOM_PAD = 28.dp
private val ITEM_GAP = 10.dp

@Composable
fun ExtensionsScreen(
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val extState by viewModel.extensions.extensionsState.collectAsStateWithLifecycle()
    var activeTab by remember { mutableIntStateOf(0) }
    var searchDraft by remember { mutableStateOf(extState.searchQuery) }
    var customXpiUrl by remember { mutableStateOf("") }
    var allowPrivateInstall by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { viewModel.extensions.refreshInstalled() }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = LIST_TOP_PAD, bottom = LIST_BOTTOM_PAD),
            verticalArrangement = Arrangement.spacedBy(ITEM_GAP),
        ) {
            item {
                SectionIntroHeader(
                    "Расширения (AMO)",
                    "Установка и управление WebExtensions Mozilla Add-ons в GeckoView",
                )
            }
            item {
                ActionTabRow(
                    tabs = listOf("Установленные (${extState.installed.size})", "Каталог AMO"),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                )
            }
            item { ExtensionsBannerBlock(extState) }

            if (activeTab == 0) {
                item {
                    ExtensionsCustomInstallCard(
                        customUrl = customXpiUrl,
                        allowPrivate = allowPrivateInstall,
                        busy = extState.installingSlug != null,
                        onCustomUrlChange = { customXpiUrl = it },
                        onAllowPrivateChange = { allowPrivateInstall = it },
                        onRefresh = { viewModel.extensions.refreshInstalled() },
                        onInstallUrl = {
                            viewModel.extensions.installCustomXpi(customXpiUrl, allowPrivateInstall)
                            customXpiUrl = ""
                        },
                    )
                }
                if (extState.installed.isEmpty()) {
                    item {
                        StatusBox(
                            title = "Пользовательских расширений пока нет",
                            detail = "Откройте вкладку «Каталог AMO» или укажите прямую HTTPS-ссылку на файл .xpi.",
                            tone = SemanticTone.NEUTRAL,
                        )
                    }
                } else {
                    items(extState.installed, key = { it.id }) { info ->
                        InstalledExtensionCard(
                            info = info,
                            onToggleEnabled = { v -> viewModel.extensions.toggleEnabled(info.id, v) },
                            onTogglePrivate = { v -> viewModel.extensions.togglePrivateAllowed(info.id, v) },
                            onOpenOptions = { viewModel.extensions.openOptionsPage(info.optionsPageUrl) },
                            onUninstall = { viewModel.extensions.uninstall(info.id) },
                        )
                    }
                }
            } else {
                item {
                    AmoSearchHeaderCard(
                        queryDraft = searchDraft,
                        searching = extState.isSearchingAmo,
                        allowPrivate = allowPrivateInstall,
                        onQueryChange = { searchDraft = it },
                        onAllowPrivateChange = { allowPrivateInstall = it },
                        onSearch = { viewModel.extensions.searchAmo(searchDraft) },
                        onResetCurated = {
                            searchDraft = ""
                            viewModel.extensions.searchAmo("")
                        },
                    )
                }
                items(extState.catalog, key = { it.slug.ifBlank { it.guid } }) { entry ->
                    val alreadyInstalled = extState.installed.any {
                        it.id.equals(entry.guid, true) || it.name.equals(entry.name, true)
                    }
                    AmoCatalogCard(
                        entry = entry,
                        alreadyInstalled = alreadyInstalled,
                        installing = extState.installingSlug == entry.slug || extState.installingSlug == entry.guid,
                        busy = extState.installingSlug != null,
                        onInstall = { viewModel.extensions.installFromAmo(entry, allowPrivateInstall) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionsBannerBlock(state: ExtensionsUiState) {
    when {
        state.errorMessage != null -> StatusBox("Ошибка расширений", state.errorMessage, SemanticTone.ERROR)
        state.statusMessage != null -> StatusBox("Готово", state.statusMessage, SemanticTone.POSITIVE)
    }
}

@Composable
private fun ExtensionsCustomInstallCard(
    customUrl: String,
    allowPrivate: Boolean,
    busy: Boolean,
    onCustomUrlChange: (String) -> Unit,
    onAllowPrivateChange: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onInstallUrl: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = "Обновить список",
                icon = MBrowserIcons.Refresh,
                onClick = onRefresh,
            )
        }
        SubheadTitle("Установка по HTTPS .xpi")
        MBrowserTextField(
            value = customUrl,
            onValueChange = onCustomUrlChange,
            label = "URL файла .xpi",
            placeholder = "https://addons.mozilla.org/.../addon.xpi",
            enabled = !busy,
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = "Разрешить работу во вкладках инкогнито",
                checked = allowPrivate,
                showBottomDivider = false,
                onCheckedChange = onAllowPrivateChange,
            )
        }
        MBrowserPrimaryButton(
            label = if (busy) "Установка…" else "Установить из .xpi",
            icon = MBrowserIcons.Download,
            enabled = !busy && customUrl.isNotBlank(),
            onClick = onInstallUrl,
        )
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun InstalledExtensionCard(
    info: InstalledWebExtensionInfo,
    onToggleEnabled: (Boolean) -> Unit,
    onTogglePrivate: (Boolean) -> Unit,
    onOpenOptions: () -> Unit,
    onUninstall: () -> Unit,
) {
    val c = MBrowserColors
    HairlineCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "${info.name}${if (info.version.isNotBlank()) " v${info.version}" else ""}",
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                StatusTag(
                    text = if (info.enabled) "Активно" else "Отключено",
                    tone = if (info.enabled) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
                )
            }
            if (info.description.isNotBlank()) {
                Text(info.description, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            Text(
                text = "ID: ${info.id} · Разрешений: ${info.permissions.size}",
                style = MaterialTheme.typography.labelSmall,
                color = c.inkSecondary,
            )
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            MBrowserToggleRow(
                title = "Включено",
                checked = info.enabled,
                onCheckedChange = onToggleEnabled,
            )
            MBrowserToggleRow(
                title = "Разрешить в инкогнито",
                checked = info.allowedInPrivateBrowsing,
                showBottomDivider = false,
                onCheckedChange = onTogglePrivate,
            )
            MBrowserActionsRow {
                if (info.optionsPageUrl.isNotBlank()) {
                    MBrowserSecondaryButton(
                        label = "Настройки",
                        icon = MBrowserIcons.Settings,
                        onClick = onOpenOptions,
                    )
                }
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = onUninstall,
                )
            }
        }
    }
}

@Composable
private fun AmoSearchHeaderCard(
    queryDraft: String,
    searching: Boolean,
    allowPrivate: Boolean,
    onQueryChange: (String) -> Unit,
    onAllowPrivateChange: (Boolean) -> Unit,
    onSearch: () -> Unit,
    onResetCurated: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MBrowserTextField(
            value = queryDraft,
            onValueChange = onQueryChange,
            label = "Поиск на Mozilla Add-ons (Android)",
            placeholder = "uBlock, Bitwarden, Dark Reader…",
            enabled = !searching,
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = "Сразу разрешать инкогнито при установке",
                checked = allowPrivate,
                showBottomDivider = false,
                onCheckedChange = onAllowPrivateChange,
            )
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = if (searching) "Поиск в AMO…" else "Искать в AMO",
                icon = MBrowserIcons.Search,
                enabled = !searching,
                onClick = onSearch,
            )
            if (queryDraft.isNotBlank()) {
                MBrowserSecondaryButton(
                    label = "Подборка",
                    onClick = onResetCurated,
                )
            }
        }
    }
}

@Composable
private fun AmoCatalogCard(
    entry: AmoAddonEntry,
    alreadyInstalled: Boolean,
    installing: Boolean,
    busy: Boolean,
    onInstall: () -> Unit,
) {
    val c = MBrowserColors
    HairlineCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                if (alreadyInstalled) {
                    StatusTag("Установлено", SemanticTone.POSITIVE)
                } else if (entry.category.isNotBlank()) {
                    StatusTag(entry.category, SemanticTone.NEUTRAL)
                }
            }
            if (entry.summary.isNotBlank()) {
                Text(entry.summary, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            }
            val meta = buildList {
                if (entry.version.isNotBlank()) add("v${entry.version}")
                if (entry.averageRating > 0.0) add(String.format(Locale.US, "★ %.1f", entry.averageRating))
                if (entry.usersCount > 0L) add("${entry.usersCount} польз.")
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, style = MaterialTheme.typography.labelSmall, color = c.inkSecondary)
            }
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = when {
                        installing -> "Установка…"
                        alreadyInstalled -> "Обновить / Переустановить"
                        else -> "Установить"
                    },
                    icon = MBrowserIcons.Download,
                    enabled = !busy,
                    onClick = onInstall,
                )
            }
        }
    }
}
