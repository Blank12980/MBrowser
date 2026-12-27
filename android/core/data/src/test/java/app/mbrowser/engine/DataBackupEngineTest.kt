package app.mbrowser.engine

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.nio.file.Files

private const val SMALL_CHUNK_LIMIT_BYTES = 64L

class DataBackupEngineTest {
    @Test
    fun vaultCryptoRoundTripAndTamperRejection() {
        val entries = mapOf(
            "active_profile_id" to "profile-personal",
            "api_key_secret_k1" to "sk-test-12345",
        )
        val encrypted = BackupVaultCrypto.encryptEntries(entries, "secret-pass-12")
        val decrypted = BackupVaultCrypto.decryptEntries(encrypted, "secret-pass-12")
        assertEquals(entries, decrypted)

        val wrongPass = runCatching { BackupVaultCrypto.decryptEntries(encrypted, "wrong-pass-12") }
        assertTrue(wrongPass.isFailure)

        val tampered = encrypted.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        val tamperedResult = runCatching { BackupVaultCrypto.decryptEntries(tampered, "secret-pass-12") }
        assertTrue(tamperedResult.isFailure)
    }

    @Test
    fun vaultCryptoDecryptsZeroBytePlaintext() {
        val encrypted = BackupVaultCrypto.encryptBytes(ByteArray(0), "secret-pass-12")
        val decrypted = BackupVaultCrypto.decryptBytes(encrypted, "secret-pass-12")
        assertEquals(0, decrypted.size)
    }

