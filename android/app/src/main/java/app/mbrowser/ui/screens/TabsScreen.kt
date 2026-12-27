@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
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
import app.mbrowser.ui.theme.findActivity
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
    val validGroupIds = remember(state.tabGroups) { state.tabGroups.map { it.id }.toSet() }
    val showingPrivate = state.activeTabsCollection == 1
    val previewRevision by viewModel.integrations.tabPreviews.revision.collectAsStateWithLifecycle()
    val biometric by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val activity = LocalContext.current.findActivity()
    val incognitoLocked = state.customization.biometricLockIncognito && !biometric.incognitoUnlocked
    val openTabWithPreviewCapture: (String) -> Unit = { tabId ->
        val cur = state.activeTab
        if (!state.showNewTabHome && cur.id != tabId) {
            viewModel.integrations.capturePreviewForTab(cur.id, cur.incognito)
        }
        viewModel.tabs.selectTab(tabId)
    }

    var menuTargetTabId by remember { mutableStateOf<String?>(null) }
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
                    item { SectionIntroHeader(title = stringResource(R.string.screen_tabs)) }

                    item {
                        ActionTabRow(
                            tabs = listOf(
                                stringResource(R.string.tabs_regular_count, regularTabs.size),
                                stringResource(R.string.tabs_incognito_count, privateTabs.size),
                            ),
                            selectedIndex = state.activeTabsCollection,
                            onSelect = { viewModel.chrome.selectTabsCollection(it) },
                        )
                    }

                    if (!(showingPrivate && incognitoLocked)) {
                        item {
                            MBrowserActionsRow {
                                MBrowserPrimaryButton(
                                    label = stringResource(R.string.nav_new_tab),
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
                    }

                    if (showingPrivate) {
                        if (incognitoLocked) {
                            item { Spacer(Modifier.height(16.dp)) }
                            item {
                                BiometricLockGate(
                                    title = stringResource(R.string.tabs_private_locked_title),
                                    subtitle = stringResource(R.string.tabs_private_locked_sub),
                                    onUnlock = { activity?.let(viewModel.integrations::unlockIncognito) },
                                )
                            }
                        } else if (privateTabs.isEmpty()) {
                            item {
                                EmptyStateView(
                                    icon = MBrowserIcons.Private,
                                    title = stringResource(R.string.tabs_private_empty_title),
                                    detail = stringResource(R.string.tabs_private_empty_sub),
                                    actionLabel = stringResource(R.string.tabs_open_incognito),
                                    onAction = { viewModel.tabs.createTab(incognito = true) },
                                )
                            }
                        } else {
                            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                            items(privateTabs, key = { it.id }) { tab ->
                                val preview by produceState<Bitmap?>(null, tab.id, tab.incognito, previewRevision) {
                                    value = withContext(Dispatchers.IO) {
                                        viewModel.integrations.tabPreviews.get(tab.id, tab.incognito)
                                    }
                                }
                                TabRuleRow(
                                    tab = tab,
                                    isActive = tab.id == state.activeTabId,
                                    previewBitmap = preview,
                                    onOpen = { openTabWithPreviewCapture(tab.id) },
                                    onMenu = { menuTargetTabId = tab.id },
                                )
                            }
                        }
                    } else {
                        if (regularTabs.isEmpty()) {
                            item {
                                EmptyStateView(
                                    icon = MBrowserIcons.Globe,
                                    title = stringResource(R.string.tabs_regular_empty_title),
                                    detail = stringResource(R.string.tabs_regular_empty_sub),
                                )
                            }
                        } else {
                            val ungrouped = regularTabs.filter { it.groupId == null || it.groupId !in validGroupIds }
                            if (ungrouped.isNotEmpty()) {
                                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                                items(ungrouped, key = { it.id }) { tab ->
                                    val preview by produceState<Bitmap?>(null, tab.id, tab.incognito, previewRevision) {
                                        value = withContext(Dispatchers.IO) {
                                            viewModel.integrations.tabPreviews.get(tab.id, tab.incognito)
                                        }
                                    }
                                    TabRuleRow(
                                        tab = tab,
                                        isActive = tab.id == state.activeTabId,
                                        previewBitmap = preview,
                                        onOpen = { openTabWithPreviewCapture(tab.id) },
                                        onMenu = { menuTargetTabId = tab.id },
                                    )
                                }
                            }
                        }

                        // Tab groups as collapsible disclosures (prototype.js lines 341-342)
                        items(state.tabGroups, key = { "grp-${it.id}" }) { group ->
                            val groupTabs = regularTabs.filter { it.groupId == group.id }
                            MBrowserControlledDisclosure(
                                title = group.name,
                                subtitle = stringResource(R.string.tabs_group_count, groupTabs.size),
                                expanded = !group.collapsed,
                                onToggle = { viewModel.tabs.groups.toggleGroupCollapse(group.id) },
                            ) {
                                if (groupTabs.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.tabs_group_empty),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.inkSecondary,
                                    )
                                } else {
                                    MBrowserRuleList {
                                        groupTabs.forEach { tab ->
                                            val preview by produceState<Bitmap?>(null, tab.id, tab.incognito, previewRevision) {
                                                value = withContext(Dispatchers.IO) {
                                                    viewModel.integrations.tabPreviews.get(tab.id, tab.incognito)
                                                }
                                            }
                                            TabRuleRow(
                                                tab = tab,
                                                isActive = tab.id == state.activeTabId,
                                                previewBitmap = preview,
                                                onOpen = { openTabWithPreviewCapture(tab.id) },
                                                onMenu = { menuTargetTabId = tab.id },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            MBrowserActionsRow {
                                MBrowserTextButton(
                                    label = stringResource(R.string.tabs_new_group),
                                    icon = MBrowserIcons.Plus,
                                    onClick = { showNewGroupSheet = true },
                                )
                                if (regularTabs.any { !it.pinned }) {
                                    MBrowserTextButton(
                                        label = stringResource(R.string.tabs_close_unpinned),
                                        onClick = { showCloseUnpinnedSheet = true },
                                    )
                                }
                            }
                        }

                        if (state.closedTabs.isNotEmpty()) {
                            item {
                                MBrowserDisclosure(title = stringResource(R.string.tabs_recently_closed)) {
                                    val last = state.closedTabs.first().tab
                                    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                                        MBrowserTextButton(
                                            label = stringResource(R.string.tabs_restore_last, last.title),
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
                        SubheadTitle(stringResource(R.string.tabs_selected_pane))
                        val active = if (!showingPrivate && state.activeTab.incognito) {
                            regularTabs.firstOrNull()
                        } else {
                            state.activeTab
                        }
                        if (active == null) {
                            MBrowserRuleList {
                                RuleListRow(
                                    title = stringResource(R.string.tabs_regular_empty_title),
                                    leadingIcon = MBrowserIcons.Globe,
                                    onClick = { viewModel.tabs.createTab(incognito = false) },
                                )
                            }
                        } else if (active.incognito && incognitoLocked) {
                            MBrowserRuleList {
                                RuleListRow(
                                    title = stringResource(R.string.tabs_private_tab_locked),
                                    detail = stringResource(R.string.tabs_unlock_to_view),
                                    leadingIcon = MBrowserIcons.Private,
                                    onClick = { activity?.let(viewModel.integrations::unlockIncognito) },
                                )
                            }
                        } else {
                            val host = remember(active.url) {
                                runCatching { Uri.parse(active.url).host.orEmpty() }.getOrDefault("").ifBlank { active.url }
                            }
                            MBrowserRuleList {
                                RuleListRow(
                                    title = active.title.ifBlank { stringResource(R.string.nav_new_tab) },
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
    }

    // Tab Overflow Sheet ("tab-menu")
    menuTargetTabId?.let { targetId ->
        val target = state.tabs.firstOrNull { it.id == targetId } ?: run {
            menuTargetTabId = null
            return@let
        }
        val noGroupLabel = stringResource(R.string.tabs_no_group)
        val groupOptionIds = listOf("") + state.tabGroups.map { it.id }
        val currentGroupId = target.groupId.orEmpty()

        MBrowserBottomSheet(
            title = stringResource(R.string.tabs_actions_title),
            onDismiss = { menuTargetTabId = null },
        ) {
            Text(
                text = target.title.ifBlank { stringResource(R.string.nav_new_tab) },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            if (!target.incognito) {
                MBrowserSelectField(
                    label = stringResource(R.string.tabs_move_to_group),
                    options = groupOptionIds,
                    selected = currentGroupId,
                    optionLabel = { id ->
                        if (id.isEmpty()) noGroupLabel else state.tabGroups.firstOrNull { it.id == id }?.name ?: noGroupLabel
                    },
                    onSelect = { chosenId ->
                        viewModel.tabs.groups.assignTabToGroup(target.id, chosenId.ifEmpty { null })
                        menuTargetTabId = null
                    },
                )
            }
            MBrowserActionsRow {
                if (!target.incognito) {
                    MBrowserTextButton(
                        label = stringResource(if (target.pinned) R.string.tabs_unpin else R.string.tabs_pin),
                        onClick = { viewModel.tabs.togglePinTab(target.id); menuTargetTabId = null },
                    )
                    MBrowserTextButton(
                        label = stringResource(if (target.sleeping) R.string.common_resume else R.string.tabs_suspend),
                        onClick = { viewModel.tabs.toggleSleepTab(target.id); menuTargetTabId = null },
                    )
                }
                if (!target.pinned) {
                    MBrowserDangerButton(
                        label = stringResource(R.string.tabs_close_tab),
                        onClick = { viewModel.tabs.closeTab(target.id); menuTargetTabId = null },
                    )
                }
            }
            if (target.pinned) {
                Text(
                    text = stringResource(R.string.tabs_pinned_protected),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }
    }

    if (showNewGroupSheet) {
        MBrowserBottomSheet(
            title = stringResource(R.string.tabs_new_group),
            onDismiss = { showNewGroupSheet = false },
        ) {
            MBrowserTextField(
                label = stringResource(R.string.tabs_group_name_label),
                value = newGroupName,
                onValueChange = { newGroupName = it },
                placeholder = stringResource(R.string.tabs_group_name_hint),
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.profiles_create_btn),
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
            title = stringResource(R.string.tabs_close_multiple_title),
            onDismiss = { showCloseUnpinnedSheet = false },
        ) {
            StatusBox(
                title = stringResource(R.string.tabs_close_unpinned_q),
                detail = stringResource(R.string.tabs_close_unpinned_sub),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(R.string.tabs_close_tabs_btn),
                    onClick = { viewModel.tabs.closeUnpinnedTabs(); showCloseUnpinnedSheet = false },
                )
                MBrowserTextButton(
                    label = stringResource(R.string.common_cancel),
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
        tab.frozen -> stringResource(R.string.tabs_status_frozen)
        tab.sleeping -> stringResource(R.string.tabs_status_sleeping)
        tab.pinned -> stringResource(R.string.tabs_status_pinned)
        isActive && !tab.incognito -> stringResource(R.string.tabs_status_active)
        tab.incognito -> stringResource(R.string.tabs_status_private)
        else -> null
    }
    val detail = listOfNotNull(statusPrefix, host.takeIf { it.isNotBlank() && !tab.incognito }).joinToString(" · ")

    RuleListRow(
        title = tab.title.ifBlank { stringResource(R.string.nav_new_tab) },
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
                    contentDescription = stringResource(R.string.tabs_actions_named_desc, tab.title),
                    onClick = onMenu,
                )
            }
        },
    )
}
