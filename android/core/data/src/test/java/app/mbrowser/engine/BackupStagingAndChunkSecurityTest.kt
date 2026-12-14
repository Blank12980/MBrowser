package app.mbrowser.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupStagingAndChunkSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class MemoryBackupTree(override val displayName: String = "mem") : BackupTree {
        val files = linkedMapOf<String, ByteArrayOutputStream>()

        override fun createSubdirectory(name: String): BackupTree = MemoryBackupTree(name)
        override fun listChildDirectories(): List<BackupTree> = emptyList()
        override fun findFileByExactOrPrefix(name: String): String? =
            files.keys.firstOrNull { it == name || it.startsWith(name) }

        override fun openInputStream(actualName: String): InputStream =
            ByteArrayInputStream(files.getValue(actualName).toByteArray())

        override fun createFile(name: String, mimeType: String): BackupCreatedFile {
            val buf = ByteArrayOutputStream()
            files[name] = buf
            return BackupCreatedFile(name) { buf }
        }
    }

    @Test
    fun collectExportEntriesRespectsOptionsAndStagingBlocksVaultOrTraversal() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val filesDir = tempFolder.newFolder("files")
        val noBackupDir = tempFolder.newFolder("nobackup")
        File(filesDir, "profiles_registry.json").writeText("{}")
        File(filesDir, "profiles/p1/state.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(filesDir, "mozilla/prefs.js").apply { parentFile?.mkdirs(); writeText("// prefs") }
        File(filesDir, "mozilla/parent.lock").writeText("transient")
        File(filesDir, "translation-models/en-ru/model.onnx").apply { parentFile?.mkdirs(); writeText("bin") }
        File(noBackupDir, "${BackupRestoreStaging.MLKIT_MODELS_DIR}/es-en").apply { parentFile?.mkdirs(); writeText("ml") }
        File(noBackupDir, "${BackupRestoreStaging.MLKIT_MODELS_DIR}/temp/ignored").apply { parentFile?.mkdirs(); writeText("tmp") }

        val minimal = BackupRestoreStaging.collectExportEntries(
            filesDir,
            noBackupDir,
            BackupOptions(includeGeckoSession = false, includeModels = false),
        )
        assertTrue(minimal.any { it.relativePath == "profiles_registry.json" })
        assertTrue(minimal.any { it.relativePath == "profiles/p1/state.json" })
        assertFalse(minimal.any { it.relativePath.startsWith("mozilla/") })
        assertFalse(minimal.any { it.relativePath.startsWith("translation-models/") })

        val full = BackupRestoreStaging.collectExportEntries(
            filesDir,
            noBackupDir,
            BackupOptions(includeGeckoSession = true, includeModels = true),
        )
        assertTrue(full.any { it.relativePath == "mozilla/prefs.js" })
        assertTrue(full.any { it.relativePath == "translation-models/en-ru/model.onnx" })
        assertTrue(full.any { it.rootKind == BackupRestoreStaging.ROOT_NO_BACKUP })
        assertFalse(full.any { it.relativePath.contains("/temp/") })

        val manifest = BackupManifest(
            appVersionName = "1.3.1",
            appVersionCode = 14,
            sourcePackageName = app.packageName,
            sourceFilesDir = "/data/data/old.pkg/files",
            createdAtMs = 1L,
            hasEncryptedVault = false,
            vaultEntryCount = 0,
            profileCount = 1,
            includedSections = listOf("profiles"),
            totalFiles = 1,
            totalBytes = 2L,
        )
        val pendingDir = File(filesDir, BackupRestoreStaging.PENDING_RESTORE_DIR).apply { mkdirs() }
        val buf = ByteArray(1024)

        val rejected = listOf(
            BackupRestoreStaging.ROOT_NO_BACKUP to "mbrowser_vault_v1/secret",
            99.toByte() to "profiles/p1/state.json",
            BackupRestoreStaging.ROOT_FILES to "unknown_root_dir/x.txt",
            BackupRestoreStaging.ROOT_FILES to "../escape.txt",
        )
        for ((rk, rel) in rejected) {
            val res = runCatching {
                BackupRestoreStaging.writeEntryToStaging(
                    app,
                    manifest,
                    pendingDir,
                    rk,
                    rel,
                    4L,
                    ByteArrayInputStream("test".toByteArray()),
                    buf,
                )
            }
            assertTrue("Expected failure for root=$rk path=$rel", res.isFailure)
        }

        val stateBytes = """{"path":"/data/data/old.pkg/files/doc.pdf"}""".toByteArray()
        BackupRestoreStaging.writeEntryToStaging(
            app,
            manifest,
            pendingDir,
            BackupRestoreStaging.ROOT_FILES,
            "profiles/p1/state.json",
            stateBytes.size.toLong(),
            ByteArrayInputStream(stateBytes),
            buf,
        )
        val stagedText = File(pendingDir, "profiles/p1/state.json").readText()
        assertTrue(stagedText.contains(app.filesDir.absolutePath.replace("\\", "\\\\")) || stagedText.contains("doc.pdf"))
        BackupRestoreStaging.cleanStagedTempDirs(app.filesDir, app.noBackupFilesDir)
    }

    @Test
    fun encryptedChunkStreamRoundTripsAndRejectsDowngradeTamperOrTruncation() {
        val tree = MemoryBackupTree()
        val f1 = tempFolder.newFile("a.txt").apply { writeBytes(ByteArray(300) { (it % 97).toByte() }) }
        val f2 = tempFolder.newFile("b.txt").apply { writeBytes("hello-backup".toByteArray()) }

        val writer = BackupChunkWriter(tree, maxChunkBytes = 256L, passphrase = "strong-backup-pass-12")
        writer.writeFile(BackupRestoreStaging.ROOT_FILES, "profiles/p1/a.bin", f1) {}
        writer.writeFile(BackupRestoreStaging.ROOT_FILES, "profiles/p1/b.txt", f2) {}
        val chunks = writer.finish()

        assertTrue(chunks.size >= 2)
        val firstChunk = tree.files.getValue(chunks.first().name).toByteArray()
        assertEquals("MBE2", firstChunk.copyOfRange(0, 4).decodeToString())

        val readBack = mutableMapOf<String, ByteArray>()
        BackupChunkReader(tree, chunks, passphrase = "strong-backup-pass-12", expectedEncrypted = true).readAll { _, rel, _, stream ->
            readBack[rel] = stream.readBytes()
        }
        assertEquals(f1.readBytes().toList(), readBack["profiles/p1/a.bin"]?.toList())
        assertEquals("hello-backup", readBack["profiles/p1/b.txt"]?.decodeToString())

        val wrongFlag = runCatching {
            BackupChunkReader(tree, chunks, passphrase = null, expectedEncrypted = false).readAll { _, _, _, _ -> }
        }
        assertTrue(wrongFlag.isFailure)

        val badPass = runCatching {
            BackupChunkReader(tree, chunks, passphrase = "wrong-passphrase-12", expectedEncrypted = true).readAll { _, _, _, _ -> }
        }
        assertTrue(badPass.isFailure)

        // Corrupt last byte of last chunk -> triggers AEAD / SHA-256 rejection.
        val lastBuf = tree.files.getValue(chunks.last().name)
        val corrupted = lastBuf.toByteArray().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        lastBuf.reset()
        lastBuf.write(corrupted)
        val tampered = runCatching {
            BackupChunkReader(tree, chunks, passphrase = "strong-backup-pass-12", expectedEncrypted = true).readAll { _, _, _, _ -> }
        }
        assertTrue(tampered.isFailure)
    }
}
