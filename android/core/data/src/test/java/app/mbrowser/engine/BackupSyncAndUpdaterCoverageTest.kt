package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.data.SyncedBookProgress
import app.mbrowser.data.TabGroup
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream

private class FileBackupTree(private val dir: File) : BackupTree {
    init {
        dir.mkdirs()
    }

    override val displayName: String get() = dir.name

    override fun createSubdirectory(name: String): BackupTree = FileBackupTree(File(dir, name).apply { mkdirs() })

    override fun listChildDirectories(): List<BackupTree> =
        dir.listFiles().orEmpty().filter { it.isDirectory }.map { FileBackupTree(it) }

    override fun findFileByExactOrPrefix(name: String): String? {
        val files = dir.listFiles().orEmpty().filter { it.isFile }.map { it.name }
        return files.firstOrNull { it == name } ?: files.firstOrNull { it.startsWith("$name.") }
    }

    override fun openInputStream(actualName: String): InputStream = File(dir, actualName).inputStream()

    override fun createFile(name: String, mimeType: String): BackupCreatedFile {
        val target = File(dir, name)
        return BackupCreatedFile(name) { target.outputStream() }
    }

    override fun delete(): Boolean = dir.deleteRecursively()
}

@RunWith(RobolectricTestRunner::class)
class BackupSyncAndUpdaterCoverageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun backupEngineEstimatesExportsInspectsAndImportsPlainAndEncrypted() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = MBrowserRepository(app)
        File(app.filesDir, "profiles/default").apply {
            mkdirs()
            File(this, "state.json").writeText("{}")
        }
        File(app.filesDir, "mozilla/default").apply {
            mkdirs()
            File(this, "cookies.sqlite").writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        File(app.filesDir, "ocr_models/test").apply {
            mkdirs()
            File(this, "model.bin").writeBytes(byteArrayOf(5, 6, 7))
        }
        File(app.filesDir, "profiles_registry.json").writeText("[]")

        val estimate = DataBackupEngine.estimateSizes(app, repo)
        assertTrue(estimate.profilesAndMediaBytes > 0L)
        assertTrue(estimate.geckoBytes > 0L)
        assertTrue(estimate.modelsBytes > 0L)

        val backupRoot = FileBackupTree(tmp.newFolder("backups-plain"))
        val plainSummary = DataBackupEngine.exportBackup(
            context = app,
            repository = repo,
            parentTree = backupRoot,
            options = BackupOptions(includeVault = false, includeGeckoSession = true, includeModels = true),
            passphrase = "",
            appVersionName = "1.2.3",
            appVersionCode = 123,
            onProgress = { _ -> },
        )
        assertEquals(123, plainSummary.manifest.appVersionCode)
        assertFalse(plainSummary.manifest.payloadEncrypted)

        val (resolvedName, inspected) = DataBackupEngine.inspectBackup(backupRoot)
        assertEquals(plainSummary.folderName, resolvedName)
        assertEquals(plainSummary.manifest.totalFiles, inspected.totalFiles)

        val importedPlain = DataBackupEngine.importBackup(
            context = app,
            repository = repo,
            selectedTree = backupRoot,
            passphrase = "",
            onProgress = { _ -> },
        )
        assertEquals(plainSummary.manifest.totalFiles, importedPlain.totalFiles)
        assertTrue(File(app.filesDir, "${DataBackupEngine.PENDING_RESTORE_DIR}/${DataBackupEngine.READY_MARKER}").isFile)

        // Encrypted export + wrong passphrase rejection + successful import
        val encRoot = FileBackupTree(tmp.newFolder("backups-enc"))
        val strongPass = "Correct-Horse-Battery-Staple-99!"
        val encSummary = DataBackupEngine.exportBackup(
            context = app,
            repository = repo,
            parentTree = encRoot,
            options = BackupOptions(includeVault = false, includeGeckoSession = false, includeModels = false),
            passphrase = strongPass,
            appVersionName = "1.2.3",
            appVersionCode = 123,
            onProgress = { _ -> },
        )
        assertTrue(encSummary.manifest.payloadEncrypted)

        val missingPass = runCatching {
            DataBackupEngine.importBackup(app, repo, encRoot, passphrase = "") { _ -> }
        }
        assertTrue(missingPass.isFailure)

        val wrongPass = runCatching {
            DataBackupEngine.importBackup(app, repo, encRoot, passphrase = "wrong-password-123456") { _ -> }
        }
        assertTrue(wrongPass.isFailure)

        val okEnc = DataBackupEngine.importBackup(app, repo, encRoot, passphrase = strongPass) { _ -> }
        assertTrue(okEnc.payloadEncrypted)

        val emptyTree = FileBackupTree(tmp.newFolder("backups-empty"))
        assertNull(DataBackupEngine.resolveBackupTree(emptyTree))
        assertTrue(runCatching { DataBackupEngine.inspectBackup(emptyTree) }.isFailure)
    }

    @Test
    fun e2eeSyncMergeHandlesTombstonesConflictsAndTieBreakers() {
        val local = CloudSyncPayload(
            formatVersion = 1,
            exportedAtMs = 100L,
            deviceLabel = "",
            bookmarks = listOf(
                BookmarkEntry("b1", "Old", "https://example.com/a", "F1", createdAtMs = 10L, updatedAtMs = 10L),
                BookmarkEntry("b2", "Deleted", "https://example.com/del", "F1", createdAtMs = 10L, updatedAtMs = 10L),
                BookmarkEntry("", "NoId", "https://example.com/noid", "F1", createdAtMs = 5L, updatedAtMs = 5L),
            ),
            readingList = listOf(
                ReadingListEntry("r1", "https://example.com/r1", "Title A", "ex", offlineText = "body", savedAtMs = 50L, progressUpdatedAtMs = 10L),
                ReadingListEntry("r2", "https://example.com/r2", "Del", savedAtMs = 10L, progressUpdatedAtMs = 10L),
            ),
            opdsCatalogs = listOf(OpdsCatalogEntry("o1", "Cat", "https://opds.example/feed", addedAtMs = 10L)),
            tabGroups = listOf(TabGroup("g1", "Work", "blue"), TabGroup("g2", "Gone", "red")),
            siteProxyRules = listOf(SiteProxyRule("s1", "a.example", "p1")),
            siteZoomLevels = mapOf("a.example" to 125, "del.example" to 150),
            adBlockCustomRules = listOf("||ads.example^", "||old.example^"),
            libraryBookProgress = listOf(
                SyncedBookProgress("bk1", "state-1", "Book", "Author", progressFraction = 0.2f, lastOpenedAtMs = 10L, shelf = "reading", metadataUpdatedAtMs = 50L),
                SyncedBookProgress("bk2", "", "NoState", "Auth", progressFraction = 0.5f, lastOpenedAtMs = 10L),
            ),
            passwords = listOf(
                PasswordVaultEntry("pw1", "a.example", "alice", "old", updatedAtMs = 10L),
            ),
            deletedBookmarks = mapOf("b2" to 20L),
            deletedTabGroups = mapOf("g2" to 5L),
            deletedSiteZoomLevels = mapOf("del.example" to 5L),
            deletedAdBlockRules = mapOf("||old.example^" to 5L),
        )
        val remote = CloudSyncPayload(
            formatVersion = 2,
            exportedAtMs = 200L,
            deviceLabel = "Remote Phone",
            bookmarks = listOf(
                BookmarkEntry("b1", "New", "https://example.com/a", "F2", createdAtMs = 10L, updatedAtMs = 30L),
            ),
            readingList = listOf(
                ReadingListEntry("r1", "https://example.com/r1", "Title B", "ex", offlineHtmlPath = "/tmp/x", offlineSizeKb = 99, savedAtMs = 40L, savedScrollPct = 70, completed = true, progressUpdatedAtMs = 90L),
                ReadingListEntry("r3", "https://example.com/r3", "New Remote", offlineHtmlPath = "/tmp/y", offlineSizeKb = 10, savedAtMs = 60L),
            ),
            opdsCatalogs = listOf(OpdsCatalogEntry("o1", "Cat2", "https://opds.example/feed", addedAtMs = 20L)),
            tabGroups = listOf(TabGroup("g1", "Work", "green")),
            siteProxyRules = listOf(SiteProxyRule("s1", "a.example", "p2")),
            siteZoomLevels = mapOf("a.example" to 110, "b.example" to 140),
            adBlockCustomRules = listOf("||ads.example^", "||new.example^"),
            libraryBookProgress = listOf(
                SyncedBookProgress("bk1", "state-1", "Book", "Author", progressFraction = 0.8f, lastOpenedAtMs = 80L, shelf = "done", favorite = true, metadataUpdatedAtMs = 20L),
                SyncedBookProgress("bk2", "", "NoState", "Auth", progressFraction = 0.9f, lastOpenedAtMs = 20L),
            ),
            passwords = listOf(
                PasswordVaultEntry("pw1", "a.example", "alice", "new", updatedAtMs = 40L),
            ),
            deletedReadingList = mapOf("r2" to 20L),
        )

        val merged = mergeSyncPayloads(local, remote)
        assertEquals(2, merged.formatVersion)
        assertEquals("Remote Phone", merged.deviceLabel)
        assertEquals("New", merged.bookmarks.first { it.id == "b1" }.title)
        assertFalse(merged.bookmarks.any { it.id == "b2" })
        val r1 = merged.readingList.first { it.id == "r1" }
        assertTrue(r1.completed)
        assertEquals("body", r1.offlineText)
        val r3 = merged.readingList.first { it.id == "r3" }
        assertEquals("", r3.offlineHtmlPath)
        assertFalse(merged.readingList.any { it.id == "r2" })
        assertEquals("Cat2", merged.opdsCatalogs.single().title)
        assertFalse(merged.tabGroups.any { it.id == "g2" })
        assertEquals(125, merged.siteZoomLevels["a.example"])
        assertEquals(140, merged.siteZoomLevels["b.example"])
        assertFalse("del.example" in merged.siteZoomLevels)
        assertFalse("||old.example^" in merged.adBlockCustomRules)
        val bk1 = merged.libraryBookProgress.first { it.bookStateId == "state-1" }
        assertEquals(0.8f, bk1.progressFraction, 0.001f)
        assertEquals("reading", bk1.shelf)
        assertEquals("new", merged.passwords.single().password)
    }

    @Test
    fun appSemVerUpdaterAndProxyHttpExecutorLoopbackWork() = runTest {
        assertTrue(AppSemVer(1, 2, 0) > AppSemVer(1, 1, 9))
        assertTrue(AppSemVer(1, 2, 0) > AppSemVer(1, 2, 0, "rc.1"))
        assertTrue(AppSemVer(1, 2, 0, "alpha.2") < AppSemVer(1, 2, 0, "alpha.10"))
        assertTrue(AppSemVer(1, 2, 0, "alpha.1") < AppSemVer(1, 2, 0, "alpha.beta"))
        assertTrue(AppSemVer(1, 2, 0, "alpha") < AppSemVer(1, 2, 0, "alpha.1"))

        val app = ApplicationProvider.getApplicationContext<Application>()
        assertFalse(AppUpdateInstaller.verifyApkSignatureMatchesInstalled(app, File(tmp.root, "missing.apk")))
        val unsafe = fetchGitHubUtf8("http://evil.example/api", HttpFileTransfer.Options(), maxBytes = 1024, isApi = true)
        assertTrue(unsafe.isFailure)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/echo") { ex ->
            val body = ex.requestBody.readBytes()
            ex.responseHeaders.add("X-Echo", "ok")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { out: OutputStream -> out.write(body) }
        }
        server.createContext("/gzip") { ex ->
            val bos = ByteArrayOutputStream()
            GZIPOutputStream(bos).use { it.write("hello gzip".toByteArray(Charsets.UTF_8)) }
            val gz = bos.toByteArray()
            ex.responseHeaders.add("Content-Encoding", "gzip")
            ex.sendResponseHeaders(200, gz.size.toLong())
            ex.responseBody.use { out -> out.write(gz) }
        }
        server.createContext("/err") { ex ->
            val msg = "boom".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(500, msg.size.toLong())
            ex.responseBody.use { out -> out.write(msg) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val postRes = ProxyHttpExecutor.post(
                "$base/echo",
                mapOf("Content-Type" to "text/plain"),
                "payload".toByteArray(Charsets.UTF_8),
            )
            assertEquals(200, postRes.statusCode)
            assertEquals("payload", postRes.bodyBytes.toString(Charsets.UTF_8))

            val gzRes = ProxyHttpExecutor.execute("GET", "$base/gzip", emptyMap())
            assertEquals(200, gzRes.statusCode)
            assertEquals("hello gzip", gzRes.bodyBytes.toString(Charsets.UTF_8))

            val errRes = ProxyHttpExecutor.execute("GET", "$base/err", emptyMap())
            assertEquals(500, errRes.statusCode)
            assertArrayEquals("boom".toByteArray(Charsets.UTF_8), errRes.bodyBytes)

            ProxyHttpExecutor.postStream("$base/echo", emptyMap(), "stream".toByteArray(Charsets.UTF_8)).use { stream ->
                assertEquals(200, stream.statusCode)
                assertEquals("stream", stream.bodyStream.readBytes().toString(Charsets.UTF_8))
            }

            assertTrue(runCatching { ProxyHttpExecutor.execute("GET", "ftp://example.com/a", emptyMap()) }.isFailure)
            assertTrue(runCatching { ProxyHttpExecutor.execute("GET", "$base/echo", mapOf("X-Bad" to "a\r\nb")) }.isFailure)
            assertNotNull(AppUpdateInstaller.canInstallPackages(app))
        } finally {
            server.stop(0)
        }
    }
}
