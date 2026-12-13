package app.mbrowser.engine

import app.mbrowser.engine.ocr.NormalizedRect
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PdfStateAndAnnotatorTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun pdfStateStoreRoundTripsBookmarksAndAllAnnotationTypes() {
        val store = PdfStateStore(temp.newFolder("pdf_state"))
        val pdfId = computePdfId("paper.pdf", "/docs/paper.pdf", 18)
        val annotations = listOf(
            PdfAnnotation.Highlight(pageIndex = 2, rect = NormalizedRect(0.1f, 0.2f, 0.5f, 0.25f)),
            PdfAnnotation.InkStroke(pageIndex = 3, points = listOf(0.1f to 0.1f, 0.2f to 0.3f)),
            PdfAnnotation.TextNote(pageIndex = 4, nx = 0.4f, ny = 0.6f, text = "Важная формула"),
        )
        store.save(
            PdfReadingState(
                pdfId = pdfId,
                title = "Paper",
                lastPageIndex = 5,
                totalPages = 18,
                bookmarks = listOf(PdfBookmark(id = "bm-1", pageIndex = 5, label = "Глава 3")),
                annotations = annotations.map { it.toStored() },
            ),
        )

        val loaded = store.load(pdfId)
        assertEquals(5, loaded.lastPageIndex)
        assertEquals(1, loaded.bookmarks.size)
        assertEquals("Глава 3", loaded.bookmarks.first().label)
        val decoded = loaded.annotations.mapNotNull { it.toPdfAnnotation() }
        assertEquals(3, decoded.size)
        assertTrue(decoded[0] is PdfAnnotation.Highlight)
        assertTrue(decoded[1] is PdfAnnotation.InkStroke)
        assertEquals("Важная формула", (decoded[2] as PdfAnnotation.TextNote).text)
    }

    @Test
    fun pdfAnnotatorWritesStandardHighlightMarkupAndTextAnnotations() = runTest {
        val context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        val inputFile = temp.newFile("base.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.save(inputFile)
        }
        val outFile = temp.newFile("annotated.pdf")
        val items = listOf(
            PdfAnnotation.Highlight(pageIndex = 0, rect = NormalizedRect(0.1f, 0.2f, 0.6f, 0.26f)),
            PdfAnnotation.InkStroke(pageIndex = 0, points = listOf(0.2f to 0.5f, 0.4f to 0.55f)),
            PdfAnnotation.TextNote(pageIndex = 0, nx = 0.3f, ny = 0.4f, text = "Проверить ссылку"),
        )

        val res = PdfAnnotator.saveAnnotatedPdf(
            context = context,
            source = LocalDocumentSource(name = "base.pdf", path = inputFile.absolutePath),
            annotations = items,
            outFile = outFile,
        )
        assertTrue(res.isSuccess)

        PDDocument.load(outFile).use { savedDoc ->
            val anns = savedDoc.getPage(0).annotations
            val highlights = anns.filterIsInstance<PDAnnotationTextMarkup>()
            val notes = anns.filterIsInstance<PDAnnotationText>()
            assertEquals(1, highlights.size)
            assertEquals(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT, highlights.first().subtype)
            assertEquals(8, highlights.first().quadPoints.size)
            assertEquals(1, notes.size)
            assertEquals("Проверить ссылку", notes.first().contents)
        }
    }
}
