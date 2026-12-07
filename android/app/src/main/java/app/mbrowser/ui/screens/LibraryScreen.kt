@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.HistoryEntry
import app.mbrowser.data.consecutiveVisits
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val tabs = LibrarySubTab.entries
    val selectedIdx = tabs.indexOf(state.activeLibraryTab).coerceAtLeast(0)

    val tabState = rememberSaveableStateHolder()
    var selectedHistoryIds by remember(state.activeLibraryTab) { mutableStateOf(emptySet<String>()) }
    val historySelection = state.activeLibraryTab == LibrarySubTab.HISTORY && selectedHistoryIds.isNotEmpty()
    BackHandler(enabled = historySelection) { selectedHistoryIds = emptySet() }

    var showBookmarksMenu by remember { mutableStateOf(false) }
    var showClearHistorySheet by remember { mutableStateOf(false) }
    var showAddPasswordSheet by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html")
    ) { uri ->
        if (uri != null) {
            val html = viewModel.library.exportBookmarksHtml()
            context.contentResolver.openOutputStream(uri)?.use { it.write(html.toByteArray()) }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val html = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
            if (html.isNotBlank()) viewModel.library.importBookmarksHtml(html)
        }
    }

    val addBookLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.docs.importBookFromUriToLibrary(uri)
    }

    MBrowserSectionScaffold(
        onBack = { if (historySelection) selectedHistoryIds = emptySet() else onBack() },
        wideSplit = state.activeLibraryTab == LibrarySubTab.BOOKMARKS || state.activeLibraryTab == LibrarySubTab.BOOKS,
        trailingAction = {
            if (!historySelection) {
                MBrowserIconButton(
                    icon = MBrowserIcons.Refresh,
                    contentDescription = "Обновить библиотеку",
                    onClick = viewModel.chrome::refreshLibraryTab,
                )
            }
            when (state.activeLibraryTab) {
                LibrarySubTab.BOOKMARKS -> MBrowserIconButton(
                    icon = MBrowserIcons.More,
                    contentDescription = "Управление закладками",
                    onClick = { showBookmarksMenu = true },
                )
                LibrarySubTab.BOOKS -> MBrowserIconButton(
                    icon = MBrowserIcons.Plus,
                    contentDescription = "Добавить книгу",
                    onClick = { addBookLauncher.launch(arrayOf("*/*")) },
                )
                LibrarySubTab.HISTORY -> if (!historySelection) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.More,
                        contentDescription = "Очистить историю",
                        onClick = { showClearHistorySheet = true },
                    )
                }
                LibrarySubTab.PASSWORDS -> MBrowserIconButton(
                    icon = MBrowserIcons.Plus,
                    contentDescription = "Новый пароль",
                    onClick = { showAddPasswordSheet = true },
                )
                else -> Unit
            }
        },
    ) { hPad ->
        PullToRefreshBox(
            isRefreshing = state.refreshingLibraryTab == state.activeLibraryTab,
            onRefresh = viewModel.chrome::refreshLibraryTab,
            modifier = Modifier.fillMaxSize(),
        ) {
            tabState.SaveableStateProvider(state.activeLibraryTab.name) {
                when (state.activeLibraryTab) {
                    LibrarySubTab.BOOKMARKS -> BookmarksSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabs.map { it.label },
                        selectedTabIdx = selectedIdx,
                        onSelectTab = { idx -> viewModel.chrome.selectLibraryTab(tabs[idx]) },
                        showBookmarksMenu = showBookmarksMenu,
                        onDismissBookmarksMenu = { showBookmarksMenu = false },
                        onExport = { exportLauncher.launch("mbrowser-bookmarks.html") },
                        onImport = { importLauncher.launch(arrayOf("text/html", "*/*")) },
                    )
                    LibrarySubTab.BOOKS -> LibraryBooksSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabs.map { it.label },
                        selectedTabIdx = selectedIdx,
                        onSelectTab = { idx -> viewModel.chrome.selectLibraryTab(tabs[idx]) },
                        onPickFileToAdd = { addBookLauncher.launch(arrayOf("*/*")) },
                    )
                    LibrarySubTab.READING_LIST -> ReadingListSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabs.map { it.label },
                        selectedTabIdx = selectedIdx,
                        onSelectTab = { idx -> viewModel.chrome.selectLibraryTab(tabs[idx]) },
                    )
                    LibrarySubTab.HISTORY -> HistorySection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabs.map { it.label },
                        selectedTabIdx = selectedIdx,
                        onSelectTab = { idx -> viewModel.chrome.selectLibraryTab(tabs[idx]) },
                        selectedIds = selectedHistoryIds,
                        onSelectionChanged = { selectedHistoryIds = it },
                        showClearSheet = showClearHistorySheet,
                        onDismissClearSheet = { showClearHistorySheet = false },
                    )
                    LibrarySubTab.DOWNLOADS -> DownloadsSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabs.map { it.label },
                        selectedTabIdx = selectedIdx,
                        onSelectTab = { idx -> viewModel.chrome.selectLibraryTab(tabs[idx]) },
                    )
                    LibrarySubTab.PASSWORDS -> PasswordsSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabs.map { it.label },
                        selectedTabIdx = selectedIdx,
                        onSelectTab = { idx -> viewModel.chrome.selectLibraryTab(tabs[idx]) },
                        showAddSheet = showAddPasswordSheet,
                        onDismissAddSheet = { showAddPasswordSheet = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun BookmarksSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: androidx.compose.ui.unit.Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
    showBookmarksMenu: Boolean,
    onDismissBookmarksMenu: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    val c = MBrowserColors
    var search by remember { mutableStateOf("") }
    var selectedFolder by remember { mutableStateOf<String?>(null) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var showMultiSelectSheet by remember { mutableStateOf(false) }
    var showAddEdit by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<BookmarkEntry?>(null) }

    val folders = remember(state.bookmarks) { state.bookmarks.map { it.folder }.distinct().sorted() }
    val allTags = remember(state.bookmarks) {
        state.bookmarks.flatMap { it.tags }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
    }
    val filtered = remember(state.bookmarks, search, selectedFolder, selectedTag) {
        state.bookmarks.filter { bm ->
            val matchFolder = selectedFolder == null || bm.folder == selectedFolder
            val matchTag = selectedTag == null || bm.tags.any { it.equals(selectedTag, ignoreCase = true) }
            val q = search.trim().lowercase()
            val matchQuery = q.isEmpty() ||
                bm.title.lowercase().contains(q) ||
                bm.url.lowercase().contains(q) ||
                bm.note.lowercase().contains(q) ||
                bm.folder.lowercase().contains(q) ||
                bm.tags.any { it.lowercase().contains(q) }
            matchFolder && matchTag && matchQuery
        }
    }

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
                item { SectionIntroHeader("Библиотека") }
                item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
                item {
                    Spacer(Modifier.height(12.dp))
                    MBrowserTextField(
                        label = "Поиск по закладкам",
                        value = search,
                        onValueChange = { search = it },
                        placeholder = "Название, адрес, тег или заметка",
                    )
                    if (!isWide && folders.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                shape = MBrowserTokens.ControlShape,
                                color = if (selectedFolder == null) c.accentQuiet else c.surfaceQuiet,
                                border = BorderStroke(1.dp, if (selectedFolder == null) c.accent else c.divider),
                                modifier = Modifier
                                    .clip(MBrowserTokens.ControlShape)
                                    .clickable { selectedFolder = null },
                            ) {
                                Text(
                                    text = "Все (${state.bookmarks.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selectedFolder == null) c.accent else c.inkSecondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                            folders.forEach { folder ->
                                val active = selectedFolder == folder
                                Surface(
                                    shape = MBrowserTokens.ControlShape,
                                    color = if (active) c.accentQuiet else c.surfaceQuiet,
                                    border = BorderStroke(1.dp, if (active) c.accent else c.divider),
                                    modifier = Modifier
                                        .clip(MBrowserTokens.ControlShape)
                                        .clickable { selectedFolder = if (active) null else folder },
                                ) {
                                    Text(
                                        text = folder,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) c.accent else c.inkSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (allTags.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            allTags.forEach { tag ->
                                val active = selectedTag.equals(tag, ignoreCase = true)
                                Surface(
                                    shape = MBrowserTokens.ControlShape,
                                    color = if (active) c.accentQuiet else c.surface,
                                    border = BorderStroke(1.dp, if (active) c.accent else c.divider),
                                    modifier = Modifier
                                        .clip(MBrowserTokens.ControlShape)
                                        .clickable { selectedTag = if (active) null else tag },
                                ) {
                                    Text(
                                        text = "#$tag",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (active) c.accent else c.inkSecondary,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    )
                                }
                            }
                        }
                    }
                    MBrowserActionsRow {
                        MBrowserPrimaryButton(
                            label = "Новая закладка",
                            icon = MBrowserIcons.Plus,
                            onClick = { editTarget = null; showAddEdit = true },
                        )
                    }
                }

                if (filtered.isEmpty()) {
                    item {
                        val hasFilters = search.isNotEmpty() || selectedFolder != null || selectedTag != null
                        EmptyStateView(
                            icon = MBrowserIcons.Bookmark,
                            title = if (state.bookmarks.isEmpty()) "Закладок пока нет" else "Совпадений нет",
                            detail = if (state.bookmarks.isEmpty()) {
                                "Добавьте ссылку, чтобы быстро открыть её позже."
                            } else {
                                "Попробуйте другое слово или сбросьте фильтры."
                            },
                            actionLabel = if (hasFilters) "Сбросить фильтры" else null,
                            onAction = if (hasFilters) {
                                { search = ""; selectedFolder = null; selectedTag = null }
                            } else null,
                        )
                    }
                } else {
                    item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                    items(filtered, key = { it.id }) { bm ->
                        val domain = remember(bm.url) {
                            runCatching { Uri.parse(bm.url).host.orEmpty() }.getOrDefault("").ifBlank { bm.url }
                        }
                        val tagsText = if (bm.tags.isNotEmpty()) " · #${bm.tags.joinToString(" #")}" else ""
                        val notePreview = bm.note.trim().take(48).takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                        RuleListRow(
                            title = bm.title,
                            detail = "$domain · ${bm.folder}$tagsText$notePreview",
                            onClick = { viewModel.tabs.navigateToInput(bm.url) },
                            showChevron = false,
                            trailing = {
                                MBrowserIconButton(
                                    icon = MBrowserIcons.More,
                                    contentDescription = "Редактировать «${bm.title}»",
                                    onClick = { editTarget = bm; showAddEdit = true },
                                )
                            }
                        )
                    }
                }
            }

            if (isWide) {
                VerticalDivider(thickness = 1.dp, color = c.divider)
                Column(modifier = Modifier.width(260.dp).fillMaxHeight().padding(16.dp)) {
                    SubheadTitle("Папки")
                    MBrowserRuleList {
                        RuleListRow(
                            title = "Все папки",
                            detail = "${state.bookmarks.size}",
                            leadingIcon = MBrowserIcons.Bookmark,
                            active = selectedFolder == null,
                            onClick = { selectedFolder = null },
                        )
                        folders.forEach { folder ->
                            val cnt = state.bookmarks.count { it.folder == folder }
                            RuleListRow(
                                title = folder,
                                detail = "$cnt",
                                leadingIcon = MBrowserIcons.Bookmark,
                                active = selectedFolder == folder,
                                onClick = { selectedFolder = folder },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showBookmarksMenu) {
        MBrowserBottomSheet(
            title = "Управление закладками",
            onDismiss = onDismissBookmarksMenu,
        ) {
            MBrowserRuleList {
                RuleListRow(
                    title = "Выбрать несколько",
                    leadingIcon = MBrowserIcons.Check,
                    onClick = { onDismissBookmarksMenu(); showMultiSelectSheet = true },
                )
                RuleListRow(
                    title = "Импортировать HTML",
                    leadingIcon = MBrowserIcons.File,
                    onClick = { onDismissBookmarksMenu(); onImport() },
                )
                RuleListRow(
                    title = "Экспортировать HTML",
                    leadingIcon = MBrowserIcons.Download,
                    showBottomDivider = false,
                    onClick = { onDismissBookmarksMenu(); onExport() },
                )
            }
        }
    }

    if (showMultiSelectSheet) {
        var selectedIds by remember { mutableStateOf(setOf<String>()) }
        val folderChoices = (folders + listOf("Общее", "Маршруты", "Разработка", "Справочники")).distinct()
        var targetFolder by remember { mutableStateOf(folderChoices.firstOrNull() ?: "Общее") }
        var customNewFolder by remember { mutableStateOf("") }

        MBrowserBottomSheet(
            title = "Выбор закладок",
            onDismiss = { showMultiSelectSheet = false },
        ) {
            state.bookmarks.forEach { bm ->
                val checked = bm.id in selectedIds
                RuleListRow(
                    title = bm.title,
                    detail = bm.folder,
                    showChevron = false,
                    onClick = { selectedIds = if (checked) selectedIds - bm.id else selectedIds + bm.id },
                    trailing = {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { v -> selectedIds = if (v) selectedIds + bm.id else selectedIds - bm.id },
                        )
                    }
                )
            }
            MBrowserSelectField(
                label = "Целевая папка",
                options = folderChoices,
                selected = targetFolder,
                onSelect = { targetFolder = it; customNewFolder = "" },
            )
            MBrowserTextField(
                label = "Или новая папка",
                value = customNewFolder,
                onValueChange = { customNewFolder = it },
                placeholder = "Название новой папки",
            )
            MBrowserActionsRow {
                val destFolder = customNewFolder.trim().ifBlank { targetFolder }
                MBrowserSecondaryButton(
                    label = "Переместить",
                    enabled = selectedIds.isNotEmpty() && destFolder.isNotBlank(),
                    onClick = {
                        viewModel.library.moveBookmarksToFolder(selectedIds, destFolder)
                        showMultiSelectSheet = false
                    },
                )
                MBrowserDangerButton(
                    label = "Удалить выбранные",
                    enabled = selectedIds.isNotEmpty(),
                    onClick = {
                        viewModel.library.deleteBookmarks(selectedIds)
                        showMultiSelectSheet = false
                    },
                )
            }
        }
    }

    if (showAddEdit) {
        var title by remember { mutableStateOf(editTarget?.title ?: state.activeTab.title) }
        var url by remember { mutableStateOf(editTarget?.url ?: state.activeTab.url) }
        var folder by remember { mutableStateOf(editTarget?.folder ?: "Общее") }
        var tags by remember { mutableStateOf(editTarget?.tags?.joinToString(", ") ?: "") }
        var note by remember { mutableStateOf(editTarget?.note ?: "") }
        var pinNewTab by remember { mutableStateOf(editTarget?.pinnedOnNewTab ?: false) }

        MBrowserBottomSheet(
            title = "Редактор закладки",
            onDismiss = { showAddEdit = false },
        ) {
            MBrowserTextField(label = "Название", value = title, onValueChange = { title = it })
            MBrowserTextField(label = "Адрес", value = url, onValueChange = { url = it })
            MBrowserTextField(label = "Папка", value = folder, onValueChange = { folder = it })
            MBrowserTextField(label = "Теги через запятую", value = tags, onValueChange = { tags = it })
            MBrowserTextField(
                label = "Заметка",
                value = note,
                onValueChange = { note = it },
                singleLine = false,
                minLines = 2,
                maxLines = 4,
            )
            MBrowserToggleRow(
                title = "Закрепить на стартовой",
                checked = pinNewTab,
                onCheckedChange = { pinNewTab = it },
                showBottomDivider = false,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = title.isNotBlank() && url.isNotBlank(),
                    onClick = {
                        viewModel.library.addOrUpdateBookmark(title, url, folder, tags, note, pinNewTab, editTarget?.id)
                        showAddEdit = false
                    },
                )
                editTarget?.let { bm ->
                    MBrowserDangerButton(
                        label = "Удалить",
                        onClick = {
                            viewModel.library.deleteBookmarks(setOf(bm.id))
                            showAddEdit = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadingListSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: androidx.compose.ui.unit.Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
) {
    val c = MBrowserColors
    val dateFmt = remember { SimpleDateFormat("d MMMM", Locale("ru")) }
    var actionTarget by remember { mutableStateOf<app.mbrowser.data.ReadingListEntry?>(null) }
    var pendingExportItem by remember { mutableStateOf<app.mbrowser.data.ReadingListEntry?>(null) }

    val zipExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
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
                val domain = remember(item.url) { runCatching { Uri.parse(item.url).host.orEmpty() }.getOrDefault("").ifBlank { item.url } }
                val sizeFormatted = formatFileSizeRu(item.offlineSizeKb.toLong() * 1024L)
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
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    }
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
                    onClick = { viewModel.downloads.openOfflineReadingItemInBrowser(item); actionTarget = null },
                )
                if (exists) {
                    MBrowserSecondaryButton(
                        label = "Экспортировать в архив",
                        icon = MBrowserIcons.Archive,
                        onClick = {
                            val safe = item.title.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_").take(32).ifBlank { "page" }
                            pendingExportItem = item
                            actionTarget = null
                            zipExportLauncher.launch("$safe.zip")
                        },
                    )
                    MBrowserTextButton(
                        label = "Поделиться архивом",
                        icon = MBrowserIcons.Share,
                        onClick = { viewModel.library.shareOfflineReadingArchive(item); actionTarget = null },
                    )
                }
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = { viewModel.library.removeReadingItem(item.id); actionTarget = null },
                )
            }
        }
    }
}

@Composable
private fun HistorySection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: androidx.compose.ui.unit.Dp,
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
                SubheadTitle("Выбрано ссылок · ${state.history.filter { it.id in selectedIds }.distinctBy { it.url }.size}")
                MBrowserActionsRow {
                    MBrowserTextButton(label = "Поделиться", icon = MBrowserIcons.Share, onClick = {
                        viewModel.library.shareHistoryItems(selectedIds)
                    })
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
                            onClick = { if (selectedIds.isEmpty()) viewModel.tabs.navigateToInput(newest.url) else toggle(group) },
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
                MBrowserDangerButton(label = "Удалить", onClick = {
                    viewModel.library.deleteHistoryItems(selectedIds)
                    onSelectionChanged(emptySet())
                    showDeleteSelection = false
                })
                MBrowserTextButton(label = "Отмена", onClick = { showDeleteSelection = false })
            }
        }
    }

    if (showClearSheet) {
        MBrowserBottomSheet(
            title = "Очистка истории",
            onDismiss = onDismissClearSheet,
        ) {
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
                    onClick = { viewModel.library.clearHistoryByPeriod(period); onDismissClearSheet() },
                )
                MBrowserTextButton(label = "Отмена", onClick = onDismissClearSheet)
            }
        }
    }
}

