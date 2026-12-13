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
}
