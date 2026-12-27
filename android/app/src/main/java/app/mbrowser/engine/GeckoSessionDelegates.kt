package app.mbrowser.engine

import android.os.SystemClock
import android.util.Log
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.SlowScriptResponse
import org.mozilla.geckoview.WebResponse
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val DELEGATE_TAG = "MBrowserGecko"
private const val CONTEXT_EVENT_DEDUP_WINDOW_MS = 500L
private const val CONTEXT_IMAGE_DELAY_MS = 180L
private const val CONTEXT_LINK_DELAY_MS = 160L
private const val COMPLETE_PROGRESS = 100
private val UNSAFE_DISP_CHARS = Regex("""[\r\n\u0000]""")

internal fun parseContentDispositionFilename(header: String?): String? {
    if (header.isNullOrBlank()) return null
    val params = splitContentDispositionParams(header)
    var fallback: String? = null
    for (param in params) {
        val eq = param.indexOf('=')
        if (eq <= 0) continue
        val key = param.substring(0, eq).trim().lowercase(Locale.ROOT)
        val rawVal = param.substring(eq + 1).trim()
        if (key == "filename*") {
            decodeRfc5987Value(rawVal)?.let { return it }
        } else if (key == "filename" && fallback == null) {
            fallback = unquoteDispositionValue(rawVal)
        }
    }
    return fallback
}

private fun splitContentDispositionParams(header: String): List<String> {
    val parts = mutableListOf<String>()
    val cur = StringBuilder()
    var inQuotes = false
    var escaped = false
    for (ch in header) {
        when {
            escaped -> {
                cur.append(ch)
                escaped = false
            }
            ch == '\\' && inQuotes -> {
                cur.append(ch)
                escaped = true
            }
            ch == '"' -> {
                inQuotes = !inQuotes
                cur.append(ch)
            }
            ch == ';' && !inQuotes -> {
                parts += cur.toString()
                cur.setLength(0)
            }
            else -> cur.append(ch)
        }
    }
    if (cur.isNotEmpty()) parts += cur.toString()
    return parts
}

