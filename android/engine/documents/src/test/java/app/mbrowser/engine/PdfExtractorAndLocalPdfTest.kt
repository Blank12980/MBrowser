package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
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

@RunWith(RobolectricTestRunner::class)
class PdfExtractorAndLocalPdfTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun buildSamplePdfBytes(): ByteArray {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app.applicationContext)
        PDDocument().use { doc ->
            val p1 = PDPage(PDRectangle.A4)
            val p2 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            doc.addPage(p2)

            PDPageContentStream(doc, p1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("Hello MBrowser PDF page one")
                cs.endText()
            }
            PDPageContentStream(doc, p2).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("Second page search target word")
                cs.endText()
            }

            val outline = PDDocumentOutline()
            val item1 = PDOutlineItem().apply {
                title = "Chapter 1"
                destination = PDPageFitDestination().apply { page = p1 }
            }
            val item2 = PDOutlineItem().apply {
                title = "Chapter 2"
                destination = PDPageFitDestination().apply { page = p2 }
            }
            outline.addLast(item1)
            outline.addLast(item2)
            doc.documentCatalog.documentOutline = outline

            val bos = ByteArrayOutputStream()
            doc.save(bos)
            return bos.toByteArray()
        }
    }

    @Test
    fun extractsPagesOutlineAndHandlesSearchAcrossRealPdf() = runTest {
        val pdfBytes = buildSamplePdfBytes()
        PDDocument.load(pdfBytes).use { doc ->
            val session = PdfTextSession(doc)
            assertEquals(2, session.pageCount)

            val allPages = session.extractAllPages()
            assertEquals(2, allPages.size)
            assertTrue(allPages.getValue(0).hasText)
            assertTrue(allPages.getValue(0).plainText.contains("MBrowser"))
            assertTrue(allPages.getValue(1).plainText.contains("Second"))

            val cachedPage0 = session.extractPage(0)
            assertEquals(allPages.getValue(0).plainText, cachedPage0.plainText)

            val outline = session.extractOutline()
            assertEquals(2, outline.size)
            assertEquals("Chapter 1", outline[0].title)
            assertEquals(0, outline[0].pageIndex)
            assertEquals(1, outline[1].pageIndex)

            val hits = PdfTextExtractor.searchAcrossLayers(allPages, "target word")
            assertEquals(1, hits.size)
            assertEquals(1, hits[0].pageIndex)
            assertTrue(hits[0].matchRects.isNotEmpty())
            assertTrue(PdfTextExtractor.searchAcrossLayers(allPages, "missing-xyz").isEmpty())
            assertTrue(PdfTextExtractor.searchAcrossLayers(allPages, "   ").isEmpty())

            session.close()
            assertEquals(0, session.pageCount)
            assertTrue(session.extractAllPages().isEmpty())
            assertFalse(session.extractPage(0).hasText)
        }
    }

    private fun buildEncryptedPdfBytes(ownerPassword: String, userPassword: String): ByteArray {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PDFBoxResourceLoader.init(app.applicationContext)
        PDDocument().use { doc ->
            val p1 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            val policy = StandardProtectionPolicy(ownerPassword, userPassword, AccessPermission())
            policy.encryptionKeyLength = 128
            doc.protect(policy)
            val bos = ByteArrayOutputStream()
            doc.save(bos)
            return bos.toByteArray()
        }
    }

    @Test
    fun localPdfRejectsUnsupportedRoutesAndValidatesPasswordAndEmptyBytes() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pdfBytes = buildSamplePdfBytes()
        val rejected = runCatching {
            readLocalDocument(app, LocalDocumentSource(name = "sample.pdf", bytes = pdfBytes))
        }
        assertTrue(rejected.exceptionOrNull() is IllegalStateException)

        val memSession = PdfTextExtractor.openSession(app, LocalDocumentSource(name = "sample.pdf", bytes = pdfBytes))
        memSession.use {
            assertEquals(2, it.pageCount)
            assertTrue(it.extractPage(0).plainText.contains("MBrowser"))
        }

        val pdfFile = File(tmp.root, "sample.pdf").apply { writeBytes(pdfBytes) }
        val fileSession = PdfTextExtractor.openSessionFromFile(app, pdfFile, null)
        fileSession.use {
            assertEquals(2, it.pageCount)
            assertTrue(it.extractPage(1).plainText.contains("Second"))
        }

        val pwMissing = PdfPasswordRequiredException(wrongPassword = false)
        assertFalse(pwMissing.wrongPassword)
        assertTrue(pwMissing.message.orEmpty().isNotBlank())
        val pwWrong = PdfPasswordRequiredException(wrongPassword = true)
        assertTrue(pwWrong.wrongPassword)
        assertTrue(pwWrong.message.orEmpty().isNotBlank())

        val emptyErr = runCatching {
            openPdfViewer(app, LocalDocumentSource(name = "empty.pdf", bytes = ByteArray(0)))
        }
        assertTrue(emptyErr.isFailure)

        val encBytes = buildEncryptedPdfBytes("owner-secret", "user-secret")
        val wrongPwErr = runCatching {
            openPdfViewer(app, LocalDocumentSource(name = "enc.pdf", bytes = encBytes), password = "wrong")
        }
        val wrongEx = wrongPwErr.exceptionOrNull() as? PdfPasswordRequiredException
        assertTrue(wrongEx != null && wrongEx.wrongPassword)
    }
}
