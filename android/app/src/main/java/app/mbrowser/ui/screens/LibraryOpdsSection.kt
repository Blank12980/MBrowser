package app.mbrowser.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.engine.book.OpdsEntry
import app.mbrowser.engine.book.OpdsParser
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import app.mbrowser.viewmodel.OpdsBrowserUiState

@Composable
internal fun LibraryOpdsSection(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    hPad: Dp,
    tabs: List<String>,
    selectedTabIdx: Int,
    onSelectTab: (Int) -> Unit,
    showAddSheet: Boolean,
    onShowAddSheet: () -> Unit,
    onDismissAddSheet: () -> Unit,
) {
    val opdsState by viewModel.opds.uiState.collectAsStateWithLifecycle()
    var detailEntry by remember { mutableStateOf<OpdsEntry?>(null) }
    var pendingDeleteCatalog by remember { mutableStateOf<OpdsCatalogEntry?>(null) }
    var searchInput by remember(opdsState.activeCatalog?.id) { mutableStateOf(opdsState.searchQuery) }

    BackHandler(enabled = opdsState.activeCatalog != null) {
        viewModel.opds.navigateBackFeed()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
        contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { SectionIntroHeader(stringResource(R.string.screen_library)) }
        item { ActionTabRow(tabs = tabs, selectedIndex = selectedTabIdx, onSelect = onSelectTab) }

        val activeCatalog = opdsState.activeCatalog
        if (activeCatalog == null) {
            item {
                OpdsCatalogListHeader(
                    hasCatalogs = state.opdsCatalogs.isNotEmpty(),
                    onAddCatalog = onShowAddSheet,
                    onAddQuickPreset = { title, url -> viewModel.opds.addCatalog(title, url) },
                )
            }
            items(state.opdsCatalogs, key = { it.id }) { catalog ->
                OpdsSavedCatalogCard(
                    catalog = catalog,
                    onOpen = { viewModel.opds.openCatalog(catalog) },
                    onRemove = { pendingDeleteCatalog = catalog },
                )
            }
        } else {
            item {
                OpdsActiveFeedHeader(
                    opdsState = opdsState,
                    catalog = activeCatalog,
                    searchInput = searchInput,
                    onSearchChange = { searchInput = it },
                    onSearchSubmit = { viewModel.opds.searchInCatalog(searchInput) },
                    onBackFeed = { viewModel.opds.navigateBackFeed() },
                    onCloseCatalog = viewModel.opds::closeCatalog,
                    onReload = {
                        val url = opdsState.currentFeedItem?.url ?: activeCatalog.url
                        viewModel.opds.openFeedUrl(url, pushHistory = false)
                    },
                )
            }
            val feed = opdsState.currentFeed
            if (feed != null) {
                itemsIndexed(
                    items = feed.entries,
                    key = { idx, entry ->
                        val href = entry.navigationHref ?: entry.acquisitionLinks.firstOrNull()?.href.orEmpty()
                        "${entry.id}|$href|$idx"
                    },
                ) { _, entry ->
                    OpdsFeedEntryCard(
                        entry = entry,
                        onOpenFeed = { href -> viewModel.opds.openFeedUrl(href, pushHistory = true) },
                        onInspectBook = { detailEntry = entry },
                    )
                }
                val nextUrl = feed.nextPageUrl
                if (!nextUrl.isNullOrBlank()) {
                    item(key = "opds-next-page") {
                        MBrowserPrimaryButton(
                            stringResource(R.string.opds_load_next_page),
                            enabled = !opdsState.isLoading,
                            onClick = { viewModel.opds.openFeedUrl(nextUrl, pushHistory = true) },
                        )
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        AddOpdsCatalogSheet(
            onAdd = viewModel.opds::addCatalog,
            onDismiss = onDismissAddSheet,
        )
    }

    opdsState.authPromptCatalogId?.let { authCatId ->
        val title = state.opdsCatalogs.firstOrNull { it.id == authCatId }?.title
            ?: stringResource(R.string.opds_catalog_fallback)
        OpdsCredentialsSheet(
            catalogTitle = title,
            onSave = { user, pass -> viewModel.opds.updateCatalogCredentials(authCatId, user, pass) },
            onDismiss = viewModel.opds::dismissAuthPrompt,
        )
    }

    detailEntry?.let { entry ->
        OpdsEntryDetailSheet(
            entry = entry,
            downloadingHref = opdsState.downloadingHref,
            onDownload = viewModel.opds::downloadAcquisition,
            onDismiss = { detailEntry = null },
        )
    }

    pendingDeleteCatalog?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            detail = target.title,
            onConfirm = { viewModel.opds.removeCatalog(target.id) },
            onDismiss = { pendingDeleteCatalog = null },
        )
    }
}

@Composable
private fun OpdsCatalogListHeader(
    hasCatalogs: Boolean,
    onAddCatalog: () -> Unit,
    onAddQuickPreset: (String, String) -> Unit,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StatusBox(
            title = stringResource(R.string.opds_banner_title),
            detail = stringResource(R.string.opds_banner_detail),
            tone = SemanticTone.NEUTRAL,
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(stringResource(R.string.opds_add_catalog), onClick = onAddCatalog)
            MBrowserSecondaryButton(
                "+ Project Gutenberg",
                onClick = { onAddQuickPreset("Project Gutenberg", "https://m.gutenberg.org/ebooks.opds/") },
            )
        }
        if (!hasCatalogs) {
            Text(
                stringResource(R.string.opds_no_catalogs_hint),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}

@Composable
private fun OpdsSavedCatalogCard(
    catalog: OpdsCatalogEntry,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    val c = MBrowserColors
    HairlineCard(modifier = Modifier.fillMaxWidth(), onClick = onOpen) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = MBrowserIcons.Globe,
                contentDescription = null,
                tint = c.accent,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    catalog.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    catalog.url,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (catalog.hasCredentials) {
                Icon(
                    imageVector = MBrowserIcons.Shield,
                    contentDescription = stringResource(R.string.opds_auth_saved),
                    tint = c.positive,
                    modifier = Modifier.size(16.dp),
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Trash,
                contentDescription = stringResource(R.string.opds_delete_catalog),
                onClick = onRemove,
            )
        }
    }
}

@Composable
private fun OpdsActiveFeedHeader(
    opdsState: OpdsBrowserUiState,
    catalog: OpdsCatalogEntry,
    searchInput: String,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onBackFeed: () -> Unit,
    onCloseCatalog: () -> Unit,
    onReload: () -> Unit,
) {
    val c = MBrowserColors
    val feed = opdsState.currentFeed
    val hasSearch = feed?.searchUrlTemplate != null ||
        feed?.openSearchDescriptionUrl != null ||
        opdsState.cachedSearchTemplate != null

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MBrowserIconButton(
                icon = MBrowserIcons.Back,
                contentDescription = stringResource(R.string.opds_back_in_catalog),
                onClick = onBackFeed,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    opdsState.currentFeedItem?.title ?: catalog.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.opds_catalog_level, catalog.title, opdsState.feedStack.size.coerceAtLeast(1)),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Refresh,
                contentDescription = stringResource(R.string.opds_refresh_feed),
                onClick = onReload,
            )
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = stringResource(R.string.opds_close_catalog),
                onClick = onCloseCatalog,
            )
        }
        if (hasSearch) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MBrowserTextField(
                    value = searchInput,
                    onValueChange = onSearchChange,
                    placeholder = stringResource(R.string.opds_search_placeholder),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                MBrowserPrimaryButton(
                    stringResource(R.string.opds_find_btn),
                    enabled = searchInput.isNotBlank() && !opdsState.isLoading,
                    onClick = onSearchSubmit,
                )
            }
        }
        if (opdsState.isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
        }
        opdsState.errorMessage?.let { err ->
            StatusBox(err, tone = SemanticTone.ERROR)
        }
        if (feed != null && feed.entries.isEmpty() && !opdsState.isLoading) {
            StatusBox(
                stringResource(R.string.opds_feed_empty_title),
                detail = stringResource(R.string.opds_feed_empty_sub),
                tone = SemanticTone.WARNING,
            )
        }
    }
}

@Composable
private fun OpdsFeedEntryCard(
    entry: OpdsEntry,
    onOpenFeed: (String) -> Unit,
    onInspectBook: () -> Unit,
) {
    val c = MBrowserColors
    val isBook = entry.acquisitionLinks.isNotEmpty()
    val navHref = entry.navigationHref

    HairlineCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            if (isBook) onInspectBook() else if (navHref != null) onOpenFeed(navHref)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (isBook) MBrowserIcons.Book else MBrowserIcons.Forward,
                    contentDescription = null,
                    tint = c.accent,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                        color = c.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.authors.isNotEmpty()) {
                        Text(
                            entry.authors.joinToString(", "),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (entry.summary.isNotBlank()) {
                Text(
                    entry.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isBook) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    entry.acquisitionLinks.take(4).forEach { link ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(c.surfaceQuiet)
                                .border(1.dp, c.divider, RoundedCornerShape(6.dp))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                OpdsParser.formatLabelForLink(link),
                                style = MaterialTheme.typography.labelSmall,
                                color = c.ink,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(1.dp))
        }
    }
}
