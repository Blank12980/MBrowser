package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDocumentsTest {
    @Test
    fun csvDelimiterIgnoresPunctuationInsideQuotedFields() {
        val crlf = "${'\r'}${'\n'}"
        assertEquals(
            listOf(listOf("Name", "a;b;c"), listOf("one${crlf}two", """She said "hi"""")),
            parseSeparatedRows(
                """Name,"a;b;c"${crlf}"one${crlf}two","She said ""hi""${'"'}$crlf""",
                tabSeparated = false,
            ),
        )
    }

    @Test
    fun tsvPreservesTrailingAndQuotedEmptyCells() {
        val tab = '\t'
        val nl = '\n'
        assertEquals(
            listOf(listOf("a", "", ""), listOf("")),
            parseSeparatedRows("a${tab}${tab}${nl}\"\"", tabSeparated = true),
        )
    }

    @Test
    fun rtfExtractorHandlesCyrillicUnicodeAndSkipsFontTable() {
        val sample = """{\rtf1\ansi\ansicpg1251{\fonttbl{\f0 Times New Roman;}}\uc1\u1055?\u1088?\u1080?\u1074?\u1077?\u1090?\par\'cc\'e8\'f0}"""
        val text = readRtfText(sample.toByteArray(Charsets.ISO_8859_1))
        assertTrue(text.contains("Привет"))
        assertTrue(text.contains("Мир"))
        assertFalse(text.contains("Times New Roman"))
    }

    @Test
    fun supportsCommonDocumentAndEbookFormats() {
        val supported = listOf(
            "notes.md", "report.pdf", "doc.docx", "sheet.xlsx", "deck.pptx",
            "letter.rtf", "draft.odt", "book.epub", "novel.fb2", "novel.fb2.zip",
            "reader.mobi", "book.azw3", "page.html", "data.csv",
        )
        supported.forEach { name ->
            assertTrue("Expected supported: $name", supportsLocalDocument(name))
        }
        assertFalse(supportsLocalDocument("archive.exe"))
    }

    @Test
    fun blankDocumentSourceStartsInEditModeWithUtf8Bytes() {
        val blank = LocalDocumentSource.blank("Заметка.md", "# План")
        assertTrue(blank.startInEditMode)
        assertEquals("md", blank.extension)
        assertEquals("# План", blank.bytes?.toString(Charsets.UTF_8))
    }
}
