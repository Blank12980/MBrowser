@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.screens

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.engine.BookMetadata
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.BookParagraphKind
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentImage
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.book.BookBookmark
import app.mbrowser.engine.book.BookFeedBuilder
import app.mbrowser.engine.book.BookFeedItem
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookNoteColor
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal enum class BookReaderTheme(val label: String, val bg: Color, val ink: Color, val secondary: Color) {
    SYSTEM("Обычная", Color.Transparent, Color.Unspecified, Color.Unspecified),
    SEPIA("Сепия", Color(0xFFF4ECD8), Color(0xFF3E3022), Color(0xFF6B5842)),
    NIGHT("Ночь", Color(0xFF13151A), Color(0xFFE4E6EB), Color(0xFF9EA5B5)),
}

internal data class BookJumpTarget(
    val sectionIndex: Int,
    val paragraphIndex: Int = 0,
    val token: Long = System.nanoTime(),
)

private data class SelectedParagraphTarget(
    val sectionIndex: Int,
    val sectionTitle: String,
    val paragraphIndex: Int,
    val paragraph: BookParagraph,
)

private data class EditingNoteTarget(
    val existingNote: BookNote?,
    val sectionIndex: Int,
    val sectionTitle: String,
    val paragraphIndex: Int,
    val quote: String,
)

