package app.mbrowser.engine

import android.content.Context
import java.io.File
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
    private const val STAGING_SUFFIX = ".restore_tmp"
    private const val MAX_JSON_REWRITE_BYTES = 32L * 1024L * 1024L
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
        val destFile = resolveStagedTargetFile(context, pendingDir, rootKind, relativePath)
        destFile.parentFile?.mkdirs()
        val rewriteJson = sizeBytes <= MAX_JSON_REWRITE_BYTES && BackupPathRewriter.shouldRewriteJsonPath(relativePath)
        if (rewriteJson) {
            val rawText = input.readBytes().decodeToString()
            val rewritten = BackupPathRewriter.rewritePackagePaths(
                rawText,
                manifest.sourcePackageName,
                manifest.sourceFilesDir,
                context.filesDir.absolutePath,
            )
            destFile.writeText(rewritten, Charsets.UTF_8)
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
        context: Context,
        pendingDir: File,
        rootKind: Byte,
        relativePath: String,
    ): File {
        val parts = relativePath.split('/', limit = 2)
        val topDir = parts.first()
        val subPath = parts.getOrElse(1) { "" }
        return when {
            rootKind == ROOT_NO_BACKUP ->
                File(File(context.noBackupFilesDir, "$topDir$STAGING_SUFFIX"), subPath)
            relativePath == "profiles_registry.json" || topDir == "profiles" || topDir == "mozilla" ->
                File(pendingDir, relativePath)
            subPath.isNotEmpty() ->
                File(File(context.filesDir, "$topDir$STAGING_SUFFIX"), subPath)
            else -> File(pendingDir, relativePath)
        }
    }

    fun commitStaticStaging(filesDir: File, noBackupDir: File) {
        for (parent in listOf(filesDir, noBackupDir)) {
            val staged = parent.listFiles()?.filter { it.isDirectory && it.name.endsWith(STAGING_SUFFIX) }.orEmpty()
            for (src in staged) {
                val targetName = src.name.removeSuffix(STAGING_SUFFIX)
                swapDirectory(src, File(parent, targetName))
            }
        }
    }

    fun cleanStagedTempDirs(filesDir: File, noBackupDir: File) {
        File(filesDir, PENDING_RESTORE_DIR).deleteRecursively()
        for (parent in listOf(filesDir, noBackupDir)) {
            parent.listFiles()
                ?.filter { it.name.endsWith(STAGING_SUFFIX) }
                ?.forEach { it.deleteRecursively() }
        }
    }

    fun applyPendingRestoreDir(filesDir: File): Boolean {
        val pendingDir = File(filesDir, PENDING_RESTORE_DIR)
        if (!File(pendingDir, READY_MARKER).isFile) return false
        val stagedRegistry = File(pendingDir, "profiles_registry.json")
        if (stagedRegistry.isFile) {
            val targetRegistry = File(filesDir, "profiles_registry.json")
            targetRegistry.delete()
            if (!stagedRegistry.renameTo(targetRegistry)) {
                stagedRegistry.copyTo(targetRegistry, overwrite = true)
            }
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
        pendingDir.deleteRecursively()
        return true
    }

    @Suppress("TooGenericExceptionCaught") // Roll back target directory from backup on copy/rename failure.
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
        } catch (err: Exception) {
            if (target.exists()) target.deleteRecursively()
            if (movedToBackup && backup.exists()) backup.renameTo(target)
            throw err
        }
    }

    fun readTreeBytes(tree: BackupTree, name: String): ByteArray {
        val resolved = checkNotNull(tree.findFileByExactOrPrefix(name)) {
            "Отсутствует файл резервной копии: $name"
        }
        return tree.openInputStream(resolved).use { it.readBytes() }
    }

    fun writeTreeBytes(tree: BackupTree, name: String, mimeType: String, bytes: ByteArray) {
        tree.createFile(name, mimeType).openOutput().use { it.write(bytes) }
    }
}
