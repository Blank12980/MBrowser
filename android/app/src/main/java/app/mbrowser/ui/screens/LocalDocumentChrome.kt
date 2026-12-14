package app.mbrowser.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import kotlin.math.roundToInt

private const val MAX_BOOK_SEARCH_MATCHES = 40
private const val SNIPPET_BEFORE_CHARS = 28
private const val SNIPPET_AFTER_CHARS = 52
private const val PERCENT_SCALE = 100f
private const val MAX_PERCENT = 100

@Composable
internal fun LocalDocumentTopChrome(
    displayTitle: String,
    isBookDoc: Boolean,
    document: LocalDocument?,
    editMode: Boolean,
    chromeVisible: Boolean,
    showSearch: Boolean,
    chromeAnimMs: Int,
    hasNarrationController: Boolean,
    narrationState: BookNarrationState,
    onBack: () -> Unit,
    onOpenContents: () -> Unit,
    onOpenNarration: () -> Unit,
    onOpenReaderSettings: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onToggleSearch: () -> Unit,
    onShare: () -> Unit,
    onOpenDocMenu: () -> Unit,
) {
    val c = MBrowserColors
    if (isBookDoc) {
        AnimatedVisibility(
            visible = chromeVisible || showSearch || editMode,
            enter = expandVertically(tween(chromeAnimMs)) + fadeIn(tween(chromeAnimMs)),
            exit = shrinkVertically(tween(chromeAnimMs)) + fadeOut(tween(chromeAnimMs)),
        ) {
            MBrowserCompactTopBar(displayTitle, onBack = onBack, trailing = {
                MBrowserIconButton(
                    icon = MBrowserIcons.Book,
                    contentDescription = stringResource(R.string.doc_nav_and_notes),
                    onClick = onOpenContents,
                )
                if (hasNarrationController) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Headphones,
                        contentDescription = stringResource(R.string.doc_narrate_book),
                        onClick = onOpenNarration,
                        tint = if (narrationState.visible || narrationState.hasSavedPosition) c.accent else c.ink,
                    )
                }
                MBrowserIconButton(
                    icon = MBrowserIcons.Tune,
                    contentDescription = stringResource(R.string.doc_reading_settings),
                    onClick = onOpenReaderSettings,
                )
            })
        }
    } else {
        MBrowserCompactTopBar(displayTitle, onBack = onBack, trailing = {
            if (document != null && !editMode) {
                MBrowserIconButton(MBrowserIcons.Filter, stringResource(R.string.doc_reading_filter), onClick = onOpenFilterSheet)
                MBrowserIconButton(MBrowserIcons.Fullscreen, stringResource(R.string.pdf_fullscreen_short), onClick = onEnterFullscreen)
            }
            if (document != null) {
                MBrowserIconButton(MBrowserIcons.Search, stringResource(R.string.doc_find_in_doc), onClick = onToggleSearch)
            }
            if ((document?.sections?.size ?: 0) > 1 || document?.format == DocumentFormat.MARKDOWN) {
                MBrowserIconButton(
                    icon = MBrowserIcons.Book,
                    contentDescription = stringResource(R.string.doc_nav_and_notes),
                    onClick = onOpenContents,
                )
            }
            if (document != null) {
                MBrowserIconButton(MBrowserIcons.Share, stringResource(R.string.book_share_file), onClick = onShare)
                MBrowserIconButton(MBrowserIcons.More, stringResource(R.string.pdf_file_menu), onClick = onOpenDocMenu)
            }
        })
    }
}