@OptIn(FlowPreview::class)
@Composable
internal fun RichBookAndOfficeViewer(
    docName: String,
    document: LocalDocument,
    currentSectionIdx: Int,
    onSectionChange: (Int) -> Unit,
    editMode: Boolean,
    editableSections: List<DocumentSection>,
    onEditableSectionsChange: (List<DocumentSection>) -> Unit,
    onOpenImage: (DocumentImage) -> Unit,
    modifier: Modifier = Modifier,
    colorFilter: ReaderColorFilter = ReaderColorFilter.ORIGINAL,
    fullscreen: Boolean = false,
    readingMode: BookReadingMode = BookReadingMode.CONTINUOUS_FEED,
    readerTheme: BookReaderTheme = BookReaderTheme.SYSTEM,
    fontSizeSp: Int = 18,
    serifFont: Boolean = true,
    bookState: BookReadingState? = null,
    onSaveBookProgress: ((sectionIdx: Int, paraIdx: Int, scrollOffsetPx: Int, overallFraction: Float) -> Unit)? = null,
    onVisiblePositionChanged: ((sectionIdx: Int, paraIdx: Int) -> Unit)? = null,
    onAddOrUpdateNote: ((
        existingId: String?,
        sectionIdx: Int,
        sectionTitle: String,
        paraIdx: Int,
        quote: String,
        noteText: String,
        colorTag: String,
    ) -> Unit)? = null,
    onDeleteNote: ((String) -> Unit)? = null,
    onToggleBookmark: ((sectionIdx: Int, sectionTitle: String, paraIdx: Int, excerpt: String) -> Unit)? = null,
    onNarrateFromPosition: ((sectionIdx: Int, paraIdx: Int) -> Unit)? = null,
    onTranslateSnippet: (suspend (String) -> Result<String>)? = null,
    onAskAi: ((String) -> Unit)? = null,
    searchQuery: String = "",
    jumpRequest: BookJumpTarget? = null,
    onConsumedJump: (() -> Unit)? = null,
    activeNarrationSectionIdx: Int? = null,
    activeNarrationParagraphs: IntRange? = null,
    autoScrollNarration: Boolean = true,
    onToggleChrome: (() -> Unit)? = null,
    onScrollDirectionChanged: ((scrollingDown: Boolean) -> Unit)? = null,
) {
    val baseColors = MBrowserColors
    val c = remember(baseColors, colorFilter) { colorFilter.applyToPalette(baseColors) }
    val imageColorFilter = remember(colorFilter) { colorFilter.toComposeColorFilter() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("mbrowser_book_prefs", Context.MODE_PRIVATE) }
    val isBook = document.format == DocumentFormat.BOOK

    // For non-book documents (WORD_DOC), keep local typography strip state
    var wordTheme by remember { mutableStateOf(BookReaderTheme.SYSTEM) }
    var wordFontSizeSp by remember { mutableIntStateOf(prefs.getInt("font_sp", 16).coerceIn(13, 26)) }
    var wordSerifFont by remember { mutableStateOf(prefs.getBoolean("serif", false)) }

    val activeTheme = if (isBook) readerTheme else wordTheme
    val activeFontSizeSp = if (isBook) fontSizeSp else wordFontSizeSp
    val activeSerifFont = if (isBook) serifFont else wordSerifFont

    if (bookState == null && !isBook) {
        LaunchedEffect(docName, document.sections.size) {
            val savedIdx = prefs.getInt("pos_$docName", -1)
            if (savedIdx in document.sections.indices && currentSectionIdx == 0) {
                onSectionChange(savedIdx)
            }
        }
        LaunchedEffect(docName, currentSectionIdx) {
            prefs.edit().putInt("pos_$docName", currentSectionIdx).apply()
        }
    }

    val safeIdx = currentSectionIdx.coerceIn(0, (document.sections.size - 1).coerceAtLeast(0))
    val activeSection = document.sections.getOrElse(safeIdx) { DocumentSection("") }

    val useThemeColors = colorFilter != ReaderColorFilter.ORIGINAL || activeTheme == BookReaderTheme.SYSTEM
    val pageBg = if (useThemeColors) c.canvas else activeTheme.bg
    val pageInk = if (useThemeColors) c.ink else activeTheme.ink
    val pageSecondary = if (useThemeColors) c.inkSecondary else activeTheme.secondary
    val fontFamily = if (activeSerifFont) FontFamily.Serif else FontFamily.SansSerif

    var selectedParaInfo by remember { mutableStateOf<SelectedParagraphTarget?>(null) }
    var editingNoteTarget by remember { mutableStateOf<EditingNoteTarget?>(null) }
    var activeFootnoteId by remember { mutableStateOf<String?>(null) }
    var showAnnotationExpanded by remember(docName) { mutableStateOf(false) }

    val notesByPos = remember(bookState?.notes) {
        bookState?.notes?.groupBy { it.sectionIndex to it.paragraphIndex }.orEmpty()
    }
    val bookmarksByPos = remember(bookState?.bookmarks) {
        bookState?.bookmarks?.associateBy { it.sectionIndex to it.paragraphIndex }.orEmpty()
    }
    val imagesById = remember(document.images) {
        document.images.associateBy { it.id }
    }

    Column(modifier = modifier.fillMaxSize().background(pageBg)) {
        // Keep compact strip ONLY for non-book Word docs; books keep the canvas calm & decluttered
        val showWordReaderStrip = !isBook && !fullscreen && !editMode
        if (showWordReaderStrip && document.format != DocumentFormat.PRESENTATION) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surfaceQuiet)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BookReaderTheme.entries.forEach { t ->
                    OfficeChip(t.label, active = wordTheme == t) { wordTheme = t }
                }
                OfficeChip(if (wordSerifFont) "Шрифт: Serif" else "Шрифт: Sans", active = wordSerifFont) {
                    wordSerifFont = !wordSerifFont
                    prefs.edit().putBoolean("serif", wordSerifFont).apply()
                }
                OfficeChip("A−", active = false) {
                    wordFontSizeSp = (wordFontSizeSp - 1).coerceAtLeast(13)
                    prefs.edit().putInt("font_sp", wordFontSizeSp).apply()
                }
                OfficeChip("${wordFontSizeSp}sp", active = false) { }
                OfficeChip("A+", active = false) {
                    wordFontSizeSp = (wordFontSizeSp + 1).coerceAtMost(26)
                    prefs.edit().putInt("font_sp", wordFontSizeSp).apply()
                }
            }
        }

        if (editMode) {
            val isPres = document.format == DocumentFormat.PRESENTATION
            val edIdx = safeIdx.coerceIn(0, (editableSections.size - 1).coerceAtLeast(0))
            val cur = editableSections.getOrElse(edIdx) { DocumentSection(if (isPres) "Слайд 1" else "Раздел 1", "") }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    editableSections.forEachIndexed { idx, _ ->
                        OfficeChip(
                            label = if (isPres) "Слайд ${idx + 1}" else "Раздел ${idx + 1}",
                            active = idx == edIdx,
                        ) { onSectionChange(idx) }
                    }
                    OfficeChip(if (isPres) "+ Слайд" else "+ Раздел", active = false) {
                        val next = editableSections + DocumentSection(
                            if (isPres) "Слайд ${editableSections.size + 1}" else "Новый раздел",
                            "",
                        )
                        onEditableSectionsChange(next)
                        onSectionChange(next.lastIndex)
                    }
                    if (editableSections.size > 1) {
                        OfficeChip("Удалить", active = false) {
                            val next = editableSections.toMutableList().apply { removeAt(edIdx) }
                            onEditableSectionsChange(next)
                            onSectionChange(edIdx.coerceIn(0, next.lastIndex))
                        }
                    }
                }
                OutlinedTextField(
                    value = cur.title,
                    onValueChange = { newTitle ->
                        val next = editableSections.toMutableList()
                        next[edIdx] = cur.copy(title = newTitle)
                        onEditableSectionsChange(next)
                    },
                    label = { Text(if (isPres) "Заголовок слайда" else "Заголовок раздела") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cur.text,
                    onValueChange = { newText ->
                        val next = editableSections.toMutableList()
                        next[edIdx] = cur.copy(text = newText)
                        onEditableSectionsChange(next)
                    },
                    label = { Text(if (isPres) "Текст слайда" else "Содержимое раздела") },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        } else if (document.format == DocumentFormat.PRESENTATION) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                document.sections.forEachIndexed { idx, slide ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = if (idx == safeIdx) 2.dp else 1.dp,
                                color = if (idx == safeIdx) c.accent else c.divider,
                                shape = RoundedCornerShape(16.dp),
                            )
                            .clickable { onSectionChange(idx) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surface),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = slide.title.ifBlank { "Слайд ${idx + 1}" },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = c.ink,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${idx + 1}/${document.sections.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.inkSecondary,
                                )
                            }
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                            Box(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                                SelectionContainer {
                                    Text(
                                        text = slide.text,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
                                        color = c.ink,
                                    )
                                }
                            }
                        }
                    }
                }
                if (document.images.isNotEmpty()) {
                    EmbeddedImagesStrip(document.images, c.inkSecondary, onOpenImage, imageColorFilter)
                }
            }
        } else if (isBook && readingMode == BookReadingMode.CONTINUOUS_FEED) {
            // Infinite Continuous Reading Feed
            val feedIndex = remember(document) { BookFeedBuilder.build(document) }
            val initialFeedIdx = remember(docName, bookState?.bookId, readingMode) {
                if (bookState != null) feedIndex.feedIndexFor(bookState.lastSectionIndex, bookState.lastParagraphIndex)
                else feedIndex.feedIndexFor(safeIdx, 0)
            }
            val initialOffset = remember(docName, bookState?.bookId, readingMode) {
                bookState?.lastScrollOffsetPx?.coerceAtLeast(0) ?: 0
            }
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = initialFeedIdx,
                initialFirstVisibleItemScrollOffset = initialOffset,
            )

            LaunchedEffect(jumpRequest?.token) {
                val req = jumpRequest ?: return@LaunchedEffect
                val targetFeedIdx = feedIndex.feedIndexFor(req.sectionIndex, req.paragraphIndex)
                listState.scrollToItem(targetFeedIdx)
                onConsumedJump?.invoke()
            }

            LaunchedEffect(activeNarrationSectionIdx, activeNarrationParagraphs, autoScrollNarration) {
                val secIdx = activeNarrationSectionIdx ?: return@LaunchedEffect
                val range = activeNarrationParagraphs ?: return@LaunchedEffect
                if (!autoScrollNarration) return@LaunchedEffect
                val targetFeedIdx = feedIndex.feedIndexFor(secIdx, range.first)
                val alreadyVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == targetFeedIdx }
                if (!alreadyVisible) {
                    listState.animateScrollToItem(targetFeedIdx)
                }
            }

            TrackScrollDirectionEffect(listState, onScrollDirectionChanged)

            LaunchedEffect(listState, feedIndex, document) {
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                    .distinctUntilChanged()
                    .debounce(350L)
                    .collect { (firstItem, offset) ->
                        val pos = feedIndex.positionAt(firstItem, document.sections)
                        onVisiblePositionChanged?.invoke(pos.sectionIndex, pos.paragraphIndex)
                        onSectionChange(pos.sectionIndex)
                        onSaveBookProgress?.invoke(pos.sectionIndex, pos.paragraphIndex, offset, pos.overallProgressFraction)
                    }
            }

            val meta = document.bookMeta
            val hasFootnotes = meta?.footnotes?.isNotEmpty() == true

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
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
                        is BookFeedItem.CoverHeader -> {
                            BookCoverIntroBlock(
                                meta = item.meta,
                                coverImage = item.meta.coverImageId?.let(imagesById::get),
                                pageInk = pageInk,
                                pageSecondary = pageSecondary,
                                fontFamily = fontFamily,
                                expanded = showAnnotationExpanded,
                                onToggleExpanded = { showAnnotationExpanded = !showAnnotationExpanded },
                                onOpenImage = onOpenImage,
                                imageColorFilter = imageColorFilter,
                            )
                        }
                        is BookFeedItem.ChapterHeading -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = if (item.isFirst) 4.dp else 28.dp, bottom = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (!item.isFirst) {
                                    HorizontalDivider(thickness = 1.dp, color = c.divider)
                                    Spacer(Modifier.height(4.dp))
                                }
                                val headingStyle =
                                    if (item.level == 0) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
                                Text(
                                    text = item.title,
                                    style = headingStyle.copy(fontFamily = fontFamily, fontWeight = FontWeight.Bold),
                                    color = pageInk,
                                )
                            }
                        }
                        is BookFeedItem.ParagraphItem -> {
                            val secIdx = item.sectionIndex
                            val pIdx = item.paragraphIndex
                            val para = item.paragraph
                            val secTitle = document.sections.getOrNull(secIdx)?.title?.ifBlank { "Глава ${secIdx + 1}" }
                                ?: "Глава ${secIdx + 1}"
                            val isSpoken = activeNarrationSectionIdx == secIdx &&
                                activeNarrationParagraphs != null &&
                                pIdx in activeNarrationParagraphs

                            RenderBookParagraphItem(
                                para = para,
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
                                onLongPressParagraph = {
                                    selectedParaInfo = SelectedParagraphTarget(secIdx, secTitle, pIdx, para)
                                },
                                onTapNote = { note ->
                                    editingNoteTarget = EditingNoteTarget(note, secIdx, secTitle, pIdx, para.text)
                                },
                                onTapFootnote = { fnId -> activeFootnoteId = fnId },
                            )
                        }
                    }
                }
            }
        } else {
            // Chapter-by-chapter Book Mode OR Non-Book DOCX Reading View
            val paragraphs = remember(activeSection) {
                if (activeSection.paragraphs.isNotEmpty()) {
                    activeSection.paragraphs
                } else {
                    activeSection.text.split(Regex("""\n\s*\n"""))
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .map { BookParagraph(it) }
                }
            }

            val meta = document.bookMeta
            val hasBookCoverHeader = isBook && safeIdx == 0 && meta != null && (
                meta.title.isNotBlank() ||
                    meta.authors.isNotEmpty() ||
                    meta.coverImageId != null ||
                    meta.annotation.isNotBlank()
                )
            val hasTitleItem = activeSection.title.isNotBlank()
            val headerItemsCount = (if (hasBookCoverHeader) 1 else 0) + (if (hasTitleItem) 1 else 0)

            val initialItemIdx = remember(docName, safeIdx, bookState?.bookId, readingMode) {
                if (bookState != null && bookState.lastSectionIndex == safeIdx && bookState.lastParagraphIndex > 0) {
                    (headerItemsCount + bookState.lastParagraphIndex).coerceAtLeast(0)
                } else 0
            }
            val initialItemOffset = remember(docName, safeIdx, bookState?.bookId, readingMode) {
                if (bookState != null && bookState.lastSectionIndex == safeIdx) bookState.lastScrollOffsetPx.coerceAtLeast(0)
                else 0
            }
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = initialItemIdx,
                initialFirstVisibleItemScrollOffset = initialItemOffset,
            )

            LaunchedEffect(jumpRequest?.token, safeIdx) {
                val req = jumpRequest ?: return@LaunchedEffect
                if (req.sectionIndex == safeIdx) {
                    val itemIdx = (headerItemsCount + req.paragraphIndex)
                        .coerceIn(0, (headerItemsCount + paragraphs.size - 1).coerceAtLeast(0))
                    listState.scrollToItem(itemIdx)
                    onConsumedJump?.invoke()
                }
            }

            LaunchedEffect(activeNarrationSectionIdx, activeNarrationParagraphs, autoScrollNarration, safeIdx) {
                val range = activeNarrationParagraphs ?: return@LaunchedEffect
                if (!autoScrollNarration || (activeNarrationSectionIdx != null && activeNarrationSectionIdx != safeIdx)) {
                    return@LaunchedEffect
                }
                val itemIdx = (headerItemsCount + range.first).coerceIn(0, (headerItemsCount + paragraphs.size - 1).coerceAtLeast(0))
                val alreadyVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == itemIdx }
                if (!alreadyVisible) {
                    listState.animateScrollToItem(itemIdx)
                }
            }

            if (isBook) {
                TrackScrollDirectionEffect(listState, onScrollDirectionChanged)
            }

            LaunchedEffect(listState, safeIdx, document) {
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                    .distinctUntilChanged()
                    .debounce(350L)
                    .collect { (firstItem, offset) ->
                        val visiblePara = (firstItem - headerItemsCount).coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))
                        onVisiblePositionChanged?.invoke(safeIdx, visiblePara)
                        val totalChars = (document.bookMeta?.totalChars ?: document.sections.sumOf { it.charCount }).coerceAtLeast(1)
                        val secStart = activeSection.charOffsetStart
                        val secLen = activeSection.charCount
                        val paraFrac = if (paragraphs.isEmpty()) 1f else (visiblePara.toFloat() / paragraphs.size.coerceAtLeast(1))
                        val overall = ((secStart + (secLen * paraFrac)) / totalChars.toFloat()).coerceIn(0f, 1f)
                        onSaveBookProgress?.invoke(safeIdx, visiblePara, offset, overall)
                    }
            }

            val secTitle = activeSection.title.ifBlank { "Глава ${safeIdx + 1}" }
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
                                onToggleExpanded = { showAnnotationExpanded = !showAnnotationExpanded },
                                onOpenImage = onOpenImage,
                                imageColorFilter = imageColorFilter,
                            )
                        }
                    }

                    if (hasTitleItem) {
                        item(key = "sec-title-$safeIdx") {
                            Text(
                                text = activeSection.title,
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = fontFamily,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = pageInk,
                            )
                            HorizontalDivider(thickness = 1.dp, color = c.divider, modifier = Modifier.padding(top = 6.dp))
                        }
                    }

                    itemsIndexed(paragraphs, key = { pIdx, _ -> "p-$safeIdx-$pIdx" }) { pIdx, para ->
                        val isSpoken = (activeNarrationSectionIdx == null || activeNarrationSectionIdx == safeIdx) &&
                            activeNarrationParagraphs != null &&
                            pIdx in activeNarrationParagraphs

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
                            onTapParagraph = {
                                if (isBook) onToggleChrome?.invoke()
                            },
                            onLongPressParagraph = {
                                if (isBook) {
                                    selectedParaInfo = SelectedParagraphTarget(safeIdx, secTitle, pIdx, para)
                                }
                            },
                            onTapNote = { note ->
                                editingNoteTarget = EditingNoteTarget(note, safeIdx, secTitle, pIdx, para.text)
                            },
                            onTapFootnote = { fnId -> activeFootnoteId = fnId },
                        )
                    }

                    if (document.images.isNotEmpty() && safeIdx == 0 && !isBook) {
                        item {
                            EmbeddedImagesStrip(document.images, pageSecondary, onOpenImage, imageColorFilter)
                        }
                    }
                }
            }

            if (isBook) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) { listContent() }
            } else {
                SelectionContainer(modifier = Modifier.weight(1f).fillMaxWidth()) { listContent() }
            }
        }
    }

    // Long-press paragraph action sheet
    selectedParaInfo?.let { target ->
        val existingBookmark = bookState?.bookmarks?.firstOrNull {
            it.sectionIndex == target.sectionIndex && it.paragraphIndex == target.paragraphIndex
        }
        val existingNotes = bookState?.notes?.filter {
            it.sectionIndex == target.sectionIndex && it.paragraphIndex == target.paragraphIndex
        }.orEmpty()

        var translating by remember(target) { mutableStateOf(false) }
        var translatedText by remember(target) { mutableStateOf<String?>(null) }
        var translateError by remember(target) { mutableStateOf<String?>(null) }

        MBrowserBottomSheet(
            title = "Действия с абзацем",
            onDismiss = { selectedParaInfo = null },
        ) {
            SelectionContainer {
                Text(
                    text = target.paragraph.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (existingNotes.isNotEmpty()) {
                existingNotes.forEach { n ->
                    StatusBox(
                        title = "Заметка (${BookNoteColor.fromWire(n.colorTag).label})",
                        detail = n.noteText,
                        tone = when (BookNoteColor.fromWire(n.colorTag)) {
                            BookNoteColor.WARNING -> SemanticTone.WARNING
                            BookNoteColor.POSITIVE -> SemanticTone.POSITIVE
                            else -> SemanticTone.NEUTRAL
                        },
                    )
                }
            }
            if (translating) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
            }
            translatedText?.let { tr ->
                StatusBox(title = "Перевод", detail = tr, tone = SemanticTone.POSITIVE)
            }
            translateError?.let { err ->
                StatusBox(title = "Ошибка перевода", detail = err, tone = SemanticTone.ERROR)
            }

            MBrowserRuleList {
                if (onAddOrUpdateNote != null) {
                    RuleListRow(
                        title = if (existingNotes.isNotEmpty()) "Добавить ещё заметку" else "Добавить заметку",
                        leadingIcon = MBrowserIcons.Note,
                        onClick = {
                            selectedParaInfo = null
                            editingNoteTarget = EditingNoteTarget(
                                existingNote = null,
                                sectionIndex = target.sectionIndex,
                                sectionTitle = target.sectionTitle,
                                paragraphIndex = target.paragraphIndex,
                                quote = target.paragraph.text,
                            )
                        },
                    )
                }
                if (existingNotes.isNotEmpty()) {
                    RuleListRow(
                        title = "Редактировать заметку",
                        leadingIcon = MBrowserIcons.Pencil,
                        onClick = {
                            selectedParaInfo = null
                            editingNoteTarget = EditingNoteTarget(
                                existingNote = existingNotes.first(),
                                sectionIndex = target.sectionIndex,
                                sectionTitle = target.sectionTitle,
                                paragraphIndex = target.paragraphIndex,
                                quote = target.paragraph.text,
                            )
                        },
                    )
                }
                if (onToggleBookmark != null) {
                    RuleListRow(
                        title = if (existingBookmark != null) "Убрать закладку" else "Поставить закладку",
                        leadingIcon = MBrowserIcons.Bookmark,
                        active = existingBookmark != null,
                        onClick = {
                            onToggleBookmark(
                                target.sectionIndex,
                                target.sectionTitle,
                                target.paragraphIndex,
                                target.paragraph.text.take(140),
                            )
                            selectedParaInfo = null
                        },
                    )
                }
                if (onNarrateFromPosition != null) {
                    RuleListRow(
                        title = "Озвучить с этого места",
                        leadingIcon = MBrowserIcons.Headphones,
                        onClick = {
                            selectedParaInfo = null
                            onNarrateFromPosition(target.sectionIndex, target.paragraphIndex)
                        },
                    )
                }
                if (onTranslateSnippet != null) {
                    RuleListRow(
                        title = "Перевести абзац",
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = {
                            translating = true
                            translateError = null
                            scope.launch {
                                onTranslateSnippet(target.paragraph.text)
                                    .onSuccess { translatedText = it }
                                    .onFailure { translateError = it.message ?: "Не удалось перевести" }
                                translating = false
                            }
                        },
                    )
                }
                if (onAskAi != null) {
                    RuleListRow(
                        title = "Спросить ассистента",
                        leadingIcon = MBrowserIcons.Agent,
                        onClick = {
                            selectedParaInfo = null
                            onAskAi(target.paragraph.text)
                        },
                    )
                }
                RuleListRow(
                    title = "Копировать текст",
                    leadingIcon = MBrowserIcons.Copy,
                    showBottomDivider = false,
                    onClick = {
                        clipboard.setText(AnnotatedString(target.paragraph.text))
                        selectedParaInfo = null
                    },
                )
            }
        }
    }

    // Note create / edit sheet
    editingNoteTarget?.let { target ->
        var noteText by remember(target) { mutableStateOf(target.existingNote?.noteText.orEmpty()) }
        var colorTag by remember(target) { mutableStateOf(target.existingNote?.colorTag ?: BookNoteColor.ACCENT.wire) }

        MBrowserBottomSheet(
            title = if (target.existingNote == null) "Новая заметка" else "Редактировать заметку",
            onDismiss = { editingNoteTarget = null },
        ) {
            Text(
                text = "«${target.quote.take(180)}${if (target.quote.length > 180) "…" else ""}»",
                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                color = c.inkSecondary,
            )
            MBrowserTextField(
                label = "Текст заметки",
                value = noteText,
                onValueChange = { noteText = it },
                singleLine = false,
                placeholder = "Мысль, комментарий или тезис…",
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BookNoteColor.entries.forEach { tag ->
                    val tagColor = noteTagColor(tag.wire, c)
                    val selected = colorTag == tag.wire
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) c.accentQuiet else c.surfaceQuiet)
                            .border(1.dp, if (selected) tagColor else c.divider, RoundedCornerShape(10.dp))
                            .clickable { colorTag = tag.wire }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(RoundedCornerShape(50))
                                .background(tagColor),
                        )
                        Text(tag.label, style = MaterialTheme.typography.labelMedium, color = c.ink)
                    }
                }
            }
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = noteText.isNotBlank(),
                    onClick = {
                        onAddOrUpdateNote?.invoke(
                            target.existingNote?.id,
                            target.sectionIndex,
                            target.sectionTitle,
                            target.paragraphIndex,
                            target.quote.take(300),
                            noteText.trim(),
                            colorTag,
                        )
                        editingNoteTarget = null
                    },
                )
                if (target.existingNote != null && onDeleteNote != null) {
                    MBrowserDangerButton(
                        label = "Удалить",
                        onClick = {
                            onDeleteNote(target.existingNote.id)
                            editingNoteTarget = null
                        },
                    )
                }
            }
        }
    }

    // Footnote popup sheet
    activeFootnoteId?.let { fnId ->
        val body = document.bookMeta?.footnotes?.get(fnId)
            ?: document.bookMeta?.footnotes?.entries?.firstOrNull { it.key.equals(fnId, ignoreCase = true) }?.value
            ?: "Текст сноски #$fnId не найден в документе."
        MBrowserBottomSheet(
            title = "Сноска",
            onDismiss = { activeFootnoteId = null },
        ) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }
    }
}