    @Test
    fun pathRewriterAndGeckoFilterWorkAsExpected() {
        val srcPkg = "app.mbrowser.debug"
        val srcFiles = "/data/user/0/app.mbrowser.debug/files"
        val targetFiles = "/data/user/0/app.mbrowser/files"
        val raw = """{"avatar":"/data/data/app.mbrowser.debug/files/a.png",""" +
            """"bg":"\/data\/user\/0\/app.mbrowser.debug\/files\/b.png"}"""
        val rewritten = BackupPathRewriter.rewritePackagePaths(raw, srcPkg, srcFiles, targetFiles)
        assertTrue(rewritten.contains(""" "/data/user/0/app.mbrowser/files/a.png" """.trim()))
        assertTrue(rewritten.contains(""" "\/data\/user\/0\/app.mbrowser\/files\/b.png" """.trim()))
        assertFalse(rewritten.contains("app.mbrowser.debug"))

        assertTrue(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/abc.default/lock", false, false))
        assertTrue(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/abc.default/.parentlock", false, false))
        assertTrue(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/abc.default/extensions.json", false, false))
        assertTrue(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/abc.default/addonStartup.json.lz4", false, false))
        assertTrue(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/Crash Reports", true, false))
        assertTrue(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/abc.default/any", false, true))
        assertFalse(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/abc.default/cookies.sqlite", false, false))
        assertFalse(BackupPathRewriter.shouldSkipGeckoEntry("mozilla/abc.default/storage/default", true, false))
    }

    @Test
    fun chunkWriterAndReaderHandleMultiChunkAndRejectTraversal() {
        val tempRoot = Files.createTempDirectory("mbrowser_chunk_test").toFile()
        try {
            val srcA = File(tempRoot, "a.bin").apply { writeBytes(ByteArray(100) { (it % 13).toByte() }) }
            val srcB = File(tempRoot, "b.bin").apply { writeBytes(ByteArray(120) { (it % 29).toByte() }) }
            val backupDir = File(tempRoot, "backup").apply { mkdirs() }
            val tree = LocalFileBackupTree(backupDir)

            val writer = BackupChunkWriter(tree, maxChunkBytes = SMALL_CHUNK_LIMIT_BYTES)
            writer.writeFile(DataBackupEngine.ROOT_FILES, "profiles/p1/state.json", srcA) {}
            writer.writeFile(DataBackupEngine.ROOT_NO_BACKUP, "com.google.mlkit.translate.models/en_ru/m", srcB) {}
            val chunks = writer.finish()

            assertTrue(chunks.size > 2)
            val restored = mutableMapOf<String, Pair<Byte, ByteArray>>()
            BackupChunkReader(tree, chunks).readAll { rootKind, relPath, _, stream ->
                restored[relPath] = rootKind to stream.readBytes()
            }
            assertEquals(DataBackupEngine.ROOT_FILES, restored["profiles/p1/state.json"]?.first)
            assertTrue(srcA.readBytes().contentEquals(restored["profiles/p1/state.json"]?.second))
            assertEquals(DataBackupEngine.ROOT_NO_BACKUP, restored["com.google.mlkit.translate.models/en_ru/m"]?.first)
            assertTrue(srcB.readBytes().contentEquals(restored["com.google.mlkit.translate.models/en_ru/m"]?.second))

            assertTrue(runCatching { BackupPathRewriter.sanitizeRelativePath("../etc/passwd") }.isFailure)
            assertTrue(runCatching { BackupPathRewriter.sanitizeRelativePath("/abs/path") }.isFailure)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun resolveBackupTreeAndPendingRestoreSwap() {
        val tempRoot = Files.createTempDirectory("mbrowser_restore_test").toFile()
        try {
            val parent = File(tempRoot, "parent").apply { mkdirs() }
            val older = File(parent, "MBrowser-backup-20261205-010000").apply { mkdirs() }
            val newer = File(parent, "MBrowser-backup-20261206-080000").apply { mkdirs() }
            val manifestJson = Json.encodeToString(
                BackupManifest(
                    appVersionName = "1.1.2",
                    appVersionCode = 5,
                    sourcePackageName = "app.mbrowser.debug",
                    sourceFilesDir = "/data/user/0/app.mbrowser.debug/files",
                    createdAtMs = 1L,
                    hasEncryptedVault = false,
                    vaultEntryCount = 0,
                    profileCount = 1,
                    includedSections = listOf("Профили"),
                    totalFiles = 1,
                    totalBytes = 10L,
                ),
            )
            File(older, "manifest.json").writeText(manifestJson)
            File(newer, "manifest.json").writeText(manifestJson)
            val resolvedParent = DataBackupEngine.resolveBackupTree(LocalFileBackupTree(parent))
            assertEquals("MBrowser-backup-20261206-080000", resolvedParent?.displayName)
            assertNotNull(DataBackupEngine.resolveBackupTree(LocalFileBackupTree(older)))
            val emptyDir = File(tempRoot, "empty").apply { mkdirs() }
            assertNull(DataBackupEngine.resolveBackupTree(LocalFileBackupTree(emptyDir)))

            val filesDir = File(tempRoot, "app_files").apply { mkdirs() }
            File(filesDir, "profiles_registry.json").writeText("old-reg")
            File(filesDir, "profiles/p1").apply { mkdirs() }.let { File(it, "state.json").writeText("old-state") }
            val pending = File(filesDir, DataBackupEngine.PENDING_RESTORE_DIR).apply { mkdirs() }
            File(pending, "profiles_registry.json").writeText("new-reg")
            File(pending, "profiles/p1").apply { mkdirs() }.let { File(it, "state.json").writeText("new-state") }
            File(pending, "mozilla/prof").apply { mkdirs() }.also {
                File(it, "cookies.sqlite").writeText("cookies")
                File(it, ".parentlock").writeText("")
            }
            File(pending, DataBackupEngine.READY_MARKER).writeText("ok")

            assertTrue(BackupRestoreStaging.applyPendingRestoreDir(filesDir))
            assertEquals("new-reg", File(filesDir, "profiles_registry.json").readText())
            assertEquals("new-state", File(filesDir, "profiles/p1/state.json").readText())
            assertTrue(File(filesDir, "mozilla/prof/cookies.sqlite").isFile)
            assertFalse(File(filesDir, "mozilla/prof/.parentlock").exists())
            assertFalse(pending.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun backupCryptoRejectsBlankPassphraseAndDomainSeparatesAad() {
        assertTrue(runCatching { BackupVaultCrypto.validateNewPassphrase("            ") }.isFailure)
        assertTrue(runCatching { BackupVaultCrypto.encryptBytes("secret".encodeToByteArray(), "    ") }.isFailure)
        val enc = BackupVaultCrypto.encryptEntries(mapOf("k" to "v"), "StrongPassphrase1!", "backup:vault")
        assertTrue(runCatching { BackupVaultCrypto.decryptEntries(enc, "StrongPassphrase1!", "backup:prefs") }.isFailure)
        assertEquals(mapOf("k" to "v"), BackupVaultCrypto.decryptEntries(enc, "StrongPassphrase1!", "backup:vault"))
        val untouched = BackupPathRewriter.rewritePackagePaths(
            "https://openrouter.ai/api",
            "app.mbrowser",
            "https://openrouter.ai",
            "/data/user/0/app.mbrowser.debug/files",
        )
        assertEquals("https://openrouter.ai/api", untouched)
    }
}

private class LocalFileBackupTree(private val dir: File) : BackupTree {
    override val displayName: String get() = dir.name

    override fun createSubdirectory(name: String): BackupTree =
        LocalFileBackupTree(File(dir, name).apply { mkdirs() })

    override fun listChildDirectories(): List<BackupTree> =
        dir.listFiles()?.filter { it.isDirectory }?.map { LocalFileBackupTree(it) }.orEmpty()

    override fun findFileByExactOrPrefix(name: String): String? =
        dir.listFiles()?.firstOrNull { it.isFile && (it.name == name || it.name.startsWith("$name.")) }?.name

    override fun openInputStream(actualName: String): InputStream = File(dir, actualName).inputStream()

    override fun createFile(name: String, mimeType: String): BackupCreatedFile {
        val f = File(dir, name).apply { parentFile?.mkdirs() }
        return BackupCreatedFile(f.name) { f.outputStream() }
    }
}
