package app.mbrowser.engine.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeriesGlossaryCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun extractsJapaneseKatakanaKanjiAndKoreanHangulProperNounsAndShortCjkTerms() {
        val cache = SeriesGlossaryCache(temp.newFolder("glossary"))

        val sources = listOf(
            "ナルトは走った。",
            "ナルトが叫んだ！",
            "魔王が城に現れた。",
            "魔王の力が強い。",
            "진우는 검을 들었다.",
            "진우가 웃었다.",
        )
        val translated = listOf(
            "Наруто побежал.",
            "Наруто закричал!",
            "Повелитель вернулся к魔王 в замок.",
            "Сила Повелителя велика.",
            "Джинву поднял меч.",
            "Джинву улыбнулся.",
        )

        val extracted = cache.extractProperNouns(sources, translated)
        assertEquals("Наруто", extracted["ナルト"])
        assertEquals("Джинву", extracted["진우"])
        assertTrue(extracted.containsKey("魔王"))

        // Two-character CJK names must survive update() whereas two-char Latin terms are skipped
        val stored = cache.update(
            "https://manga.example.com/series/solo/chapter-12",
            mapOf("魔王" to "Повелитель", "진우" to "Джинву", "hi" to "привет"),
        )
        assertEquals("Повелитель", stored["魔王"])
        assertEquals("Джинву", stored["진우"])
        assertFalse(stored.containsKey("hi"))

        // Reloading from another chapter of the same series hits the shared series glossary
        val reloaded = cache.load("https://manga.example.com/series/solo/chapter-13")
        assertEquals("Повелитель", reloaded["魔王"])
        assertEquals("Джинву", reloaded["진우"])
    }

    @Test
    fun skipsStopWordsAndKeepsIncognitoGlossaryInMemoryOnly() {
        val dir = temp.newFolder("glossary_incog")
        val cache = SeriesGlossaryCache(dir)
        val extracted = cache.extractProperNouns(
            listOf("Hello Arthur!", "Wait Arthur!"),
            listOf("Привет Артур!", "Подожди Артур!"),
        )
        assertEquals("Артур", extracted["Arthur"])
        assertFalse(extracted.containsKey("Hello"))

        cache.update("https://private.example/ch/1", mapOf("Arthur" to "Артур"), incognito = true)
        assertEquals(0, dir.listFiles()?.size ?: 0)
        assertEquals("Артур", cache.load("https://private.example/ch/2", incognito = true)["Arthur"])
    }

    @Test
    fun queryAndContentUrisDoNotCollideAndClearIncognitoPreservesDiskEntries() {
        val dir = temp.newFolder("glossary_keys")
        val cache = SeriesGlossaryCache(dir)

        val s1c1 = seriesKeyForUrl("https://reader.example/view?series=101&ch=1")
        val s1c2 = seriesKeyForUrl("https://reader.example/view?ch=2&series=101")
        val s2c1 = seriesKeyForUrl("https://reader.example/view?series=202&ch=1")
        assertEquals(s1c1, s1c2)
        assertFalse(s1c1 == s2c1)

        val c1 = seriesKeyForUrl("content://com.example.docs/book/%D0%90%D0%BB%D1%8C%D1%84%D0%B0")
        val c2 = seriesKeyForUrl("content://com.example.docs/book/%D0%91%D0%B5%D1%82%D0%B0")
        assertFalse(c1 == c2)

        cache.update("https://reader.example/view?series=101&ch=1", mapOf("Hero" to "Герой"), incognito = false)
        cache.update("https://reader.example/view?series=303&ch=1", mapOf("Secret" to "Тайна"), incognito = true)
        cache.clearIncognito()
        assertTrue(cache.load("https://reader.example/view?series=303&ch=1", incognito = true).isEmpty())
        assertEquals("Герой", cache.load("https://reader.example/view?series=101&ch=2", incognito = false)["Hero"])
    }
}