@Composable
private fun TrackScrollDirectionEffect(
    listState: LazyListState,
    onScrollDirectionChanged: ((scrollingDown: Boolean) -> Unit)?,
) {
    if (onScrollDirectionChanged == null) return
    LaunchedEffect(listState) {
        var anchorIdx = listState.firstVisibleItemIndex
        var anchorOffset = listState.firstVisibleItemScrollOffset
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (idx, offset) ->
                if (idx == 0 && offset < 40) {
                    onScrollDirectionChanged(false)
                    anchorIdx = idx
                    anchorOffset = offset
                    return@collect
                }
                val movedDown = idx > anchorIdx || (idx == anchorIdx && offset - anchorOffset > 40)
                val movedUp = idx < anchorIdx || (idx == anchorIdx && anchorOffset - offset > 40)
                if (movedDown) {
                    onScrollDirectionChanged(true)
                    anchorIdx = idx
                    anchorOffset = offset
                } else if (movedUp) {
                    onScrollDirectionChanged(false)
                    anchorIdx = idx
                    anchorOffset = offset
                }
            }
    }
}

@Composable
private fun RenderBookParagraphItem(
    para: BookParagraph,
    paraNotes: List<BookNote>,
    paraBookmark: BookBookmark?,
    isSpoken: Boolean,
    searchQuery: String,
    fontFamily: FontFamily,
    fontSizeSp: Int,
    pageInk: Color,
    pageSecondary: Color,
    hasFootnotes: Boolean,
    imagesById: Map<String, DocumentImage>,
    imageColorFilter: androidx.compose.ui.graphics.ColorFilter?,
    onOpenImage: (DocumentImage) -> Unit,
    onTapParagraph: () -> Unit,
    onLongPressParagraph: () -> Unit,
    onTapNote: (BookNote) -> Unit,
    onTapFootnote: (String) -> Unit,
) {
    when (para.kind) {
        BookParagraphKind.EMPTY_LINE -> Spacer(Modifier.height(6.dp))
        BookParagraphKind.IMAGE -> {
            val img = para.imageId?.let(imagesById::get)
            if (img != null) {
                InlineBookImage(
                    img = img,
                    colorFilter = imageColorFilter,
                    onClick = { onOpenImage(img) },
                )
            }
        }
        else -> {
            BookParagraphRow(
                para = para,
                notes = paraNotes,
                bookmark = paraBookmark,
                isSpoken = isSpoken,
                searchQuery = searchQuery,
                fontFamily = fontFamily,
                fontSizeSp = fontSizeSp,
                pageInk = pageInk,
                pageSecondary = pageSecondary,
                hasFootnotes = hasFootnotes,
                onTapParagraph = onTapParagraph,
                onLongPressParagraph = onLongPressParagraph,
                onTapNote = onTapNote,
                onTapFootnote = onTapFootnote,
            )
        }
    }
}

