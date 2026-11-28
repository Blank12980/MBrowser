package app.mbrowser.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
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

    val query = state.addressInput.trim()
    val queryLower = query.lowercase()
    val matchingBookmarks = remember(state.bookmarks, queryLower) {
        if (queryLower.isEmpty()) state.bookmarks.take(4)
        else state.bookmarks.filter {
            it.title.lowercase().contains(queryLower) || it.url.lowercase().contains(queryLower)
        }.take(4)
    }
    val matchingHistory = remember(state.history, queryLower) {
        if (queryLower.isEmpty()) state.history.take(5)
        else state.history.filter {
            it.title.lowercase().contains(queryLower) || it.url.lowercase().contains(queryLower)
        }.take(5)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.canvas)
            .imePadding()
    ) {
        // Editor top header aligned above keyboard on phones
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .align(Alignment.CenterHorizontally)
                .weight(1f)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = MBrowserTokens.TouchTarget)
                        .clip(MBrowserTokens.ControlShape)
                        .background(c.surfaceQuiet)
                        .border(1.dp, c.controlOutline, MBrowserTokens.ControlShape)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (state.activeTab.incognito) Icons.Outlined.VisibilityOff else Icons.Outlined.Search,
                        contentDescription = null,
                        tint = if (state.activeTab.incognito) c.privateInk else c.inkSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    BasicTextField(
                        value = state.addressInput,
                        onValueChange = viewModel::setAddressInput,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { viewModel.navigateToInput() }),
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (state.addressInput.isEmpty()) {
                                    Text(
                                        text = "Поиск или адрес",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = c.inkSecondary,
                                    )
                                }
                                inner()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester),
                    )
                    if (state.addressInput.isNotEmpty()) {
                        IconButton(
                            onClick = { viewModel.setAddressInput("") },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = "Очистить", tint = c.inkSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Text("Отмена", color = c.ink)
                }
            }

            Spacer(Modifier.height(10.dp))

            // Quick utility row: Paste & active Search Engine switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        val clip = viewModel.geckoEngine.readClipboardText()
                        if (clip.isNotBlank()) viewModel.setAddressInput(clip)
                    },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Вставить")
                }
                OutlinedButton(
                    onClick = { viewModel.navigateScreen(MBrowserScreen.SEARCH_SETTINGS) },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Icon(Icons.Outlined.TravelExplore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Поиск: ${state.activeSearchEngine.name}")
                }
            }

            Spacer(Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                if (query.isNotEmpty()) {
                    val looksLikeUrl = !query.contains(' ') && query.contains('.')
                    item {
                        RuleListRow(
                            title = if (looksLikeUrl) "Открыть $query" else "Искать «$query» в ${state.activeSearchEngine.name}",
                            detail = if (looksLikeUrl) "Прямой переход по адресу" else state.activeSearchEngine.buildSearchUrl(query, Uri.encode(query)),
                            leadingIcon = if (looksLikeUrl) Icons.Outlined.Language else Icons.Outlined.Search,
                            active = true,
                            onClick = { viewModel.navigateToInput(query) },
                        )
                    }
                }

                if (matchingBookmarks.isNotEmpty()) {
                    item { SubheadTitle("Закладки") }
                    items(matchingBookmarks, key = { "bm-${it.id}" }) { bm ->
                        RuleListRow(
                            title = bm.title,
                            detail = bm.url,
                            leadingIcon = Icons.Outlined.BookmarkBorder,
                            onClick = { viewModel.navigateToInput(bm.url) },
                        )
                    }
                }

                if (matchingHistory.isNotEmpty()) {
                    item { SubheadTitle("Недавнее") }
                    items(matchingHistory, key = { "hist-${it.id}" }) { h ->
                        RuleListRow(
                            title = h.title,
                            detail = h.url,
                            leadingIcon = Icons.Outlined.History,
                            onClick = { viewModel.navigateToInput(h.url) },
                        )
                    }
                }
            }
        }
    }
}
