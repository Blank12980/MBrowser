package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.engine.ocr.NormalizedRect
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
class LocalDocumentReaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    fun pdfAnnotatorWritesStickyNoteContentsAndHandles90DegreeRotation() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app.applicationContext)
        val rawPdf = ByteArrayOutputStream().use { baos ->
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4).apply { rotation = 90 }
                doc.addPage(page)
                doc.save(baos)
            }
            baos.toByteArray()
        }
        val outFile = tempFolder.newFile("annotated-rotated.pdf")
        val saved = PdfAnnotator.saveAnnotatedPdf(
            context = app,
            source = LocalDocumentSource(name = "rotated.pdf", bytes = rawPdf),
            annotations = listOf(
                PdfAnnotation.Highlight(0, NormalizedRect(0.1f, 0.2f, 0.5f, 0.3f)),
                PdfAnnotation.TextNote(0, 0.25f, 0.30f, "Важная заметка"),
            ),
            outFile = outFile,
        )
        assertTrue(saved.isSuccess)
        PDDocument.load(outFile).use { doc ->
            val page = doc.getPage(0)
            val notes = page.annotations.filterIsInstance<PDAnnotationText>()
            assertEquals(1, notes.size)
            assertEquals("Важная заметка", notes.single().contents)
            val rect = notes.single().rectangle
            assertTrue(rect.lowerLeftX >= 0f && rect.upperRightX <= page.mediaBox.width + 1f)
            assertTrue(rect.lowerLeftY >= 0f && rect.upperRightY <= page.mediaBox.height + 1f)
        }
    }

    @Test
    fun pdfTextSessionReusesOpenDocumentAcrossPagesAndOutline() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app.applicationContext)
        val rawPdf = ByteArrayOutputStream().use { baos ->
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.addPage(PDPage(PDRectangle.LETTER))
                doc.save(baos)
            }
            baos.toByteArray()
        }
        val session = PdfTextExtractor.openSession(app, LocalDocumentSource(name = "multi.pdf", bytes = rawPdf))
        try {
            assertEquals(2, session.pageCount)
            val p0 = session.extractPage(0)
            val p0Cached = session.extractPage(0)
            assertEquals(p0, p0Cached)
            val all = session.extractAllPages()
            assertEquals(2, all.size)
            assertTrue(session.extractOutline().isEmpty())
        } finally {
            session.close()
        }
    }
}
