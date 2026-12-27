package app.mbrowser.ui.screens

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookNoteColor
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.engine.book.BookStateStore
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import kotlin.math.roundToInt

private const val BOOK_CHARS_PER_MIN = 1100
private const val BOOK_PERCENT_SCALE = 100f
private const val BOOK_MAX_PERCENT = 100
private const val BOOK_EXCERPT_LIMIT = 140
private const val NOTE_QUOTE_LIMIT = 90
private const val TOC_INDENT_MAX_LEVEL = 3
private const val TOC_INDENT_DP_STEP = 14

internal fun shareBookNotesMarkdown(
    context: Context,
    bookStore: BookStateStore,
    doc: LocalDocument,
    sourceName: String,
    notes: List<BookNote>,
) {
    val md = bookStore.exportNotesAsMarkdown(
        bookTitle = doc.bookMeta?.title?.ifBlank { sourceName } ?: sourceName,
        authors = doc.bookMeta?.authors.orEmpty(),
        notes = notes,
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/markdown"
        putExtra(Intent.EXTRA_TEXT, md)
    }
    context.startActivity(
        Intent.createChooser(intent, appStr(R.string.doc_share_notes, "Share notes")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

@Composable
internal fun LocalBookNavigationSheet(
    doc: LocalDocument,
    sourceName: String,
    bookState: BookReadingState?,
    currentPage: Int,
    visibleBookPara: Int,
    contentsInitialTab: Int,
    onJumpTo: (secIdx: Int, paraIdx: Int) -> Unit,
    onToggleBookmarkAt: (secIdx: Int, secTitle: String, paraIdx: Int, excerpt: String) -> Unit,
    onDeleteBookmark: (String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onShareNotes: (List<BookNote>) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val count = doc.sections.size
    val index = currentPage.coerceIn(0, (count - 1).coerceAtLeast(0))
    var navTab by remember(contentsInitialTab) { mutableIntStateOf(contentsInitialTab) }
    var tocFilter by remember { mutableStateOf("") }
    val meta = doc.bookMeta
    val pct = ((bookState?.overallProgressFraction ?: 0f) * BOOK_PERCENT_SCALE).roundToInt().coerceIn(0, BOOK_MAX_PERCENT)
    val bookmarks = bookState?.bookmarks.orEmpty()
    val notes = bookState?.notes.orEmpty()

    MBrowserBottomSheet(title = stringResource(R.string.doc_book_nav_title), onDismiss = onDismiss) {
        val chaptersLine = stringResource(R.string.doc_progress_chapters, pct, doc.sections.size)
        val headerSummary = buildString {
            if (meta != null && meta.title.isNotBlank()) append(meta.title) else append(sourceName)
            if (meta != null && meta.authors.isNotEmpty()) {
                append(" · ")
                append(meta.authors.joinToString(", "))
            }
            append(chaptersLine)
        }
        Text(headerSummary, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        ActionTabRow(
            tabs = listOf(
                stringResource(R.string.doc_tab_toc_count, doc.sections.size),
                stringResource(R.string.pdf_tab_bookmarks_count, bookmarks.size),
                stringResource(R.string.doc_tab_notes_count, notes.size),
            ),
            selectedIndex = navTab,
            onSelect = { navTab = it },
        )
        when (navTab) {
            0 -> {
                if (count > 1) {
                    val activeSecLabel = doc.sections.getOrNull(index)?.title
                        ?.ifBlank { stringResource(R.string.nar_chapter_n, index + 1) }.orEmpty()
                    Text(
                        text = stringResource(R.string.doc_quick_jump, activeSecLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Slider(
                        value = index.toFloat(),
                        onValueChange = { target ->
                            val targetIdx = target.roundToInt().coerceIn(0, count - 1)
                            onJumpTo(targetIdx, 0)
                        },
                        valueRange = 0f..(count - 1).coerceAtLeast(1).toFloat(),
                        steps = (count - 2).coerceAtLeast(0),
                        modifier = Modifier.fillMaxWidth().height(28.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = c.accent,
                            activeTrackColor = c.accent,
                            inactiveTrackColor = c.surfaceQuiet,
                        ),
                    )
                }
                MBrowserTextField(
                    label = stringResource(R.string.doc_find_chapter),
                    value = tocFilter,
                    onValueChange = { tocFilter = it },
                    placeholder = stringResource(R.string.doc_chapter_name_hint),
                )
                val filtered = remember(doc.sections, tocFilter) {
                    val q = tocFilter.trim()
                    doc.sections.mapIndexedNotNull { idx, sec ->
                        val t = sec.title.ifBlank { appStr(R.string.nar_chapter_n, "Chapter %1\$d", idx + 1) }
                        if (q.isBlank() || t.contains(q, ignoreCase = true)) idx to sec else null
                    }
                }
                if (filtered.isEmpty()) {
                    Text(stringResource(R.string.doc_no_chapters_found), style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                } else {
                    filtered.forEach { (idx, sec) ->
                        val mins = (sec.charCount / BOOK_CHARS_PER_MIN).coerceAtLeast(1)
                        val detailStr = if (sec.text.isBlank()) {
                            stringResource(R.string.doc_section_label)
                        } else {
                            stringResource(R.string.doc_section_stats, mins, sec.charCount)
                        }
                        Box(modifier = Modifier.padding(start = (sec.level.coerceIn(0, TOC_INDENT_MAX_LEVEL) * TOC_INDENT_DP_STEP).dp)) {
                            RuleListRow(
                                title = sec.title.ifBlank { stringResource(R.string.nar_chapter_n, idx + 1) },
                                detail = detailStr,
                                active = idx == currentPage,
                                onClick = {
                                    onJumpTo(idx, 0)
                                    onDismiss()
                                },
                            )
                        }
                    }
                }
            }
            1 -> {
                val activeSecTitle = doc.sections.getOrNull(index)?.title
                    ?.ifBlank { stringResource(R.string.nar_chapter_n, index + 1) }.orEmpty()
                val curParaText = doc.sections.getOrNull(index)?.paragraphs?.getOrNull(visibleBookPara)?.text
                    ?: doc.sections.getOrNull(index)?.text?.take(BOOK_EXCERPT_LIMIT).orEmpty()
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.doc_add_current_pos),
                        icon = MBrowserIcons.Bookmark,
                        onClick = { onToggleBookmarkAt(index, activeSecTitle, visibleBookPara, curParaText.take(BOOK_EXCERPT_LIMIT)) },
                    )
                }
                if (bookmarks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.doc_no_bookmarks_book),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                } else {
                    bookmarks.sortedByDescending { it.createdAtMs }.forEach { bm ->
                        RuleListRow(
                            title = bm.sectionTitle.ifBlank { stringResource(R.string.nar_chapter_n, bm.sectionIndex + 1) },
                            detail = bm.excerpt,
                            leadingIcon = MBrowserIcons.Bookmark,
                            onClick = {
                                val targetSec = bm.sectionIndex.coerceIn(0, (doc.sections.size - 1).coerceAtLeast(0))
                                onJumpTo(targetSec, bm.paragraphIndex)
                                onDismiss()
                            },
                            trailing = {
                                MBrowserIconButton(
                                    icon = MBrowserIcons.Close,
                                    contentDescription = stringResource(R.string.pdf_delete_bookmark),
                                    onClick = { onDeleteBookmark(bm.id) },
                                )
                            },
                        )
                    }
                }
            }
            else -> {
                if (notes.isEmpty()) {
                    Text(
                        text = stringResource(R.string.doc_no_notes_book),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                } else {
                    MBrowserActionsRow {
                        MBrowserSecondaryButton(
                            label = stringResource(R.string.doc_share_notes_md),
                            icon = MBrowserIcons.Share,
                            onClick = { onShareNotes(notes) },
                        )
                    }
                    notes.sortedWith(compareBy<BookNote> { it.sectionIndex }.thenBy { it.paragraphIndex }).forEach { note ->
                        val dotColor = noteTagColor(note.colorTag, c)
                        val noteSec = note.sectionTitle.ifBlank {
                            stringResource(R.string.nar_chapter_n, note.sectionIndex + 1)
                        }
                        val tagLabel = BookNoteColor.fromWire(note.colorTag).label
                        RuleListRow(
                            title = "$noteSec · $tagLabel",
                            detail = buildString {
                                append(note.noteText)
                                if (note.quote.isNotBlank()) {
                                    append("\n«")
                                    append(note.quote.take(NOTE_QUOTE_LIMIT))
                                    append("»")
                                }
                            },
                            leadingIcon = MBrowserIcons.Note,
                            onClick = {
                                val targetSec = note.sectionIndex.coerceIn(0, (doc.sections.size - 1).coerceAtLeast(0))
                                onJumpTo(targetSec, note.paragraphIndex)
                                onDismiss()
                            },
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(dotColor))
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = stringResource(R.string.doc_delete_note),
                                        onClick = { onDeleteNote(note.id) },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalDocumentTocSheet(
    doc: LocalDocument,
    draftText: String,
    currentPage: Int,
    onSelectPage: (Int) -> Unit,
    onSelectHeading: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = stringResource(R.string.doc_contents_sections), onDismiss = onDismiss) {
        if (doc.format == DocumentFormat.MARKDOWN) {
            val mdHeadings = remember(draftText) { parseMarkdownBlocks(draftText).filterIsInstance<MdBlock.Heading>() }
            if (mdHeadings.isEmpty()) {
                Text(stringResource(R.string.doc_no_md_headings), style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            } else {
                mdHeadings.forEach { h ->
                    RuleListRow(
                        title = "${"#".repeat(h.level)} ${h.text}",
                        onClick = {
                            onSelectHeading(h.text)
                            onDismiss()
                        },
                    )
                }
            }
        } else {
            doc.sections.forEachIndexed { idx, item ->
                RuleListRow(
                    title = item.title.ifBlank { stringResource(R.string.doc_section_n, idx + 1) },
                    active = idx == currentPage,
                    onClick = {
                        onSelectPage(idx)
                        onDismiss()
                    },
                )
            }
        }
    }
}

@Composable
internal fun LocalBookReaderSettingsSheet(
    doc: LocalDocument,
    index: Int,
    visibleBookPara: Int,
    bookState: BookReadingState?,
    bookReadingMode: BookReadingMode,
    bookReaderTheme: BookReaderTheme,
    bookFontSizeSp: Int,
    bookSerifFont: Boolean,
    bookDictTapMode: Boolean = false,
    colorFilter: ReaderColorFilter,
    showSearch: Boolean,
    inLibrary: Boolean,
    bookPrefs: SharedPreferences,
    onChangeReadingMode: (BookReadingMode) -> Unit,
    onChangeReaderTheme: (BookReaderTheme) -> Unit,
    onChangeSerifFont: (Boolean) -> Unit,
    onChangeFontSizeSp: (Int) -> Unit,
    onChangeDictionaryTapMode: (Boolean) -> Unit = {},
    onAddToLibrary: () -> Unit,
    onToggleSearch: () -> Unit,
    onToggleBookmarkAt: (Int, String, Int, String) -> Unit,
    onOpenFilterSheet: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val activeSecTitle = doc.sections.getOrNull(index)?.title
        ?.ifBlank { stringResource(R.string.nar_chapter_n, index + 1) }.orEmpty()
    val curParaText = doc.sections.getOrNull(index)?.paragraphs?.getOrNull(visibleBookPara)?.text
        ?: doc.sections.getOrNull(index)?.text?.take(BOOK_EXCERPT_LIMIT).orEmpty()
    val isBookmarkedHere = bookState?.bookmarks?.any {
        it.sectionIndex == index && it.paragraphIndex == visibleBookPara
    } == true

    MBrowserBottomSheet(title = stringResource(R.string.doc_reading_settings), onDismiss = onDismiss) {
        Text(stringResource(R.string.doc_reading_mode), style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BookReadingMode.entries.forEach { mode ->
                val active = bookReadingMode == mode
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) c.accent else c.surfaceQuiet)
                        .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(10.dp))
                        .clickable {
                            if (bookReadingMode != mode) {
                                bookPrefs.edit().putString("reading_mode", mode.wire).apply()
                                onChangeReadingMode(mode)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(mode.label, style = MaterialTheme.typography.labelMedium, color = if (active) c.onAccent else c.ink)
                }
            }
        }

        Text(stringResource(R.string.doc_appearance), style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BookReaderTheme.entries.forEach { t ->
                val active = bookReaderTheme == t
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) c.accent else c.surfaceQuiet)
                        .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(10.dp))
                        .clickable {
                            bookPrefs.edit().putString("book_theme", t.name).apply()
                            onChangeReaderTheme(t)
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(t.label, style = MaterialTheme.typography.labelMedium, color = if (active) c.onAccent else c.ink)
                }
            }
        }

        Text(stringResource(R.string.doc_typography), style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (bookSerifFont) c.accent else c.surfaceQuiet)
                    .border(1.dp, if (bookSerifFont) c.accent else c.divider, RoundedCornerShape(10.dp))
                    .clickable {
                        val next = !bookSerifFont
                        bookPrefs.edit().putBoolean("serif", next).apply()
                        onChangeSerifFont(next)
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    text = stringResource(if (bookSerifFont) R.string.doc_font_serif else R.string.doc_font_sans),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (bookSerifFont) c.onAccent else c.ink,
                )
            }
            Spacer(Modifier.weight(1f))
            MBrowserSecondaryButton("A−", enabled = bookFontSizeSp > 13, onClick = {
                val next = (bookFontSizeSp - 1).coerceAtLeast(13)
                bookPrefs.edit().putInt("font_sp", next).apply()
                onChangeFontSizeSp(next)
            })
            Text(
                text = "$bookFontSizeSp sp",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = c.ink,
            )
            MBrowserSecondaryButton("A+", enabled = bookFontSizeSp < 26, onClick = {
                val next = (bookFontSizeSp + 1).coerceAtMost(26)
                bookPrefs.edit().putInt("font_sp", next).apply()
                onChangeFontSizeSp(next)
            })
        }

        MBrowserRuleList {
            RuleListRow(
                title = stringResource(R.string.doc_tap_dict_title),
                detail = stringResource(if (bookDictTapMode) R.string.doc_tap_dict_on else R.string.doc_tap_dict_off),
                leadingIcon = MBrowserIcons.Lang,
                active = bookDictTapMode,
                onClick = {
                    val next = !bookDictTapMode
                    bookPrefs.edit().putBoolean("dict_tap_mode", next).apply()
                    onChangeDictionaryTapMode(next)
                },
            )
            RuleListRow(
                title = stringResource(if (inLibrary) R.string.doc_in_library else R.string.doc_add_to_library),
                leadingIcon = MBrowserIcons.Book,
                active = inLibrary,
                onClick = {
                    onDismiss()
                    onAddToLibrary()
                },
            )
            RuleListRow(
                title = stringResource(if (showSearch) R.string.doc_hide_search else R.string.doc_search_book),
                leadingIcon = MBrowserIcons.Search,
                onClick = {
                    onToggleSearch()
                    onDismiss()
                },
            )
            RuleListRow(
                title = stringResource(if (isBookmarkedHere) R.string.pdf_remove_bookmark else R.string.doc_add_bookmark),
                leadingIcon = MBrowserIcons.Bookmark,
                active = isBookmarkedHere,
                onClick = {
                    onToggleBookmarkAt(index, activeSecTitle, visibleBookPara, curParaText.take(BOOK_EXCERPT_LIMIT))
                    onDismiss()
                },
            )
            RuleListRow(
                title = stringResource(R.string.doc_reading_filter),
                detail = colorFilter.label,
                leadingIcon = MBrowserIcons.Filter,
                onClick = {
                    onDismiss()
                    onOpenFilterSheet()
                },
            )
            RuleListRow(
                title = stringResource(R.string.pdf_fullscreen_short),
                leadingIcon = MBrowserIcons.Fullscreen,
                onClick = {
                    onDismiss()
                    onEnterFullscreen()
                },
            )
            RuleListRow(
                title = stringResource(R.string.book_share_file),
                leadingIcon = MBrowserIcons.Share,
                showBottomDivider = false,
                onClick = {
                    onDismiss()
                    onShare()
                },
            )
        }
        Text(
            text = stringResource(R.string.doc_long_press_hint),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
    }
}
