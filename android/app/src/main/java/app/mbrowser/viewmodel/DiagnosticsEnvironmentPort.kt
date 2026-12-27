package app.mbrowser.viewmodel

import android.content.Context
import android.os.Build
import android.os.StatFs
import app.mbrowser.BuildConfig
import app.mbrowser.R
import app.mbrowser.data.AppLogEntry
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DataMemoryReport
import app.mbrowser.data.DeviceStorageBreakdown
import app.mbrowser.data.DiagnosticCheckItem
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.data.StressLoadLevel
import app.mbrowser.data.StressRunResult
import app.mbrowser.data.StressScenario
import app.mbrowser.data.tabsToSleep
import app.mbrowser.engine.DataMemoryMeter
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.rust.CacheStatsDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.lookupBenchmarks
import app.mbrowser.ui.screens.formatFileSizeRu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil


internal interface DiagnosticsEnvironmentPort {
    val appVersionName: String
    val sdkInt: Int
    val deviceModel: String
    val supportedAbis: String
    val isRustNativeLoaded: Boolean

    fun cacheDirectoryPath(profileId: String): String
    fun readCacheStats(): CacheStatsDto
    fun clearSiteRustCache(host: String)
    fun clearAllRustCache()
    fun clearSiteGeckoCache(host: String)
    fun clearSiteGeckoStorage(host: String)
    fun clearSiteGeckoDataOnly(host: String)
    fun clearAllGeckoCaches()
    fun suspendGeckoTabSession(tabId: String)
    fun measureStorageBreakdown(profileId: String): DeviceStorageBreakdown
    fun measureStorage(previous: DataMemoryReport): DataMemoryReport
    fun measureMemory(): app.mbrowser.data.MemorySnapshot
    fun pruneStaleSessionStates(profileId: String, validIds: Set<String>): Long
    fun clearTemporaryFiles(nowMs: Long): Long
    fun isGeckoRuntimeInitialized(): Boolean
    fun runStressOp(mode: StressScenario, iteration: Int)
    fun cleanUrlCheck(url: String): String
    fun localNetworkAccessStatus(): Pair<Boolean, String> =
        true to appStr(R.string.mem_android17_not_required, "Not required (Android < 17)")
}

internal class AndroidDiagnosticsEnvironment(
    private val appContext: Context,
    private val repo: MBrowserRepository,
    private val geckoEngine: MBrowserGeckoEngine,
) : DiagnosticsEnvironmentPort {
    override val appVersionName: String get() = BuildConfig.VERSION_NAME
    override val sdkInt: Int get() = Build.VERSION.SDK_INT
    override val deviceModel: String get() = Build.MODEL
    override val supportedAbis: String get() = Build.SUPPORTED_ABIS.joinToString(", ")
    override val isRustNativeLoaded: Boolean get() = RustBridge.isNativeLoaded

    override fun cacheDirectoryPath(profileId: String): String = repo.cacheDirectoryPath(profileId)
    override fun readCacheStats(): CacheStatsDto = RustBridge.cacheStats()
    override fun clearSiteRustCache(host: String) = RustBridge.cacheClearSite(host)
    override fun clearAllRustCache() = RustBridge.cacheClearAll()
    override fun clearSiteGeckoCache(host: String) = geckoEngine.storage.clearSiteCacheOnly(host)
    override fun clearSiteGeckoStorage(host: String) = geckoEngine.storage.clearSiteStorage(host)
    override fun clearSiteGeckoDataOnly(host: String) = geckoEngine.storage.clearSiteDataOnly(host)
    override fun clearAllGeckoCaches() = geckoEngine.storage.clearAllGeckoCaches()
    override fun suspendGeckoTabSession(tabId: String) = geckoEngine.suspendAndDiscardSession(tabId)

    override fun measureStorageBreakdown(profileId: String): DeviceStorageBreakdown {
        val stat = runCatching { StatFs(appContext.filesDir.absolutePath) }.getOrNull()
        return DeviceStorageBreakdown(
            deviceTotalBytes = stat?.totalBytes ?: 0L,
            deviceFreeBytes = stat?.availableBytes ?: 0L,
            rustCacheBytes = dirSize(File(repo.cacheDirectoryPath(profileId))),
            geckoBytes = dirSize(File(appContext.filesDir, "mozilla")) + dirSize(File(appContext.cacheDir, "mozilla")),
            archivesBytes = dirSize(repo.archivesDirectory()),
            downloadsBytes = dirSize(repo.downloadsDirectory()),
            ocrModelsBytes = dirSize(File(appContext.filesDir, "ocr_models")) +
                dirSize(File(appContext.filesDir, "translation-models")),
        )
    }

    override fun measureStorage(previous: DataMemoryReport): DataMemoryReport {
        val stat = runCatching { StatFs(appContext.filesDir.absolutePath) }.getOrNull()
        return DataMemoryMeter.measureStorage(
            filesDir = appContext.filesDir,
            cacheDir = appContext.cacheDir,
            deviceTotalBytes = stat?.totalBytes ?: 0L,
            deviceFreeBytes = stat?.availableBytes ?: 0L,
            previous = previous,
            noBackupDir = appContext.noBackupFilesDir,
        )
    }

    override fun measureMemory(): app.mbrowser.data.MemorySnapshot = DataMemoryMeter.measureMemory(appContext)

    override fun pruneStaleSessionStates(profileId: String, validIds: Set<String>): Long {
        val dir = File(appContext.filesDir, "profiles/$profileId/session_states")
        val before = DataMemoryMeter.directorySize(dir)
        repo.pruneTabSessionStates(profileId, validIds)
        return (before - DataMemoryMeter.directorySize(dir)).coerceAtLeast(0L)
    }

    override fun clearTemporaryFiles(nowMs: Long): Long =
        DataMemoryMeter.deleteStaleTemporaryFiles(appContext.cacheDir, nowMs = nowMs)

    override fun isGeckoRuntimeInitialized(): Boolean = runCatching { geckoEngine.runtime; true }.getOrDefault(false)

    override fun runStressOp(mode: StressScenario, iteration: Int) {
        when (mode) {
            StressScenario.ADBLOCK ->
                RustBridge.checkAdblock("https://metrics.example.com/pixel?i=$iteration", "https://atlas.example/", "script")
            StressScenario.CLEAN_URL ->
                RustBridge.cleanUrl("https://atlas.example/article?utm_source=test&fbclid=$iteration&page=1")
            StressScenario.BENCHMARK -> RustBridge.lookupBenchmarks("gemini-2.5-flash", "llm")
            StressScenario.CACHE_INDEX -> RustBridge.cacheStats()
            StressScenario.MIXED -> error("Mixed mode must be resolved before dispatch")
        }
    }

    override fun cleanUrlCheck(url: String): String = RustBridge.cleanUrl(url).cleanUrl

    override fun localNetworkAccessStatus(): Pair<Boolean, String> =
        app.mbrowser.engine.LocalNetworkAccessHelper.isGranted(appContext) to
            app.mbrowser.engine.LocalNetworkAccessHelper.statusSummary(appContext)

    private fun dirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}

