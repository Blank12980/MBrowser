package app.mbrowser.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import app.mbrowser.core.data.R
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.discardPendingVaultRestore
import app.mbrowser.data.stageVaultRestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BackupOptions(
    val includeVault: Boolean = true,
    val includeGeckoSession: Boolean = true,
    val includeModels: Boolean = true,
)

data class BackupProgress(
    val stage: String,
    val processedFiles: Int = 0,
    val totalFiles: Int = 0,
    val processedBytes: Long = 0L,
    val totalBytes: Long = 0L,
)

data class BackupSizeEstimate(
    val profilesAndMediaBytes: Long,
    val geckoBytes: Long,
    val modelsBytes: Long,
    val vaultEntryCount: Int,
)

data class BackupSummary(
    val folderName: String,
    val manifest: BackupManifest,
)

/**
 * Full profile, GeckoView session, encrypted SecureVault, and ML model backup & cross-package migration engine.
 */
object DataBackupEngine {
    const val ROOT_FILES: Byte = BackupRestoreStaging.ROOT_FILES
    const val ROOT_NO_BACKUP: Byte = BackupRestoreStaging.ROOT_NO_BACKUP
    const val PENDING_RESTORE_DIR = BackupRestoreStaging.PENDING_RESTORE_DIR
    const val READY_MARKER = BackupRestoreStaging.READY_MARKER

    private const val FORMAT_VERSION = 1
    private const val BACKUP_VAULT_AAD = "backup:vault"
    private const val BACKUP_PREFS_AAD = "backup:prefs"
    private const val BACKUP_MANIFEST_AAD = "backup:manifest"
    private const val PROGRESS_EMIT_INTERVAL_BYTES = 1_048_576L
    private const val RESTORE_IO_BUF_BYTES = 262_144
    private val backupJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun estimateSizes(context: Context, repository: MBrowserRepository): BackupSizeEstimate {
        val filesDir = context.filesDir
        val entries = BackupRestoreStaging.collectExportEntries(
            filesDir = filesDir,
            noBackupDir = context.noBackupFilesDir,
            options = BackupOptions(includeVault = true, includeGeckoSession = true, includeModels = true),
        )
        var baseBytes = 0L
        var geckoBytes = 0L
        var modelsBytes = 0L
        for (entry in entries) {
            val size = entry.file.length()
            when {
                entry.relativePath.startsWith("mozilla/") -> geckoBytes += size
                entry.rootKind == ROOT_NO_BACKUP ||
                    entry.relativePath.startsWith("ocr_models/") ||
                    entry.relativePath.startsWith("translation-models/") -> modelsBytes += size
                else -> baseBytes += size
            }
        }
        return BackupSizeEstimate(
            profilesAndMediaBytes = baseBytes,
            geckoBytes = geckoBytes,
            modelsBytes = modelsBytes,
            vaultEntryCount = repository.exportVaultEntries().size,
        )
    }

    fun resolveBackupTree(tree: BackupTree): BackupTree? {
        if (tree.findFileByExactOrPrefix("manifest.json") != null) return tree
        val candidates = tree.listChildDirectories()
            .filter { it.displayName.startsWith("MBrowser-backup-") }
            .sortedByDescending { it.displayName }
        return candidates.firstOrNull { it.findFileByExactOrPrefix("manifest.json") != null }
    }

    fun inspectBackup(tree: BackupTree): Pair<String, BackupManifest> {
        val backupTree = checkNotNull(resolveBackupTree(tree)) {
            dataStr(
                R.string.backup_err_no_manifest,
                "manifest.json for an MBrowser backup was not found in the selected folder.",
            )
        }
        val manifestBytes = BackupRestoreStaging.readTreeBytes(backupTree, "manifest.json")
        val manifest = backupJson.decodeFromString<BackupManifest>(manifestBytes.decodeToString())
        require(manifest.formatVersion == FORMAT_VERSION) {
            dataStr(
                R.string.backup_err_manifest_ver,
                "Unsupported backup format version: %1\$d.",
                manifest.formatVersion,
            )
        }
        return backupTree.displayName.ifBlank {
            dataStr(R.string.backup_selected_folder, "Selected folder")
        } to manifest
    }