@Composable
private fun BookCoverIntroBlock(
    meta: BookMetadata,
    coverImage: DocumentImage?,
    pageInk: Color,
    pageSecondary: Color,
    fontFamily: FontFamily,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onOpenImage: (DocumentImage) -> Unit,
    imageColorFilter: androidx.compose.ui.graphics.ColorFilter?,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (coverImage != null) {
                val bmp = remember(coverImage) {
                    runCatching {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeByteArray(coverImage.bytes, 0, coverImage.bytes.size, opts)
                    }.getOrNull()
                }
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = meta.title.ifBlank { "Обложка" },
                        modifier = Modifier
                            .size(width = 88.dp, height = 128.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, c.divider, RoundedCornerShape(10.dp))
                            .clickable { onOpenImage(coverImage) },
                        contentScale = ContentScale.Crop,
                        colorFilter = imageColorFilter,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (meta.title.isNotBlank()) {
                    Text(
                        text = meta.title,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = fontFamily,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = pageInk,
                    )
                }
                if (meta.authors.isNotEmpty()) {
                    Text(
                        text = meta.authors.joinToString(", "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = pageSecondary,
                    )
                }
                if (meta.sequenceName.isNotBlank()) {
                    val seq = if (meta.sequenceNumber.isNotBlank()) "${meta.sequenceName} #${meta.sequenceNumber}" else meta.sequenceName
                    Text(text = seq, style = MaterialTheme.typography.labelSmall, color = pageSecondary)
                }
            }
        }
        if (meta.annotation.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceQuiet)
                    .clickable(onClick = onToggleExpanded)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = if (expanded) "Аннотация (скрыть)" else "Аннотация",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.accent,
                )
                Text(
                    text = meta.annotation,
                    style = MaterialTheme.typography.bodySmall,
                    color = pageInk,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
private fun BookParagraphRow(
    para: BookParagraph,
    notes: List<BookNote>,
    bookmark: BookBookmark?,
    isSpoken: Boolean,
    searchQuery: String,
    fontFamily: FontFamily,
    fontSizeSp: Int,
    pageInk: Color,
    pageSecondary: Color,
    hasFootnotes: Boolean,
    onTapParagraph: () -> Unit,
    onLongPressParagraph: () -> Unit,
    onTapNote: (BookNote) -> Unit,
    onTapFootnote: (String) -> Unit,
) {
    val c = MBrowserColors
    val primaryNoteColor = notes.firstOrNull()?.let { noteTagColor(it.colorTag, c) }

    val baseStyle = when (para.kind) {
        BookParagraphKind.SUBTITLE -> MaterialTheme.typography.titleMedium.copy(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = (fontSizeSp + 2).sp,
            lineHeight = (fontSizeSp + 9).sp,
        )
        BookParagraphKind.EPIGRAPH, BookParagraphKind.CITE -> MaterialTheme.typography.bodyLarge.copy(
            fontFamily = fontFamily,
            fontStyle = FontStyle.Italic,
            fontSize = (fontSizeSp - 1).coerceAtLeast(13).sp,
            lineHeight = (fontSizeSp + 6).sp,
        )
        BookParagraphKind.POEM -> MaterialTheme.typography.bodyLarge.copy(
            fontFamily = fontFamily,
            fontStyle = FontStyle.Italic,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp + 6).sp,
        )
        else -> MaterialTheme.typography.bodyLarge.copy(
            fontFamily = fontFamily,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp + 9).sp,
        )
    }

    val textColor = when (para.kind) {
        BookParagraphKind.EPIGRAPH, BookParagraphKind.CITE -> pageSecondary
        else -> pageInk
    }

    val containerModifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .then(if (isSpoken) Modifier.background(c.accentQuiet) else Modifier)
        .combinedClickable(
            onClick = onTapParagraph,
            onLongClick = onLongPressParagraph,
        )
        .padding(
            horizontal = if (isSpoken) 8.dp else 0.dp,
            vertical = if (isSpoken) 4.dp else 0.dp,
        )

    Column(modifier = containerModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (para.kind in setOf(BookParagraphKind.EPIGRAPH, BookParagraphKind.CITE, BookParagraphKind.POEM)) {
                        Modifier.padding(start = 14.dp)
                    } else Modifier
                ),
            verticalAlignment = Alignment.Top,
        ) {
            if (primaryNoteColor != null || para.kind == BookParagraphKind.EPIGRAPH || para.kind == BookParagraphKind.CITE) {
                Box(
                    modifier = Modifier
                        .width(if (primaryNoteColor != null) 3.dp else 2.dp)
                        .heightIn(min = 22.dp)
                        .padding(top = 4.dp)
                        .background(primaryNoteColor ?: c.divider, RoundedCornerShape(2.dp)),
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = highlightedBookText(para.text, searchQuery, c.accent, c.accentQuiet),
                style = baseStyle,
                color = textColor,
                modifier = Modifier.weight(1f),
            )
            if (bookmark != null) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = MBrowserIcons.Bookmark,
                    contentDescription = "Закладка",
                    tint = c.accent,
                    modifier = Modifier.size(16.dp).padding(top = 2.dp),
                )
            }
        }

        if ((para.footnoteIds.isNotEmpty() && hasFootnotes) || notes.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasFootnotes) {
                    para.footnoteIds.forEachIndexed { idx, fnId ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(c.surfaceQuiet)
                                .border(1.dp, c.divider, RoundedCornerShape(6.dp))
                                .clickable { onTapFootnote(fnId) }
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Сноска ${idx + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = c.accent,
                            )
                        }
                    }
                }
                notes.forEach { note ->
                    val dotColor = noteTagColor(note.colorTag, c)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(c.surfaceQuiet)
                            .border(1.dp, c.divider, RoundedCornerShape(6.dp))
                            .clickable { onTapNote(note) }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(RoundedCornerShape(50))
                                .background(dotColor),
                        )
                        Text(
                            text = note.noteText,
                            style = MaterialTheme.typography.labelSmall,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineBookImage(
    img: DocumentImage,
    colorFilter: androidx.compose.ui.graphics.ColorFilter?,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    val bmp = remember(img) {
        runCatching {
            val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
            BitmapFactory.decodeByteArray(img.bytes, 0, img.bytes.size, opts)
        }.getOrNull()
    }
    if (bmp != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, c.divider, RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
        ) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = img.caption,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 360.dp),
                contentScale = ContentScale.Fit,
                colorFilter = colorFilter,
            )
        }
    }
}

