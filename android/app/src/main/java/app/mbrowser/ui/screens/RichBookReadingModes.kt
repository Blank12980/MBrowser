package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.BookParagraphKind
import app.mbrowser.engine.DocumentImage
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.book.BookBookmark
import app.mbrowser.engine.book.BookFeedBuilder
import app.mbrowser.engine.book.BookFeedItem
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.ui.theme.MBrowserExtendedColors
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

private const val SCROLL_DEBOUNCE_MS = 350L

@OptIn(FlowPreview::class)
@Composable
internal fun RichBookContinuousFeed(
    docName: String,
    document: LocalDocument,
    safeIdx: Int,
    c: MBrowserExtendedColors,
    pageInk: Color,
    pageSecondary: Color,
    fontFamily: FontFamily,
    activeFontSizeSp: Int,
    bookState: BookReadingState?,
    notesByPos: Map<Pair<Int, Int>, List<BookNote>>,
    bookmarksByPos: Map<Pair<Int, Int>, BookBookmark>,
    imagesById: Map<String, DocumentImage>,
    imageColorFilter: ColorFilter?,
    searchQuery: String,
    jumpRequest: BookJumpTarget?,
    activeNarrationSectionIdx: Int?,
    activeNarrationParagraphs: IntRange?,
    autoScrollNarration: Boolean,
    showAnnotationExpanded: Boolean,
    onToggleAnnotationExpanded: () -> Unit,
    onConsumedJump: (() -> Unit)?,
    onSectionChange: (Int) -> Unit,
    onVisiblePositionChanged: ((Int, Int) -> Unit)?,
    onSaveBookProgress: ((Int, Int, Int, Float) -> Unit)?,
    onScrollDirectionChanged: ((Boolean) -> Unit)?,
    onToggleChrome: (() -> Unit)?,
    onOpenImage: (DocumentImage) -> Unit,
    onSelectParagraph: (SelectedParagraphTarget) -> Unit,
    onEditNote: (EditingNoteTarget) -> Unit,
    onTapFootnote: (String) -> Unit,
    dictionaryTapMode: Boolean = false,
    onTapWord: ((String) -> Unit)? = null,
) {
    val feedIndex = remember(document) { BookFeedBuilder.build(document) }
    key(docName, bookState?.bookId) {
        val initialFeedIdx = remember {
            if (bookState != null) feedIndex.feedIndexFor(bookState.lastSectionIndex, bookState.lastParagraphIndex)
            else feedIndex.feedIndexFor(safeIdx, 0)
        }
        val initialOffset = remember { bookState?.lastScrollOffsetPx?.coerceAtLeast(0) ?: 0 }
        val listState = rememberLazyListState(
            initialFirstVisibleItemIndex = initialFeedIdx,
            initialFirstVisibleItemScrollOffset = initialOffset,
        )

    LaunchedEffect(jumpRequest?.token) {
        val req = jumpRequest ?: return@LaunchedEffect
        listState.scrollToItem(feedIndex.feedIndexFor(req.sectionIndex, req.paragraphIndex))
        onConsumedJump?.invoke()
    }
    LaunchedEffect(activeNarrationSectionIdx, activeNarrationParagraphs, autoScrollNarration) {
        val secIdx = activeNarrationSectionIdx ?: return@LaunchedEffect
        val range = activeNarrationParagraphs ?: return@LaunchedEffect
        if (!autoScrollNarration) return@LaunchedEffect
        val targetFeedIdx = feedIndex.feedIndexFor(secIdx, range.first)
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == targetFeedIdx }) listState.animateScrollToItem(targetFeedIdx)
    }
    TrackScrollDirectionEffect(listState, onScrollDirectionChanged)
    LaunchedEffect(listState, feedIndex, document) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .debounce(SCROLL_DEBOUNCE_MS)
            .collect { (firstItem, offset) ->
                val pos = feedIndex.positionAt(firstItem, document.sections)
                onVisiblePositionChanged?.invoke(pos.sectionIndex, pos.paragraphIndex)
                onSectionChange(pos.sectionIndex)
                onSaveBookProgress?.invoke(pos.sectionIndex, pos.paragraphIndex, offset, pos.overallProgressFraction)
            }
    }

    val hasFootnotes = document.bookMeta?.footnotes?.isNotEmpty() == true
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 18.dp, bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(
            items = feedIndex.items,
            key = { _, item -> item.key },
            contentType = { _, item ->
                when (item) {
                    is BookFeedItem.CoverHeader -> 0
                    is BookFeedItem.ChapterHeading -> 1
                    is BookFeedItem.ParagraphItem -> if (item.paragraph.kind == BookParagraphKind.IMAGE) 2 else 3
                }
            },
        ) { _, item ->
            when (item) {
                is BookFeedItem.CoverHeader -> BookCoverIntroBlock(
                    meta = item.meta,
                    coverImage = item.meta.coverImageId?.let(imagesById::get),
                    pageInk = pageInk,
                    pageSecondary = pageSecondary,
                    fontFamily = fontFamily,
                    expanded = showAnnotationExpanded,
                    onToggleExpanded = onToggleAnnotationExpanded,
                    onOpenImage = onOpenImage,
                    imageColorFilter = imageColorFilter,
                )
                is BookFeedItem.ChapterHeading -> Column(
                    modifier = Modifier.fillMaxWidth().padding(top = if (item.isFirst) 4.dp else 28.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!item.isFirst) {
                        HorizontalDivider(thickness = 1.dp, color = c.divider)
                        Spacer(Modifier.height(4.dp))
                    }
                    val headingStyle = if (item.level == 0) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
                    Text(
                        text = item.title,
                        style = headingStyle.copy(fontFamily = fontFamily, fontWeight = FontWeight.Bold),
                        color = pageInk,
                    )
                }
                is BookFeedItem.ParagraphItem -> {
                    val secIdx = item.sectionIndex
                    val pIdx = item.paragraphIndex
                    val fallbackSecTitle = stringResource(R.string.nar_chapter_n, secIdx + 1)
                    val secTitle = document.sections.getOrNull(secIdx)?.title?.ifBlank { fallbackSecTitle } ?: fallbackSecTitle
                    val isSpokenChapter = activeNarrationSectionIdx == secIdx && activeNarrationParagraphs != null
                    val isSpoken = isSpokenChapter && pIdx in requireNotNull(activeNarrationParagraphs)
                    RenderBookParagraphItem(
                        para = item.paragraph,
                        paraNotes = notesByPos[secIdx to pIdx].orEmpty(),
                        paraBookmark = bookmarksByPos[secIdx to pIdx],
                        isSpoken = isSpoken,
                        searchQuery = searchQuery,
                        fontFamily = fontFamily,
                        fontSizeSp = activeFontSizeSp,
                        pageInk = pageInk,
                        pageSecondary = pageSecondary,
                        hasFootnotes = hasFootnotes,
                        imagesById = imagesById,
                        imageColorFilter = imageColorFilter,
                        onOpenImage = onOpenImage,
                        onTapParagraph = { onToggleChrome?.invoke() },
                        onLongPressParagraph = { onSelectParagraph(SelectedParagraphTarget(secIdx, secTitle, pIdx, item.paragraph)) },
                        onTapNote = { note -> onEditNote(EditingNoteTarget(note, secIdx, secTitle, pIdx, item.paragraph.text)) },
                        onTapFootnote = onTapFootnote,
                        dictionaryTapMode = dictionaryTapMode,
                        onTapWord = onTapWord,
                    )
                }
            }
        }
    }
    }
}