    suspend fun exportBackup(
        context: Context,
        repository: MBrowserRepository,
        parentTree: BackupTree,
        options: BackupOptions,
        passphrase: String,
        appVersionName: String = "",
        appVersionCode: Int = 0,
        onProgress: (BackupProgress) -> Unit,
    ): BackupSummary {
        validateExportPassphrase(passphrase)
        val encryptPayload = passphrase.isNotBlank()
        val vaultEntries = if (options.includeVault) repository.exportVaultEntries() else emptyMap()
        val hasVault = vaultEntries.isNotEmpty()
        val encryptedVault = if (hasVault) {
            BackupVaultCrypto.encryptEntries(vaultEntries, passphrase, BACKUP_VAULT_AAD)
        } else {
            null
        }
        val entries = BackupRestoreStaging.collectExportEntries(context.filesDir, context.noBackupFilesDir, options)
        val totalBytes = entries.sumOf { it.file.length() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val folderTree = parentTree.createSubdirectory("MBrowser-backup-$stamp")
        var succeeded = false
        try {
            val vaultSha256 = if (encryptedVault != null) {
                BackupRestoreStaging.writeTreeBytes(folderTree, "vault.enc", "application/octet-stream", encryptedVault)
                BackupVaultCrypto.sha256Hex(encryptedVault)
            } else {
                ""
            }
            val prefsSha256 = writeBackupPrefs(context, folderTree, options.includeModels, passphrase, encryptPayload)
            val chunks = writeArchiveEntries(folderTree, entries, totalBytes, passphrase.takeIf { encryptPayload }, onProgress)
            val sections = buildBackupSections(options, hasVault, vaultEntries.size)
            val (resolvedVersionName, resolvedVersionCode) = resolveAppVersion(context, appVersionName, appVersionCode)
            val manifest = BackupManifest(
                formatVersion = FORMAT_VERSION,
                appVersionName = resolvedVersionName,
                appVersionCode = resolvedVersionCode,
                sourcePackageName = context.packageName,
                sourceFilesDir = context.filesDir.absolutePath,
                createdAtMs = System.currentTimeMillis(),
                hasEncryptedVault = hasVault,
                vaultEntryCount = vaultEntries.size,
                profileCount = repository.loadProfiles().size,
                includedSections = sections,
                totalFiles = entries.size,
                totalBytes = totalBytes,
                payloadChunks = chunks,
                payloadEncrypted = encryptPayload,
                vaultSha256 = vaultSha256,
                prefsSha256 = prefsSha256,
            )
            writeManifestFiles(folderTree, manifest, passphrase, encryptPayload)
            succeeded = true
            return BackupSummary(folderTree.displayName, manifest)
        } finally {
            if (!succeeded) {
                runCatching { folderTree.delete() }
            }
        }
    }

    private fun validateExportPassphrase(passphrase: String) {
        if (passphrase.isNotEmpty()) {
            BackupVaultCrypto.validateNewPassphrase(passphrase)
        }
    }

    private fun buildBackupSections(
        options: BackupOptions,
        hasVault: Boolean,
        vaultCount: Int,
    ): List<String> = buildList {
        add(dataStr(R.string.backup_sec_profiles, "Profiles, tabs, books, and media"))
        if (hasVault) {
            add(dataStr(R.string.backup_sec_vault, "Passwords and API keys (%1\$d)", vaultCount))
        }
        if (options.includeGeckoSession) {
            add(dataStr(R.string.backup_sec_gecko, "GeckoView session and cookies"))
        }
        if (options.includeModels) {
            add(dataStr(R.string.backup_sec_models, "OCR, translation, and AI agent models"))
        }
    }

    private fun writeManifestFiles(
        folderTree: BackupTree,
        manifest: BackupManifest,
        passphrase: String,
        encryptPayload: Boolean,
    ) {
        val manifestBytes = backupJson.encodeToString(manifest).encodeToByteArray()
        if (encryptPayload) {
            val encryptedManifest = BackupVaultCrypto.encryptBytes(manifestBytes, passphrase, BACKUP_MANIFEST_AAD)
            BackupRestoreStaging.writeTreeBytes(
                folderTree,
                "manifest.enc",
                "application/octet-stream",
                encryptedManifest,
            )
        }
        BackupRestoreStaging.writeTreeBytes(folderTree, "manifest.json", "application/json", manifestBytes)
    }

    private fun writeBackupPrefs(
        context: Context,
        folderTree: BackupTree,
        includeModels: Boolean,
        passphrase: String,
        encryptPayload: Boolean,
    ): String {
        val prefs = BackupPrefsCodec.exportPrefsPayload(context, includeModels = includeModels)
        if (prefs.files.isEmpty()) return ""
        val prefsBytes = backupJson.encodeToString(prefs).encodeToByteArray()
        return if (encryptPayload) {
            val encryptedPrefs = BackupVaultCrypto.encryptBytes(prefsBytes, passphrase, BACKUP_PREFS_AAD)
            BackupRestoreStaging.writeTreeBytes(folderTree, "prefs.enc", "application/octet-stream", encryptedPrefs)
            BackupVaultCrypto.sha256Hex(encryptedPrefs)
        } else {
            BackupRestoreStaging.writeTreeBytes(folderTree, "prefs.json", "application/json", prefsBytes)
            BackupVaultCrypto.sha256Hex(prefsBytes)
        }
    }

    private fun resolveAppVersion(context: Context, appVersionName: String, appVersionCode: Int): Pair<String, Int> {
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
        }.getOrNull()
        val resolvedName = appVersionName.ifBlank { pkgInfo?.versionName.orEmpty().ifBlank { "1.0.0" } }
        val resolvedCode = if (appVersionCode > 0) {
            appVersionCode
        } else {
            pkgInfo?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it).toInt() } ?: 0
        }
        return resolvedName to resolvedCode
    }

    private suspend fun writeArchiveEntries(
        folderTree: BackupTree,
        entries: List<BackupSourceEntry>,
        totalBytes: Long,
        passphrase: String?,
        onProgress: (BackupProgress) -> Unit,
    ): List<BackupChunkInfo> = BackupChunkWriter(folderTree, passphrase = passphrase).use { writer ->
        var processedFiles = 0
        var processedBytes = 0L
        var lastReportedBytes = -PROGRESS_EMIT_INTERVAL_BYTES
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            writer.writeFile(entry.rootKind, entry.relativePath, entry.file) { delta ->
                processedBytes += delta
                if (processedBytes - lastReportedBytes >= PROGRESS_EMIT_INTERVAL_BYTES) {
                    lastReportedBytes = processedBytes
                    onProgress(
                        BackupProgress(
                            dataStr(R.string.backup_phase_copying, "Copying files"),
                            processedFiles,
                            entries.size,
                            processedBytes,
                            totalBytes,
                        ),
                    )
                }
            }
            processedFiles++
        }
        onProgress(
            BackupProgress(
                dataStr(R.string.backup_phase_finalizing, "Finalizing write"),
                processedFiles,
                entries.size,
                processedBytes,
                totalBytes,
            ),
        )
        writer.finish()
    }

    suspend fun importBackup(
        context: Context,
        repository: MBrowserRepository,
        selectedTree: BackupTree,
        passphrase: String,
        onProgress: (BackupProgress) -> Unit,
    ): BackupManifest {
        val backupTree = checkNotNull(resolveBackupTree(selectedTree)) {
            dataStr(
                R.string.backup_err_no_manifest,
                "manifest.json for an MBrowser backup was not found in the selected folder.",
            )
        }
        val (manifest, hasManifestEnc) = loadAndVerifyManifest(backupTree, passphrase)
        val decryptedVault = if (manifest.hasEncryptedVault) {
            decryptBackupVault(backupTree, manifest, passphrase, allowLegacyAad = false)
        } else {
            null
        }
        val prefsPayload = readBackupPrefs(backupTree, manifest, passphrase, allowLegacyAad = !hasManifestEnc && !manifest.payloadEncrypted)
        val pendingDir = File(context.filesDir, PENDING_RESTORE_DIR)
        BackupRestoreStaging.cleanStagedTempDirs(context.filesDir, context.noBackupFilesDir)
        pendingDir.mkdirs()
        var succeeded = false
        try {
            extractBackupPayload(context, backupTree, manifest, pendingDir, passphrase, onProgress)
            if (prefsPayload != null) BackupRestoreStaging.stagePrefsPayload(pendingDir, prefsPayload, manifest)
            if (decryptedVault != null) repository.stageVaultRestore(decryptedVault)
            val readyTemp = File(pendingDir, "$READY_MARKER.tmp")
            readyTemp.outputStream().use { out ->
                out.write(manifest.createdAtMs.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            check(readyTemp.renameTo(File(pendingDir, READY_MARKER))) {
                dataStr(R.string.backup_err_corrupt_enc_file, "Corrupted encrypted backup file.")
            }
            succeeded = true
        } finally {
            if (!succeeded) {
                BackupRestoreStaging.cleanStagedTempDirs(context.filesDir, context.noBackupFilesDir)
                repository.discardPendingVaultRestore()
            }
        }
        return manifest
    }

    private fun loadAndVerifyManifest(backupTree: BackupTree, passphrase: String): Pair<BackupManifest, Boolean> {
        val manifest = backupJson.decodeFromString<BackupManifest>(
            BackupRestoreStaging.readTreeBytes(backupTree, "manifest.json").decodeToString(),
        )
        require(manifest.formatVersion == FORMAT_VERSION) {
            dataStr(R.string.backup_err_manifest_ver, "Unsupported backup format version: %1\$d.", manifest.formatVersion)
        }
        val hasManifestEnc = backupTree.findFileByExactOrPrefix("manifest.enc") != null
        verifyManifestEncryptionMarkers(backupTree, manifest, passphrase, hasManifestEnc)
        if (hasManifestEnc) {
            verifyAuthenticatedManifest(backupTree, manifest, passphrase)
        }
        return manifest to hasManifestEnc
    }

    private fun verifyManifestEncryptionMarkers(
        backupTree: BackupTree,
        manifest: BackupManifest,
        passphrase: String,
        hasManifestEnc: Boolean,
    ) {
        val hasVaultEnc = backupTree.findFileByExactOrPrefix("vault.enc") != null
        val hasPrefsEnc = backupTree.findFileByExactOrPrefix("prefs.enc") != null
        val hasEncryptedMarkers = manifest.payloadEncrypted || manifest.hasEncryptedVault ||
            hasManifestEnc || hasVaultEnc || hasPrefsEnc
        if (hasEncryptedMarkers) {
            require(passphrase.isNotEmpty()) {
                dataStr(R.string.backup_err_passphrase_required, "Enter the passphrase to decrypt the backup.")
            }
            require(hasManifestEnc) {
                dataStr(R.string.backup_err_manifest_enc_missing, "Encrypted backup is missing manifest.enc.")
            }
        } else if (passphrase.isNotEmpty()) {
            require(hasManifestEnc) {
                dataStr(R.string.backup_err_manifest_enc_missing, "Encrypted backup is missing manifest.enc.")
            }
        }
        val inconsistentFlags = (manifest.hasEncryptedVault && !manifest.payloadEncrypted) ||
            (hasVaultEnc && !manifest.hasEncryptedVault) ||
            (hasPrefsEnc && !manifest.payloadEncrypted)
        require(!inconsistentFlags) {
            dataStr(R.string.backup_err_corrupt_enc_file, "Corrupted encrypted backup file.")
        }
    }

    private fun verifyAuthenticatedManifest(backupTree: BackupTree, manifest: BackupManifest, passphrase: String) {
        val encManifest = BackupRestoreStaging.readTreeBytes(backupTree, "manifest.enc")
        val rawManifest = runCatching {
            BackupVaultCrypto.decryptBytes(encManifest, passphrase, BACKUP_MANIFEST_AAD)
        }.getOrElse {
            throw IllegalArgumentException(
                dataStr(R.string.backup_err_corrupt_enc_file, "Corrupted encrypted backup file."),
                it,
            )
        }
        val authManifest = backupJson.decodeFromString<BackupManifest>(rawManifest.decodeToString())
        require(authManifest == manifest) {
            dataStr(R.string.backup_err_corrupt_enc_file, "Corrupted encrypted backup file.")
        }
    }

    private fun decryptBackupVault(
        backupTree: BackupTree,
        manifest: BackupManifest,
        passphrase: String,
        allowLegacyAad: Boolean,
    ): Map<String, String> {
        val vaultBytes = BackupRestoreStaging.readTreeBytes(backupTree, "vault.enc")
        if (manifest.vaultSha256.isNotBlank()) {
            val actual = BackupVaultCrypto.sha256Hex(vaultBytes)
            require(actual.equals(manifest.vaultSha256, ignoreCase = true)) {
                dataStr(R.string.backup_err_hash_mismatch, "Backup file integrity check failed: %1\$s", "vault.enc")
            }
        }
        return runCatching {
            decryptWithOptionalLegacyAad(vaultBytes, passphrase, BACKUP_VAULT_AAD, allowLegacy = allowLegacyAad) { b, p, aad ->
                BackupVaultCrypto.decryptEntries(b, p, aad)
            }
        }.getOrElse {
            throw IllegalArgumentException(
                dataStr(R.string.backup_err_vault_decrypt, "Incorrect passphrase or corrupted vault.enc."),
                it,
            )
        }
    }

    private fun <T> decryptWithOptionalLegacyAad(
        payload: ByteArray,
        passphrase: String,
        aadContext: String,
        allowLegacy: Boolean,
        decrypt: (ByteArray, String, String) -> T,
    ): T = runCatching { decrypt(payload, passphrase, aadContext) }.getOrElse { primaryErr ->
        if (allowLegacy) decrypt(payload, passphrase, "") else throw primaryErr
    }

    private fun readBackupPrefs(
        backupTree: BackupTree,
        manifest: BackupManifest,
        passphrase: String,
        allowLegacyAad: Boolean,
    ): BackupPrefsPayload? {
        if (backupTree.findFileByExactOrPrefix("prefs.enc") != null) {
            val enc = BackupRestoreStaging.readTreeBytes(backupTree, "prefs.enc")
            if (manifest.prefsSha256.isNotBlank()) {
                val actual = BackupVaultCrypto.sha256Hex(enc)
                require(actual.equals(manifest.prefsSha256, ignoreCase = true)) {
                    dataStr(R.string.backup_err_hash_mismatch, "Backup file integrity check failed: %1\$s", "prefs.enc")
                }
            }
            val raw = runCatching {
                decryptWithOptionalLegacyAad(enc, passphrase, BACKUP_PREFS_AAD, allowLegacyAad) { b, p, aad ->
                    BackupVaultCrypto.decryptBytes(b, p, aad)
                }
            }.getOrElse {
                throw IllegalArgumentException(
                    dataStr(R.string.backup_err_prefs_decrypt, "Incorrect passphrase or corrupted prefs.enc."),
                    it,
                )
            }
            return backupJson.decodeFromString<BackupPrefsPayload>(raw.decodeToString())
        }
        if (manifest.payloadEncrypted) return null
        return backupTree.findFileByExactOrPrefix("prefs.json")?.let {
            val rawBytes = BackupRestoreStaging.readTreeBytes(backupTree, "prefs.json")
            if (manifest.prefsSha256.isNotBlank()) {
                val actual = BackupVaultCrypto.sha256Hex(rawBytes)
                require(actual.equals(manifest.prefsSha256, ignoreCase = true)) {
                    dataStr(R.string.backup_err_hash_mismatch, "Backup file integrity check failed: %1\$s", "prefs.json")
                }
            }
            backupJson.decodeFromString<BackupPrefsPayload>(rawBytes.decodeToString())
        }
    }

    private suspend fun extractBackupPayload(
        context: Context,
        backupTree: BackupTree,
        manifest: BackupManifest,
        pendingDir: File,
        passphrase: String,
        onProgress: (BackupProgress) -> Unit,
    ) {
        val copyBuf = ByteArray(RESTORE_IO_BUF_BYTES)
        var processedFiles = 0
        var processedBytes = 0L
        var lastReportedBytes = -PROGRESS_EMIT_INTERVAL_BYTES
        val corCtx = currentCoroutineContext()
        val readerPass = passphrase.takeIf { manifest.payloadEncrypted }
        BackupChunkReader(
            sourceTree = backupTree,
            chunks = manifest.payloadChunks,
            passphrase = readerPass,
            expectedEncrypted = manifest.payloadEncrypted,
        ).readAll { rootKind, relPath, sizeBytes, data ->
            corCtx.ensureActive()
            BackupRestoreStaging.writeEntryToStaging(
                context = context,
                manifest = manifest,
                pendingDir = pendingDir,
                rootKind = rootKind,
                relativePath = relPath,
                sizeBytes = sizeBytes,
                input = data,
                copyBuf = copyBuf,
            )
            processedFiles++
            processedBytes += sizeBytes
            if (processedBytes - lastReportedBytes >= PROGRESS_EMIT_INTERVAL_BYTES) {
                lastReportedBytes = processedBytes
                onProgress(
                    BackupProgress(
                        stage = dataStr(R.string.backup_phase_unpacking, "Unpacking data"),
                        processedFiles = processedFiles,
                        totalFiles = manifest.totalFiles,
                        processedBytes = processedBytes,
                        totalBytes = manifest.totalBytes,
                    ),
                )
            }
        }
        onProgress(
            BackupProgress(
                stage = dataStr(R.string.backup_phase_applying, "Applying data"),
                processedFiles = processedFiles,
                totalFiles = manifest.totalFiles,
                processedBytes = processedBytes,
                totalBytes = manifest.totalBytes,
            ),
        )
    }

    fun applyPendingRestoreIfPresent(context: Context): Boolean =
        BackupRestoreStaging.applyPendingRestoreDir(context)

    fun restartApplication(context: Context) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(launchIntent)
        }
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
