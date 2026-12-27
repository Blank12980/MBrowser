package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
class LocalDocumentWritersTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun serializeSeparatedRowsHandlesFormulaInjectionAndRfc4180Quoting() {
        val dq = '"'
        val nl = '\n'
        val tab = '\t'
        val cr = '\r'
        val rows = listOf(
            listOf("Name", "Formula", "Note"),
            listOf("Alice, Jr.", "=SUM(A1:A2)", "Line1${nl}Line2 ${dq}q$dq"),
            listOf("Bob", "  +1+1", "a${tab}b${cr}c"),
            listOf("Neg", "-1+1", "@cmd"),
        )
        val csv = LocalDocumentWriters.serializeSeparatedRows(rows, tsv = false)
        assertTrue(csv.contains("${dq}Alice, Jr.$dq"))
        assertTrue(csv.contains("'=SUM(A1:A2)"))
        assertTrue(csv.contains("${dq}Line1${nl}Line2 $dq${dq}q$dq$dq$dq"))
        assertTrue(csv.contains("'  +1+1"))
        assertTrue(csv.contains("'-1+1"))
        assertTrue(csv.contains("'@cmd"))

        val tsv = LocalDocumentWriters.serializeSeparatedRows(rows, tsv = true)
        assertTrue(tsv.contains("'=SUM(A1:A2)"))
        assertTrue(tsv.contains("a b c"))
    }

    @Test
    fun writeDocxXlsxPptxRoundTripCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val longTitle = "Very Long Worksheet Title Exceeding Thirty One Chars"
        val sections = listOf(
            DocumentSection(
                title = longTitle,
                text = "First line\nSecond line with & special <chars>",
                rows = listOf(listOf("Item", "Count"), listOf("Apples", "42"), listOf("Cmd", "=cmd")),
            ),
            DocumentSection(
                title = longTitle,
                text = "Second slide text\nAnother paragraph",
                rows = listOf(listOf("K", "V"), listOf("Pi", "3.14")),
            ),
            DocumentSection(
                title = "",
                text = "",
                rows = emptyList(),
            ),
        )

        val docxBytes = LocalDocumentWriters.writeDocxBytes(sections)
        val docxEntries = zipEntryNames(docxBytes)
        assertTrue(docxEntries.contains("word/document.xml"))
        assertTrue(docxEntries.contains("[Content_Types].xml"))
        val docxParsed = readLocalDocument(app, LocalDocumentSource(name = "sample.docx", bytes = docxBytes))
        assertTrue(docxParsed.sections.any { it.text.contains("First line") })
        assertTrue(zipEntryNames(LocalDocumentWriters.writeDocxBytes(emptyList())).contains("word/document.xml"))

        val xlsxBytes = LocalDocumentWriters.writeXlsxBytes(sections)
        val xlsxEntries = zipEntryNames(xlsxBytes)
        assertTrue(xlsxEntries.contains("xl/workbook.xml"))
        assertTrue(xlsxEntries.contains("xl/worksheets/sheet1.xml"))
        assertTrue(xlsxEntries.contains("xl/worksheets/sheet2.xml"))
        val xlsxEmpty = LocalDocumentWriters.writeXlsxBytes(emptyList())
        assertTrue(zipEntryNames(xlsxEmpty).contains("xl/worksheets/sheet1.xml"))

        val pptxBytes = LocalDocumentWriters.writePptxBytes(sections)
        val pptxEntries = zipEntryNames(pptxBytes)
        assertTrue(pptxEntries.contains("ppt/presentation.xml"))
        assertTrue(pptxEntries.contains("ppt/slides/slide1.xml"))
        assertTrue(pptxEntries.contains("ppt/slides/slide2.xml"))
        val pptxParsed = readLocalDocument(app, LocalDocumentSource(name = "deck.pptx", bytes = pptxBytes))
        assertTrue(pptxParsed.sections.any { it.text.contains("Second slide text") })
        assertTrue(zipEntryNames(LocalDocumentWriters.writePptxBytes(emptyList())).contains("ppt/slides/slide1.xml"))

        assertEquals("A", LocalDocumentWriters.columnLetters(0))
        assertEquals("Z", LocalDocumentWriters.columnLetters(25))
        assertEquals("AA", LocalDocumentWriters.columnLetters(26))
        assertEquals("AZ", LocalDocumentWriters.columnLetters(51))
    }

    private fun zipEntryNames(bytes: ByteArray): Set<String> {
        val names = mutableSetOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                names += entry.name
                entry = zis.nextEntry
            }
        }
        return names
    }
}