private fun decodeRfc5987Value(raw: String): String? {
    val value = unquoteDispositionValue(raw) ?: return null
    val firstQuote = value.indexOf('\'')
    val secondQuote = if (firstQuote >= 0) value.indexOf('\'', firstQuote + 1) else -1
    if (firstQuote <= 0 || secondQuote < 0) return null
    val charsetName = value.substring(0, firstQuote).trim().uppercase(Locale.ROOT)
    val charset = if (charsetName == "UTF-8" || charsetName == "ISO-8859-1") charsetName else return null
    val encoded = value.substring(secondQuote + 1)
    return runCatching { URLDecoder.decode(encoded.replace("+", "%2B"), charset) }
        .getOrNull()
        ?.replace(UNSAFE_DISP_CHARS, "")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

private fun unquoteDispositionValue(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val unquoted = if (trimmed.length >= 2 && trimmed.first() == '"' && trimmed.last() == '"') {
        buildString {
            var i = 1
            while (i < trimmed.length - 1) {
                val c = trimmed[i]
                if (c == '\\' && i + 1 < trimmed.length - 1) {
                    append(trimmed[i + 1])
                    i += 2
                } else {
                    append(c)
                    i += 1
                }
            }
        }
    } else {
        trimmed
    }
    return unquoted.replace(UNSAFE_DISP_CHARS, "").trim().takeIf { it.isNotEmpty() }
}

internal fun headerIgnoreCase(headers: Map<String, String>, name: String): String? =
    headers[name] ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

internal fun resolveExternalContentLength(headers: Map<String, String>): Long {
    val encoding = headerIgnoreCase(headers, "Content-Encoding")?.trim()
    if (!encoding.isNullOrEmpty() && !encoding.equals("identity", ignoreCase = true)) {
        return -1L
    }
    val rawLen = headerIgnoreCase(headers, "Content-Length")?.trim() ?: return -1L
    return rawLen.toLongOrNull()?.takeIf { it >= 0L } ?: -1L
}

/**
 * Coordinates GeckoView Navigation, Progress, Content, and Permission delegates per session.
 */
internal class GeckoSessionDelegates(
    private val engine: MBrowserGeckoEngine,
    private val state: GeckoSharedRuntimeState,
    private val extensionBridge: GeckoExtensionBridge,
    offlineBridge: GeckoOfflinePageBridge,
    private val sessionOps: GeckoSessionController,
) {
    private val navigationDelegate = GeckoNavigationDelegate(
        engine = engine,
        state = state,
        extensionBridge = extensionBridge,
        offlineBridge = offlineBridge,
        sessionOps = sessionOps,
    )
    private val offlineTargetBridge = offlineBridge

    fun buildNavigationDelegate(
        tab: BrowserTabState,
        lastDocumentUrlRef: () -> String,
        onDocumentUrlChanged: (String) -> Unit,
    ): GeckoSession.NavigationDelegate =
        navigationDelegate.build(tab, lastDocumentUrlRef, onDocumentUrlChanged)

    fun buildProgressDelegate(tab: BrowserTabState): GeckoSession.ProgressDelegate =
        object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (state.sessions[tab.id] === session) handlePageStart(tab, url)
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (state.sessions[tab.id] === session) handlePageStop(tab, session, success)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                if (state.sessions[tab.id] !== session) return
                val (nextPhase, action) = onNavigationProgress(state.loadPhases[tab.id], progress)
                if (nextPhase != null) state.loadPhases[tab.id] = nextPhase
                when (action) {
                    WatchdogAction.CANCEL -> sessionOps.cancelLoadWatchdog(tab.id)
                    WatchdogAction.RESCHEDULE -> {
                        if (state.loadWatchdogs.containsKey(tab.id) && nextPhase != null) {
                            sessionOps.scheduleLoadWatchdog(tab.id, nextPhase.url)
                        }
                    }
                    WatchdogAction.KEEP -> Unit
                }
                engine.onProgressChanged?.invoke(tab.id, progress)
            }

            override fun onSecurityChange(
                session: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
            ) {
                if (state.sessions[tab.id] !== session) return
                if (offlineTargetBridge.hasOfflineTarget(tab.id)) return
                engine.onSecurityChanged?.invoke(tab.id, securityInfo.isSecure, securityInfo.isException, securityInfo.host)
            }

            override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
                if (state.sessions[tab.id] !== session) return
                // Keep in-memory state for all tabs, but persist to disk ONLY for non-incognito tabs.
                state.savedSessionStates[tab.id] = sessionState
                if (!tab.incognito) {
                    engine.onSessionStateSaved?.invoke(tab.id, sessionState.toString())
                }
            }
        }

    fun buildContentDelegate(
        tab: BrowserTabState,
        lastDocumentUrlRef: () -> String,
    ): GeckoSession.ContentDelegate = object : GeckoSession.ContentDelegate {
        private var slowScriptTracker: SlowScriptTracker? = null

        override fun onCloseRequest(session: GeckoSession) {
            if (state.sessions[tab.id] !== session) return
            state.mainHandler.post {
                if (state.sessions[tab.id] === session) engine.onCloseTabRequested?.invoke(tab.id)
            }
        }

        override fun onKill(session: GeckoSession) = sessionOps.handleSessionDeath(tab, session, "onKill")

        override fun onCrash(session: GeckoSession) = sessionOps.handleSessionDeath(tab, session, "onCrash")

        override fun onSlowScript(session: GeckoSession, scriptFileName: String): GeckoResult<SlowScriptResponse> {
            if (state.sessions[tab.id] !== session) return GeckoResult.fromValue(SlowScriptResponse.STOP)
            val (nextTracker, shouldStop) = nextSlowScriptDecision(slowScriptTracker, SystemClock.elapsedRealtime())
            slowScriptTracker = nextTracker
            return if (shouldStop) {
                Log.w(DELEGATE_TAG, "Stopping slow script in ${tab.id}: $scriptFileName")
                GeckoResult.fromValue(SlowScriptResponse.STOP)
            } else {
                Log.w(DELEGATE_TAG, "Allowing slow script to continue in ${tab.id} (${nextTracker.hits}): $scriptFileName")
                GeckoResult.fromValue(SlowScriptResponse.CONTINUE)
            }
        }

        override fun onFirstContentfulPaint(session: GeckoSession) {
            if (state.sessions[tab.id] !== session) return
            val curSeq = state.sessionLoadSeq[tab.id] ?: 0L
            state.loadPhases[tab.id] = onContentVisiblyRendered(state.loadPhases[tab.id])
                ?: PageLoadPhaseState(seq = curSeq, url = lastDocumentUrlRef(), committed = true, painted = true)
            sessionOps.cancelLoadWatchdog(tab.id)
            state.pendingOnlineRetries.remove(tab.id)
            engine.onFirstPaint?.invoke(tab.id)
        }

        override fun onTitleChange(session: GeckoSession, title: String?) {
            if (state.sessions[tab.id] !== session) return
            if (!title.isNullOrBlank()) {
                engine.onPageNavigated?.invoke(tab.id, "", title)
            }
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            if (state.sessions[tab.id] !== session) return
            if (fullScreen) {
                state.fullscreenTabs.add(tab.id)
            } else {
                state.fullscreenTabs.remove(tab.id)
            }
            sessionOps.updateBackgroundMediaPolicy(tab.id)
            state.mainHandler.post {
                if (fullScreen && state.sessions[tab.id] !== session) return@post
                engine.onFullScreenChanged?.invoke(tab.id, fullScreen)
            }
        }

        override fun onContextMenu(
            session: GeckoSession,
            screenX: Int,
            screenY: Int,
            element: GeckoSession.ContentDelegate.ContextElement,
        ) {
            if (state.sessions[tab.id] !== session) return
            dispatchContextMenuElement(tab, element)
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            if (state.sessions[tab.id] !== session) {
                runCatching { response.body?.close() }
                return
            }
            engine.onPageLoadCancelled?.invoke(tab.id)
            val uri = response.uri
            if (uri.isNullOrBlank()) {
                runCatching { response.body?.close() }
                return
            }
            val disp = headerIgnoreCase(response.headers, "Content-Disposition")
            val filename = parseContentDispositionFilename(disp)
            val len = resolveExternalContentLength(response.headers)
            val handler = engine.onExternalDownload
            if (handler != null) {
                handler.invoke(
                    MBrowserGeckoEngine.ExternalDownloadRequest(
                        tabId = tab.id,
                        url = uri,
                        filenameHint = filename,
                        body = response.body,
                        contentLength = len,
                    ),
                )
            } else {
                runCatching { response.body?.close() }
            }
        }
    }

    fun buildPermissionDelegate(tabId: String = "", incognito: Boolean = false): GeckoSession.PermissionDelegate =
        object : GeckoSession.PermissionDelegate {
            private fun isLiveVisible(session: GeckoSession): Boolean {
                if (tabId.isEmpty()) return true
                return state.sessions[tabId] === session && (state.visibleTabId == null || state.visibleTabId == tabId)
            }

            override fun onAndroidPermissionsRequest(
                session: GeckoSession,
                permissions: Array<out String>?,
                callback: GeckoSession.PermissionDelegate.Callback,
            ) {
                val handler = engine.onRequestAndroidPermissions
                if (permissions == null || handler == null || !isLiveVisible(session)) {
                    callback.reject()
                } else {
                    handler(permissions.map { it }.toTypedArray(), callback)
                }
            }

            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission,
            ): GeckoResult<Int> {
                if (!isLiveVisible(session)) {
                    return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                }
                return resolveContentPermission(tabId, session, perm, incognito)
            }

            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback,
            ) {
                if (!isLiveVisible(session)) {
                    callback.reject()
                    return
                }
                resolveMediaPermission(tabId, session, uri, video, audio, callback, incognito)
            }
        }

    private fun handlePageStart(tab: BrowserTabState, url: String) {
        val curSeq = state.sessionLoadSeq[tab.id] ?: 0L
        val prevStarted = state.sessionStartedSeq[tab.id] ?: -1L
        val activeSeq = if (prevStarted == curSeq) curSeq + 1L else curSeq
        state.sessionLoadSeq[tab.id] = activeSeq
        state.sessionStartedSeq[tab.id] = activeSeq
        state.pendingOnlineRetries.remove(tab.id)
        val baseUrl = url.substringBefore('#')
        val previousBase = state.lastPageBaseUrls.put(tab.id, baseUrl)
        if (previousBase != baseUrl) {
            extensionBridge.onPageStartCleanup(tab.id)
            state.mainHandler.post { engine.onWebPromptDismissedByTab?.invoke(tab.id) }
        }
        engine.onPdfPageDetected?.invoke(tab.id, false)
        state.scrollYReset(tab.id)
        if (url.startsWith("http", ignoreCase = true) && !offlineTargetBridge.isOwnOfflineUrl(url)) {
            state.loadPhases[tab.id] = PageLoadPhaseState(seq = activeSeq, url = url)
            sessionOps.scheduleLoadWatchdog(tab.id, url)
            engine.onPageStarted?.invoke(tab.id, url)
        }
    }

    private fun handlePageStop(tab: BrowserTabState, session: GeckoSession, success: Boolean) {
        sessionOps.cancelLoadWatchdog(tab.id)
        state.loadPhases.remove(tab.id)
        val curSeq = state.sessionLoadSeq[tab.id] ?: 0L
        val startedSeq = state.sessionStartedSeq[tab.id] ?: 0L
        if (success) {
            state.pendingOnlineRetries.remove(tab.id)
            engine.onPageLoaded?.invoke(tab.id)
            engine.onProgressChanged?.invoke(tab.id, COMPLETE_PROGRESS)
            runCatching {
                session.isPdfJs().accept(
                    { isPdf -> state.mainHandler.post { engine.onPdfPageDetected?.invoke(tab.id, isPdf == true) } },
                    { _ -> state.mainHandler.post { engine.onPdfPageDetected?.invoke(tab.id, false) } },
                )
            }
        } else if (startedSeq == curSeq) {
            val committedUrl = state.committedUrls[tab.id]?.takeIf { it.isNotBlank() }
            if (committedUrl != null && !offlineTargetBridge.isOwnOfflineUrl(committedUrl)) {
                engine.onPageNavigated?.invoke(tab.id, committedUrl, null)
            }
            engine.onPageLoadCancelled?.invoke(tab.id)
            engine.onProgressChanged?.invoke(tab.id, COMPLETE_PROGRESS)
        }
    }

    private fun dispatchContextMenuElement(
        tab: BrowserTabState,
        element: GeckoSession.ContentDelegate.ContextElement,
    ) {
        val src = element.srcUri
        val linkUri = element.linkUri?.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        }
        when (element.type) {
            GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE -> if (src != null) {
                postDelayedContextEvent(tab.id, src, CONTEXT_IMAGE_DELAY_MS, { extensionBridge.lastContentContextImage }) {
                    engine.onLongPressImage?.invoke(
                        tab.id,
                        PointImageContextState(imageId = "", imageUrl = src, alt = element.altText.orEmpty(), linkUrl = linkUri),
                    )
                }
            }
            GeckoSession.ContentDelegate.ContextElement.TYPE_AUDIO,
            GeckoSession.ContentDelegate.ContextElement.TYPE_VIDEO -> if (src != null) {
                postDelayedContextEvent(tab.id, src, CONTEXT_IMAGE_DELAY_MS, { extensionBridge.lastContentContextAudio }) {
                    engine.onLongPressAudio?.invoke(
                        src,
                        element.title ?: appStr(R.string.context_audio_on_page, "Audio on page"),
                        "",
                    )
                }
            }
            else -> if (linkUri != null) {
                postDelayedContextEvent(tab.id, linkUri, CONTEXT_LINK_DELAY_MS, { extensionBridge.lastContentContextLink }) {
                    engine.onLongPressLink?.invoke(
                        tab.id,
                        PointLinkContextState(url = linkUri, title = element.title.orEmpty(), text = element.linkText.orEmpty()),
                    )
                }
            }
        }
    }

    private fun postDelayedContextEvent(
        tabId: String,
        uri: String,
        delayMs: Long,
        recentProvider: () -> RecentImageContext?,
        onEmit: () -> Unit,
    ) {
        val eventTime = SystemClock.elapsedRealtime()
        state.mainHandler.postDelayed({
            if (state.visibleTabId != tabId) return@postDelayed
            val recent = recentProvider()
            if (recent?.tabId == tabId && recent.uri == uri && recent.time >= eventTime - CONTEXT_EVENT_DEDUP_WINDOW_MS) {
                return@postDelayed
            }
            onEmit()
        }, delayMs)
    }

    private fun resolveContentPermission(
        tabId: String,
        session: GeckoSession,
        perm: GeckoSession.PermissionDelegate.ContentPermission,
        incognito: Boolean,
    ): GeckoResult<Int> {
        val host = parseHttpHost(perm.uri)
        val originKey = parseHttpOriginKey(perm.uri).ifBlank { host }
        val policy = lookupSitePermission(
            perms = if (incognito) state.incognitoSitePermissions else state.latestSitePermissions,
            url = perm.uri,
        )
        val explicitDecision = when (perm.permission) {
            GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> policy?.geolocation
            GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> policy?.notifications
            else -> false
        }
        val immediate = when (explicitDecision) {
            true -> GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
            false -> GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
            null -> null
        }
        val handler = engine.onContentPermissionRequest
        if (immediate != null || handler == null) {
            return GeckoResult.fromValue(immediate ?: GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
        }
        val result = GeckoResult<Int>()
        val decided = AtomicBoolean(false)
        val (title, detail) = contentPermissionText(perm.permission, originKey.ifBlank { perm.uri })
        state.mainHandler.post {
            if (tabId.isNotEmpty() && (state.sessions[tabId] !== session || state.visibleTabId != tabId)) {
                if (decided.compareAndSet(false, true)) {
                    result.complete(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY)
                }
                return@post
            }
            handler(
                MBrowserGeckoEngine.ContentPermissionRequest(
                    id = "perm-${UUID.randomUUID()}",
                    host = host.ifBlank { perm.uri },
                    permissionType = perm.permission,
                    title = title,
                    detail = detail,
                    originKey = originKey,
                    isIncognito = incognito,
                    onDecision = { allowed ->
                        if (decided.compareAndSet(false, true)) {
                            state.runOnMain {
                                result.complete(
                                    if (allowed) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                                    else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
                                )
                            }
                        }
                    },
                ),
            )
        }
        return result
    }

    private fun resolveMediaPermission(
        tabId: String,
        session: GeckoSession,
        uri: String,
        video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
        callback: GeckoSession.PermissionDelegate.MediaCallback,
        incognito: Boolean,
    ) {
        val host = parseHttpHost(uri)
        val originKey = parseHttpOriginKey(uri).ifBlank { host }
        val policy = lookupSitePermission(
            perms = if (incognito) state.incognitoSitePermissions else state.latestSitePermissions,
            url = uri,
        )
        val videoSource = video?.firstOrNull {
            it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_CAMERA
        } ?: video?.firstOrNull()
        val audioSource = audio?.firstOrNull()
        val needsVideo = videoSource != null
        val needsAudio = audioSource != null
        val handler = engine.onMediaPermissionRequest
        val explicitlyDenied = (needsVideo && policy?.camera == false) || (needsAudio && policy?.microphone == false)
        val alreadyAllowed = (!needsVideo || policy?.camera == true) && (!needsAudio || policy?.microphone == true)
        when {
            (!needsVideo && !needsAudio) || explicitlyDenied -> callback.reject()
            alreadyAllowed -> callback.grant(videoSource, audioSource)
            handler == null -> callback.reject()
            else -> emitMediaPermissionPrompt(
                MediaPromptParams(tabId, session, uri, host, originKey, incognito, needsVideo, needsAudio, videoSource, audioSource),
                handler,
                callback,
            )
        }
    }

    private data class MediaPromptParams(
        val tabId: String,
        val session: GeckoSession,
        val uri: String,
        val host: String,
        val originKey: String,
        val incognito: Boolean,
        val needsVideo: Boolean,
        val needsAudio: Boolean,
        val videoSource: GeckoSession.PermissionDelegate.MediaSource?,
        val audioSource: GeckoSession.PermissionDelegate.MediaSource?,
    )

    private fun emitMediaPermissionPrompt(
        params: MediaPromptParams,
        handler: (MBrowserGeckoEngine.MediaPermissionRequest) -> Unit,
        callback: GeckoSession.PermissionDelegate.MediaCallback,
    ) {
        val decided = AtomicBoolean(false)
        state.mainHandler.post {
            if (params.tabId.isNotEmpty() && (state.sessions[params.tabId] !== params.session || state.visibleTabId != params.tabId)) {
                if (decided.compareAndSet(false, true)) callback.reject()
                return@post
            }
            handler(
                MBrowserGeckoEngine.MediaPermissionRequest(
                    id = "media-${UUID.randomUUID()}",
                    host = params.originKey.ifBlank { params.host.ifBlank { params.uri } },
                    requestsCamera = params.needsVideo,
                    requestsMicrophone = params.needsAudio,
                    originKey = params.originKey,
                    isIncognito = params.incognito,
                    onDecision = { allowed ->
                        if (decided.compareAndSet(false, true)) {
                            state.runOnMain {
                                if (allowed) callback.grant(params.videoSource, params.audioSource) else callback.reject()
                            }
                        }
                    },
                ),
            )
        }
    }
}

private fun contentPermissionText(permission: Int, displayTarget: String): Pair<String, String> =
    when (permission) {
        GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION ->
            appStr(R.string.perm_geolocation_title, "Location access") to appStr(
                R.string.perm_geolocation_detail,
                "Site %1\$s is requesting your location",
                displayTarget,
            )
        else ->
            appStr(R.string.perm_notifications_title, "Site notifications") to appStr(
                R.string.perm_notifications_detail,
                "Site %1\$s is requesting permission to send notifications",
                displayTarget,
            )
    }