@Composable
private fun DownloadsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: androidx.compose.ui.unit.Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
) {
    val c = MBrowserColors
    var showAddDownload by remember { mutableStateOf(false) }
    var showNewDocument by remember { mutableStateOf(false) }
    var downloadUrl by remember { mutableStateOf("") }
    var selectedItem by remember { mutableStateOf<DownloadTaskEntry?>(null) }

    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { it?.let(viewModel.docs::openDocumentFromUri) }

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
                    label = "Добавить ссылку",
                    icon = MBrowserIcons.Plus,
                    onClick = { showAddDownload = true },
                )
                MBrowserSecondaryButton(
                    label = "Открыть файл",
                    onClick = { picker.launch(arrayOf("*/*")) },
                )
                MBrowserTextButton(
                    label = "Новый документ",
                    icon = MBrowserIcons.Pencil,
                    onClick = { showNewDocument = true },
                )
            }
        }
        if (state.downloads.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Download,
                    title = "Загрузок пока нет",
                    detail = "Сохранённые архивы и файлы появятся здесь.",
                )
            }
        } else {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.downloads, key = { it.id }) { item ->
                RuleListRow(
                    title = item.filename,
                    detail = formatDownloadDetailLine(item),
                    leadingIcon = fileTypeIcon(item.filename, item.kind),
                    showBottomDivider = true,
                    onClick = { selectedItem = item },
                    onLongClick = { selectedItem = item },
                    trailing = {
                        DownloadStatusIndicator(
                            item = item,
                            onCancelOrResume = {
                                if (!item.completed && item.failedMessage == null) {
                                    viewModel.downloads.toggleDownloadPause(item)
                                } else if (item.failedMessage != null) {
                                    viewModel.downloads.retryDownload(item)
                                }
                            }
                        )
                    }
                )
            }
        }
    }

    selectedItem?.let { item ->
        val sizeSummary = if (item.totalBytes > 0L) formatFileSizeRu(item.totalBytes) else formatFileSizeRu(item.downloadedBytes)
        val extLabel = fileExtensionLabel(item.filename, item.kind)
        MBrowserBottomSheet(
            title = "Действия с файлом",
            onDismiss = { selectedItem = null },
        ) {
            Text(item.filename, style = MaterialTheme.typography.titleMedium, color = c.ink)
            Text(
                "$sizeSummary · $extLabel",
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
            )
            item.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary) }
            item.failedMessage?.let { err ->
                StatusBox(
                    title = "Ошибка загрузки",
                    detail = err,
                    tone = SemanticTone.ERROR,
                )
            }
            MBrowserActionsRow {
                val canPauseOrResume = item.kind == "file" && (item.resumable || item.paused)
                if (item.failedMessage != null) {
                    MBrowserPrimaryButton(
                        label = if (item.kind == "file" && item.resumable && item.downloadedBytes > 0) "Продолжить" else "Повторить",
                        icon = MBrowserIcons.Refresh,
                        onClick = { viewModel.downloads.retryDownload(item); selectedItem = null },
                    )
                } else if (!item.completed && canPauseOrResume) {
                    MBrowserSecondaryButton(
                        label = if (item.paused) "Продолжить" else "Приостановить",
                        onClick = { viewModel.downloads.toggleDownloadPause(item); selectedItem = null },
                    )
                }
                if (item.completed) {
                    MBrowserSecondaryButton(
                        label = "Открыть файл",
                        onClick = { viewModel.downloads.openDownloadedArchiveInBrowser(item); selectedItem = null },
                    )
                    if (app.mbrowser.engine.supportsLocalDocument(item.filename)) {
                        MBrowserTextButton(
                            label = "Добавить в библиотеку",
                            icon = MBrowserIcons.Book,
                            onClick = { viewModel.docs.addDownloadToLibrary(item); selectedItem = null },
                        )
                    }
                    MBrowserTextButton(
                        label = "Отправить в чат",
                        icon = MBrowserIcons.Share,
                        onClick = { viewModel.downloads.shareDownloadedFile(item); selectedItem = null },
                    )
                    MBrowserTextButton(
                        label = "Вложить в ИИ-чат",
                        icon = MBrowserIcons.Agent,
                        onClick = { viewModel.pointText.sendDownloadFileToAgent(item); selectedItem = null },
                    )
                }
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = { viewModel.downloads.removeDownload(item.id); selectedItem = null },
                )
            }
        }
    }

    if (showAddDownload) {
        MBrowserBottomSheet(
            title = "Новая загрузка",
            onDismiss = { showAddDownload = false },
        ) {
            MBrowserTextField(
                label = "Адрес файла",
                value = downloadUrl,
                onValueChange = { downloadUrl = it },
                placeholder = "https://atlas.example/map.pdf",
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Начать загрузку",
                    enabled = downloadUrl.isNotBlank(),
                    onClick = {
                        viewModel.downloads.startDownload(downloadUrl)
                        downloadUrl = ""
                        showAddDownload = false
                    },
                )
            }
        }
    }

    if (showNewDocument) {
        MBrowserBottomSheet(
            title = "Новый документ",
            onDismiss = { showNewDocument = false },
        ) {
            RuleListRow(
                title = "Markdown-документ (.md)",
                detail = "Заголовки, списки, код и предпросмотр",
                leadingIcon = MBrowserIcons.File,
                onClick = {
                    showNewDocument = false
                    viewModel.docs.openNewLocalDocument("Документ.md", "# Заголовок\n\n")
                },
            )
            RuleListRow(
                title = "Текстовая заметка (.txt)",
                detail = "Простой текстовый документ",
                leadingIcon = MBrowserIcons.File,
                onClick = {
                    showNewDocument = false
                    viewModel.docs.openNewLocalDocument("Заметка.txt", "")
                },
            )
            RuleListRow(
                title = "Таблица (.csv)",
                detail = "Строки и колонки с просмотром сетки",
                leadingIcon = MBrowserIcons.File,
                onClick = {
                    showNewDocument = false
                    viewModel.docs.openNewLocalDocument("Таблица.csv", "Колонка 1,Колонка 2\nЗначение 1,Значение 2\n")
                },
            )
            RuleListRow(
                title = "JSON-файл (.json)",
                detail = "Структурированные данные с форматированием",
                leadingIcon = MBrowserIcons.File,
                onClick = {
                    showNewDocument = false
                    viewModel.docs.openNewLocalDocument(
                        "Данные.json",
                        """
                        {
                          "key": "value"
                        }
                        """.trimIndent() + "\n",
                    )
                },
            )
            RuleListRow(
                title = "Веб-страница (.html)",
                detail = "HTML-разметка с живым предпросмотром",
                leadingIcon = MBrowserIcons.Code,
                onClick = {
                    showNewDocument = false
                    val starterHtml = """
                        <!DOCTYPE html>
                        <html>
                        <body>
                          <h1>Заголовок</h1>
                          <p>Текст документа</p>
                        </body>
                        </html>
                    """.trimIndent() + "\n"
                    viewModel.docs.openNewLocalDocument("Страница.html", starterHtml)
                },
            )
            RuleListRow(
                title = "Документ Word (.docx)",
                detail = "OOXML-документ с разделами",
                leadingIcon = MBrowserIcons.File,
                onClick = {
                    showNewDocument = false
                    val bytes = app.mbrowser.engine.LocalDocumentWriters.writeDocxBytes(
                        listOf(app.mbrowser.engine.DocumentSection("Новый документ", "Начните ввод текста здесь."))
                    )
                    viewModel.docs.openNewLocalDocument("Документ.docx", "", initialBytes = bytes)
                },
            )
            RuleListRow(
                title = "Таблица Excel (.xlsx)",
                detail = "Книга с листами и ячейками",
                leadingIcon = MBrowserIcons.Table,
                onClick = {
                    showNewDocument = false
                    val sheetRows = listOf(listOf("Заголовок 1", "Заголовок 2"), listOf("", ""))
                    val bytes = app.mbrowser.engine.LocalDocumentWriters.writeXlsxBytes(
                        listOf(app.mbrowser.engine.DocumentSection("Лист 1", rows = sheetRows)),
                    )
                    viewModel.docs.openNewLocalDocument("Таблица.xlsx", "", initialBytes = bytes)
                },
            )
            RuleListRow(
                title = "Презентация (.pptx)",
                detail = "Слайды 16:9 с редактированием",
                leadingIcon = MBrowserIcons.Layout,
                showBottomDivider = false,
                onClick = {
                    showNewDocument = false
                    val bytes = app.mbrowser.engine.LocalDocumentWriters.writePptxBytes(
                        listOf(app.mbrowser.engine.DocumentSection("Титульный слайд", "Подзаголовок презентации"))
                    )
                    viewModel.docs.openNewLocalDocument("Презентация.pptx", "", initialBytes = bytes)
                },
            )
        }
    }
}

