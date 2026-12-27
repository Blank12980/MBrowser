package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BookShelves
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.book.BookAudioChunkStore
import app.mbrowser.engine.book.BookAudioPlayer
import app.mbrowser.engine.book.BookLibrarySort
import app.mbrowser.engine.book.BookNarrationMediaSync
import app.mbrowser.engine.book.BookNarrationPhase
import app.mbrowser.engine.book.BookNarrationReserveManager
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.BookTtsPipelineOrchestrator
import app.mbrowser.engine.book.SleepTimerOption
import app.mbrowser.engine.book.cleanTitleFromFilename
import app.mbrowser.engine.book.computeBytesContentHash
import app.mbrowser.engine.book.computeFileContentHash
import app.mbrowser.engine.book.filterAndSortLibraryBooks
import app.mbrowser.engine.book.inferBookFormatLabel
import app.mbrowser.engine.book.matchesLibraryBookContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DocumentsExtraCoverageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun zipOf(entries: Map<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, body) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun buildMinimalMobi(text: String, compressed: Boolean): ByteArray {
        val content = text.toByteArray(Charsets.UTF_8)
        val rec1 = if (!compressed) {
            content
        } else {
            val out = ByteArrayOutputStream()
            out.write(content.size)
            out.write(content)
            out.toByteArray()
        }
        val headerSize = 260
        val tableEnd = 78 + 8 * 2
        val buf = ByteBuffer.allocate(tableEnd + headerSize + rec1.size).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(76, 2.toShort())
        buf.putInt(78, tableEnd)
        buf.putInt(86, tableEnd + headerSize)
        buf.putShort(tableEnd, (if (compressed) 2 else 1).toShort())
        buf.putInt(tableEnd + 4, content.size)
        buf.putShort(tableEnd + 8, 1.toShort())
        buf.putShort(tableEnd + 10, 4096.toShort())
        buf.putShort(tableEnd + 12, 0.toShort())
        buf.putInt(tableEnd + 28, 65001)
        buf.position(tableEnd + headerSize)
        buf.put(rec1)
        return buf.array()
    }

    @Test
    fun localDocumentsDecodesTextFormatsOdfRtfFb2AndMobi() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        assertEquals(DocumentFormat.PDF, classifyDocumentFormat("pdf"))
        assertEquals(DocumentFormat.MARKDOWN, classifyDocumentFormat("md"))
        assertEquals(DocumentFormat.JSON, classifyDocumentFormat("json"))
        assertEquals(DocumentFormat.HTML, classifyDocumentFormat("mhtml"))
        assertEquals(DocumentFormat.SPREADSHEET, classifyDocumentFormat("ods"))
        assertEquals(DocumentFormat.WORD_DOC, classifyDocumentFormat("rtf"))
        assertEquals(DocumentFormat.PRESENTATION, classifyDocumentFormat("odp"))
        assertEquals(DocumentFormat.BOOK, classifyDocumentFormat("azw3"))
        assertEquals(DocumentFormat.CODE, classifyDocumentFormat("kt"))
        assertEquals(DocumentFormat.PLAIN_TEXT, classifyDocumentFormat("xyz"))

        val utf32Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 0) + "Hi".toByteArray(Charset.forName("UTF-32LE"))
        val utf32Be = byteArrayOf(0, 0, 0xFE.toByte(), 0xFF.toByte()) + "Hi".toByteArray(Charset.forName("UTF-32BE"))
        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hi".toByteArray(Charsets.UTF_16LE)
        val utf16Be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Hi".toByteArray(Charsets.UTF_16BE)
        val win1251 = "Привет".toByteArray(Charset.forName("windows-1251"))
        assertEquals("Hi", decodeText(utf32Le))
        assertEquals("Hi", decodeText(utf32Be))
        assertEquals("Hi", decodeText(utf16Le))
        assertEquals("Hi", decodeText(utf16Be))
        assertEquals("Привет", decodeText(win1251))

        val dq = '"'
        val crlf = "${'\r'}${'\n'}"
        val rows = parseSeparatedRows("a;b${crlf}${dq}c;d${dq};${dq}e$dq${dq}f$dq", tabSeparated = false)
        assertEquals(listOf(listOf("a", "b"), listOf("c;d", "e${dq}f")), rows)

        val mdDoc = readLocalDocument(app, LocalDocumentSource("note.md", bytes = "# Title\nBody".toByteArray()))
        assertTrue(mdDoc.markdown)
        val jsonDoc = readLocalDocument(app, LocalDocumentSource("a.json", bytes = """{"k":1}""".toByteArray()))
        assertEquals(DocumentFormat.JSON, jsonDoc.format)
        val htmlBytes = """<html><head><meta charset="windows-1251"><title>T</title></head><body>Привет</body></html>"""
            .toByteArray(Charset.forName("windows-1251"))
        val htmlDoc = readLocalDocument(app, LocalDocumentSource("p.html", bytes = htmlBytes))
        assertTrue(htmlDoc.plainText(200).contains("Привет"))
        val rtfDoc = readLocalDocument(
            app,
            LocalDocumentSource("doc.rtf", bytes = """{\rtf1\ansi Hello \par World}""".toByteArray()),
        )
        assertTrue(rtfDoc.plainText(200).contains("Hello"))

        val odtBytes = zipOf(
            mapOf("content.xml" to """<office:document-content xmlns:office="urn:o" xmlns:text="urn:t"><office:body><text:p>Hello ODT</text:p></office:body></office:document-content>"""),
        )
        assertTrue(readLocalDocument(app, LocalDocumentSource("a.odt", bytes = odtBytes)).plainText(200).contains("Hello ODT"))

        val odsBytes = zipOf(
            mapOf(
                "content.xml" to """
                    <office:document-content xmlns:office="urn:o" xmlns:table="urn:tb" xmlns:text="urn:t">
                      <office:body>
                        <table:table table:name="SheetA">
                          <table:table-row table:number-rows-repeated="2">
                            <table:table-cell table:formula="=1+1" table:number-columns-repeated="2"><text:p>42</text:p></table:table-cell>
                          </table:table-row>
                        </table:table>
                      </office:body>
                    </office:document-content>
                """.trimIndent(),
            ),
        )
        val odsDoc = readLocalDocument(app, LocalDocumentSource("s.ods", bytes = odsBytes))
        assertTrue(odsDoc.hasUnsupportedFeatures)
        assertEquals("42", odsDoc.sections.first().rows.first().first())

        val odpBytes = zipOf(
            mapOf(
                "content.xml" to """
                    <office:document-content xmlns:office="urn:o" xmlns:draw="urn:d" xmlns:text="urn:t">
                      <office:body><draw:page draw:name="Slide 1"><text:p>Pitch deck</text:p></draw:page></office:body>
                    </office:document-content>
                """.trimIndent(),
            ),
        )
        assertTrue(readLocalDocument(app, LocalDocumentSource("d.odp", bytes = odpBytes)).plainText(200).contains("Pitch"))

        val fbzBytes = zipOf(
            mapOf("book.fb2" to """<FictionBook><description><title-info><book-title>Demo</book-title></title-info></description><body><section><p>Chapter text</p></section></body></FictionBook>"""),
        )
        assertTrue(readLocalDocument(app, LocalDocumentSource("book.fbz", bytes = fbzBytes)).plainText(200).contains("Chapter"))

        val mobiPlain = readLocalDocument(app, LocalDocumentSource("b.mobi", bytes = buildMinimalMobi("<p>Plain MOBI</p>", compressed = false)))
        assertTrue(mobiPlain.plainText(200).contains("Plain MOBI"))
        val mobiComp = readLocalDocument(app, LocalDocumentSource("c.mobi", bytes = buildMinimalMobi("<p>PalmDoc</p>", compressed = true)))
        assertTrue(mobiComp.plainText(200).contains("PalmDoc"))
        assertTrue(runCatching { readLocalDocument(app, LocalDocumentSource("bad.mobi", bytes = ByteArray(10))) }.isFailure)
    }

    @Test
    fun libraryBookImporterHelpersAndNarrationReserveWork() = runTest {
        assertTrue(BookLibrarySort.entries.all { it.label.isNotBlank() })
        assertEquals("FB2", inferBookFormatLabel("novel.fb2.zip"))
        assertEquals("EPUB", inferBookFormatLabel("novel.epub"))
        assertEquals("PDF", inferBookFormatLabel("doc.pdf"))
        assertEquals("MOBI", inferBookFormatLabel("k.azw3"))
        assertEquals("Markdown", inferBookFormatLabel("r.md"))
        assertEquals("HTML", inferBookFormatLabel("p.html"))
        assertEquals("XYZ", inferBookFormatLabel("f.xyz"))
        assertEquals("My Book Title", cleanTitleFromFilename("My_Book__Title.fb2.zip"))
        assertEquals("Short", cleanTitleFromFilename("Short.epub"))

        val bookFile = File(tmp.root, "sample.epub").apply { writeBytes("book-bytes".toByteArray()) }
        val fileHash = computeFileContentHash(bookFile)
        assertEquals(computeBytesContentHash("book-bytes".toByteArray()), fileHash)
        assertEquals("", computeBytesContentHash(ByteArray(0)))
        assertEquals("", computeFileContentHash(File(tmp.root, "missing")))

        val b1 = LibraryBookEntry(
            id = "1",
            title = "Zebra",
            author = "Alice",
            filename = "z.epub",
            format = "EPUB",
            localPath = bookFile.absolutePath,
            contentHash = fileHash,
            progressFraction = 0.2f,
            lastOpenedAtMs = 10L,
            addedAtMs = 5L,
            shelf = BookShelves.READING,
            favorite = true,
        )
        val b2 = LibraryBookEntry(
            id = "2",
            title = "Alpha",
            author = "Bob",
            filename = "a.pdf",
            format = "PDF",
            localPath = "/missing",
            progressFraction = 0.9f,
            lastOpenedAtMs = 20L,
            addedAtMs = 10L,
            shelf = BookShelves.READ,
        )
        assertTrue(matchesLibraryBookContent(fileHash, b1))
        assertFalse(matchesLibraryBookContent(fileHash, b2))
        val books = listOf(b1, b2)
        assertEquals(listOf("2", "1"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.RECENT).map { it.id })
        assertEquals(listOf("2", "1"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.TITLE).map { it.id })
        assertEquals(listOf("1", "2"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.AUTHOR).map { it.id })
        assertEquals(listOf("2", "1"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.PROGRESS).map { it.id })
        assertEquals(listOf("2", "1"), filterAndSortLibraryBooks(books, sort = BookLibrarySort.ADDED).map { it.id })
        assertEquals(listOf("1"), filterAndSortLibraryBooks(books, query = "alice", selectedShelf = BookShelves.READING, favoritesOnly = true, selectedFormat = "EPUB").map { it.id })

        val app = ApplicationProvider.getApplicationContext<Application>()
        val secs = listOf(DocumentSection("Intro", "Hello world"))
        BookNarrationMediaSync.sync(app, "Demo", secs, BookNarrationState(phase = BookNarrationPhase.IDLE))
        BookNarrationMediaSync.sync(
            app,
            "Demo",
            secs,
            BookNarrationState(
                phase = BookNarrationPhase.PLAYING,
                bufferedAheadMs = 15_000L,
                sleepTimerOption = SleepTimerOption.END_OF_CHAPTER,
            ),
        )
        BookNarrationMediaSync.sync(
            app,
            "Demo",
            secs,
            BookNarrationState(
                phase = BookNarrationPhase.PAUSED,
                sleepTimerOption = SleepTimerOption.MIN_15,
                sleepTimerRemainingMs = 65_000L,
            ),
        )

        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher)
        val store = BookAudioChunkStore(tmp.newFolder("audio"))
        val orch = BookTtsPipelineOrchestrator("b1", "Demo", store, scope, {}, {})
        val player = BookAudioPlayer(app, { _, _ -> }, {}, {}, {}, {})
        val flow = MutableStateFlow(BookNarrationState())
        val mgr = BookNarrationReserveManager(
            bookId = "b1",
            chunkStore = store,
            orchestrator = orch,
            player = player,
            state = flow,
            scope = scope,
            resolvePipeline = { _, _ -> null },
            collectNextTargets = { _, _, _, _ -> emptyList() },
            chunksForSection = { _, _ -> emptyList() },
            onRefreshSectionStats = {},
        )
        mgr.setSleepTimer(SleepTimerOption.END_OF_CHAPTER) {}
        assertEquals(SleepTimerOption.END_OF_CHAPTER, flow.value.sleepTimerOption)
        mgr.setSleepTimer(SleepTimerOption.OFF) {}
        assertEquals(SleepTimerOption.OFF, flow.value.sleepTimerOption)
        mgr.toggleChapterPregeneration(0)
        assertEquals(BookNarrationPhase.ERROR, flow.value.phase)
        mgr.cancelReserveOnly()
        mgr.cancelAll()
        player.stopAndRelease()
    }
}
