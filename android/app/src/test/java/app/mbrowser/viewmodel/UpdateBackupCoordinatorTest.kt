package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.engine.AppReleaseAsset
import app.mbrowser.engine.AppReleaseInfo
import app.mbrowser.engine.BackupManifest
import app.mbrowser.engine.BackupOptions
import app.mbrowser.engine.BackupProgress
import app.mbrowser.engine.BackupSizeEstimate
import app.mbrowser.engine.BackupSummary
import app.mbrowser.engine.HttpFileTransfer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateBackupCoordinatorTest {

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        var persistCount = 0
        override fun persistActiveProfile(immediate: Boolean) { persistCount++ }
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class FakeLogger : AppEventLogger {
        val statuses = mutableListOf<String>()
        override fun log(category: String, level: String, message: String, metadata: Map<String, String>) = Unit
        override fun notifyStatus(message: String) { statuses += message }
    }

    private class FakeProxyPort : ProxyResolutionPort {
        override fun resolveEffectiveProxyForUrl(
            url: String,
            incognito: Boolean,
            documentUrl: String?,
            privateProxyEnabled: Boolean,
            state: MBrowserUiState,
        ): ProxyProfile? = null

        override fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options =
            HttpFileTransfer.Options()

        override fun fetchBytesWithProxy(
            url: String,
            incognito: Boolean,
            imageDocumentUrl: String?,
            imageReferrerPolicy: String,
            maxBytes: Int,
            bypassCache: Boolean,
        ): Pair<ByteArray, String>? = null
    }

    private class FakeUpdateBackupGateway(override val updatesDir: File) : UpdateBackupGateway {
        override val currentVersionName: String = "1.1.3"
        override val currentVersionCode: Int = 6
        override val supportedAbis: List<String> = listOf("arm64-v8a")

        var releasesResult: Result<List<AppReleaseInfo>> = Result.success(emptyList())
        var sizeEstimate = BackupSizeEstimate(1000L, 2000L, 3000L, 4)

        private val shaHex = "deadbeef".repeat(8)

        override suspend fun fetchReleases(
            options: HttpFileTransfer.Options,
            abis: List<String>,
            includePrereleases: Boolean,
        ): Result<List<AppReleaseInfo>> = releasesResult

        override suspend fun fetchTextBounded(url: String, options: HttpFileTransfer.Options): Result<String> =
            Result.success("$shaHex  MBrowser-v1.2.0.apk")

        override suspend fun downloadFile(
            url: String,
            dest: File,
            options: HttpFileTransfer.Options,
            expectedBytes: Long?,
            onProgress: (HttpFileTransfer.Progress) -> Unit,
        ) {
            dest.parentFile?.mkdirs()
            dest.writeText("apk-bytes")
            onProgress(HttpFileTransfer.Progress(bytes = 9L, total = 9L, resumable = true, speedBytesPerSec = 9L))
        }

        var verifySignatureResult: Boolean = true
        override fun computeSha256(file: File): String = shaHex
        override fun verifyApkSignature(context: Context, file: File): Boolean = verifySignatureResult
        override fun canInstallPackages(context: Context): Boolean = true
        override fun openUnknownSourcesSettings(context: Context) = Unit
        override fun launchApkInstall(context: Context, file: File): Result<Unit> = Result.success(Unit)
        override fun estimateBackupSizes(): BackupSizeEstimate = sizeEstimate

        override suspend fun exportBackup(
            treeUri: Uri,
            options: BackupOptions,
            passphrase: String,
            onProgress: (BackupProgress) -> Unit,
        ): BackupSummary {
            val manifest = BackupManifest(
                appVersionName = "1.1.3",
                appVersionCode = 6,
                sourcePackageName = "app.mbrowser",
                sourceFilesDir = "/tmp",
                createdAtMs = 1L,
                hasEncryptedVault = true,
                vaultEntryCount = 2,
                profileCount = 1,
                includedSections = listOf("profiles"),
                totalFiles = 3,
                totalBytes = 1024L,
            )
            return BackupSummary("MBrowserBackup", manifest)
        }

        override fun inspectBackup(treeUri: Uri): Pair<String, BackupManifest> =
            "MBrowserBackup" to BackupManifest(
                appVersionName = "1.1.3",
                appVersionCode = 6,
                sourcePackageName = "app.mbrowser",
                sourceFilesDir = "/tmp",
                createdAtMs = 1L,
                hasEncryptedVault = false,
                vaultEntryCount = 0,
                profileCount = 1,
                includedSections = listOf("profiles"),
                totalFiles = 1,
                totalBytes = 512L,
            )

        override suspend fun importBackup(
            treeUri: Uri,
            passphrase: String,
            onProgress: (BackupProgress) -> Unit,
        ): BackupManifest = inspectBackup(treeUri).second

        override fun restartApplication(context: Context) = Unit
    }

    @Test
    fun checkDownloadAndDeleteReleaseUpdatesStateAccurately() = runTest {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "mbrowser-upd-test-${System.nanoTime()}")
        try {
            val release = AppReleaseInfo(
                tagName = "v1.2.0",
                versionName = "1.2.0",
                title = "MBrowser 1.2.0",
                notes = "Fixes",
                htmlUrl = "https://github.com/example/releases/v1.2.0",
                publishedAt = "2026-12-01",
                isPrerelease = false,
                apkAsset = AppReleaseAsset("MBrowser-v1.2.0.apk", "https://github.com/example/MBrowser.apk", 1024L, "arm64-v8a"),
                sha256AssetUrl = "https://github.com/example/SHA256SUMS",
            )
            val gateway = FakeUpdateBackupGateway(tempDir).apply {
                releasesResult = Result.success(listOf(release))
            }
            val openedUrls = mutableListOf<String>()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coord = UpdateBackupCoordinator(
                state = UiStateHolder(MBrowserUiState()),
                persistence = FakePersistence(),
                logger = FakeLogger(),
                proxyPort = FakeProxyPort(),
                gateway = gateway,
                scope = this,
                onUpdateCustomization = {},
                onOpenUrlInBrowser = { openedUrls += it },
                ioDispatcher = dispatcher,
            )

            coord.checkForAppUpdates(manual = true)
            advanceUntilIdle()
            assertTrue(coord.appUpdateState.value.updateAvailable)
            assertEquals("1.2.0", coord.appUpdateState.value.latestRelease?.versionName)

            coord.downloadReleaseUpdate(release)
            advanceUntilIdle()
            assertTrue(coord.appUpdateState.value.sha256Verified)
            assertNotNull(coord.appUpdateState.value.downloadedApkPath)
            assertTrue(File(coord.appUpdateState.value.downloadedApkPath!!).exists())

            coord.openReleaseUrlInBrowser(release.htmlUrl)
            assertEquals(listOf(release.htmlUrl), openedUrls)

            coord.deleteDownloadedUpdateApk()
            assertNull(coord.appUpdateState.value.downloadedApkPath)
            assertFalse(coord.appUpdateState.value.sha256Verified)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun backupEstimateAndOptionsUpdateState() = runTest {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "mbrowser-bak-test-${System.nanoTime()}")
        try {
            val gateway = FakeUpdateBackupGateway(tempDir)
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coord = UpdateBackupCoordinator(
                state = UiStateHolder(MBrowserUiState()),
                persistence = FakePersistence(),
                logger = FakeLogger(),
                proxyPort = FakeProxyPort(),
                gateway = gateway,
                scope = this,
                onUpdateCustomization = {},
                onOpenUrlInBrowser = {},
                ioDispatcher = dispatcher,
            )

            coord.refreshBackupEstimate()
            advanceUntilIdle()
            assertEquals(1000L, coord.dataBackupState.value.estimate?.profilesAndMediaBytes)

            val nextOpts = BackupOptions(includeGeckoSession = false, includeModels = true)
            coord.updateBackupOptions(nextOpts)
            assertFalse(coord.dataBackupState.value.options.includeGeckoSession)
            assertTrue(coord.dataBackupState.value.options.includeModels)

            // Guard returns early without starting when no folder inspected yet
            coord.importBrowserData("passphrase")
            assertFalse(coord.dataBackupState.value.isBusy)
            assertNull(coord.dataBackupState.value.inspectedTreeUri)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
