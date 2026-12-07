@file:OptIn(
    ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.book.BookLibrarySort
import app.mbrowser.engine.book.DEFAULT_BOOK_SHELVES
import app.mbrowser.engine.book.filterAndSortLibraryBooks
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun LibraryBooksSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
    onPickFileToAdd: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mbrowser_book_prefs", Context.MODE_PRIVATE) }

    var search by remember { mutableStateOf("") }
    var selectedShelf by remember { mutableStateOf<String?>(null) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var selectedFormat by remember { mutableStateOf<String?>(null) }
    var sortOrder by remember { mutableStateOf(BookLibrarySort.RECENT) }
    var shelfGridView by remember { mutableStateOf(prefs.getBoolean("lib_grid_view", false)) }

    var showSortSheet by remember { mutableStateOf(false) }
    var manageTarget by remember { mutableStateOf<LibraryBookEntry?>(null) }
    var editTarget by remember { mutableStateOf<LibraryBookEntry?>(null) }
    var deleteConfirmTarget by remember { mutableStateOf<LibraryBookEntry?>(null) }

    val allBooks = state.libraryBooks
    val shelves = remember(allBooks) {
        (DEFAULT_BOOK_SHELVES + allBooks.map { it.shelf }.filter { it.isNotBlank() }).distinct()
    }
    val formats = remember(allBooks) {
        allBooks.map { it.format }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val filteredBooks = remember(allBooks, search, selectedShelf, favoritesOnly, selectedFormat, sortOrder) {
        filterAndSortLibraryBooks(
            books = allBooks,
            query = search,
            selectedShelf = selectedShelf,
            favoritesOnly = favoritesOnly,
            selectedFormat = selectedFormat,
            sort = sortOrder,
        )
    }

    val continueReadingBook = remember(allBooks, search, selectedShelf, favoritesOnly, selectedFormat) {
        val noActiveFilters = search.isBlank() && selectedShelf == null && !favoritesOnly
        if (!noActiveFilters || selectedFormat != null) null
        else allBooks
            .filter { it.lastOpenedAtMs > 0L || it.progressFraction in 0.005f..0.989f }
            .maxByOrNull { maxOf(it.lastOpenedAtMs, it.addedAtMs) }
    }

    fun shareBookFile(entry: LibraryBookEntry) {
        val file = File(entry.localPath)
        if (!file.isFile) {
            viewModel.diagnostics.notifyStatus("Файл книги не найден")
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, entry.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            viewModel.diagnostics.notifyStatus("Не удалось поделиться файлом")
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 770.dp
        val gridColumns = if (maxWidth >= 600.dp) 3 else 2

        Row(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = hPad),
                contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            ) {
                item { SectionIntroHeader("Библиотека") }
                item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }

                if (continueReadingBook != null) {
                    item(key = "continue-reading") {
                        Spacer(Modifier.height(14.dp))
                        ContinueReadingHeroCard(
                            entry = continueReadingBook,
                            onOpen = { viewModel.docs.openLibraryBook(continueReadingBook) },
                            onMore = { manageTarget = continueReadingBook },
                        )
                    }
                }

                item(key = "books-controls") {
                    Spacer(Modifier.height(14.dp))
                    MBrowserTextField(
                        label = "Поиск по книгам",
                        value = search,
                        onValueChange = { search = it },
                        placeholder = "Название, автор, формат или полка",
                    )

                    if (!isWide && allBooks.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LibraryFilterChip(
                                label = "Все (${allBooks.size})",
                                active = selectedShelf == null && !favoritesOnly,
                                onClick = { selectedShelf = null; favoritesOnly = false },
                            )
                            val favCount = allBooks.count { it.favorite }
                            if (favCount > 0) {
                                LibraryFilterChip(
                                    label = "Избранное ($favCount)",
                                    active = favoritesOnly,
                                    onClick = { favoritesOnly = !favoritesOnly },
                                )
                            }
                            shelves.forEach { shelf ->
                                val cnt = allBooks.count { it.shelf.equals(shelf, ignoreCase = true) }
                                val active = selectedShelf.equals(shelf, ignoreCase = true)
                                LibraryFilterChip(
                                    label = "$shelf ($cnt)",
                                    active = active,
                                    onClick = { selectedShelf = if (active) null else shelf },
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LibraryFilterChip(
                            label = "Сортировка: ${sortOrder.label}",
                            active = false,
                            onClick = { showSortSheet = true },
                        )
                        LibraryFilterChip(
                            label = if (shelfGridView) "Вид: Полка" else "Вид: Список",
                            active = shelfGridView,
                            onClick = {
                                shelfGridView = !shelfGridView
                                prefs.edit().putBoolean("lib_grid_view", shelfGridView).apply()
                            },
                        )
                        Spacer(Modifier.weight(1f))
                        MBrowserTextButton(
                            label = "Добавить",
                            icon = MBrowserIcons.Plus,
                            onClick = onPickFileToAdd,
                        )
                    }
                }

                if (filteredBooks.isEmpty()) {
                    item {
                        val hasFilters = search.isNotBlank() || selectedShelf != null || favoritesOnly || selectedFormat != null
                        EmptyStateView(
                            icon = MBrowserIcons.Book,
                            title = if (allBooks.isEmpty()) "В библиотеке пока нет книг" else "Книги не найдены",
                            detail = if (allBooks.isEmpty()) {
                                "Добавьте FB2, EPUB, PDF или другой файл с устройства, либо выберите «Добавить в библиотеку» в меню любого открытого документа."
                            } else {
                                "Попробуйте изменить запрос или сбросить фильтры полок."
                            },
                            actionLabel = if (hasFilters) "Сбросить фильтры" else "Добавить книгу",
                            onAction = if (hasFilters) {
                                {
                                    search = ""
                                    selectedShelf = null
                                    favoritesOnly = false
                                    selectedFormat = null
                                }
                            } else onPickFileToAdd,
                        )
                    }
                } else if (shelfGridView) {
                    val rows = filteredBooks.chunked(gridColumns)
                    item { Spacer(Modifier.height(6.dp)) }
                    items(rows, key = { row -> row.joinToString("-") { it.id } }) { rowBooks ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            rowBooks.forEach { book ->
                                BookShelfGridCard(
                                    entry = book,
                                    modifier = Modifier.weight(1f),
                                    onOpen = { viewModel.docs.openLibraryBook(book) },
                                    onMore = { manageTarget = book },
                                )
                            }
                            repeat(gridColumns - rowBooks.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    item {
                        Spacer(Modifier.height(6.dp))
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                    items(filteredBooks, key = { it.id }) { book ->
                        BookLibraryListRow(
                            entry = book,
                            onOpen = { viewModel.docs.openLibraryBook(book) },
                            onMore = { manageTarget = book },
                        )
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                    }
                }
            }

            if (isWide) {
                VerticalDivider(thickness = 1.dp, color = c.divider)
                LazyColumn(
                    modifier = Modifier.width(260.dp).fillMaxHeight().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item { SubheadTitle("Полки") }
                    item {
                        MBrowserRuleList {
                            RuleListRow(
                                title = "Все книги",
                                detail = "${allBooks.size}",
                                leadingIcon = MBrowserIcons.Book,
                                active = selectedShelf == null && !favoritesOnly,
                                onClick = { selectedShelf = null; favoritesOnly = false },
                            )
                            val favCount = allBooks.count { it.favorite }
                            RuleListRow(
                                title = "Избранное",
                                detail = "$favCount",
                                leadingIcon = MBrowserIcons.Bookmark,
                                active = favoritesOnly,
                                onClick = { favoritesOnly = !favoritesOnly },
                            )
                            shelves.forEachIndexed { idx, shelf ->
                                val cnt = allBooks.count { it.shelf.equals(shelf, ignoreCase = true) }
                                RuleListRow(
                                    title = shelf,
                                    detail = "$cnt",
                                    active = selectedShelf.equals(shelf, ignoreCase = true),
                                    showBottomDivider = idx < shelves.lastIndex,
                                    onClick = { selectedShelf = if (selectedShelf == shelf) null else shelf },
                                )
                            }
                        }
                    }
                    if (formats.isNotEmpty()) {
                        item { SubheadTitle("Форматы") }
                        item {
                            MBrowserRuleList {
                                RuleListRow(
                                    title = "Любой формат",
                                    active = selectedFormat == null,
                                    onClick = { selectedFormat = null },
                                )
                                formats.forEachIndexed { idx, fmt ->
                                    val cnt = allBooks.count { it.format == fmt }
                                    RuleListRow(
                                        title = fmt,
                                        detail = "$cnt",
                                        active = selectedFormat == fmt,
                                        showBottomDivider = idx < formats.lastIndex,
                                        onClick = { selectedFormat = if (selectedFormat == fmt) null else fmt },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSortSheet) {
        MBrowserBottomSheet(title = "Сортировка книг", onDismiss = { showSortSheet = false }) {
            MBrowserRuleList {
                BookLibrarySort.entries.forEachIndexed { idx, option ->
                    RuleListRow(
                        title = option.label,
                        active = sortOrder == option,
                        showChevron = false,
                        showBottomDivider = idx < BookLibrarySort.entries.lastIndex,
                        onClick = {
                            sortOrder = option
                            showSortSheet = false
                        },
                        trailing = if (sortOrder == option) {
                            {
                                Icon(
                                    imageVector = MBrowserIcons.Check,
                                    contentDescription = "Выбрано",
                                    tint = c.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        } else null,
                    )
                }
            }
        }
    }

    manageTarget?.let { book ->
        val latest = state.libraryBooks.firstOrNull { it.id == book.id } ?: book
        val pct = (latest.progressFraction * 100f).roundToInt().coerceIn(0, 100)
        val sizeStr = if (latest.fileSizeBytes > 0L) formatFileSizeRu(latest.fileSizeBytes) else "—"
        MBrowserBottomSheet(title = "Книга", onDismiss = { manageTarget = null }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BookCoverThumbnail(
                    entry = latest,
                    width = 56.dp,
                    height = 82.dp,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = latest.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                        color = c.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (latest.author.isNotBlank()) {
                        Text(latest.author, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                    }
                    Text(
                        text = "${latest.format} · $sizeStr · $pct%",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = c.accent,
                    )
                    if (latest.notesCount > 0 || latest.bookmarksCount > 0) {
                        Text(
                            text = "Заметок: ${latest.notesCount} · Закладок: ${latest.bookmarksCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = c.inkSecondary,
                        )
                    }
                }
            }

            Text("Полка", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                shelves.forEach { sh ->
                    LibraryFilterChip(
                        label = sh,
                        active = latest.shelf.equals(sh, ignoreCase = true),
                        onClick = {
                            viewModel.docs.updateLibraryBookMetadata(latest.id, latest.title, latest.author, sh)
                        },
                    )
                }
            }

            MBrowserRuleList {
                RuleListRow(
                    title = "Открыть книгу",
                    leadingIcon = MBrowserIcons.Book,
                    onClick = {
                        manageTarget = null
                        viewModel.docs.openLibraryBook(latest)
                    },
                )
                RuleListRow(
                    title = if (latest.favorite) "Убрать из избранного" else "В избранное",
                    leadingIcon = MBrowserIcons.Bookmark,
                    active = latest.favorite,
                    onClick = { viewModel.docs.toggleLibraryBookFavorite(latest.id) },
                )
                RuleListRow(
                    title = "Изменить метаданные и полку",
                    leadingIcon = MBrowserIcons.Pencil,
                    onClick = {
                        manageTarget = null
                        editTarget = latest
                    },
                )
                RuleListRow(
                    title = if (pct >= 99) "Сбросить прогресс" else "Отметить прочитанной",
                    leadingIcon = MBrowserIcons.Check,
                    onClick = {
                        if (pct >= 99) {
                            viewModel.docs.markLibraryBookProgress(latest.id, 0f, "Читаю")
                        } else {
                            viewModel.docs.markLibraryBookProgress(latest.id, 1f, "Прочитано")
                        }
                    },
                )
                RuleListRow(
                    title = "Поделиться файлом",
                    leadingIcon = MBrowserIcons.Share,
                    onClick = {
                        manageTarget = null
                        shareBookFile(latest)
                    },
                )
                RuleListRow(
                    title = "Удалить из библиотеки",
                    leadingIcon = MBrowserIcons.Trash,
                    showBottomDivider = false,
                    onClick = {
                        manageTarget = null
                        deleteConfirmTarget = latest
                    },
                )
            }
        }
    }

    editTarget?.let { target ->
        var draftTitle by remember(target) { mutableStateOf(target.title) }
        var draftAuthor by remember(target) { mutableStateOf(target.author) }
        var draftShelf by remember(target) { mutableStateOf(target.shelf) }

        MBrowserBottomSheet(title = "Сведения о книге", onDismiss = { editTarget = null }) {
            MBrowserTextField(
                label = "Название",
                value = draftTitle,
                onValueChange = { draftTitle = it },
            )
            MBrowserTextField(
                label = "Автор",
                value = draftAuthor,
                onValueChange = { draftAuthor = it },
                placeholder = "Не указан",
            )
            MBrowserTextField(
                label = "Полка",
                value = draftShelf,
                onValueChange = { draftShelf = it },
                placeholder = "Читаю",
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DEFAULT_BOOK_SHELVES.forEach { sh ->
                    LibraryFilterChip(
                        label = sh,
                        active = draftShelf.equals(sh, ignoreCase = true),
                        onClick = { draftShelf = sh },
                    )
                }
            }
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = draftTitle.isNotBlank(),
                    onClick = {
                        viewModel.docs.updateLibraryBookMetadata(target.id, draftTitle, draftAuthor, draftShelf)
                        editTarget = null
                    },
                )
                MBrowserTextButton(label = "Отмена", onClick = { editTarget = null })
            }
        }
    }

    deleteConfirmTarget?.let { target ->
        AgentActionDialog(
            title = "Удалить книгу из библиотеки?",
            detail = "Копия «${target.title}» будет удалена из библиотеки. Заметки и прогресс чтения сохранятся при повторном открытии.",
            onDismiss = { deleteConfirmTarget = null },
            onConfirm = {
                viewModel.docs.deleteLibraryBook(target.id)
                deleteConfirmTarget = null
            },
            confirmLabel = "Удалить",
        )
    }
}

@Composable
private fun ContinueReadingHeroCard(
    entry: LibraryBookEntry,
    onOpen: () -> Unit,
    onMore: () -> Unit,
) {
    val c = MBrowserColors
    val pct = (entry.progressFraction * 100f).roundToInt().coerceIn(0, 100)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = c.surface,
        border = BorderStroke(1.dp, c.divider),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onOpen, onLongClick = onMore),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCoverThumbnail(entry = entry, width = 64.dp, height = 94.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Продолжить чтение",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.accent,
                )
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.author.isNotBlank()) {
                    Text(
                        text = entry.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.dp))
                LinearProgressIndicator(
                    progress = { entry.progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = c.accent,
                    trackColor = c.surfaceQuiet,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val info = buildString {
                        append(entry.format)
                        if (entry.currentLocationLabel.isNotBlank()) {
                            append(" · ")
                            append(entry.currentLocationLabel)
                        }
                        if (entry.notesCount > 0) {
                            append(" · Заметок: ${entry.notesCount}")
                        }
                    }
                    Text(
                        text = info,
                        style = MaterialTheme.typography.labelSmall,
                        color = c.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 6.dp),
                    )
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = c.accent,
                    )
                }
            }
            MBrowserPrimaryButton(
                label = "Читать",
                onClick = onOpen,
            )
        }
    }
}

@Composable
private fun BookLibraryListRow(
    entry: LibraryBookEntry,
    onOpen: () -> Unit,
    onMore: () -> Unit,
) {
    val c = MBrowserColors
    val pct = (entry.progressFraction * 100f).roundToInt().coerceIn(0, 100)
    val sizeStr = if (entry.fileSizeBytes > 0L) formatFileSizeRu(entry.fileSizeBytes) else ""

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onOpen, onLongClick = onMore)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BookCoverThumbnail(entry = entry, width = 48.dp, height = 68.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (entry.favorite) {
                    Icon(
                        imageVector = MBrowserIcons.Bookmark,
                        contentDescription = "Избранное",
                        tint = c.accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            val metaLine = buildString {
                if (entry.author.isNotBlank()) append(entry.author).append(" · ")
                append(entry.format)
                if (sizeStr.isNotBlank()) append(" · ").append(sizeStr)
                append(" · ").append(entry.shelf)
            }
            Text(
                text = metaLine,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LinearProgressIndicator(
                    progress = { entry.progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.weight(1f).height(2.dp).clip(RoundedCornerShape(1.dp)),
                    color = c.accent,
                    trackColor = c.surfaceQuiet,
                )
                val statusLabel = when {
                    pct >= 99 -> "Прочитано"
                    pct > 0 -> "$pct%"
                    else -> "Не начато"
                }
                Text(
                    text = buildString {
                        append(statusLabel)
                        if (entry.notesCount > 0) append(" · ${entry.notesCount} зам.")
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (pct > 0) c.accent else c.inkSecondary,
                )
            }
        }
        MBrowserIconButton(
            icon = MBrowserIcons.More,
            contentDescription = "Действия с книгой «${entry.title}»",
            onClick = onMore,
        )
    }
}

@Composable
private fun BookShelfGridCard(
    entry: LibraryBookEntry,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit,
    onMore: () -> Unit,
) {
    val c = MBrowserColors
    val pct = (entry.progressFraction * 100f).roundToInt().coerceIn(0, 100)
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onOpen, onLongClick = onMore)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .border(1.dp, c.divider, RoundedCornerShape(10.dp)),
        ) {
            BookCoverThumbnail(
                entry = entry,
                modifier = Modifier.fillMaxSize(),
            )
            if (pct > 0) {
                LinearProgressIndicator(
                    progress = { entry.progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(3.dp),
                    color = c.accent,
                    trackColor = c.surface.copy(alpha = 0.7f),
                )
            }
        }
        Text(
            text = entry.title,
            style = MaterialTheme.typography.labelLarge,
            color = c.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = entry.author.ifBlank { entry.format },
            style = MaterialTheme.typography.labelSmall,
            color = c.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BookCoverThumbnail(
    entry: LibraryBookEntry,
    modifier: Modifier = Modifier,
    width: Dp? = null,
    height: Dp? = null,
) {
    val c = MBrowserColors
    val bmp = remember(entry.coverPath) {
        entry.coverPath?.takeIf { it.isNotBlank() }?.let { p ->
            runCatching {
                if (File(p).isFile) BitmapFactory.decodeFile(p) else null
            }.getOrNull()
        }
    }
    val sizedModifier = if (width != null && height != null) {
        modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, c.divider, RoundedCornerShape(8.dp))
    } else modifier

    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = entry.title,
            modifier = sizedModifier,
            contentScale = ContentScale.Crop,
        )
    } else {
        // Editorial typographic cover fallback (no stock clipart)
        val paletteIdx = abs(entry.title.hashCode()) % 4
        val toneBg = when (paletteIdx) {
            0 -> c.accentQuiet
            1 -> c.surfaceQuiet
            2 -> c.privateQuiet
            else -> c.surface
        }
        val monogram = entry.title.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.take(1).uppercase(Locale.ROOT) }
            .ifBlank { entry.format.take(2) }

        Box(
            modifier = sizedModifier
                .background(toneBg)
                .padding(6.dp),
        ) {
            Text(
                text = monogram,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                ),
                color = c.ink,
                modifier = Modifier.align(Alignment.Center),
            )
            Text(
                text = entry.format,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                ),
                color = c.inkSecondary,
                maxLines = 1,
                modifier = Modifier.align(Alignment.BottomStart),
            )
        }
    }
}

@Composable
private fun LibraryFilterChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    Surface(
        shape = MBrowserTokens.ControlShape,
        color = if (active) c.accentQuiet else c.surfaceQuiet,
        border = BorderStroke(1.dp, if (active) c.accent else c.divider),
        modifier = Modifier
            .clip(MBrowserTokens.ControlShape)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) c.accent else c.inkSecondary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}
