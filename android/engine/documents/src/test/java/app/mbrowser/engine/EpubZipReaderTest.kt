package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class EpubZipReaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun readsEpub3NavOpfMetadataCoverSeriesAndInlineImages() {
        val epubFile = temp.newFile("sample3.epub")
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02)
        ZipOutputStream(FileOutputStream(epubFile)).use { zip ->
            writeEntry(zip, "mimetype", "application/epub+zip".toByteArray())
            writeEntry(
                zip,
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
            )
            writeEntry(
                zip,
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <metadata>
                    <dc:title>Звёздный путь</dc:title>
                    <dc:creator>Иван Петров</dc:creator>
                    <dc:description>Краткая аннотация книги.</dc:description>
                    <dc:language>ru</dc:language>
                    <meta property="belongs-to-collection">Хроники</meta>
                    <meta property="group-position">2</meta>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="cover-img" href="images/cover.png" media-type="image/png" properties="cover-image"/>
                    <item id="ill-1" href="images/fig1.png" media-type="image/png"/>
                    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>""".trimIndent().toByteArray(),
            )
            writeEntry(
                zip,
                "OEBPS/nav.xhtml",
                """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
                  <nav epub:type="toc"><ol><li><a href="text/ch1.xhtml">Пролог: Буря</a></li></ol></nav>
                </body></html>""".toByteArray(),
            )
            writeEntry(
                zip,
                "OEBPS/text/ch1.xhtml",
                """<html><body>
                  <h2>Подзаголовок</h2>
                  <blockquote>Цитата мудреца</blockquote>
                  <p>Основной абзац главы про корабль.</p>
                  <img src="../images/fig1.png" alt="Схема корабля"/>
                </body></html>""".toByteArray(),
            )
            writeEntry(zip, "OEBPS/images/cover.png", pngBytes)
            writeEntry(zip, "OEBPS/images/fig1.png", pngBytes)
        }

        val doc = ZipFile(epubFile).use { EpubZipReader.readZip(it) }
        val meta = doc.bookMeta
        assertNotNull(meta)
        assertEquals("Звёздный путь", meta?.title)
        assertEquals(listOf("Иван Петров"), meta?.authors)
        assertEquals("Краткая аннотация книги.", meta?.annotation)
        assertEquals("ru", meta?.language)
        assertEquals("Хроники", meta?.sequenceName)
        assertEquals("2", meta?.sequenceNumber)
        assertEquals("OEBPS/images/cover.png", meta?.coverImageId)
        assertEquals(1, doc.sections.size)
        val sec = doc.sections.first()
        assertEquals("Пролог: Буря", sec.title)
        assertTrue(sec.paragraphs.any { it.kind == BookParagraphKind.SUBTITLE && it.text == "Подзаголовок" })
        assertTrue(sec.paragraphs.any { it.kind == BookParagraphKind.CITE && it.text == "Цитата мудреца" })
        assertTrue(sec.paragraphs.any { it.kind == BookParagraphKind.IMAGE && it.imageId == "OEBPS/images/fig1.png" })
    }

    @Test
    fun readsEpub2NcxAndBypassesLegacy32MiBZipLimit() {
        val epubFile = temp.newFile("large2.epub")
        ZipOutputStream(FileOutputStream(epubFile)).use { zip ->
            writeEntry(zip, "META-INF/container.xml", """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""".toByteArray())
            writeEntry(
                zip,
                "book.opf",
                """<package xmlns="http://www.idpf.org/2007/opf" version="2.0" xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <metadata><dc:title>Старая книга</dc:title><meta name="cover" content="cov"/></metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="cov" href="cover.jpg" media-type="image/jpeg"/>
                    <item id="s1" href="ch1.html" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx"><itemref idref="s1"/></spine>
                </package>""".trimIndent().toByteArray(),
            )
            writeEntry(
                zip,
                "toc.ncx",
                """<ncx><navMap><navPoint id="n1"><navLabel><text>Часть первая</text></navLabel><content src="ch1.html"/></navPoint></navMap></ncx>""".toByteArray(),
            )
            writeEntry(zip, "cover.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
            writeEntry(zip, "ch1.html", """<html><body><p>Текст большой книги без лимита 32 МБ.</p></body></html>""".toByteArray())

            // Add an unreferenced 33 MiB stored dummy binary entry so total archive size exceeds 32 MiB
            val dummy = ByteArray(33 * 1024 * 1024)
            val crc = CRC32().apply { update(dummy) }
            val entry = ZipEntry("assets/huge_video_or_font.bin").apply {
                method = ZipEntry.STORED
                size = dummy.size.toLong()
                compressedSize = dummy.size.toLong()
                this.crc = crc.value
            }
            zip.putNextEntry(entry)
            zip.write(dummy)
            zip.closeEntry()
        }

        assertTrue(epubFile.length() > 32L * 1024 * 1024)
        val doc = ZipFile(epubFile).use { EpubZipReader.readZip(it) }
        assertEquals("Старая книга", doc.bookMeta?.title)
        assertEquals("cover.jpg", doc.bookMeta?.coverImageId)
        assertEquals("Часть первая", doc.sections.first().title)
        assertTrue(doc.sections.first().text.contains("32 МБ"))
    }

    private fun writeEntry(zip: ZipOutputStream, name: String, data: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(data)
        zip.closeEntry()
    }
}