@Composable
internal fun LocalDocumentTranslationBar(
    isTranslating: Boolean,
    showTranslation: Boolean,
    hasTranslatedFile: Boolean,
    hasTranslatedDocument: Boolean,
    hasUnsaved: Boolean,
    translationUsesMlKit: Boolean,
    onPrimaryClick: () -> Unit,
    onSaveTranslatedCopy: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val label = stringResource(
            when {
                isTranslating -> R.string.tr_stop_translation
                showTranslation -> R.string.dock_original
                hasTranslatedFile -> R.string.tr_sheet_title
                else -> R.string.doc_translate_document
            },
        )
        MBrowserTextButton(label, onClick = onPrimaryClick, enabled = !hasUnsaved)
        if (hasTranslatedDocument) {
            MBrowserTextButton(stringResource(R.string.doc_save_copy), onClick = onSaveTranslatedCopy)
        }
    }
    if (showTranslation && translationUsesMlKit) {
        GoogleTranslationAttribution(Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

@Composable
internal fun LocalDocumentSearchBar(
    doc: LocalDocument?,
    isBookDoc: Boolean,
    index: Int,
    search: String,
    draftText: String,
    onSearchChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onJumpToBookMatch: (Int, Int) -> Unit,
) {
    val c = MBrowserColors
    val bookMatches = remember(doc, search) {
        if (!isBookDoc || search.isBlank() || doc == null) emptyList()
        else collectBookSearchMatches(doc, search.trim())
    }
    val searchable = if (doc?.sourceText != null) draftText else doc?.sections?.getOrNull(index)?.let { section ->
        section.text.ifBlank { section.rows.joinToString("\n") { it.joinToString("\t") } }
    }.orEmpty()
    val matchCount = remember(searchable, search) {
        if (search.isBlank()) 0 else Regex(Regex.escape(search), RegexOption.IGNORE_CASE).findAll(searchable).count()
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        MBrowserTextField(
            value = search,
            label = stringResource(if (isBookDoc) R.string.doc_search_book else R.string.doc_search_in_doc_title),
            onValueChange = onSearchChange,
            modifier = Modifier.testTag(MBrowserTestTags.LOCAL_DOC_SEARCH_FIELD),
        )
        if (isBookDoc || search.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when {
                        search.isBlank() -> stringResource(R.string.doc_enter_word_or_phrase)
                        isBookDoc -> stringResource(R.string.doc_snippets_found, bookMatches.size)
                        else -> stringResource(R.string.ed_matches_count, matchCount)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                if (isBookDoc) {
                    MBrowserTextButton(stringResource(R.string.common_close), onClick = onCloseSearch)
                }
            }
        }
        val hasBookMatches = isBookDoc && doc != null && bookMatches.isNotEmpty()
        if (search.isNotBlank() && hasBookMatches) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(bookMatches) { _, (sIdx, pIdx, snippet) ->
                    val fallbackSec = stringResource(R.string.nar_chapter_n, sIdx + 1)
                    val secTitle = doc.sections.getOrNull(sIdx)?.title?.ifBlank { fallbackSec } ?: fallbackSec
                    RuleListRow(
                        title = secTitle,
                        detail = snippet,
                        active = sIdx == index,
                        onClick = { onJumpToBookMatch(sIdx, pIdx) },
                    )
                }
            }
        }
    }
    HorizontalDivider(color = c.divider)
}

private fun collectBookSearchMatches(doc: LocalDocument, query: String): List<Triple<Int, Int, String>> {
    val out = mutableListOf<Triple<Int, Int, String>>()
    for ((sIdx, sec) in doc.sections.withIndex()) {
        val paras = if (sec.paragraphs.isNotEmpty()) {
            sec.paragraphs.map { it.text }
        } else {
            sec.text.split(Regex("""\n\s*\n"""))
        }
        for ((pIdx, pText) in paras.withIndex()) {
            val hitIdx = pText.indexOf(query, ignoreCase = true)
            if (hitIdx >= 0) {
                val from = (hitIdx - SNIPPET_BEFORE_CHARS).coerceAtLeast(0)
                val to = (hitIdx + query.length + SNIPPET_AFTER_CHARS).coerceAtMost(pText.length)
                val snippet = (if (from > 0) "…" else "") +
                    pText.substring(from, to).replace('\n', ' ') +
                    (if (to < pText.length) "…" else "")
                out.add(Triple(sIdx, pIdx, snippet))
                if (out.size >= MAX_BOOK_SEARCH_MATCHES) return out
            }
        }
    }
    return out
}

