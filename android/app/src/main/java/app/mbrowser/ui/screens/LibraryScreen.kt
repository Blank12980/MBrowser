package app.mbrowser.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LibraryScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val context = LocalContext.current
    val tabs = LibrarySubTab.entries
    val selectedIdx = tabs.indexOf(state.activeLibraryTab).coerceAtLeast(0)

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html")
    ) { uri ->
        if (uri != null) {
            val html = viewModel.exportBookmarksHtml()
            context.contentResolver.openOutputStream(uri)?.use { it.write(html.toByteArray()) }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val html = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
            if (html.isNotBlank()) viewModel.importBookmarksHtml(html)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ActionTabRow(
            tabs = tabs.map { it.label },
            selectedIndex = selectedIdx,
            onSelect = { idx -> viewModel.selectLibraryTab(tabs[idx]) },
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (state.activeLibraryTab) {
                LibrarySubTab.BOOKMARKS -> BookmarksSection(
                    state = state,
                    viewModel = viewModel,
                    onExport = { exportLauncher.launch("mbrowser-bookmarks.html") },
                    onImport = { importLauncher.launch(arrayOf("text/html", "*/*")) },
                )
                LibrarySubTab.READING_LIST -> ReadingListSection(state = state, viewModel = viewModel)
                LibrarySubTab.HISTORY -> HistorySection(state = state, viewModel = viewModel)
                LibrarySubTab.DOWNLOADS -> DownloadsSection(state = state, viewModel = viewModel)
                LibrarySubTab.PASSWORDS -> PasswordsSection(state = state, viewModel = viewModel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarksSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    val c = MBrowserColors
    var search by remember { mutableStateOf("") }
    var selectedFolder by remember { mutableStateOf<String?>(null) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var showBookmarksMenu by remember { mutableStateOf(false) }
    var showAddEdit by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<BookmarkEntry?>(null) }
    var moveFolderInput by remember { mutableStateOf("") }

    val folders = remember(state.bookmarks) { state.bookmarks.map { it.folder }.distinct().sorted() }
    val filtered = remember(state.bookmarks, search, selectedFolder) {
        state.bookmarks.filter { bm ->
            val matchFolder = selectedFolder == null || bm.folder == selectedFolder
            val q = search.trim().lowercase()
            val matchQuery = q.isEmpty() ||
                bm.title.lowercase().contains(q) ||
                bm.url.lowercase().contains(q) ||
                bm.note.lowercase().contains(q) ||
                bm.tags.any { it.lowercase().contains(q) }
            matchFolder && matchQuery
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 840.dp
        Row(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxHeight().padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        placeholder = { Text("Поиск по закладкам") },
                        singleLine = true,
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { editTarget = null; showAddEdit = true },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Новая закладка")
                        }
                        OutlinedButton(
                            onClick = { showBookmarksMenu = true },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Управление") }
                    }
                }

                if (multiSelectMode) {
                    item {
                        StatusBox(
                            title = "Выбрано: ${selectedIds.size}",
                            detail = "Отметьте закладки ниже для переноса или удаления.",
                            tone = SemanticTone.NEUTRAL,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = moveFolderInput,
                                onValueChange = { moveFolderInput = it },
                                placeholder = { Text("Папка") },
                                singleLine = true,
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                enabled = selectedIds.isNotEmpty() && moveFolderInput.isNotBlank(),
                                onClick = {
                                    viewModel.moveBookmarksToFolder(selectedIds, moveFolderInput)
                                    selectedIds = emptySet()
                                    multiSelectMode = false
                                    moveFolderInput = ""
                                },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Перенести") }
                            TextButton(
                                enabled = selectedIds.isNotEmpty(),
                                onClick = {
                                    viewModel.deleteBookmarks(selectedIds)
                                    selectedIds = emptySet()
                                    multiSelectMode = false
                                },
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Удалить", color = c.error) }
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item {
                        EmptyStateView(
                            icon = Icons.Outlined.BookmarkBorder,
                            title = "Закладок пока нет",
                            detail = "Добавьте ссылку, чтобы быстро открыть её позже.",
                        )
                    }
                } else {
                    items(filtered, key = { it.id }) { bm ->
                        val domain = remember(bm.url) { runCatching { Uri.parse(bm.url).host.orEmpty() }.getOrDefault("").ifBlank { bm.url } }
                        val checked = bm.id in selectedIds
                        RuleListRow(
                            title = bm.title,
                            detail = "$domain · ${bm.folder}",
                            leadingIcon = Icons.Outlined.BookmarkBorder,
                            onClick = {
                                if (multiSelectMode) {
                                    selectedIds = if (checked) selectedIds - bm.id else selectedIds + bm.id
                                } else {
                                    viewModel.navigateToInput(bm.url)
                                }
                            },
                            trailing = {
                                if (multiSelectMode) {
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { v -> selectedIds = if (v) selectedIds + bm.id else selectedIds - bm.id },
                                    )
                                } else {
                                    IconButton(
                                        onClick = { editTarget = bm; showAddEdit = true },
                                        modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                    ) {
                                        Icon(Icons.Outlined.MoreVert, contentDescription = "Редактировать «${bm.title}»", tint = c.inkSecondary)
                                    }
                                }
                            }
                        )
                    }
                }
            }

            if (isWide) {
                VerticalDivider(thickness = 1.dp, color = c.divider)
                Column(modifier = Modifier.width(260.dp).fillMaxHeight().padding(16.dp)) {
                    SubheadTitle("Папки")
                    RuleListRow(
                        title = "Все папки",
                        detail = "${state.bookmarks.size}",
                        active = selectedFolder == null,
                        onClick = { selectedFolder = null },
                    )
                    folders.forEach { folder ->
                        val cnt = state.bookmarks.count { it.folder == folder }
                        RuleListRow(
                            title = folder,
                            detail = "$cnt",
                            leadingIcon = Icons.Outlined.FolderOpen,
                            active = selectedFolder == folder,
                            onClick = { selectedFolder = folder },
                        )
                    }
                }
            }
        }
    }

    if (showBookmarksMenu) {
        ModalBottomSheet(
            onDismissRequest = { showBookmarksMenu = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.surface,
            scrimColor = c.scrim,
            shape = MBrowserTokens.SheetTopShape,
            dragHandle = null,
        ) {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
                SheetHeaderBar(title = "Управление закладками", onClose = { showBookmarksMenu = false })
                Column(modifier = Modifier.padding(16.dp)) {
                    RuleListRow(
                        title = if (multiSelectMode) "Выйти из выбора" else "Выбрать несколько",
                        leadingIcon = Icons.Outlined.Checklist,
                        onClick = { multiSelectMode = !multiSelectMode; showBookmarksMenu = false },
                    )
                    RuleListRow(
                        title = "Импортировать HTML",
                        leadingIcon = Icons.Outlined.FileOpen,
                        onClick = { showBookmarksMenu = false; onImport() },
                    )
                    RuleListRow(
                        title = "Экспортировать HTML",
                        leadingIcon = Icons.Outlined.Download,
                        showBottomDivider = false,
                        onClick = { showBookmarksMenu = false; onExport() },
                    )
                }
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

        AlertDialog(
            onDismissRequest = { showAddEdit = false },
            title = { Text(if (editTarget == null) "Новая закладка" else "Редактор закладки") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Название") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Адрес") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = folder, onValueChange = { folder = it }, label = { Text("Папка") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = tags, onValueChange = { tags = it }, label = { Text("Теги через запятую") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Заметка") }, shape = MBrowserTokens.ControlShape)
                    MinimalToggleRow("Закрепить на стартовой", checked = pinNewTab) { pinNewTab = it }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addOrUpdateBookmark(title, url, folder, tags, note, pinNewTab, editTarget?.id)
                        showAddEdit = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showAddEdit = false }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun ReadingListSection(state: MBrowserUiState, viewModel: MBrowserViewModel) {
    val c = MBrowserColors
    val dateFmt = remember { SimpleDateFormat("dd.MM · HH:mm", Locale.US) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Button(
                onClick = { viewModel.saveActivePageToReadingList() },
                shape = MBrowserTokens.ControlShape,
                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
            ) {
                Icon(Icons.Outlined.Archive, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Сохранить текущую страницу")
            }
        }
        if (state.readingList.isEmpty()) {
            item {
                EmptyStateView(
                    icon = Icons.Outlined.Archive,
                    title = "Офлайн-копий пока нет",
                    detail = "Откройте страницу и сохраните её из меню.",
                )
            }
        } else {
            items(state.readingList, key = { it.id }) { item ->
                val exists = remember(item.offlineHtmlPath) { item.offlineHtmlPath.isNotBlank() && File(item.offlineHtmlPath).exists() }
                val domain = remember(item.url) { runCatching { Uri.parse(item.url).host.orEmpty() }.getOrDefault("").ifBlank { item.url } }
                RuleListRow(
                    title = item.title,
                    detail = "$domain · ${dateFmt.format(Date(item.savedAtMs))} · ${item.offlineSizeKb} КБ",
                    leadingIcon = Icons.Outlined.Archive,
                    onClick = { viewModel.openOfflineReadingItemInBrowser(item) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            StatusPill(
                                text = if (exists) "Готово" else "Файл недоступен",
                                tone = if (exists) SemanticTone.POSITIVE else SemanticTone.WARNING,
                            )
                            IconButton(
                                onClick = { viewModel.removeReadingItem(item.id) },
                                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                            ) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Удалить", tint = c.inkSecondary)
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun HistorySection(state: MBrowserUiState, viewModel: MBrowserViewModel) {
    val c = MBrowserColors
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    var filter by remember { mutableStateOf("") }
    var showClearDialog by remember { mutableStateOf(false) }
    var period by remember { mutableStateOf("Сегодня") }

    val filtered = remember(state.history, filter) {
        val q = filter.trim().lowercase()
        if (q.isEmpty()) state.history
        else state.history.filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text("Поиск по истории") },
                    singleLine = true,
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { showClearDialog = true },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) { Text("Очистить") }
            }
        }
        if (filtered.isEmpty()) {
            item {
                EmptyStateView(
                    icon = Icons.Outlined.History,
                    title = "История пуста",
                    detail = "Здесь появятся посещённые сайты обычных вкладок.",
                )
            }
        } else {
            items(filtered, key = { it.id }) { h ->
                RuleListRow(
                    title = h.title,
                    detail = "${h.host} · ${timeFmt.format(Date(h.visitedAtMs))}",
                    leadingIcon = Icons.Outlined.History,
                    onClick = { viewModel.navigateToInput(h.url) },
                    trailing = {
                        IconButton(
                            onClick = { viewModel.deleteHistoryItem(h.id) },
                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Удалить запись", tint = c.inkSecondary)
                        }
                    }
                )
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Очистка истории") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Период", style = MaterialTheme.typography.titleMedium)
                    listOf("Последний час", "Сегодня", "Всё время").forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = period == p, onClick = { period = p })
                            Text(p, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    StatusBox(
                        title = "Удаление необратимо",
                        detail = "Закладки и загруженные файлы сохранятся.",
                        tone = SemanticTone.WARNING,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.clearHistoryByPeriod(period); showClearDialog = false },
                    colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.canvas),
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Очистить историю") }
            },
            dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("Отмена") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadsSection(state: MBrowserUiState, viewModel: MBrowserViewModel) {
    val c = MBrowserColors
    var showAddDownload by remember { mutableStateOf(false) }
    var downloadUrl by remember { mutableStateOf("") }
    var selectedItem by remember { mutableStateOf<DownloadTaskEntry?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Button(
                onClick = { showAddDownload = true },
                shape = MBrowserTokens.ControlShape,
                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Добавить ссылку")
            }
        }
        if (state.downloads.isEmpty()) {
            item {
                EmptyStateView(
                    icon = Icons.Outlined.Download,
                    title = "Загрузок пока нет",
                    detail = "Сохранённые архивы и файлы появятся здесь.",
                )
            }
        } else {
            items(state.downloads, key = { it.id }) { item ->
                val pct = if (item.totalBytes > 0) (item.downloadedBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f) else if (item.completed) 1f else 0f
                val sizeLabel = if (item.totalBytes > 0) "${item.totalBytes / 1024} КБ" else ""
                Column(modifier = Modifier.fillMaxWidth()) {
                    RuleListRow(
                        title = item.filename,
                        detail = listOfNotNull(
                            item.failedMessage ?: if (item.completed) "Готово" else if (item.paused) "Приостановлено" else "${(pct * 100).toInt()}%",
                            sizeLabel.takeIf { it.isNotBlank() },
                        ).joinToString(" · "),
                        leadingIcon = if (item.failedMessage != null) Icons.Outlined.WarningAmber else if (item.kind == "archive") Icons.Outlined.Archive else Icons.Outlined.Download,
                        onClick = { selectedItem = item },
                        trailing = {
                            StatusPill(
                                text = when {
                                    item.failedMessage != null -> "Ошибка"
                                    item.completed -> "Готово"
                                    item.paused -> "Пауза"
                                    else -> "${(pct * 100).toInt()}%"
                                },
                                tone = when {
                                    item.failedMessage != null -> SemanticTone.ERROR
                                    item.completed -> SemanticTone.POSITIVE
                                    else -> SemanticTone.NEUTRAL
                                },
                            )
                        }
                    )
                    if (!item.completed && item.failedMessage == null) {
                        LinearProgressIndicator(
                            progress = { pct },
                            modifier = Modifier.fillMaxWidth().height(4.dp),
                            color = c.accent,
                            trackColor = c.divider,
                        )
                    }
                }
            }
        }
    }

    selectedItem?.let { item ->
        ModalBottomSheet(
            onDismissRequest = { selectedItem = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.surface,
            scrimColor = c.scrim,
            shape = MBrowserTokens.SheetTopShape,
            dragHandle = null,
        ) {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
                SheetHeaderBar(title = "Действия с файлом", onClose = { selectedItem = null })
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.filename, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                    item.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary) }
                    if (!item.completed && item.resumable) {
                        OutlinedButton(
                            onClick = { viewModel.toggleDownloadPause(item); selectedItem = null },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text(if (item.paused) "Продолжить" else "Приостановить") }
                    }
                    if (item.completed) {
                        Button(
                            onClick = { viewModel.openDownloadedArchiveInBrowser(item); selectedItem = null },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Открыть файл") }
                        OutlinedButton(
                            onClick = { viewModel.sendDownloadFileToAgent(item); selectedItem = null },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Вложить в чат") }
                    }
                }
            }
        }
    }

    if (showAddDownload) {
        AlertDialog(
            onDismissRequest = { showAddDownload = false },
            title = { Text("Новая загрузка") },
            text = {
                OutlinedTextField(
                    value = downloadUrl,
                    onValueChange = { downloadUrl = it },
                    label = { Text("Адрес файла") },
                    placeholder = { Text("https://example.com/file.pdf") },
                    singleLine = true,
                    shape = MBrowserTokens.ControlShape,
                )
            },
            confirmButton = {
                Button(
                    enabled = downloadUrl.isNotBlank(),
                    onClick = {
                        viewModel.startDownload(downloadUrl)
                        downloadUrl = ""
                        showAddDownload = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Начать загрузку") }
            },
            dismissButton = { TextButton(onClick = { showAddDownload = false }) { Text("Отмена") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PasswordsSection(state: MBrowserUiState, viewModel: MBrowserViewModel) {
    val c = MBrowserColors
    var showAdd by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }
    var detailTarget by remember { mutableStateOf<PasswordVaultEntry?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Записи текущего профиля · AES-256", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                Button(
                    onClick = { editTarget = null; showAdd = true },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) { Text("Добавить") }
            }
        }
        if (state.passwords.isEmpty()) {
            item {
                EmptyStateView(
                    icon = Icons.Outlined.Key,
                    title = "Паролей пока нет",
                    detail = "Добавьте запись вручную для подстановки на сайтах.",
                )
            }
        } else {
            items(state.passwords, key = { it.id }) { pwd ->
                RuleListRow(
                    title = pwd.domain,
                    detail = pwd.username,
                    leadingIcon = Icons.Outlined.Key,
                    onClick = { detailTarget = pwd },
                )
            }
        }
    }

    detailTarget?.let { pwd ->
        var revealPassword by remember(pwd.id) { mutableStateOf(false) }
        ModalBottomSheet(
            onDismissRequest = { detailTarget = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = c.surface,
            scrimColor = c.scrim,
            shape = MBrowserTokens.SheetTopShape,
            dragHandle = null,
        ) {
            Column(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
                SheetHeaderBar(title = "Действия с паролем", onClose = { detailTarget = null })
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(pwd.domain, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                    Text("Логин: ${pwd.username}", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = pwd.password,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Пароль") },
                        visualTransformation = if (revealPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(
                                onClick = { revealPassword = !revealPassword },
                                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                            ) {
                                Icon(
                                    imageVector = if (revealPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = if (revealPassword) "Скрыть пароль" else "Показать пароль",
                                )
                            }
                        },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.autofillPassword(pwd); detailTarget = null },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Подставить") }
                        OutlinedButton(
                            onClick = { viewModel.geckoEngine.copyToClipboard("Пароль", pwd.password) },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Копировать") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { editTarget = pwd; detailTarget = null; showAdd = true },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Редактировать") }
                        TextButton(
                            onClick = { viewModel.deletePassword(pwd.id); detailTarget = null },
                            modifier = Modifier.weight(1f).heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Удалить", color = c.error) }
                    }
                }
            }
        }
    }

    if (showAdd) {
        var domain by remember { mutableStateOf(editTarget?.domain ?: "") }
        var user by remember { mutableStateOf(editTarget?.username ?: "") }
        var pass by remember { mutableStateOf(editTarget?.password ?: "") }
        var note by remember { mutableStateOf(editTarget?.note ?: "") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("Запись пароля") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = domain, onValueChange = { domain = it }, label = { Text("Домен") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Логин") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Пароль") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Заметка") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                }
            },
            confirmButton = {
                Button(
                    enabled = domain.isNotBlank() && pass.isNotBlank(),
                    onClick = {
                        viewModel.savePassword(domain, user, pass, note, editTarget?.id)
                        showAdd = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Отмена") } }
        )
    }
}
