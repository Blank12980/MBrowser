package app.mbrowser.engine

import android.net.Uri
import android.os.SystemClock
import app.mbrowser.R
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.BrowserTabState
import app.mbrowser.rust.RustBridge
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError
import java.util.Locale

internal fun shouldIgnoreSyntheticBlankLocation(
    targetUrl: String,
    hasCommittedUrl: Boolean,
    hasOfflineTarget: Boolean,
    pendingLoadPhase: PageLoadPhaseState?,
): Boolean {
    if (!targetUrl.equals("about:blank", ignoreCase = true)) return false
    val pendingUncommittedHttp = pendingLoadPhase != null &&
        !pendingLoadPhase.committed &&
        (pendingLoadPhase.url.startsWith("http://", ignoreCase = true) ||
            pendingLoadPhase.url.startsWith("https://", ignoreCase = true))
    return !hasCommittedUrl || hasOfflineTarget || pendingUncommittedHttp
}

/**
 * Builds and implements [GeckoSession.NavigationDelegate] including offline loopback routing,
 * dual adblock filtering, and auto-retry scheduling.
 */
internal class GeckoNavigationDelegate(
    private val engine: MBrowserGeckoEngine,
    private val state: GeckoSharedRuntimeState,
    private val extensionBridge: GeckoExtensionBridge,
    private val offlineBridge: GeckoOfflinePageBridge,
    private val sessionOps: GeckoSessionController,
) {
    fun build(
        tab: BrowserTabState,
        lastDocumentUrlRef: () -> String,
        onDocumentUrlChanged: (String) -> Unit,
    ): GeckoSession.NavigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny> {
            if (state.sessions[tab.id] !== session) return GeckoResult.fromValue(AllowOrDeny.DENY)
            val reqUri = request.uri ?: return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            return evaluateLoadRequest(tab, reqUri, request, lastDocumentUrlRef())
        }

        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            if (state.sessions[tab.id] !== session) return
            val targetUrl = url?.trim().orEmpty()
            if (targetUrl.isEmpty() || offlineBridge.isOwnOfflineUrl(targetUrl)) return
            if (isHttpOrHttpsUrl(targetUrl)) {
                state.committedUrls[tab.id] = targetUrl
                onDocumentUrlChanged(targetUrl)
                handleLocationCommitted(tab, targetUrl)
            } else if (
                shouldIgnoreSyntheticBlankLocation(
                    targetUrl = targetUrl,
                    hasCommittedUrl = state.committedUrls.containsKey(tab.id),
                    hasOfflineTarget = offlineBridge.hasOfflineTarget(tab.id),
                    pendingLoadPhase = state.loadPhases[tab.id],
                )
            ) {
                return
            } else {
                state.committedUrls[tab.id] = targetUrl
                onDocumentUrlChanged(targetUrl)
                state.lastKnownTabs[tab.id] = (state.lastKnownTabs[tab.id] ?: tab).copy(
                    url = targetUrl,
                    isConnectionSecure = false,
                )
                sessionOps.cancelLoadWatchdog(tab.id)
                state.loadPhases.remove(tab.id)
                engine.onPageNavigated?.invoke(tab.id, targetUrl, null)
                engine.onSecurityChanged?.invoke(tab.id, false, false, null)
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            if (state.sessions[tab.id] === session) {
                engine.onHistoryStateChanged?.invoke(tab.id, canGoBack, null)
            }
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            if (state.sessions[tab.id] === session) {
                engine.onHistoryStateChanged?.invoke(tab.id, null, canGoForward)
            }
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            if (state.sessions[tab.id] !== session) return null
            val child = engine.onNewTabSession?.invoke(tab.id, uri, tab.incognito) ?: return null
            return GeckoResult.fromValue(child)
        }

        override fun onLoadError(
            session: GeckoSession,
            uri: String?,
            error: WebRequestError,
        ): GeckoResult<String>? = handleNavigationError(tab, session, uri, error)
    }

    private fun evaluateLoadRequest(
        tab: BrowserTabState,
        reqUri: String,
        request: GeckoSession.NavigationDelegate.LoadRequest,
        lastDocumentUrl: String,
    ): GeckoResult<AllowOrDeny> {
        val isOfflineLoopback = offlineBridge.isOwnOfflineUrl(reqUri)
        val offlineDecision = evaluateOfflineRequest(tab, reqUri, request, isOfflineLoopback)
        if (offlineDecision != null) return offlineDecision
        if (!isHttpOrHttpsUrl(reqUri)) {
            return GeckoResult.fromValue(if (isAllowedNonHttpScheme(reqUri)) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }
        val currentTab = state.lastKnownTabs[tab.id] ?: tab
        if (isNavigationAdblocked(reqUri, lastDocumentUrl, currentTab.incognito)) return GeckoResult.fromValue(AllowOrDeny.DENY)
        return extensionBridge.awaitSafeNavigation(
            tabId = tab.id,
            url = reqUri,
            incognito = currentTab.incognito,
            privateEnabled = currentTab.incognitoProxyEnabled,
        )
    }

    private fun evaluateOfflineRequest(
        tab: BrowserTabState,
        reqUri: String,
        request: GeckoSession.NavigationDelegate.LoadRequest,
        isOfflineLoopback: Boolean,
    ): GeckoResult<AllowOrDeny>? {
        val hasOffline = offlineBridge.hasOfflineTarget(tab.id)
        val copyFile = offlineBridge.fileForTab(tab.id)
        if (hasOffline && !request.isDirectNavigation) {
            val isExternalHttp = request.hasUserGesture && !isOfflineLoopback && isHttpOrHttpsUrl(reqUri)
            if (isExternalHttp) {
                state.mainHandler.post { engine.onOfflineLink?.invoke(tab.id, reqUri) }
            }
            val localUri = offlineBridge.urlForTab(tab.id) ?: copyFile?.let { Uri.fromFile(it).toString() }
            if (localUri == null || reqUri.substringBefore('#') != localUri) {
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
        }
        return if (isOfflineLoopback) GeckoResult.fromValue(AllowOrDeny.ALLOW) else null
    }

    private fun isNavigationAdblocked(reqUri: String, lastDocumentUrl: String, incognito: Boolean): Boolean {
        val host = parseHttpHost(reqUri)
        val matchedFastHost = findMatchedFastHost(host)
        if (matchedFastHost != null) {
            if (!incognito) {
                val event = BlockedTrackerEvent(
                    id = "blk-${SystemClock.elapsedRealtimeNanos()}",
                    domain = host,
                    url = reqUri,
                    rule = "||$matchedFastHost^",
                    engine = "AdGuard",
                )
                engine.onAdsBlocked?.invoke(listOf(event), 1)
            }
            return true
        }
        if (extensionBridge.hasRustSubscriptions || extensionBridge.hasComplexCustomAdblock) {
            val decision = RustBridge.checkAdblock(reqUri, lastDocumentUrl, "document", incognito)
            if (decision.blocked) {
                if (!incognito) {
                    val event = BlockedTrackerEvent(
                        id = "blk-${SystemClock.elapsedRealtimeNanos()}",
                        domain = host,
                        url = reqUri,
                        rule = decision.matchedRule.orEmpty(),
                        engine = decision.engine,
                    )
                    engine.onAdsBlocked?.invoke(listOf(event), 1)
                }
                return true
            }
        }
        return false
    }

    private fun findMatchedFastHost(host: String): String? {
        var candidate = host.trimEnd('.')
        while (candidate.isNotEmpty()) {
            if (candidate in extensionBridge.fastBlockedHosts) return candidate
            val dot = candidate.indexOf('.')
            candidate = if (dot >= 0) candidate.substring(dot + 1) else ""
        }
        return null
    }

    private fun handleLocationCommitted(tab: BrowserTabState, url: String) {
        val committedSeq = state.sessionLoadSeq[tab.id] ?: 0L
        state.lastKnownTabs[tab.id] = (state.lastKnownTabs[tab.id] ?: tab).copy(url = url)
        if (state.sessionStartedSeq[tab.id] == committedSeq) {
            state.loadPhases[tab.id] = onDocumentCommitted(state.loadPhases[tab.id], url)
                ?: PageLoadPhaseState(seq = committedSeq, url = url, committed = true)
            sessionOps.cancelLoadWatchdog(tab.id)
            // Only a committed web document resets the budget. A recycled session can paint
            // and stop its initial blank document before the last retry reaches the proxy.
            state.loadRetryCounts.keys.removeAll { it.first == tab.id }
            state.pendingOnlineRetries.remove(tab.id)
        }
        engine.onPageNavigated?.invoke(tab.id, url, null)
        if (extensionBridge.hasRustSubscriptions || extensionBridge.hasComplexCustomAdblock) {
            state.pluginHookExecutor.execute {
                val res = RustBridge.cosmeticResourcesForUrl(url, tab.incognito)
                val siteCss = if (res.css.isNotBlank() && res.css != extensionBridge.lastGlobalCosmeticCss) res.css else ""
                if (siteCss.isNotBlank() || res.injectedScript.isNotBlank() || res.siteSelectors.isNotEmpty()) {
                    extensionBridge.dispatchCosmeticResources(
                        tabId = tab.id,
                        url = url,
                        loadSeq = committedSeq,
                        css = siteCss,
                        script = res.injectedScript,
                        siteSelectors = res.siteSelectors,
                    )
                }
            }
        }
    }

    private fun handleNavigationError(
        tab: BrowserTabState,
        session: GeckoSession,
        uri: String?,
        error: WebRequestError,
    ): GeckoResult<String>? {
        if (state.sessions[tab.id] !== session) return GeckoResult.fromValue(null)
        sessionOps.cancelLoadWatchdog(tab.id)
        state.loadPhases.remove(tab.id)
        val isHttp = uri?.startsWith("http", ignoreCase = true) == true && !offlineBridge.isOwnOfflineUrl(uri)
        val curAttempt = if (uri != null) state.loadRetryCounts[tab.id to uri] ?: 0 else 0
        val retryDecision = decideLoadErrorRetry(
            errorCode = error.code,
            errorCategory = error.category,
            isHttp = isHttp,
            appInForeground = state.appInForeground,
            isNetworkOnline = state.isNetworkOnline,
            currentAttempt = curAttempt,
        )
        if (uri != null && retryDecision !is AutoRetryDecision.None) {
            applyLoadRetryDecision(tab, session, uri, retryDecision)
            return GeckoResult.fromValue(null)
        }
        if (isHttp) {
            val isProxy = error.category == WebRequestError.ERROR_CATEGORY_PROXY
            engine.onLoadError?.invoke(tab.id, uri, formatLoadErrorMessage(error, isProxy), isProxy)
        }
        return GeckoResult.fromValue(null)
    }

    private fun applyLoadRetryDecision(
        tab: BrowserTabState,
        session: GeckoSession,
        uri: String,
        retryDecision: AutoRetryDecision,
    ) {
        when (retryDecision) {
            is AutoRetryDecision.Retry -> {
                state.loadRetryCounts[tab.id to uri] = retryDecision.nextAttempt
                val retrySeq = state.sessionLoadSeq[tab.id]
                state.mainHandler.postDelayed({
                    if (state.disposed || state.sessions[tab.id] !== session) return@postDelayed
                    if (state.sessionLoadSeq[tab.id] != retrySeq || state.loadRetryCounts[tab.id to uri] != retryDecision.nextAttempt) {
                        return@postDelayed
                    }
                    if (!state.isNetworkOnline) {
                        state.pendingOnlineRetries[tab.id] = uri
                        engine.onLoadError?.invoke(
                            tab.id,
                            uri,
                            appStr(
                                R.string.nav_error_no_network,
                                "No network connection. The page will load automatically once connection is restored.",
                            ),
                            false,
                        )
                        return@postDelayed
                    }
                    if (retryDecision.bumpEpoch && !retryDecision.recycleSession) {
                        engine.bumpNetworkEpoch("auto-retry-${retryDecision.nextAttempt}")
                    }
                    engine.onLoadRetryAttempt?.invoke(
                        tab.id, uri, retryDecision.nextAttempt, retryDecision.maxAttempts, retryDecision.reason,
                    )
                    engine.loadUrl(
                        tabId = tab.id,
                        url = uri,
                        replaceHistory = true,
                        bypassCache = retryDecision.bypassCache,
                        forceRecycleSession = retryDecision.recycleSession,
                    )
                }, retryDecision.delayMs)
            }
            is AutoRetryDecision.DeferUntilOnline -> {
                state.pendingOnlineRetries[tab.id] = uri
                engine.onLoadError?.invoke(
                    tab.id,
                    uri,
                    appStr(
                        R.string.nav_error_no_network,
                        "No network connection. The page will load automatically once connection is restored.",
                    ),
                    false,
                )
            }
            AutoRetryDecision.None -> Unit
        }
    }

    private fun isHttpOrHttpsUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun isAllowedNonHttpScheme(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower == "about:blank" ||
            lower == "about:srcdoc" ||
            lower.startsWith("blob:") ||
            lower.startsWith("moz-extension:")
    }

    private fun formatLoadErrorMessage(error: WebRequestError, isProxy: Boolean): String = when {
        isProxy -> appStr(
            R.string.nav_error_proxy,
            "Proxy is unavailable or refused the connection (%1\$d)",
            error.code,
        )
        error.code == WebRequestError.ERROR_SECURITY_BAD_CERT ||
            error.code == WebRequestError.ERROR_BAD_HSTS_CERT -> appStr(
            R.string.nav_error_bad_cert,
            "Site certificate is invalid or untrusted (%1\$d). Insecure fallback to HTTP is blocked.",
            error.code,
        )
        error.category == WebRequestError.ERROR_CATEGORY_SECURITY ||
            error.code == WebRequestError.ERROR_SECURITY_SSL ||
            error.code == WebRequestError.ERROR_HTTPS_ONLY -> appStr(
            R.string.nav_error_tls,
            "Could not establish a secure TLS connection (%1\$d)",
            error.code,
        )
        error.category == WebRequestError.ERROR_CATEGORY_NETWORK -> appStr(
            R.string.nav_error_network,
            "Network error while loading page (%1\$d)",
            error.code,
        )
        else -> appStr(R.string.nav_error_generic, "Could not open page (%1\$d)", error.code)
    }
}
