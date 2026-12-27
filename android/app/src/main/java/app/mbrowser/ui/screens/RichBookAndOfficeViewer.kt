@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.R
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentImage
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.book.BookReadingMode
import app.mbrowser.engine.book.BookReadingState
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors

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
    dictionaryTapMode: Boolean = false,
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
    val prefs = remember { context.getSharedPreferences("mbrowser_book_prefs", Context.MODE_PRIVATE) }
    val isBook = document.format == DocumentFormat.BOOK

    var wordTheme by remember { mutableStateOf(BookReaderTheme.SYSTEM) }
    var wordFontSizeSp by remember { mutableIntStateOf(prefs.getInt("office_font_sp", 16).coerceIn(13, 26)) }
    var wordSerifFont by remember { mutableStateOf(prefs.getBoolean("office_serif", false)) }
    val activeTheme = if (isBook) readerTheme else wordTheme
    val activeFontSizeSp = if (isBook) fontSizeSp else wordFontSizeSp
    val activeSerifFont = if (isBook) serifFont else wordSerifFont

    if (bookState == null && !isBook) {
        val officeKey = remember(docName, document.sections.size) {
            val sig = document.sections.take(3).joinToString("|") { "${it.title}:${it.text.take(64)}" }
            "office_pos_${(docName + "|" + document.sections.size + "|" + sig).hashCode().toUInt()}"
        }
        var posRestored by remember(officeKey) { mutableStateOf(false) }
        LaunchedEffect(officeKey) {
            val savedIdx = prefs.getInt(officeKey, -1)
            if (savedIdx in document.sections.indices && currentSectionIdx == 0) onSectionChange(savedIdx)
            posRestored = true
        }
        LaunchedEffect(officeKey, posRestored, currentSectionIdx) {
            if (posRestored) {
                prefs.edit().putInt(officeKey, currentSectionIdx).apply()
            }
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
    var tappedWord by remember { mutableStateOf<String?>(null) }
    var showAnnotationExpanded by remember(docName) { mutableStateOf(false) }

    val notesByPos = remember(bookState?.notes) { bookState?.notes?.groupBy { it.sectionIndex to it.paragraphIndex }.orEmpty() }
    val bookmarksByPos = remember(bookState?.bookmarks) {
        bookState?.bookmarks?.associateBy { it.sectionIndex to it.paragraphIndex }.orEmpty()
    }
    val imagesById = remember(document.images) { document.images.associateBy { it.id } }

    Column(modifier = modifier.fillMaxSize().background(pageBg)) {
        val showWordStrip = !isBook && !fullscreen && !editMode
        if (showWordStrip && document.format != DocumentFormat.PRESENTATION) {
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
                    OfficeChip(stringResource(t.labelRes), active = wordTheme == t) { wordTheme = t }
                }
                OfficeChip(
                    stringResource(if (wordSerifFont) R.string.doc_font_serif else R.string.doc_font_sans),
                    active = wordSerifFont,
                ) {
                    wordSerifFont = !wordSerifFont
                    prefs.edit().putBoolean("office_serif", wordSerifFont).apply()
                }
                OfficeChip("A−", active = false) {
                    wordFontSizeSp = (wordFontSizeSp - 1).coerceAtLeast(13)
                    prefs.edit().putInt("office_font_sp", wordFontSizeSp).apply()
                }
                OfficeChip("${wordFontSizeSp}sp", active = false) { }
                OfficeChip("A+", active = false) {
                    wordFontSizeSp = (wordFontSizeSp + 1).coerceAtMost(26)
                    prefs.edit().putInt("office_font_sp", wordFontSizeSp).apply()
                }
            }
        }

        when {
            editMode -> Box(Modifier.weight(1f).fillMaxWidth()) {
                RichWordEditSection(
                    isPresentation = document.format == DocumentFormat.PRESENTATION,
                    safeIdx = safeIdx,
                    editableSections = editableSections,
                    onSectionChange = onSectionChange,
                    onEditableSectionsChange = onEditableSectionsChange,
                )
            }
            document.format == DocumentFormat.PRESENTATION -> Box(Modifier.weight(1f).fillMaxWidth()) {
                RichPresentationSection(
                    document = document,
                    safeIdx = safeIdx,
                    c = c,
                    imageColorFilter = imageColorFilter,
                    onSectionChange = onSectionChange,
                    onOpenImage = onOpenImage,
                )
            }
            isBook && readingMode == BookReadingMode.CONTINUOUS_FEED -> Box(Modifier.weight(1f).fillMaxWidth()) {
                RichBookContinuousFeed(
                    docName = docName,
                    document = document,
                    safeIdx = safeIdx,
                    c = c,
                    pageInk = pageInk,
                    pageSecondary = pageSecondary,
                    fontFamily = fontFamily,
                    activeFontSizeSp = activeFontSizeSp,
                    bookState = bookState,
                    notesByPos = notesByPos,
                    bookmarksByPos = bookmarksByPos,
                    imagesById = imagesById,
                    imageColorFilter = imageColorFilter,
                    searchQuery = searchQuery,
                    jumpRequest = jumpRequest,
                    activeNarrationSectionIdx = activeNarrationSectionIdx,
                    activeNarrationParagraphs = activeNarrationParagraphs,
                    autoScrollNarration = autoScrollNarration,
                    showAnnotationExpanded = showAnnotationExpanded,
                    onToggleAnnotationExpanded = { showAnnotationExpanded = !showAnnotationExpanded },
                    onConsumedJump = onConsumedJump,
                    onSectionChange = onSectionChange,
                    onVisiblePositionChanged = onVisiblePositionChanged,
                    onSaveBookProgress = onSaveBookProgress,
                    onScrollDirectionChanged = onScrollDirectionChanged,
                    onToggleChrome = onToggleChrome,
                    onOpenImage = onOpenImage,
                    onSelectParagraph = { selectedParaInfo = it },
                    onEditNote = { editingNoteTarget = it },
                    onTapFootnote = { activeFootnoteId = it },
                    dictionaryTapMode = dictionaryTapMode && isBook,
                    onTapWord = { tappedWord = it },
                )
            }
            else -> Box(Modifier.weight(1f).fillMaxWidth()) {
                RichBookChapterSection(
                    docName = docName,
                    document = document,
                    activeSection = activeSection,
                    safeIdx = safeIdx,
                    isBook = isBook,
                    readingMode = readingMode,
                    c = c,
                    pageInk = pageInk,
                    pageSecondary = pageSecondary,
                    fontFamily = fontFamily,
                    activeFontSizeSp = activeFontSizeSp,
                    bookState = bookState,
                    notesByPos = notesByPos,
                    bookmarksByPos = bookmarksByPos,
                    imagesById = imagesById,
                    imageColorFilter = imageColorFilter,
                    searchQuery = searchQuery,
                    jumpRequest = jumpRequest,
                    activeNarrationSectionIdx = activeNarrationSectionIdx,
                    activeNarrationParagraphs = activeNarrationParagraphs,
                    autoScrollNarration = autoScrollNarration,
                    showAnnotationExpanded = showAnnotationExpanded,
                    onToggleAnnotationExpanded = { showAnnotationExpanded = !showAnnotationExpanded },
                    onConsumedJump = onConsumedJump,
                    onVisiblePositionChanged = onVisiblePositionChanged,
                    onSaveBookProgress = onSaveBookProgress,
                    onScrollDirectionChanged = onScrollDirectionChanged,
                    onToggleChrome = onToggleChrome,
                    onOpenImage = onOpenImage,
                    onSelectParagraph = { selectedParaInfo = it },
                    onEditNote = { editingNoteTarget = it },
                    onTapFootnote = { activeFootnoteId = it },
                    dictionaryTapMode = dictionaryTapMode && isBook,
                    onTapWord = { tappedWord = it },
                )
            }
        }
    }

    selectedParaInfo?.let { target ->
        BookParagraphActionsSheet(
            target = target,
            bookState = bookState,
            hasAddOrUpdateNote = onAddOrUpdateNote != null,
            hasToggleBookmark = onToggleBookmark != null,
            hasNarrateFromPosition = onNarrateFromPosition != null,
            onAddNoteClick = {
                selectedParaInfo = null
                editingNoteTarget = EditingNoteTarget(
                    existingNote = null,
                    sectionIndex = target.sectionIndex,
                    sectionTitle = target.sectionTitle,
                    paragraphIndex = target.paragraphIndex,
                    quote = target.paragraph.text,
                )
            },
            onEditNoteClick = { note ->
                selectedParaInfo = null
                editingNoteTarget = EditingNoteTarget(
                    existingNote = note,
                    sectionIndex = target.sectionIndex,
                    sectionTitle = target.sectionTitle,
                    paragraphIndex = target.paragraphIndex,
                    quote = target.paragraph.text,
                )
            },
            onToggleBookmarkClick = {
                onToggleBookmark?.invoke(
                    target.sectionIndex,
                    target.sectionTitle,
                    target.paragraphIndex,
                    target.paragraph.text.take(140),
                )
                selectedParaInfo = null
            },
            onNarrateClick = {
                selectedParaInfo = null
                onNarrateFromPosition?.invoke(target.sectionIndex, target.paragraphIndex)
            },
            onTranslateSnippet = onTranslateSnippet,
            onAskAi = onAskAi,
            onLookupWord = { word ->
                selectedParaInfo = null
                tappedWord = word
            },
            onCopyText = { clipboard.setText(it) },
            onDismiss = { selectedParaInfo = null },
        )
    }

    tappedWord?.let { word ->
        BookWordDictionarySheet(
            word = word,
            onTranslateSnippet = onTranslateSnippet,
            onAskAi = onAskAi,
            onCopyWord = { clipboard.setText(it) },
            onDismiss = { tappedWord = null },
        )
    }

    editingNoteTarget?.let { target ->
        BookNoteEditorSheet(
            target = target,
            onSave = { noteText, colorTag ->
                onAddOrUpdateNote?.invoke(
                    target.existingNote?.id,
                    target.sectionIndex,
                    target.sectionTitle,
                    target.paragraphIndex,
                    target.quote.take(300),
                    noteText,
                    colorTag,
                )
                editingNoteTarget = null
            },
            onDelete = if (onDeleteNote != null) { noteId ->
                onDeleteNote(noteId)
                editingNoteTarget = null
            } else null,
            onDismiss = { editingNoteTarget = null },
        )
    }

    activeFootnoteId?.let { fnId ->
        BookFootnoteSheet(footnoteId = fnId, document = document, onDismiss = { activeFootnoteId = null })
    }
}

