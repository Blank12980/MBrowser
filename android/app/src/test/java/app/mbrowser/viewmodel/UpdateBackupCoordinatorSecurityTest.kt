package app.mbrowser.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.R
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
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UpdateBackupCoordinatorSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakePersistence : ProfilePersistencePort {
        override var suppressPersistenceForPendingRestart: Boolean = false
        override fun persistActiveProfile(immediate: Boolean) = Unit
        override fun cancelPendingPersist() = Unit
        override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) = Unit
        override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState = PersistedProfileState()
        override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = emptyList()
        override fun deleteProfileFiles(profileId: String) = Unit
        override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) = Unit
        override fun cacheDirectoryPath(profileId: String): String = ""
    }

    private class FakeLogger : AppEventLogger {
        override fun log(category: String, level: String, message: String, metadata: Map<String, String>) = Unit
        override fun notifyStatus(message: String) = Unit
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

    private class FakeGateway(override val updatesDir: File) : UpdateBackupGateway {
        override val currentVersionName: String = "1.2.0"
        override val currentVersionCode: Int = 10
        override val supportedAbis: List<String> = listOf("arm64-v8a")
        var checksumResult: Result<String> = Result.success("${"a".repeat(64)}  MBrowser-v1.2.1.apk")
        var verifySignatureResult: Boolean = true
        var installLaunchedCount: Int = 0

        override suspend fun fetchReleases(
            options: HttpFileTransfer.Options,
            abis: List<String>,
            includePrereleases: Boolean,
        ): Result<List<AppReleaseInfo>> = Result.success(emptyList())

        override suspend fun fetchTextBounded(url: String, options: HttpFileTransfer.Options): Result<String> =
            checksumResult

        override suspend fun downloadFile(
            url: String,
            dest: File,
            options: HttpFileTransfer.Options,
            expectedBytes: Long?,
            onProgress: (HttpFileTransfer.Progress) -> Unit,
        ) {
            dest.parentFile?.mkdirs()
            dest.writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        override fun computeSha256(file: File): String = "a".repeat(64)
        override fun verifyApkSignature(context: Context, file: File): Boolean = verifySignatureResult
        override fun canInstallPackages(context: Context): Boolean = true
        override fun openUnknownSourcesSettings(context: Context) = Unit
        override fun launchApkInstall(context: Context, file: File): Result<Unit> {
            installLaunchedCount++
            return Result.success(Unit)
        }

        override fun estimateBackupSizes(): BackupSizeEstimate = BackupSizeEstimate(0L, 0L, 0L, 0)
        override suspend fun exportBackup(
            treeUri: Uri,
            options: BackupOptions,
            passphrase: String,
            onProgress: (BackupProgress) -> Unit,
        ): BackupSummary = error("unused")

        override fun inspectBackup(treeUri: Uri): Pair<String, BackupManifest> = error("unused")
        override suspend fun importBackup(
            treeUri: Uri,
            passphrase: String,
            onProgress: (BackupProgress) -> Unit,
        ): BackupManifest = error("unused")

        override fun restartApplication(context: Context) = Unit
    }

    private fun sampleRelease(shaUrl: String? = "https://github.com/example/SHA256SUMS.txt"): AppReleaseInfo =
        AppReleaseInfo(
            tagName = "v1.2.1",
            versionName = "1.2.1",
            title = "MBrowser 1.2.1",
            notes = "Security",
            htmlUrl = "https://github.com/example/releases/v1.2.1",
            publishedAt = "2026-12-13",
            isPrerelease = false,
            apkAsset = AppReleaseAsset("MBrowser-v1.2.1.apk", "https://github.com/example/MBrowser.apk", 128L, "arm64-v8a"),
            sha256AssetUrl = shaUrl,
        )

    @Test
    fun downloadFailsClosedWhenSha256SumsIsMissingOrFetchFails() = runTest {
        val dir = tempFolder.newFolder("upd-missing-sha")
        val gateway = FakeGateway(dir).apply {
            checksumResult = Result.failure(IllegalStateException("404"))
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coord = UpdateBackupCoordinator(
            state = UiStateHolder(),
            persistence = FakePersistence(),
            logger = FakeLogger(),
            proxyPort = FakeProxyPort(),
            gateway = gateway,
            scope = this,
            onUpdateCustomization = {},
            onOpenUrlInBrowser = {},
            ioDispatcher = dispatcher,
        )

        coord.downloadReleaseUpdate(sampleRelease(shaUrl = null))
        advanceUntilIdle()
        assertNull(coord.appUpdateState.value.downloadedApkPath)
        assertFalse(coord.appUpdateState.value.sha256Verified)
        assertTrue(coord.appUpdateState.value.errorMessage.orEmpty().contains("SHA-256"))

        coord.downloadReleaseUpdate(sampleRelease())
        advanceUntilIdle()
        assertNull(coord.appUpdateState.value.downloadedApkPath)
        assertFalse(coord.appUpdateState.value.sha256Verified)
    }

    @Test
    fun installBlocksAndDeletesApkWhenSignatureDoesNotMatchInstalledApp() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = tempFolder.newFolder("upd-bad-sig")
        val gateway = FakeGateway(dir).apply {
            verifySignatureResult = false
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coord = UpdateBackupCoordinator(
            state = UiStateHolder(),
            persistence = FakePersistence(),
            logger = FakeLogger(),
            proxyPort = FakeProxyPort(),
            gateway = gateway,
            scope = this,
            onUpdateCustomization = {},
            onOpenUrlInBrowser = {},
            ioDispatcher = dispatcher,
        )

        coord.downloadReleaseUpdate(sampleRelease())
        advanceUntilIdle()
        val downloadedPath = coord.appUpdateState.value.downloadedApkPath!!
        assertTrue(File(downloadedPath).isFile)

        coord.installDownloadedUpdate(app)
        assertEquals(0, gateway.installLaunchedCount)
        assertNull(coord.appUpdateState.value.downloadedApkPath)
        assertFalse(File(downloadedPath).exists())
        assertEquals(
            app.getString(R.string.updates_signature_mismatch_msg),
            coord.appUpdateState.value.errorMessage,
        )
    }

    @Test
    fun exportVaultBlockedWhenAnotherProfileHasBiometricLockPasswordsEnabled() = runTest {
        val dir = tempFolder.newFolder("upd-cross-profile-lock")
        var exportInvoked = false
        val gateway = object : UpdateBackupGateway by FakeGateway(dir) {
            override suspend fun exportBackup(
                treeUri: Uri,
                options: BackupOptions,
                passphrase: String,
                onProgress: (BackupProgress) -> Unit,
            ): BackupSummary {
                exportInvoked = true
                error("should not export")
            }
        }
        val lockedProfile = BrowserProfile(id = "locked-prof", name = "Locked", initials = "LK")
        val unlockedProfile = BrowserProfile(id = "unlocked-prof", name = "Unlocked", initials = "UL")
        val persistence = object : ProfilePersistencePort by FakePersistence() {
            override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState =
                if (profile.id == lockedProfile.id) {
                    PersistedProfileState(customization = app.mbrowser.data.CustomizationConfig(biometricLockPasswords = true))
                } else {
                    PersistedProfileState()
                }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coord = UpdateBackupCoordinator(
            state = UiStateHolder(
                MBrowserUiState(
                    profiles = listOf(unlockedProfile, lockedProfile),
                    activeProfileId = unlockedProfile.id,
                    customization = app.mbrowser.data.CustomizationConfig(biometricLockPasswords = false),
                ),
            ),
            persistence = persistence,
            logger = FakeLogger(),
            proxyPort = FakeProxyPort(),
            gateway = gateway,
            scope = this,
            onUpdateCustomization = {},
            onOpenUrlInBrowser = {},
            ioDispatcher = dispatcher,
            isPasswordsUnlocked = { true },
            isPasswordsSessionUnlocked = { false },
        )
        coord.exportBrowserData(Uri.parse("content://example/tree"), "StrongPassphrase1!")
        advanceUntilIdle()
        assertFalse(exportInvoked)
        assertTrue(coord.dataBackupState.value.errorMessage.orEmpty().isNotBlank())
    }
}
