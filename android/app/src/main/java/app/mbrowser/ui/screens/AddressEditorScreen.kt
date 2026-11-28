@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.*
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
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    val effectiveEngine = if (state.showNewTabHome) state.homeSearchEngine else state.activeSearchEngine
    val query = state.addressInput.trim()
    val queryLower = query.lowercase()
    val matchingBookmarks = remember(state.bookmarks, queryLower) {
        if (queryLower.isEmpty()) state.bookmarks.take(4)
        else state.bookmarks.asSequence().filter {
            it.title.contains(queryLower, ignoreCase = true) || it.url.contains(queryLower, ignoreCase = true)
        }.take(4).toList()
    }
    val matchingHistory = remember(state.history, queryLower) {
        if (queryLower.isEmpty()) state.history.take(4)
        else state.history.asSequence().filter {
            it.title.contains(queryLower, ignoreCase = true) || it.url.contains(queryLower, ignoreCase = true)
        }.take(4).toList()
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
            title = "Поиск или адрес",
            onBack = onBack,
        )

        // Scrollable suggestions list above the bottom editor dock (prototype.js `addressScreen()`)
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
                    .padding(horizontal = 20.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
            ) {
                item { SubheadTitle("Предложения") }

                if (query.isNotEmpty()) {
                    val looksLikeUrl = !query.contains(' ') && query.contains('.')
                    item {
                        MBrowserRuleList {
                            RuleListRow(
                                title = if (looksLikeUrl) "Перейти по адресу" else "Искать в ${effectiveEngine.name}",
                                detail = query,
                                leadingIcon = if (looksLikeUrl) MBrowserIcons.Globe else MBrowserIcons.Search,
                                active = true,
                                onClick = { viewModel.navigateToInput(query, effectiveEngine) },
                            )
                        }
                    }
                }

                if (matchingBookmarks.isNotEmpty() || matchingHistory.isNotEmpty()) {
                    item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                }

                items(matchingBookmarks, key = { "bm-${it.id}" }) { bm ->
                    RuleListRow(
                        title = bm.title,
                        detail = bm.url,
                        leadingIcon = MBrowserIcons.Bookmark,
                        onClick = { viewModel.navigateToInput(bm.url, effectiveEngine) },
                    )
                }

                items(matchingHistory, key = { "hist-${it.id}" }) { h ->
                    RuleListRow(
                        title = h.title,
                        detail = h.url,
                        leadingIcon = MBrowserIcons.History,
                        onClick = { viewModel.navigateToInput(h.url, effectiveEngine) },
                    )
                }

                item {
                    MBrowserActionsRow {
                        MBrowserTextButton(
                            label = "Вставить из буфера",
                            icon = MBrowserIcons.Copy,
                            onClick = {
                                val clip = viewModel.geckoEngine.readClipboardText()
                                if (clip.isNotBlank()) viewModel.setAddressInput(clip)
                            },
                        )
                        MBrowserTextButton(
                            label = "Выбрать поисковик (${effectiveEngine.name})",
                            onClick = { viewModel.navigateScreen(MBrowserScreen.SEARCH_SETTINGS) },
                        )
                    }
                }
            }
        }

        // Bottom editor dock resting above keyboard (DESIGN.md §5)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surface)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        ) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 584.dp)
                    .align(Alignment.CenterHorizontally)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MBrowserTextField(
                    value = state.addressInput,
                    onValueChange = viewModel::setAddressInput,
                    placeholder = "Поиск или адрес",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { viewModel.navigateToInput(searchEngineOverride = effectiveEngine) }),
                    textFieldModifier = Modifier.focusRequester(focusRequester),
                    leading = {
                        Icon(
                            imageVector = if (state.activeTab.incognito) MBrowserIcons.Private else MBrowserIcons.Search,
                            contentDescription = null,
                            tint = if (state.activeTab.incognito) c.privateInk else c.inkSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailing = if (state.addressInput.isNotEmpty()) {
                        {
                            MBrowserIconButton(
                                icon = MBrowserIcons.Close,
                                contentDescription = "Очистить",
                                onClick = { viewModel.setAddressInput("") },
                                iconSize = 18.dp,
                            )
                        }
                    } else null,
                )
                MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                    MBrowserTextButton(label = "Отмена", onClick = onBack)
                    MBrowserPrimaryButton(
                        label = "Перейти",
                        enabled = state.addressInput.isNotBlank(),
                        onClick = { viewModel.navigateToInput(searchEngineOverride = effectiveEngine) },
                    )
                }
            }
        }
    }
}
