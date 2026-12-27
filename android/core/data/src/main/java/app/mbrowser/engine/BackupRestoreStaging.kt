package app.mbrowser.engine

import android.content.Context
import android.util.Log
import app.mbrowser.core.data.R
import app.mbrowser.data.SecureVault
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

data class BackupSourceEntry(
    val rootKind: Byte,
    val relativePath: String,
    val file: File,
)

object BackupRestoreStaging {
    const val ROOT_FILES: Byte = 1
    const val ROOT_NO_BACKUP: Byte = 2
    const val PENDING_RESTORE_DIR = "pending_data_restore"
    const val READY_MARKER = ".ready"
    const val MLKIT_MODELS_DIR = "com.google.mlkit.translate.models"
    internal const val STAGED_STATIC_DIR = "files_static"
    internal const val STAGED_NO_BACKUP_DIR = "no_backup"
    internal const val STAGED_PREFS_FILE = "prefs.staged.json"
    internal const val STAGED_MANIFEST_FILE = "manifest.staged.json"
    private const val STAGING_SUFFIX = ".restore_tmp"
    private const val TAG = "BackupRestoreStaging"
    private val stagingJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val alwaysExportDirs = listOf(
        "profiles",
        "archives",
        "backgrounds",
        "book_audio",
        "book_state",
        "downloads",
        "library_books",
        "tts_skills",
        "agent_attachments",
    )
    private val modelDirs = listOf("ocr_models", "translation-models")
    private val allowedFilesTopDirs = (alwaysExportDirs + modelDirs + "mozilla").toSet()
    private const val MAX_TREE_READ_BYTES = 16L * 1024L * 1024L

    fun collectExportEntries(
        filesDir: File,
        noBackupDir: File,
        options: BackupOptions,
    ): List<BackupSourceEntry> {
        val entries = mutableListOf<BackupSourceEntry>()
        val registry = File(filesDir, "profiles_registry.json")
        if (registry.isFile) {
            entries += BackupSourceEntry(ROOT_FILES, "profiles_registry.json", registry)
        }
        for (dirName in alwaysExportDirs) {
            walkTree(ROOT_FILES, dirName, File(filesDir, dirName), skipGecko = false, out = entries)
        }
        if (options.includeGeckoSession) {
            walkTree(ROOT_FILES, "mozilla", File(filesDir, "mozilla"), skipGecko = true, out = entries)
        }
        if (options.includeModels) {
            for (dirName in modelDirs) {
                walkTree(ROOT_FILES, dirName, File(filesDir, dirName), skipGecko = false, out = entries)
            }
            val mlkitDir = File(noBackupDir, MLKIT_MODELS_DIR)
            walkTree(ROOT_NO_BACKUP, MLKIT_MODELS_DIR, mlkitDir, skipGecko = false, out = entries)
        }
        return entries
    }

