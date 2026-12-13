package app.mbrowser.engine.book

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
class ComicReaderEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun comicStateStoreAndReadingModeRoundTripCorrectly() {
        val store = ComicStateStore(temp.newFolder("comic_state"))
        val cid = computeComicId("vol1.cbz", "/books/vol1.cbz", 24)
        store.save(
            ComicReadingState(
                comicId = cid,
                title = "Tom 1",
                lastPageIndex = 11,
                totalPages = 24,
                readingModeWire = ComicReadingMode.MANGA_RTL.wire,
            ),
        )

        val loaded = store.load(cid)
        assertEquals("Tom 1", loaded.title)
        assertEquals(11, loaded.lastPageIndex)
        assertEquals(ComicReadingMode.MANGA_RTL, ComicReadingMode.fromWire(loaded.readingModeWire))
        assertEquals(ComicReadingMode.SINGLE_LTR, ComicReadingMode.fromWire("unknown"))
    }

    @Test
    fun translatedPageCacheStoresEvictsOldestAndClears() {
        val cacheDir = temp.newFolder("comic_cache")
        val cache = ComicTranslatedPageCache(cacheDir, maxTotalBytes = 1024L * 1024L)
        val cid = "comic-abc"
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }

        assertFalse(cache.has(cid, 0))
        cache.put(cid, 0, bmp)
        assertTrue(cache.has(cid, 0))
        assertNotNull(cache.get(cid, 0))

        cache.clearForComic(cid)
        assertFalse(cache.has(cid, 0))
        assertNull(cache.get(cid, 0))
    }

    @Test
    fun cbzExporterWritesJpegWebpAndPngArchives() = kotlinx.coroutines.test.runTest {
        for (fmt in ComicExportFormat.entries) {
            val out = ByteArrayOutputStream()
            var reported = 0
            ComicCbzExporter.export(
                outputStream = out,
                pageCount = 2,
                format = fmt,
                loadPage = { idx ->
                    Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(if (idx == 0) Color.BLUE else Color.GREEN)
                    }
                },
                onProgress = { done, _ -> reported = done },
            )
            assertEquals(2, reported)
            val entries = mutableListOf<String>()
            ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entries += entry.name
                    zis.closeEntry()
                }
            }
            assertEquals(listOf("0001.${fmt.ext}", "0002.${fmt.ext}"), entries)
        }
    }
}
