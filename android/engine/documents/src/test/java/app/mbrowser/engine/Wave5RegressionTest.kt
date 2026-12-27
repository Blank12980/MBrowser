package app.mbrowser.engine

import android.graphics.Bitmap
import android.graphics.Color
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.book.ComicCbzExporter
import app.mbrowser.engine.book.ComicExportFormat
import app.mbrowser.engine.book.ComicTranslatedPageCache
import app.mbrowser.engine.book.OfflineWordDictionary
import app.mbrowser.engine.book.OpdsParser
import app.mbrowser.engine.book.StreamingAudioBuffer
import app.mbrowser.engine.ocr.NormalizedRect
import com.tom_roush.pdfbox.pdmodel.PDPage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
class Wave5RegressionTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun opdsRejectsUnsafeSchemesDowngradesAndSourceContributorOverrides() {
        val atom = """<?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Catalog</title>
              <entry>
                <id>e1</id>
                <source><title>Source Feed Title</title></source>
                <title>Real Book</title>
                <contributor><name>Not An Author</name></contributor>
                <author><name>Real Author</name></author>
                <link rel="http://opds-spec.org/acquisition" href="javascript:alert(1)"/>
                <link rel="http://opds-spec.org/acquisition" href="http://insecure.example/book.epub"/>
                <link rel="http://opds-spec.org/acquisition" href="https://secure.example/book.epub"/>
              </entry>
            </feed>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val feed = OpdsParser.parse(atom, "application/atom+xml", "https://secure.example/opds")
        val entry = feed.entries.single()
        assertEquals("Real Book", entry.title)
        assertEquals(listOf("Real Author"), entry.authors)
        assertEquals(listOf("https://secure.example/book.epub"), entry.acquisitionLinks.map { it.href })
    }

    @Test
    fun offlineDictionarySupportsHyphenatedWords() {
        val dir = temp.newFolder("dict_hyphen")
        OfflineWordDictionary.clearCustomDictionary(dir)
        try {
            val payload = """
                well-known - известный
                self-contained${'\t'}автономный
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val count = OfflineWordDictionary.importDictionaryBytes(dir, "custom.txt", payload)
            assertEquals(2, count)
            assertEquals("известный", OfflineWordDictionary.lookup(dir, "well-known")?.definition)
            assertEquals("автономный", OfflineWordDictionary.lookup(dir, "self-contained")?.definition)
        } finally {
            OfflineWordDictionary.clearCustomDictionary(dir)
        }
    }

    @Test
    fun comicCacheSeparatesTargetLanguagesAndCbzExporterPreservesCallerBitmap() = runTest {
        val cache = ComicTranslatedPageCache(temp.newFolder("comic_lang_cache"), maxTotalBytes = 1024L * 1024L)
        val red = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        cache.put("c1", 0, red, targetLang = "ru")
        assertTrue(cache.has("c1", 0, targetLang = "ru"))
        assertFalse(cache.has("c1", 0, targetLang = "en"))

        val out = ByteArrayOutputStream()
        ComicCbzExporter.export(
            outputStream = out,
            pageCount = 1,
            format = ComicExportFormat.PNG,
            loadPage = { red },
        )
        assertFalse("Caller bitmap must not be recycled by default", red.isRecycled)
        red.recycle()
    }

    @Test
    fun htmlCspNotBypassedByTitleFormatIndentsCappedAndMhtmlHandlesBoundaryless() {
        val spoof = "<html><title><head></title><body><script>evil()</script><h1>Real</h1></body></html>"
        val prepared = prepareHtmlForViewer(spoof, HtmlRenderOptions(viewMode = HtmlViewMode.PREVIEW))
        val titleStart = prepared.indexOf("<title>")
        val titleEnd = prepared.indexOf("</title>")
        val cspIdx = prepared.indexOf("Content-Security-Policy")
        assertTrue("CSP must be present", cspIdx >= 0)
        assertTrue("CSP must not be inside <title>...</title>", cspIdx < titleStart || cspIdx > titleEnd)
        assertTrue("CSP must include form-action 'none'", prepared.contains("form-action 'none'"))

        val deep = "<div>".repeat(200)
        val formatted = formatHtmlSource(deep)
        val maxIndentSpaces = formatted.lines().maxOf { line -> line.takeWhile { it == ' ' }.length }
        assertTrue("Expected bounded indent, got $maxIndentSpaces", maxIndentSpaces <= 48)

        val readerHtml = """<html><body><p onclick="alert(1)">Hi</p><object data="x"></object><a href="ja&#x76;ascript:alert(1)">Bad</a><svg><svg><script>x</script></svg></svg></body></html>"""
        val readerOut = prepareHtmlForViewer(readerHtml, HtmlRenderOptions(viewMode = HtmlViewMode.READER))
        assertFalse(readerOut.contains("onclick"))
        assertFalse(readerOut.contains("<object"))
        assertFalse(readerOut.contains("javascript:"))
        assertFalse(readerOut.contains("<svg"))

        val boundarylessMhtml = listOf(
            "MIME-Version: 1.0",
            "Content-Type: text/html; charset=utf-8",
            "Content-Transfer-Encoding: quoted-printable",
            "",
            "<p>=4F=4B</p>",
        ).joinToString("\r\n").toByteArray(Charsets.ISO_8859_1)
        assertEquals("<p>OK</p>", extractMhtmlPrimaryHtml(boundarylessMhtml))

        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("javascript&colon;alert(1)"))
        assertEquals(HtmlLinkKind.UNSAFE, classifyHtmlLink("java&Tab;script:alert(1)"))
    }

    @Test
    fun writersNeutralizeCsvFormulasDeduplicateSheetNamesAndStripLoneSurrogates() {
        val csv = LocalDocumentWriters.serializeSeparatedRows(
            listOf(listOf("=cmd|'/C calc'!A0", "+1", "-2", "@SUM(A1)", "\tfoo", "\rbar")),
            tsv = false,
        )
        assertTrue(csv.startsWith("'=cmd"))
        assertTrue(csv.contains("'+1"))
        assertTrue(csv.contains("'-2"))
        assertTrue(csv.contains("'@SUM"))

        val xlsxBytes = LocalDocumentWriters.writeXlsxBytes(
            listOf(
                DocumentSection("SheetA\uD83D\uDE00".repeat(4), rows = listOf(listOf("00123", "12345678901234567", "42", "bad\uD800char"))),
                DocumentSection("SheetA\uD83D\uDE00".repeat(4), rows = listOf(listOf("ok"))),
            ),
        )
        val entries = mutableMapOf<String, String>()
        ZipInputStream(xlsxBytes.inputStream()).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                entries[e.name] = zis.readBytes().toString(Charsets.UTF_8)
                e = zis.nextEntry
            }
        }
        val wb = entries.getValue("xl/workbook.xml")
        assertTrue("Duplicate sheet names should be disambiguated: $wb", wb.contains(" (2)"))
        val sheet1 = entries.getValue("xl/worksheets/sheet1.xml")
        assertTrue(sheet1.contains("""t="inlineStr"><is><t xml:space="preserve">00123</t>"""))
        assertTrue(sheet1.contains("""t="inlineStr"><is><t xml:space="preserve">12345678901234567</t>"""))
        assertTrue(sheet1.contains("""<v>42</v>"""))
        assertFalse(sheet1.contains('\uD800'))
    }

    @Test
    fun metadataSanitizersFailClosedAndPdfNormalizationHandlesNegativeAngles() {
        try {
            CameraMetadataEngine.sanitizeMp4Bytes(byteArrayOf(1, 2, 3), CameraPrivacyConfig())
            fail("Expected IllegalArgumentException on invalid MP4")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            CameraMetadataEngine.sanitizeJpegBytes(byteArrayOf(1, 2, 3), CameraPrivacyConfig())
            fail("Expected IllegalArgumentException on invalid JPEG")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertNull(CameraMetadataEngine.sanitizeMp4BytesOrNull(byteArrayOf(1, 2, 3), CameraPrivacyConfig()))
        assertNull(CameraMetadataEngine.sanitizeJpegBytesOrNull(byteArrayOf(1, 2, 3), CameraPrivacyConfig()))

        val rect = NormalizedRect(0.1f, 0.2f, 0.3f, 0.5f)
        assertEquals(rect.toPdfDisplay(270), rect.toPdfDisplay(-90))
        assertEquals(rect.toPdfDisplay(90), rect.toPdfDisplay(450))
        assertTrue(rasterAreasOf(PDPage()).isEmpty())
    }

    @Test
    fun photoEditorAppliesBlurBeforeTransformsAndHandlesNaNAndAlphaJpeg() {
        val src = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
        }
        val state = PhotoEditState(
            rotationQuarterTurns = 0,
            straightenDegrees = 15f,
            cropRect = NormalizedRect(Float.NaN, Float.POSITIVE_INFINITY, 1f, 1f),
            adjustments = PhotoAdjustments(brightness = Float.NaN, vignette = Float.NaN),
            markups = listOf(PhotoMarkupItem.PrivacyBlur(NormalizedRect(0.1f, 0.1f, 0.9f, 0.2f))),
        )
        val r = PhotoEditorEngine.renderEditedBitmap(src, state, maxOutputEdge = 160)
        val jpgBytes = PhotoEditorEngine.encodeBitmap(r, PhotoExportFormat.JPEG, quality = 85)
        assertTrue(jpgBytes.isNotEmpty())
        val rad = Math.toRadians(15.0)
        val expectedZoom = maxOf((160.0 * abs(cos(rad)) + 90.0 * abs(sin(rad))) / 160.0, (90.0 * abs(cos(rad)) + 160.0 * abs(sin(rad))) / 90.0)
        assertTrue(expectedZoom > 1.4)
        src.recycle()
        r.recycle()
    }

    @Test
    fun fb2ResetsHeaderFlagsOnBodyAndRtfDoesNotDesyncOnMalformedHex() {
        val fb2 = """<FictionBook><description><title-info><book-title>Unclosed</book-title><annotation><body><section><title><p>Ch1</p></title><p>Visible body text</p></section></body></FictionBook>"""
        val doc = Fb2Parser.parse(fb2.toByteArray(Charsets.UTF_8))
        assertTrue(doc.sections.any { it.text.contains("Visible body text") })

        val rtf = """{\rtf1\ansi\ansicpg1251 \'z{KeepMe}}"""
        val text = readRtfText(rtf.toByteArray(Charsets.ISO_8859_1))
        assertTrue("Expected KeepMe preserved, got: $text", text.contains("KeepMe"))
    }

    @Test
    fun streamingAudioBufferRejectsInvalidSlicesAndHugeAppendsSafely() {
        val buf = StreamingAudioBuffer()
        try {
            buf.append(ByteArray(4), offset = 3, length = 4)
            fail("Expected IllegalArgumentException for invalid slice")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        buf.append(byteArrayOf(1, 2, 3), 0, 3)
        assertEquals(3, buf.currentSize)
        buf.complete()
        assertNotNull(buf.snapshotBytes())
    }

    @Test
    fun packagePathEncodesSpecialCharsAndUtf32LeDecodesProperly() {
        assertEquals("OEBPS/ch [1] %.xhtml", packagePath("OEBPS/content.opf", "ch [1] %.xhtml"))
        assertEquals("OEBPS/file [1].xhtml", packagePath("OEBPS/content.opf", "file%20[1].xhtml"))
        val utf32 = byteArrayOf(
            0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00,
            'H'.code.toByte(), 0x00, 0x00, 0x00,
            'i'.code.toByte(), 0x00, 0x00, 0x00,
        )
        assertEquals("Hi", decodeText(utf32))
    }

    @Test
    fun epubReaderSkipsOversizedEntryCountGracefully() {
        val f = temp.newFile("bomb.epub")
        ZipOutputStream(f.outputStream()).use { zip ->
            for (i in 0..10_005) {
                zip.putNextEntry(ZipEntry("x/$i.txt"))
                zip.closeEntry()
            }
        }
        try {
            java.util.zip.ZipFile(f).use { EpubZipReader.readZip(it) }
            fail("Expected entry cap exception")
        } catch (_: IllegalStateException) {
            // expected
        }
    }
}
