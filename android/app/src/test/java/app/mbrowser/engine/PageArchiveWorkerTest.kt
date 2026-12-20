package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class PageArchiveWorkerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writeFallbackArchiveZipEmbedsExtractedImagesAndCountsSkippedEntries() {
        val dir = tempFolder.newFolder("arch-worker")
        val zipFile = File(dir, "page.zip")
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val validB64 = Base64.getEncoder().encodeToString(pngHeader)
        val imagesJson = """
            [
              {"filename": "img_0", "data": "$validB64"},
              {"filename": "img_1", "data": "not-valid-base64!!!"},
              {"filename": "../evil", "data": ""}
            ]
        """.trimIndent()
        val html = """
            <html><body>
              <img src="assets/img_0.asset" />
              <img src="assets/img_1.asset" />
            </body></html>
        """.trimIndent()
        val payload = ArchiveWorkInput(
            htmlSnapshot = html,
            stateJson = """{"formatVersion":4}""",
            outputPath = zipFile.absolutePath,
            inlineCss = "body { color: #111; }",
            url = "https://example.com/article",
            title = "Article",
            imagesJson = imagesJson,
        )

        val skipped = writeFallbackArchiveZip(zipFile, payload)
        assertEquals(2, skipped)
        assertTrue(zipFile.isFile && zipFile.length() > 0L)

        ZipFile(zipFile).use { zip ->
            assertTrue(zip.getEntry("assets/img_0.png") != null)
            assertTrue(zip.getEntry("styles.css") != null)
            val indexHtml = zip.getInputStream(zip.getEntry("index.html")).bufferedReader().readText()
            assertTrue(indexHtml.contains("assets/img_0.png"))
            assertFalse(indexHtml.contains("assets/img_0.asset"))
        }

        val viewerOut = File(dir, "viewer.html")
        val prepared = OfflinePageFiles.prepare(zipFile, viewerOut, zipped = true)
        val rendered = prepared.readText()
        assertTrue(rendered.contains("data:image/png;base64,$validB64"))
    }
}
