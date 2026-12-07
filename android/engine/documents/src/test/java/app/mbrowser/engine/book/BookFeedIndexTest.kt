package app.mbrowser.engine.book

import app.mbrowser.engine.BookMetadata
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BookFeedIndexTest {
    private fun sampleBook(): LocalDocument {
        val s0 = DocumentSection(
            title = "Часть 1",
            text = "",
            level = 0,
            paragraphs = emptyList(),
            charOffsetStart = 0,
            charCount = 7,
        )
        val s1 = DocumentSection(
            title = "Глава 1",
            text = """Первый${'\n'}${'\n'}Второй${'\n'}${'\n'}Третий""",
            level = 1,
            paragraphs = listOf(
                BookParagraph("Первый"),
                BookParagraph("Второй"),
                BookParagraph("Третий"),
            ),
            charOffsetStart = 7,
            charCount = 100,
        )
        val s2 = DocumentSection(
            title = "Глава 2",
            text = "Четвёртый\n\nПятый",
            level = 1,
            paragraphs = listOf(
                BookParagraph("Четвёртый"),
                BookParagraph("Пятый"),
            ),
            charOffsetStart = 107,
            charCount = 93,
        )
        return LocalDocument(
            sections = listOf(s0, s1, s2),
            format = DocumentFormat.BOOK,
            bookMeta = BookMetadata(
                title = "Книга для теста",
                authors = listOf("Автор"),
                totalChars = 200,
            ),
        )
    }

    @Test
    fun buildsContinuousFeedWithCoverHeadingsAndParagraphs() {
        val doc = sampleBook()
        val feed = BookFeedBuilder.build(doc)

        // CoverHeader + ChapterHeading(0) + ChapterHeading(1) + 3 paras + ChapterHeading(2) + 2 paras = 9
        assertEquals(9, feed.items.size)
        assertTrue(feed.items[0] is BookFeedItem.CoverHeader)
        assertTrue(feed.items[1] is BookFeedItem.ChapterHeading)
        assertTrue(feed.items[2] is BookFeedItem.ChapterHeading)
        assertEquals("Первый", (feed.items[3] as BookFeedItem.ParagraphItem).paragraph.text)
        assertTrue(feed.items[6] is BookFeedItem.ChapterHeading)
        assertEquals("Пятый", (feed.items[8] as BookFeedItem.ParagraphItem).paragraph.text)
    }

    @Test
    fun resolvesFeedIndicesAndMonotonicReadingProgress() {
        val doc = sampleBook()
        val feed = BookFeedBuilder.build(doc)

        // Chapter starts point to chapter heading
        assertEquals(2, feed.feedIndexFor(1, 0))
        // Specific mid-chapter paragraph
        assertEquals(4, feed.feedIndexFor(1, 1))
        assertEquals(8, feed.feedIndexFor(2, 1))

        val posStart = feed.positionAt(0, doc.sections)
        assertEquals(0, posStart.sectionIndex)
        assertEquals(0f, posStart.overallProgressFraction, 0.001f)

        val posCh1Mid = feed.positionAt(4, doc.sections)
        assertEquals(1, posCh1Mid.sectionIndex)
        assertEquals(1, posCh1Mid.paragraphIndex)

        val posCh2End = feed.positionAt(8, doc.sections)
        assertEquals(2, posCh2End.sectionIndex)
        assertEquals(1, posCh2End.paragraphIndex)
        assertTrue(posCh2End.overallProgressFraction > posCh1Mid.overallProgressFraction)
        assertTrue(posCh2End.overallProgressFraction in 0.5f..1.0f)
    }
}
