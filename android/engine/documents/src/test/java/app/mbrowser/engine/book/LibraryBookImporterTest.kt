package app.mbrowser.engine.book

import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.engine.LocalDocumentSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals("Comic", inferBookFormatLabel("issue01.cbz"))
        assertEquals("Document", inferBookFormatLabel("notes.docx"))
        assertEquals("Markdown", inferBookFormatLabel("readme.md"))
        assertEquals("Text", inferBookFormatLabel("draft.txt"))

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

    @Test
    fun contentHashDetectsMiddleChangesInLargeFilesAndSupportsLegacyHashes() {
        val dir = temp.newFolder("large")
        val payloadA = ByteArray(158_407) { (it % 251).toByte() }
        val payloadB = payloadA.copyOf().also { it[payloadA.size / 2] = (it[payloadA.size / 2] + 1).toByte() }
        val fileA = File(dir, "book_a.fb2").apply { writeBytes(payloadA) }
        val fileA2 = File(dir, "copy_a.fb2").apply { writeBytes(payloadA) }
        val fileB = File(dir, "book_b.fb2").apply { writeBytes(payloadB) }

        val hashA = computeFileContentHash(fileA)
        val hashB = computeFileContentHash(fileB)
        assertEquals(64, hashA.length)
        assertEquals(hashA, computeFileContentHash(fileA2))
        assertEquals(hashA, computeBytesContentHash(payloadA))
        assertNotEquals(hashA, hashB)

        val currentEntry = LibraryBookEntry(
            id = "a",
            title = "A",
            filename = "book_a.fb2",
            format = "FB2",
            localPath = fileA.absolutePath,
            contentHash = hashA,
        )
        assertTrue(matchesLibraryBookContent(hashA, currentEntry))
        assertFalse(matchesLibraryBookContent(hashB, currentEntry))

        val legacyEntry = LibraryBookEntry(
            id = "leg",
            title = "L",
            filename = "book_a.fb2",
            format = "FB2",
            localPath = fileA.absolutePath,
            contentHash = hashA.take(16),
        )
        assertTrue(matchesLibraryBookContent(hashA, legacyEntry))
        assertFalse(matchesLibraryBookContent(hashB, legacyEntry))
    }

    @Test
    fun resolveBookStateIdSeparatesSameTitleCharCountBooksAndKeepsSameBookAcrossPaths() {
        val store = BookStateStore(temp.newFolder("book_state"))
        val docA = LocalDocument(
            sections = listOf(DocumentSection(title = "Ch 1", text = "Alpha novel opening text", charCount = 1200)),
            format = DocumentFormat.BOOK,
            bookMeta = app.mbrowser.engine.BookMetadata(title = "Chronicles", authors = listOf("Author One"), totalChars = 1200),
        )
        val docB = LocalDocument(
            sections = listOf(DocumentSection(title = "Ch 1", text = "Beta completely different text", charCount = 1200)),
            format = DocumentFormat.BOOK,
            bookMeta = app.mbrowser.engine.BookMetadata(title = "Chronicles", authors = listOf("Author Two"), totalChars = 1200),
        )
        val idADownloads = resolveBookStateId(docA, LocalDocumentSource("a.fb2", path = "/dl/a.fb2"), store, 1200)
        val idALibrary = resolveBookStateId(docA, LocalDocumentSource("a.fb2", path = "/lib/a.fb2"), store, 1200)
        val idB = resolveBookStateId(docB, LocalDocumentSource("b.fb2", path = "/dl/b.fb2"), store, 1200)

        assertEquals(idADownloads, idALibrary)
        assertNotEquals(idADownloads, idB)

        store.save(BookReadingState(bookId = idADownloads, bookTitle = "Chronicles", lastSectionIndex = 1))
        assertEquals(0, store.load(idB, "Chronicles").lastSectionIndex)
        assertEquals(1, store.load(idALibrary, "Chronicles").lastSectionIndex)
    }
}
