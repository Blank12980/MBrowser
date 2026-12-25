@file:OptIn(
    ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.mbrowser.R
import app.mbrowser.data.BookShelves
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookLibrarySort
import app.mbrowser.engine.book.DEFAULT_BOOK_SHELVES
import app.mbrowser.engine.book.filterAndSortLibraryBooks
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File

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

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .testTag(MBrowserTestTags.LIBRARY_BOOKS_SECTION),
    ) {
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
                item { SectionIntroHeader(stringResource(R.string.screen_library)) }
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
                    BooksControlsPanel(
                        search = search,
                        onSearchChange = { search = it },
                        isWide = isWide,
                        allBooks = allBooks,
                        shelves = shelves,
                        selectedShelf = selectedShelf,
                        onSelectShelf = { selectedShelf = it },
                        favoritesOnly = favoritesOnly,
                        onToggleFavorites = { favoritesOnly = !favoritesOnly },
                        sortOrder = sortOrder,
                        onOpenSortSheet = { showSortSheet = true },
                        shelfGridView = shelfGridView,
                        onToggleViewMode = {
                            shelfGridView = !shelfGridView
                            prefs.edit().putBoolean("lib_grid_view", shelfGridView).apply()
                        },
                        onPickFileToAdd = onPickFileToAdd,
                    )
                }

                if (filteredBooks.isEmpty()) {
                    item {
                        val hasFilters = search.isNotBlank() || selectedShelf != null || favoritesOnly || selectedFormat != null
                        EmptyStateView(
                            icon = MBrowserIcons.Book,
                            title = stringResource(
                                if (allBooks.isEmpty()) R.string.books_empty_title else R.string.books_not_found_title,
                            ),
                            detail = stringResource(
                                if (allBooks.isEmpty()) R.string.books_empty_sub else R.string.books_filter_empty_sub,
                            ),
                            actionLabel = stringResource(
                                if (hasFilters) R.string.bm_reset_filters else R.string.books_add_action,
                            ),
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
                BooksWideSidebar(
                    allBooks = allBooks,
                    shelves = shelves,
                    formats = formats,
                    selectedShelf = selectedShelf,
                    favoritesOnly = favoritesOnly,
                    selectedFormat = selectedFormat,
                    onSelectAll = { selectedShelf = null; favoritesOnly = false },
                    onToggleFavorites = { favoritesOnly = !favoritesOnly },
                    onSelectShelf = { shelf -> selectedShelf = if (selectedShelf == shelf) null else shelf },
                    onSelectFormat = { fmt -> selectedFormat = if (selectedFormat == fmt) null else fmt },
                )
            }
        }
    }

    if (showSortSheet) {
        BookSortBottomSheet(
            sortOrder = sortOrder,
            onSelectSort = { sortOrder = it; showSortSheet = false },
            onDismiss = { showSortSheet = false },
        )
    }

    manageTarget?.let { book ->
        val latest = state.libraryBooks.firstOrNull { it.id == book.id } ?: book
        BookManageBottomSheet(
            book = latest,
            shelves = shelves,
            viewModel = viewModel,
            onEditMetadata = { manageTarget = null; editTarget = latest },
            onShare = { manageTarget = null; shareBookFile(context, viewModel, latest) },
            onDeleteConfirm = { manageTarget = null; deleteConfirmTarget = latest },
            onDismiss = { manageTarget = null },
        )
    }

    editTarget?.let { target ->
        BookMetadataEditSheet(
            target = target,
            viewModel = viewModel,
            onDismiss = { editTarget = null },
        )
    }

    deleteConfirmTarget?.let { target ->
        AgentActionDialog(
            title = stringResource(R.string.books_delete_title),
            detail = stringResource(R.string.books_delete_detail, target.title),
            onDismiss = { deleteConfirmTarget = null },
            onConfirm = {
                viewModel.docs.deleteLibraryBook(target.id)
                deleteConfirmTarget = null
            },
            confirmLabel = stringResource(R.string.common_delete),
        )
    }
}

