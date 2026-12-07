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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    val dateFmt = remember { SimpleDateFormat("d MMMM", Locale.forLanguageTag("ru")) }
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

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader("Библиотека") }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить текущую страницу",
                    icon = MBrowserIcons.Archive,
                    onClick = { viewModel.downloads.saveActivePageToReadingList() },
                )
            }
        }
        if (state.readingList.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Archive,
                    title = "Офлайн-копий пока нет",
                    detail = "Откройте страницу и сохраните её из меню.",
                )
            }
        } else {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.readingList, key = { it.id }) { item ->
                val exists = remember(item.offlineHtmlPath, state.libraryRefreshVersion) {
                    item.offlineHtmlPath.isNotBlank() && File(item.offlineHtmlPath).exists()
                }
                val domain = remember(item.url) {
                    runCatching { Uri.parse(item.url).host.orEmpty() }.getOrDefault("").ifBlank { item.url }
                }
                val sizeFormatted = formatFileSizeRu(item.offlineSizeKb.toLong() * BYTES_IN_KB)
                val detail = if (exists) {
                    "$domain · $sizeFormatted · HTML · прочитано ${item.savedScrollPct}%"
                } else {
                    "$domain · ${dateFmt.format(Date(item.savedAtMs))} · недоступна"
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
                                contentDescription = if (exists) "Сохранено" else "Файл недоступен",
                                tint = if (exists) c.positive else c.warning,
                                modifier = Modifier.size(20.dp),
                            )
                            MBrowserIconButton(
                                icon = MBrowserIcons.More,
                                contentDescription = "Действия с «${item.title}»",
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
        val exists = item.offlineHtmlPath.isNotBlank() && File(item.offlineHtmlPath).exists()
        MBrowserBottomSheet(
            title = "Офлайн-страница",
            onDismiss = { actionTarget = null },
        ) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, color = c.ink)
            Text(item.url, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Открыть",
                    onClick = {
                        viewModel.downloads.openOfflineReadingItemInBrowser(item)
                        actionTarget = null
                    },
                )
                if (exists) {
                    MBrowserSecondaryButton(
                        label = "Экспортировать в архив",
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
                        label = "Поделиться архивом",
                        icon = MBrowserIcons.Share,
                        onClick = {
                            viewModel.library.shareOfflineReadingArchive(item)
                            actionTarget = null
                        },
                    )
                }
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = {
                        viewModel.library.removeReadingItem(item.id)
                        actionTarget = null
                    },
                )
            }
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
    var period by remember { mutableStateOf("Сегодня") }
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

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader("Библиотека") }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            Spacer(Modifier.height(12.dp))
            MBrowserTextField(
                label = "Поиск по истории",
                value = filter,
                onValueChange = { filter = it },
                placeholder = "Название или домен",
            )
        }
        if (selectedIds.isNotEmpty()) {
            item {
                val distinctCount = state.history.filter { it.id in selectedIds }.distinctBy { it.url }.size
                SubheadTitle("Выбрано ссылок · $distinctCount")
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = "Поделиться",
                        icon = MBrowserIcons.Share,
                        onClick = { viewModel.library.shareHistoryItems(selectedIds) },
                    )
                    MBrowserTextButton(label = "Удалить", onClick = { showDeleteSelection = true })
                    MBrowserTextButton(label = "Отмена", onClick = { onSelectionChanged(emptySet()) })
                }
            }
        }
        if (groups.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.History,
                    title = if (state.history.isEmpty()) "История пуста" else "Совпадений нет",
                    detail = if (state.history.isEmpty()) {
                        "Здесь появятся посещённые сайты обычных вкладок."
                    } else {
                        "Попробуйте другое слово."
                    },
                )
            }
        } else {
            val (today, earlier) = groups.partition { it.first().visitedAtMs >= startOfToday }
            listOf("Сегодня" to today, "Ранее" to earlier).forEach { (label, entries) ->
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
        MBrowserBottomSheet(title = "Удалить выбранные посещения?", onDismiss = { showDeleteSelection = false }) {
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = {
                        viewModel.library.deleteHistoryItems(selectedIds)
                        onSelectionChanged(emptySet())
                        showDeleteSelection = false
                    },
                )
                MBrowserTextButton(label = "Отмена", onClick = { showDeleteSelection = false })
            }
        }
    }

    if (showClearSheet) {
        MBrowserBottomSheet(title = "Очистка истории", onDismiss = onDismissClearSheet) {
            MBrowserSelectField(
                label = "Период",
                options = listOf("Последний час", "Сегодня", "Всё время"),
                selected = period,
                onSelect = { period = it },
            )
            StatusBox(
                title = "Удаление необратимо",
                detail = "Закладки и загруженные файлы сохранятся.",
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = "Очистить историю",
                    onClick = {
                        viewModel.library.clearHistoryByPeriod(period)
                        onDismissClearSheet()
                    },
                )
                MBrowserTextButton(label = "Отмена", onClick = onDismissClearSheet)
            }
        }
    }
}
