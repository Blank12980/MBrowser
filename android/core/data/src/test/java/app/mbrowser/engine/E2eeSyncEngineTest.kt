package app.mbrowser.engine

import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SyncedBookProgress
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class E2eeSyncEngineTest {

    @Test
    fun encryptDecryptRoundTripUsesMbvkHeaderAndRejectsWrongPassphrase() {
        val payload = CloudSyncPayload(
            exportedAtMs = 1_700_000_000_000L,
            deviceLabel = "Pixel Test",
            bookmarks = listOf(
                BookmarkEntry(id = "bm-1", title = "Example", url = "https://example.org", createdAtMs = 10L),
            ),
            adBlockCustomRules = listOf("||ads.example^"),
        )
        val encrypted = E2eeSyncEngine.encryptPayload(payload, "strong-passphrase-123")
        assertTrue(encrypted.size > 40)
        assertEquals("MBVK", encrypted.copyOfRange(0, 4).decodeToString())

        val decrypted = E2eeSyncEngine.decryptPayload(encrypted, "strong-passphrase-123")
        assertEquals(payload.bookmarks, decrypted.bookmarks)
        assertEquals(payload.adBlockCustomRules, decrypted.adBlockCustomRules)

        var rejected = false
        try {
            E2eeSyncEngine.decryptPayload(encrypted, "wrong-passphrase")
        } catch (_: GeneralSecurityException) {
            rejected = true
        }
        assertTrue("Expected decryption failure for wrong passphrase", rejected)
    }

    @Test
    fun mergePayloadsIsNonDestructiveAndPrefersNewerRecords() {
        val local = CloudSyncPayload(
            exportedAtMs = 200L,
            bookmarks = listOf(
                BookmarkEntry(id = "b1", title = "Local Title", url = "https://example.com", createdAtMs = 500L),
                BookmarkEntry(id = "b2", title = "Local Only", url = "https://local.test", createdAtMs = 100L),
            ),
            opdsCatalogs = listOf(
                OpdsCatalogEntry(id = "opds-1", title = "Cat", url = "https://cat.org/opds", addedAtMs = 10L),
            ),
            adBlockCustomRules = listOf("||a.test^"),
            libraryBookProgress = listOf(
                SyncedBookProgress(
                    id = "lib-1",
                    bookStateId = "book-hash-1",
                    title = "Novel",
                    progressFraction = 0.25f,
                    lastOpenedAtMs = 100L,
                ),
            ),
            passwords = listOf(
                PasswordVaultEntry("p1", "bank.test", "alice", "old-pw", updatedAtMs = 100L),
            ),
        )
        val remote = CloudSyncPayload(
            exportedAtMs = 300L,
            bookmarks = listOf(
                BookmarkEntry(id = "b1-remote", title = "Older Remote", url = "https://example.com", createdAtMs = 200L),
                BookmarkEntry(id = "b3", title = "Remote Only", url = "https://remote.test", createdAtMs = 300L),
            ),
            opdsCatalogs = listOf(
                OpdsCatalogEntry(id = "opds-2", title = "Cat Dup", url = "https://cat.org/opds", addedAtMs = 50L),
            ),
            adBlockCustomRules = listOf("||b.test^"),
            libraryBookProgress = listOf(
                SyncedBookProgress(
                    id = "lib-r",
                    bookStateId = "book-hash-1",
                    title = "Novel",
                    progressFraction = 0.80f,
                    lastOpenedAtMs = 900L,
                ),
            ),
            passwords = listOf(
                PasswordVaultEntry("p2", "bank.test", "alice", "newer-pw", updatedAtMs = 900L),
            ),
        )

        val merged = E2eeSyncEngine.mergePayloads(local, remote)
        assertEquals(3, merged.bookmarks.size)
        assertEquals("Local Title", merged.bookmarks.first { it.url == "https://example.com" }.title)
        assertEquals(1, merged.opdsCatalogs.size)
        assertEquals("Cat Dup", merged.opdsCatalogs.single().title)
        assertEquals(listOf("||a.test^", "||b.test^"), merged.adBlockCustomRules)
        assertEquals(0.80f, merged.libraryBookProgress.single().progressFraction, 0.001f)
        assertEquals("newer-pw", merged.passwords.single().password)
    }

    @Test
    fun checkHealthAndBidirectionalSyncHandleUploadAndConflictRetry() {
        val storedBytes = AtomicReference<ByteArray?>(null)
        val revision = AtomicReference("")
        val simulateFirstConflict = AtomicBoolean(true)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/health") { ex ->
            val body = """{"ok":true}""".encodeToByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/v1/sync/") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer token-ok") {
                ex.sendResponseHeaders(401, -1)
                ex.close()
                return@createContext
            }
            when (ex.requestMethod) {
                "GET" -> {
                    val data = storedBytes.get()
                    if (data == null) {
                        ex.sendResponseHeaders(404, -1)
                    } else {
                        ex.responseHeaders.add("x-sync-revision", revision.get())
                        ex.sendResponseHeaders(200, data.size.toLong())
                        ex.responseBody.use { it.write(data) }
                    }
                }
                "PUT" -> {
                    val body = ex.requestBody.readBytes()
                    if (simulateFirstConflict.compareAndSet(true, false)) {
                        val remotePayload = CloudSyncPayload(
                            exportedAtMs = 999L,
                            bookmarks = listOf(BookmarkEntry("bm-r", "Remote", "https://remote.org", createdAtMs = 999L)),
                        )
                        val remoteCipher = E2eeSyncEngine.encryptPayload(remotePayload, "vault-pass-12", "profile_main")
                        storedBytes.set(remoteCipher)
                        revision.set("rev-server-race")
                        ex.responseHeaders.add("x-sync-revision", "rev-server-race")
                        ex.sendResponseHeaders(412, -1)
                    } else {
                        val nextRev = UUID.randomUUID().toString()
                        storedBytes.set(body)
                        revision.set(nextRev)
                        ex.responseHeaders.add("x-sync-revision", nextRev)
                        ex.sendResponseHeaders(200, 2L)
                        ex.responseBody.use { it.write("{}".encodeToByteArray()) }
                    }
                }
                else -> ex.sendResponseHeaders(405, -1)
            }
            ex.close()
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            assertTrue(E2eeSyncEngine.checkHealth(baseUrl, allowLoopbackHttp = true).isSuccess)

            val localPayload = CloudSyncPayload(
                exportedAtMs = 500L,
                bookmarks = listOf(BookmarkEntry("bm-l", "Local", "https://local.org", createdAtMs = 500L)),
            )
            val outcome = E2eeSyncEngine.syncBidirectional(
                request = CloudSyncRequest(
                    endpointUrl = baseUrl,
                    slotId = "profile_main",
                    bearerToken = "token-ok",
                    passphrase = "vault-pass-12",
                    allowLoopbackHttp = true,
                ),
                localPayload = localPayload,
            )
            assertTrue(outcome.success)
            assertEquals(2, outcome.mergedPayload?.bookmarks?.size)
            assertTrue(outcome.revision.isNotBlank())

            val badSlotOutcome = E2eeSyncEngine.syncBidirectional(
                request = CloudSyncRequest(baseUrl, "../bad", "token-ok", "vault-pass-12", allowLoopbackHttp = true),
                localPayload = localPayload,
            )
            assertFalse(badSlotOutcome.success)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun decryptRejectsSlotAadMismatchAndCorruptedAuthTag() {
        val payload = CloudSyncPayload(
            exportedAtMs = 1_700_000_000_001L,
            deviceLabel = "AAD Test",
            bookmarks = listOf(
                BookmarkEntry(id = "bm-aad", title = "Docs", url = "https://example.org/docs", createdAtMs = 5L),
            ),
        )
        val encrypted = E2eeSyncEngine.encryptPayload(payload, "vault-passphrase-12", slotId = "slot_alpha")
        val sameSlot = E2eeSyncEngine.decryptPayload(encrypted, "vault-passphrase-12", slotId = "slot_alpha")
        assertEquals(1, sameSlot.bookmarks.size)

        val mismatched = runCatching {
            E2eeSyncEngine.decryptPayload(encrypted, "vault-passphrase-12", slotId = "slot_beta")
        }
        assertTrue(mismatched.exceptionOrNull() is GeneralSecurityException)

        val tampered = encrypted.copyOf().apply {
            this[lastIndex] = (this[lastIndex].toInt() xor 0x01).toByte()
        }
        val badTag = runCatching {
            E2eeSyncEngine.decryptPayload(tampered, "vault-passphrase-12", slotId = "slot_alpha")
        }
        assertTrue(badTag.exceptionOrNull() is GeneralSecurityException)
    }

    @Test
    fun mergePreservesUrlPathCaseLocalReadingPathsProgressAndBookmarkEditsDeterministically() {
        // BUG-001: host case folds while path case stays distinct across bookmarks, reading list, OPDS
        val aUpper = BookmarkEntry("b-u", "Upper", "https://BOOKS.EXAMPLE/A", createdAtMs = 100L)
        val aLower = BookmarkEntry("b-l", "Lower", "https://books.example/a", createdAtMs = 200L)
        val hostDup = BookmarkEntry("b-h", "DupHost", "https://BOOKS.EXAMPLE/a", createdAtMs = 150L)
        val mergedCase = E2eeSyncEngine.mergePayloads(
            CloudSyncPayload(
                bookmarks = listOf(aUpper),
                readingList = listOf(ReadingListEntry("r-u", "https://BOOKS.EXAMPLE/A", "RA", savedAtMs = 100L)),
                opdsCatalogs = listOf(OpdsCatalogEntry("o-u", "OA", "https://BOOKS.EXAMPLE/A", addedAtMs = 100L)),
            ),
            CloudSyncPayload(
                bookmarks = listOf(aLower, hostDup),
                readingList = listOf(ReadingListEntry("r-l", "https://books.example/a", "Ra", savedAtMs = 200L)),
                opdsCatalogs = listOf(OpdsCatalogEntry("o-l", "Oa", "https://books.example/a", addedAtMs = 200L)),
            ),
        )
        assertEquals(2, mergedCase.bookmarks.size)
        assertEquals(2, mergedCase.readingList.size)
        assertEquals(2, mergedCase.opdsCatalogs.size)

        // BUG-002 & BUG-003: local offlineHtmlPath preserved; remote-only path cleared; equal savedAtMs converges
        val rlLocal = ReadingListEntry(
            id = "rl-a",
            url = "https://news.example/story",
            title = "Old",
            offlineHtmlPath = "/data/archives/local.html",
            offlineSizeKb = 42,
            savedScrollPct = 10,
            completed = false,
            savedAtMs = 100L,
            progressUpdatedAtMs = 100L,
        )
        val rlRemoteNewer = ReadingListEntry(
            id = "rl-b",
            url = "https://news.example/story",
            title = "New",
            offlineHtmlPath = "/other/remote.html",
            offlineSizeKb = 99,
            savedScrollPct = 80,
            completed = true,
            savedAtMs = 200L,
            progressUpdatedAtMs = 300L,
        )
        val rlRemoteOnly = ReadingListEntry(
            id = "rl-c",
            url = "https://news.example/other",
            title = "RemoteOnly",
            offlineHtmlPath = "/other/only.html",
            offlineSizeKb = 55,
            savedAtMs = 250L,
        )
        val mergedRl = E2eeSyncEngine.mergePayloads(
            CloudSyncPayload(readingList = listOf(rlLocal)),
            CloudSyncPayload(readingList = listOf(rlRemoteNewer, rlRemoteOnly)),
        ).readingList
        val localItem = mergedRl.single { it.url == "https://news.example/story" }
        assertEquals("rl-a", localItem.id)
        assertEquals("/data/archives/local.html", localItem.offlineHtmlPath)
        assertEquals(42, localItem.offlineSizeKb)
        assertEquals("New", localItem.title)
        assertEquals(80, localItem.savedScrollPct)
        assertTrue(localItem.completed)
        val remoteOnlyItem = mergedRl.single { it.url == "https://news.example/other" }
        assertEquals("", remoteOnlyItem.offlineHtmlPath)
        assertEquals(0, remoteOnlyItem.offlineSizeKb)

        // Intentional reset of completed=false propagates regardless of merge order
        val resetLocal = rlRemoteNewer.copy(savedScrollPct = 0, completed = false, progressUpdatedAtMs = 400L)
        val m1 = E2eeSyncEngine.mergePayloads(
            CloudSyncPayload(readingList = listOf(resetLocal)),
            CloudSyncPayload(readingList = listOf(rlRemoteNewer)),
        ).readingList.single()
        val m2 = E2eeSyncEngine.mergePayloads(
            CloudSyncPayload(readingList = listOf(rlRemoteNewer)),
            CloudSyncPayload(readingList = listOf(resetLocal)),
        ).readingList.single()
        assertFalse(m1.completed)
        assertFalse(m2.completed)
        assertEquals(0, m1.savedScrollPct)
        assertEquals(0, m2.savedScrollPct)
        assertEquals(200L, m1.savedAtMs)

        // BUG-005 & BUG-029: book progress is atomic and metadata merges independently
        val bOldRead = SyncedBookProgress(
            id = "bk-1",
            bookStateId = "state-1",
            title = "Book",
            shelf = "Читаю",
            favorite = false,
            progressFraction = 0.8f,
            currentLocationLabel = "Chapter 8",
            lastOpenedAtMs = 100L,
            metadataUpdatedAtMs = 100L,
        )
        val bBackRead = bOldRead.copy(
            progressFraction = 0.2f,
            currentLocationLabel = "Chapter 2",
            lastOpenedAtMs = 200L,
        )
        val bFavEdit = bOldRead.copy(
            shelf = "Избранное",
            favorite = true,
            metadataUpdatedAtMs = 250L,
        )
        val mergedBooksAB = E2eeSyncEngine.mergePayloads(
            CloudSyncPayload(libraryBookProgress = listOf(bFavEdit)),
            CloudSyncPayload(libraryBookProgress = listOf(bBackRead)),
        ).libraryBookProgress.single()
        assertEquals(0.2f, mergedBooksAB.progressFraction)
        assertEquals("Chapter 2", mergedBooksAB.currentLocationLabel)
        assertEquals(200L, mergedBooksAB.lastOpenedAtMs)
        assertEquals("Избранное", mergedBooksAB.shelf)
        assertTrue(mergedBooksAB.favorite)

        // BUG-031 & BUG-033: editing URL with same ID collapses, folder/pin update wins by updatedAtMs
        val bmBefore = BookmarkEntry("a1", "Site", "https://ex.org/old", folder = "Library", pinnedOnNewTab = true, createdAtMs = 10L, updatedAtMs = 10L)
        val bmAfter = bmBefore.copy(url = "https://ex.org/edited", folder = "Next", pinnedOnNewTab = false, updatedAtMs = 50L)
        val bmMerged = E2eeSyncEngine.mergePayloads(
            CloudSyncPayload(bookmarks = listOf(bmBefore)),
            CloudSyncPayload(bookmarks = listOf(bmAfter)),
        ).bookmarks
        assertEquals(1, bmMerged.size)
        assertEquals("https://ex.org/edited", bmMerged.single().url)
        assertEquals("Next", bmMerged.single().folder)
        assertFalse(bmMerged.single().pinnedOnNewTab)

        // Legacy JSON without new fields decodes with 0L defaults
        val legacyJson = """{"formatVersion":1,"exportedAtMs":1,"bookmarks":[{"id":"x","title":"X","url":"https://x.test","createdAtMs":5}]}"""
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString<CloudSyncPayload>(legacyJson)
        assertEquals(0L, decoded.bookmarks.single().updatedAtMs)
    }
}
