@file:OptIn(
    ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.R
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.book.BookLibrarySort
import app.mbrowser.engine.book.DEFAULT_BOOK_SHELVES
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
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ContinueReadingHeroCard(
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
                    text = stringResource(R.string.book_continue_reading),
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
                    val notesSuffix = stringResource(R.string.book_notes_suffix, entry.notesCount)
                    val info = buildString {
                        append(entry.format)
                        if (entry.currentLocationLabel.isNotBlank()) {
                            append(" · ")
                            append(entry.currentLocationLabel)
                        }
                        if (entry.notesCount > 0) append(notesSuffix)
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
            MBrowserPrimaryButton(label = stringResource(R.string.book_read_btn), onClick = onOpen)
        }
    }
}

@Composable
internal fun BookLibraryListRow(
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
                        contentDescription = stringResource(R.string.book_favorite_desc),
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
                    pct >= 99 -> stringResource(R.string.book_completed_label)
                    pct > 0 -> "$pct%"
                    else -> stringResource(R.string.book_not_started_label)
                }
                val notesShortSuffix = stringResource(R.string.book_notes_short_suffix, entry.notesCount)
                Text(
                    text = buildString {
                        append(statusLabel)
                        if (entry.notesCount > 0) append(notesShortSuffix)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (pct > 0) c.accent else c.inkSecondary,
                )
            }
        }
        MBrowserIconButton(
            icon = MBrowserIcons.More,
            contentDescription = stringResource(R.string.book_actions_title, entry.title),
            onClick = onMore,
        )
    }
}

