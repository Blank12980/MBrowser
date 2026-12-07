package app.mbrowser.data

import app.mbrowser.engine.DataMemoryMeter
import app.mbrowser.engine.translation.ModelTransferPhase
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DataMemoryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun tab(
        id: String,
        url: String = "https://example.org/$id",
        pinned: Boolean = false,
        sleeping: Boolean = false,
        frozen: Boolean = false,
        incognito: Boolean = false,
        lastActiveAtMs: Long = 0L,
    ) = BrowserTabState(
        id = id,
        profileId = "profile-personal",
        url = url,
        pinned = pinned,
        sleeping = sleeping,
        frozen = frozen,
        incognito = incognito,
        lastActiveAtMs = lastActiveAtMs,
    )

    @Test
    fun otherIsTheRemainderAndCategoriesAreSortedLargestFirst() {
        val categories = buildStorageCategories(
            appBytes = 1_000L,
            measured = mapOf(
                StorageCategoryId.DOWNLOADS to 100L,
                StorageCategoryId.SITE_CACHE to 600L,
                StorageCategoryId.MODELS to 50L,
            ),
        )
        assertEquals(
            listOf(StorageCategoryId.SITE_CACHE, StorageCategoryId.DOWNLOADS, StorageCategoryId.MODELS, StorageCategoryId.OTHER),
            categories.map { it.id },
        )
        assertEquals(250L, categories.last().bytes)
        assertEquals(1_000L, categories.sumOf { it.bytes })
    }

    @Test
    fun otherNeverGoesNegativeWhenDirectoriesGrowBetweenMeasurements() {
        val categories = buildStorageCategories(
            appBytes = 100L,
            measured = mapOf(StorageCategoryId.DOWNLOADS to 400L, StorageCategoryId.PROFILE_DATA to -5L),
        )
        assertEquals(0L, categories.first { it.id == StorageCategoryId.OTHER }.bytes)
        assertEquals(0L, categories.first { it.id == StorageCategoryId.PROFILE_DATA }.bytes)
    }

    @Test
    fun storageShareIsClampedAndSafeForEmptyTotals() {
        assertEquals(0f, storageShare(10L, 0L), 0f)
        assertEquals(0.25f, storageShare(25L, 100L), 0.0001f)
        assertEquals(1f, storageShare(500L, 100L), 0f)
    }

    @Test
    fun tabsToSleepKeepsActivePinnedFrozenPrivateSleepingAndOfflineSchemes() {
        val tabs = listOf(
            tab("active"),
            tab("pinned", pinned = true),
            tab("frozen", frozen = true),
            tab("private", incognito = true),
            tab("asleep", sleeping = true),
            tab("about", url = "about:blank"),
            tab("candidate-a"),
            tab("candidate-b", url = "HTTPS://Example.org/b"),
        )
        assertEquals(listOf("candidate-a", "candidate-b"), tabsToSleep(tabs, activeTabId = "active").map { it.id })
    }

    @Test
    fun idleCutoffOnlyTakesTabsNotUsedSinceThen() {
        val tabs = listOf(
            tab("old", lastActiveAtMs = 1_000L),
            tab("fresh", lastActiveAtMs = 9_000L),
            tab("active", lastActiveAtMs = 0L),
        )
        assertEquals(listOf("old"), tabsToSleep(tabs, activeTabId = "active", idleBeforeMs = 5_000L).map { it.id })
        assertEquals(listOf("old", "fresh"), tabsToSleep(tabs, activeTabId = "active").map { it.id })
    }

    @Test
    fun tabSummaryCountsLiveSleepingAndReleasableTabs() {
        val tabs = listOf(
            tab("a"),
            tab("b", sleeping = true),
            tab("c", pinned = true),
            tab("d", incognito = true),
            tab("e", frozen = true),
            tab("f"),
        )
        val summary = summarizeTabs(tabs, activeTabId = "a")
        assertEquals(6, summary.total)
        assertEquals(5, summary.live)
        assertEquals(1, summary.sleeping)
        assertEquals(1, summary.pinned)
        assertEquals(1, summary.incognito)
        assertEquals(1, summary.frozen)
        assertEquals(1, summary.releasable)
    }

    @Test
    fun heapWarningStartsAtEightyFivePercent() {
        assertFalse(MemorySnapshot(javaUsedBytes = 84, javaMaxBytes = 100).javaHeapNearLimit)
        assertTrue(MemorySnapshot(javaUsedBytes = 85, javaMaxBytes = 100).javaHeapNearLimit)
        assertFalse(MemorySnapshot(javaUsedBytes = 10, javaMaxBytes = 0).javaHeapNearLimit)
    }

    @Test
    fun aiLogImageBytesCountsPromptAndResponseImages() {
        fun log(prompt: Int, response: Int) = AiRequestTelemetryDto(
            id = "x", timestampMs = 0, feature = "f", provider = "p", modelName = "m", role = "r", status = "ok", proxyUsed = "none",
            promptImages = listOf(PromptImageRefDto("a", "x".repeat(prompt))),
            responseImages = listOf(PromptImageRefDto("b", "y".repeat(response))),
        )
        assertEquals(60L, aiLogImageBytes(listOf(log(10, 20), log(10, 20))))
        assertEquals(0L, aiLogImageBytes(emptyList()))
    }

    @Test
    fun temporaryFileIsStaleOnlyAfterTheMinimumAge() {
        assertFalse(isStaleTemporaryFile(lastModifiedMs = 1_000L, nowMs = 1_999L, minAgeMs = 1_000L))
        assertTrue(isStaleTemporaryFile(lastModifiedMs = 1_000L, nowMs = 2_000L, minAgeMs = 1_000L))
    }

    @Test
    fun storageMeasurementSplitsDirectoriesIntoCategories() {
        val files = temp.newFolder("files")
        val cache = temp.newFolder("cache")
        fun write(dir: File, path: String, size: Int) {
            File(dir, path).apply { parentFile.mkdirs() }.writeBytes(ByteArray(size))
        }
        write(files, "profiles/personal/state.json", 100)
        write(files, "profiles/personal/session_states/tab-1.state", 30)
        write(files, "profiles/work/session_states/tab-2.state", 20)
        write(files, "profiles_registry.json", 5)
        write(files, "downloads/file.zip", 400)
        write(files, "archives/page.zip", 70)
        write(files, "ocr_models/det.onnx", 1_000)
        write(files, "translation-models/ru-en/model.bin", 2_000)
        write(files, "agent_attachments/a.png", 9)
        write(files, "mozilla/profile/cookies.sqlite", 600)
        write(files, "unrelated.bin", 11)
        write(cache, "mbrowser_rust_cache/personal/x.bin", 250)
        write(cache, "mozilla/cache2/entry", 40)
        write(cache, "web_uploads/old.tmp", 7)
        write(cache, "camera_captures/shot.jpg", 3)

        val report = DataMemoryMeter.measureStorage(files, cache, deviceTotalBytes = 10_000, deviceFreeBytes = 4_000, nowMs = 42L)

        assertEquals(42L, report.storageMeasuredAtMs)
        assertEquals(10_000L, report.deviceTotalBytes)
        assertEquals(4_000L, report.deviceFreeBytes)
        assertEquals(105L, report.bytesOf(StorageCategoryId.PROFILE_DATA))
        assertEquals(50L, report.bytesOf(StorageCategoryId.TAB_SESSIONS))
        assertEquals(250L, report.bytesOf(StorageCategoryId.SITE_CACHE))
        assertEquals(640L, report.bytesOf(StorageCategoryId.ENGINE_DATA))
        assertEquals(70L, report.bytesOf(StorageCategoryId.OFFLINE_PAGES))
        assertEquals(400L, report.bytesOf(StorageCategoryId.DOWNLOADS))
        assertEquals(3_000L, report.bytesOf(StorageCategoryId.MODELS))
        assertEquals(9L, report.bytesOf(StorageCategoryId.ASSISTANT_FILES))
        assertEquals(10L, report.bytesOf(StorageCategoryId.TEMP_FILES))
        assertEquals(11L, report.bytesOf(StorageCategoryId.OTHER))
        assertEquals(report.appBytes, report.categories.sumOf { it.bytes })
        assertEquals(380L, report.profileBytes["personal"])
        assertEquals(20L, report.profileBytes["work"])
        assertEquals(260L, reclaimableStorageBytes(report))
        assertEquals(6_000L, deviceUsedBytes(report))
        assertEquals(0.25f, memoryShare(25L, 100L), 0.0001f)
        assertEquals(0f, memoryShare(25L, 0L), 0f)
    }

    @Test
    fun modelTransferProgressComputesDeterminateAndIndeterminatePercent() {
        val half = ModelTransferProgress(
            packageId = "m1",
            label = "Model",
            phase = ModelTransferPhase.DOWNLOADING,
            downloadedBytes = 500L,
            totalBytes = 1_000L,
        )
        assertEquals(0.5f, half.fraction ?: -1f, 0.0001f)
        assertEquals(50, half.percent)

        val over = half.copy(downloadedBytes = 1_500L)
        assertEquals(1f, over.fraction ?: -1f, 0.0001f)
        assertEquals(100, over.percent)

        val unknown = half.copy(indeterminate = true)
        assertEquals(null, unknown.fraction)
        assertEquals(null, unknown.percent)
    }

    @Test
    fun staleTemporaryFilesAreDeletedAndRecentOnesStay() {
        val cache = temp.newFolder("cache")
        val now = 10_000_000L
        val stale = File(cache, "web_uploads/old.tmp").apply { parentFile.mkdirs(); writeBytes(ByteArray(8)); setLastModified(now - 7_200_000L) }
        val fresh = File(cache, "web_uploads/new.tmp").apply { writeBytes(ByteArray(4)); setLastModified(now - 60_000L) }
        val nested = File(cache, "shared/deep/old.pdf").apply { parentFile.mkdirs(); writeBytes(ByteArray(16)); setLastModified(now - 7_200_000L) }
        val untouched = File(cache, "mbrowser_rust_cache/p/keep.bin").apply { parentFile.mkdirs(); writeBytes(ByteArray(32)); setLastModified(0L) }

        val freed = DataMemoryMeter.deleteStaleTemporaryFiles(cache, nowMs = now)

        assertEquals(24L, freed)
        assertFalse(stale.exists())
        assertFalse(nested.exists())
        assertFalse("пустой вложенный каталог должен исчезнуть", nested.parentFile.exists())
        assertTrue(fresh.exists())
        assertTrue("кэш сайтов не относится к временным файлам", untouched.exists())
        assertTrue("корневой каталог разовых операций остаётся", File(cache, "shared").exists())
    }
}
