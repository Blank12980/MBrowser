@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.engine.appStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.viewmodel.LibrarySubTab
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun LibraryScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val tabs = LibrarySubTab.entries
    val selectedIdx = tabs.indexOf(state.activeLibraryTab).coerceAtLeast(0)

    val scope = rememberCoroutineScope()
    val biometric by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val passwordsLocked = state.customization.biometricLockPasswords && !biometric.passwordsUnlocked
    val tabState = rememberSaveableStateHolder()
    var selectedHistoryIds by remember(state.activeLibraryTab) { mutableStateOf(emptySet<String>()) }
    val historySelection = state.activeLibraryTab == LibrarySubTab.HISTORY && selectedHistoryIds.isNotEmpty()
    BackHandler(enabled = historySelection) { selectedHistoryIds = emptySet() }

    var showBookmarksMenu by remember { mutableStateOf(false) }
    var showClearHistorySheet by remember { mutableStateOf(false) }
    var showAddPasswordSheet by remember { mutableStateOf(false) }
    var showAddOpdsSheet by remember { mutableStateOf(false) }

    val maxImportBytes = 16 * 1024 * 1024
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val html = viewModel.library.exportBookmarksHtml()
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                            it.write(html.toByteArray(Charsets.UTF_8))
                        }
                    }.isSuccess
                }
                if (!ok) {
                    viewModel.diagnostics.notifyStatus(appStr(R.string.doc_write_copy_failed, "Failed to write copy"))
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = checkNotNull(context.contentResolver.openInputStream(uri))
                        stream.use { input ->
                            val buf = java.io.ByteArrayOutputStream()
                            val chunk = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val read = input.read(chunk)
                                if (read < 0) break
                                total += read
                                check(total <= maxImportBytes) { "Bookmarks file exceeds 16 MB limit" }
                                buf.write(chunk, 0, read)
                            }
                            buf.toString(Charsets.UTF_8.name())
                        }
                    }
                }
                res.onSuccess { html -> viewModel.library.importBookmarksHtml(html) }
                    .onFailure {
                        viewModel.diagnostics.notifyStatus(it.message ?: appStr(R.string.dict_read_file_failed, "Could not read file"))
                    }
            }
        }
    }

    val addBookLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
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
                    contentDescription = stringResource(R.string.lib_refresh_action),
                    onClick = viewModel.chrome::refreshLibraryTab,
                )
            }
            when (state.activeLibraryTab) {
                LibrarySubTab.BOOKMARKS -> MBrowserIconButton(
                    icon = MBrowserIcons.More,
                    contentDescription = stringResource(R.string.bm_manage),
                    onClick = { showBookmarksMenu = true },
                )
                LibrarySubTab.BOOKS -> MBrowserIconButton(
                    icon = MBrowserIcons.Plus,
                    contentDescription = stringResource(R.string.books_add_action),
                    onClick = { addBookLauncher.launch(arrayOf("*/*")) },
                )
                LibrarySubTab.OPDS -> MBrowserIconButton(
                    icon = MBrowserIcons.Plus,
                    contentDescription = stringResource(R.string.opds_add_catalog),
                    onClick = { showAddOpdsSheet = true },
                )
                LibrarySubTab.HISTORY -> if (!historySelection) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.More,
                        contentDescription = stringResource(R.string.history_clear_title),
                        onClick = { showClearHistorySheet = true },
                    )
                }
                LibrarySubTab.PASSWORDS -> if (!passwordsLocked) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Plus,
                        contentDescription = stringResource(R.string.lib_add_password_action),
                        onClick = { showAddPasswordSheet = true },
                    )
                }
                else -> Unit
            }
        },
    ) { hPad ->
        PullToRefreshBox(
            isRefreshing = state.refreshingLibraryTab == state.activeLibraryTab,
            onRefresh = viewModel.chrome::refreshLibraryTab,
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.LIBRARY_SCREEN),
        ) {
            tabState.SaveableStateProvider(state.activeLibraryTab.name) {
                val tabLabels = tabs.map { it.label }
                val onSelectTab: (Int) -> Unit = { idx -> viewModel.chrome.selectLibraryTab(tabs[idx]) }
                when (state.activeLibraryTab) {
                    LibrarySubTab.BOOKMARKS -> BookmarksSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabLabels,
                        selectedTabIdx = selectedIdx,
                        onSelectTab = onSelectTab,
                        showBookmarksMenu = showBookmarksMenu,
                        onDismissBookmarksMenu = { showBookmarksMenu = false },
                        onExport = { exportLauncher.launch("mbrowser-bookmarks.html") },
                        onImport = { importLauncher.launch(arrayOf("text/html", "*/*")) },
                    )
                    LibrarySubTab.BOOKS -> LibraryBooksSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabLabels,
                        selectedTabIdx = selectedIdx,
                        onSelectTab = onSelectTab,
                        onPickFileToAdd = { addBookLauncher.launch(arrayOf("*/*")) },
                    )
                    LibrarySubTab.OPDS -> LibraryOpdsSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabLabels,
                        selectedTabIdx = selectedIdx,
                        onSelectTab = onSelectTab,
                        showAddSheet = showAddOpdsSheet,
                        onShowAddSheet = { showAddOpdsSheet = true },
                        onDismissAddSheet = { showAddOpdsSheet = false },
                    )
                    LibrarySubTab.READING_LIST -> ReadingListSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabLabels,
                        selectedTabIdx = selectedIdx,
                        onSelectTab = onSelectTab,
                    )
                    LibrarySubTab.HISTORY -> HistorySection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabLabels,
                        selectedTabIdx = selectedIdx,
                        onSelectTab = onSelectTab,
                        selectedIds = selectedHistoryIds,
                        onSelectionChanged = { selectedHistoryIds = it },
                        showClearSheet = showClearHistorySheet,
                        onDismissClearSheet = { showClearHistorySheet = false },
                    )
                    LibrarySubTab.DOWNLOADS -> DownloadsSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabLabels,
                        selectedTabIdx = selectedIdx,
                        onSelectTab = onSelectTab,
                    )
                    LibrarySubTab.PASSWORDS -> PasswordsSection(
                        state = state,
                        viewModel = viewModel,
                        hPad = hPad,
                        tabs = tabLabels,
                        selectedTabIdx = selectedIdx,
                        onSelectTab = onSelectTab,
                        showAddSheet = showAddPasswordSheet,
                        onDismissAddSheet = { showAddPasswordSheet = false },
                    )
                }
            }
        }
    }
}
