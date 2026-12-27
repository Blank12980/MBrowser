@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.BookmarkEntry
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
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun BookmarksSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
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
                item { SectionIntroHeader(stringResource(R.string.screen_library)) }
                item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }
                item {
                    BookmarksFilterControls(
                        state = state,
                        search = search,
                        onSearchChange = { search = it },
                        isWide = isWide,
                        folders = folders,
                        selectedFolder = selectedFolder,
                        onSelectFolder = { selectedFolder = it },
                        allTags = allTags,
                        selectedTag = selectedTag,
                        onSelectTag = { selectedTag = it },
                        onNewBookmark = {
                            editTarget = null
                            showAddEdit = true
                        },
                    )
                }

                if (filtered.isEmpty()) {
                    item {
                        val hasFilters = search.isNotEmpty() || selectedFolder != null || selectedTag != null
                        EmptyStateView(
                            icon = MBrowserIcons.Bookmark,
                            title = stringResource(if (state.bookmarks.isEmpty()) R.string.bm_empty_title else R.string.bm_no_matches),
                            detail = stringResource(
                                if (state.bookmarks.isEmpty()) R.string.bm_empty_sub else R.string.bm_filter_empty_sub,
                            ),
                            actionLabel = if (hasFilters) stringResource(R.string.bm_reset_filters) else null,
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
                                    contentDescription = stringResource(R.string.bm_edit_named_desc, bm.title),
                                    onClick = {
                                        editTarget = bm
                                        showAddEdit = true
                                    },
                                )
                            },
                        )
                    }
                }
            }

            if (isWide) {
                VerticalDivider(thickness = 1.dp, color = c.divider)
                Column(modifier = Modifier.width(260.dp).fillMaxHeight().padding(16.dp)) {
                    SubheadTitle(stringResource(R.string.bm_folders_label))
                    MBrowserRuleList {
                        RuleListRow(
                            title = stringResource(R.string.bm_all_folders),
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
        MBrowserBottomSheet(title = stringResource(R.string.bm_manage), onDismiss = onDismissBookmarksMenu) {
            MBrowserRuleList {
                RuleListRow(
                    title = stringResource(R.string.bm_select_multiple),
                    leadingIcon = MBrowserIcons.Check,
                    onClick = { onDismissBookmarksMenu(); showMultiSelectSheet = true },
                )
                RuleListRow(
                    title = stringResource(R.string.bm_import_html),
                    leadingIcon = MBrowserIcons.File,
                    onClick = { onDismissBookmarksMenu(); onImport() },
                )
                RuleListRow(
                    title = stringResource(R.string.bm_export_html),
                    leadingIcon = MBrowserIcons.Download,
                    showBottomDivider = false,
                    onClick = { onDismissBookmarksMenu(); onExport() },
                )
            }
        }
    }

    if (showMultiSelectSheet) {
        BookmarksMultiSelectSheet(
            bookmarks = state.bookmarks,
            folders = folders,
            viewModel = viewModel,
            onDismiss = { showMultiSelectSheet = false },
        )
    }

    if (showAddEdit) {
        BookmarkEditSheet(
            state = state,
            editTarget = editTarget,
            viewModel = viewModel,
            onDismiss = { showAddEdit = false },
        )
    }
}

@Composable
private fun BookmarksFilterControls(
    state: MBrowserUiState,
    search: String,
    onSearchChange: (String) -> Unit,
    isWide: Boolean,
    folders: List<String>,
    selectedFolder: String?,
    onSelectFolder: (String?) -> Unit,
    allTags: List<String>,
    selectedTag: String?,
    onSelectTag: (String?) -> Unit,
    onNewBookmark: () -> Unit,
) {
    val c = MBrowserColors
    Spacer(Modifier.height(12.dp))
    MBrowserTextField(
        label = stringResource(R.string.bm_search_label),
        value = search,
        onValueChange = onSearchChange,
        placeholder = stringResource(R.string.bm_search_hint),
        textFieldModifier = Modifier.testTag(MBrowserTestTags.LIBRARY_SEARCH_FIELD),
    )
    if (!isWide && folders.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = MBrowserTokens.ControlShape,
                color = if (selectedFolder == null) c.accentQuiet else c.surfaceQuiet,
                border = BorderStroke(1.dp, if (selectedFolder == null) c.accent else c.divider),
                modifier = Modifier
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .clip(MBrowserTokens.ControlShape)
                    .clickable { onSelectFolder(null) },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.lib_all_count, state.bookmarks.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selectedFolder == null) c.accent else c.inkSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            folders.forEach { folder ->
                val active = selectedFolder == folder
                Surface(
                    shape = MBrowserTokens.ControlShape,
                    color = if (active) c.accentQuiet else c.surfaceQuiet,
                    border = BorderStroke(1.dp, if (active) c.accent else c.divider),
                    modifier = Modifier
                        .heightIn(min = MBrowserTokens.TouchTarget)
                        .clip(MBrowserTokens.ControlShape)
                        .clickable { onSelectFolder(if (active) null else folder) },
                ) {
                    Box(contentAlignment = Alignment.Center) {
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
    }
    if (allTags.isNotEmpty()) {
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            allTags.forEach { tag ->
                val active = selectedTag.equals(tag, ignoreCase = true)
                Surface(
                    shape = MBrowserTokens.ControlShape,
                    color = if (active) c.accentQuiet else c.surface,
                    border = BorderStroke(1.dp, if (active) c.accent else c.divider),
                    modifier = Modifier
                        .heightIn(min = MBrowserTokens.TouchTarget)
                        .clip(MBrowserTokens.ControlShape)
                        .clickable { onSelectTag(if (active) null else tag) },
                ) {
                    Box(contentAlignment = Alignment.Center) {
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
    }
    MBrowserActionsRow {
        MBrowserPrimaryButton(
            label = stringResource(R.string.bm_new_action),
            icon = MBrowserIcons.Plus,
            onClick = onNewBookmark,
        )
    }
}

@Composable
private fun BookmarksMultiSelectSheet(
    bookmarks: List<BookmarkEntry>,
    folders: List<String>,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    val defaultFolderGeneral = stringResource(R.string.bm_folder_general)
    val folderChoices = (
        folders + listOf(
            defaultFolderGeneral,
            stringResource(R.string.bm_folder_routes),
            stringResource(R.string.bm_folder_dev),
            stringResource(R.string.bm_folder_refs),
        )
    ).distinct()
    var targetFolder by remember(defaultFolderGeneral) { mutableStateOf(folderChoices.firstOrNull() ?: defaultFolderGeneral) }
    var customNewFolder by remember { mutableStateOf("") }

    MBrowserBottomSheet(title = stringResource(R.string.bm_select_title), onDismiss = onDismiss) {
        bookmarks.forEach { bm ->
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
                },
            )
        }
        MBrowserSelectField(
            label = stringResource(R.string.bm_target_folder),
            options = folderChoices,
            selected = targetFolder,
            onSelect = { targetFolder = it; customNewFolder = "" },
        )
        MBrowserTextField(
            label = stringResource(R.string.bm_or_new_folder),
            value = customNewFolder,
            onValueChange = { customNewFolder = it },
            placeholder = stringResource(R.string.bm_new_folder_hint),
        )
        MBrowserActionsRow {
            val destFolder = customNewFolder.trim().ifBlank { targetFolder }
            MBrowserSecondaryButton(
                label = stringResource(R.string.bm_move_btn),
                enabled = selectedIds.isNotEmpty() && destFolder.isNotBlank(),
                onClick = {
                    viewModel.library.moveBookmarksToFolder(selectedIds, destFolder)
                    onDismiss()
                },
            )
            MBrowserDangerButton(
                label = stringResource(R.string.bm_delete_selected),
                enabled = selectedIds.isNotEmpty(),
                onClick = {
                    viewModel.library.deleteBookmarks(selectedIds)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
private fun BookmarkEditSheet(
    state: MBrowserUiState,
    editTarget: BookmarkEntry?,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    val defaultFolder = stringResource(R.string.bm_folder_general)
    var title by remember { mutableStateOf(editTarget?.title ?: state.activeTab.title) }
    var url by remember { mutableStateOf(editTarget?.url ?: state.activeTab.url) }
    var folder by remember(editTarget?.id, defaultFolder) { mutableStateOf(editTarget?.folder ?: defaultFolder) }
    var tags by remember { mutableStateOf(editTarget?.tags?.joinToString(", ") ?: "") }
    var note by remember { mutableStateOf(editTarget?.note ?: "") }
    var pinNewTab by remember { mutableStateOf(editTarget?.pinnedOnNewTab ?: false) }

    MBrowserBottomSheet(title = stringResource(R.string.bm_editor_title), onDismiss = onDismiss) {
        MBrowserTextField(label = stringResource(R.string.search_name_label), value = title, onValueChange = { title = it })
        MBrowserTextField(label = stringResource(R.string.bm_url_label), value = url, onValueChange = { url = it })
        MBrowserTextField(label = stringResource(R.string.bm_folder_label), value = folder, onValueChange = { folder = it })
        MBrowserTextField(label = stringResource(R.string.bm_tags_label), value = tags, onValueChange = { tags = it })
        MBrowserTextField(
            label = stringResource(R.string.bm_note_label),
            value = note,
            onValueChange = { note = it },
            singleLine = false,
            minLines = 2,
            maxLines = 4,
        )
        MBrowserToggleRow(
            title = stringResource(R.string.bm_pin_on_home),
            checked = pinNewTab,
            onCheckedChange = { pinNewTab = it },
            showBottomDivider = false,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.common_save),
                enabled = title.isNotBlank() && url.isNotBlank(),
                onClick = {
                    viewModel.library.addOrUpdateBookmark(title, url, folder, tags, note, pinNewTab, editTarget?.id)
                    onDismiss()
                },
            )
            editTarget?.let { bm ->
                MBrowserDangerButton(
                    label = stringResource(R.string.common_delete),
                    onClick = {
                        viewModel.library.deleteBookmarks(setOf(bm.id))
                        onDismiss()
                    },
                )
            }
        }
    }
}
