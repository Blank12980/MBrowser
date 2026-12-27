@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.HistoryClearPeriod
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.consecutiveVisits
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import androidx.compose.ui.platform.LocalLocale
import java.util.Locale

private const val BYTES_IN_KB = 1024L
private const val SAFE_EXPORT_NAME_MAX_LEN = 32

@Composable
internal fun ReadingListSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
) {
    val c = MBrowserColors
    val locale = LocalLocale.current.platformLocale
    val dateFmt = remember(locale) { SimpleDateFormat("d MMMM", locale) }
    var actionTarget by remember { mutableStateOf<ReadingListEntry?>(null) }
    var pendingExportItem by remember { mutableStateOf<ReadingListEntry?>(null) }

    val zipExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val target = pendingExportItem
        pendingExportItem = null
        if (uri != null && target != null) {
            viewModel.library.exportOfflineReadingToUri(target, uri)
        }
    }

    val todayLabel = stringResource(R.string.history_today)
    val earlierLabel = stringResource(R.string.history_earlier)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader(stringResource(R.string.screen_library)) }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.offline_save_current_page),
                    icon = MBrowserIcons.Archive,
                    onClick = { viewModel.downloads.saveActivePageToReadingList() },
                )
            }
        }
        if (state.readingList.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Archive,
                    title = stringResource(R.string.offline_empty_title),
                    detail = stringResource(R.string.offline_empty_sub),
                )
            }
        } else {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.readingList, key = { it.id }) { item ->
                val exists by androidx.compose.runtime.produceState(
                    initialValue = false,
                    key1 = item.offlineHtmlPath,
                    key2 = state.libraryRefreshVersion,
                ) {
                    value = if (item.offlineHtmlPath.isBlank()) {
                        false
                    } else {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            File(item.offlineHtmlPath).exists()
                        }
                    }
                }
                val domain = remember(item.url) {
                    runCatching { Uri.parse(item.url).host.orEmpty() }.getOrDefault("").ifBlank { item.url }
                }
                val sizeFormatted = formatFileSizeRu(item.offlineSizeKb.toLong() * BYTES_IN_KB)
                val detail = if (exists) {
                    stringResource(R.string.offline_item_detail_ok, domain, sizeFormatted, item.savedScrollPct)
                } else {
                    stringResource(R.string.offline_item_detail_missing, domain, dateFmt.format(Date(item.savedAtMs)))
                }
                RuleListRow(
                    title = item.title,
                    detail = detail,
                    leadingIcon = if (exists) MBrowserIcons.Archive else MBrowserIcons.Book,
                    onClick = { viewModel.downloads.openOfflineReadingItemInBrowser(item) },
                    onLongClick = { actionTarget = item },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (exists) MBrowserIcons.Check else MBrowserIcons.ExclamationCircle,
                                contentDescription = stringResource(
                                    if (exists) R.string.addr_saved_badge else R.string.offline_file_unavailable,
                                ),
                                tint = if (exists) c.positive else c.warning,
                                modifier = Modifier.size(20.dp),
                            )
                            MBrowserIconButton(
                                icon = MBrowserIcons.More,
                                contentDescription = stringResource(R.string.offline_item_actions_desc, item.title),
                                onClick = { actionTarget = item },
                                iconSize = 18.dp,
                            )
                        }
                    },
                )
            }
        }
    }

    actionTarget?.let { item ->
        val exists by androidx.compose.runtime.produceState(
            initialValue = false,
            key1 = item.offlineHtmlPath,
            key2 = state.libraryRefreshVersion,
        ) {
            value = if (item.offlineHtmlPath.isBlank()) false else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                File(item.offlineHtmlPath).exists()
            }
        }
        var confirmDelete by remember(item.id) { mutableStateOf(false) }
        MBrowserBottomSheet(
            title = stringResource(R.string.offline_sheet_title),
            onDismiss = { actionTarget = null },
        ) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, color = c.ink)
            Text(item.url, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_open),
                    onClick = {
                        viewModel.downloads.openOfflineReadingItemInBrowser(item)
                        actionTarget = null
                    },
                )
                if (exists) {
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.offline_export_archive),
                        icon = MBrowserIcons.Archive,
                        onClick = {
                            val safe = item.title
                                .replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_")
                                .take(SAFE_EXPORT_NAME_MAX_LEN)
                                .ifBlank { "page" }
                            pendingExportItem = item
                            actionTarget = null
                            zipExportLauncher.launch("$safe.zip")
                        },
                    )
                    MBrowserTextButton(
                        label = stringResource(R.string.offline_share_archive),
                        icon = MBrowserIcons.Share,
                        onClick = {
                            viewModel.library.shareOfflineReadingArchive(item)
                            actionTarget = null
                        },
                    )
                }
                MBrowserDangerButton(
                    label = stringResource(R.string.common_delete),
                    onClick = { confirmDelete = true },
                )
            }
        }
        if (confirmDelete) {
            ConfirmDeleteDialog(
                title = stringResource(R.string.common_delete),
                detail = item.title,
                onConfirm = {
                    viewModel.library.removeReadingItem(item.id)
                    actionTarget = null
                },
                onDismiss = { confirmDelete = false },
            )
        }
    }
}

