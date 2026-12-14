package app.mbrowser.engine.book

import androidx.annotation.StringRes
import app.mbrowser.engine.BookMetadata
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R

enum class BookReadingMode(
    val wire: String,
    @param:StringRes val labelRes: Int,
    private val fallbackLabel: String,
) {
    CONTINUOUS_FEED("continuous", R.string.doc_reading_mode_continuous, "Continuous feed"),
    BY_CHAPTER("by_chapter", R.string.doc_reading_mode_by_chapter, "By chapter");

    val label: String
        get() = docStr(labelRes, fallbackLabel)

    companion object {
        fun fromWire(wire: String?): BookReadingMode =
            entries.firstOrNull { it.wire == wire } ?: CONTINUOUS_FEED
    }
}

sealed class BookFeedItem(
    val key: String,
    val sectionIndex: Int,
) {
    class CoverHeader(val meta: BookMetadata) : BookFeedItem("cover", 0)

    class ChapterHeading(
        sectionIndex: Int,
        val title: String,
        val level: Int,
        val isFirst: Boolean,
    ) : BookFeedItem("ch-$sectionIndex", sectionIndex)

    class ParagraphItem(
        sectionIndex: Int,
        val paragraphIndex: Int,
        val paragraph: BookParagraph,
    ) : BookFeedItem("p-$sectionIndex-$paragraphIndex", sectionIndex)
}

data class BookFeedPosition(
    val sectionIndex: Int,
    val paragraphIndex: Int,
    val overallProgressFraction: Float,
)

/**
 * Flat, indexed representation of an entire book for seamless infinite-scroll reading,
 * supporting O(1) chapter jumps and accurate book-wide reading progress calculation.
 */
class BookFeedIndex(
    val items: List<BookFeedItem>,
    val sectionStartFeedIndex: Map<Int, Int>,
    val sectionParagraphCount: Map<Int, Int>,
    val totalChars: Int,
) {
    private val paragraphLookup: Map<Pair<Int, Int>, Int> = buildMap {
        items.forEachIndexed { feedIdx, item ->
            if (item is BookFeedItem.ParagraphItem) {
                put(item.sectionIndex to item.paragraphIndex, feedIdx)
            }
        }
    }

    fun feedIndexFor(sectionIndex: Int, paragraphIndex: Int = 0): Int {
        if (items.isEmpty()) return 0
        val exact = if (paragraphIndex > 0) paragraphLookup[sectionIndex to paragraphIndex] else null
        return when {
            exact != null -> exact
            paragraphIndex <= 0 -> (sectionStartFeedIndex[sectionIndex] ?: 0).coerceIn(0, items.lastIndex)
            else -> {
                val startIdx = sectionStartFeedIndex[sectionIndex]
                if (startIdx == null) 0 else {
                    val pCount = sectionParagraphCount[sectionIndex] ?: 0
                    (startIdx + paragraphIndex.coerceIn(0, pCount)).coerceIn(0, items.lastIndex)
                }
            }
        }
    }

    fun positionAt(feedIndex: Int, sections: List<DocumentSection>): BookFeedPosition {
        if (items.isEmpty() || sections.isEmpty()) {
            return BookFeedPosition(0, 0, 0f)
        }
        val clamped = feedIndex.coerceIn(0, items.lastIndex)
        val item = items[clamped]
        val secIdx = item.sectionIndex.coerceIn(0, sections.lastIndex)
        val paraIdx = when (item) {
            is BookFeedItem.ParagraphItem -> item.paragraphIndex
            else -> 0
        }
        val sec = sections[secIdx]
        val paraCount = (sectionParagraphCount[secIdx] ?: 1).coerceAtLeast(1)
        val safeTotal = totalChars.coerceAtLeast(1)
        val paraFrac = when (item) {
            is BookFeedItem.CoverHeader -> 0f
            is BookFeedItem.ChapterHeading -> 0f
            is BookFeedItem.ParagraphItem -> (paraIdx.toFloat() / paraCount.toFloat()).coerceIn(0f, 1f)
        }
        val progress = ((sec.charOffsetStart + (sec.charCount * paraFrac)) / safeTotal.toFloat()).coerceIn(0f, 1f)
        return BookFeedPosition(
            sectionIndex = secIdx,
            paragraphIndex = paraIdx,
            overallProgressFraction = progress,
        )
    }
}

object BookFeedBuilder {
    fun build(document: LocalDocument): BookFeedIndex {
        val items = mutableListOf<BookFeedItem>()
        val sectionStarts = linkedMapOf<Int, Int>()
        val paragraphCounts = linkedMapOf<Int, Int>()

        val meta = document.bookMeta
        val hasCoverHeader = meta != null && (
            meta.title.isNotBlank() ||
                meta.authors.isNotEmpty() ||
                meta.coverImageId != null ||
                meta.annotation.isNotBlank()
            )
        if (hasCoverHeader && meta != null) {
            items.add(BookFeedItem.CoverHeader(meta))
        }

        document.sections.forEachIndexed { secIdx, section ->
            sectionStarts[secIdx] = items.size
            if (section.title.isNotBlank()) {
                items.add(
                    BookFeedItem.ChapterHeading(
                        sectionIndex = secIdx,
                        title = section.title,
                        level = section.level,
                        isFirst = secIdx == 0,
                    )
                )
            }
            val paras = if (section.paragraphs.isNotEmpty()) {
                section.paragraphs
            } else {
                section.text.split(Regex("""\n\s*\n"""))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { BookParagraph(it) }
            }
            paragraphCounts[secIdx] = paras.size
            paras.forEachIndexed { pIdx, para ->
                items.add(BookFeedItem.ParagraphItem(secIdx, pIdx, para))
            }
        }

        val totalChars = (meta?.totalChars ?: 0).takeIf { it > 0 }
            ?: document.sections.sumOf { it.charCount }.coerceAtLeast(1)

        return BookFeedIndex(
            items = items,
            sectionStartFeedIndex = sectionStarts,
            sectionParagraphCount = paragraphCounts,
            totalChars = totalChars,
        )
    }
}
