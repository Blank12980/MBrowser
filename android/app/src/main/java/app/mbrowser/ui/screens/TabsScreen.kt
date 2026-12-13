@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.BrowserTabState
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserDisclosure
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun TabsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val regularTabs = remember(state.tabs) { state.tabs.filterNot { it.incognito } }
    val privateTabs = remember(state.tabs) { state.tabs.filter { it.incognito } }
    val showingPrivate = state.activeTabsCollection == 1
    val previewRevision by viewModel.integrations.tabPreviews.revision.collectAsStateWithLifecycle()
    val biometric by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val activity = LocalContext.current as? Activity
    val incognitoLocked = state.customization.biometricLockIncognito && !biometric.incognitoUnlocked
    val openTabWithPreviewCapture: (String) -> Unit = { tabId ->
        val cur = state.activeTab
        if (!state.showNewTabHome && cur.id != tabId) {
            viewModel.integrations.capturePreviewForTab(cur.id, cur.incognito)
        }
        viewModel.tabs.selectTab(tabId)
    }

    var menuTargetTab by remember { mutableStateOf<BrowserTabState?>(null) }
    var showNewGroupSheet by remember { mutableStateOf(false) }
    var showCloseUnpinnedSheet by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }

    MBrowserSectionScaffold(
        onBack = onBack,
        wideSplit = true,
    ) { hPad ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isWide = maxWidth >= 770.dp
            Row(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = hPad),
                    contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
                ) {
                    item { SectionIntroHeader(title = "Вкладки") }

                    item {
                        ActionTabRow(
                            tabs = listOf("Обычные · ${regularTabs.size}", "Инкогнито · ${privateTabs.size}"),
                            selectedIndex = state.activeTabsCollection,
                            onSelect = { viewModel.chrome.selectTabsCollection(it) },
                        )
                    }

                    item {
                        MBrowserActionsRow {
                            MBrowserPrimaryButton(
                                label = "Новая вкладка",
                                icon = MBrowserIcons.Plus,
                                onClick = { viewModel.tabs.createTab(incognito = showingPrivate) },
                                modifier = Modifier.testTag(
                                    if (showingPrivate) {
                                        MBrowserTestTags.TABS_NEW_PRIVATE_BUTTON
                                    } else {
                                        MBrowserTestTags.TABS_NEW_NORMAL_BUTTON
                                    },
                                ),
                            )
                        }
                    }

                    if (showingPrivate) {
                        if (incognitoLocked) {
                            item { Spacer(Modifier.height(16.dp)) }
                            item {
                                BiometricLockGate(
                                    title = "Приватные вкладки защищены",
                                    subtitle = "Подтвердите биометрию или PIN, чтобы открыть вкладки Инкогнито.",
                                    onUnlock = { activity?.let(viewModel.integrations::unlockIncognito) },
                                )
                            }
                        } else if (privateTabs.isEmpty()) {
                            item {
                                EmptyStateView(
                                    icon = MBrowserIcons.Private,
                                    title = "Приватных вкладок нет",
                                    detail = "Откройте вкладку инкогнито с отдельным маршрутом прокси.",
                                    actionLabel = "Открыть инкогнито",
                                    onAction = { viewModel.tabs.createTab(incognito = true) },
                                )
                            }
                        } else {
                            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                            items(privateTabs, key = { "${it.id}-$previewRevision" }) { tab ->
                                TabRuleRow(
                                    tab = tab,
                                    isActive = tab.id == state.activeTabId,
                                    previewBitmap = viewModel.integrations.tabPreviews.get(tab.id, tab.incognito),
                                    onOpen = { openTabWithPreviewCapture(tab.id) },
                                    onMenu = { menuTargetTab = tab },
                                )
                            }
                        }
                    } else {
                        if (regularTabs.isEmpty()) {
                            item {
                                EmptyStateView(
                                    icon = MBrowserIcons.Globe,
                                    title = "Нет открытых вкладок",
                                    detail = "Создайте вкладку для нового поиска.",
                                )
                            }
                        } else {
                            val ungrouped = regularTabs.filter { it.groupId == null }
                            if (ungrouped.isNotEmpty()) {
                                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                                items(ungrouped, key = { "${it.id}-$previewRevision" }) { tab ->
                                    TabRuleRow(
                                        tab = tab,
                                        isActive = tab.id == state.activeTabId,
                                        previewBitmap = viewModel.integrations.tabPreviews.get(tab.id, tab.incognito),
                                        onOpen = { openTabWithPreviewCapture(tab.id) },
                                        onMenu = { menuTargetTab = tab },
                                    )
                                }
                            }
                        }

                        // Tab groups as collapsible disclosures (prototype.js lines 341-342)
                        items(state.tabGroups, key = { "grp-${it.id}" }) { group ->
                            val groupTabs = regularTabs.filter { it.groupId == group.id }
                            MBrowserControlledDisclosure(
                                title = group.name,
                                subtitle = "Вкладок в группе: ${groupTabs.size}",
                                expanded = !group.collapsed,
                                onToggle = { viewModel.tabs.groups.toggleGroupCollapse(group.id) },
                            ) {
                                if (groupTabs.isEmpty()) {
                                    Text(
                                        text = "Вкладок в группе пока нет.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.inkSecondary,
                                    )
                                } else {
                                    MBrowserRuleList {
                                        groupTabs.forEach { tab ->
                                            TabRuleRow(
                                                tab = tab,
                                                isActive = tab.id == state.activeTabId,
                                                previewBitmap = viewModel.integrations.tabPreviews.get(tab.id, tab.incognito),
                                                onOpen = { openTabWithPreviewCapture(tab.id) },
                                                onMenu = { menuTargetTab = tab },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            MBrowserActionsRow {
                                MBrowserTextButton(
                                    label = "Новая группа",
                                    icon = MBrowserIcons.Plus,
                                    onClick = { showNewGroupSheet = true },
                                )
                                if (regularTabs.any { !it.pinned }) {
                                    MBrowserTextButton(
                                        label = "Закрыть незакреплённые",
                                        onClick = { showCloseUnpinnedSheet = true },
                                    )
                                }
                            }
                        }

                        if (state.closedTabs.isNotEmpty()) {
                            item {
                                MBrowserDisclosure(title = "Недавно закрытые") {
                                    val last = state.closedTabs.first().tab
                                    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                                        MBrowserTextButton(
                                            label = "Вернуть ${last.title}",
                                            onClick = { viewModel.tabs.restoreLastClosedTab() },
                                            modifier = Modifier.testTag(MBrowserTestTags.TABS_UNDO_CLOSE_BUTTON),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Split-detail pane >= 770dp (prototype.css line 443)
                if (isWide) {
                    VerticalDivider(thickness = 1.dp, color = c.divider)
                    Column(
                        modifier = Modifier
                            .width(290.dp)
                            .fillMaxHeight()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        SubheadTitle("Выбранная вкладка")
                        val active = state.activeTab
                        val host = remember(active.url) {
                            runCatching { Uri.parse(active.url).host.orEmpty() }.getOrDefault("").ifBlank { active.url }
                        }
                        MBrowserRuleList {
                            RuleListRow(
                                title = active.title.ifBlank { "Новая вкладка" },
                                detail = host,
                                leadingIcon = if (active.incognito) MBrowserIcons.Private else MBrowserIcons.Globe,
                                onClick = { viewModel.tabs.selectTab(active.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    // Tab Overflow Sheet ("tab-menu")
    menuTargetTab?.let { target ->
        val groupOptions = listOf("Без группы") + state.tabGroups.map { it.name }
        val currentGroupName = state.tabGroups.firstOrNull { it.id == target.groupId }?.name ?: "Без группы"

        MBrowserBottomSheet(
            title = "Действия вкладки",
            onDismiss = { menuTargetTab = null },
        ) {
            Text(
                text = target.title.ifBlank { "Новая вкладка" },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            if (!target.incognito) {
                MBrowserSelectField(
                    label = "Переместить в группу",
                    options = groupOptions,
                    selected = currentGroupName,
                    onSelect = { chosen ->
                        val grpId = state.tabGroups.firstOrNull { it.name == chosen }?.id
                        viewModel.tabs.groups.assignTabToGroup(target.id, grpId)
                        menuTargetTab = null
                    },
                )
            }
            MBrowserActionsRow {
                if (!target.incognito) {
                    MBrowserTextButton(
                        label = if (target.pinned) "Открепить" else "Закрепить",
                        onClick = { viewModel.tabs.togglePinTab(target.id); menuTargetTab = null },
                    )
                    MBrowserTextButton(
                        label = if (target.sleeping) "Возобновить" else "Приостановить",
                        onClick = { viewModel.tabs.toggleSleepTab(target.id); menuTargetTab = null },
                    )
                }
                if (!target.pinned) {
                    MBrowserDangerButton(
                        label = "Закрыть вкладку",
                        onClick = { viewModel.tabs.closeTab(target.id); menuTargetTab = null },
                    )
                }
            }
            if (target.pinned) {
                Text(
                    text = "Закреплённая вкладка защищена от закрытия.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }
    }

    if (showNewGroupSheet) {
        MBrowserBottomSheet(
            title = "Новая группа",
            onDismiss = { showNewGroupSheet = false },
        ) {
            MBrowserTextField(
                label = "Название группы",
                value = newGroupName,
                onValueChange = { newGroupName = it },
                placeholder = "Например, Поездка",
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Создать",
                    enabled = newGroupName.isNotBlank(),
                    onClick = {
                        viewModel.tabs.groups.createTabGroup(newGroupName)
                        newGroupName = ""
                        showNewGroupSheet = false
                    },
                )
            }
        }
    }

    if (showCloseUnpinnedSheet) {
        MBrowserBottomSheet(
            title = "Закрыть несколько вкладок",
            onDismiss = { showCloseUnpinnedSheet = false },
        ) {
            StatusBox(
                title = "Закрыть незакреплённые обычные вкладки?",
                detail = "Закреплённые и приватные вкладки останутся открыты.",
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = "Закрыть вкладки",
                    onClick = { viewModel.tabs.closeUnpinnedTabs(); showCloseUnpinnedSheet = false },
                )
                MBrowserTextButton(
                    label = "Отмена",
                    onClick = { showCloseUnpinnedSheet = false },
                )
            }
        }
    }
}

@Composable
private fun TabRuleRow(
    tab: BrowserTabState,
    isActive: Boolean,
    previewBitmap: Bitmap?,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
) {
    val host = remember(tab.url) { runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url } }
    val statusPrefix = when {
        tab.frozen -> "Заморожена"
        tab.sleeping -> "Спит"
        tab.pinned -> "Закреплена"
        isActive && !tab.incognito -> "Активная"
        tab.incognito -> "Приватная вкладка"
        else -> null
    }
    val detail = listOfNotNull(statusPrefix, host.takeIf { it.isNotBlank() && !tab.incognito }).joinToString(" · ")

    RuleListRow(
        title = tab.title.ifBlank { "Новая вкладка" },
        detail = detail.ifBlank { null },
        active = isActive,
        privateHighlight = tab.incognito,
        onClick = onOpen,
        showChevron = false,
        trailing = {
            Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                TabPreviewThumbnail(tab = tab, previewBitmap = previewBitmap)
                MBrowserIconButton(
                    icon = MBrowserIcons.More,
                    contentDescription = "Действия вкладки «${tab.title}»",
                    onClick = onMenu,
                )
            }
        },
    )
}
