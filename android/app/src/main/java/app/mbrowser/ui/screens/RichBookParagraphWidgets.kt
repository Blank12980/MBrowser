@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mbrowser.ui.screens

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.R
import app.mbrowser.engine.BookMetadata
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.BookParagraphKind
import app.mbrowser.engine.DocumentImage
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookBookmark
import app.mbrowser.engine.book.BookNote
import app.mbrowser.engine.book.BookNoteColor
import app.mbrowser.engine.book.OfflineWordDictionary
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserExtendedColors
import app.mbrowser.ui.theme.MBrowserIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

private const val BOOK_IMG_INLINE_MAX_DIM_PX = 1080
private const val BOOK_IMG_THUMB_MAX_DIM_PX = 320
private const val BOOK_IMG_CACHE_SLOTS = 16

private data class BookImageCacheKey(val id: String, val size: Int, val contentHash: Int, val maxDim: Int)

private val BOOK_IMAGE_CACHE = LruCache<BookImageCacheKey, ImageBitmap>(BOOK_IMG_CACHE_SLOTS)

private suspend fun decodeBookImageCached(
    img: DocumentImage,
    maxDimPx: Int,
    key: BookImageCacheKey,
): ImageBitmap? {
    BOOK_IMAGE_CACHE.get(key)?.let { return it }
    return withContext(Dispatchers.IO) {
        BOOK_IMAGE_CACHE.get(key)?.let { return@withContext it }
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(img.bytes, 0, img.bytes.size, bounds)
            var sampleSize = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            if (longest > maxDimPx && maxDimPx > 0) {
                while (longest / (sampleSize * 2) >= maxDimPx) {
                    sampleSize *= 2
                }
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeByteArray(img.bytes, 0, img.bytes.size, opts)?.asImageBitmap()
            if (decoded != null) {
                BOOK_IMAGE_CACHE.put(key, decoded)
            }
            decoded
        }.getOrNull()
    }
}

@Composable
private fun rememberDecodedBookImage(img: DocumentImage, maxDimPx: Int): ImageBitmap? {
    val key = remember(img.id, img.bytes.size, maxDimPx) {
        BookImageCacheKey(img.id, img.bytes.size, img.bytes.contentHashCode(), maxDimPx)
    }
    val state = produceState<ImageBitmap?>(initialValue = BOOK_IMAGE_CACHE.get(key), key1 = key) {
        value = decodeBookImageCached(img, maxDimPx, key)
    }
    return state.value
}

internal enum class BookReaderTheme(
    @param:StringRes val labelRes: Int,
    private val enFallback: String,
    val bg: Color,
    val ink: Color,
    val secondary: Color,
) {
    SYSTEM(R.string.book_theme_normal, "Light", Color.Transparent, Color.Unspecified, Color.Unspecified),
    SEPIA(R.string.book_theme_sepia, "Sepia", Color(0xFFF4ECD8), Color(0xFF3E3022), Color(0xFF6B5842)),
    NIGHT(R.string.book_theme_night, "Night", Color(0xFF13151A), Color(0xFFE4E6EB), Color(0xFF9EA5B5)),
    ;

    val label: String get() = appStr(labelRes, enFallback)
}

internal data class BookJumpTarget(
    val sectionIndex: Int,
    val paragraphIndex: Int = 0,
    val token: Long = System.nanoTime(),
)

