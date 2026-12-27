package app.mbrowser.engine

import android.os.SystemClock
import android.util.Log
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.FingerprintConfig
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings

private const val SESSION_TAG = "MBrowserGecko"
private const val MAX_LIVE_SESSIONS = 4

/**
 * Coordinates [GeckoSession] creation, lifecycle, navigation, watchdogs, and crash recovery.
 */
internal class GeckoSessionController(
    private val engine: MBrowserGeckoEngine,
    private val state: GeckoSharedRuntimeState,
    private val runtimeProvider: () -> GeckoRuntime,
    private val extensionBridge: GeckoExtensionBridge,
    private val offlineBridge: GeckoOfflinePageBridge,
    private val selectionController: GeckoSelectionController,
    private val promptDelegate: GeckoPromptDelegate,
    private val autofillBridge: GeckoAutofillBridge,
    private val printBridge: GeckoPrintBridge,
    private val mediaBridge: GeckoMediaSessionBridge,
    private val onBumpNetworkEpoch: (String) -> Unit,
) {
    private var touchClock = 0L
    private val delegates = GeckoSessionDelegates(
        engine = engine,
        state = state,
        extensionBridge = extensionBridge,
        offlineBridge = offlineBridge,
        sessionOps = this,
    )

    fun getOrCreateSession(tab: BrowserTabState, fingerprint: FingerprintConfig): GeckoSession {
        state.lastKnownTabs[tab.id] = tab
        state.lastKnownFingerprint = fingerprint
        state.sessions[tab.id]?.let { existing ->
            if (existing.isOpen && tab.id !in state.deadSessions) {
                if (!tab.sleeping && !tab.frozen) runCatching { existing.setActive(true) }
                markVisible(tab.id, existing)
                return existing
            }
            state.sessions.remove(tab.id, existing)
            state.sessionTouchOrder.remove(tab.id)
            runCatching { existing.close() }
            state.deadSessions.remove(tab.id)
        }
        return createSessionInternal(tab, fingerprint, openImmediately = true)
    }

    fun createPopupSession(tab: BrowserTabState, fingerprint: FingerprintConfig): GeckoSession =
        createSessionInternal(tab, fingerprint, openImmediately = false)

    fun ensureActiveTabHealthy(tab: BrowserTabState, fingerprint: FingerprintConfig): Boolean {
        state.lastKnownTabs[tab.id] = tab
        state.lastKnownFingerprint = fingerprint
        var recreated = false
        state.runOnMain {
            if (state.disposed) return@runOnMain
            extensionBridge.ensureExtensionAttached(runtimeProvider())
            val existing = state.sessions[tab.id]
            if (existing == null || !existing.isOpen || tab.id in state.deadSessions) {
                recreateUnhealthySession(tab, fingerprint)
                recreated = true
            } else {
                activateHealthySession(tab.id, existing)
            }
        }
        return recreated
    }

    fun loadUrl(
        tabId: String,
        url: String,
        replaceHistory: Boolean = false,
        tabHint: BrowserTabState? = null,
        fingerprintHint: FingerprintConfig? = null,
        bypassCache: Boolean = false,
        forceRecycleSession: Boolean = false,
    ) = state.runOnMain {
        if (state.disposed) return@runOnMain
        if (tabHint != null) {
            state.lastKnownTabs[tabId] = tabHint
            state.loadRetryCounts.keys.removeAll { it.first == tabId }
        }
        if (fingerprintHint != null) state.lastKnownFingerprint = fingerprintHint
        if (forceRecycleSession) {
            recycleSessionForRetry(tabId)
        }
        val activeSession = ensureSessionForLoad(tabId, url, tabHint, fingerprintHint)
        clearTabLoadTracking(tabId)
        val nextSeq = (state.sessionLoadSeq[tabId] ?: 0L) + 1L
        state.sessionLoadSeq[tabId] = nextSeq
        val effectiveTab = tabHint ?: state.lastKnownTabs[tabId]
        val isHttp = url.startsWith("http://", true) || url.startsWith("https://", true)
        extensionBridge.runWhenProxyReady(
            tabId = tabId,
            urlHint = url,
            incognito = effectiveTab?.incognito ?: false,
            incognitoProxyEnabled = effectiveTab?.incognitoProxyEnabled ?: true,
        ) {
            dispatchSessionLoad(tabId, activeSession, url, replaceHistory, bypassCache, isHttp, nextSeq)
        }
    }

    fun setDesktopMode(tabId: String, desktop: Boolean) {
        state.runOnMain {
            state.lastKnownTabs[tabId]?.let { state.lastKnownTabs[tabId] = it.copy(desktopMode = desktop) }
            state.sessions[tabId]?.let { s ->
                s.settings.userAgentMode = if (desktop) {
                    GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                } else {
                    GeckoSessionSettings.USER_AGENT_MODE_MOBILE
                }
                s.settings.viewportMode = if (desktop) {
                    GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                } else {
                    GeckoSessionSettings.VIEWPORT_MODE_MOBILE
                }
                val customUa = state.lastKnownFingerprint.customUserAgent
                s.settings.userAgentOverride = if (!desktop && customUa.isNotBlank()) customUa else null
                s.reload()
            }
        }
    }

    fun stopLoading(tabId: String) = state.runOnMain {
        state.loadRetryCounts.keys.removeAll { it.first == tabId }
        state.pendingLoads.remove(tabId)
        cancelLoadWatchdog(tabId)
        state.loadPhases.remove(tabId)
        state.pendingOnlineRetries.remove(tabId)
        state.sessions[tabId]?.stop()
    }

    fun reload(tabId: String, bypassCache: Boolean = false, fallbackUrl: String? = null) = state.runOnMain {
        if (state.disposed) return@runOnMain
        val existing = state.sessions[tabId]
        if (existing != null && existing.isOpen && tabId !in state.deadSessions) {
            reloadOpenSession(tabId, existing, bypassCache, fallbackUrl)
        } else if (!fallbackUrl.isNullOrBlank()) {
            loadUrl(tabId = tabId, url = fallbackUrl, replaceHistory = true, bypassCache = bypassCache)
        }
    }

    private fun reloadOpenSession(
        tabId: String,
        existing: GeckoSession,
        bypassCache: Boolean,
        fallbackUrl: String?,
    ) {
        clearTabLoadTracking(tabId)
        val nextSeq = (state.sessionLoadSeq[tabId] ?: 0L) + 1L
        state.sessionLoadSeq[tabId] = nextSeq
        val effectiveTab = state.lastKnownTabs[tabId]
        val urlHint = fallbackUrl?.takeIf { it.isNotBlank() } ?: effectiveTab?.url
        val isHttp = isHttpUrl(urlHint)
        extensionBridge.runWhenProxyReady(
            tabId = tabId,
            urlHint = urlHint,
            incognito = effectiveTab?.incognito ?: false,
            incognitoProxyEnabled = effectiveTab?.incognitoProxyEnabled ?: true,
        ) {
            val current = state.sessions[tabId]
            if (current !== existing || !current.isOpen) return@runWhenProxyReady
            if (isHttp && !urlHint.isNullOrBlank()) {
                state.loadPhases[tabId] = PageLoadPhaseState(seq = nextSeq, url = urlHint)
                scheduleLoadWatchdog(tabId, urlHint)
            }
            val flags = if (bypassCache) GeckoSession.LOAD_FLAGS_BYPASS_CACHE else GeckoSession.LOAD_FLAGS_NONE
            current.reload(flags)
        }
    }

    private fun isHttpUrl(url: String?): Boolean =
        url?.startsWith("http://", true) == true || url?.startsWith("https://", true) == true

    fun suspendAndDiscardSession(tabId: String) = state.runOnMain {
        state.pendingLoads.remove(tabId)
        cancelLoadWatchdog(tabId)
        state.loadPhases.remove(tabId)
        state.pendingOnlineRetries.remove(tabId)
        state.committedUrls.remove(tabId)
        state.lastPageBaseUrls.remove(tabId)
        state.sessionScrollY.remove(tabId)
        state.sessionScrollChangedAtMs.remove(tabId)
        extensionBridge.clearTabPorts(tabId)
        state.sessionTouchOrder.remove(tabId)
        state.fullscreenTabs.remove(tabId)
        mediaBridge.clearIfTabClosed(tabId)
        state.sessions.remove(tabId)?.let { session ->
            runCatching {
                if (session.isOpen) session.setActive(false)
                session.close()
            }
        }
    }

    fun closeTabSession(tabId: String, isIncognito: Boolean) = state.runOnMain {
        clearTabLoadTracking(tabId)
        state.loadRetryCounts.keys.removeAll { it.first == tabId }
        extensionBridge.clearTabPorts(tabId)
        state.deadSessions.remove(tabId)
        state.lastKnownTabs.remove(tabId)
        state.committedUrls.remove(tabId)
        state.lastPageBaseUrls.remove(tabId)
        state.sessionScrollY.remove(tabId)
        state.sessionScrollChangedAtMs.remove(tabId)
        state.sessionLoadSeq.remove(tabId)
        state.sessionStartedSeq.remove(tabId)
        state.savedSessionStates.remove(tabId)
        state.sessionTouchOrder.remove(tabId)
        state.fullscreenTabs.remove(tabId)
        if (state.pipTabId == tabId) state.pipTabId = null
        mediaBridge.clearIfTabClosed(tabId)
        state.sessions.remove(tabId)?.close()
        if (isIncognito) {
            offlineBridge.clearTab(tabId)
            if (state.lastKnownTabs.values.none { it.incognito }) {
                state.incognitoSitePermissions.clear()
            }
        }
        engine.onWebPromptDismissedByTab?.invoke(tabId)
    }

    fun closeAllSessions() = state.runOnMain {
        val allIds = state.sessions.keys.toList()
        allIds.forEach { id ->
            state.pendingLoads.remove(id)
            cancelLoadWatchdog(id)
            state.loadPhases.remove(id)
            state.pendingOnlineRetries.remove(id)
            state.committedUrls.remove(id)
            state.lastPageBaseUrls.remove(id)
            state.sessionScrollY.remove(id)
            state.sessionScrollChangedAtMs.remove(id)
            extensionBridge.clearTabPorts(id)
            state.sessionTouchOrder.remove(id)
            state.fullscreenTabs.remove(id)
            mediaBridge.clearIfTabClosed(id)
            state.sessions.remove(id)?.let { s ->
                runCatching {
                    if (s.isOpen) s.setActive(false)
                    s.close()
                }
            }
        }
        state.pipTabId = null
        engine.onWebPromptDismissedByTab?.invoke("")
    }

    fun cancelLoadWatchdog(tabId: String) {
        state.loadWatchdogs.remove(tabId)?.let { state.mainHandler.removeCallbacks(it) }
    }

    fun scheduleLoadWatchdog(tabId: String, url: String) {
        cancelLoadWatchdog(tabId)
        val phase = state.loadPhases[tabId]
        if (phase == null || !shouldArmPreCommitWatchdog(phase)) return
        val seq = phase.seq
        val attempt = state.loadRetryCounts[tabId to url] ?: 0
        val timeoutMs = computeWatchdogTimeoutMs(attempt)
        val watchdog = Runnable { executeWatchdogTick(tabId, url, seq) }
        state.loadWatchdogs[tabId] = watchdog
        state.mainHandler.postDelayed(watchdog, timeoutMs)
    }

    fun handleSessionDeath(tab: BrowserTabState, deadSession: GeckoSession, reason: String) {
        if (state.sessions[tab.id] !== deadSession) {
            runCatching { deadSession.close() }
            return
        }
        Log.w(SESSION_TAG, "Session ${tab.id} died ($reason)")
        state.deadSessions.add(tab.id)
        state.fullscreenTabs.remove(tab.id)
        if (state.pipTabId == tab.id) state.pipTabId = null
        mediaBridge.clearIfTabClosed(tab.id)
        state.pendingLoads.remove(tab.id)
        state.mainHandler.post { engine.onWebPromptDismissedByTab?.invoke(tab.id) }
        cancelLoadWatchdog(tab.id)
        state.loadPhases.remove(tab.id)
        state.pendingOnlineRetries.remove(tab.id)
        state.committedUrls.remove(tab.id)
        extensionBridge.clearTabPorts(tab.id)
        state.sessions.remove(tab.id, deadSession)
        runCatching { deadSession.close() }
        // Never spin up replacement sessions while backgrounded.
        if (state.appInForeground && state.visibleTabId == tab.id && !state.disposed) {
            state.mainHandler.post { recoverDeadForegroundTab(tab) }
        }
    }

    private fun createSessionInternal(
        tab: BrowserTabState,
        fingerprint: FingerprintConfig,
        openImmediately: Boolean,
        skipInitialLoad: Boolean = false,
    ): GeckoSession {
        state.deadSessions.remove(tab.id)
        state.lastKnownTabs[tab.id] = tab
        state.lastKnownFingerprint = fingerprint
        evictOldestLiveSessionIfNeeded(excludingTabId = tab.id)
        val session = GeckoSession(buildSessionSettings(tab, fingerprint))
        var lastDocumentUrl = tab.url
        session.navigationDelegate = delegates.buildNavigationDelegate(tab, { lastDocumentUrl }) { lastDocumentUrl = it }
        session.progressDelegate = delegates.buildProgressDelegate(tab)
        session.contentDelegate = delegates.buildContentDelegate(tab) { lastDocumentUrl }
        session.permissionDelegate = delegates.buildPermissionDelegate(tab.id, tab.incognito)
        session.selectionActionDelegate = selectionController.createDelegate(tab.incognito)
        session.promptDelegate = promptDelegate.build(tab.id)
        if (!tab.incognito) {
            session.autofillDelegate = autofillBridge.delegate
        }
        session.printDelegate = printBridge.buildDelegate { state.lastKnownTabs[tab.id]?.title.orEmpty() }
        session.mediaSessionDelegate = mediaBridge.buildDelegate(
            tabId = tab.id,
            incognito = tab.incognito,
            titleProvider = { state.lastKnownTabs[tab.id]?.title.orEmpty() },
            onFullscreenMedia = { enabled, width, height ->
                if (enabled) state.fullscreenTabs.add(tab.id) else state.fullscreenTabs.remove(tab.id)
                updateBackgroundMediaPolicy(tab.id)
                state.mainHandler.post {
                    if (enabled && state.sessions[tab.id] !== session) return@post
                    engine.onFullScreenMediaChanged?.invoke(tab.id, enabled, width, height)
                }
            },
        )
        session.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                if (state.sessions[tab.id] !== session) return
                if (state.sessionScrollY.put(tab.id, scrollY) != scrollY) {
                    state.sessionScrollChangedAtMs[tab.id] = SystemClock.uptimeMillis()
                }
            }
        }

        state.sessions[tab.id] = session
        state.sessionTouchOrder[tab.id] = ++touchClock
        extensionBridge.attachContentDelegateIfReady(tab.id, session)
        if (openImmediately) {
            session.open(runtimeProvider())
            if (!skipInitialLoad) {
                loadInitialSessionContent(tab, session)
            }
            markVisible(tab.id, session)
        }
        return session
    }

    private fun buildSessionSettings(tab: BrowserTabState, fingerprint: FingerprintConfig): GeckoSessionSettings =
        GeckoSessionSettings.Builder()
            .usePrivateMode(tab.incognito)
            .apply {
                if (!tab.incognito && tab.profileId.isNotBlank()) contextId(tab.profileId)
            }
            .userAgentMode(
                if (tab.desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE,
            )
            .viewportMode(
                if (tab.desktopMode) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                else GeckoSessionSettings.VIEWPORT_MODE_MOBILE,
            )
            .apply {
                if (!tab.desktopMode && fingerprint.customUserAgent.isNotBlank()) {
                    userAgentOverride(fingerprint.customUserAgent)
                }
            }
            .suspendMediaWhenInactive(true)
            .build()

    private fun loadInitialSessionContent(tab: BrowserTabState, session: GeckoSession) {
        val offlineFile = offlineBridge.fileForTab(tab.id)
        val offlineHtml = offlineBridge.htmlForTab(tab.id)
        val restoredState = resolveSavedSessionState(tab)
        when {
            offlineFile != null -> session.loadUri(offlineBridge.registerOfflineFileUrl(tab.id, offlineFile))
            offlineHtml != null -> runCatching { offlineBridge.registerOfflineHtmlUrl(tab.id, offlineHtml) }
                .fold(
                    onSuccess = { session.loadUri(it) },
                    onFailure = { session.load(GeckoSession.Loader().data(offlineHtml, "text/html")) },
                )
            tab.sleeping || tab.frozen -> session.setActive(false)
            restoredState != null -> {
                val restoreUrl = tab.url.takeIf { it.startsWith("http", true) }
                extensionBridge.runWhenProxyReady(tab.id, restoreUrl, tab.incognito, tab.incognitoProxyEnabled) {
                    if (state.sessions[tab.id] === session && session.isOpen) {
                        session.restoreState(restoredState)
                    }
                }
            }
            tab.url.startsWith("http", ignoreCase = true) -> loadUrl(tab.id, tab.url)
        }
    }

    private fun resolveSavedSessionState(tab: BrowserTabState): GeckoSession.SessionState? {
        val cached = state.savedSessionStates[tab.id]
        if (cached != null) return cached
        if (tab.incognito) return null
        val raw = tab.savedSessionState?.takeIf { it.isNotBlank() }
            ?: engine.loadPersistedSessionState?.invoke(tab.id)
        val parsed = raw?.let { runCatching { GeckoSession.SessionState.fromString(it) }.getOrNull() }
        if (parsed != null) state.savedSessionStates[tab.id] = parsed
        return parsed
    }

    private fun recreateUnhealthySession(tab: BrowserTabState, fingerprint: FingerprintConfig) {
        state.sessions.remove(tab.id)?.let { stale -> runCatching { stale.close() } }
        state.deadSessions.remove(tab.id)
        state.pendingLoads.remove(tab.id)
        cancelLoadWatchdog(tab.id)
        state.loadPhases.remove(tab.id)
        state.pendingOnlineRetries.remove(tab.id)
        state.committedUrls.remove(tab.id)
        extensionBridge.clearTabPorts(tab.id)
        createSessionInternal(tab, fingerprint, openImmediately = true)
        engine.onSessionRecreated?.invoke(tab.id)
    }

    private fun activateHealthySession(tabId: String, existing: GeckoSession) {
        runCatching {
            existing.setPriorityHint(GeckoSession.PRIORITY_HIGH)
            existing.setActive(true)
            existing.setFocused(true)
        }
        state.visibleTabId = tabId
        runCatching { runtimeProvider().webExtensionController.setTabActive(existing, true) }
    }

    private fun recycleSessionForRetry(tabId: String) {
        state.sessions.remove(tabId)?.let { stale -> runCatching { stale.close() } }
        state.deadSessions.remove(tabId)
        state.committedUrls.remove(tabId)
        extensionBridge.clearTabPorts(tabId)
        onBumpNetworkEpoch("recycle-session")
    }

    private fun ensureSessionForLoad(
        tabId: String,
        url: String,
        tabHint: BrowserTabState?,
        fingerprintHint: FingerprintConfig?,
    ): GeckoSession {
        val existing = state.sessions[tabId]
        if (existing != null && existing.isOpen && tabId !in state.deadSessions) {
            return existing
        }
        state.sessions.remove(tabId)?.let { stale -> runCatching { stale.close() } }
        state.deadSessions.remove(tabId)
        val targetTab = (tabHint ?: state.lastKnownTabs[tabId] ?: BrowserTabState(id = tabId, profileId = "default", url = url))
            .copy(url = url, sleeping = false, frozen = false)
        return createSessionInternal(
            tab = targetTab,
            fingerprint = fingerprintHint ?: state.lastKnownFingerprint,
            openImmediately = true,
            skipInitialLoad = true,
        ).also {
            engine.onSessionRecreated?.invoke(tabId)
        }
    }

    private fun clearTabLoadTracking(tabId: String) {
        offlineBridge.clearTab(tabId)
        state.pendingLoads.remove(tabId)
        cancelLoadWatchdog(tabId)
        state.loadPhases.remove(tabId)
        state.pendingOnlineRetries.remove(tabId)
    }

    private fun dispatchSessionLoad(
        tabId: String,
        activeSession: GeckoSession,
        url: String,
        replaceHistory: Boolean,
        bypassCache: Boolean,
        isHttp: Boolean,
        seq: Long,
    ) {
        val current = state.sessions[tabId]
        if (current != activeSession || !current.isOpen) return
        current.stop()
        current.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        current.setActive(true)
        current.setFocused(true)
        val loader = GeckoSession.Loader().uri(url)
        var flags = 0
        if (replaceHistory) flags = flags or GeckoSession.LOAD_FLAGS_REPLACE_HISTORY
        if (bypassCache) flags = flags or GeckoSession.LOAD_FLAGS_BYPASS_CACHE
        if (flags != 0) loader.flags(flags)
        if (isHttp) {
            state.loadPhases[tabId] = PageLoadPhaseState(seq = seq, url = url)
            scheduleLoadWatchdog(tabId, url)
        }
        current.load(loader)
    }

    private fun executeWatchdogTick(tabId: String, url: String, seq: Long) {
        state.loadWatchdogs.remove(tabId)
        if (state.disposed || !state.appInForeground) return
        val curPhase = state.loadPhases[tabId]
        if (curPhase == null || curPhase.seq != seq) return
        val curAttempt = state.loadRetryCounts[tabId to url] ?: 0
        when (val decision = decideWatchdogRetry(curPhase, state.isNetworkOnline, curAttempt)) {
            is AutoRetryDecision.Retry -> {
                state.loadRetryCounts[tabId to url] = decision.nextAttempt
                Log.w(SESSION_TAG, "Load watchdog triggered for $tabId ($url), attempt=${decision.nextAttempt}")
                if (decision.bumpEpoch && !decision.recycleSession) onBumpNetworkEpoch("load-watchdog")
                engine.onLoadRetryAttempt?.invoke(tabId, url, decision.nextAttempt, decision.maxAttempts, decision.reason)
                loadUrl(
                    tabId = tabId,
                    url = url,
                    replaceHistory = true,
                    bypassCache = decision.bypassCache,
                    forceRecycleSession = decision.recycleSession,
                )
            }
            is AutoRetryDecision.DeferUntilOnline -> {
                state.pendingOnlineRetries[tabId] = url
                engine.onLoadRetryAttempt?.invoke(tabId, url, 1, MAX_AUTO_LOAD_RETRIES, decision.reason)
            }
            AutoRetryDecision.None -> Unit
        }
    }

    private fun recoverDeadForegroundTab(tab: BrowserTabState) {
        if (state.disposed || !state.appInForeground || state.visibleTabId != tab.id) return
        val curTab = state.lastKnownTabs[tab.id] ?: tab
        if (state.sessions[tab.id] == null) {
            state.deadSessions.remove(tab.id)
            createSessionInternal(curTab, state.lastKnownFingerprint, openImmediately = true)
            engine.onSessionRecreated?.invoke(tab.id)
        }
    }

    private fun evictOldestLiveSessionIfNeeded(excludingTabId: String) {
        if (state.sessions.size < MAX_LIVE_SESSIONS) return
        val victimId = state.sessions.keys
            .filter { id ->
                id != excludingTabId &&
                    id != state.visibleTabId &&
                    state.lastKnownTabs[id]?.pinned != true &&
                    !shouldKeepSessionAliveForMedia(id)
            }
            .minByOrNull { id -> state.sessionTouchOrder[id] ?: 0L }
            ?: return
        clearTabLoadTracking(victimId)
        state.committedUrls.remove(victimId)
        state.lastPageBaseUrls.remove(victimId)
        state.sessionScrollY.remove(victimId)
        state.sessionScrollChangedAtMs.remove(victimId)
        extensionBridge.clearTabPorts(victimId)
        state.sessionTouchOrder.remove(victimId)
        state.sessions.remove(victimId)?.let { victim ->
            runCatching {
                if (victim.isOpen) victim.setActive(false)
                victim.close()
            }
        }
    }

    fun updateBackgroundMediaPolicy(tabId: String) = state.runOnMain {
        val session = state.sessions[tabId] ?: return@runOnMain
        val keepAlive = shouldKeepSessionAliveForMedia(tabId)
        runCatching { session.settings.suspendMediaWhenInactive = !keepAlive }
    }

    private fun shouldKeepSessionAliveForMedia(tabId: String): Boolean =
        mediaBridge.isTabMediaActive(tabId) ||
            tabId in state.fullscreenTabs ||
            (state.inPictureInPicture && state.pipTabId == tabId)

    private fun markVisible(tabId: String, session: GeckoSession) {
        state.sessionTouchOrder[tabId] = ++touchClock
        if (session.isOpen) {
            runCatching { session.setPriorityHint(GeckoSession.PRIORITY_HIGH) }
        }
        if (state.visibleTabId != tabId && session.isOpen) {
            state.visibleTabId?.let { prevId ->
                state.sessions[prevId]?.takeIf { it.isOpen }?.let { prev ->
                    if (!shouldKeepSessionAliveForMedia(prevId)) {
                        runCatching {
                            prev.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
                            prev.setActive(false)
                        }
                    }
                }
            }
            state.visibleTabId = tabId
            runCatching { runtimeProvider().webExtensionController.setTabActive(session, true) }
        }
    }
}
