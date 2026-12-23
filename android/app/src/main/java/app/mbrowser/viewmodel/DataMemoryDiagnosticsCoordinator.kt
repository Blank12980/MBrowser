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

class DataMemoryDiagnosticsCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val pageTranslationCache: PageTranslationCache,
    private val env: DiagnosticsEnvironmentPort,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val onCacheCleared: (String?) -> Unit = {},
) : AppEventLogger {
    private var dataMemoryJob: Job? = null
    private var stressJob: Job? = null
    private var appLogCounter = 0L

    fun refreshCacheStats() {
        scope.launch(ioDispatcher) {
            val stats = env.readCacheStats()
            state.update { it.copy(cacheTotalBytes = stats.totalBytes, siteStorageUsage = stats.sites) }
        }
        refreshDeviceStorageBreakdown()
    }

    fun refreshDeviceStorageBreakdown() {
        val profileId = state.value.activeProfileId
        scope.launch(ioDispatcher) {
            val breakdown = env.measureStorageBreakdown(profileId)
            state.update { it.copy(deviceStorageBreakdown = breakdown) }
        }
    }

    fun clearSiteCacheAndData(host: String, clearSiteData: Boolean, clearCache: Boolean = true) {
        scope.launch(ioDispatcher) {
            if (clearCache) {
                pageTranslationCache.clear(host) { env.clearSiteRustCache(host) }
                env.clearSiteGeckoCache(host)
                onCacheCleared(host)
            }
            if (clearSiteData && clearCache) {
                env.clearSiteGeckoStorage(host)
            } else if (clearSiteData) {
                env.clearSiteGeckoDataOnly(host)
            }
            val stats = env.readCacheStats()
            state.update {
                it.copy(
                    cacheTotalBytes = stats.totalBytes,
                    siteStorageUsage = stats.sites,
                    statusBanner = when {
                        clearSiteData && clearCache -> appStr(
                            R.string.mem_site_cache_and_data_cleared,
                            "Cache and site data cleared for %1\$s",
                            host,
                        )
                        clearSiteData -> appStr(
                            R.string.mem_site_data_cleared,
                            "Site data (cookies/storage) cleared for %1\$s",
                            host,
                        )
                        else -> appStr(R.string.mem_site_cache_cleared, "Cache cleared for %1\$s", host)
                    },
                )
            }
            refreshDeviceStorageBreakdown()
        }
    }

    fun clearAllCache() {
        scope.launch(ioDispatcher) {
            pageTranslationCache.clear { env.clearAllRustCache() }
            env.clearAllGeckoCaches()
            onCacheCleared(null)
            val stats = env.readCacheStats()
            state.update {
                it.copy(
                    cacheTotalBytes = stats.totalBytes,
                    siteStorageUsage = stats.sites,
                    statusBanner = appStr(R.string.mem_all_cache_cleared, "All cache cleared"),
                )
            }
            refreshDeviceStorageBreakdown()
            if (state.value.activeScreen == MBrowserScreen.DATA_MEMORY) refreshDataMemory()
        }
    }

    fun refreshDataMemory() {
        dataMemoryJob?.cancel()
        dataMemoryJob = scope.launch(ioDispatcher) {
            try {
                val storage = env.measureStorage(state.value.dataMemory)
                ensureActive()
                val memory = env.measureMemory()
                ensureActive()
                state.update {
                    it.copy(dataMemory = storage.copy(memory = memory, memoryMeasuredAtMs = System.currentTimeMillis()))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: SecurityException) {
                log(
                    appStr(R.string.common_memory, "Memory"),
                    "ERROR",
                    appStr(R.string.mem_measure_failed, "Failed to measure data and memory: %1\$s", e.javaClass.simpleName),
                )
            } catch (e: IllegalStateException) {
                log(
                    appStr(R.string.common_memory, "Memory"),
                    "ERROR",
                    appStr(R.string.mem_measure_failed, "Failed to measure data and memory: %1\$s", e.javaClass.simpleName),
                )
            }
        }
    }

    fun releaseBackgroundTabMemory() {
        val st = state.value
        val toSleep = tabsToSleep(st.tabs, st.activeTabId)
        if (toSleep.isEmpty()) {
            state.setStatus(appStr(R.string.mem_no_tabs_to_sleep, "No background tabs available to sleep"))
            return
        }
        toSleep.forEach { env.suspendGeckoTabSession(it.id) }
        val sleepIds = toSleep.map { it.id }.toSet()
        state.update { cur ->
            cur.copy(
                tabs = cur.tabs.map { if (it.id in sleepIds) it.copy(sleeping = true) else it },
                statusBanner = appStr(R.string.mem_tabs_slept_count, "Background tabs slept: %1\$d", sleepIds.size),
            )
        }
        log(
            appStr(R.string.common_memory, "Memory"),
            "INFO",
            appStr(R.string.mem_tabs_slept_on_demand, "On-demand background tab sleep: %1\$d", sleepIds.size),
        )
        persistence.persistActiveProfile()
        scope.launch {
            delay(MEMORY_RECHECK_DELAY_MS)
            refreshDataMemory()
        }
    }

    fun removeStaleTabSessionStates() {
        val st = state.value
        val profileId = st.activeProfileId
        val validIds = (st.tabs.map { it.id } + st.closedTabs.map { it.tab.id }).toSet()
        scope.launch(ioDispatcher) {
            val freed = env.pruneStaleSessionStates(profileId, validIds)
            state.setStatus(
                if (freed > 0L) {
                    appStr(R.string.mem_pruned_tab_states, "Removed stale tab states: %1\$s", formatFileSizeRu(freed))
                } else {
                    appStr(R.string.mem_no_stale_tab_states, "No stale tab states")
                },
            )
            refreshDataMemory()
        }
    }

    fun clearTemporaryFiles() {
        scope.launch(ioDispatcher) {
            val freed = env.clearTemporaryFiles(System.currentTimeMillis())
            state.setStatus(
                if (freed > 0L) {
                    appStr(R.string.mem_pruned_temp_files, "Removed temporary files: %1\$s", formatFileSizeRu(freed))
                } else {
                    appStr(R.string.mem_no_stale_temp_files, "No stale temporary files")
                },
            )
            refreshDataMemory()
        }
    }

    override fun log(category: String, level: String, message: String, metadata: Map<String, String>) {
        if (state.value.activeTab.incognito) return
        val safeDetails = metadata.filterKeys { k ->
            !SENSITIVE_LOG_KEY_REGEX.containsMatchIn(k)
        }.mapValues { (_, v) -> scrubLogText(v) }
        val entry = AppLogEntry(
            id = "ev-${++appLogCounter}",
            timestampMs = System.currentTimeMillis(),
            source = category,
            level = level,
            message = scrubLogText(message),
            details = safeDetails,
        )
        state.update { st -> st.copy(appLogs = (listOf(entry) + st.appLogs).take(MAX_APP_LOGS)) }
    }

    private fun scrubLogText(raw: String): String = raw
        .replace(URL_CREDENTIALS_REGEX, "://[REDACTED]@")
        .replace(BEARER_TOKEN_REGEX, "Bearer [REDACTED]")

    override fun notifyStatus(message: String) {
        state.setStatus(message)
    }

    fun dismissBanner() {
        state.setStatus(null)
    }

    fun clearAppLogs() {
        state.update {
            it.copy(appLogs = emptyList(), statusBanner = appStr(R.string.diag_log_cleared, "Application log cleared"))
        }
    }

    fun exportAppLogsTxt(events: List<AppLogEntry>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val header = listOf(
            appStr(R.string.diag_log_export_header, "MBrowser · Application log · %1\$s", fmt.format(Date())),
            appStr(R.string.diag_log_entries_count, "Entries: %1\$d", events.size),
        )
        val sep = '\t'
        val lines = events.map { ev ->
            "${fmt.format(Date(ev.timestampMs))}$sep${ev.level}$sep${ev.source}$sep${ev.id}$sep${ev.message}$sep${ev.details}"
        }
        return (header + lines).joinToString(separator = "\n") + '\n'
    }

    fun exportAppLogsJson(events: List<AppLogEntry>): String {
        val rows = events.joinToString(",\n    ") { ev ->
            val detailsJson = ev.details.entries.joinToString(", ") { (k, v) ->
                "${RustBridge.json.encodeToString(k)}: ${RustBridge.json.encodeToString(v)}"
            }
            val q = '"'
            "{${q}id${q}: ${RustBridge.json.encodeToString(ev.id)}, " +
                "${q}timestampMs${q}: ${ev.timestampMs}, " +
                "${q}level${q}: ${RustBridge.json.encodeToString(ev.level)}, " +
                "${q}source${q}: ${RustBridge.json.encodeToString(ev.source)}, " +
                "${q}message${q}: ${RustBridge.json.encodeToString(ev.message)}, " +
                "${q}details${q}: {$detailsJson}}"
        }
        return """
            {
              "application": "MBrowser",
              "version": "${env.appVersionName}",
              "generatedAtMs": ${System.currentTimeMillis()},
              "count": ${events.size},
              "events": [
                $rows
              ]
            }
        """.trimIndent()
    }

    fun startStressTest(scenario: String, load: String, rounds: Int) {
        if (state.value.stressRunning) return
        val safeRounds = rounds.coerceIn(1, MAX_STRESS_ROUNDS)
        val loadLevel = StressLoadLevel.fromWireOrLegacy(load)
        val scenarioKind = StressScenario.fromWireOrLegacy(scenario)
        val opsPerRound = if (loadLevel == StressLoadLevel.HIGH) HIGH_LOAD_OPS else NORMAL_LOAD_OPS
        state.update { it.copy(stressRunning = true, stressProgress = 0f, stressResult = null) }
        val catStress = appStr(R.string.diag_stress_test, "Stress test")
        log(
            catStress,
            "INFO",
            appStr(R.string.diag_stress_started, "Local load test started"),
            mapOf("scenario" to scenario, "load" to load, "rounds" to "$safeRounds"),
        )
        val run = StressSamples(safeRounds)
        val job = scope.launch(computeDispatcher) {
            run.startedAt = System.nanoTime()
            for (i in 0 until safeRounds) {
                ensureActive()
                val t0 = System.nanoTime()
                val mode = if (scenarioKind == StressScenario.MIXED) {
                    MIXED_STRESS_MODES[i % MIXED_STRESS_MODES.size]
                } else {
                    scenarioKind
                }
                repeat(opsPerRound) { j ->
                    ensureActive()
                    runCatching { env.runStressOp(mode, j) }.onFailure { failure ->
                        if (failure !is Exception || failure is CancellationException) throw failure
                        run.errors++
                    }
                    run.attempted++
                }
                run.samples.add((System.nanoTime() - t0) / NANOS_PER_MS)
                if ((i + 1) % STRESS_PROGRESS_STEP == 0 || i + 1 == safeRounds) {
                    state.update { it.copy(stressProgress = (i + 1).toFloat() / safeRounds.toFloat()) }
                }
            }
        }
        stressJob = job
        // Cancellation can precede the first dispatch, when a finally inside launch would never run.
        job.invokeOnCompletion { cause ->
            val stopped = cause != null
            val result = buildStressResult(scenario, load, run, stopped)
            val statusMsg = if (stopped) appStr(R.string.diag_stress_stopped, "Stress test stopped")
            else appStr(R.string.diag_stress_finished, "Stress test finished")
            val logMsg = if (stopped) appStr(R.string.diag_test_stopped, "Test stopped")
            else appStr(R.string.diag_test_finished, "Test finished")
            state.update { it.copy(stressRunning = false, stressResult = result, statusBanner = statusMsg) }
            log(
                catStress,
                if (result.errors > 0) "WARN" else "INFO",
                logMsg,
                mapOf("ops" to result.completedOps.toString(), "errors" to result.errors.toString()),
            )
        }
    }

    private class StressSamples(val rounds: Int) {
        val samples = ArrayList<Double>(rounds)
        var attempted = 0
        var errors = 0
        var startedAt = System.nanoTime()
    }

    private fun buildStressResult(
        scenario: String,
        load: String,
        run: StressSamples,
        stopped: Boolean,
    ): StressRunResult {
        val totalElapsedMs = (System.nanoTime() - run.startedAt) / NANOS_PER_MS_LONG
        val sorted = run.samples.sorted()
        val avg = if (sorted.isEmpty()) 0.0 else sorted.average()
        val p95Idx = if (sorted.isEmpty()) 0 else (ceil(sorted.size * P95_QUANTILE).toInt() - 1).coerceIn(0, sorted.lastIndex)
        val p95 = sorted.getOrNull(p95Idx) ?: 0.0
        val max = sorted.lastOrNull() ?: 0.0
        return StressRunResult(
            scenario = scenario,
            load = load,
            rounds = run.rounds,
            completedOps = run.attempted - run.errors,
            avgMs = avg,
            p95Ms = p95,
            maxMs = max,
            elapsedMs = totalElapsedMs,
            errors = run.errors,
            stoppedEarly = stopped,
            finishedAtMs = System.currentTimeMillis(),
        )
    }

    fun stopStressTest() {
        stressJob?.cancel()
        stressJob = null
    }

    fun buildStressReportJson(): String? {
        val r = state.value.stressResult ?: return null
        return """
            {
              "scenario": ${RustBridge.json.encodeToString(r.scenario)},
              "load": ${RustBridge.json.encodeToString(r.load)},
              "rounds": ${r.rounds},
              "completedOps": ${r.completedOps},
              "avgMs": ${String.format(Locale.US, "%.2f", r.avgMs)},
              "p95Ms": ${String.format(Locale.US, "%.2f", r.p95Ms)},
              "maxMs": ${String.format(Locale.US, "%.2f", r.maxMs)},
              "elapsedMs": ${r.elapsedMs},
              "errors": ${r.errors},
              "stoppedEarly": ${r.stoppedEarly},
              "finishedAtMs": ${r.finishedAtMs}
            }
        """.trimIndent()
    }

    fun runDiagnosticsChecks() {
        scope.launch(computeDispatcher) {
            val cacheDir = File(env.cacheDirectoryPath(state.value.activeProfileId))
            val checks = buildDiagnosticCheckItems(cacheDir)
            val passedCount = checks.count { c -> c.passed }
            state.update {
                it.copy(
                    diagnosticChecks = checks,
                    statusBanner = appStr(R.string.diag_checks_passed, "Checks passed: %1\$d of %2\$d", passedCount, checks.size),
                )
            }
            log(
                appStr(R.string.diag_category, "Diagnostics"),
                "INFO",
                appStr(R.string.diag_self_check_done, "Self-check complete"),
                mapOf("passed" to "$passedCount/${checks.size}"),
            )
        }
    }

    private fun buildDiagnosticCheckItems(cacheDir: File): List<DiagnosticCheckItem> {
        val rustOk = env.isRustNativeLoaded && env.cleanUrlCheck("https://a.example/?utm_source=x") == "https://a.example/"
        val cacheOk = cacheDir.exists() && cacheDir.canWrite()
        val geckoOk = env.isGeckoRuntimeInitialized()
        val utf8Sample = appStr(R.string.diag_utf8_check_sample, "UTF-8 Check · MBrowser")
        val utf8Ok = utf8Sample.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == utf8Sample
        val (lanOk, lanDetail) = env.localNetworkAccessStatus()
        return listOf(
            DiagnosticCheckItem(
                "rust",
                appStr(R.string.diag_check_rust_jni, "Rust JNI core & URL sanitization"),
                rustOk,
                if (rustOk) appStr(R.string.diag_rust_loaded, "libmbrowser_core loaded")
                else appStr(R.string.diag_kotlin_fallback, "Using Kotlin fallback"),
            ),
            DiagnosticCheckItem("cache", appStr(R.string.diag_check_cache_dir, "Cache directory access"), cacheOk, cacheDir.absolutePath),
            DiagnosticCheckItem(
                "gecko",
                appStr(R.string.diag_check_geckoview, "Mozilla GeckoView 162 engine"),
                geckoOk,
                if (geckoOk) appStr(R.string.diag_runtime_initialized, "Runtime initialized")
                else appStr(R.string.diag_runtime_not_initialized, "Not initialized"),
            ),
            DiagnosticCheckItem(
                "utf8",
                appStr(R.string.diag_check_utf8_json, "UTF-8 encoding & JSON snapshots"),
                utf8Ok,
                appStr(R.string.diag_serialization_check, "Serialization check"),
            ),
            DiagnosticCheckItem(
                "local_network",
                appStr(R.string.diag_check_local_network, "Local network access (Android 17)"),
                lanOk,
                lanDetail,
            ),
        )
    }

    fun buildDiagnosticsSnapshotJson(): String {
        val st = state.value
        val q = '"'
        val checksJson = st.diagnosticChecks.joinToString(",\n    ") { c ->
            "{${q}id${q}: ${RustBridge.json.encodeToString(c.id)}, " +
                "${q}title${q}: ${RustBridge.json.encodeToString(c.title)}, " +
                "${q}passed${q}: ${c.passed}}"
        }
        return """
            {
              "application": "MBrowser",
              "version": "${env.appVersionName}",
              "generatedAtMs": ${System.currentTimeMillis()},
              "android": {
                "sdkInt": ${env.sdkInt},
                "model": ${RustBridge.json.encodeToString(env.deviceModel)},
                "abis": ${RustBridge.json.encodeToString(env.supportedAbis)}
              },
              "engines": {
                "geckoView": "162.0.20261214154921",
                "rustNativeLoaded": ${env.isRustNativeLoaded}
              },
              "session": {
                "tabs": ${st.tabs.size},
                "aiModels": ${st.aiModels.size},
                "ttsVoices": ${st.ttsVoices.size},
                "aiLogs": ${st.aiLogs.size},
                "appEvents": ${st.appLogs.size}
              },
              "checks": [
                $checksJson
              ]
            }
        """.trimIndent()
    }

    private companion object {
        const val MEMORY_RECHECK_DELAY_MS = 1_500L
        const val MAX_APP_LOGS = 500
        const val MAX_STRESS_ROUNDS = 240
        const val HIGH_LOAD_OPS = 200
        const val NORMAL_LOAD_OPS = 50
        const val STRESS_PROGRESS_STEP = 4
        const val NANOS_PER_MS = 1_000_000.0
        const val NANOS_PER_MS_LONG = 1_000_000L
        const val P95_QUANTILE = 0.95
        val MIXED_STRESS_MODES = listOf(
            StressScenario.ADBLOCK,
            StressScenario.CLEAN_URL,
            StressScenario.BENCHMARK,
            StressScenario.CACHE_INDEX,
        )
        val SENSITIVE_LOG_KEY_REGEX = Regex(
            "(?i)(key|password|token|secret|auth|cookie|passphrase|bearer|credential)",
        )
        val URL_CREDENTIALS_REGEX = Regex("://[^/@\\s]+@")
        val BEARER_TOKEN_REGEX = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+")
    }
}
