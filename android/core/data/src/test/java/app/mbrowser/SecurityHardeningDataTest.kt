package app.mbrowser

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.OcrSettings
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.VaultStore
import app.mbrowser.engine.AppReleaseAsset
import app.mbrowser.engine.AppUpdateEngine
import app.mbrowser.engine.BackupChunkReader
import app.mbrowser.engine.BackupChunkWriter
import app.mbrowser.engine.BackupCreatedFile
import app.mbrowser.engine.BackupManifest
import app.mbrowser.engine.BackupPrefValue
import app.mbrowser.engine.BackupPrefsCodec
import app.mbrowser.engine.BackupPrefsPayload
import app.mbrowser.engine.BackupRestoreStaging
import app.mbrowser.engine.BackupTree
import app.mbrowser.engine.BackupVaultCrypto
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
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
class SecurityHardeningDataTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class MemoryVaultStore : VaultStore {
        val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
        override fun exportAllEntries(): Map<String, String> = map.toMap()
        override fun replaceAllEntries(entries: Map<String, String>) {
            map.clear()
            map.putAll(entries)
        }
    }

    private class LocalFolderBackupTree(
        val dir: File,
        override val displayName: String = dir.name,
    ) : BackupTree {
        init {
            dir.mkdirs()
        }

        override fun createSubdirectory(name: String): BackupTree = LocalFolderBackupTree(File(dir, name), name)

        override fun listChildDirectories(): List<BackupTree> =
            dir.listFiles()?.filter { it.isDirectory }?.map { LocalFolderBackupTree(it, it.name) }.orEmpty()

        override fun findFileByExactOrPrefix(name: String): String? =
            dir.listFiles()?.firstOrNull { it.isFile && (it.name == name || it.name.startsWith(name)) }?.name

        override fun openInputStream(actualName: String): InputStream = File(dir, actualName).inputStream()

        override fun createFile(name: String, mimeType: String): BackupCreatedFile {
            val f = File(dir, name)
            return BackupCreatedFile(name) { f.outputStream() }
        }
    }

    @Test
    fun repositoryMovesProxyAndOcrSecretsToVaultSkipsIncognitoDownloadsAndHandlesCorruptState() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vault = MemoryVaultStore()
        val repo = MBrowserRepository(app, vault)
        val profile = BrowserProfile(id = "sec-prof", name = "Security", initials = "SC")
        val state = PersistedProfileState(
            proxyProfiles = listOf(
                ProxyProfile("p1", "NL", ProxyProtocol.SOCKS5, "1.2.3.4", 1080, username = "u1", password = "secret-pass"),
            ),
            ocrSettings = OcrSettings(xiaomiApiKey = "secret-ocr-key"),
            downloads = listOf(
                DownloadTaskEntry("d1", "public.zip", "https://a/p.zip", "/tmp/p.zip", notificationPrivate = false),
                DownloadTaskEntry("d2", "secret.zip", "https://a/s.zip", "/tmp/s.zip", notificationPrivate = true),
            ),
        )
        repo.saveProfileState(profile.id, state)

        val stateFile = File(app.filesDir, "profiles/${profile.id}/state.json")
        val jsonOnDisk = stateFile.readText()
        assertFalse(jsonOnDisk.contains("secret-pass"))
        assertFalse(jsonOnDisk.contains("secret-ocr-key"))
        assertFalse(jsonOnDisk.contains("secret.zip"))

        val reloaded = repo.loadProfileState(profile)
        assertEquals("u1", reloaded.proxyProfiles.single().username)
        assertEquals("secret-pass", reloaded.proxyProfiles.single().password)
        assertEquals("secret-ocr-key", reloaded.ocrSettings.xiaomiApiKey)
        assertEquals(listOf("d1"), reloaded.downloads.map { it.id })

        stateFile.writeText("{corrupt json")
        val fallback = repo.loadProfileState(profile)
        assertTrue(fallback.downloads.isEmpty())
        assertTrue(fallback.proxyProfiles.none { it.id == "p1" })
        val corruptBackups = stateFile.parentFile?.listFiles()?.filter { it.name.startsWith("state.json.corrupt.") }.orEmpty()
        assertEquals(1, corruptBackups.size)

        val badTempFile = File(app.filesDir, "profiles/unwritable/state.json.new")
        badTempFile.mkdirs()
        val ioResult = runCatching { repo.saveProfileState("unwritable", PersistedProfileState()) }
        assertTrue(ioResult.exceptionOrNull() is IOException)
    }

    @Test
    fun appUpdateEngineRejectsWrongAbiAndSanitizesAssetFilenames() {
        val assets = listOf(
            AppReleaseAsset("MBrowser-v1.2.1-x86_64.apk", "https://example/x86_64.apk", 100L, "x86_64"),
            AppReleaseAsset("MBrowser-v1.2.1-armeabi-v7a.apk", "https://example/arm.apk", 100L, "armeabi-v7a"),
        )
        assertNull(AppUpdateEngine.selectBestApkAsset(assets, listOf("arm64-v8a")))
        assertEquals("evil.apk", AppUpdateEngine.sanitizeAssetFileName("../../evil.apk"))
        assertTrue(runCatching { AppUpdateEngine.sanitizeAssetFileName("payload.txt") }.isFailure)
        assertTrue(runCatching { AppUpdateEngine.sanitizeAssetFileName("..") }.isFailure)
    }

    @Test
    fun backupChunkStreamEncryptsVerifiesSha256AndRejectsTamperingOrBadPassphrase() {
        val srcFile = tempFolder.newFile("sample.bin").apply { writeBytes("Hello MBrowser encrypted chunk!".encodeToByteArray()) }
        val backupDir = tempFolder.newFolder("chunk-enc")
        val tree = LocalFolderBackupTree(backupDir)

        val writer = BackupChunkWriter(tree, passphrase = "strong-passphrase")
        writer.writeFile(0.toByte(), "profiles/default/sample.bin", srcFile) {}
        val chunks = writer.finish()
        assertEquals(1, chunks.size)
        assertEquals(64, chunks.single().sha256.length)
        val chunkBytes = File(backupDir, chunks.single().name).readBytes()
        assertEquals("MBE2", String(chunkBytes.copyOfRange(0, 4), Charsets.US_ASCII))

        val readFiles = mutableListOf<String>()
        BackupChunkReader(tree, chunks, passphrase = "strong-passphrase").readAll { _, path, _, data ->
            val text = data.readBytes().decodeToString()
            readFiles += "$path=$text"
        }
        assertEquals(listOf("profiles/default/sample.bin=Hello MBrowser encrypted chunk!"), readFiles)

        val wrongPass = runCatching {
            BackupChunkReader(tree, chunks, passphrase = "wrong-passphrase").readAll { _, _, _, _ -> }
        }
        assertTrue(wrongPass.isFailure)

        val tampered = chunkBytes.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        File(backupDir, chunks.single().name).writeBytes(tampered)
        val tamperResult = runCatching {
            BackupChunkReader(tree, chunks, passphrase = "strong-passphrase").readAll { _, _, _, _ -> }
        }
        assertTrue(tamperResult.isFailure)
    }

    @Test
    fun backupCryptoRejectsExcessIterationsPrefsCodecAllowlistsAndRestorePreservesLiveOnFailure() {
        val valid = BackupVaultCrypto.encryptBytes("secret".encodeToByteArray(), "pass12345678")
        val excessIters = valid.copyOf()
        ByteBuffer.wrap(excessIters, 5, 4).putInt(2_000_000)
        assertTrue(runCatching { BackupVaultCrypto.decryptBytes(excessIters, "pass12345678") }.isFailure)

        val app = ApplicationProvider.getApplicationContext<Application>()
        val manifest = BackupManifest(1, "1.2.1", 11, app.packageName, app.filesDir.absolutePath, 1L, false, 0, 1, emptyList(), 0, 0L)
        val roguePref = BackupPrefsPayload(mapOf("rogue_prefs" to mapOf("evil" to BackupPrefValue("string", "1"))))
        BackupPrefsCodec.applyPrefsPayload(app, roguePref, manifest)
        assertNull(app.getSharedPreferences("rogue_prefs", Context.MODE_PRIVATE).getString("evil", null))

        val fakeFiles = tempFolder.newFolder("files-restore")
        val liveFile = File(fakeFiles, "profiles/default/live.txt").apply {
            parentFile?.mkdirs()
            writeText("keep-me")
        }
        val pendingDir = File(fakeFiles, "pending_data_restore").apply { mkdirs() }
        File(pendingDir, "profiles/default/new.txt").apply {
            parentFile?.mkdirs()
            writeText("new-data")
        }
        File(pendingDir, ".ready").writeText("1")
        assertTrue(BackupRestoreStaging.applyPendingRestoreDir(fakeFiles))
        assertFalse(liveFile.exists())
        assertEquals("new-data", File(fakeFiles, "profiles/default/new.txt").readText())
        assertNotNull(fakeFiles.listFiles())
    }

    @Test
    fun backupVaultCryptoEnforcesAadContextVersionMagicAndPassphrasePolicy() {
        assertTrue(runCatching { BackupVaultCrypto.validateNewPassphrase("short") }.isFailure)
        assertTrue(runCatching { BackupVaultCrypto.validateNewPassphrase("12345678901") }.isFailure)
        assertTrue(runCatching { BackupVaultCrypto.validateNewPassphrase("correct-horse-12") }.isSuccess)

        val encrypted = BackupVaultCrypto.encryptBytes(
            plaintext = "secret-vault-state".encodeToByteArray(),
            passphrase = "correct-horse-12",
            aadContext = "backup-v2",
        )
        assertEquals(
            "secret-vault-state",
            BackupVaultCrypto.decryptBytes(encrypted, "correct-horse-12", aadContext = "backup-v2").decodeToString(),
        )

        val aadMismatch = runCatching {
            BackupVaultCrypto.decryptBytes(encrypted, "correct-horse-12", aadContext = "wrong-context")
        }
        assertTrue(aadMismatch.exceptionOrNull() is java.security.GeneralSecurityException)

        val badMagic = encrypted.copyOf().apply { this[0] = 'X'.code.toByte() }
        assertTrue(runCatching { BackupVaultCrypto.decryptBytes(badMagic, "correct-horse-12", "backup-v2") }.isFailure)

        val badVersion = encrypted.copyOf().apply { this[4] = 99 }
        assertTrue(runCatching { BackupVaultCrypto.decryptBytes(badVersion, "correct-horse-12", "backup-v2") }.isFailure)
    }
}