@Composable
internal fun HistorySection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
    selectedIds: Set<String>,
    onSelectionChanged: (Set<String>) -> Unit,
    showClearSheet: Boolean,
    onDismissClearSheet: () -> Unit,
) {
    val c = MBrowserColors
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val dateFmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US) }
    var filter by rememberSaveable { mutableStateOf("") }
    var period by remember { mutableStateOf(HistoryClearPeriod.TODAY) }
    var showDeleteSelection by remember { mutableStateOf(false) }

    val groups = remember(state.history, filter) {
        val query = filter.trim()
        state.history.consecutiveVisits().filter { group ->
            group.any { it.title.contains(query, ignoreCase = true) || it.url.contains(query, ignoreCase = true) }
        }
    }
    val startOfToday = remember(state.libraryRefreshVersion, state.history) {
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun toggle(group: List<HistoryEntry>) {
        val ids = group.map { it.id }.toSet()
        onSelectionChanged(if (ids.all { it in selectedIds }) selectedIds - ids else selectedIds + ids)
    }

    val todayLabel = stringResource(R.string.history_today)
    val earlierLabel = stringResource(R.string.history_earlier)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader(stringResource(R.string.screen_library)) }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            Spacer(Modifier.height(12.dp))
            MBrowserTextField(
                label = stringResource(R.string.history_search_label),
                value = filter,
                onValueChange = { filter = it },
                placeholder = stringResource(R.string.history_search_hint),
            )
        }
        if (selectedIds.isNotEmpty()) {
            item {
                val distinctCount = state.history.filter { it.id in selectedIds }.distinctBy { it.url }.size
                SubheadTitle(stringResource(R.string.history_selected_links, distinctCount))
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = stringResource(R.string.common_share),
                        icon = MBrowserIcons.Share,
                        onClick = { viewModel.library.shareHistoryItems(selectedIds) },
                    )
                    MBrowserTextButton(label = stringResource(R.string.common_delete), onClick = { showDeleteSelection = true })
                    MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = { onSelectionChanged(emptySet()) })
                }
            }
        }
        if (groups.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.History,
                    title = stringResource(if (state.history.isEmpty()) R.string.history_empty_title else R.string.bm_no_matches),
                    detail = stringResource(
                        if (state.history.isEmpty()) R.string.history_empty_sub else R.string.history_filter_empty_sub,
                    ),
                )
            }
        } else {
            val (today, earlier) = groups.partition { it.first().visitedAtMs >= startOfToday }
            listOf(todayLabel to today, earlierLabel to earlier).forEach { (label, entries) ->
                if (entries.isNotEmpty()) {
                    item {
                        SubheadTitle(label)
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                    items(entries, key = { it.first().id }) { group ->
                        val newest = group.first()
                        val oldest = group.last()
                        val useDate = newest.visitedAtMs < startOfToday || oldest.visitedAtMs < startOfToday
                        val formatter = if (useDate) dateFmt else timeFmt
                        val latest = formatter.format(Date(newest.visitedAtMs))
                        val time = if (group.size == 1) latest else "${formatter.format(Date(oldest.visitedAtMs))}–$latest"
                        val selected = group.all { it.id in selectedIds }
                        RuleListRow(
                            title = newest.title,
                            detail = "${newest.host} · $time",
                            leadingIcon = if (selected) MBrowserIcons.Check else MBrowserIcons.History,
                            active = selected,
                            showChevron = selectedIds.isEmpty() && group.size == 1,
                            onClick = {
                                if (selectedIds.isEmpty()) viewModel.tabs.navigateToInput(newest.url)
                                else toggle(group)
                            },
                            onLongClick = { toggle(group) },
                            trailing = if (group.size > 1) {
                                { StatusTag(text = "x${group.size}", tone = SemanticTone.NEUTRAL) }
                            } else null,
                        )
                    }
                }
            }
        }
    }

    if (showDeleteSelection) {
        MBrowserBottomSheet(title = stringResource(R.string.history_delete_selected_q), onDismiss = { showDeleteSelection = false }) {
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(R.string.common_delete),
                    onClick = {
                        viewModel.library.deleteHistoryItems(selectedIds)
                        onSelectionChanged(emptySet())
                        showDeleteSelection = false
                    },
                )
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = { showDeleteSelection = false })
            }
        }
    }

    if (showClearSheet) {
        val lastHourLabel = stringResource(R.string.history_period_hour)
        val todayLabel = stringResource(R.string.history_today)
        val allTimeLabel = stringResource(R.string.history_period_all)
        MBrowserBottomSheet(title = stringResource(R.string.history_clear_title), onDismiss = onDismissClearSheet) {
            MBrowserSelectField(
                label = stringResource(R.string.history_period_label),
                options = HistoryClearPeriod.entries,
                selected = period,
                optionLabel = { p ->
                    when (p) {
                        HistoryClearPeriod.LAST_HOUR -> lastHourLabel
                        HistoryClearPeriod.TODAY -> todayLabel
                        HistoryClearPeriod.ALL -> allTimeLabel
                    }
                },
                onSelect = { period = it },
            )
            StatusBox(
                title = stringResource(R.string.history_irreversible_title),
                detail = stringResource(R.string.history_irreversible_sub),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = stringResource(R.string.history_clear_title),
                    onClick = {
                        val wire = when (period) {
                            HistoryClearPeriod.LAST_HOUR -> "last_hour"
                            HistoryClearPeriod.TODAY -> "today"
                            HistoryClearPeriod.ALL -> "all"
                        }
                        viewModel.library.clearHistoryByPeriod(wire)
                        onDismissClearSheet()
                    },
                )
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = onDismissClearSheet)
            }
        }
    }
}
