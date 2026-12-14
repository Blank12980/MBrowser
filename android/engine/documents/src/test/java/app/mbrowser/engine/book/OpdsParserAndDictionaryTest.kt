package app.mbrowser.engine.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpdsParserAndDictionaryTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun parsesOpds1AtomAndOpenSearchAndResolvesRelativeLinks() {
        val atomXml = """<?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:opds="http://opds-spec.org/2010/catalog">
              <title>Главлит Каталог</title>
              <subtitle>Классика</subtitle>
              <link rel="self" href="/opds"/>
              <link rel="next" href="/opds?page=2"/>
              <link rel="search" type="application/opensearchdescription+xml" href="/opds/search.xml"/>
              <entry>
                <id>urn:book:42</id>
                <title>Война и мир</title>
                <author><name>Лев Толстой</name></author>
                <summary>&lt;p&gt;Роман-эпопея&lt;/p&gt;</summary>
                <link rel="http://opds-spec.org/image" href="/covers/42.jpg"/>
                <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/dl/42.epub"/>
                <link rel="http://opds-spec.org/acquisition/open-access" type="application/fb2+zip" href="/dl/42.fb2.zip"/>
              </entry>
              <entry>
                <id>urn:nav:sci</id>
                <title>Фантастика</title>
                <link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/opds/scifi"/>
              </entry>
            </feed>
        """.trimIndent().toByteArray()

        val feed = OpdsParser.parse(atomXml, "application/atom+xml", "https://lib.example.org/opds")
        assertEquals("Главлит Каталог", feed.title)
        assertEquals("Классика", feed.subtitle)
        assertEquals("https://lib.example.org/opds?page=2", feed.nextPageUrl)
        assertEquals("https://lib.example.org/opds/search.xml", feed.openSearchDescriptionUrl)
        assertEquals(2, feed.entries.size)

        val book = feed.entries[0]
        assertEquals(listOf("Лев Толстой"), book.authors)
        assertEquals("https://lib.example.org/covers/42.jpg", book.coverUrl)
        assertEquals(2, book.acquisitionLinks.size)
        assertEquals("EPUB", OpdsParser.formatLabelForLink(book.acquisitionLinks[0]))
        assertEquals("FB2.ZIP", OpdsParser.formatLabelForLink(book.acquisitionLinks[1]))

        val nav = feed.entries[1]
        assertEquals("https://lib.example.org/opds/scifi", nav.navigationHref)

        val openSearchXml = """<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/">
            <Url type="application/atom+xml;profile=opds-catalog" template="/opds/search?q={searchTerms}&amp;lang=ru"/>
        </OpenSearchDescription>""".toByteArray()
        val tpl = OpdsParser.parseOpenSearchTemplate(openSearchXml, "https://lib.example.org/opds/search.xml")
        assertEquals("https://lib.example.org/opds/search?q={searchTerms}&lang=ru", tpl)
        assertEquals(
            "https://lib.example.org/opds/search?q=%D0%BC%D0%BE%D1%80%D0%B5&lang=ru",
            OpdsParser.expandSearchTemplate(requireNotNull(tpl), "море"),
        )
    }

    @Test
    fun parsesOpds2ReadiumJsonFeed() {
        val json = """{
          "metadata": { "title": "OPDS 2 Feed" },
          "links": [
            { "rel": "next", "href": "/v2?p=2" },
            { "rel": "search", "href": "/v2/search?q={searchTerms}" }
          ],
          "navigation": [
            { "title": "All Books", "href": "/v2/all" }
          ],
          "publications": [
            {
              "metadata": {
                "identifier": "pub-1",
                "title": "Dune",
                "author": [{"name": "Frank Herbert"}],
                "description": "Arrakis desert planet"
              },
              "images": [{ "rel": "cover", "href": "covers/dune.jpg" }],
              "links": [{ "rel": "http://opds-spec.org/acquisition", "type": "application/epub+zip", "href": "books/dune.epub" }]
            }
          ]
        }""".toByteArray()

        val feed = OpdsParser.parse(json, "application/opds+json", "https://readium.example/catalog/")
        assertTrue(feed.isOpds2)
        assertEquals("OPDS 2 Feed", feed.title)
        assertEquals("https://readium.example/v2?p=2", feed.nextPageUrl)
        assertEquals("https://readium.example/v2/search?q={searchTerms}", feed.searchUrlTemplate)
        assertEquals(2, feed.entries.size)
        assertEquals("All Books", feed.entries[0].title)
        val pub = feed.entries[1]
        assertEquals("Dune", pub.title)
        assertEquals(listOf("Frank Herbert"), pub.authors)
        assertEquals("https://readium.example/catalog/covers/dune.jpg", pub.coverUrl)
        assertEquals("https://readium.example/catalog/books/dune.epub", pub.acquisitionLinks.first().href)
    }

    @Test
    fun offlineDictionaryLemmatizesBuiltInImportsCustomAndExtractsWords() {
        val dir = temp.newFolder("dict_store")
        OfflineWordDictionary.clearCustomDictionary(dir)

        val direct = OfflineWordDictionary.lookup(dir, "book")
        assertNotNull(direct)
        assertTrue(direct?.definition.orEmpty().contains("книга"))

        val inflected = OfflineWordDictionary.lookup(dir, "went")
        assertEquals("go", inflected?.matchedLemma)

        val stem = OfflineWordDictionary.lookup(dir, "stories")
        assertEquals("story", stem?.matchedLemma)

        val running = OfflineWordDictionary.lookup(dir, "running")
        assertEquals("run", running?.matchedLemma)

        val dslPayload = """
            #NAME "Demo"
            book
            	[m1]пользовательский перевод книги[/m]
            starship
            	[b]звездолёт[/b]
        """.trimIndent().toByteArray()
        val importedCount = OfflineWordDictionary.importDictionaryBytes(dir, "lingvo.dsl", dslPayload)
        assertEquals(2, importedCount)
        assertEquals(2, OfflineWordDictionary.customEntryCount(dir))

        val overrideHit = OfflineWordDictionary.lookup(dir, "book")
        assertEquals("Personal dictionary", overrideHit?.sourceLabel)
        assertEquals("пользовательский перевод книги", overrideHit?.definition)
        assertEquals("звездолёт", OfflineWordDictionary.lookup(dir, "starship")?.definition)

        val sample = "Привет, \"wonderful\" — мир!"
        assertEquals("wonderful", OfflineWordDictionary.extractWordAtOffset(sample, 12))
        assertEquals("привет", OfflineWordDictionary.extractWordAtOffset(sample, 2))
        assertNull(OfflineWordDictionary.extractWordAtOffset(sample, 6))

        OfflineWordDictionary.clearCustomDictionary(dir)
        assertEquals(0, OfflineWordDictionary.customEntryCount(dir))
    }
}
