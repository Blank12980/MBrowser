package app.mbrowser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfflinePageFilesTest {
    @Test
    fun detectOfflineImageMimeSniffsImageBytesAndRejectsHtml() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
        val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val gif = "GIF89a...".toByteArray(Charsets.US_ASCII)
        val webp = "RIFF\u0010\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII)
        val avif = byteArrayOf(0, 0, 0, 24) + "ftypavif".toByteArray(Charsets.US_ASCII)
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray(Charsets.UTF_8)
        val htmlErr = "<!DOCTYPE html><html><body>403 Forbidden</body></html>".toByteArray(Charsets.UTF_8)
        val htmlTag = "<html><head></head></html>".toByteArray(Charsets.UTF_8)

        assertEquals("image/png", OfflinePageFiles.detectOfflineImageMime(png, "application/octet-stream"))
        assertEquals("image/jpeg", OfflinePageFiles.detectOfflineImageMime(jpg, ""))
        assertEquals("image/gif", OfflinePageFiles.detectOfflineImageMime(gif, "binary/octet-stream"))
        assertEquals("image/webp", OfflinePageFiles.detectOfflineImageMime(webp, "application/octet-stream"))
        assertEquals("image/avif", OfflinePageFiles.detectOfflineImageMime(avif, ""))
        assertEquals("image/svg+xml", OfflinePageFiles.detectOfflineImageMime(svg, "text/plain"))
        assertNull(OfflinePageFiles.detectOfflineImageMime(htmlErr, "image/jpeg"))
        assertNull(OfflinePageFiles.detectOfflineImageMime(htmlTag, "text/html"))
        assertNull(OfflinePageFiles.detectOfflineImageMime(ByteArray(0), "image/png"))
    }

    @Test
    fun applyPendingAssetsReplacesResolvedAndStripsUnresolved() {
        val html = """
            <html><body>
            <img src="mb-pending-asset://img_0" alt="p1">
            <img src="mb-pending-asset://img_0" alt="p1-dup">
            <img src="mb-pending-asset://img_1" alt="missing">
            <image xlink:href='mb-pending-asset://img_2'/>
            </body></html>
        """.trimIndent()

        val result = OfflinePageFiles.applyPendingAssetsToHtml(
            html = html,
            resolvedReplacements = mapOf("mb-pending-asset://img_0" to "data:image/webp;base64,QUJD"),
            unresolvedTokens = setOf("mb-pending-asset://img_1", "mb-pending-asset://img_2"),
        )

        assertFalse(result.contains("mb-pending-asset://"))
        assertEquals(2, Regex("data:image/webp;base64,QUJD").findAll(result).count())
        assertTrue(result.contains("""<img alt="missing">"""))
        assertTrue(result.contains("<image/>"))
    }

    @Test
    fun prepareExtractsZipAssetsIntoInlinedDataUrlsWithPolicy() {
        val tmpDir = Files.createTempDirectory("offline-test").toFile()
        try {
            val zipFile = File(tmpDir, "archive.zip")
            val outFile = File(tmpDir, "prepared.html")
            val webpBytes = "RIFF\u0004\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII)
            val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            val rawHtml = """<!doctype html><html><head><title>Ch</title></head><body><img src="assets/img_0.webp"><img src="assets/img_1.png"></body></html>"""

            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos).use { zip ->
                zip.putNextEntry(ZipEntry("index.html"))
                zip.write(rawHtml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("assets/img_0.webp"))
                zip.write(webpBytes)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("assets/img_1.png"))
                zip.write(pngBytes)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("assets/img_2.asset"))
                zip.write(webpBytes)
                zip.closeEntry()
            }
            val rawHtml2 = """<!doctype html><html><head><title>Ch</title></head><body><img src="assets/img_0.webp"><img src="assets/img_1.png"><img src="assets/img_2.asset"></body></html>"""
            zipFile.delete()
            ByteArrayOutputStream().also { baos2 ->
                ZipOutputStream(baos2).use { zip ->
                    zip.putNextEntry(ZipEntry("index.html"))
                    zip.write(rawHtml2.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("assets/img_0.webp"))
                    zip.write(webpBytes)
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("assets/img_1.png"))
                    zip.write(pngBytes)
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("assets/img_2.asset"))
                    zip.write(webpBytes)
                    zip.closeEntry()
                }
                zipFile.writeBytes(baos2.toByteArray())
            }
            val prepared = OfflinePageFiles.prepare(zipFile, outFile, zipped = true)
            val text = prepared.readText()
            assertTrue(text.contains("Content-Security-Policy"))
            assertEquals(2, Regex("data:image/webp;base64,").findAll(text).count())
            assertTrue(text.contains("data:image/png;base64,"))
            assertFalse(text.contains("assets/img_0.webp"))
            assertFalse(text.contains("assets/img_2.asset"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun offlinePageHttpServerServesRegisteredEntriesWithStrictCspAndRejectsUnauthorizedPaths() {
        val tmpDir = Files.createTempDirectory("offline-http-test").toFile()
        val server = OfflinePageHttpServer()
        try {
            val htmlFile = File(tmpDir, "snapshot.html").apply {
                writeText("<!doctype html><html><body><p>Привет офлайн</p></body></html>", Charsets.UTF_8)
            }
            val fileUrl = server.registerFile("offline-tab-1", htmlFile)
            assertTrue(OfflinePageHttpServer.isOfflineUrl(fileUrl))
            assertTrue(server.isOwnOfflineUrl(fileUrl))
            assertFalse(server.isOwnOfflineUrl(fileUrl.replace("127.0.0.1", "localhost")))
            assertFalse(server.isOwnOfflineUrl("http://127.0.0.1:${server.port + 1}/mb-offline/token/a.html"))
            assertFalse(server.isOwnOfflineUrl("http://127.0.0.1:${server.port}/mb-offline/wrong/a.html"))
            assertFalse(OfflinePageHttpServer.isOfflineUrl("https://manhwatop.com/manga/1"))
            assertFalse(OfflinePageHttpServer.isOfflineUrl("http://127.0.0.1:8080/index.html"))

            val getConn = (java.net.URL(fileUrl).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
            }
            assertEquals(200, getConn.responseCode)
            assertEquals("text/html; charset=utf-8", getConn.getHeaderField("Content-Type"))
            val csp = getConn.getHeaderField("Content-Security-Policy").orEmpty()
            assertTrue(csp.contains("default-src 'none'"))
            assertTrue(csp.contains("img-src data: blob:"))
            assertEquals(
                "<!doctype html><html><body><p>Привет офлайн</p></body></html>",
                getConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() },
            )
            getConn.disconnect()

            val headConn = (java.net.URL(fileUrl).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "HEAD"
            }
            assertEquals(200, headConn.responseCode)
            assertEquals(0, headConn.inputStream.use { it.readBytes() }.size)
            headConn.disconnect()

            val bytesUrl = server.registerBytes("doc-tab-2", "<html><body>Bytes</body></html>".toByteArray(Charsets.UTF_8))
            val bytesConn = java.net.URL(bytesUrl).openConnection() as java.net.HttpURLConnection
            assertEquals(200, bytesConn.responseCode)
            assertEquals("<html><body>Bytes</body></html>", bytesConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            bytesConn.disconnect()

            val badTokenUrl = "http://127.0.0.1:${server.port}/mb-offline/00000000000000000000000000000000/foo.html"
            val badConn = java.net.URL(badTokenUrl).openConnection() as java.net.HttpURLConnection
            assertEquals(404, badConn.responseCode)
            badConn.disconnect()

            server.unregister("offline-tab-1")
            val removedConn = java.net.URL(fileUrl).openConnection() as java.net.HttpURLConnection
            assertEquals(404, removedConn.responseCode)
            removedConn.disconnect()
        } finally {
            server.stop()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun applyPendingAssetsHandlesMultiDigitTokensAndUnresolvedPostersWithoutPrefixCollision() {
        val html = (0..11).joinToString("") { i ->
            "<img id='i$i' src='mb-pending-asset://img_$i'>"
        } + "<video poster=\"mb-pending-asset://img_99\"></video>"
        val resolved = linkedMapOf(
            "mb-pending-asset://img_1" to "assets/img_1.asset",
            "mb-pending-asset://img_10" to "assets/img_10.asset",
        )
        val unresolved = setOf("mb-pending-asset://img_11", "mb-pending-asset://img_99")
        val result = OfflinePageFiles.applyPendingAssetsToHtml(html, resolved, unresolved)

        assertTrue(result.contains("src='assets/img_1.asset'"))
        assertTrue(result.contains("src='assets/img_10.asset'"))
        assertFalse(result.contains("assets/img_1.asset0"))
        assertFalse(result.contains("assets/img_1.asset1"))
        assertFalse(result.contains("img_11"))
        assertFalse(result.contains("img_99"))
    }

    @Test
    fun prepareEmbedsVideoPosterAndSvgImageAssetsAndRestoresLegacyStateFormValues() {
        val tmpDir = Files.createTempDirectory("offline-poster-svg-test").toFile()
        try {
            val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01)
            val zipFile = File(tmpDir, "page.zip")
            val outFile = File(tmpDir, "out.html")
            val html = """<!doctype html><html><head><title>Media</title></head><body>
                |<a href="https://example.org/keep">Link</a>
                |<img src="assets/img_0.png">
                |<video src="clip.mp4" poster="assets/img_0.png"></video>
                |<svg><image href="assets/img_0.png"/><image xlink:href='assets/img_0.png'/></svg>
                |<input id="chk" type="checkbox"><input id="sec" type="password" value="secret">
                |<select id="sel"><option>Small</option><option>Big</option></select>
                |<select id="msel" multiple><option selected>A</option><option>B</option></select>
                |<textarea id="ta">old</textarea>
                |</body></html>""".trimMargin()
            val stateJson = """{"formatVersion":3,"formValues":[
                |{"idx":0,"name":"chk","value":"true"},
                |{"idx":1,"name":"sec","value":"leaked"},
                |{"idx":2,"name":"sel","value":"Big"},
                |{"idx":3,"name":"msel","value":"B"},
                |{"idx":4,"name":"ta","value":"<updated>"}
                |]}""".trimMargin()
            ByteArrayOutputStream().also { baos ->
                ZipOutputStream(baos).use { zip ->
                    zip.putNextEntry(ZipEntry("index.html"))
                    zip.write(html.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("state.json"))
                    zip.write(stateJson.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("assets/img_0.png"))
                    zip.write(pngBytes)
                    zip.closeEntry()
                }
                zipFile.writeBytes(baos.toByteArray())
            }

            val text = OfflinePageFiles.prepare(zipFile, outFile, zipped = true).readText()
            assertEquals(4, Regex("data:image/png;base64,").findAll(text).count())
            assertFalse(text.contains("assets/img_0.png"))
            assertTrue(text.contains("""href="https://example.org/keep""""))
            assertTrue(text.contains("""<input id="chk" type="checkbox" checked>"""))
            assertFalse(text.contains("leaked"))
            assertTrue(text.contains("<option selected>Big</option>"))
            assertTrue(text.contains("<option selected>A</option>"))
            assertTrue(text.contains("<textarea id=\"ta\">&lt;updated&gt;</textarea>"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun offlinePageHttpServerReturns431ForOversizedRequestOrHeaderLine() {
        val server = OfflinePageHttpServer()
        try {
            server.registerBytes("oversized-tab", "<html><body>OK</body></html>".toByteArray(Charsets.UTF_8))
            val oversized = "a".repeat(9_000)

            val headerStatus = java.net.Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                val payload = listOf(
                    "GET /mb-offline/0000/foo.html HTTP/1.1",
                    "X-Big: $oversized",
                    "",
                    "",
                ).joinToString("\r\n")
                socket.getOutputStream().apply {
                    write(payload.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty()
            }
            assertTrue("Expected 431 for oversized header line, got: $headerStatus", headerStatus.contains(" 431 "))

            val reqLineStatus = java.net.Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                val payload = listOf(
                    "GET /$oversized HTTP/1.1",
                    "",
                    "",
                ).joinToString("\r\n")
                socket.getOutputStream().apply {
                    write(payload.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty()
            }
            assertTrue("Expected 431 for oversized request line, got: $reqLineStatus", reqLineStatus.contains(" 431 "))
        } finally {
            server.stop()
        }
    }
}
