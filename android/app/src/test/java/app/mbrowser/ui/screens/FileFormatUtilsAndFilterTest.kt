package app.mbrowser.ui.screens

import app.mbrowser.engine.AppLocaleManager
import app.mbrowser.ui.theme.DefaultDarkExtended
import app.mbrowser.ui.theme.DefaultLightExtended
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.engine.resolveExternalContentLength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class FileFormatUtilsAndFilterTest {
    @Test
    fun formatFileSizeRuFormatsOptimalUnitsInDefaultAndRussianLocales() {
        val prevLocale = Locale.getDefault()
        AppLocaleManager.resetForTests()
        try {
            Locale.setDefault(Locale.US)
            assertEquals("0 B", formatFileSizeRu(0L))
            assertEquals("1 B", formatFileSizeRu(1L))
            assertEquals("2 B", formatFileSizeRu(2L))
            assertEquals("98 B", formatFileSizeRu(98L))
            assertEquals("120 KB", formatFileSizeRu(120L * 1024L))
            assertEquals("9.8 MB", formatFileSizeRu((9.8 * 1024.0 * 1024.0).toLong()))
            assertEquals("1.3 GB", formatFileSizeRu((1.3 * 1024.0 * 1024.0 * 1024.0).toLong()))

            Locale.setDefault(Locale.forLanguageTag("ru"))
            assertEquals("9,8 MB", formatFileSizeRu((9.8 * 1024.0 * 1024.0).toLong()))
        } finally {
            Locale.setDefault(prevLocale)
            AppLocaleManager.resetForTests()
        }
    }

    @Test
    fun fileExtensionLabelAndTypeIconClassifyMediaAndDocuments() {
        assertEquals("JPEG", fileExtensionLabel("photo.jpeg"))
        assertEquals("PDF", fileExtensionLabel("book.pdf"))
        assertEquals("EPUB", fileExtensionLabel("novel.epub"))

        assertEquals(MBrowserIcons.Image, fileTypeIcon("pic.webp"))
        assertEquals(MBrowserIcons.File, fileTypeIcon("manual.pdf"))
        assertEquals(MBrowserIcons.Book, fileTypeIcon("chapter.epub"))
        assertEquals(MBrowserIcons.File, fileTypeIcon("notes.docx"))
        assertEquals(MBrowserIcons.Video, fileTypeIcon("clip.mp4"))
        assertEquals(MBrowserIcons.Audio, fileTypeIcon("track.mp3"))
        assertEquals(MBrowserIcons.Archive, fileTypeIcon("bundle.zip"))
    }

    @Test
    fun readerColorFilterBuildsMatricesAndReadablePalettes() {
        assertNull(ReaderColorFilter.ORIGINAL.toComposeColorFilter())
        assertNotNull(ReaderColorFilter.GRAYSCALE.toComposeColorFilter())
        assertNotNull(ReaderColorFilter.HIGH_CONTRAST_BW.toComposeColorFilter())
        assertNotNull(ReaderColorFilter.SEPIA.toComposeColorFilter())
        assertNotNull(ReaderColorFilter.INVERTED.toComposeColorFilter())

        val hc = ReaderColorFilter.HIGH_CONTRAST_BW.applyToPalette(DefaultLightExtended)
        assertTrue(hc.isHighContrast)
        assertFalse(hc.isDark)
        assertEquals(1f, hc.canvas.red, 0.001f)
        assertEquals(1f, hc.canvas.green, 0.001f)
        assertEquals(1f, hc.canvas.blue, 0.001f)
        assertEquals(0f, hc.ink.red, 0.001f)
        assertEquals(0f, hc.ink.green, 0.001f)
        assertEquals(0f, hc.ink.blue, 0.001f)

        val sepia = ReaderColorFilter.SEPIA.applyToPalette(DefaultLightExtended)
        assertFalse(sepia.isDark)
        assertTrue(sepia.canvas.red > sepia.canvas.blue)

        val inverted = ReaderColorFilter.INVERTED.applyToPalette(DefaultLightExtended)
        assertTrue(inverted.isDark)

        val darkGray = ReaderColorFilter.GRAYSCALE.applyToPalette(DefaultDarkExtended)
        assertTrue(darkGray.isDark)
        assertEquals(darkGray.canvas.red, darkGray.canvas.green, 0.001f)
        assertEquals(darkGray.canvas.green, darkGray.canvas.blue, 0.001f)
    }

    @Test
    fun resolveExternalContentLengthHonorsIdentityEncodingAndRejectsCompressedSizes() {
        assertEquals(42L, resolveExternalContentLength(mapOf("Content-Length" to "42")))
        assertEquals(42L, resolveExternalContentLength(mapOf("content-length" to " 42 ", "Content-Encoding" to "identity")))
        assertEquals(-1L, resolveExternalContentLength(mapOf("Content-Length" to "42", "content-encoding" to "gzip")))
        assertEquals(-1L, resolveExternalContentLength(mapOf("Content-Length" to "42", "Content-Encoding" to "br")))
        assertEquals(-1L, resolveExternalContentLength(mapOf("Content-Length" to "-5")))
        assertEquals(-1L, resolveExternalContentLength(emptyMap()))
    }
}
