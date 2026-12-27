package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.engine.ProxyRouteBlocked
import android.net.Uri
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.PageLoadLogEntry
import app.mbrowser.data.PageLoadState
import app.mbrowser.engine.RECENT_PAGE_LOAD_WINDOW_MS
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * Tracks active page loads, TLS security indicators, redirects, and batched ad-blocker events.
 */
internal class PageLoadTracker(
    private val state: UiStateHolder,
    private val proxyPort: ProxyResolutionPort,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val pendingBlockedEventsBuffer = mutableListOf<BlockedTrackerEvent>()
    private var pendingBlockedCountBuffer = 0
    private var adBlockFlushJob: Job? = null

    fun recordAdsBlocked(events: List<BlockedTrackerEvent>, count: Int) {
        synchronized(pendingBlockedEventsBuffer) {
            pendingBlockedCountBuffer += count
            for (ev in events) {
                if (pendingBlockedEventsBuffer.size >= MAX_BLOCKED_EVENTS) {
                    pendingBlockedEventsBuffer.removeAt(0)
                }
                pendingBlockedEventsBuffer.add(ev)
            }
        }
        if (adBlockFlushJob?.isActive != true) {
            adBlockFlushJob = scope.launch {
                delay(ADBLOCK_FLUSH_DELAY_MS)
                flushAdBlockedBuffer()
            }
        }
    }

    fun flushAdBlockedBuffer() {
        val (events, count) = synchronized(pendingBlockedEventsBuffer) {
            if (pendingBlockedCountBuffer == 0) return
            val ev = pendingBlockedEventsBuffer.toList()
            val c = pendingBlockedCountBuffer
            pendingBlockedEventsBuffer.clear()
            pendingBlockedCountBuffer = 0
            ev to c
        }
        state.update { st ->
            val curLoad = st.activePageLoads[st.activeTabId]
            val nextLoads = if (curLoad != null) {
                val elapsed = (clockMs() - curLoad.startedAtMs).coerceAtLeast(0L)
                val sampleDomain = events.firstOrNull()?.domain?.takeIf { it.isNotBlank() }
                    ?: appStr(R.string.tracker_unit, "tracker")
                val log = PageLoadLogEntry(
                    elapsed,
                    appStr(R.string.tracker_filter_category, "Filter"),
                    appStr(R.string.tracker_blocked_log, "Blocked (%1\$d): %2\$s", count, sampleDomain),
                )
                st.activePageLoads + (st.activeTabId to curLoad.copy(
                    blockedCount = curLoad.blockedCount + count,
                    logs = (curLoad.logs + log).takeLast(MAX_PAGE_LOGS),
                ))
            } else {
                st.activePageLoads
            }
            st.copy(
                adBlockConfig = st.adBlockConfig.copy(totalBlockedCount = st.adBlockConfig.totalBlockedCount + count),
                blockedEvents = (events + st.blockedEvents).take(MAX_BLOCKED_EVENTS),
                activePageLoads = nextLoads,
            )
        }
    }

    fun beginOrUpdatePageLoad(tabId: String, url: String, stageLabel: String, logMessage: String? = null) {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
        val now = clockMs()
        val host = extractHost(url)
        val isHttp = url.startsWith("http://", true)
        state.update { st ->
            val tab = st.tabs.firstOrNull { it.id == tabId } ?: return@update st
            val nextLoad = buildNextPageLoadState(
                tabId = tabId,
                url = url,
                host = host,
                routeLabel = resolveRouteDisplayLabel(url, tab, st),
                stageLabel = stageLabel,
                logMessage = logMessage,
                existing = st.activePageLoads[tabId],
                now = now,
            )
            val wasDefaultHome = tab.isNewTabHome || app.mbrowser.data.NewTabTitleUtil.isDefaultNewTabTitle(tab.title, tab.incognito)
            val samePage = tab.url.substringBefore('#') == url.substringBefore('#')
            val keepPreviousTls = samePage && tab.isConnectionSecure && !isHttp
            val nextTab = tab.copy(
                url = url,
                title = if ((tab.url != url || wasDefaultHome) && host.isNotBlank()) host else tab.title,
                lastLoadError = null,
                lastErrorIsProxy = false,
                isConnectionSecure = keepPreviousTls,
                insecureConnectionWarning = if (isHttp) {
                    tab.insecureConnectionWarning ?: appStr(R.string.tracker_http_insecure, "HTTP (not secure)")
                } else {
                    null
                },
                sleeping = false,
                frozen = false,
                readerMode = if (samePage) tab.readerMode else false,
                isNewTabHome = false,
                offlineEntryId = null,
                offlineFilePath = null,
                offlineSourceUrl = null,
                lastActiveAtMs = if (st.activeTabId == tabId) now else tab.lastActiveAtMs,
            )
            applyUpdatedPageLoadToState(st, tabId, url, nextTab, nextLoad)
        }
    }

    private fun applyUpdatedPageLoadToState(
        st: MBrowserUiState,
        tabId: String,
        url: String,
        nextTab: BrowserTabState,
        nextLoad: PageLoadState,
    ): MBrowserUiState {
        val isActive = st.activeTabId == tabId
        val previousUrl = st.tabs.firstOrNull { it.id == tabId }?.url.orEmpty()
        val samePage = previousUrl.substringBefore('#') == url.substringBefore('#')
        val keepChromeHidden = ChromeVisibilityPolicy.shouldKeepChromeHiddenOnNavigation(
            st.customization,
            st.chromeHidden,
            st.chromeManualHidden,
            previousUrl,
            url,
        )
        return st.copy(
            tabs = st.tabs.map { if (it.id == tabId) nextTab else it },
            activePageLoads = st.activePageLoads + (tabId to nextLoad),
            tabPageProgress = st.tabPageProgress + (tabId to nextLoad.progress),
            readerArticlesByTab = if (samePage) st.readerArticlesByTab else st.readerArticlesByTab - tabId,
            showNewTabHome = if (isActive) false else st.showNewTabHome,
            missingOfflineEntry = if (isActive) null else st.missingOfflineEntry,
            chromeHidden = if (isActive && !keepChromeHidden) false else st.chromeHidden,
            chromeManualHidden = if (isActive && !keepChromeHidden) false else st.chromeManualHidden,
            pageProgress = if (isActive) nextLoad.progress else st.pageProgress,
            addressInput = if (isActive && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) url else st.addressInput,
            activeTextSelection = if (isActive) null else st.activeTextSelection,
        )
    }

    fun finishPageLoad(tabId: String) {
        state.update { st ->
            if (tabId !in st.activePageLoads && tabId !in st.tabPageProgress) {
                st
            } else {
                val nextLoads = st.activePageLoads - tabId
                val nextTabProgress = st.tabPageProgress - tabId
                st.copy(
                    activePageLoads = nextLoads,
                    tabPageProgress = nextTabProgress,
                    pageProgress = if (st.activeTabId == tabId) FULL_PROGRESS else resolveTabPageProgress(
                        st.activeTabId,
                        nextLoads,
                        nextTabProgress,
                    ),
                )
            }
        }
    }

    fun updateRetryAttempt(tabId: String, uri: String, attempt: Int, maxAttempts: Int, reason: String) {
        state.update { st ->
            val curLoad = st.activePageLoads[tabId] ?: return@update st
            val elapsed = (clockMs() - curLoad.startedAtMs).coerceAtLeast(0L)
            val label = appStr(R.string.tracker_retry_attempt, "Retry %1\$d/%2\$d (%3\$s)", attempt, maxAttempts, reason)
            st.copy(
                activePageLoads = st.activePageLoads + (tabId to curLoad.copy(
                    stageLabel = label,
                    logs = (
                        curLoad.logs + PageLoadLogEntry(
                            elapsed,
                            appStr(R.string.common_network, "Network"),
                            "$label → $uri",
                            isWarning = true,
                        )
                        ).takeLast(MAX_PAGE_LOGS),
                )),
            )
        }
    }

    fun updateProgress(tabId: String, progress: Int) {
        val displayedProgress = if (progress >= FULL_PROGRESS) {
            FULL_PROGRESS
        } else {
            ((progress / PROGRESS_STEP) * PROGRESS_STEP).coerceAtLeast(1)
        }
        state.update { st ->
            val curLoad = st.activePageLoads[tabId]
            val prevProgress = max(curLoad?.progress ?: 0, st.tabPageProgress[tabId] ?: 0)
            val effective = if (progress >= FULL_PROGRESS) FULL_PROGRESS else max(prevProgress, displayedProgress)
            val nextLoads = when {
                curLoad != null && progress < FULL_PROGRESS -> {
                    val stage = stageForProgress(effective)
                    val elapsed = (clockMs() - curLoad.startedAtMs).coerceAtLeast(0L)
                    val shouldLog = curLoad.stageLabel != stage || effective - curLoad.progress >= LOG_PROGRESS_STEP
                    val nextLogs = if (shouldLog) {
                        (curLoad.logs + PageLoadLogEntry(elapsed, "$effective%", stage)).takeLast(MAX_PAGE_LOGS)
                    } else {
                        curLoad.logs
                    }
                    st.activePageLoads + (tabId to curLoad.copy(
                        progress = effective,
                        stageLabel = stage,
                        logs = nextLogs,
                    ))
                }
                curLoad != null && progress >= FULL_PROGRESS -> st.activePageLoads - tabId
                else -> st.activePageLoads
            }
            val nextTabProgress = if (progress >= FULL_PROGRESS) {
                st.tabPageProgress - tabId
            } else {
                st.tabPageProgress + (tabId to effective)
            }
            st.copy(
                pageProgress = if (st.activeTabId == tabId) effective else st.pageProgress,
                tabPageProgress = nextTabProgress,
                activePageLoads = nextLoads,
            )
        }
    }

    fun updateSecurity(tabId: String, isSecure: Boolean, isException: Boolean, host: String?) {
        state.update { st ->
            val tab = st.tabs.firstOrNull { it.id == tabId } ?: return@update st
            val isHttp = tab.url.startsWith("http://", true)
            val secureNow = isSecure && !isException && !isHttp
            val warningText = when {
                secureNow -> null
                !tab.insecureConnectionWarning.isNullOrBlank() -> tab.insecureConnectionWarning
                isException -> appStr(R.string.tracker_untrusted_tls, "Using an untrusted TLS certificate.")
                else -> appStr(
                    R.string.tracker_http_warning_host,
                    "Connection to %1\$s is not secure (HTTP).",
                    host?.takeIf { it.isNotBlank() } ?: appStr(R.string.tracker_default_site, "this site"),
                )
            }
            val curLoad = st.activePageLoads[tabId]
            val nextLoads = if (curLoad != null) {
                val elapsed = (clockMs() - curLoad.startedAtMs).coerceAtLeast(0L)
                val secMsg = if (secureNow) {
                    appStr(R.string.tracker_tls_verified, "TLS connection verified")
                } else {
                    warningText ?: appStr(R.string.tracker_connection_insecure, "Connection is not secure")
                }
                st.activePageLoads + (tabId to curLoad.copy(
                    protocolLabel = when {
                        secureNow -> "HTTPS (TLS)"
                        isException -> appStr(R.string.tracker_https_cert, "HTTPS (certificate)")
                        else -> appStr(R.string.tracker_http_insecure, "HTTP (not secure)")
                    },
                    isInsecureWarning = !secureNow,
                    logs = if (curLoad.logs.lastOrNull()?.message == secMsg) {
                        curLoad.logs
                    } else {
                        (curLoad.logs + PageLoadLogEntry(elapsed, "TLS", secMsg, isWarning = !secureNow)).takeLast(MAX_PAGE_LOGS)
                    },
                ))
            } else {
                st.activePageLoads
            }
            st.copy(
                tabs = st.tabs.map {
                    if (it.id == tabId) it.copy(isConnectionSecure = secureNow, insecureConnectionWarning = warningText) else it
                },
                activePageLoads = nextLoads,
            )
        }
    }

    fun recordInsecureFallback(tabId: String, toUrl: String, warnMsg: String) {
        state.update { st ->
            val curLoad = st.activePageLoads[tabId]
            val elapsed = if (curLoad != null) (clockMs() - curLoad.startedAtMs).coerceAtLeast(0L) else 0L
            val host = extractHost(toUrl)
            val nextLoads = if (curLoad != null) {
                st.activePageLoads + (tabId to curLoad.copy(
                    targetUrl = toUrl,
                    host = host,
                    protocolLabel = appStr(R.string.tracker_http_insecure, "HTTP (not secure)"),
                    stageLabel = appStr(R.string.tracker_http_downgrade_label, "HTTP downgrade"),
                    isInsecureWarning = true,
                    redirectedCount = curLoad.redirectedCount + 1,
                    logs = (curLoad.logs + PageLoadLogEntry(elapsed, "HTTPS", "$warnMsg → $toUrl", isWarning = true))
                        .takeLast(MAX_PAGE_LOGS),
                ))
            } else {
                st.activePageLoads
            }
            val isActive = st.activeTabId == tabId
            st.copy(
                tabs = st.tabs.map {
                    if (it.id == tabId) {
                        it.copy(
                            url = toUrl,
                            isConnectionSecure = false,
                            insecureConnectionWarning = warnMsg,
                            lastLoadError = null,
                            lastErrorIsProxy = false,
                        )
                    } else {
                        it
                    }
                },
                activePageLoads = nextLoads,
                addressInput = if (isActive && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) toUrl else st.addressInput,
                statusBanner = if (isActive) {
                    appStr(R.string.tracker_https_unavailable_downgrade, "HTTPS unavailable — opened an unencrypted connection")
                } else {
                    st.statusBanner
                },
            )
        }
    }

    fun recordLoadError(tabId: String, url: String, message: String, isProxyError: Boolean) {
        state.update { st ->
            val nextLoads = st.activePageLoads - tabId
            val nextTabProgress = st.tabPageProgress - tabId
            st.copy(
                activePageLoads = nextLoads,
                tabPageProgress = nextTabProgress,
                pageProgress = if (st.activeTabId == tabId) FULL_PROGRESS else resolveTabPageProgress(
                    st.activeTabId,
                    nextLoads,
                    nextTabProgress,
                ),
                chromeHidden = if (st.activeTabId == tabId) false else st.chromeHidden,
                chromeManualHidden = if (st.activeTabId == tabId) false else st.chromeManualHidden,
                addressInput = if (st.activeTabId == tabId && st.activeScreen != MBrowserScreen.ADDRESS_EDITOR) url else st.addressInput,
                tabs = st.tabs.map {
                    if (it.id == tabId) it.copy(url = url, lastLoadError = message, lastErrorIsProxy = isProxyError) else it
                },
            )
        }
    }

    private fun resolveRouteDisplayLabel(url: String, tab: BrowserTabState, st: MBrowserUiState): String {
        val proxy = try {
            proxyPort.resolveEffectiveProxyForUrl(
                url = url,
                incognito = tab.incognito,
                privateProxyEnabled = tab.incognitoProxyEnabled,
                state = st,
            )
        } catch (_: ProxyRouteBlocked) {
            return appStr(R.string.proxy_route_blocked_label, "Blocked · Kill Switch")
        }
        return proxy?.let { "${it.name} (${it.protocol.label})" }
            ?: appStr(R.string.tracker_direct_connection, "Direct connection")
    }

    private fun buildNextPageLoadState(
        tabId: String,
        url: String,
        host: String,
        routeLabel: String,
        stageLabel: String,
        logMessage: String?,
        existing: PageLoadState?,
        now: Long,
    ): PageLoadState {
        val isHttp = url.startsWith("http://", true)
        val recent = existing?.takeIf { now - it.startedAtMs < RECENT_PAGE_LOAD_WINDOW_MS }
        val startedAt = recent?.startedAtMs ?: now
        val isSameUrl = existing?.targetUrl == url
        val nextRedirects = resolveRedirectCount(existing, url)
        val entryText = logMessage ?: if (existing == null || !isSameUrl) {
            appStr(R.string.tracker_navigating_route, "Navigating to %1\$s (%2\$s)", url, routeLabel)
        } else {
            null
        }
        val baseLogs = recent?.logs.orEmpty()
        val elapsed = (now - startedAt).coerceAtLeast(0L)
        val logs = if (entryText != null && baseLogs.lastOrNull()?.message != entryText) {
            (baseLogs + PageLoadLogEntry(elapsed, stageLabel, entryText, isWarning = isHttp)).takeLast(MAX_PAGE_LOGS)
        } else {
            baseLogs
        }
        return PageLoadState(
            tabId = tabId,
            targetUrl = url,
            host = host,
            routeLabel = routeLabel,
            startedAtMs = startedAt,
            progress = if (isSameUrl) max(existing?.progress ?: 0, INITIAL_PROGRESS) else INITIAL_PROGRESS,
            stageLabel = stageLabel,
            protocolLabel = if (isHttp) appStr(R.string.tracker_http_insecure, "HTTP (not secure)") else "HTTPS",
            blockedCount = existing?.blockedCount ?: 0,
            redirectedCount = nextRedirects,
            isInsecureWarning = isHttp || isRepeatedInsecureWarning(existing, isSameUrl),
            logs = logs,
        )
    }

    private fun resolveRedirectCount(existing: PageLoadState?, url: String): Int {
        val changedTarget = existing != null && existing.targetUrl.isNotBlank() && existing.targetUrl != url
        return if (changedTarget) existing.redirectedCount + 1 else existing?.redirectedCount ?: 0
    }

    private fun isRepeatedInsecureWarning(existing: PageLoadState?, isSameUrl: Boolean): Boolean =
        existing?.isInsecureWarning == true && isSameUrl

    private fun stageForProgress(progress: Int): String = when {
        progress < STAGE_CONNECT_PCT -> appStr(R.string.tracker_stage_conn_route, "Connection & route")
        progress < STAGE_RESOURCES_PCT -> appStr(R.string.tracker_stage_html_resources, "Loading HTML & resources")
        progress < STAGE_DOM_PCT -> appStr(R.string.tracker_stage_dom_styles, "Building DOM & styles")
        else -> appStr(R.string.tracker_stage_rendering, "Rendering page")
    }

    private fun extractHost(url: String): String =
        runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("").ifBlank { url }

    private companion object {
        const val ADBLOCK_FLUSH_DELAY_MS = 750L
        const val MAX_BLOCKED_EVENTS = 80
        const val MAX_PAGE_LOGS = 40
        const val INITIAL_PROGRESS = 5
        const val PROGRESS_STEP = 5
        const val LOG_PROGRESS_STEP = 25
        const val STAGE_CONNECT_PCT = 25
        const val STAGE_RESOURCES_PCT = 60
        const val STAGE_DOM_PCT = 90
        const val FULL_PROGRESS = 100
    }
}
