package app.mbrowser.data

import app.mbrowser.rust.AiRequestTelemetryDto
import app.mbrowser.rust.PromptImageRefDto
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataMemoryModelsTest {
    @Test
    fun storageCategoriesMemorySnapshotAndReportCalculateExactShares() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            assertTrue(StorageCategoryId.entries.all { it.label.isNotBlank() && it.detail.isNotBlank() })
            Locale.setDefault(Locale.forLanguageTag("ru-RU"))
            assertTrue(StorageCategoryId.entries.all { it.label.isNotBlank() && it.detail.isNotBlank() })
        } finally {
            Locale.setDefault(prevLocale)
        }

        val snapEmpty = MemorySnapshot()
        assertEquals(0f, snapEmpty.javaHeapFraction, 0.001f)
        assertFalse(snapEmpty.javaHeapNearLimit)

        val snapFull = MemorySnapshot(javaUsedBytes = 90L, javaMaxBytes = 100L)
        assertEquals(0.9f, snapFull.javaHeapFraction, 0.001f)
        assertTrue(snapFull.javaHeapNearLimit)

        val categories = buildStorageCategories(
            appBytes = 1000L,
            measured = mapOf(
                StorageCategoryId.SITE_CACHE to 300L,
                StorageCategoryId.TEMP_FILES to 150L,
                StorageCategoryId.DOWNLOADS to -5L,
                StorageCategoryId.OTHER to 999L,
            ),
        )
        assertEquals(StorageCategoryId.SITE_CACHE, categories.first().id)
        assertEquals(StorageCategoryId.OTHER, categories.last().id)
        assertEquals(550L, categories.last().bytes)

        val report = DataMemoryReport(
            storageMeasuredAtMs = 10L,
            deviceTotalBytes = 1000L,
            deviceFreeBytes = 400L,
            appBytes = 1000L,
            categories = categories,
            memoryMeasuredAtMs = 20L,
            memory = snapFull,
        )
        assertTrue(report.storageMeasured)
        assertTrue(report.memoryMeasured)
        assertEquals(450L, reclaimableStorageBytes(report))
        assertEquals(600L, deviceUsedBytes(report))
        assertEquals(0f, memoryShare(10L, 0L), 0.001f)
        assertEquals(0.5f, memoryShare(50L, 100L), 0.001f)
        assertEquals(0f, storageShare(10L, 0L), 0.001f)
        assertEquals(0.3f, storageShare(300L, 1000L), 0.001f)
        assertEquals(0L, DataMemoryReport().bytesOf(StorageCategoryId.MODELS))
        assertFalse(DataMemoryReport().storageMeasured)
        assertFalse(DataMemoryReport().memoryMeasured)
    }

    @Test
    fun tabSleepFilteringSummarizationAiLogBytesAndStaleCheckWork() {
        val tabs = listOf(
            BrowserTabState(id = "active", profileId = "default", title = "A", url = "https://a.test", lastActiveAtMs = 10L),
            BrowserTabState(id = "sleepable", profileId = "default", title = "B", url = "https://b.test", lastActiveAtMs = 10L),
            BrowserTabState(id = "recent", profileId = "default", title = "C", url = "https://c.test", lastActiveAtMs = 999L),
            BrowserTabState(id = "pinned", profileId = "default", title = "D", url = "https://d.test", pinned = true, lastActiveAtMs = 10L),
            BrowserTabState(id = "frozen", profileId = "default", title = "E", url = "https://e.test", frozen = true, lastActiveAtMs = 10L),
            BrowserTabState(id = "sleeping", profileId = "default", title = "F", url = "https://f.test", sleeping = true, lastActiveAtMs = 10L),
            BrowserTabState(id = "incog", profileId = "default", title = "G", url = "https://g.test", incognito = true, lastActiveAtMs = 10L),
            BrowserTabState(id = "local", profileId = "default", title = "H", url = "about:blank", lastActiveAtMs = 10L),
        )
        assertEquals(listOf("sleepable", "recent"), tabsToSleep(tabs, "active").map { it.id })
        assertEquals(listOf("sleepable"), tabsToSleep(tabs, "active", idleBeforeMs = 100L).map { it.id })

        val summary = summarizeTabs(tabs, "active")
        assertEquals(8, summary.total)
        assertEquals(7, summary.live)
        assertEquals(1, summary.sleeping)
        assertEquals(1, summary.frozen)
        assertEquals(1, summary.pinned)
        assertEquals(1, summary.incognito)
        assertEquals(2, summary.releasable)

        val logs = listOf(
            AiRequestTelemetryDto(
                id = "1",
                timestampMs = 1L,
                feature = "f",
                provider = "p",
                modelName = "m",
                role = "r",
                status = "ok",
                proxyUsed = "direct",
                promptImages = listOf(PromptImageRefDto("a", "12345")),
                responseImages = listOf(PromptImageRefDto("b", "6789")),
            ),
        )
        assertEquals(9L, aiLogImageBytes(logs))
        assertTrue(isStaleTemporaryFile(lastModifiedMs = 100L, nowMs = 500L, minAgeMs = 400L))
        assertFalse(isStaleTemporaryFile(lastModifiedMs = 200L, nowMs = 500L, minAgeMs = 400L))
    }
}
