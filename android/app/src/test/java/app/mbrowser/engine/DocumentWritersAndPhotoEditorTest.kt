package app.mbrowser.engine

import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.ui.screens.MdBlock
import app.mbrowser.ui.screens.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class DocumentWritersAndPhotoEditorTest {
    @Test
    fun csvSerializerHandlesCommasQuotesAndNewlines() {
        val q = '"'
        val expectedQuoteLine = "${q}Сказал ${q}${q}Привет${q}${q}" + '\n' + "Строка 2${q}"
        val expectedCell = "Сказал ${q}Привет${q}" + '\n' + "Строка 2"
        val expectedQuotedName = "${q}Иван, И.${q}"
        val rows = listOf(
            listOf("Имя", "Описание", "Сумма"),
            listOf("Иван, И.", expectedCell, "100"),
        )
        val csv = LocalDocumentWriters.serializeSeparatedRows(rows, tsv = false)
        assertTrue(csv.contains(expectedQuotedName))
        assertTrue(csv.contains(expectedQuoteLine))
        val parsed = parseSeparatedRows(csv, tabSeparated = false)
        assertEquals(2, parsed.size)
        assertEquals("Иван, И.", parsed[1][0])
        assertEquals(expectedCell, parsed[1][1])
    }

    @Test
    fun ooxmlWritersProduceValidZipPackagesForDocxXlsxPptx() {
        val docxBytes = LocalDocumentWriters.writeDocxBytes(
            listOf(DocumentSection("Заголовок", "Первый абзац\nВторой абзац"))
        )
        val xlsxBytes = LocalDocumentWriters.writeXlsxBytes(
            listOf(DocumentSection("Лист 1", rows = listOf(listOf("A", "B"), listOf("1", "Текст"))))
        )
        val pptxBytes = LocalDocumentWriters.writePptxBytes(
            listOf(DocumentSection("Слайд 1", "Пункт один\nПункт два"))
        )

        fun zipEntryNames(bytes: ByteArray): Set<String> {
            val names = mutableSetOf<String>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    names += e.name
                    z.closeEntry()
                }
            }
            return names
        }

        val docxEntries = zipEntryNames(docxBytes)
        assertTrue("[Content_Types].xml" in docxEntries)
        assertTrue("word/document.xml" in docxEntries)

        val xlsxEntries = zipEntryNames(xlsxBytes)
        assertTrue("xl/workbook.xml" in xlsxEntries)
        assertTrue("xl/worksheets/sheet1.xml" in xlsxEntries)

        val pptxEntries = zipEntryNames(pptxBytes)
        assertTrue("ppt/presentation.xml" in pptxEntries)
        assertTrue("ppt/slides/slide1.xml" in pptxEntries)
    }

    @Test
    fun markdownParserParsesTablesCheckboxesAndCodeBlocks() {
        val md = """
            # Главный заголовок
            - [ ] Невыполнено
            - [x] Выполнено
            | Колонка 1 | Колонка 2 |
            | --- | --- |
            | 10 | 20 |
            ```kotlin
            val x = 42
            ```
        """.trimIndent()
        val blocks = parseMarkdownBlocks(md)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 1 && it.text == "Главный заголовок" })
        assertTrue(blocks.any { it is MdBlock.TaskItem && !it.checked && it.text == "Невыполнено" })
        assertTrue(blocks.any { it is MdBlock.TaskItem && it.checked && it.text == "Выполнено" })
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf("Колонка 1", "Колонка 2"), table.headers)
        assertEquals(listOf("10", "20"), table.rows.single())
        val code = blocks.filterIsInstance<MdBlock.CodeBlock>().single()
        assertEquals("kotlin", code.language)
        assertEquals("val x = 42", code.code)
    }

    @Test
    fun photoEditHistoryAndCropClampWorkReliably() {
        val history = PhotoEditHistory()
        assertFalse(history.canUndo)
        assertFalse(history.current.isModified)

        val next1 = history.current.copy(rotationQuarterTurns = 1, filter = PhotoFilterPreset.BW)
        history.commit(next1)
        assertTrue(history.canUndo)
        assertTrue(history.current.isModified)
        assertEquals(PhotoFilterPreset.BW, history.current.filter)

        val next2 = history.current.copy(flipHorizontal = true)
        history.commit(next2)
        assertEquals(true, history.undo().let { history.current.flipHorizontal == false && history.current.filter == PhotoFilterPreset.BW })
        assertTrue(history.canRedo)
        history.redo()
        assertTrue(history.current.flipHorizontal)

        val clamped = PhotoEditorEngine.clampCropRect(NormalizedRect(-0.5f, -0.2f, 2f, 1.5f), minSize = 0.1f)
        assertEquals(0f, clamped.left, 0.0001f)
        assertEquals(0f, clamped.top, 0.0001f)
        assertEquals(1f, clamped.right, 0.0001f)
        assertEquals(1f, clamped.bottom, 0.0001f)
    }
}
