package app.mbrowser.engine

import android.os.SystemClock
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.StorageController

private const val IMAGE_CACHE_TRIM_INTERVAL_MS = 90_000L
private const val FALLBACK_ENTRY_TTL_MS = 60_000L

/**
 * Manages GeckoView per-profile, per-host, and memory cache clearing.
 */
class GeckoStorageController internal constructor(
    private val state: GeckoSharedRuntimeState,
    private val runtimeProvider: () -> GeckoRuntime,
    private val processRuntimeProvider: () -> GeckoRuntime?,
    private val extensionBridge: GeckoExtensionBridge,
) {
    private var lastImageCacheClearMs = 0L

    fun clearProfileSessionContext(profileId: String) {
        if (profileId.isBlank()) return
        state.runOnMain {
            runCatching {
                runtimeProvider().storageController.clearDataForSessionContext(profileId)
            }
        }
    }

    fun clearSiteStorage(host: String) {
        runCatching {
            runtimeProvider().storageController.clearDataFromHost(host, StorageController.ClearFlags.ALL)
        }
    }

    fun clearSiteCacheOnly(host: String) {
        runCatching {
            runtimeProvider().storageController.clearDataFromHost(host, StorageController.ClearFlags.ALL_CACHES)
        }
    }

    fun clearSiteDataOnly(host: String) {
        runCatching {
            runtimeProvider().storageController.clearDataFromHost(host, StorageController.ClearFlags.SITE_DATA)
        }
    }

    fun clearAllGeckoCaches() {
        runCatching {
            runtimeProvider().storageController.clearData(StorageController.ClearFlags.ALL_CACHES)
        }
    }

    fun trimMemory(clearImageCache: Boolean = false, aggressive: Boolean = false) = state.runOnMain {
        if (state.disposed) return@runOnMain
        extensionBridge.broadcastTrimMemory(aggressive)
        val now = SystemClock.elapsedRealtime()
        state.httpsFallbackAttempted.entries.removeAll { now - it.value > FALLBACK_ENTRY_TTL_MS }
        state.loadRetryCounts.keys.removeAll { it.first !in state.sessions.keys }
        extensionBridge.pruneStalePorts(state.sessions.keys)
        state.savedSessionStates.keys.removeAll { id ->
            id !in state.lastKnownTabs.keys || (aggressive && id != state.visibleTabId)
        }
        val shouldClear = shouldClearLiveImageCache(
            clearImageCache = clearImageCache,
            aggressive = aggressive,
            appInForeground = state.appInForeground,
            hasActiveForegroundLoad = state.hasActiveForegroundLoad(),
        )
        if (shouldClear && (aggressive || now - lastImageCacheClearMs >= IMAGE_CACHE_TRIM_INTERVAL_MS)) {
            lastImageCacheClearMs = now
            runCatching {
                processRuntimeProvider()?.storageController?.clearData(StorageController.ClearFlags.IMAGE_CACHE)
            }
        }
    }
}