private fun shareBookFile(context: Context, viewModel: MBrowserViewModel, entry: LibraryBookEntry) {
    val file = File(entry.localPath)
    if (!file.isFile) {
        viewModel.diagnostics.notifyStatus(appStr(R.string.books_file_missing, "Book file not found"))
        return
    }
    runCatching {
        val shareDir = File(context.cacheDir, "shared")
        val target = safeChildFile(shareDir, file.name, "book")
        if (file.canonicalFile != target.canonicalFile) {
            file.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, entry.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        viewModel.diagnostics.notifyStatus(appStr(R.string.books_share_failed, "Could not share file"))
    }
}

@Composable
private fun BooksControlsPanel(
    search: String,
    onSearchChange: (String) -> Unit,
    isWide: Boolean,
    allBooks: List<LibraryBookEntry>,
    shelves: List<String>,
    selectedShelf: String?,
    onSelectShelf: (String?) -> Unit,
    favoritesOnly: Boolean,
    onToggleFavorites: () -> Unit,
    sortOrder: BookLibrarySort,
    onOpenSortSheet: () -> Unit,
    shelfGridView: Boolean,
    onToggleViewMode: () -> Unit,
    onPickFileToAdd: () -> Unit,
) {
    Spacer(Modifier.height(14.dp))
    MBrowserTextField(
        label = stringResource(R.string.books_search_label),
        value = search,
        onValueChange = onSearchChange,
        placeholder = stringResource(R.string.books_search_hint),
    )

    if (!isWide && allBooks.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LibraryFilterChip(
                label = stringResource(R.string.lib_all_count, allBooks.size),
                active = selectedShelf == null && !favoritesOnly,
                onClick = { onSelectShelf(null); if (favoritesOnly) onToggleFavorites() },
            )
            val favCount = allBooks.count { it.favorite }
            if (favCount > 0) {
                LibraryFilterChip(
                    label = stringResource(R.string.books_favorites_count, favCount),
                    active = favoritesOnly,
                    onClick = onToggleFavorites,
                )
            }
            shelves.forEach { shelf ->
                val cnt = allBooks.count { BookShelves.matches(it.shelf, shelf) }
                val active = selectedShelf != null && BookShelves.matches(selectedShelf, shelf)
                LibraryFilterChip(
                    label = "$shelf ($cnt)",
                    active = active,
                    onClick = { onSelectShelf(if (active) null else shelf) },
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
            label = stringResource(R.string.books_sort_label, sortOrder.label),
            active = false,
            onClick = onOpenSortSheet,
        )
        LibraryFilterChip(
            label = stringResource(if (shelfGridView) R.string.books_view_shelf else R.string.books_view_list),
            active = shelfGridView,
            onClick = onToggleViewMode,
        )
        Spacer(Modifier.weight(1f))
        MBrowserTextButton(label = stringResource(R.string.common_add), icon = MBrowserIcons.Plus, onClick = onPickFileToAdd)
    }
}

@Composable
private fun BooksWideSidebar(
    allBooks: List<LibraryBookEntry>,
    shelves: List<String>,
    formats: List<String>,
    selectedShelf: String?,
    favoritesOnly: Boolean,
    selectedFormat: String?,
    onSelectAll: () -> Unit,
    onToggleFavorites: () -> Unit,
    onSelectShelf: (String) -> Unit,
    onSelectFormat: (String?) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.width(260.dp).fillMaxHeight().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { SubheadTitle(stringResource(R.string.books_shelves_label)) }
        item {
            MBrowserRuleList {
                RuleListRow(
                    title = stringResource(R.string.books_all_books),
                    detail = "${allBooks.size}",
                    leadingIcon = MBrowserIcons.Book,
                    active = selectedShelf == null && !favoritesOnly,
                    onClick = onSelectAll,
                )
                val favCount = allBooks.count { it.favorite }
                RuleListRow(
                    title = stringResource(R.string.books_favorites),
                    detail = "$favCount",
                    leadingIcon = MBrowserIcons.Bookmark,
                    active = favoritesOnly,
                    onClick = onToggleFavorites,
                )
                shelves.forEachIndexed { idx, shelf ->
                    val cnt = allBooks.count { BookShelves.matches(it.shelf, shelf) }
                    RuleListRow(
                        title = shelf,
                        detail = "$cnt",
                        active = selectedShelf != null && BookShelves.matches(selectedShelf, shelf),
                        showBottomDivider = idx < shelves.lastIndex,
                        onClick = { onSelectShelf(shelf) },
                    )
                }
            }
        }
        if (formats.isNotEmpty()) {
            item { SubheadTitle(stringResource(R.string.books_formats_label)) }
            item {
                MBrowserRuleList {
                    RuleListRow(
                        title = stringResource(R.string.books_any_format),
                        active = selectedFormat == null,
                        onClick = { onSelectFormat(null) },
                    )
                    formats.forEachIndexed { idx, fmt ->
                        val cnt = allBooks.count { it.format == fmt }
                        RuleListRow(
                            title = fmt,
                            detail = "$cnt",
                            active = selectedFormat == fmt,
                            showBottomDivider = idx < formats.lastIndex,
                            onClick = { onSelectFormat(fmt) },
                        )
                    }
                }
            }
        }
    }
}
