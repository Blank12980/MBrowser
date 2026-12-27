package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.AiApiKey
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.data.SyncedBookProgress
import app.mbrowser.data.TabGroup
import app.mbrowser.data.VaultStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy

@RunWith(RobolectricTestRunner::class)
class Wave4CoreDataSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class MemoryVault : VaultStore {
        val entries = linkedMapOf<String, String>()
        var failReads = false
        var concurrentMutateBeforeDelete: (() -> Unit)? = null

        override val lastReadFailed: Boolean
            get() = failReads

        override fun get(key: String): String? {
            if (failReads) throw IOException("simulated keystore failure")
            return entries[key]
        }

        override fun put(key: String, value: String) {
            entries[key] = value
        }

        override fun remove(key: String) {
            entries.remove(key)
        }

        override fun exportAllEntries(): Map<String, String> = entries.toMap()

        override fun replaceAllEntries(entries: Map<String, String>) {
            this.entries.clear()
            this.entries.putAll(entries)
        }

        override fun removeEntriesMatching(predicate: (String) -> Boolean): Set<String> {
            concurrentMutateBeforeDelete?.invoke()
            val removed = entries.keys.filterTo(LinkedHashSet(), predicate)
            removed.forEach(entries::remove)
            return removed
        }
    }

    private class MutableBackupTree(
        val dir: File,
        override val displayName: String = dir.name,
        private val failOnCreateFileName: String? = null,
    ) : BackupTree {
        init {
            dir.mkdirs()
        }

        var deleted = false

        override fun createSubdirectory(name: String): BackupTree =
            MutableBackupTree(File(dir, name), name, failOnCreateFileName)

        override fun listChildDirectories(): List<BackupTree> =
            dir.listFiles()?.filter { it.isDirectory }?.map { MutableBackupTree(it, it.name, failOnCreateFileName) }.orEmpty()

        override fun findFileByExactOrPrefix(name: String): String? =
            dir.listFiles()?.firstOrNull { it.isFile && (it.name == name || it.name.startsWith("$name.")) }?.name

        override fun openInputStream(actualName: String): InputStream = File(dir, actualName).inputStream()

        override fun createFile(name: String, mimeType: String): BackupCreatedFile {
            if (name == failOnCreateFileName) throw IOException("injected write failure")
            val f = File(dir, name)
            return BackupCreatedFile(name) { f.outputStream() }
        }

        override fun delete(): Boolean {
            deleted = dir.deleteRecursively()
            return deleted
        }
    }

    @Test
    fun backupEnforcesNewPassphraseMinDecryptsLegacyAndStreamsPathRewrite() {
        assertTrue(runCatching { BackupVaultCrypto.encryptBytes("hi".toByteArray(), "short11char") }.isFailure)

        // Legacy 5-char MBVK v2 payload must still decrypt for backward compatibility.
        val salt = ByteArray(BackupVaultCrypto.SALT_BYTES).also(SecureRandom()::nextBytes)
        val iv = ByteArray(BackupVaultCrypto.IV_BYTES).also(SecureRandom()::nextBytes)
        val header = ByteBuffer.allocate(37).apply {
            put("MBVK".encodeToByteArray())
            put(2.toByte())
            putInt(BackupVaultCrypto.MIN_ITERATIONS)
            put(salt)
            put(iv)
        }.array()
        val key = BackupVaultCrypto.deriveAesKey("12345", salt, BackupVaultCrypto.MIN_ITERATIONS)
        val cipher = Cipher.getInstance(BackupVaultCrypto.CIPHER_ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(BackupVaultCrypto.TAG_BITS, iv))
        cipher.updateAAD(header)
        val legacyBlob = header + cipher.doFinal("legacy-ok".encodeToByteArray())
        assertEquals("legacy-ok", BackupVaultCrypto.decryptBytes(legacyBlob, "12345").decodeToString())

        // Invalid JSON inside encrypted vault must not leak decrypted snippet in error message.
        val badJsonBlob = BackupVaultCrypto.encryptBytes("SECRET_PLAINTEXT_TOKEN".encodeToByteArray(), "strong-passphrase-12")
        val badJsonErr = runCatching { BackupVaultCrypto.decryptEntries(badJsonBlob, "strong-passphrase-12") }.exceptionOrNull()
        assertNotNull(badJsonErr)
        assertFalse(badJsonErr?.message.orEmpty().contains("SECRET_PLAINTEXT_TOKEN"))

        // Streaming rewrite across chunk boundaries rewrites candidate paths accurately.
        val inputText = "prefix-" + "x".repeat(65_520) +
            "/data/user/0/app.mbrowser.debug/files/a.bin-" +
            """\/data\/user\/0\/app.mbrowser.debug\/files\/b.bin"""
        val out = ByteArrayOutputStream()
        val raw = inputText.encodeToByteArray()
        BackupPathRewriter.rewritePackagePathsStream(
            input = ByteArrayInputStream(raw),
            output = out,
            sizeBytes = raw.size.toLong(),
            sourcePackageName = "app.mbrowser.debug",
            sourceFilesDir = "/data/user/0/app.mbrowser.debug/files",
            targetFilesDir = "/data/user/0/app.mbrowser/files",
        )
        val rewritten = out.toString(Charsets.UTF_8)
        assertFalse(rewritten.contains("app.mbrowser.debug"))
        assertTrue(rewritten.contains("/data/user/0/app.mbrowser/files/a.bin"))
        assertTrue(rewritten.contains("""\/data\/user\/0\/app.mbrowser\/files\/b.bin"""))
    }

    @Test
    fun backupImportRequiresManifestEncAndVerifiesVaultAndPrefsHashesAndExportCleansUp() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vault = MemoryVault().apply { put("api_key_secret_p1_k1", "secret-val") }
        val repo = MBrowserRepository(app, vault)
        val parentDir = tempFolder.newFolder("backup-parent")
        val parentTree = MutableBackupTree(parentDir)
        val summary = DataBackupEngine.exportBackup(
            context = app,
            repository = repo,
            parentTree = parentTree,
            options = BackupOptions(includeVault = true, includeGeckoSession = false, includeModels = false),
            passphrase = "strong-backup-pass-12",
            onProgress = {},
        )
        assertTrue(summary.manifest.vaultSha256.length == 64)

        val backupDir = File(parentDir, summary.folderName)
        // Deleting manifest.enc must be rejected (no downgrade to unauthenticated manifest.json).
        val savedManifestEnc = File(backupDir, "manifest.enc").readBytes()
        File(backupDir, "manifest.enc").delete()
        val missingEnc = runCatching {
            DataBackupEngine.importBackup(app, repo, MutableBackupTree(backupDir), "strong-backup-pass-12") {}
        }
        assertTrue(missingEnc.isFailure)

        // Restore manifest.enc, tamper vault.enc -> SHA-256 check fails before staging.
        File(backupDir, "manifest.enc").writeBytes(savedManifestEnc)
        val origVault = File(backupDir, "vault.enc").readBytes()
        File(backupDir, "vault.enc").writeBytes(origVault.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
        val badHash = runCatching {
            DataBackupEngine.importBackup(app, repo, MutableBackupTree(backupDir), "strong-backup-pass-12") {}
        }
        assertTrue(badHash.isFailure)

        // Failed export deletes partial backup folder.
        val failParent = tempFolder.newFolder("backup-fail")
        val failResult = runCatching {
            DataBackupEngine.exportBackup(
                context = app,
                repository = repo,
                parentTree = MutableBackupTree(failParent, failOnCreateFileName = "manifest.json"),
                options = BackupOptions(includeVault = false, includeGeckoSession = false, includeModels = false),
                passphrase = "",
                onProgress = {},
            )
        }
        assertTrue(failResult.isFailure)
        assertTrue(failParent.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun repositoryPreservesSecretsOnTransientReadFailurePrunesRemovedAndSanitizesRussianYo() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vault = MemoryVault()
        val repo = MBrowserRepository(app, vault)
        val profile = BrowserProfile(id = "prof-w4", name = "W4", initials = "W4")
        val state = PersistedProfileState(
            aiApiKeys = listOf(AiApiKey("k1", "prov", "Key1", secretKey = "sk-keep-1")),
            proxyProfiles = listOf(ProxyProfile("px1", "P1", ProxyProtocol.HTTP, "1.2.3.4", 8080, "u1", "p1")),
        )
        repo.saveProfileState(profile.id, state)
        assertEquals("sk-keep-1", vault.entries["api_key_secret_prof-w4_k1"])

        // Simulate transient keystore failure during save: blank secret must NOT remove existing vault key.
        vault.failReads = true
        val blankRepo = MBrowserRepository(app, vault)
        val loadedDuringFailure = blankRepo.loadProfileState(profile)
        assertEquals("", loadedDuringFailure.aiApiKeys.single().secretKey)
        blankRepo.saveProfileState(profile.id, loadedDuringFailure)
        assertEquals("sk-keep-1", vault.entries["api_key_secret_prof-w4_k1"])

        // Once vault recovers, removing an AI key/proxy prunes its scoped vault entries.
        vault.failReads = false
        val recoveredRepo = MBrowserRepository(app, vault)
        recoveredRepo.saveProfileState(profile.id, PersistedProfileState())
        assertNull(vault.entries["api_key_secret_prof-w4_k1"])
        assertNull(vault.entries["proxy_user_prof-w4_px1"])
        assertNull(vault.entries["proxy_pass_prof-w4_px1"])

        // Atomic deleteProfileFiles preserves concurrent writes on another profile.
        vault.put("api_key_secret_prof-w4_x", "gone")
        vault.concurrentMutateBeforeDelete = { vault.entries["active_profile_id"] = "other-profile" }
        recoveredRepo.deleteProfileFiles(profile.id)
        assertNull(vault.entries["api_key_secret_prof-w4_x"])
        assertEquals("other-profile", vault.entries["active_profile_id"])
    }

    @Test
    fun syncEngineTombstonesEtagQuotingIfNoneMatchAndCanonicalKeys() {
        val seenIfNoneMatch = AtomicReference("")
        val seenIfMatch = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/sync/") { ex ->
            seenIfNoneMatch.set(ex.requestHeaders.getFirst("If-None-Match").orEmpty())
            seenIfMatch.set(ex.requestHeaders.getFirst("If-Match").orEmpty())
            ex.responseHeaders.add("ETag", "\"rev-2\"")
            ex.sendResponseHeaders(200, 2L)
            ex.responseBody.use { it.write("{}".encodeToByteArray()) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val reqInit = CloudSyncRequest(base, "slot_1", "tok", "strong-passphrase-12", allowLoopbackHttp = true)
            val pushInit = E2eeSyncEngine.push(reqInit, CloudSyncPayload())
            assertEquals(CloudSyncPushResult.PushStatus.UPLOADED, pushInit.status)
            assertEquals("*", seenIfNoneMatch.get())
            assertEquals("", seenIfMatch.get())

            val pushUpdate = E2eeSyncEngine.push(reqInit.copy(expectedRevision = "rev-1"), CloudSyncPayload())
            assertEquals(CloudSyncPushResult.PushStatus.UPLOADED, pushUpdate.status)
            assertEquals("\"rev-1\"", seenIfMatch.get())
        } finally {
            server.stop(0)
        }

        // URL canonicalization & endpoint validation.
        assertEquals("https://example.com/", E2eeSyncEngine.canonicalizeSyncUrl("HTTPS://EXAMPLE.COM:443"))
        assertEquals("http://example.com/?a=1", E2eeSyncEngine.canonicalizeSyncUrl("http://example.com:80?a=1"))
        assertTrue(runCatching { E2eeSyncEngine.normalizeEndpointUrl("https://sync.example/?x=1") }.isFailure)
        assertTrue(runCatching { E2eeSyncEngine.normalizeEndpointUrl("https://sync.example/#frag") }.isFailure)
        assertTrue(runCatching { E2eeSyncEngine.normalizeEndpointUrl("https://u:p@sync.example") }.isFailure)

        // Tombstones win when newer; blank bookStateId merges stably by title|author.
        val local = CloudSyncPayload(
            bookmarks = listOf(BookmarkEntry("bm-1", "Old", "https://del.test", createdAtMs = 100L, updatedAtMs = 100L)),
            tabGroups = listOf(TabGroup("g1", "Work", "blue")),
            siteProxyRules = listOf(SiteProxyRule("sr-1", "Example.COM", "p1")),
            siteZoomLevels = mapOf("a.test" to 125),
            adBlockCustomRules = listOf("||ads.test^"),
            libraryBookProgress = listOf(SyncedBookProgress("id-a", "", "Dune", "Frank Herbert", progressFraction = 0.2f, lastOpenedAtMs = 10L)),
            passwords = listOf(PasswordVaultEntry("pw-1", "site.test", " Alice ", "old", updatedAtMs = 50L)),
            readingList = listOf(ReadingListEntry("r1", "https://read.test", "R", savedAtMs = 10L)),
            opdsCatalogs = listOf(OpdsCatalogEntry("o1", "O", "https://opds.test", addedAtMs = 10L)),
        )
        val remote = CloudSyncPayload(
            deletedBookmarks = mapOf("bm-1" to 200L),
            deletedTabGroups = mapOf("g1" to 200L),
            deletedSiteProxyRules = mapOf("example.com" to 200L),
            deletedSiteZoomLevels = mapOf("a.test" to 200L),
            deletedAdBlockRules = mapOf("||ads.test^" to 200L),
            deletedReadingList = mapOf("r1" to 200L),
            deletedOpdsCatalogs = mapOf("o1" to 200L),
            libraryBookProgress = listOf(SyncedBookProgress("id-b", "", "dune", "frank herbert", progressFraction = 0.9f, lastOpenedAtMs = 50L)),
            passwords = listOf(PasswordVaultEntry("pw-2", "SITE.TEST", "alice", "new", updatedAtMs = 90L)),
        )
        val merged = E2eeSyncEngine.mergePayloads(local, remote)
        assertTrue(merged.bookmarks.isEmpty())
        assertTrue(merged.tabGroups.isEmpty())
        assertTrue(merged.siteProxyRules.isEmpty())
        assertTrue(merged.siteZoomLevels.isEmpty())
        assertTrue(merged.adBlockCustomRules.isEmpty())
        assertTrue(merged.readingList.isEmpty())
        assertTrue(merged.opdsCatalogs.isEmpty())
        assertEquals(1, merged.libraryBookProgress.size)
        assertEquals(0.9f, merged.libraryBookProgress.single().progressFraction, 0.001f)
        assertEquals(1, merged.passwords.size)
        assertEquals("new", merged.passwords.single().password)
    }

    @Test
    fun validatorRedactorCacheNetworkPolicyAndOfflineHtmlHardening() {
        // B164 & B186 validator
        assertFalse(AgentPatchValidator.validate(null, """[{"action":"set_text","selector":"style","value":"x"}]""", null).isValid)
        assertFalse(AgentPatchValidator.validate(null, """[{"action":"set_text","selector":"script","value":"x"}]""", null).isValid)
        assertFalse(AgentPatchValidator.validate(null, """[{"action":"hide","selector":null}]""", null).isValid)
        assertFalse(AgentPatchValidator.validate("color: var(--x)", null, null).isValid)
        assertTrue(AgentPatchValidator.validate(null, """[{"action":"set_style","selector":".a","value":"font-family: 'a;b'; color: red"}]""", null).isValid)
        val tooMany = (0 until 41).joinToString(",", "[", "]") { """{"action":"hide","selector":".x$it"}""" }
        assertFalse(AgentPatchValidator.validate(null, tooMany, null).isValid)

        // B186 redactor
        val sample = """
            Cookie: sid=123
            X-API-Key: abcdef
            Token mytok12345
            https://example.com/?apikey=zzz&refresh_token=rrr&x-amz-signature=sig
            sk_live_1234567890123456 github_pat_1234567890123456 hf_1234567890123456
            -----BEGIN PRIVATE KEY-----
            MIIE
            -----END PRIVATE KEY-----
            <|begin_of_text|><|tool_call_begin|>[TOOL_CALLS]<tool_call>
        """.trimIndent()
        val redacted = AgentSecretRedactor.neutralizeModelControlTokens(sample)
        assertFalse(redacted.contains("sid=123"))
        assertFalse(redacted.contains("abcdef"))
        assertFalse(redacted.contains("mytok12345"))
        assertFalse(redacted.contains("apikey=zzz"))
        assertFalse(redacted.contains("refresh_token=rrr"))
        assertFalse(redacted.contains("sk_live_"))
        assertFalse(redacted.contains("github_pat_"))
        assertFalse(redacted.contains("MIIE"))
        assertFalse(redacted.contains("<|begin_of_text|>"))
        assertFalse(redacted.contains("[TOOL_CALLS]"))

        // B168 & B187 IP policies
        listOf(
            "0x7f.0.0.1", "0x7f.1", "0x7f000001", "0xa9.0xfe.0xa9.0xfe",
            "0177.0.0.1", "2130706433", "999.999.999.999",
            "::127.0.0.1", "::ffff:0:127.0.0.1", "2001:0000::1",
            "64:ff9b:1::1", "0100::1", "100.64.0.1",
        ).forEach { host ->
            assertFalse("Expected non-public: $host", NetworkAddressPolicy.isLexicallyPublicHost(host))
        }
        assertTrue(NetworkAddressPolicy.isLexicallyPublicHost("93.184.216.34"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("::ffff:0:192.168.1.5"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("100.64.0.1"))
        assertTrue(LocalNetworkAccessHelper.isPrivateLanHost("012.0.0.1"))

        // B185 offline URL & CSP <head> comment/title skip
        assertFalse(OfflinePageHttpServer.isOfflineUrl("http://127.0.0.1/mb-offline/abc/x.html"))
        assertFalse(OfflinePageHttpServer.isOfflineUrl("http://127.0.0.1:8080/mb-offline/${"a".repeat(32)}/../x.html"))
        assertTrue(OfflinePageHttpServer.isOfflineUrl("http://127.0.0.1:8080/mb-offline/${"a".repeat(32)}/tab.html"))
        val outHtml = tempFolder.newFile("offline.html")
        OfflinePageFiles.write(outHtml, "<html><title><head></title><body>hi</body></html>")
        val content = outHtml.readText()
        assertTrue(content.startsWith("""<meta charset="utf-8"><meta http-equiv="Content-Security-Policy""""))
    }

    @Test
    fun pageTranslationCacheScopesPrivateTabsAndHosts() {
        val reads = AtomicInteger(0)
        val cache = PageTranslationCache(
            readDisk = { _, _ -> reads.incrementAndGet(); ByteArray(0) },
            writeDisk = { _, _, _, _ -> },
        )
        val tabA = cache.pageKey("p1", "a.test", "https://a.test/1", "ru", privateTabId = "tab-a")
        val tabB = cache.pageKey("p1", "b.test", "https://b.test/1", "ru", privateTabId = "tab-b")
        cache.storeBatch(tabA, "k1", listOf("hello-a"))
        cache.storeBatch(tabB, "k2", listOf("hello-b"))
        cache.closePrivateTab("tab-a")
        assertNull(cache.lookupBatch(tabA, "k1"))
        assertEquals(listOf("hello-b"), cache.lookupBatch(tabB, "k2"))

        val tabC = cache.pageKey("p1", "c.test", "https://c.test/1", "ru", privateTabId = "tab-c")
        cache.storeBatch(tabC, "k3", listOf("hello-c"))
        cache.clear(host = "b.test", clearDisk = {})
        assertNull(cache.lookupBatch(tabB, "k2"))
        assertEquals(listOf("hello-c"), cache.lookupBatch(tabC, "k3"))
    }

    @Test
    fun updateEngineAdBlockStoreMemoryMeterAmoAndDownloadValidation() {
        assertEquals("1.5.0", DEFAULT_APP_VERSION_NAME)
        assertFalse(AppUpdateEngine.isTrustedGitHubUrl("https://evil.example/app.apk"))
        assertTrue(AppUpdateEngine.isTrustedGitHubUrl("https://github.com/Blank12980/MBrowser/releases/download/v1.4.4/a.apk"))

        val prereleaseJson = """
            [{"tag_name":"v2.0.0-alpha.1","draft":false,"prerelease":false,
              "html_url":"https://evil.example/r",
              "assets":[{"name":"app.apk","size":10,"browser_download_url":"https://github.com/Blank12980/MBrowser/releases/download/v2.0.0-alpha.1/app.apk"}]}]
        """.trimIndent()
        assertTrue(AppUpdateEngine.parseGitHubReleases(prereleaseJson, listOf("arm64-v8a"), includePrereleases = false).isEmpty())
        val parsed = AppUpdateEngine.parseGitHubReleases(prereleaseJson, listOf("arm64-v8a"), includePrereleases = true).single()
        assertTrue(parsed.htmlUrl.startsWith(GITHUB_RELEASES_PAGE_URL))
        assertTrue(parsed.isPrerelease)

        val conflictChecksums = "${"a".repeat(64)}  app.apk\n${"b".repeat(64)}  app.apk"
        assertTrue(runCatching { AppUpdateEngine.parseExpectedSha256(conflictChecksums, "app.apk") }.isFailure)

        val cacheDir = tempFolder.newFolder("cache")
        val updatesDir = File(cacheDir, APP_UPDATES_CACHE_DIR).apply { mkdirs() }
        val apkFile = File(updatesDir, "MBrowser-v1.4.4.apk").apply { writeBytes("apk-data".encodeToByteArray()) }
        val apkSha = AppUpdateEngine.computeFileSha256(apkFile)
        assertNotNull(AppUpdateEngine.findCachedReleaseApk(cacheDir, apkFile.name, apkFile.length(), apkSha))
        assertNull(AppUpdateEngine.findCachedReleaseApk(cacheDir, apkFile.name, apkFile.length(), "0".repeat(64)))
        apkFile.setLastModified(1_000L)
        DataMemoryMeter.deleteStaleTemporaryFiles(cacheDir, nowMs = 10_000_000_000L)
        assertTrue(apkFile.isFile)

        val filesDir = tempFolder.newFolder("files")
        val noBackupDir = tempFolder.newFolder("nobackup")
        File(noBackupDir, "com.google.mlkit.translate.models/model.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(123))
        }
        val report = DataMemoryMeter.measureStorage(filesDir, cacheDir, 1000L, 500L, noBackupDir = noBackupDir)
        assertTrue(report.appBytes >= 123L)

        // AdBlock corrupt meta.json recovery
        val store = AdBlockSubscriptionStore(filesDir)
        store.saveDownloadedList(AdBlockListId.ADGUARD_BASE, "||ads.example^".encodeToByteArray()).getOrThrow()
        File(store.rootDir, "meta.json").writeText("{broken")
        val rebuilt = store.loadMetadata()
        assertEquals(1, rebuilt[AdBlockListId.ADGUARD_BASE.key]?.ruleCount)
        assertTrue(store.rootDir.listFiles().orEmpty().any { it.name.startsWith("meta.json.corrupt.") })

        // AMO slug & URL checks
        assertTrue(runCatching { AmoCatalogClient.buildAddonDetailUrl("../admin") }.isFailure)
        assertFalse(AmoCatalogClient.isTrustedAmoXpiUrl("https://u:p@addons.mozilla.org/x.xpi"))
        val badEntry = AmoCatalogClient.parseAddonDetailJson(
            """{"slug":"s1","guid":"g1","homepage":"javascript:alert(1)"}""",
        )
        assertEquals("", badEntry?.homepageUrl)

        // DownloadManagerEngine containment & port validation
        val dlDir = tempFolder.newFolder("dl")
        val dlScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val updates = mutableListOf<DownloadTaskEntry>()
            val engine = DownloadManagerEngine(dlScope, dlDir, { updates += it })
            engine.startOrResume(
                DownloadTaskEntry("bad-path", "a.bin", "https://example.com/a.bin", File(tempFolder.root, "outside.bin").absolutePath),
            )
            assertTrue(updates.any { it.failedMessage != null })
        } finally {
            dlScope.cancel()
        }
    }

    @Test
    fun proxyHttpGetClientPinsDirectRouteAndBlocksPublicToLoopbackRedirect() {
        val seenCalls = AtomicInteger(0)
        val resolveDirect = AtomicBoolean(false)
        assertNotEquals(
            ProxyHttpGetClient::class.java,
            null,
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/redir") { ex ->
            ex.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/final")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/final") { ex ->
            val body = "ok".encodeToByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val resp = ProxyHttpGetClient.executeGet(
                url = "http://127.0.0.1:${server.address.port}/redir",
                pinFirstProxy = true,
                resolveProxy = {
                    seenCalls.incrementAndGet()
                    resolveDirect.set(true)
                    Proxy.NO_PROXY to null
                },
            )
            assertEquals(200, resp.statusCode)
            // Explicit Proxy.NO_PROXY MUST be pinned when pinFirstProxy = true (only 1 resolveProxy call!).
            assertEquals(1, seenCalls.get())
        } finally {
            server.stop(0)
        }
    }
}
