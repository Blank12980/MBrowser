package app.mbrowser.engine

import android.graphics.Bitmap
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
class TabPreviewStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cachesNormalPreviewsOnDiskAndNeverPersistsIncognito() {
        val cacheRoot = tempFolder.newFolder("cache")
        val store = TabPreviewStore(cacheRoot)
        val src = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)

        store.put("tab-normal", src, incognito = false)
        store.put("tab-incog", src, incognito = true)
        store.flushDiskWritesForTest()

        val cachedNormal = store.get("tab-normal", incognito = false)
        assertNotNull(cachedNormal)
        assertEquals(320, cachedNormal!!.width)
        assertEquals(240, cachedNormal.height)

        assertTrue(File(cacheRoot, "tab_previews/tab-normal.jpg").isFile)
        assertFalse(File(cacheRoot, "tab_previews/tab-incog.jpg").exists())

        // Fresh store reads persisted normal preview, never incognito
        val freshStore = TabPreviewStore(cacheRoot)
        assertNotNull(freshStore.get("tab-normal", incognito = false))
        assertNull(freshStore.get("tab-incog", incognito = true))

        store.evict("tab-normal")
        assertFalse(File(cacheRoot, "tab_previews/tab-normal.jpg").exists())
        assertNull(store.get("tab-normal", incognito = false))
    }
}