@Composable
private fun PasswordsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: androidx.compose.ui.unit.Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
    showAddSheet: Boolean,
    onDismissAddSheet: () -> Unit,
) {
    val c = MBrowserColors
    var editTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }
    var detailTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
    ) {
        item { SectionIntroHeader("Библиотека") }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
        item {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Записи текущего профиля · Keystore AES-256",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            Spacer(Modifier.height(10.dp))
        }
        if (state.passwords.isEmpty()) {
            item {
                EmptyStateView(
                    icon = MBrowserIcons.Key,
                    title = "Паролей пока нет",
                    detail = "Добавьте запись вручную для подстановки на сайтах.",
                )
            }
        } else {
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.passwords, key = { it.id }) { pwd ->
                RuleListRow(
                    title = pwd.domain,
                    detail = pwd.username.ifBlank { "Сохранённый логин" },
                    leadingIcon = MBrowserIcons.Key,
                    onClick = { detailTarget = pwd },
                )
            }
        }
    }

    detailTarget?.let { pwd ->
        var revealPassword by remember(pwd.id) { mutableStateOf(false) }
        MBrowserBottomSheet(
            title = "Действия с паролем",
            onDismiss = { detailTarget = null },
        ) {
            Text(pwd.domain, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
            if (pwd.username.isNotBlank()) {
                Text("Логин: ${pwd.username}", style = MaterialTheme.typography.bodyMedium, color = c.ink)
            }
            MBrowserTextField(
                label = "Пароль",
                value = pwd.password,
                onValueChange = {},
                readOnly = true,
                visualTransformation = if (revealPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    MBrowserTextButton(
                        label = if (revealPassword) "Скрыть" else "Показать",
                        onClick = { revealPassword = !revealPassword },
                    )
                },
            )
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = "Подставить",
                    onClick = { viewModel.library.autofillPassword(pwd); detailTarget = null },
                )
                MBrowserTextButton(
                    label = "Копировать",
                    onClick = { viewModel.geckoEngine.actions.copyToClipboard("Пароль", pwd.password) },
                )
                MBrowserTextButton(
                    label = "Редактировать",
                    onClick = { editTarget = pwd; detailTarget = null },
                )
                MBrowserDangerButton(
                    label = "Удалить",
                    onClick = { viewModel.library.deletePassword(pwd.id); detailTarget = null },
                )
            }
        }
    }

    if (showAddSheet || editTarget != null) {
        var domain by remember(editTarget) { mutableStateOf(editTarget?.domain ?: "") }
        var user by remember(editTarget) { mutableStateOf(editTarget?.username ?: "") }
        var pass by remember(editTarget) { mutableStateOf(editTarget?.password ?: "") }
        var note by remember(editTarget) { mutableStateOf(editTarget?.note ?: "") }

        MBrowserBottomSheet(
            title = "Запись пароля",
            onDismiss = { editTarget = null; onDismissAddSheet() },
        ) {
            MBrowserTextField(label = "Домен", value = domain, onValueChange = { domain = it })
            MBrowserTextField(label = "Логин", value = user, onValueChange = { user = it })
            MBrowserTextField(
                label = "Пароль",
                value = pass,
                onValueChange = { pass = it },
                visualTransformation = PasswordVisualTransformation(),
            )
            MBrowserTextField(label = "Заметка", value = note, onValueChange = { note = it })
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = domain.isNotBlank() && pass.isNotBlank(),
                    onClick = {
                        viewModel.library.savePassword(domain, user, pass, note, editTarget?.id)
                        editTarget = null
                        onDismissAddSheet()
                    },
                )
            }
        }
    }
}
