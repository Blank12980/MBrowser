package app.mbrowser.engine

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.mbrowser.data.BundledPluginCatalogEntry
import app.mbrowser.data.DataMemoryReport
import app.mbrowser.data.StorageCategoryId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DataMemoryAndPluginRepoTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun dataMemoryMeterMeasuresCategoriesProfilesAndDeletesOnlyStaleTempFiles() {
        val filesDir = tmp.newFolder("files")
        val cacheDir = tmp.newFolder("cache")
        val noBackupDir = tmp.newFolder("nobackup")

        val profileDir = File(filesDir, "profiles/default").apply { mkdirs() }
        File(profileDir, "state.json").writeBytes(ByteArray(100))
        File(profileDir, "session_states").apply { mkdirs() }.let { File(it, "t1.bin").writeBytes(ByteArray(50)) }
        File(filesDir, "profiles_registry.json").writeBytes(ByteArray(20))
        File(filesDir, "downloads").apply { mkdirs() }.let { File(it, "f.bin").writeBytes(ByteArray(40)) }
        File(filesDir, "archives").apply { mkdirs() }.let { File(it, "a.zip").writeBytes(ByteArray(60)) }
        File(filesDir, "ocr_models").apply { mkdirs() }.let { File(it, "m.onnx").writeBytes(ByteArray(70)) }
        File(filesDir, "agent_attachments").apply { mkdirs() }.let { File(it, "x.png").writeBytes(ByteArray(30)) }
        File(noBackupDir, "com.google.mlkit.translate.models").apply { mkdirs() }.let { File(it, "ml.bin").writeBytes(ByteArray(80)) }
        File(cacheDir, "mbrowser_rust_cache/default").apply { mkdirs() }.let { File(it, "c.bin").writeBytes(ByteArray(90)) }

        val now = 10_000_000L
        val staleDir = File(cacheDir, "web_uploads/nested").apply { mkdirs() }
        val staleFile = File(staleDir, "old.tmp").apply { writeBytes(ByteArray(25)); setLastModified(now - DataMemoryMeter.TEMP_MIN_AGE_MS - 1_000L) }
        val freshFile = File(cacheDir, "shared/fresh.tmp").apply { parentFile?.mkdirs(); writeBytes(ByteArray(15)); setLastModified(now - 500L) }
        val updateDir = File(cacheDir, "app_updates").apply { mkdirs() }
        val updateFile = File(updateDir, "mbrowser.apk").apply { writeBytes(ByteArray(200)); setLastModified(0L) }

        val report = DataMemoryMeter.measureStorage(
            filesDir = filesDir,
            cacheDir = cacheDir,
            deviceTotalBytes = 100_000L,
            deviceFreeBytes = 40_000L,
            nowMs = now,
            previous = DataMemoryReport(),
            noBackupDir = noBackupDir,
        )
        assertTrue(report.storageMeasured)
        assertEquals(120L, report.bytesOf(StorageCategoryId.PROFILE_DATA))
        assertEquals(50L, report.bytesOf(StorageCategoryId.TAB_SESSIONS))
        assertEquals(90L, report.bytesOf(StorageCategoryId.SITE_CACHE))
        assertEquals(150L, report.bytesOf(StorageCategoryId.MODELS))
        assertEquals(240L, report.bytesOf(StorageCategoryId.TEMP_FILES))
        assertEquals(240L, report.profileBytes["default"])
        assertEquals(0L, DataMemoryMeter.directorySize(File(filesDir, "missing")))

        val freed = DataMemoryMeter.deleteStaleTemporaryFiles(cacheDir, nowMs = now)
        assertEquals(25L, freed)
        assertFalse(staleFile.exists())
        assertTrue(freshFile.exists())
        assertTrue(updateFile.exists())

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val mem = DataMemoryMeter.measureMemory(ctx)
        assertTrue(mem.javaMaxBytes > 0L)
    }

    @Test
    fun pluginPackageRepositoryValidatesPathsUrlsChecksumsAndDownloads() {
        assertTrue(PluginPackageRepository.validateProfileId("default"))
        assertTrue(PluginPackageRepository.validateProfileId("work_1.2"))
        assertFalse(PluginPackageRepository.validateProfileId(".."))
        assertFalse(PluginPackageRepository.validateProfileId("a..b"))
        assertFalse(PluginPackageRepository.validateProfileId("bad-"))
        assertFalse(PluginPackageRepository.validateProfileId("bad/id"))

        val filesDir = tmp.newFolder("plugin_files")
        val dir = PluginPackageRepository.resolvePluginsDirectory(filesDir, "default")
        assertTrue(dir.path.endsWith("profiles${File.separator}default${File.separator}plugins"))

        val uri = PluginPackageRepository.validateRemotePluginUrl("https://example.org/plugins/demo.mbplugin")
        assertEquals("example.org", uri.host)
        assertTrue(runCatching { PluginPackageRepository.validateRemotePluginUrl("http://example.org/a.mbplugin") }.isFailure)
        assertTrue(runCatching { PluginPackageRepository.validateRemotePluginUrl("https://u:p@example.org/a.mbplugin") }.isFailure)
        assertTrue(runCatching { PluginPackageRepository.validateRemotePluginUrl("https://127.0.0.1/a.mbplugin") }.isFailure)

        val payload = byteArrayOf(1, 2, 3, 4)
        val sha = PluginPackageRepository.sha256Hex(payload)
        PluginPackageRepository.verifyOptionalSha256(payload, null)
        PluginPackageRepository.verifyOptionalSha256(payload, "  ")
        PluginPackageRepository.verifyOptionalSha256(payload, sha.uppercase())
        assertTrue(runCatching { PluginPackageRepository.verifyRequiredSha256(payload, "bad") }.isFailure)
        assertTrue(runCatching { PluginPackageRepository.verifyRequiredSha256(payload, "0".repeat(64)) }.isFailure)

        val okDl = PluginPackageRepository.downloadPackageFromUrl("https://example.org/p.mbplugin", sha) {
            ProxyHttpResponse(statusCode = 200, headers = emptyMap(), bodyBytes = payload)
        }
        assertTrue(okDl.isSuccess)
        assertEquals(payload.toList(), okDl.getOrThrow().toList())

        assertTrue(
            PluginPackageRepository.downloadPackageFromUrl("https://example.org/p.mbplugin", null) {
                ProxyHttpResponse(statusCode = 404, headers = emptyMap(), bodyBytes = byteArrayOf())
            }.isFailure,
        )
        assertTrue(
            PluginPackageRepository.downloadPackageFromUrl("https://example.org/p.mbplugin", null) {
                ProxyHttpResponse(statusCode = 200, headers = emptyMap(), bodyBytes = byteArrayOf())
            }.isFailure,
        )

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(PluginPackageRepository.pluginsDirectoryPath(ctx, "prof1").contains("prof1"))
        val badEntry = BundledPluginCatalogEntry(
            id = "bad",
            name = "Bad",
            version = "1.0",
            assetFile = "../escape.mbplugin",
            packageSha256 = sha,
        )
        assertTrue(PluginPackageRepository.readBundledPackage(ctx, badEntry).isFailure)
        val missingShaEntry = badEntry.copy(assetFile = "plugins/demo.mbplugin", packageSha256 = "")
        assertTrue(PluginPackageRepository.readBundledPackage(ctx, missingShaEntry).isFailure)

        val localPkg = File(tmp.root, "sample.mbplugin").apply { writeBytes(payload) }
        val readOk = PluginPackageRepository.readPackageFromUri(ctx, Uri.fromFile(localPkg))
        assertTrue(readOk.isSuccess)
        assertTrue(PluginPackageRepository.readPackageFromUri(ctx, Uri.fromFile(localPkg), maxBytes = 2).isFailure)
    }
}