@Composable
internal fun BookShelfGridCard(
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
            BookCoverThumbnail(entry = entry, modifier = Modifier.fillMaxSize())
            if (pct > 0) {
                LinearProgressIndicator(
                    progress = { entry.progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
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
internal fun BookCoverThumbnail(
    entry: LibraryBookEntry,
    modifier: Modifier = Modifier,
    width: Dp? = null,
    height: Dp? = null,
) {
    val c = MBrowserColors
    val bmp by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(initialValue = null, key1 = entry.coverPath) {
        val p = entry.coverPath?.takeIf { it.isNotBlank() }
        value = if (p == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val f = File(p)
                if (!f.isFile) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(p, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
                BitmapFactory.decodeFile(p, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }
    }
    val sizedModifier = if (width != null && height != null) {
        modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, c.divider, RoundedCornerShape(8.dp))
    } else modifier

    val coverBmp = bmp
    if (coverBmp != null) {
        Image(
            bitmap = coverBmp.asImageBitmap(),
            contentDescription = entry.title,
            modifier = sizedModifier,
            contentScale = ContentScale.Crop,
        )
    } else {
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

        Box(modifier = sizedModifier.background(toneBg).padding(6.dp)) {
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
internal fun LibraryFilterChip(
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
            .heightIn(min = MBrowserTokens.TouchTarget)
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

@Composable
internal fun BookSortBottomSheet(
    sortOrder: BookLibrarySort,
    onSelectSort: (BookLibrarySort) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = stringResource(R.string.book_sort_title), onDismiss = onDismiss) {
        MBrowserRuleList {
            val selectedDesc = stringResource(R.string.prompt_selected)
            BookLibrarySort.entries.forEachIndexed { idx, option ->
                RuleListRow(
                    title = option.label,
                    active = sortOrder == option,
                    showChevron = false,
                    showBottomDivider = idx < BookLibrarySort.entries.lastIndex,
                    onClick = { onSelectSort(option) },
                    trailing = if (sortOrder == option) {
                        { Icon(MBrowserIcons.Check, contentDescription = selectedDesc, tint = c.accent, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
            }
        }
    }
}

@Composable
internal fun BookManageBottomSheet(
    book: LibraryBookEntry,
    shelves: List<String>,
    viewModel: MBrowserViewModel,
    onEditMetadata: () -> Unit,
    onShare: () -> Unit,
    onDeleteConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val pct = (book.progressFraction * 100f).roundToInt().coerceIn(0, 100)
    val sizeStr = if (book.fileSizeBytes > 0L) formatFileSizeRu(book.fileSizeBytes) else "—"
    MBrowserBottomSheet(title = stringResource(R.string.book_type_label), onDismiss = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BookCoverThumbnail(entry = book, width = 56.dp, height = 82.dp)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (book.author.isNotBlank()) {
                    Text(book.author, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                }
                Text(
                    text = "${book.format} · $sizeStr · $pct%",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = c.accent,
                )
                if (book.notesCount > 0 || book.bookmarksCount > 0) {
                    Text(
                        text = stringResource(R.string.book_notes_bookmarks_line, book.notesCount, book.bookmarksCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.inkSecondary,
                    )
                }
            }
        }
        Text(stringResource(R.string.book_shelf_label), style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            shelves.forEach { sh ->
                LibraryFilterChip(
                    label = sh,
                    active = book.shelf.equals(sh, ignoreCase = true),
                    onClick = { viewModel.docs.updateLibraryBookMetadata(book.id, book.title, book.author, sh) },
                )
            }
        }
        val readingShelf = stringResource(R.string.book_shelf_reading)
        val completedShelf = stringResource(R.string.book_completed_label)
        MBrowserRuleList {
            RuleListRow(
                title = stringResource(R.string.book_open_btn),
                leadingIcon = MBrowserIcons.Book,
                onClick = { onDismiss(); viewModel.docs.openLibraryBook(book) },
            )
            RuleListRow(
                title = stringResource(if (book.favorite) R.string.book_unfavorite_btn else R.string.book_favorite_btn),
                leadingIcon = MBrowserIcons.Bookmark,
                active = book.favorite,
                onClick = { viewModel.docs.toggleLibraryBookFavorite(book.id) },
            )
            RuleListRow(
                title = stringResource(R.string.book_edit_meta_shelf),
                leadingIcon = MBrowserIcons.Pencil,
                onClick = onEditMetadata,
            )
            RuleListRow(
                title = stringResource(if (pct >= 99) R.string.book_reset_progress else R.string.book_mark_completed),
                leadingIcon = MBrowserIcons.Check,
                onClick = {
                    if (pct >= 99) viewModel.docs.markLibraryBookProgress(book.id, 0f, readingShelf)
                    else viewModel.docs.markLibraryBookProgress(book.id, 1f, completedShelf)
                },
            )
            RuleListRow(title = stringResource(R.string.book_share_file), leadingIcon = MBrowserIcons.Share, onClick = onShare)
            RuleListRow(
                title = stringResource(R.string.book_remove_from_lib),
                leadingIcon = MBrowserIcons.Trash,
                showBottomDivider = false,
                onClick = onDeleteConfirm,
            )
        }
    }
}

@Composable
internal fun BookMetadataEditSheet(
    target: LibraryBookEntry,
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    var draftTitle by remember(target) { mutableStateOf(target.title) }
    var draftAuthor by remember(target) { mutableStateOf(target.author) }
    var draftShelf by remember(target) { mutableStateOf(target.shelf) }

    MBrowserBottomSheet(title = stringResource(R.string.book_details_title), onDismiss = onDismiss) {
        MBrowserTextField(
            label = stringResource(R.string.search_name_label),
            value = draftTitle,
            onValueChange = { draftTitle = it },
        )
        MBrowserTextField(
            label = stringResource(R.string.book_author_label),
            value = draftAuthor,
            onValueChange = { draftAuthor = it },
            placeholder = stringResource(R.string.book_not_specified),
        )
        MBrowserTextField(
            label = stringResource(R.string.book_shelf_label),
            value = draftShelf,
            onValueChange = { draftShelf = it },
            placeholder = stringResource(R.string.book_shelf_reading),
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
                label = stringResource(R.string.common_save),
                enabled = draftTitle.isNotBlank(),
                onClick = {
                    viewModel.docs.updateLibraryBookMetadata(target.id, draftTitle, draftAuthor, draftShelf)
                    onDismiss()
                },
            )
            MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}
