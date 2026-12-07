package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalDocumentReaderTest {

    @Test
    fun readLocalDocumentParsesTextMarkdownCsvHtmlAndPackagedOfficeFormats() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        val mdDoc = readLocalDocument(
            app,
            LocalDocumentSource(name = "notes.md", bytes = "# Title\nHello world".encodeToByteArray()),
        )
        assertEquals(DocumentFormat.MARKDOWN, mdDoc.format)
        assertTrue(mdDoc.markdown)
        assertTrue(mdDoc.plainText(200).contains("Hello world"))

        val csvDoc = readLocalDocument(
            app,
            LocalDocumentSource(name = "sheet.csv", bytes = "Col1,Col2\n1,2".encodeToByteArray()),
        )
        assertEquals(DocumentFormat.SPREADSHEET, csvDoc.format)
        assertEquals(listOf(listOf("Col1", "Col2"), listOf("1", "2")), csvDoc.sections.single().rows)

        val htmlDoc = readLocalDocument(
            app,
            LocalDocumentSource(name = "page.html", bytes = "<html><body><h1>Hi</h1><p>Body</p></body></html>".encodeToByteArray()),
        )
        assertEquals(DocumentFormat.HTML, htmlDoc.format)
        assertTrue(htmlDoc.plainText(100).contains("Body"))

        val docxBytes = LocalDocumentWriters.writeDocxBytes(listOf(DocumentSection("Chapter", "Paragraph one")))
        val docx = readLocalDocument(app, LocalDocumentSource(name = "doc.docx", bytes = docxBytes))
        assertEquals(DocumentFormat.WORD_DOC, docx.format)
        assertTrue(docx.plainText(200).contains("Paragraph one"))

        val xlsxBytes = LocalDocumentWriters.writeXlsxBytes(
            listOf(DocumentSection("Data", rows = listOf(listOf("K", "V"), listOf("A", "B")))),
        )
        val xlsx = readLocalDocument(app, LocalDocumentSource(name = "book.xlsx", bytes = xlsxBytes))
        assertEquals(DocumentFormat.SPREADSHEET, xlsx.format)
        assertEquals(2, xlsx.sections.first().rows.size)

        val unsupported = runCatching {
            readLocalDocument(app, LocalDocumentSource(name = "payload.exe", bytes = byteArrayOf(1, 2, 3)))
        }
        assertTrue(unsupported.isFailure)
    }
}