internal fun noteTagColor(wire: String, c: MBrowserExtendedColors): Color = when (BookNoteColor.fromWire(wire)) {
    BookNoteColor.ACCENT -> c.accent
    BookNoteColor.WARNING -> c.warning
    BookNoteColor.POSITIVE -> c.positive
    BookNoteColor.PRIVATE -> c.privateInk
}

private fun highlightedBookText(
    text: String,
    query: String,
    accent: Color,
    accentQuiet: Color,
): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val builder = AnnotatedString.Builder(text)
    val highlight = SpanStyle(background = accentQuiet, color = accent, fontWeight = FontWeight.SemiBold)
    Regex(Regex.escape(query), RegexOption.IGNORE_CASE).findAll(text).forEach { match ->
        builder.addStyle(highlight, match.range.first, match.range.last + 1)
    }
    return builder.toAnnotatedString()
}

@Composable
private fun EmbeddedImagesStrip(
    images: List<DocumentImage>,
    labelColor: Color,
    onOpenImage: (DocumentImage) -> Unit,
    colorFilter: androidx.compose.ui.graphics.ColorFilter? = null,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Иллюстрации (${images.size})",
            style = MaterialTheme.typography.labelLarge,
            color = labelColor,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            images.forEach { img ->
                val bmp = remember(img) {
                    runCatching {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeByteArray(img.bytes, 0, img.bytes.size, opts)
                    }.getOrNull()
                }
                if (bmp != null) {
                    Box(
                        modifier = Modifier
                            .size(width = 128.dp, height = 112.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, c.divider, RoundedCornerShape(12.dp))
                            .clickable { onOpenImage(img) },
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = img.caption,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            colorFilter = colorFilter,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfficeChip(label: String, active: Boolean, onClick: () -> Unit) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) c.accent else c.surface)
            .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) c.onAccent else c.ink,
        )
    }
}