@Composable
internal fun TrackScrollDirectionEffect(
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
internal fun RenderBookParagraphItem(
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
    imageColorFilter: ColorFilter?,
    onOpenImage: (DocumentImage) -> Unit,
    onTapParagraph: () -> Unit,
    onLongPressParagraph: () -> Unit,
    onTapNote: (BookNote) -> Unit,
    onTapFootnote: (String) -> Unit,
    dictionaryTapMode: Boolean = false,
    onTapWord: ((String) -> Unit)? = null,
) {
    when (para.kind) {
        BookParagraphKind.EMPTY_LINE -> Spacer(Modifier.height(6.dp))
        BookParagraphKind.IMAGE -> {
            val img = para.imageId?.let(imagesById::get)
            if (img != null) {
                InlineBookImage(img = img, colorFilter = imageColorFilter, onClick = { onOpenImage(img) })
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
                dictionaryTapMode = dictionaryTapMode,
                onTapWord = onTapWord,
            )
        }
    }
}

@Composable
internal fun BookCoverIntroBlock(
    meta: BookMetadata,
    coverImage: DocumentImage?,
    pageInk: Color,
    pageSecondary: Color,
    fontFamily: FontFamily,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onOpenImage: (DocumentImage) -> Unit,
    imageColorFilter: ColorFilter?,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (coverImage != null) {
                val bmp = rememberDecodedBookImage(coverImage, BOOK_IMG_THUMB_MAX_DIM_PX)
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = meta.title.ifBlank { stringResource(R.string.book_cover) },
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
                        style = MaterialTheme.typography.headlineSmall.copy(fontFamily = fontFamily, fontWeight = FontWeight.SemiBold),
                        color = pageInk,
                    )
                }
                if (meta.authors.isNotEmpty()) {
                    Text(text = meta.authors.joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = pageSecondary)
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
                    text = stringResource(if (expanded) R.string.book_annotation_hide else R.string.book_annotation),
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
internal fun BookParagraphRow(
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
    dictionaryTapMode: Boolean = false,
    onTapWord: ((String) -> Unit)? = null,
) {
    val c = MBrowserColors
    val primaryNoteColor = notes.firstOrNull()?.let { noteTagColor(it.colorTag, c) }
    var textLayout by remember(para.text) { mutableStateOf<TextLayoutResult?>(null) }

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

    val gestureModifier = if (dictionaryTapMode && onTapWord != null) {
        Modifier.pointerInput(para.text, dictionaryTapMode, onTapParagraph, onLongPressParagraph) {
            detectTapGestures(
                onTap = { pos ->
                    val offset = textLayout?.getOffsetForPosition(pos)
                    val word = offset?.let { OfflineWordDictionary.extractWordAtOffset(para.text, it) }
                    if (word != null) onTapWord(word) else onTapParagraph()
                },
                onLongPress = { onLongPressParagraph() },
            )
        }
    } else {
        Modifier.combinedClickable(onClick = onTapParagraph, onLongClick = onLongPressParagraph)
    }

    val containerModifier = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .then(if (isSpoken) Modifier.background(c.accentQuiet) else Modifier)
        .then(gestureModifier)
        .padding(horizontal = if (isSpoken) 8.dp else 0.dp, vertical = if (isSpoken) 4.dp else 0.dp)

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
                onTextLayout = { textLayout = it },
                modifier = Modifier.weight(1f),
            )
            if (bookmark != null) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = MBrowserIcons.Bookmark,
                    contentDescription = stringResource(R.string.book_bookmark_label),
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
                                stringResource(R.string.book_footnote_n, idx + 1),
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
                        Box(modifier = Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(dotColor))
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
internal fun InlineBookImage(
    img: DocumentImage,
    colorFilter: ColorFilter?,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    val bmp = rememberDecodedBookImage(img, BOOK_IMG_INLINE_MAX_DIM_PX)
    if (bmp != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, c.divider, RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
        ) {
            Image(
                bitmap = bmp,
                contentDescription = img.caption,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 360.dp),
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
internal fun EmbeddedImagesStrip(
    images: List<DocumentImage>,
    labelColor: Color,
    onOpenImage: (DocumentImage) -> Unit,
    colorFilter: ColorFilter? = null,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.book_illustrations_count, images.size),
            style = MaterialTheme.typography.labelLarge,
            color = labelColor,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            images.forEach { img ->
                val bmp = rememberDecodedBookImage(img, BOOK_IMG_THUMB_MAX_DIM_PX)
                if (bmp != null) {
                    Box(
                        modifier = Modifier
                            .size(width = 128.dp, height = 112.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, c.divider, RoundedCornerShape(12.dp))
                            .clickable { onOpenImage(img) },
                    ) {
                        Image(
                            bitmap = bmp,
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
internal fun OfficeChip(label: String, active: Boolean, onClick: () -> Unit) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) c.accent else c.surface)
            .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = if (active) c.onAccent else c.ink)
    }
}
