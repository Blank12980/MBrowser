package app.mbrowser.data

import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.TranslatedBlockResultDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTranslationCacheTest {
    private val disk = mutableMapOf<Pair<String, String>, ByteArray>()

    private fun cache() = PageTranslationCache(
        readDisk = { host, key -> disk[host to key] ?: ByteArray(0) },
        writeDisk = { host, key, _, bytes -> disk[host to key] = bytes },
    )

    private fun key(
        cache: PageTranslationCache,
        profile: String = "personal",
        language: String = "ru",
        url: String = "https://example.org/article",
        privateTabId: String? = null,
    ) = cache.pageKey(profile, "example.org", url, language, privateTabId)

    @Test
    fun identicalPageHitsAfterRestartWithDifferentDomIds() {
        val first = cache()
        val page = key(first)
        val initial = first.lookupText(page, listOf(TextBlockInputDto("old", "Welcome")))
        assertEquals(1, initial.missing.size)
        first.storeText(page, initial, listOf(TranslatedBlockResultDto("old", "Добро пожаловать")))

        val reopened = cache()
        val second = reopened.lookupText(
            key(reopened, url = "https://example.org/article#section"),
            listOf(TextBlockInputDto("new", "Welcome")),
        )
        assertTrue(second.missing.isEmpty())
        assertEquals(listOf(TranslatedBlockResultDto("new", "Добро пожаловать")), second.cached)
    }

    @Test
    fun onlyChangedBlocksAreMissingAndIncompleteResultsAreRetried() {
        val cache = cache()
        val page = key(cache)
        val first = listOf(TextBlockInputDto("a", "Heading"), TextBlockInputDto("b", "First version"))
        cache.storeText(page, cache.lookupText(page, first), listOf(
            TranslatedBlockResultDto("a", "Заголовок"),
            TranslatedBlockResultDto("b", "Первая версия"),
        ))
        val changed = listOf(TextBlockInputDto("c", "Second version"), TextBlockInputDto("d", "Heading"))
        val plan = cache.lookupText(page, changed)
        assertEquals(listOf(TranslatedBlockResultDto("d", "Заголовок")), plan.cached)
        assertEquals(listOf(changed.first()), plan.missing)
        cache.storeText(page, plan, listOf(TranslatedBlockResultDto("c", "")))
        assertEquals(listOf(changed.first()), cache.lookupText(page, changed).missing)
        cache.storeText(page, plan, listOf(TranslatedBlockResultDto("c", "Вторая версия")))
        assertTrue(cache.lookupText(page, changed).missing.isEmpty())
        assertTrue(cache.lookupText(page, first).missing.isEmpty())
    }

    @Test
    fun noTranslationDecisionIsCachedOnlyForTheExactPage() {
        val cache = cache()
        val page = key(cache)
        val blocks = listOf(TextBlockInputDto("a", "Русский текст"))
        cache.storeText(page, cache.lookupText(page, blocks), emptyList(), needsNoTranslation = true)
        val same = cache.lookupText(page, blocks)
        assertTrue(same.cachedNoOp)
        assertTrue(same.missing.isEmpty())
        assertEquals(1, cache.lookupText(page, listOf(TextBlockInputDto("a", "English text"))).missing.size)
    }

    @Test
    fun changedPageDoesNotReuseAmbiguousTranslationsOfRepeatedText() {
        val cache = cache()
        val page = key(cache)
        val blocks = listOf(TextBlockInputDto("a", "File"), TextBlockInputDto("b", "File"))
        cache.storeText(page, cache.lookupText(page, blocks), listOf(
            TranslatedBlockResultDto("a", "Файл"), TranslatedBlockResultDto("b", "Подать"),
        ))
        assertEquals(2, cache.lookupText(page, blocks).cached.size)
        assertTrue(cache.lookupText(page, blocks.take(1)).cached.isEmpty())
    }

    @Test
    fun profilesLanguagesAndPrivateTabsHaveSeparateCaches() {
        val cache = cache()
        val blocks = listOf(TextBlockInputDto("a", "Welcome"))
        val text = listOf(TranslatedBlockResultDto("a", "Добро пожаловать"))
        val private = key(cache, privateTabId = "private-tab")
        cache.storeText(private, cache.lookupText(private, blocks), text)
        assertTrue(cache.lookupText(private, blocks).missing.isEmpty())
        assertTrue(disk.isEmpty())
        cache.closePrivateTab("private-tab")
        assertTrue(cache.lookupText(key(cache, privateTabId = "private-tab"), blocks).cached.isEmpty())

        val page = key(cache)
        cache.storeText(page, cache.lookupText(page, blocks), text)
        for (other in listOf(
            key(cache, profile = "work"),
            key(cache, language = "de"),
            key(cache, url = "https://example.org/other"),
        )) {
            assertTrue(cache.lookupText(other, blocks).cached.isEmpty())
        }
    }

    @Test
    fun sameImageBytesShareRedrawAcrossPagesAndImageIds() {
        val cache = cache()
        val mode = TranslationMode.MODE_C_TEXT_AND_IMAGE_GEN
        val photo = byteArrayOf(1, 2, 3)
        val keyOnSite = cache.imageKey(mode, photo, "Alt on site", 1200, 80)
        val keyInArchive = cache.imageKey(mode, photo, "Different alt offline", 1200, 80)
        val changed = cache.imageKey(mode, byteArrayOf(1, 2, 4), "Alt on site", 1200, 80)
        val scope = cache.imageScope("personal", "ru", null)
        val image = "data:image/jpeg;base64,YQ=="
        cache.storeRedraw(scope, keyOnSite, image)
        val reopened = cache()
        assertEquals(image, reopened.lookupRedraw(reopened.imageScope("personal", "ru", null), keyInArchive))
        assertEquals(null, reopened.lookupRedraw(reopened.imageScope("personal", "ru", null), changed))
        assertEquals(null, reopened.lookupRedraw(reopened.imageScope("personal", "en", null), keyInArchive))
        assertEquals(null, reopened.lookupRedraw(reopened.imageScope("personal", "ru", "private"), keyInArchive))
    }

    @Test
    fun imageKeysUseActualContentAndClearingInvalidatesInFlightWrites() {
        val cache = cache()
        val page = key(cache)
        val mode = TranslationMode.MODE_B_TEXT_AND_BLOCKS
        val before = cache.imageKey(mode, byteArrayOf(1, 2, 3), "Caption", 1200, 80)
        val after = cache.imageKey(mode, byteArrayOf(1, 2, 4), "Caption", 1200, 80)
        assertNotEquals(before, after)
        cache.storeOverlay(page, before, emptyList())
        assertEquals(emptyList<Any>(), cache.lookupOverlay(page, before))
        assertEquals(null, cache.lookupOverlay(page, after))
        cache.clear("example.org") { disk.clear() }
        cache.storeOverlay(page, before, emptyList())
        assertFalse(disk.isNotEmpty())
    }

    @Test
    fun hostPartitionedImageScopeUrlRenderKeyAndClosePrivateTabIsolation() {
        val cache = cache()
        val scopeSite = cache.imageScope("personal", "ru", null, host = "img-tr-manhwatop.com")
        val urlKey = cache.urlRenderKey("https://cdn.example/ch1/001.webp#v=2", "sig-v2")
        val urlKeySame = cache.urlRenderKey("https://cdn.example/ch1/001.webp", "sig-v2")
        assertEquals(urlKey, urlKeySame)

        val fakeWebp = "data:image/webp;base64,UklGRg=="
        cache.storeRedraw(scopeSite, urlKey, fakeWebp)

        // Closing a private tab must NOT invalidate regular disk-backed cache reads in progress
        cache.closePrivateTab("priv-1")
        assertEquals(fakeWebp, cache.lookupRedraw(scopeSite, urlKey))
        assertEquals(null, cache.lookupRedraw(cache.imageScope("personal", "ru", null, host = "img-tr-other.com"), urlKey))
    }
}
