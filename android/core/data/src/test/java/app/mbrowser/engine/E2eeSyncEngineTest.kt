package app.mbrowser.engine

import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.SyncedBookProgress
import com.sun.net.httpserver.HttpServer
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
                        val remoteCipher = E2eeSyncEngine.encryptPayload(remotePayload, "vault-pass", "profile_main")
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
                    passphrase = "vault-pass",
                    allowLoopbackHttp = true,
                ),
                localPayload = localPayload,
            )
            assertTrue(outcome.success)
            assertEquals(2, outcome.mergedPayload?.bookmarks?.size)
            assertTrue(outcome.revision.isNotBlank())

            val badSlotOutcome = E2eeSyncEngine.syncBidirectional(
                request = CloudSyncRequest(baseUrl, "../bad", "token-ok", "vault-pass", allowLoopbackHttp = true),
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
}
