package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.util.Base64

class Fb2ParserTest {
    @Test
    fun parsesBrokenMailtoEntitiesAndUndeclaredNamespacePrefixes() {
        // Reproduces the exact crash from the screenshot:
        // unterminated entity ref inside/after <a l:href='mailto:anniemckee1@aol.com'> & bare '&'
        val fb2 = """
            <?xml version="1.0" encoding="utf-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
              <description>
                <title-info>
                  <book-title>Эмоциональное лидерство</book-title>
                  <author><first-name>Дэниел</first-name><last-name>Гоулман</last-name></author>
                  <lang>ru</lang>
                </title-info>
              </description>
              <body>
                <section>
                  <title><p>Глава 1</p></title>
                  <p>Контакты: <a l:href='mailto:anniemckee1@aol.com?subject=hi&body=test'>anniemckee1@aol.com &amp; партнёры & команда</a>.</p>
                  <p>Тире &mdash; кавычки &laquo;тест&raquo;&nbsp;и многоточие&hellip;</p>
                </section>
              </body>
            </FictionBook>
        """.trimIndent()

        val doc = Fb2Parser.parse(fb2.toByteArray(Charsets.UTF_8))
        assertEquals(DocumentFormat.BOOK, doc.format)
        assertEquals("Эмоциональное лидерство", doc.bookMeta?.title)
        assertEquals(listOf("Дэниел Гоулман"), doc.bookMeta?.authors)
        assertEquals(1, doc.sections.size)
        val sec = doc.sections.first()
        assertEquals("Глава 1", sec.title)
        assertTrue(sec.text.contains("anniemckee1@aol.com & партнёры & команда"))
        assertTrue(sec.text.contains("Тире — кавычки «тест»"))
        assertTrue(sec.text.contains("многоточие…"))
        assertTrue(sec.text.contains("\n\n"))
    }

    @Test
    fun decodesWindows1251DeclaredEncodingCorrectly() {
        val fb2 = """
            <?xml version="1.0" encoding="windows-1251"?>
            <FictionBook>
              <description><title-info><book-title>Заголовок на русском</book-title></title-info></description>
              <body>
                <section>
                  <title><p>Пролог</p></title>
                  <p>Первый абзац текста в кодировке cp1251.</p>
                  <p>Второй абзац текста.</p>
                </section>
              </body>
            </FictionBook>
        """.trimIndent()

        val bytes = fb2.toByteArray(Charset.forName("windows-1251"))
        val doc = Fb2Parser.parse(bytes)
        assertEquals("Заголовок на русском", doc.bookMeta?.title)
        assertEquals("Пролог", doc.sections.first().title)
        assertTrue(doc.sections.first().text.contains("Первый абзац текста в кодировке cp1251."))
        assertTrue(doc.sections.first().text.contains("Второй абзац текста."))
    }

    @Test
    fun indexesNestedChaptersExtractsFootnotesAndBinaryImages() {
        val fakePng = ByteArray(64) { (it + 1).toByte() }
        val b64 = Base64.getEncoder().encodeToString(fakePng)
        val fb2 = """
            <?xml version="1.0" encoding="utf-8"?>
            <FictionBook>
              <description>
                <title-info>
                  <book-title>Большая книга</book-title>
                  <author><first-name>Иван</first-name><last-name>Петров</last-name></author>
                  <coverpage><image l:href="#cover.png"/></coverpage>
                  <annotation><p>Краткое описание.</p></annotation>
                  <sequence name="Серия" number="2"/>
                </title-info>
              </description>
              <body>
                <section>
                  <title><p>Часть I</p></title>
                  <section>
                    <title><p>Глава 1</p></title>
                    <epigraph><p>Эпиграф к главе.</p></epigraph>
                    <p>Текст сноски<a l:href="#n_1" type="note">[1]</a> и обычное предложение.</p>
                    <image l:href="#ill1.png"/>
                  </section>
                  <section>
                    <title><p>Глава 2</p></title>
                    <p>Текст второй главы.</p>
                  </section>
                </section>
              </body>
              <body name="notes">
                <section id="n_1"><title><p>1</p></title><p>Пояснение к первой сноске.</p></section>
              </body>
              <binary id="cover.png" content-type="image/png">$b64</binary>
              <binary id="ill1.png" content-type="image/png">$b64</binary>
            </FictionBook>
        """.trimIndent()

        val doc = Fb2Parser.parse(fb2.toByteArray(Charsets.UTF_8))
        val meta = doc.bookMeta
        assertNotNull(meta)
        assertEquals("cover.png", meta?.coverImageId)
        assertEquals("Краткое описание.", meta?.annotation)
        assertEquals("Серия", meta?.sequenceName)
        assertEquals("2", meta?.sequenceNumber)
        assertEquals("Пояснение к первой сноске.", meta?.footnotes?.get("n_1"))
        assertEquals(2, doc.images.size)

        // Part I (level 0) -> Глава 1 (level 1) -> Глава 2 (level 1)
        assertEquals(3, doc.sections.size)
        assertEquals("Часть I", doc.sections[0].title)
        assertEquals(0, doc.sections[0].level)
        assertEquals("Глава 1", doc.sections[1].title)
        assertEquals(1, doc.sections[1].level)
        assertEquals("Глава 2", doc.sections[2].title)
        assertEquals(1, doc.sections[2].level)

        val ch1Paras = doc.sections[1].paragraphs
        assertTrue(ch1Paras.any { it.kind == BookParagraphKind.EPIGRAPH && it.text.contains("Эпиграф") })
        assertTrue(ch1Paras.any { it.footnoteIds.contains("n_1") })
        assertTrue(ch1Paras.any { it.kind == BookParagraphKind.IMAGE && it.imageId == "ill1.png" })
        assertTrue(doc.sections[2].charOffsetStart > doc.sections[1].charOffsetStart)
    }

    @Test
    fun recoversGracefullyFromSeverelyMalformedTagsAndUnclosedEntities() {
        val malformed = """
            <FictionBook><body><section><title>Сломанный XML</title>
            <p>Выражение x < y & a < b без закрытия &amp и &unknown_entity; внутри текста.
            <p>Второй абзац без закрывающего тега.
            </body>
        """.trimIndent()

        val doc = Fb2Parser.parse(malformed.toByteArray(Charsets.UTF_8))
        assertFalse(doc.sections.isEmpty())
        val combined = doc.sections.joinToString("\n") { it.text }
        assertTrue(combined.contains("Выражение x < y & a < b"))
        assertTrue(combined.contains("Второй абзац без закрывающего тега."))
    }
}
