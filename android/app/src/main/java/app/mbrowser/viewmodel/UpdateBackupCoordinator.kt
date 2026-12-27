package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.engine.ProxyRouteBlocked
import android.content.Context
import android.net.Uri
import android.os.Build
import app.mbrowser.BuildConfig
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.engine.APP_UPDATES_CACHE_DIR
import app.mbrowser.engine.AppReleaseInfo
import app.mbrowser.engine.AppUpdateEngine
import app.mbrowser.engine.AppUpdateInstaller
import app.mbrowser.engine.BackupManifest
import app.mbrowser.engine.BackupOptions
import app.mbrowser.engine.BackupProgress
import app.mbrowser.engine.BackupSizeEstimate
import app.mbrowser.engine.BackupSummary
import app.mbrowser.engine.DataBackupEngine
import app.mbrowser.engine.GITHUB_RELEASES_API_URL
import app.mbrowser.engine.HttpFileTransfer
import app.mbrowser.engine.SafBackupTree
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException


class UpdateBackupCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val logger: AppEventLogger,
    private val proxyPort: ProxyResolutionPort,
    private val gateway: UpdateBackupGateway,
    private val scope: CoroutineScope,
    private val onUpdateCustomization: (app.mbrowser.data.CustomizationConfig.() -> app.mbrowser.data.CustomizationConfig) -> Unit,
    private val onOpenUrlInBrowser: (String) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isPasswordsUnlocked: () -> Boolean = { true },
    private val isPasswordsSessionUnlocked: () -> Boolean = isPasswordsUnlocked,
) {
    private val _appUpdateState = MutableStateFlow(AppUpdateUiState())
    val appUpdateState: StateFlow<AppUpdateUiState> = _appUpdateState.asStateFlow()

    private val _dataBackupState = MutableStateFlow(DataBackupUiState())
    val dataBackupState: StateFlow<DataBackupUiState> = _dataBackupState.asStateFlow()

    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var backupJob: Job? = null

    fun maybeAutoCheckAppUpdates() {
        val st = state.value
        val cust = st.customization
        val elapsed = System.currentTimeMillis() - cust.lastUpdateCheckAtMs
        if (cust.autoCheckUpdates && !st.activeTab.incognito && elapsed >= UPDATE_AUTO_CHECK_INTERVAL_MS) {
            checkForAppUpdates(manual = false)
        } else if (cust.lastUpdateCheckAtMs > 0L) {
            _appUpdateState.update { it.copy(lastCheckedAtMs = cust.lastUpdateCheckAtMs) }
        }
    }

    fun checkForAppUpdates(manual: Boolean = true) {
        if (manual) updateCheckJob?.cancel()
        else if (updateCheckJob?.isActive == true) return
        _appUpdateState.update { it.copy(isChecking = true, errorMessage = null) }
        val st = state.value
        val profileId = st.activeProfileId
        val job = scope.launch {
            val result = try {
                val options = proxyPort.modelTransferOptions(GITHUB_RELEASES_API_URL, st)
                gateway.fetchReleases(options, gateway.supportedAbis, st.customization.includePrereleaseUpdates)
            } catch (error: ProxyRouteBlocked) {
                Result.failure(error)
            }
            val nowMs = System.currentTimeMillis()
            if (state.value.activeProfileId != profileId) {
                _appUpdateState.update { it.copy(isChecking = false) }
                return@launch
            }
            result.onSuccess { releases -> applyReleasesResult(releases, nowMs) }
                .onFailure { err ->
                    val errText = err.message ?: appStr(R.string.updates_check_failed, "Failed to check for updates")
                    logger.log(appStr(R.string.updates_category, "Updates"), "WARN", errText)
                    _appUpdateState.update { cur ->
                        cur.copy(isChecking = false, errorMessage = if (manual) errText else null)
                    }
                }
        }
        updateCheckJob = job
        job.invokeOnCompletion { if (updateCheckJob === job) updateCheckJob = null }
    }

    private suspend fun applyReleasesResult(releases: List<AppReleaseInfo>, nowMs: Long) {
        val latest = releases.firstOrNull()
        val hasUpdate = latest != null && AppUpdateEngine.isNewerVersion(latest.tagName, gateway.currentVersionName)
        val readyApk = withContext(ioDispatcher) { findCachedReleaseApk(latest) }
        _appUpdateState.update { cur ->
            cur.copy(
                isChecking = false,
                lastCheckedAtMs = nowMs,
                latestRelease = latest,
                releases = releases,
                updateAvailable = hasUpdate,
                errorMessage = null,
                downloadedApkPath = readyApk?.first ?: cur.downloadedApkPath,
                downloadedApkTag = if (readyApk != null) latest?.tagName else cur.downloadedApkTag,
                sha256Verified = readyApk?.second ?: cur.sha256Verified,
            )
        }
        onUpdateCustomization {
            copy(lastUpdateCheckAtMs = nowMs, lastKnownRemoteVersion = latest?.tagName.orEmpty())
        }
        val latestTag = latest?.tagName ?: "none"
        logger.log(
            appStr(R.string.updates_category, "Updates"),
            "INFO",
            if (hasUpdate) {
                appStr(R.string.updates_available_named, "Update available: %1\$s", latestTag)
            } else {
                appStr(R.string.updates_up_to_date, "Up to date")
            },
            mapOf("current" to gateway.currentVersionName, "latest" to latestTag),
        )
    }

    private fun findCachedReleaseApk(release: AppReleaseInfo?): Pair<String, Boolean>? {
        val asset = release?.apkAsset ?: return null
        val cur = _appUpdateState.value
        val expectedHash = cur.sha256Hash?.takeIf { cur.downloadedApkTag == release.tagName && cur.sha256Verified }.orEmpty()
        val cacheDir = gateway.updatesDir.parentFile ?: return null
        val file = AppUpdateEngine.findCachedReleaseApk(cacheDir, asset.name, asset.sizeBytes, expectedHash) ?: return null
        return file.absolutePath to true
    }

    fun downloadReleaseUpdate(release: AppReleaseInfo) {
        updateDownloadJob?.cancel()
        val safeName = runCatching { AppUpdateEngine.sanitizeAssetFileName(release.apkAsset.name) }.getOrElse { err ->
            failUpdateDownload(err.message ?: appStr(R.string.updates_invalid_filename, "Invalid update filename"))
            return
        }
        val dest = File(gateway.updatesDir, safeName)
        val profile = state.value
        _appUpdateState.update {
            it.copy(
                downloadingTag = release.tagName,
                downloadedBytes = 0L,
                totalBytes = release.apkAsset.sizeBytes,
                speedBytesPerSec = 0L,
                verifyingSha256 = false,
                errorMessage = null,
                needsInstallPermission = false,
            )
        }
        val job = scope.launch {
            try {
                val options = proxyPort.modelTransferOptions(release.apkAsset.downloadUrl, profile)
                gateway.downloadFile(
                    release.apkAsset.downloadUrl,
                    dest,
                    options,
                    release.apkAsset.sizeBytes.takeIf { it > 0L },
                ) { prog ->
                    _appUpdateState.update { cur ->
                        if (cur.downloadingTag != release.tagName) cur
                        else cur.copy(
                            downloadedBytes = prog.bytes,
                            totalBytes = if (prog.total > 0L) prog.total else cur.totalBytes,
                            speedBytesPerSec = prog.speedBytesPerSec,
                        )
                    }
                }
                finalizeDownloadedUpdate(release, dest, options)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                failUpdateDownload(e.message ?: appStr(R.string.updates_apk_download_error, "APK download error"))
            } catch (e: IllegalStateException) {
                failUpdateDownload(e.message ?: appStr(R.string.updates_apk_download_error, "APK download error"))
            }
        }
        val failJob = updateDownloadJob
        updateDownloadJob = job
        job.invokeOnCompletion { if (updateDownloadJob === job) updateDownloadJob = null }
        failJob?.cancel()
    }

    private suspend fun finalizeDownloadedUpdate(
        release: AppReleaseInfo,
        dest: File,
        options: HttpFileTransfer.Options,
    ) {
        _appUpdateState.update { it.copy(verifyingSha256 = true, speedBytesPerSec = 0L) }
        val actualHash = withContext(ioDispatcher) { gateway.computeSha256(dest) }
        val shaUrl = release.sha256AssetUrl
        val expectedHash = if (!shaUrl.isNullOrBlank()) {
            gateway.fetchTextBounded(shaUrl, options).getOrNull()?.let { text ->
                AppUpdateEngine.parseExpectedSha256(text, release.apkAsset.name)
            }
        } else null
        if (expectedHash == null || !expectedHash.equals(actualHash, ignoreCase = true)) {
            withContext(ioDispatcher) { dest.delete() }
            val reason = if (expectedHash == null) {
                appStr(R.string.updates_sha256sums_unavailable, "SHA256SUMS.txt file is unavailable")
            } else {
                appStr(R.string.updates_sha256_mismatch_named, "SHA-256 mismatch for %1\$s", release.apkAsset.name)
            }
            logger.log(appStr(R.string.updates_category, "Updates"), "ERROR", reason)
            failUpdateDownload(
                if (expectedHash == null) {
                    appStr(R.string.updates_sha256_rejected, "Could not verify SHA-256 checksum. Installation rejected.")
                } else {
                    appStr(R.string.updates_sha256_mismatch_retry, "SHA-256 checksum mismatch. Retry downloading.")
                },
            )
            return
        }
        withContext(ioDispatcher) {
            gateway.updatesDir.listFiles()?.forEach { old ->
                if (old.isFile && old.name != dest.name && old.name.endsWith(".apk", ignoreCase = true)) {
                    old.delete()
                }
            }
        }
        logger.log(
            appStr(R.string.updates_category, "Updates"),
            "INFO",
            appStr(R.string.updates_downloaded_apk_log, "Downloaded APK %1\$s", release.tagName),
            mapOf("sha256Verified" to "true"),
        )
        _appUpdateState.update {
            it.copy(
                downloadingTag = null,
                verifyingSha256 = false,
                downloadedApkPath = dest.absolutePath,
                downloadedApkTag = release.tagName,
                sha256Verified = true,
                sha256Hash = actualHash,
            )
        }
        logger.notifyStatus(appStr(R.string.updates_ready_to_install, "Update %1\$s is ready to install", release.tagName))
    }

    private fun failUpdateDownload(message: String) {
        _appUpdateState.update {
            it.copy(downloadingTag = null, verifyingSha256 = false, speedBytesPerSec = 0L, errorMessage = message)
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        _appUpdateState.update {
            it.copy(
                downloadingTag = null,
                verifyingSha256 = false,
                downloadedBytes = 0L,
                totalBytes = 0L,
                speedBytesPerSec = 0L,
            )
        }
    }

    fun installDownloadedUpdate(context: Context) {
        val file = validateApkBeforeInstall(context) ?: return
        if (!gateway.canInstallPackages(context)) {
            _appUpdateState.update { it.copy(needsInstallPermission = true) }
            gateway.openUnknownSourcesSettings(context)
            logger.notifyStatus(
                appStr(R.string.updates_allow_unknown_sources, "Allow app installs for MBrowser and tap Install"),
            )
            return
        }
        _appUpdateState.update { it.copy(needsInstallPermission = false, errorMessage = null) }
        gateway.launchApkInstall(context, file).onFailure { err ->
            _appUpdateState.update {
                it.copy(
                    errorMessage = err.message ?: appStr(
                        R.string.updates_installer_open_failed,
                        "Could not open Android package installer",
                    ),
                )
            }
        }
    }

    private fun validateApkBeforeInstall(context: Context): File? {
        val cur = _appUpdateState.value
        val file = cur.downloadedApkPath?.let(::File)
        var validFile: File? = null
        if (file == null || !file.isFile) {
            _appUpdateState.update {
                it.copy(
                    downloadedApkPath = null,
                    downloadedApkTag = null,
                    sha256Verified = false,
                    errorMessage = appStr(
                        R.string.updates_apk_missing_redownload,
                        "APK file not found. Download the update again.",
                    ),
                )
            }
        } else if (!cur.sha256Verified) {
            _appUpdateState.update {
                it.copy(
                    errorMessage = appStr(
                        R.string.updates_sha256_unverified_retry,
                        "SHA-256 checksum not verified. Retry downloading.",
                    ),
                )
            }
        } else if (!gateway.verifyApkSignature(context, file)) {
            file.delete()
            logger.log(
                appStr(R.string.updates_category, "Updates"),
                "ERROR",
                appStr(R.string.updates_signature_mismatch_log, "Downloaded APK signature does not match installed app"),
            )
            _appUpdateState.update {
                it.copy(
                    downloadedApkPath = null,
                    downloadedApkTag = null,
                    sha256Verified = false,
                    errorMessage = appStr(
                        R.string.updates_signature_mismatch_msg,
                        "APK signature does not match the installed MBrowser version.",
                    ),
                )
            }
        } else {
            validFile = file
        }
        return validFile
    }

    fun deleteDownloadedUpdateApk() {
        val dir = gateway.updatesDir
        scope.launch(ioDispatcher) { dir.listFiles()?.forEach { if (it.isFile) it.delete() } }
        _appUpdateState.update {
            it.copy(
                downloadedApkPath = null,
                downloadedApkTag = null,
                sha256Verified = false,
                sha256Hash = null,
                needsInstallPermission = false,
            )
        }
    }

    fun openReleaseUrlInBrowser(url: String) {
        onOpenUrlInBrowser(url)
    }

    fun refreshBackupEstimate() {
        scope.launch(ioDispatcher) {
            val est = runCatching { gateway.estimateBackupSizes() }.getOrNull()
            if (est != null) _dataBackupState.update { it.copy(estimate = est) }
        }
    }

    fun updateBackupOptions(options: BackupOptions) {
        _dataBackupState.update { it.copy(options = options, errorMessage = null) }
    }

    fun exportBrowserData(treeUri: Uri, passphrase: String) {
        if (_dataBackupState.value.isBusy) return
        val options = _dataBackupState.value.options
        val activeLocked = options.includeVault && !isPasswordsUnlocked()
        if (activeLocked) {
            _dataBackupState.update {
                it.copy(
                    errorMessage = appStr(
                        R.string.backup_unlock_passwords_first,
                        "Unlock passwords with biometrics before exporting vault",
                    ),
                )
            }
            return
        }
        backupJob?.cancel()
        _dataBackupState.update {
            it.copy(
                isBusy = true,
                activeOperation = "export",
                progress = BackupProgress(appStr(R.string.backup_preparing_data, "Preparing data")),
                errorMessage = null,
                lastSuccessMessage = null,
            )
        }
        val catBackup = appStr(R.string.common_backup, "Backup")
        logger.log(catBackup, "INFO", appStr(R.string.backup_export_started_log, "Starting backup export"))
        backupJob = scope.launch {
            runCatching {
                persistence.flushActiveProfileAndWait()
                verifyOtherProfilesUnlockedIfNeeded(options)
                withContext(ioDispatcher) {
                    gateway.exportBackup(treeUri, options, passphrase) { prog ->
                        _dataBackupState.update { it.copy(progress = prog) }
                    }
                }
            }.onSuccess { summary ->
                val msg = appStr(
                    R.string.backup_export_created,
                    "Backup \"%1\$s\" created (%2\$d files).",
                    summary.folderName,
                    summary.manifest.totalFiles,
                )
                logger.log(catBackup, "INFO", appStr(R.string.backup_export_finished_log, "Export finished: %1\$s", summary.folderName))
                _dataBackupState.update {
                    it.copy(isBusy = false, activeOperation = null, progress = null, lastSuccessMessage = msg)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message ?: appStr(R.string.backup_create_failed, "Could not create backup")
                logger.log(catBackup, "ERROR", appStr(R.string.backup_export_error_log, "Export error: %1\$s", msg))
                _dataBackupState.update {
                    it.copy(isBusy = false, activeOperation = null, progress = null, errorMessage = msg)
                }
            }
        }
    }

    private suspend fun verifyOtherProfilesUnlockedIfNeeded(options: BackupOptions) {
        if (!options.includeVault || isPasswordsSessionUnlocked()) return
        val otherLocked = withContext(ioDispatcher) {
            val activeId = state.value.activeProfileId
            state.value.profiles.any { profile ->
                profile.id != activeId &&
                    persistence.loadLatestProfileState(profile).customization.biometricLockPasswords
            }
        }
        check(!otherLocked) {
            appStr(
                R.string.backup_unlock_passwords_first,
                "Unlock passwords with biometrics before exporting vault",
            )
        }
    }

    fun inspectBackupFolder(treeUri: Uri) {
        if (_dataBackupState.value.isBusy) return
        _dataBackupState.update {
            it.copy(
                isBusy = true,
                activeOperation = "inspect",
                progress = BackupProgress(appStr(R.string.backup_reading_manifest, "Reading manifest.json")),
                errorMessage = null,
                lastSuccessMessage = null,
            )
        }
        backupJob?.cancel()
        backupJob = scope.launch {
            runCatching {
                withContext(ioDispatcher) { gateway.inspectBackup(treeUri) }
            }.onSuccess { (folderName, manifest) ->
                _dataBackupState.update {
                    it.copy(
                        isBusy = false,
                        activeOperation = null,
                        progress = null,
                        inspectedFolderName = folderName,
                        inspectedTreeUri = treeUri,
                        inspectedManifest = manifest,
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _dataBackupState.update {
                    it.copy(
                        isBusy = false,
                        activeOperation = null,
                        progress = null,
                        inspectedFolderName = null,
                        inspectedTreeUri = null,
                        inspectedManifest = null,
                        errorMessage = err.message ?: appStr(R.string.backup_read_folder_failed, "Could not read backup folder"),
                    )
                }
            }
        }
    }

    fun importBrowserData(passphrase: String) {
        val current = _dataBackupState.value
        val treeUri = current.inspectedTreeUri ?: return
        if (current.isBusy) return
        backupJob?.cancel()
        _dataBackupState.update {
            it.copy(
                isBusy = true,
                activeOperation = "import",
                progress = BackupProgress(appStr(R.string.backup_verifying_archive, "Verifying archive")),
                errorMessage = null,
                lastSuccessMessage = null,
            )
        }
        val catBackup = appStr(R.string.common_backup, "Backup")
        logger.log(catBackup, "INFO", appStr(R.string.backup_import_started_log, "Starting backup import"))
        val job = scope.launch {
            val prevSuppress = persistence.suppressPersistenceForPendingRestart
            persistence.suppressPersistenceForPendingRestart = true
            persistence.cancelPendingPersist()
            runCatching {
                withContext(ioDispatcher) {
                    gateway.importBackup(treeUri, passphrase) { prog ->
                        _dataBackupState.update { it.copy(progress = prog) }
                    }
                }
            }.onSuccess { manifest ->
                val msg = appStr(
                    R.string.backup_imported_success,
                    "Imported data from %1\$s (v%2\$s, %3\$d files). Restart browser.",
                    manifest.sourcePackageName,
                    manifest.appVersionName,
                    manifest.totalFiles,
                )
                logger.log(catBackup, "INFO", appStr(R.string.backup_import_finished_log, "Import complete; restart required"))
                _dataBackupState.update {
                    it.copy(
                        isBusy = false,
                        activeOperation = null,
                        progress = null,
                        restartRequired = true,
                        lastSuccessMessage = msg,
                    )
                }
            }.onFailure { err ->
                persistence.suppressPersistenceForPendingRestart = prevSuppress
                if (err is CancellationException) throw err
                val msg = err.message ?: appStr(R.string.backup_import_failed, "Could not import backup")
                logger.log(catBackup, "ERROR", appStr(R.string.backup_import_error_log, "Import error: %1\$s", msg))
                _dataBackupState.update {
                    it.copy(isBusy = false, activeOperation = null, progress = null, errorMessage = msg)
                }
            }
        }
        backupJob = job
    }

    fun cancelBackupOperation() {
        backupJob?.cancel()
        backupJob = null
        _dataBackupState.update {
            it.copy(
                isBusy = false,
                activeOperation = null,
                progress = null,
                errorMessage = appStr(R.string.backup_cancelled, "Backup operation cancelled."),
            )
        }
    }

    fun restartForRestoredData(context: Context) {
        gateway.restartApplication(context.applicationContext)
    }

    private companion object {
        const val UPDATE_AUTO_CHECK_INTERVAL_MS = 24L * 3_600_000L
    }
}
