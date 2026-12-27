@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.ui.theme.LocalKeyboardOverlaysContent
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.navBarBottomUnlessIme
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun AddressEditorScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val overlayKeyboard = LocalKeyboardOverlaysContent.current
    var hasClipboard by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        hasClipboard = viewModel.geckoEngine.actions.hasClipboardText()
        focusRequester.requestFocus()
        keyboard?.show()
    }

    var selectedEngineId by remember(
        state.showNewTabHome,
        state.customization.activeSearchEngineId,
        state.customization.homeSearchEngineId,
    ) {
        mutableStateOf(
            if (state.showNewTabHome) state.homeSearchEngine.id else state.activeSearchEngine.id
        )
    }
    val effectiveEngine = state.customization.searchEngines.firstOrNull { it.id == selectedEngineId }
        ?: if (state.showNewTabHome) state.homeSearchEngine else state.activeSearchEngine

    val query = state.addressInput.trim()
    val queryLower = query.lowercase()

    val biometric by viewModel.integrations.biometricState.collectAsStateWithLifecycle()
    val incognitoLocked = state.customization.biometricLockIncognito && !biometric.incognitoUnlocked
    val matchingTabs = remember(state.tabs, state.activeTabId, queryLower, incognitoLocked) {
        if (queryLower.isEmpty()) emptyList()
        else state.tabs.asSequence()
            .filter {
                it.id != state.activeTabId &&
                    (!incognitoLocked || !it.incognito) &&
                    (it.title.contains(queryLower, ignoreCase = true) || it.url.contains(queryLower, ignoreCase = true))
            }
            .take(3)
            .toList()
    }
    val matchingBookmarks = remember(state.bookmarks, queryLower) {
        if (queryLower.isEmpty()) state.bookmarks.take(4)
        else state.bookmarks.asSequence().filter {
            it.title.contains(queryLower, ignoreCase = true) ||
                it.url.contains(queryLower, ignoreCase = true) ||
                it.note.contains(queryLower, ignoreCase = true) ||
                it.folder.contains(queryLower, ignoreCase = true) ||
                it.tags.any { tag -> tag.contains(queryLower, ignoreCase = true) }
        }.take(5).toList()
    }
    val pasteFromClipboard: (Boolean) -> Unit = { autoNavigate ->
        val clip = viewModel.geckoEngine.actions.readClipboardText().trim()
        if (clip.isNotEmpty()) {
            val isUrl = clip.startsWith("http://", true) || clip.startsWith("https://", true)
            if (autoNavigate && isUrl) {
                viewModel.integrations.clearSearchSuggestions()
                viewModel.tabs.navigateToInput(clip, effectiveEngine)
            } else {
                viewModel.tabs.setAddressInput(clip)
                viewModel.integrations.onAddressQueryChanged(clip, effectiveEngine)
            }
        }
    }
    val downloads by viewModel.downloadsFlow.collectAsStateWithLifecycle()
    val suggestions by viewModel.integrations.searchSuggestions.collectAsStateWithLifecycle()
    val onAddressChanged: (String) -> Unit = { next ->
        viewModel.tabs.setAddressInput(next)
        viewModel.integrations.onAddressQueryChanged(next, effectiveEngine)
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.integrations.clearSearchSuggestions() }
    }
    val submitQuery: () -> Unit = {
        viewModel.integrations.clearSearchSuggestions()
        viewModel.tabs.navigateToInput(searchEngineOverride = effectiveEngine)
    }
    val closeEditor: () -> Unit = {
        viewModel.integrations.clearSearchSuggestions()
        onBack()
    }
    val matchingDownloads = remember(downloads, queryLower) {
        val visible = downloads.filterNot { it.notificationPrivate }
        if (queryLower.isEmpty()) visible.take(2)
        else visible.asSequence().filter {
            it.filename.contains(queryLower, ignoreCase = true) ||
                it.sourceUrl.contains(queryLower, ignoreCase = true)
        }.take(4).toList()
    }
    val matchingReading = remember(state.readingList, queryLower) {
        if (queryLower.isEmpty()) state.readingList.take(2)
        else state.readingList.asSequence().filter {
            it.title.contains(queryLower, ignoreCase = true) ||
                it.url.contains(queryLower, ignoreCase = true)
        }.take(3).toList()
    }
    val matchingHistory = remember(state.history, queryLower) {
        if (queryLower.isEmpty()) state.history.take(4)
        else state.history.asSequence().filter {
            it.title.contains(queryLower, ignoreCase = true) || it.url.contains(queryLower, ignoreCase = true)
        }.take(5).toList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            }
    ) {
        MBrowserCompactTopBar(
            title = stringResource(R.string.addr_search_or_url),
            onBack = closeEditor,
            trailing = {
                MBrowserIconButton(
                    icon = MBrowserIcons.Settings,
                    contentDescription = stringResource(R.string.screen_search_settings),
                    onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.SEARCH_SETTINGS) },
                    iconSize = 20.dp,
                )
            }
        )

        // Quick search engine strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.customization.searchEngines.forEach { engine ->
                val selected = engine.id == effectiveEngine.id
                Surface(
                    shape = MBrowserTokens.ControlShape,
                    color = if (selected) c.accentQuiet else c.surfaceQuiet,
                    border = BorderStroke(1.dp, if (selected) c.accent else c.divider),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(MBrowserTokens.ControlShape)
                        .clickable {
                            if (selectedEngineId != engine.id) {
                                selectedEngineId = engine.id
                                viewModel.integrations.clearSearchSuggestions()
                                viewModel.integrations.onAddressQueryChanged(state.addressInput, engine)
                            }
                        },
                ) {
                    Text(
                        text = engine.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) c.accent else c.inkSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        maxLines = 1,
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)

        if (overlayKeyboard) {
            AddressEditorDock(
                addressInput = state.addressInput,
                incognito = state.activeTab.incognito,
                effectiveEngine = effectiveEngine,
                hasClipboard = hasClipboard,
                focusRequester = focusRequester,
                overlayKeyboard = true,
                onValueChange = onAddressChanged,
                onPasteClipboard = { pasteFromClipboard(false) },
                onNavigate = submitQuery,
                onBack = closeEditor,
            )
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 10.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (query.isNotEmpty()) {
                    val looksLikeUrl = !query.contains(' ') && query.contains('.')
                    item {
                        MBrowserRuleList {
                            RuleListRow(
                                title = if (looksLikeUrl) {
                                    stringResource(R.string.addr_open_url_action)
                                } else {
                                    stringResource(R.string.addr_search_in_engine, effectiveEngine.name)
                                },
                                detail = query,
                                leadingIcon = if (looksLikeUrl) MBrowserIcons.Globe else MBrowserIcons.Search,
                                active = true,
                                showBottomDivider = false,
                                onClick = {
                                    viewModel.integrations.clearSearchSuggestions()
                                    viewModel.tabs.navigateToInput(query, effectiveEngine)
                                },
                            )
                        }
                    }
                }

                if (!state.activeTab.incognito && suggestions.isNotEmpty()) {
                    item {
                        AddressSuggestionsSection(
                            suggestions = suggestions,
                            engineName = effectiveEngine.name,
                            onSelectSuggestion = { chosen ->
                                viewModel.integrations.clearSearchSuggestions()
                                viewModel.tabs.navigateToInput(chosen, effectiveEngine)
                            },
                        )
                    }
                }

                if (hasClipboard) {
                    item {
                        MBrowserRuleList {
                            RuleListRow(
                                title = stringResource(R.string.addr_paste_clipboard),
                                detail = stringResource(R.string.addr_paste_clipboard_detail),
                                leadingIcon = MBrowserIcons.Copy,
                                showBottomDivider = false,
                                onClick = { pasteFromClipboard(true) },
                            )
                        }
                    }
                }

                if (matchingTabs.isNotEmpty()) {
                    item { SubheadTitle(stringResource(R.string.addr_open_tabs)) }
                    items(matchingTabs, key = { "tab-${it.id}" }) { tab ->
                        val domain = runCatching { Uri.parse(tab.url).host.orEmpty() }.getOrDefault("").ifBlank { tab.url }
                        RuleListRow(
                            title = tab.title.ifBlank { domain },
                            detail = domain,
                            leadingIcon = if (tab.incognito) MBrowserIcons.Private else MBrowserIcons.Tabs,
                            privateHighlight = tab.incognito,
                            onClick = { viewModel.tabs.selectTab(tab.id) },
                        )
                    }
                }

                if (matchingBookmarks.isNotEmpty()) {
                    item { SubheadTitle(stringResource(R.string.lib_tab_bookmarks)) }
                    items(matchingBookmarks, key = { "bm-${it.id}" }) { bm ->
                        val host = runCatching { Uri.parse(bm.url).host.orEmpty() }.getOrDefault("").ifBlank { bm.url }
                        val tagHint = if (bm.tags.isNotEmpty()) " · #${bm.tags.take(2).joinToString(" #")}" else ""
                        RuleListRow(
                            title = bm.title,
                            detail = "$host · ${bm.folder}$tagHint",
                            leadingIcon = MBrowserIcons.Bookmark,
                            onClick = { viewModel.tabs.navigateToInput(bm.url, effectiveEngine) },
                        )
                    }
                }

                if (matchingDownloads.isNotEmpty() || matchingReading.isNotEmpty()) {
                    item { SubheadTitle(stringResource(R.string.addr_files_and_offline)) }
                    items(matchingReading, key = { "rl-${it.id}" }) { rl ->
                        val domain = runCatching { Uri.parse(rl.url).host.orEmpty() }.getOrDefault("").ifBlank { rl.url }
                        val sizeText = formatFileSizeRu(rl.offlineSizeKb.toLong() * 1024L)
                        RuleListRow(
                            title = rl.title,
                            detail = "$domain · $sizeText · HTML",
                            leadingIcon = MBrowserIcons.Archive,
                            onClick = { viewModel.downloads.openOfflineReadingItemInBrowser(rl) },
                            trailing = {
                                Icon(
                                    imageVector = MBrowserIcons.Check,
                                    contentDescription = stringResource(R.string.addr_saved_badge),
                                    tint = c.positive,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        )
                    }
                    items(matchingDownloads, key = { "dl-${it.id}" }) { dl ->
                        RuleListRow(
                            title = dl.filename,
                            detail = formatDownloadDetailLine(dl),
                            leadingIcon = fileTypeIcon(dl.filename, dl.kind),
                            onClick = {
                                if (dl.completed) viewModel.downloads.openDownloadedArchiveInBrowser(dl)
                                else {
                                    viewModel.chrome.selectLibraryTab(app.mbrowser.viewmodel.LibrarySubTab.DOWNLOADS)
                                    viewModel.chrome.navigateScreen(MBrowserScreen.LIBRARY)
                                }
                            },
                            trailing = {
                                DownloadStatusIndicator(
                                    item = dl,
                                    onCancelOrResume = {
                                        if (!dl.completed && dl.failedMessage == null) {
                                            viewModel.downloads.toggleDownloadPause(dl)
                                        }
                                    }
                                )
                            }
                        )
                    }
                }

                if (matchingHistory.isNotEmpty()) {
                    item { SubheadTitle(stringResource(R.string.lib_tab_history)) }
                    items(matchingHistory, key = { "hist-${it.id}" }) { h ->
                        RuleListRow(
                            title = h.title.ifBlank { h.host },
                            detail = h.url,
                            leadingIcon = MBrowserIcons.History,
                            onClick = { viewModel.tabs.navigateToInput(h.url, effectiveEngine) },
                        )
                    }
                }
            }
        }

        if (!overlayKeyboard) {
            AddressEditorDock(
                addressInput = state.addressInput,
                incognito = state.activeTab.incognito,
                effectiveEngine = effectiveEngine,
                hasClipboard = hasClipboard,
                focusRequester = focusRequester,
                overlayKeyboard = false,
                onValueChange = onAddressChanged,
                onPasteClipboard = { pasteFromClipboard(false) },
                onNavigate = submitQuery,
                onBack = closeEditor,
            )
        }
    }
}