@Composable
internal fun LocalDocumentBottomBar(
    doc: LocalDocument,
    isBookDoc: Boolean,
    index: Int,
    count: Int,
    editMode: Boolean,
    chromeVisible: Boolean,
    chromeAnimMs: Int,
    bookReadingMode: BookReadingMode,
    bookProgressFraction: Float,
    colorFilter: ReaderColorFilter,
    isEditableFormat: Boolean,
    hasUnsaved: Boolean,
    readerFontSizeSp: Int,
    onPageChange: (Int) -> Unit,
    onOpenBookContents: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onToggleEditMode: () -> Unit,
    onChangeReaderFontSize: (Int) -> Unit,
    onSave: () -> Unit,
    onSaveCopy: () -> Unit,
    onExportPdf: () -> Unit,
) {
    val c = MBrowserColors
    if (isBookDoc) {
        val activeSecTitle = doc.sections.getOrNull(index)?.title
            ?.ifBlank { stringResource(R.string.nar_chapter_n, index + 1) }.orEmpty()
        val fraction = bookProgressFraction.coerceIn(0f, 1f)
        val pct = (fraction * PERCENT_SCALE).roundToInt().coerceIn(0, MAX_PERCENT)
        AnimatedVisibility(
            visible = chromeVisible || editMode,
            enter = expandVertically(tween(chromeAnimMs)) + fadeIn(tween(chromeAnimMs)),
            exit = shrinkVertically(tween(chromeAnimMs)) + fadeOut(tween(chromeAnimMs)),
        ) {
            Column(modifier = Modifier.fillMaxWidth().background(c.surface)) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = c.accent,
                    trackColor = c.divider,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenBookContents)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (bookReadingMode == BookReadingMode.BY_CHAPTER && count > 1) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.ChevronLeft,
                            contentDescription = stringResource(R.string.doc_prev_chapter),
                            enabled = index > 0,
                            onClick = { onPageChange(index - 1) },
                        )
                    }
                    Text(
                        text = activeSecTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    Text(
                        text = if (bookReadingMode == BookReadingMode.BY_CHAPTER && count > 1) {
                            "${index + 1}/$count · $pct%"
                        } else {
                            "$pct%"
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = c.accent,
                    )
                    if (bookReadingMode == BookReadingMode.BY_CHAPTER && count > 1) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Next,
                            contentDescription = stringResource(R.string.doc_next_chapter),
                            enabled = index + 1 < count,
                            onClick = { onPageChange(index + 1) },
                        )
                    }
                }
            }
        }
    } else {
        HorizontalDivider(color = c.divider)
        MBrowserActionsRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (count > 1) {
                MBrowserTextButton(stringResource(R.string.common_back), enabled = index > 0, onClick = { onPageChange(index - 1) })
                Text("${index + 1} / $count", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                MBrowserTextButton(
                    stringResource(R.string.comic_forward_btn),
                    enabled = index + 1 < count,
                    onClick = { onPageChange(index + 1) },
                )
            }
            if (!editMode) {
                MBrowserTextButton(
                    if (colorFilter == ReaderColorFilter.ORIGINAL) stringResource(R.string.pdf_filter) else colorFilter.label,
                    onClick = onOpenFilterSheet,
                )
                MBrowserTextButton(stringResource(R.string.pdf_fullscreen_short), onClick = onEnterFullscreen)
            }
            if (isEditableFormat && doc.format != DocumentFormat.SPREADSHEET) {
                MBrowserTextButton(
                    stringResource(if (editMode) R.string.doc_view_mode else R.string.doc_edit_mode),
                    onClick = onToggleEditMode,
                )
            }
            val textReaderFormats = setOf(
                DocumentFormat.MARKDOWN,
                DocumentFormat.PLAIN_TEXT,
                DocumentFormat.CODE,
                DocumentFormat.JSON,
            )
            if (!editMode && doc.format in textReaderFormats) {
                MBrowserTextButton("A−", enabled = readerFontSizeSp > 12, onClick = { onChangeReaderFontSize(readerFontSizeSp - 1) })
                MBrowserTextButton("A+", enabled = readerFontSizeSp < 24, onClick = { onChangeReaderFontSize(readerFontSizeSp + 1) })
            }
            if (isEditableFormat && (hasUnsaved || editMode)) {
                MBrowserPrimaryButton(stringResource(R.string.common_save), onClick = onSave)
            }
            MBrowserSecondaryButton(stringResource(R.string.doc_copy_short), onClick = onSaveCopy)
            MBrowserTextButton(stringResource(R.string.doc_to_pdf_short), onClick = onExportPdf)
        }
    }
}

@Composable
internal fun BoxScope.LocalDocumentFullscreenPill(
    count: Int,
    index: Int,
    colorFilter: ReaderColorFilter,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onExitFullscreen: () -> Unit,
) {
    Surface(
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
        shape = CircleShape,
        color = Color(0xCC181A20),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (count > 1 && index > 0) {
                Text(
                    text = "‹",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onPrevPage).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Row(
                modifier = Modifier.clip(CircleShape).clickable(onClick = onOpenFilterSheet).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(MBrowserIcons.Filter, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text(
                    text = if (colorFilter == ReaderColorFilter.ORIGINAL) stringResource(R.string.pdf_filter) else colorFilter.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
            if (count > 1 && index + 1 < count) {
                Text(
                    text = "›",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onNextPage).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Row(
                modifier = Modifier.clip(CircleShape).clickable(onClick = onExitFullscreen).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(MBrowserIcons.FullscreenExit, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.pdf_exit_fullscreen), style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
        }
    }
}

internal fun highlighted(
    text: String,
    query: String,
    accent: Color,
    accentQuiet: Color,
): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val builder = AnnotatedString.Builder(text)
    val highlight = SpanStyle(background = accentQuiet, color = accent)
    Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(text).forEach { match ->
        builder.addStyle(highlight, match.range.first, match.range.last + 1)
    }
    return builder.toAnnotatedString()
}