@OptIn(FlowPreview::class)
@Composable
internal fun RichBookChapterSection(
    docName: String,
    document: LocalDocument,
    activeSection: DocumentSection,
    safeIdx: Int,
    isBook: Boolean,
    readingMode: BookReadingMode,
    c: MBrowserExtendedColors,
    pageInk: Color,
    pageSecondary: Color,
    fontFamily: FontFamily,
    activeFontSizeSp: Int,
    bookState: BookReadingState?,
    notesByPos: Map<Pair<Int, Int>, List<BookNote>>,
    bookmarksByPos: Map<Pair<Int, Int>, BookBookmark>,
    imagesById: Map<String, DocumentImage>,
    imageColorFilter: ColorFilter?,
    searchQuery: String,
    jumpRequest: BookJumpTarget?,
    activeNarrationSectionIdx: Int?,
    activeNarrationParagraphs: IntRange?,
    autoScrollNarration: Boolean,
    showAnnotationExpanded: Boolean,
    onToggleAnnotationExpanded: () -> Unit,
    onConsumedJump: (() -> Unit)?,
    onVisiblePositionChanged: ((Int, Int) -> Unit)?,
    onSaveBookProgress: ((Int, Int, Int, Float) -> Unit)?,
    onScrollDirectionChanged: ((Boolean) -> Unit)?,
    onToggleChrome: (() -> Unit)?,
    onOpenImage: (DocumentImage) -> Unit,
    onSelectParagraph: (SelectedParagraphTarget) -> Unit,
    onEditNote: (EditingNoteTarget) -> Unit,
    onTapFootnote: (String) -> Unit,
    dictionaryTapMode: Boolean = false,
    onTapWord: ((String) -> Unit)? = null,
) {
    val paragraphs = remember(activeSection) {
        if (activeSection.paragraphs.isNotEmpty()) activeSection.paragraphs
        else activeSection.text.split(Regex("""\n\s*\n""")).map { it.trim() }.filter { it.isNotEmpty() }.map { BookParagraph(it) }
    }
    val meta = document.bookMeta
    val hasCoverMeta = meta != null && (
        meta.title.isNotBlank() || meta.authors.isNotEmpty() || meta.coverImageId != null || meta.annotation.isNotBlank()
        )
    val hasBookCoverHeader = isBook && safeIdx == 0 && hasCoverMeta
    val hasTitleItem = activeSection.title.isNotBlank()
    val headerItemsCount = (if (hasBookCoverHeader) 1 else 0) + (if (hasTitleItem) 1 else 0)
    key(docName, safeIdx, bookState?.bookId, readingMode) {
        val initialItemIdx = remember {
            val savedSection = bookState?.lastSectionIndex == safeIdx
            if (savedSection && (bookState?.lastParagraphIndex ?: 0) > 0) {
                (headerItemsCount + (bookState?.lastParagraphIndex ?: 0)).coerceAtLeast(0)
            } else 0
        }
        val initialItemOffset = remember {
            if (bookState != null && bookState.lastSectionIndex == safeIdx) bookState.lastScrollOffsetPx.coerceAtLeast(0) else 0
        }
        val listState = rememberLazyListState(
            initialFirstVisibleItemIndex = initialItemIdx,
            initialFirstVisibleItemScrollOffset = initialItemOffset,
        )

    LaunchedEffect(jumpRequest?.token, safeIdx) {
        val req = jumpRequest ?: return@LaunchedEffect
        if (req.sectionIndex == safeIdx) {
            val maxIdx = (headerItemsCount + paragraphs.size - 1).coerceAtLeast(0)
            listState.scrollToItem((headerItemsCount + req.paragraphIndex).coerceIn(0, maxIdx))
            onConsumedJump?.invoke()
        }
    }
    LaunchedEffect(activeNarrationSectionIdx, activeNarrationParagraphs, autoScrollNarration, safeIdx) {
        val range = activeNarrationParagraphs ?: return@LaunchedEffect
        val wrongSection = activeNarrationSectionIdx != null && activeNarrationSectionIdx != safeIdx
        if (!autoScrollNarration || wrongSection) return@LaunchedEffect
        val itemIdx = (headerItemsCount + range.first).coerceIn(0, (headerItemsCount + paragraphs.size - 1).coerceAtLeast(0))
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == itemIdx }) listState.animateScrollToItem(itemIdx)
    }
    if (isBook) TrackScrollDirectionEffect(listState, onScrollDirectionChanged)
    LaunchedEffect(listState, safeIdx, document) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .debounce(SCROLL_DEBOUNCE_MS)
            .collect { (firstItem, offset) ->
                val visiblePara = (firstItem - headerItemsCount).coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
                onVisiblePositionChanged?.invoke(safeIdx, visiblePara)
                val totalChars = (document.bookMeta?.totalChars ?: document.sections.sumOf { it.charCount }).coerceAtLeast(1)
                val paraFrac = if (paragraphs.isEmpty()) 1f else (visiblePara.toFloat() / paragraphs.size.coerceAtLeast(1))
                val secOffset = activeSection.charOffsetStart + (activeSection.charCount * paraFrac)
                val overall = (secOffset / totalChars.toFloat()).coerceIn(0f, 1f)
                onSaveBookProgress?.invoke(safeIdx, visiblePara, offset, overall)
            }
    }

    val fallbackSecTitle = stringResource(R.string.nar_chapter_n, safeIdx + 1)
    val secTitle = activeSection.title.ifBlank { fallbackSecTitle }
    val hasFootnotes = meta?.footnotes?.isNotEmpty() == true
    val listContent: @Composable () -> Unit = {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (hasBookCoverHeader && meta != null) {
                item(key = "book-cover-header") {
                    BookCoverIntroBlock(
                        meta = meta,
                        coverImage = meta.coverImageId?.let(imagesById::get),
                        pageInk = pageInk,
                        pageSecondary = pageSecondary,
                        fontFamily = fontFamily,
                        expanded = showAnnotationExpanded,
                        onToggleExpanded = onToggleAnnotationExpanded,
                        onOpenImage = onOpenImage,
                        imageColorFilter = imageColorFilter,
                    )
                }
            }
            if (hasTitleItem) {
                item(key = "sec-title-$safeIdx") {
                    Text(
                        text = activeSection.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = fontFamily, fontWeight = FontWeight.Bold),
                        color = pageInk,
                    )
                    HorizontalDivider(thickness = 1.dp, color = c.divider, modifier = Modifier.padding(top = 6.dp))
                }
            }
            itemsIndexed(paragraphs, key = { pIdx, _ -> "p-$safeIdx-$pIdx" }) { pIdx, para ->
                val sectionMatches = activeNarrationSectionIdx == null || activeNarrationSectionIdx == safeIdx
                val isSpoken = sectionMatches && activeNarrationParagraphs != null && pIdx in activeNarrationParagraphs
                RenderBookParagraphItem(
                    para = para,
                    paraNotes = notesByPos[safeIdx to pIdx].orEmpty(),
                    paraBookmark = bookmarksByPos[safeIdx to pIdx],
                    isSpoken = isSpoken,
                    searchQuery = searchQuery,
                    fontFamily = fontFamily,
                    fontSizeSp = activeFontSizeSp,
                    pageInk = pageInk,
                    pageSecondary = pageSecondary,
                    hasFootnotes = hasFootnotes,
                    imagesById = imagesById,
                    imageColorFilter = imageColorFilter,
                    onOpenImage = onOpenImage,
                    onTapParagraph = { if (isBook) onToggleChrome?.invoke() },
                    onLongPressParagraph = { if (isBook) onSelectParagraph(SelectedParagraphTarget(safeIdx, secTitle, pIdx, para)) },
                    onTapNote = { note -> onEditNote(EditingNoteTarget(note, safeIdx, secTitle, pIdx, para.text)) },
                    onTapFootnote = onTapFootnote,
                    dictionaryTapMode = dictionaryTapMode,
                    onTapWord = onTapWord,
                )
            }
            if (document.images.isNotEmpty() && safeIdx == 0 && !isBook) {
                item { EmbeddedImagesStrip(document.images, pageSecondary, onOpenImage, imageColorFilter) }
            }
        }
    }
    if (isBook) Box(modifier = Modifier.fillMaxSize()) { listContent() }
    else SelectionContainer(modifier = Modifier.fillMaxSize()) { listContent() }
    }
}