@Composable
private fun AddressEditorDock(
    addressInput: String,
    incognito: Boolean,
    effectiveEngine: SearchEngineEntry,
    hasClipboard: Boolean,
    focusRequester: FocusRequester,
    overlayKeyboard: Boolean,
    onValueChange: (String) -> Unit,
    onPasteClipboard: () -> Unit,
    onNavigate: () -> Unit,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.surface)
            .let { if (overlayKeyboard) it else it.navBarBottomUnlessIme(false) }
    ) {
        if (!overlayKeyboard) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 584.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MBrowserTextField(
                value = addressInput,
                onValueChange = onValueChange,
                placeholder = stringResource(R.string.addr_search_in_engine_or_url, effectiveEngine.name),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onNavigate() }),
                textFieldModifier = Modifier
                    .focusRequester(focusRequester)
                    .testTag(MBrowserTestTags.ADDRESS_EDITOR_INPUT),
                leading = {
                    Icon(
                        imageVector = if (incognito) MBrowserIcons.Private else MBrowserIcons.Search,
                        contentDescription = null,
                        tint = if (incognito) c.privateInk else c.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailing = if (addressInput.isNotEmpty()) {
                    {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Close,
                            contentDescription = stringResource(R.string.common_clear),
                            onClick = { onValueChange("") },
                            iconSize = 18.dp,
                        )
                    }
                } else null,
            )
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = onBack)
                if (hasClipboard && addressInput.isBlank()) {
                    MBrowserTextButton(
                        label = stringResource(R.string.addr_paste_short),
                        icon = MBrowserIcons.Copy,
                        onClick = onPasteClipboard,
                    )
                }
                MBrowserPrimaryButton(
                    label = stringResource(R.string.addr_go),
                    enabled = addressInput.isNotBlank(),
                    onClick = onNavigate,
                    modifier = Modifier.testTag(MBrowserTestTags.ADDRESS_EDITOR_SUBMIT),
                )
            }
        }
    }
}
