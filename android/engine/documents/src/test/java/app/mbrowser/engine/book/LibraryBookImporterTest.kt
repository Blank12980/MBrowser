package app.mbrowser.engine.book

import app.mbrowser.data.LibraryBookEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryBookImporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun infersFormatsAndCleanTitlesCorrectly() {
        assertEquals("FB2", inferBookFormatLabel("book.fb2"))
        assertEquals("FB2", inferBookFormatLabel("novel.fb2.zip"))
        assertEquals("FB2", inferBookFormatLabel("novel.fbz"))
        assertEquals("EPUB", inferBookFormatLabel("guide.EPUB"))
        assertEquals("PDF", inferBookFormatLabel("manual.pdf"))
        assertEquals("Комикс", inferBookFormatLabel("issue01.cbz"))
        assertEquals("Документ", inferBookFormatLabel("notes.docx"))
        assertEquals("Markdown", inferBookFormatLabel("readme.md"))
        assertEquals("Текст", inferBookFormatLabel("draft.txt"))

        assertEquals("Гоулман Эмоциональное лидерство", cleanTitleFromFilename("Гоулман_Эмоциональное_лидерство.fb2.zip"))
        assertEquals("Чистый код", cleanTitleFromFilename("Чистый_код.epub"))
    }

    @Test
    fun contentHashDetectsDuplicatesAndModifications() {
        val f1 = File(temp.newFolder("h"), "a.bin").apply { writeBytes(ByteArray(128) { it.toByte() }) }
        val f2 = File(temp.newFolder("h2"), "b.bin").apply { writeBytes(ByteArray(128) { it.toByte() }) }
        val f3 = File(temp.newFolder("h3"), "c.bin").apply { writeBytes(ByteArray(128) { (it + 1).toByte() }) }

        assertEquals(computeFileContentHash(f1), computeFileContentHash(f2))
        assertNotEquals(computeFileContentHash(f1), computeFileContentHash(f3))
    }

    @Test
    fun filtersAndSortsLibraryBooksAcrossShelvesFavoritesAndModes() {
        val books = listOf(
            LibraryBookEntry(
                id = "1",
                title = "Белая гвардия",
                author = "Булгаков",
                filename = "bg.fb2",
                format = "FB2",
                localPath = "/tmp/1.fb2",
                shelf = "Читаю",
                favorite = true,
                progressFraction = 0.45f,
                addedAtMs = 100L,
                lastOpenedAtMs = 500L,
            ),
            LibraryBookEntry(
                id = "2",
                title = "Алгоритмы",
                author = "Кормен",
                filename = "algo.pdf",
                format = "PDF",
                localPath = "/tmp/2.pdf",
                shelf = "Хочу прочитать",
                favorite = false,
                progressFraction = 0.0f,
                addedAtMs = 300L,
                lastOpenedAtMs = 0L,
            ),
            LibraryBookEntry(
                id = "3",
                title = "Дюна",
                author = "Герберт",
                filename = "dune.epub",
                format = "EPUB",
                localPath = "/tmp/3.epub",
                shelf = "Прочитано",
                favorite = true,
                progressFraction = 1.0f,
                addedAtMs = 200L,
                lastOpenedAtMs = 250L,
            ),
        )

        assertEquals(listOf("1", "2", "3"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.RECENT).map { it.id })
        assertEquals(listOf("2", "1", "3"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.TITLE).map { it.id })
        assertEquals(listOf("1", "3", "2"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.AUTHOR).map { it.id })
        assertEquals(listOf("3", "1", "2"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.PROGRESS).map { it.id })
        assertEquals(listOf("2", "3", "1"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.ADDED).map { it.id })

        assertEquals(listOf("1", "3"), filterAndSortLibraryBooks(books, favoritesOnly = true).map { it.id })
        assertEquals(listOf("2"), filterAndSortLibraryBooks(books, selectedShelf = "Хочу прочитать").map { it.id })
        assertEquals(listOf("3"), filterAndSortLibraryBooks(books, selectedFormat = "EPUB").map { it.id })
        assertEquals(listOf("1"), filterAndSortLibraryBooks(books, query = "булгаков").map { it.id })
        assertTrue(filterAndSortLibraryBooks(books, query = "несуществующая").isEmpty())
    }
}