@Composable
private fun RichWordEditSection(
    isPresentation: Boolean,
    safeIdx: Int,
    editableSections: List<DocumentSection>,
    onSectionChange: (Int) -> Unit,
    onEditableSectionsChange: (List<DocumentSection>) -> Unit,
) {
    val edIdx = safeIdx.coerceIn(0, (editableSections.size - 1).coerceAtLeast(0))
    val defaultSectionTitle = stringResource(
        if (isPresentation) R.string.office_slide_n else R.string.doc_section_n,
        1,
    )
    val cur = editableSections.getOrElse(edIdx) { DocumentSection(defaultSectionTitle, "") }
    Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            editableSections.forEachIndexed { idx, _ ->
                val chipLabel = stringResource(if (isPresentation) R.string.office_slide_n else R.string.doc_section_n, idx + 1)
                OfficeChip(label = chipLabel, active = idx == edIdx) {
                    onSectionChange(idx)
                }
            }
            val addChipLabel = stringResource(if (isPresentation) R.string.office_add_slide else R.string.office_add_section)
            val newSectionLabel = stringResource(R.string.office_new_section)
            val nextSlideLabel = stringResource(R.string.office_slide_n, editableSections.size + 1)
            OfficeChip(addChipLabel, active = false) {
                val newLabel = if (isPresentation) nextSlideLabel else newSectionLabel
                val next = editableSections + DocumentSection(newLabel, "")
                onEditableSectionsChange(next)
                onSectionChange(next.lastIndex)
            }
            if (editableSections.size > 1) {
                OfficeChip(stringResource(R.string.common_delete), active = false) {
                    val next = editableSections.toMutableList().apply { removeAt(edIdx) }
                    onEditableSectionsChange(next)
                    onSectionChange(edIdx.coerceIn(0, next.lastIndex))
                }
            }
        }
        OutlinedTextField(
            value = cur.title,
            onValueChange = { newTitle ->
                val next = if (editableSections.isEmpty()) {
                    listOf(cur.copy(title = newTitle))
                } else {
                    editableSections.toMutableList().apply { this[edIdx] = cur.copy(title = newTitle) }
                }
                onEditableSectionsChange(next)
            },
            label = { Text(stringResource(if (isPresentation) R.string.office_slide_title else R.string.office_section_title)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cur.text,
            onValueChange = { newText ->
                val next = if (editableSections.isEmpty()) {
                    listOf(cur.copy(text = newText))
                } else {
                    editableSections.toMutableList().apply { this[edIdx] = cur.copy(text = newText) }
                }
                onEditableSectionsChange(next)
            },
            label = { Text(stringResource(if (isPresentation) R.string.office_slide_text else R.string.office_section_body)) },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

@Composable
private fun RichPresentationSection(
    document: LocalDocument,
    safeIdx: Int,
    c: MBrowserExtendedColors,
    imageColorFilter: ColorFilter?,
    onSectionChange: (Int) -> Unit,
    onOpenImage: (DocumentImage) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        document.sections.forEachIndexed { idx, slide ->
            val cardBorderColor = if (idx == safeIdx) c.accent else c.divider
            val cardBorderWidth = if (idx == safeIdx) 2.dp else 1.dp
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(width = cardBorderWidth, color = cardBorderColor, shape = RoundedCornerShape(16.dp))
                    .clickable { onSectionChange(idx) },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = slide.title.ifBlank { stringResource(R.string.office_slide_n, idx + 1) },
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
}
