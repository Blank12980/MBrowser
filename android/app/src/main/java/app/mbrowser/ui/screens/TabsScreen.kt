package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.data.BrowserTabState
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val regularTabs = remember(state.tabs) { state.tabs.filterNot { it.incognito } }
    val privateTabs = remember(state.tabs) { state.tabs.filter { it.incognito } }
    val showingPrivate = state.activeTabsCollection == 1

    var menuTargetTab by remember { mutableStateOf<BrowserTabState?>(null) }
    var showNewGroupDialog by remember { mutableStateOf(false) }
    var showCloseUnpinnedConfirm by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize()) {
        ActionTabRow(
            tabs = listOf("Обычные (${regularTabs.size})", "Инкогнито (${privateTabs.size})"),
            selectedIndex = state.activeTabsCollection,
            onSelect = { viewModel.selectTabsCollection(it) },
        )

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val isWide = maxWidth >= 840.dp
            Row(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 14.dp, horizontal = 0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { viewModel.createTab(incognito = showingPrivate) },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (showingPrivate) "Приватная вкладка" else "Новая вкладка")
                            }
                            if (!showingPrivate) {
                                OutlinedButton(
                                    onClick = { showNewGroupDialog = true },
                                    shape = MBrowserTokens.ControlShape,
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Группа") }
                                if (regularTabs.any { !it.pinned }) {
                                    TextButton(
                                        onClick = { showCloseUnpinnedConfirm = true },
                                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                    ) { Text("Закрыть лишние", color = c.error) }
                                }
                            }
                        }
                    }

                    if (showingPrivate) {
                        item {
                            StatusBox(
                                title = "Отдельная приватная коллекция",
                                detail = "Cookies, история и чаты инкогнито удаляются при закрытии вкладок.",
                                tone = SemanticTone.PRIVATE,
                            )
                        }
                        if (privateTabs.isEmpty()) {
                            item {
                                EmptyStateView(
                                    icon = Icons.Outlined.VisibilityOff,
                                    title = "Приватных вкладок нет",
                                    detail = "Откройте вкладку инкогнито с отдельным маршрутом прокси.",
                                    actionLabel = "Открыть инкогнито",
                                    onAction = { viewModel.createTab(incognito = true) },
                                )
                            }
                        } else {
                            items(privateTabs, key = { it.id }) { tab ->
                                TabRuleRow(
                                    tab = tab,
                                    isActive = tab.id == state.activeTabId,
                                    onOpen = { viewModel.selectTab(tab.id) },
                                    onMenu = { menuTargetTab = tab },
                                )
                            }
                        }
                    } else {
                        state.tabGroups.forEach { group ->
                            val groupTabs = regularTabs.filter { it.groupId == group.id }
                            if (groupTabs.isNotEmpty()) {
                                item(key = "grp-${group.id}") {
                                    RuleListRow(
                                        title = group.name,
                                        detail = "Группа · вкладок: ${groupTabs.size}",
                                        leadingIcon = if (group.collapsed) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore,
                                        onClick = { viewModel.toggleGroupCollapse(group.id) },
                                    )
                                }
                                if (!group.collapsed) {
                                    items(groupTabs, key = { it.id }) { tab ->
                                        TabRuleRow(
                                            tab = tab,
                                            isActive = tab.id == state.activeTabId,
                                            onOpen = { viewModel.selectTab(tab.id) },
                                            onMenu = { menuTargetTab = tab },
                                        )
                                    }
                                }
                            }
                        }

                        val ungrouped = regularTabs.filter { it.groupId == null }
                        if (ungrouped.isNotEmpty()) {
                            if (state.tabGroups.any { grp -> regularTabs.any { it.groupId == grp.id } }) {
                                item { SubheadTitle("Без группы") }
                            }
                            items(ungrouped, key = { it.id }) { tab ->
                                TabRuleRow(
                                    tab = tab,
                                    isActive = tab.id == state.activeTabId,
                                    onOpen = { viewModel.selectTab(tab.id) },
                                    onMenu = { menuTargetTab = tab },
                                )
                            }
                        }

                        if (!isWide && state.closedTabs.isNotEmpty()) {
                            item {
                                SubheadTitle("Недавно закрытые")
                                RuleListRow(
                                    title = "Восстановить «${state.closedTabs.first().tab.title}»",
                                    detail = "Закрытых вкладок: ${state.closedTabs.size}",
                                    leadingIcon = Icons.Outlined.Restore,
                                    showBottomDivider = false,
                                    onClick = { viewModel.restoreLastClosedTab() },
                                )
                            }
                        }
                    }
                }

                // Split Detail Pane on >= 840dp Tablets
                if (isWide) {
                    VerticalDivider(thickness = 1.dp, color = c.divider)
                    Column(
                        modifier = Modifier
                            .width(300.dp)
                            .fillMaxHeight()
                            .padding(16.dp),
                    ) {
                        SubheadTitle("Группы и недавние")
                        state.tabGroups.forEach { g ->
                            val count = regularTabs.count { it.groupId == g.id }
                            RuleListRow(
                                title = g.name,
                                detail = "Вкладок: $count",
                                leadingIcon = Icons.Outlined.FolderOpen,
                                onClick = { viewModel.toggleGroupCollapse(g.id) },
                            )
                        }
                        if (state.closedTabs.isNotEmpty()) {
                            SubheadTitle("Закрытые")
                            state.closedTabs.take(5).forEach { rec ->
                                RuleListRow(
                                    title = rec.tab.title,
                                    detail = rec.tab.url,
                                    leadingIcon = Icons.Outlined.Restore,
                                    onClick = { viewModel.restoreLastClosedTab() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Per-row Tab Overflow Sheet ("tab-menu")
    menuTargetTab?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { menuTargetTab = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.surface,
            scrimColor = c.scrim,
            shape = MBrowserTokens.SheetTopShape,
            dragHandle = null,
        ) {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
                SheetHeaderBar(title = "Действия вкладки", onClose = { menuTargetTab = null })
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(target.title, style = MaterialTheme.typography.titleMedium, color = c.ink)
                    if (!target.incognito) {
                        SubheadTitle("Переместить в группу")
                        RuleListRow(
                            title = "Без группы",
                            active = target.groupId == null,
                            onClick = { viewModel.assignTabToGroup(target.id, null); menuTargetTab = null },
                        )
                        state.tabGroups.forEach { grp ->
                            RuleListRow(
                                title = grp.name,
                                active = target.groupId == grp.id,
                                onClick = { viewModel.assignTabToGroup(target.id, grp.id); menuTargetTab = null },
                            )
                        }
                        RuleListRow(
                            title = if (target.pinned) "Открепить вкладку" else "Закрепить вкладку",
                            leadingIcon = Icons.Outlined.PushPin,
                            onClick = { viewModel.togglePinTab(target.id); menuTargetTab = null },
                        )
                        RuleListRow(
                            title = if (target.sleeping) "Пробудить вкладку" else "Приостановить (сон)",
                            leadingIcon = Icons.Outlined.Bedtime,
                            onClick = { viewModel.toggleSleepTab(target.id); menuTargetTab = null },
                        )
                    }
                    if (!target.pinned) {
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = { viewModel.closeTab(target.id); menuTargetTab = null },
                            colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.canvas),
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Закрыть вкладку") }
                    } else {
                        Text("Закреплённая вкладка не закрывается.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    if (showNewGroupDialog) {
        AlertDialog(
            onDismissRequest = { showNewGroupDialog = false },
            title = { Text("Новая группа") },
            text = {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it },
                    label = { Text("Название группы") },
                    singleLine = true,
                    shape = MBrowserTokens.ControlShape,
                )
            },
            confirmButton = {
                Button(
                    enabled = newGroupName.isNotBlank(),
                    onClick = {
                        viewModel.createTabGroup(newGroupName)
                        newGroupName = ""
                        showNewGroupDialog = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Создать") }
            },
            dismissButton = { TextButton(onClick = { showNewGroupDialog = false }) { Text("Отмена") } },
        )
    }

    if (showCloseUnpinnedConfirm) {
        AlertDialog(
            onDismissRequest = { showCloseUnpinnedConfirm = false },
            title = { Text("Закрыть незакреплённые вкладки?") },
            text = {
                StatusBox(
                    title = "Закреплённые и приватные вкладки останутся открыты.",
                    tone = SemanticTone.WARNING,
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.closeUnpinnedTabs(); showCloseUnpinnedConfirm = false },
                    colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.canvas),
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Закрыть вкладки") }
            },
            dismissButton = { TextButton(onClick = { showCloseUnpinnedConfirm = false }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun TabRuleRow(
    tab: BrowserTabState,
    isActive: Boolean,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
) {
    val c = MBrowserColors
    val host = remember(tab.url) { runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url } }
    val statusBadge = when {
        tab.frozen -> "Заморожена" to SemanticTone.WARNING
        tab.sleeping -> "Спит" to SemanticTone.NEUTRAL
        tab.pinned -> "Закреплена" to SemanticTone.POSITIVE
        else -> null
    }
    RuleListRow(
        title = tab.title.ifBlank { "Новая вкладка" },
        detail = host,
        leadingIcon = if (tab.incognito) Icons.Outlined.VisibilityOff else Icons.Outlined.Tab,
        active = isActive,
        privateHighlight = tab.incognito,
        onClick = onOpen,
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                statusBadge?.let { (label, tone) ->
                    StatusPill(label, tone)
                }
                IconButton(
                    onClick = onMenu,
                    modifier = Modifier.size(MBrowserTokens.TouchTarget),
                ) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "Действия с вкладкой", tint = c.inkSecondary)
                }
            }
        }
    )
}
