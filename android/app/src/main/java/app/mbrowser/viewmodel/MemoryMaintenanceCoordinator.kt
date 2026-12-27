package app.mbrowser.viewmodel

import android.content.Context
import android.os.SystemClock
import app.mbrowser.R
import app.mbrowser.data.MemorySnapshot
import app.mbrowser.data.tabsToSleep
import app.mbrowser.engine.DataMemoryMeter
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.engine.shouldBumpEpochOnForegroundResume
import app.mbrowser.engine.shouldReloadOnForegroundResume
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal interface MaintenanceSessionStorage {
    fun saveTabSessionState(profileId: String, tabId: String, serialized: String)
}

/**
 * Manages app foreground/background lifecycle, background tab sleeping,
 * idle ML runtime eviction, session state persistence debouncing, and memory pressure trims.
 */
class MemoryMaintenanceCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val logger: AppEventLogger,
    private val geckoEngine: MBrowserGeckoEngine,
    private val ocrManager: OcrEngineManager,
    private val sessionStorage: MaintenanceSessionStorage,
    private val pageLoadTracker: PageLoadTracker,
    private val clearDiscoveryCache: () -> Unit,
    private val isReady: () -> Boolean,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtimeMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val sessionStateSaveJobs = ConcurrentHashMap<String, Job>()
    private val latestSessionStatePayloads = ConcurrentHashMap<String, Pair<String, String>>()
    private val firstPaintTabs = ConcurrentHashMap.newKeySet<String>()
    private var backgroundedAtMs = 0L
    private var lastTranslationActivityAtMs = 0L
    private var lastMemoryPressureLogAtMs = 0L
    private var maintenanceTickCount = 0

    internal fun startPeriodicMaintenanceLoop() {
        scope.launch {
            while (isActive) {
                delay(MAINTENANCE_TICK_MS)
                runPeriodicMaintenanceTick()
            }
        }
    }

    internal fun markTranslationActivity() {
        lastTranslationActivityAtMs = elapsedRealtimeMs()
    }

    internal fun markLocalLlmActivity() {
        lastTranslationActivityAtMs = elapsedRealtimeMs()
    }

    internal fun markFirstPaint(tabId: String) {
        firstPaintTabs.add(tabId)
    }

    internal fun clearFirstPaint(tabId: String) {
        firstPaintTabs.remove(tabId)
    }

    internal fun hasFirstPaint(tabId: String): Boolean = tabId in firstPaintTabs

    internal fun firstPaintCount(): Int = firstPaintTabs.size

    private fun isPersistableOpenTab(profileId: String, tabId: String): Boolean {
        val st = state.value
        return st.activeProfileId != profileId || st.tabs.any { it.id == tabId && !it.incognito }
    }

    internal fun queueSessionStateSave(tabId: String, profileId: String, serialized: String) {
        latestSessionStatePayloads[tabId] = profileId to serialized
        sessionStateSaveJobs.remove(tabId)?.cancel()
        sessionStateSaveJobs[tabId] = scope.launch(ioDispatcher) {
            delay(SESSION_SAVE_DEBOUNCE_MS)
            val pair = profileId to serialized
            if (latestSessionStatePayloads[tabId] != pair || !isPersistableOpenTab(profileId, tabId)) {
                latestSessionStatePayloads.remove(tabId, pair)
                return@launch
            }
            sessionStorage.saveTabSessionState(profileId, tabId, serialized)
            latestSessionStatePayloads.remove(tabId, pair)
        }
    }

    internal fun cancelTabSessionSave(tabId: String) {
        latestSessionStatePayloads.remove(tabId)
        firstPaintTabs.remove(tabId)
        sessionStateSaveJobs.remove(tabId)?.cancel()
    }

    fun onAppForegrounded() {
        geckoEngine.setAppForeground(true)
        if (!isReady()) return
        if (backgroundedAtMs > 0L && shouldBumpEpochOnForegroundResume(elapsedRealtimeMs() - backgroundedAtMs)) {
            geckoEngine.bumpNetworkEpoch("foreground-resume")
        }
        val st = state.value
        val tab = st.activeTab
        state.update { it.copy(foregroundResumeCounter = it.foregroundResumeCounter + 1) }
        val isActiveForegroundTab = !st.showNewTabHome && !tab.isOffline && !tab.readerMode
        val isLiveWebTab = !tab.sleeping && !tab.frozen && tab.url.startsWith("http", ignoreCase = true)
        if (isActiveForegroundTab && isLiveWebTab) {
            val recreated = geckoEngine.ensureActiveTabHealthy(tab, st.fingerprintConfig)
            if (recreated) {
                pageLoadTracker.finishPageLoad(tab.id)
            } else {
                val stalledLoad = st.activePageLoads[tab.id]
                if (stalledLoad != null &&
                    shouldReloadOnForegroundResume(
                        stalledProgress = stalledLoad.progress,
                        elapsedMs = nowMs() - stalledLoad.startedAtMs,
                        hasFirstPaint = tab.id in firstPaintTabs,
                        isCommitted = geckoEngine.pageActions.isDocumentCommitted(tab.id),
                    )
                ) {
                    geckoEngine.loadUrl(
                        tabId = tab.id,
                        url = stalledLoad.targetUrl,
                        replaceHistory = false,
                        tabHint = tab,
                        fingerprintHint = st.fingerprintConfig,
                        bypassCache = false,
                    )
                }
            }
        }
    }

    fun onAppBackgrounded() {
        geckoEngine.setAppForeground(false)
        backgroundedAtMs = elapsedRealtimeMs()
        if (!isReady() || persistence.suppressPersistenceForPendingRestart) return
        persistence.cancelPendingPersist()
        flushPendingSessionStates()
        persistence.persistActiveProfile(immediate = true)
    }

    fun handleBackgroundCacheTrim() {
        OfflineMlRuntimePool.tryEvictIdle()
        ocrManager.paddle.releaseSessions()
        geckoEngine.storage.trimMemory(clearImageCache = true, aggressive = false)
        clearDiscoveryCache()
    }

    fun handleMemoryPressure(aggressive: Boolean, clearLiveImageCache: Boolean = true) {
        val st = state.value
        val sleptCount = sleepBackgroundTabsForMemoryPressure(st, aggressive)
        if (aggressive) {
            scope.launch { OfflineMlRuntimePool.evictHeavyOnMemoryPressure() }
        } else {
            OfflineMlRuntimePool.tryEvictIdle()
        }
        ocrManager.paddle.releaseSessions()
        ocrManager.clearCache()
        geckoEngine.storage.trimMemory(
            clearImageCache = clearLiveImageCache,
            aggressive = aggressive && clearLiveImageCache,
        )
        clearDiscoveryCache()
        if (!st.isTranslating && st.imageTranslationStatuses.isNotEmpty()) {
            state.update { cur ->
                if (cur.isTranslating || cur.imageTranslationStatuses.isEmpty()) cur
                else cur.copy(imageTranslationStatuses = emptyMap())
            }
        }
        logMemoryPressureEvent(sleptCount)
    }

    internal fun flushPendingSessionStates() {
        val pending = latestSessionStatePayloads.entries.toList()
        if (pending.isEmpty()) return
        sessionStateSaveJobs.values.forEach { it.cancel() }
        sessionStateSaveJobs.clear()
        scope.launch(NonCancellable + ioDispatcher) {
            for ((tabId, pair) in pending) {
                if (latestSessionStatePayloads[tabId] == pair && isPersistableOpenTab(pair.first, tabId)) {
                    sessionStorage.saveTabSessionState(pair.first, tabId, pair.second)
                }
                latestSessionStatePayloads.remove(tabId, pair)
            }
        }
    }

    internal fun sleepIdleBackgroundTabs() {
        val st = state.value
        val timeoutMin = st.concurrencySettings.autoSleepTabsMinutes.coerceAtLeast(1)
        val cutoff = nowMs() - timeoutMin * MILLIS_PER_MINUTE
        val toSleep = tabsToSleep(st.tabs, st.activeTabId, idleBeforeMs = cutoff)
            .filterNot { geckoEngine.pageActions.isTabProtectedForMedia(it.id) }
        if (toSleep.isEmpty()) return
        toSleep.forEach { geckoEngine.suspendAndDiscardSession(it.id) }
        val sleepIds = toSleep.map { it.id }.toSet()
        state.update { cur ->
            cur.copy(tabs = cur.tabs.map { if (it.id in sleepIds) it.copy(sleeping = true) else it })
        }
        logger.log(
            appStr(R.string.common_memory, "Memory"),
            "INFO",
            appStr(R.string.mem_auto_sleep_log, "Auto-slept background tabs: %1\$d", toSleep.size),
        )
        persistence.persistActiveProfile()
    }

    internal fun shouldEvictIdleMlRuntimes(st: MBrowserUiState, elapsedNowMs: Long): Boolean {
        val idleTimeReached = lastTranslationActivityAtMs > 0L &&
            elapsedNowMs - lastTranslationActivityAtMs >= IDLE_ML_EVICT_MS
        return !st.isTranslating && !st.isAgentBusy && idleTimeReached
    }

    internal fun evaluateMemoryPressure(snapshot: MemorySnapshot): Pair<Boolean, Boolean> =
        evaluateMemoryPressureThresholds(snapshot)

    internal suspend fun runPeriodicMaintenanceTick() {
        maintenanceTickCount += 1
        val liveIds = state.value.tabs.mapTo(HashSet()) { it.id }
        firstPaintTabs.retainAll(liveIds)
        sleepIdleBackgroundTabs()
        val st = state.value
        val now = elapsedRealtimeMs()
        if (shouldEvictIdleMlRuntimes(st, now)) {
            OfflineMlRuntimePool.tryEvictIdle()
            ocrManager.paddle.releaseSessions()
        }
        if (maintenanceTickCount % MEMORY_CHECK_INTERVAL_TICKS == 0) {
            val snapshot = withContext(ioDispatcher) { DataMemoryMeter.measureMemory(appContext) }
            val (shouldTrim, aggressive) = evaluateMemoryPressure(snapshot)
            if (shouldTrim) {
                handleMemoryPressure(aggressive = aggressive, clearLiveImageCache = snapshot.systemLowMemory)
            }
        }
    }

    private fun sleepBackgroundTabsForMemoryPressure(st: MBrowserUiState, aggressive: Boolean): Int {
        val candidates = st.tabs
            .filter {
                it.id != st.activeTabId &&
                    !it.incognito &&
                    !it.sleeping &&
                    !it.frozen &&
                    !it.pinned &&
                    !geckoEngine.pageActions.isTabProtectedForMedia(it.id)
            }
            .sortedBy { it.lastActiveAtMs }
        val toSleep = if (aggressive) candidates else candidates.dropLast(KEEP_WARM_BG_TABS)
        if (toSleep.isNotEmpty()) {
            toSleep.forEach { geckoEngine.suspendAndDiscardSession(it.id) }
            val sleepIds = toSleep.map { it.id }.toSet()
            state.update { cur ->
                cur.copy(tabs = cur.tabs.map { if (it.id in sleepIds) it.copy(sleeping = true) else it })
            }
            persistence.persistActiveProfile()
        }
        return toSleep.size
    }

    private fun logMemoryPressureEvent(sleptCount: Int) {
        val now = elapsedRealtimeMs()
        if (now - lastMemoryPressureLogAtMs >= MEMORY_PRESSURE_LOG_THROTTLE_MS) {
            lastMemoryPressureLogAtMs = now
            val msg = if (sleptCount > 0) {
                appStr(R.string.mem_freed_summary, "Memory & background tabs freed: %1\$d", sleptCount)
            } else {
                appStr(R.string.mem_cleared_caches_log, "Cleared image caches and engine memory")
            }
            logger.log(appStr(R.string.common_memory, "Memory"), "WARN", msg)
        }
    }

    internal companion object {
        internal fun evaluateMemoryPressureThresholds(snapshot: MemorySnapshot): Pair<Boolean, Boolean> {
            val lowAvail = snapshot.systemTotalBytes > 0L &&
                snapshot.systemAvailableBytes < (snapshot.systemTotalBytes * LOW_AVAILABLE_RAM_RATIO).toLong()
            val shouldTrim = snapshot.systemLowMemory ||
                lowAvail ||
                snapshot.engineBytes >= ENGINE_TRIM_THRESHOLD_BYTES ||
                snapshot.appBytes >= APP_TRIM_THRESHOLD_BYTES ||
                snapshot.javaHeapFraction >= JAVA_HEAP_TRIM_THRESHOLD
            val aggressive = snapshot.systemLowMemory ||
                (lowAvail && snapshot.engineBytes >= ENGINE_AGGRESSIVE_TRIM_BYTES) ||
                snapshot.appBytes >= APP_AGGRESSIVE_TRIM_BYTES ||
                snapshot.javaHeapFraction >= JAVA_HEAP_AGGRESSIVE_THRESHOLD
            return shouldTrim to aggressive
        }

        private const val MAINTENANCE_TICK_MS = 60_000L
        private const val MEMORY_CHECK_INTERVAL_TICKS = 3
        private const val IDLE_ML_EVICT_MS = 120_000L
        private const val MEMORY_PRESSURE_LOG_THROTTLE_MS = 30_000L
        private const val SESSION_SAVE_DEBOUNCE_MS = 350L
        private const val MILLIS_PER_MINUTE = 60_000L
        private const val KEEP_WARM_BG_TABS = 2
        private const val LOW_AVAILABLE_RAM_RATIO = 0.15
        private const val ENGINE_TRIM_THRESHOLD_BYTES = 550L * 1024L * 1024L
        private const val ENGINE_AGGRESSIVE_TRIM_BYTES = 800L * 1024L * 1024L
        internal const val APP_TRIM_THRESHOLD_BYTES = 450L * 1024L * 1024L
        internal const val APP_AGGRESSIVE_TRIM_BYTES = 650L * 1024L * 1024L
        private const val JAVA_HEAP_TRIM_THRESHOLD = 0.80f
        private const val JAVA_HEAP_AGGRESSIVE_THRESHOLD = 0.88f
    }
}