    private fun walkTree(
        rootKind: Byte,
        relBase: String,
        dir: File,
        skipGecko: Boolean,
        out: MutableList<BackupSourceEntry>,
    ) {
        if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) return
        for (child in dir.listFiles().orEmpty().sortedBy { it.name }) {
            val rel = "$relBase/${child.name}"
            val isSym = Files.isSymbolicLink(child.toPath())
            val isDir = child.isDirectory && !isSym
            val skipMlkitTmp = rel == "$MLKIT_MODELS_DIR/temp"
            val skipGeckoEntry = skipGecko && BackupPathRewriter.shouldSkipGeckoEntry(rel, isDir, false)
            if (isSym || skipMlkitTmp || skipGeckoEntry) continue
            if (isDir) {
                walkTree(rootKind, rel, child, skipGecko, out)
            } else if (child.isFile) {
                out += BackupSourceEntry(rootKind, rel, child)
            }
        }
    }

    fun writeEntryToStaging(
        context: Context,
        manifest: BackupManifest,
        pendingDir: File,
        rootKind: Byte,
        relativePath: String,
        sizeBytes: Long,
        input: InputStream,
        copyBuf: ByteArray,
    ) {
        val destFile = resolveStagedTargetFile(pendingDir, rootKind, relativePath)
        destFile.parentFile?.mkdirs()
        if (BackupPathRewriter.shouldRewriteJsonPath(relativePath)) {
            destFile.outputStream().use { output ->
                BackupPathRewriter.rewritePackagePathsStream(
                    input = input,
                    output = output,
                    sizeBytes = sizeBytes,
                    sourcePackageName = manifest.sourcePackageName,
                    sourceFilesDir = manifest.sourceFilesDir,
                    targetFilesDir = context.filesDir.absolutePath,
                )
            }
            return
        }
        destFile.outputStream().use { output ->
            var remaining = sizeBytes
            while (remaining > 0L) {
                val read = input.read(copyBuf, 0, minOf(copyBuf.size.toLong(), remaining).toInt())
                if (read < 0) break
                output.write(copyBuf, 0, read)
                remaining -= read
            }
        }
    }

    private fun resolveStagedTargetFile(
        pendingDir: File,
        rootKind: Byte,
        relativePath: String,
    ): File {
        require(rootKind == ROOT_FILES || rootKind == ROOT_NO_BACKUP) {
            dataStr(R.string.backup_err_root_kind, "Forbidden backup root kind: %1\$s", rootKind.toString())
        }
        val clean = BackupPathRewriter.sanitizeRelativePath(relativePath)
        val parts = clean.split('/', limit = 2)
        val topDir = parts.first()
        val subPath = parts.getOrElse(1) { "" }
        if (rootKind == ROOT_NO_BACKUP) {
            require(topDir == MLKIT_MODELS_DIR && subPath.isNotEmpty()) {
                dataStr(R.string.backup_err_nobackup_dir, "Forbidden noBackup directory in backup: %1\$s", topDir)
            }
            return File(pendingDir, "$STAGED_NO_BACKUP_DIR/$topDir/$subPath")
        }
        if (clean == "profiles_registry.json") {
            return File(pendingDir, clean)
        }
        require(topDir in allowedFilesTopDirs && subPath.isNotEmpty()) {
            dataStr(R.string.backup_err_forbidden_path, "Forbidden backup path: %1\$s", clean)
        }
        return if (topDir == "profiles" || topDir == "mozilla") {
            File(pendingDir, clean)
        } else {
            File(pendingDir, "$STAGED_STATIC_DIR/$topDir/$subPath")
        }
    }

    fun stagePrefsPayload(pendingDir: File, payload: BackupPrefsPayload, manifest: BackupManifest) {
        pendingDir.mkdirs()
        File(pendingDir, STAGED_PREFS_FILE).writeText(stagingJson.encodeToString(payload), Charsets.UTF_8)
        File(pendingDir, STAGED_MANIFEST_FILE).writeText(stagingJson.encodeToString(manifest), Charsets.UTF_8)
    }

    fun commitStaticStaging(filesDir: File, noBackupDir: File) {
        val pendingDir = File(filesDir, PENDING_RESTORE_DIR)
        applyStaticGroup(File(pendingDir, STAGED_STATIC_DIR), filesDir)
        applyStaticGroup(File(pendingDir, STAGED_NO_BACKUP_DIR), noBackupDir)
        for (parent in listOf(filesDir, noBackupDir)) {
            val staged = parent.listFiles()?.filter { it.isDirectory && it.name.endsWith(STAGING_SUFFIX) }.orEmpty()
            for (src in staged) {
                val targetName = src.name.removeSuffix(STAGING_SUFFIX)
                swapDirectory(src, File(parent, targetName))
            }
        }
    }

    private fun applyStaticGroup(stagedRoot: File, liveParent: File) {
        if (!stagedRoot.isDirectory) return
        stagedRoot.listFiles()?.filter { it.isDirectory }?.forEach { src ->
            swapDirectory(src, File(liveParent, src.name))
        }
    }

    fun cleanStagedTempDirs(filesDir: File, noBackupDir: File) {
        File(filesDir, PENDING_RESTORE_DIR).deleteRecursively()
        File(noBackupDir, SecureVault.PENDING_VAULT_FILE_NAME).delete()
        for (parent in listOf(filesDir, noBackupDir)) {
            parent.listFiles()
                ?.filter { it.name.endsWith(STAGING_SUFFIX) }
                ?.forEach { it.deleteRecursively() }
        }
    }

    fun applyPendingRestoreDir(context: Context): Boolean {
        val filesDir = context.filesDir
        val pendingDir = File(filesDir, PENDING_RESTORE_DIR)
        if (!File(pendingDir, READY_MARKER).isFile) return false
        commitStaticStaging(filesDir, context.noBackupFilesDir)
        applyStagedPrefsIfPresent(context, pendingDir)
        SecureVault(context).applyPendingRestoreIfPresent()
        applyPendingCoreFiles(pendingDir, filesDir)
        pendingDir.deleteRecursively()
        return true
    }

    fun applyPendingRestoreDir(filesDir: File): Boolean {
        val pendingDir = File(filesDir, PENDING_RESTORE_DIR)
        if (!File(pendingDir, READY_MARKER).isFile) return false
        applyStaticGroup(File(pendingDir, STAGED_STATIC_DIR), filesDir)
        applyPendingCoreFiles(pendingDir, filesDir)
        pendingDir.deleteRecursively()
        return true
    }

    private fun applyStagedPrefsIfPresent(context: Context, pendingDir: File) {
        val prefsFile = File(pendingDir, STAGED_PREFS_FILE)
        val manifestFile = File(pendingDir, STAGED_MANIFEST_FILE)
        if (!prefsFile.isFile || !manifestFile.isFile) return
        val prefs = stagingJson.decodeFromString<BackupPrefsPayload>(prefsFile.readText(Charsets.UTF_8))
        val manifest = stagingJson.decodeFromString<BackupManifest>(manifestFile.readText(Charsets.UTF_8))
        BackupPrefsCodec.applyPrefsPayload(context, prefs, manifest)
    }

    private fun applyPendingCoreFiles(pendingDir: File, filesDir: File) {
        val stagedRegistry = File(pendingDir, "profiles_registry.json")
        if (stagedRegistry.isFile) {
            replaceFileAtomically(stagedRegistry, File(filesDir, "profiles_registry.json"))
        }
        val stagedProfiles = File(pendingDir, "profiles")
        if (stagedProfiles.isDirectory) swapDirectory(stagedProfiles, File(filesDir, "profiles"))
        val stagedMozilla = File(pendingDir, "mozilla")
        if (stagedMozilla.isDirectory) {
            val targetMozilla = File(filesDir, "mozilla")
            swapDirectory(stagedMozilla, targetMozilla)
            targetMozilla.walkTopDown().forEach { f ->
                if (f.name == "lock" || f.name == ".parentlock") f.delete()
            }
        }
    }

    private fun replaceFileAtomically(staged: File, target: File) {
        val backup = File(target.parentFile, "${target.name}.old_bak")
        val hadTarget = target.exists()
        if (backup.exists()) backup.delete()
        if (hadTarget && !target.renameTo(backup)) {
            target.copyTo(backup, overwrite = true)
        }
        try {
            if (!staged.renameTo(target)) {
                staged.copyTo(target, overwrite = true)
                staged.delete()
            }
            if (hadTarget) backup.delete()
        } catch (err: IOException) {
            rollbackFile(backup, target, hadTarget)
            throw err
        }
    }

    private fun rollbackFile(backup: File, target: File, hadTarget: Boolean) {
        if (!hadTarget || !backup.exists()) return
        if (!backup.renameTo(target)) {
            runCatching { backup.copyTo(target, overwrite = true) }
            Log.e(TAG, "Rollback renameTo failed for ${target.name}")
        }
    }

    private fun swapDirectory(staged: File, target: File) {
        val backup = File(target.parentFile, "${target.name}.old_bak")
        if (backup.exists()) backup.deleteRecursively()
        val movedToBackup = if (target.exists()) {
            target.renameTo(backup) || run {
                target.copyRecursively(backup, overwrite = true)
                target.deleteRecursively()
                true
            }
        } else {
            false
        }
        try {
            if (!staged.renameTo(target)) {
                staged.copyRecursively(target, overwrite = true)
                staged.deleteRecursively()
            }
            if (movedToBackup) backup.deleteRecursively()
        } catch (err: IOException) {
            rollbackDirectory(backup, target, movedToBackup)
            throw err
        } catch (err: SecurityException) {
            rollbackDirectory(backup, target, movedToBackup)
            throw err
        }
    }

    private fun rollbackDirectory(backup: File, target: File, movedToBackup: Boolean) {
        if (target.exists()) target.deleteRecursively()
        if (!movedToBackup || !backup.exists()) return
        if (!backup.renameTo(target)) {
            val copied = runCatching { backup.copyRecursively(target, overwrite = true) }.getOrDefault(false)
            if (!copied) {
                throw IOException(
                    dataStr(R.string.backup_err_rollback, "Failed to restore %1\$s during rollback.", target.name),
                )
            }
            Log.e(TAG, "Rollback renameTo fell back to copy for ${target.name}")
        }
    }

    fun readTreeBytes(tree: BackupTree, name: String, maxBytes: Long = MAX_TREE_READ_BYTES): ByteArray {
        val resolved = checkNotNull(tree.findFileByExactOrPrefix(name)) {
            dataStr(R.string.backup_err_missing_entry, "Missing backup file: %1\$s", name)
        }
        return tree.openInputStream(resolved).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(DEFAULT_BUFFER_SIZE)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                require(total <= maxBytes) {
                    dataStr(R.string.backup_err_entry_limit, "Backup file exceeds size limit: %1\$s", name)
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }

    fun writeTreeBytes(tree: BackupTree, name: String, mimeType: String, bytes: ByteArray) {
        tree.createFile(name, mimeType).openOutput().use { it.write(bytes) }
    }
}
