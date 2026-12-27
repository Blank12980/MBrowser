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


internal interface UpdateBackupGateway {
    val currentVersionName: String
    val currentVersionCode: Int
    val supportedAbis: List<String>
    val updatesDir: File

    suspend fun fetchReleases(
        options: HttpFileTransfer.Options,
        abis: List<String>,
        includePrereleases: Boolean,
    ): Result<List<AppReleaseInfo>>

    suspend fun fetchTextBounded(url: String, options: HttpFileTransfer.Options): Result<String>
    suspend fun downloadFile(
        url: String,
        dest: File,
        options: HttpFileTransfer.Options,
        expectedBytes: Long?,
        onProgress: (HttpFileTransfer.Progress) -> Unit,
    )

    fun computeSha256(file: File): String
    fun verifyApkSignature(context: Context, file: File): Boolean
    fun canInstallPackages(context: Context): Boolean
    fun openUnknownSourcesSettings(context: Context)
    fun launchApkInstall(context: Context, file: File): Result<Unit>

    fun estimateBackupSizes(): BackupSizeEstimate
    suspend fun exportBackup(
        treeUri: Uri,
        options: BackupOptions,
        passphrase: String,
        onProgress: (BackupProgress) -> Unit,
    ): BackupSummary

    fun inspectBackup(treeUri: Uri): Pair<String, BackupManifest>
    suspend fun importBackup(
        treeUri: Uri,
        passphrase: String,
        onProgress: (BackupProgress) -> Unit,
    ): BackupManifest

    fun restartApplication(context: Context)
}

internal class AndroidUpdateBackupGateway(
    private val appContext: Context,
    private val repo: MBrowserRepository,
    private val fileTransfer: HttpFileTransfer,
) : UpdateBackupGateway {
    override val currentVersionName: String get() = BuildConfig.VERSION_NAME
    override val currentVersionCode: Int get() = BuildConfig.VERSION_CODE
    override val supportedAbis: List<String> get() = Build.SUPPORTED_ABIS.toList()
    override val updatesDir: File get() = File(appContext.cacheDir, APP_UPDATES_CACHE_DIR)

    override suspend fun fetchReleases(
        options: HttpFileTransfer.Options,
        abis: List<String>,
        includePrereleases: Boolean,
    ): Result<List<AppReleaseInfo>> = AppUpdateEngine.fetchReleases(options, abis, includePrereleases, currentVersionName)

    override suspend fun fetchTextBounded(url: String, options: HttpFileTransfer.Options): Result<String> =
        AppUpdateEngine.fetchTextBounded(url, options, currentVersionName)

    override suspend fun downloadFile(
        url: String,
        dest: File,
        options: HttpFileTransfer.Options,
        expectedBytes: Long?,
        onProgress: (HttpFileTransfer.Progress) -> Unit,
    ) {
        fileTransfer.download(url, dest, options, expectedBytes, onProgress)
    }

    override fun computeSha256(file: File): String = AppUpdateEngine.computeFileSha256(file)
    override fun verifyApkSignature(context: Context, file: File): Boolean =
        AppUpdateInstaller.verifyApkSignatureMatchesInstalled(context, file)
    override fun canInstallPackages(context: Context): Boolean = AppUpdateInstaller.canInstallPackages(context)
    override fun openUnknownSourcesSettings(context: Context) = AppUpdateInstaller.openUnknownSourcesSettings(context)
    override fun launchApkInstall(context: Context, file: File): Result<Unit> = AppUpdateInstaller.launchApkInstall(context, file)

    override fun estimateBackupSizes(): BackupSizeEstimate = DataBackupEngine.estimateSizes(appContext, repo)

    override suspend fun exportBackup(
        treeUri: Uri,
        options: BackupOptions,
        passphrase: String,
        onProgress: (BackupProgress) -> Unit,
    ): BackupSummary {
        val parentTree = SafBackupTree(appContext.contentResolver, treeUri)
        return DataBackupEngine.exportBackup(
            context = appContext,
            repository = repo,
            parentTree = parentTree,
            options = options,
            passphrase = passphrase,
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            onProgress = onProgress,
        )
    }

    override fun inspectBackup(treeUri: Uri): Pair<String, BackupManifest> =
        DataBackupEngine.inspectBackup(SafBackupTree(appContext.contentResolver, treeUri))

    override suspend fun importBackup(
        treeUri: Uri,
        passphrase: String,
        onProgress: (BackupProgress) -> Unit,
    ): BackupManifest {
        val tree = SafBackupTree(appContext.contentResolver, treeUri)
        return DataBackupEngine.importBackup(appContext, repo, tree, passphrase, onProgress)
    }

    override fun restartApplication(context: Context) {
        DataBackupEngine.restartApplication(context.applicationContext)
    }
}

