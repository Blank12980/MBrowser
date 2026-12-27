package app.mbrowser.engine

import android.os.SystemClock
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private const val MAX_ADBLOCK_BATCH_EVENTS = 80
private const val MAX_OBSERVED_IMAGES = 40
private const val MAX_DISCOVERED_ITEMS = 60
private const val MAX_SCROLL_PCT = 100
private const val MAX_IMAGE_DOC_PORTS = 128

/**
 * Dispatches inbound messages from `mbrowser_ext` background and content ports.
 */
internal class GeckoExtensionMessageHandler(
    private val engine: MBrowserGeckoEngine,
    private val state: GeckoSharedRuntimeState,
    private val imageDocumentPorts: ConcurrentHashMap<Pair<String, String>, WebExtension.Port>,
    private val completeTabCommand: (String, JSONObject, WebExtension.Port?) -> Unit,
    private val onConfigAppliedRevision: (Int) -> Unit,
    private val cancelLoadWatchdog: (String) -> Unit,
    private val postNativeMessage: (JSONObject) -> Unit = {},
) {
    @Volatile
    var lastContentContextImage: RecentImageContext? = null
        private set

    @Volatile
    var lastContentContextLink: RecentImageContext? = null
        private set

    @Volatile
    var lastContentContextAudio: RecentImageContext? = null
        private set

    fun handle(
        message: Any,
        tabId: String? = null,
        contentPort: WebExtension.Port? = null,
    ) {
        val json = message as? JSONObject ?: return
        val isBackground = tabId == null && contentPort == null
        when (val type = json.optString("type")) {
            "configApplied" -> if (isBackground) onConfigAppliedRevision(json.optInt("revision", -1))
            "adBlockedBatch" -> if (isBackground) handleAdBlockedBatch(json)
            "checkAdblock" -> if (isBackground) handleCheckAdblock(json)
            "pluginBeforeRequest" -> if (isBackground) handlePluginBeforeRequest(json)
            "pluginResponseHeaders" -> if (isBackground) handlePluginResponseHeaders(json)
            "tabCommandResult" -> handleTabCommandResult(json, contentPort)
            "contextImage", "contextLink", "contextAudio" ->
                handleContextMessage(type, json, tabId, contentPort)
            "pageImagesObserved", "lookupCachedImages", "pageImagesDiscovered", "pageTextDiscovered" ->
                if (contentPort != null) handleDiscoveryMessage(type, json, tabId)
            "credentialsSubmitted", "offlineScroll", "archiveProgress", "pageScroll", "pageContentVisible" ->
                if (contentPort?.sender?.isTopLevel == true) handleTabStateMessage(type, json, tabId)
        }
    }

    private fun handleCheckAdblock(json: JSONObject) {
        val requestId = json.optString("requestId")
        val url = json.optString("url")
        val sourceUrl = json.optString("sourceUrl")
        val resourceType = json.optString("resourceType", "other")
        val incognito = json.optBoolean("incognito", false)
        if (requestId.isBlank() || url.isBlank()) return
        state.pluginHookExecutor.execute {
            val decision = app.mbrowser.rust.RustBridge.checkAdblock(url, sourceUrl, resourceType, incognito)
            val reply = JSONObject().apply {
                put("type", "checkAdblockResult")
                put("requestId", requestId)
                put("blocked", decision.blocked)
                put("engine", decision.engine)
                put("rule", decision.matchedRule.orEmpty())
            }
            postNativeMessage(reply)
        }
    }

    private fun handlePluginBeforeRequest(json: JSONObject) {
        val requestId = json.optString("requestId")
        val url = json.optString("url")
        if (requestId.isBlank() || url.isBlank()) return
        state.pluginHookExecutor.execute {
            val payload = JSONObject()
                .put("url", url)
                .put("sourceUrl", json.optString("sourceUrl"))
                .put("method", json.optString("method", "GET"))
                .put("resourceType", json.optString("resourceType", "other"))
                .put("tabId", json.optString("tabId"))
                .put("isIncognito", json.optBoolean("incognito", false))
                .toString()
            val raw = app.mbrowser.rust.RustPluginBridge.dispatchHook("before_request", payload)
            val decision = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            postNativeMessage(
                JSONObject()
                    .put("type", "pluginBeforeRequestResult")
                    .put("requestId", requestId)
                    .put("decision", decision),
            )
        }
    }

    private fun handlePluginResponseHeaders(json: JSONObject) {
        val requestId = json.optString("requestId")
        val url = json.optString("url")
        if (requestId.isBlank() || url.isBlank()) return
        state.pluginHookExecutor.execute {
            val payload = JSONObject()
                .put("url", url)
                .put("statusCode", json.optInt("statusCode", 200))
                .put("resourceType", json.optString("resourceType", "other"))
                .put("isIncognito", json.optBoolean("incognito", false))
                .put("headers", json.optJSONObject("headers") ?: JSONObject())
                .toString()
            val raw = app.mbrowser.rust.RustPluginBridge.dispatchHook("response_headers", payload)
            val decision = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            postNativeMessage(
                JSONObject()
                    .put("type", "pluginResponseHeadersResult")
                    .put("requestId", requestId)
                    .put("decision", decision),
            )
        }
    }

    private fun handleAdBlockedBatch(json: JSONObject) {
        if (json.optBoolean("incognito", false)) return
        if (json.has("tabId")) {
            val batchTab = state.lastKnownTabs[json.optString("tabId")]
            if (batchTab == null || batchTab.incognito) return
        }
        val events = json.optJSONArray("events") ?: return
        val salt = SystemClock.elapsedRealtimeNanos()
        var droppedIncognito = 0
        val blocked = (0 until minOf(events.length(), MAX_ADBLOCK_BATCH_EVENTS)).mapNotNull { index ->
            val event = events.optJSONObject(index)
            if (event == null) {
                null
            } else if (isIncognitoAdEvent(event)) {
                droppedIncognito++
                null
            } else {
                BlockedTrackerEvent(
                    id = "blk-$salt-$index",
                    domain = event.optString("domain"),
                    url = event.optString("url"),
                    rule = event.optString("rule"),
                    engine = event.optString("engine", "AdGuard"),
                    timestampMs = event.optLong("timestampMs", System.currentTimeMillis()),
                )
            }
        }
        if (blocked.isEmpty()) return
        val reportedCount = if (droppedIncognito > 0) {
            blocked.size
        } else {
            json.optInt("count", blocked.size).coerceAtLeast(blocked.size)
        }
        engine.onAdsBlocked?.invoke(blocked, reportedCount)
    }

    private fun isIncognitoAdEvent(event: JSONObject): Boolean =
        event.optBoolean("incognito", false) ||
            (event.has("tabId") && state.lastKnownTabs[event.optString("tabId")]?.incognito != false)

    private fun handleTabCommandResult(json: JSONObject, contentPort: WebExtension.Port?) {
        if (contentPort == null) return
        val reqId = json.optString("requestId")
        if (reqId.isNotBlank()) {
            val data = json.optJSONObject("data") ?: JSONObject()
            completeTabCommand(reqId, data, contentPort)
        }
    }

    private fun handleContextMessage(
        type: String,
        json: JSONObject,
        tabId: String?,
        contentPort: WebExtension.Port?,
    ) {
        if (tabId == null || tabId != state.visibleTabId || contentPort == null) return
        when (type) {
            "contextImage" -> handleContextImage(json, tabId, contentPort)
            "contextLink" -> {
                if (!contentPort.sender.isTopLevel) return
                val url = json.optString("url")
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return
                lastContentContextLink = RecentImageContext(tabId, url, SystemClock.elapsedRealtime())
                engine.onLongPressLink?.invoke(
                    tabId,
                    PointLinkContextState(url = url, title = json.optString("title"), text = json.optString("text")),
                )
            }
            "contextAudio" -> {
                val audioUrl = json.optString("audioUrl")
                if (!isAllowedMediaUrl(audioUrl)) return
                lastContentContextAudio = RecentImageContext(tabId, audioUrl, SystemClock.elapsedRealtime())
                val documentId = json.optString("documentId")
                if (documentId.isNotBlank()) putBoundedImageDocumentPort(tabId, documentId, contentPort)
                engine.onLongPressAudio?.invoke(audioUrl, json.optString("title", "Audio"), documentId)
            }
        }
    }

    private fun handleContextImage(json: JSONObject, tabId: String, contentPort: WebExtension.Port?) {
        if (contentPort == null) return
        val id = json.optString("imageId")
        val url = json.optString("imageUrl")
        val documentId = json.optString("documentId")
        if (id.isBlank() || !isAllowedImageUrl(url) || documentId.isBlank()) return
        val docUrl = json.optString("documentUrl").takeIf(::isHttpOrHttpsUrl)
        putBoundedImageDocumentPort(tabId, documentId, contentPort)
        lastContentContextImage = RecentImageContext(
            tabId,
            json.optString("displayedUrl").takeIf(::isAllowedImageUrl) ?: url,
            SystemClock.elapsedRealtime(),
        )
        engine.onLongPressImage?.invoke(
            tabId,
            PointImageContextState(
                imageId = id,
                imageUrl = url,
                documentId = documentId,
                documentUrl = docUrl,
                alt = json.optString("alt"),
                hasCachedTranslation = json.optBoolean("hasCachedTranslation"),
                showingTranslated = json.optBoolean("showingTranslated"),
                isCachedLocally = json.optBoolean("usingCachedImage"),
                linkUrl = json.optString("linkUrl").takeIf(::isHttpOrHttpsUrl),
            ),
        )
    }

    private fun handleDiscoveryMessage(type: String, json: JSONObject, tabId: String?) {
        if (tabId == null) return
        val docId = json.optString("documentId")
        val docUrl = json.optString("documentUrl")
        if (docId.isBlank() || !isHttpOrHttpsUrl(docUrl)) return
        when (type) {
            "pageImagesObserved", "lookupCachedImages" -> dispatchObservedImages(type, json, tabId, docId, docUrl)
            "pageImagesDiscovered", "pageTextDiscovered" -> dispatchDiscoveredBlocks(type, json, tabId, docId, docUrl)
        }
    }

    private fun dispatchObservedImages(
        type: String,
        json: JSONObject,
        tabId: String,
        docId: String,
        docUrl: String,
    ) {
        val arr = json.optJSONArray("images") ?: return
        val list = buildList {
            for (i in 0 until minOf(arr.length(), MAX_OBSERVED_IMAGES)) {
                val item = arr.optJSONObject(i) ?: continue
                val imgId = item.optString("imageId")
                val imgUrl = item.optString("url")
                if (imgId.isNotBlank() && isHttpOrHttpsUrl(imgUrl)) add(imgId to imgUrl)
            }
        }
        if (list.isEmpty()) return
        if (type == "lookupCachedImages") {
            engine.onLookupCachedImages?.invoke(tabId, docId, docUrl, list)
        } else {
            engine.onPageImagesObserved?.invoke(tabId, docId, docUrl, list)
        }
    }

    private fun dispatchDiscoveredBlocks(
        type: String,
        json: JSONObject,
        tabId: String,
        docId: String,
        docUrl: String,
    ) {
        val isText = type == "pageTextDiscovered"
        val arr = json.optJSONArray(if (isText) "blocks" else "images") ?: return
        val list = buildList {
            for (i in 0 until minOf(arr.length(), MAX_DISCOVERED_ITEMS)) {
                arr.optJSONObject(i)?.let(::add)
            }
        }
        if (list.isEmpty()) return
        val report = json.optString("reportId")
        if (isText) {
            engine.onPageTextDiscovered?.invoke(tabId, docId, docUrl, report, list)
        } else {
            engine.onPageImagesDiscovered?.invoke(tabId, docId, docUrl, report, list)
        }
    }

    private fun handleTabStateMessage(type: String, json: JSONObject, tabId: String?) {
        if (tabId == null) return
        when (type) {
            "credentialsSubmitted" -> handleCredentialsSubmitted(tabId, json)
            "offlineScroll" -> engine.onOfflineScroll?.invoke(
                tabId,
                json.optInt("scrollPct", 0).coerceIn(0, MAX_SCROLL_PCT),
                json.optInt("scrollY", 0).coerceAtLeast(0),
            )
            "archiveProgress" -> engine.onArchiveProgress?.invoke(
                tabId,
                json.optString("operationId"),
                json.optInt("completed"),
                json.optInt("total"),
            )
            "pageScroll" -> if (tabId == state.visibleTabId) {
                engine.onPageScrollDirection?.invoke(tabId, json.optString("direction"), json.optInt("scrollY", 0))
            }
            "pageContentVisible" -> handlePageContentVisible(tabId, json)
        }
    }

    private fun handleCredentialsSubmitted(tabId: String, json: JSONObject) {
        val knownTab = state.lastKnownTabs[tabId]
        if (knownTab == null || knownTab.incognito) return
        val pageUrl = json.optString("documentUrl").trim()
        if (!pageUrl.startsWith("https://", ignoreCase = true)) return
        val host = json.optString("host").trim().lowercase(Locale.ROOT).trimEnd('.')
        val docHost = parseHttpHost(pageUrl)
        val committedHost = parseHttpHost(state.committedUrls[tabId])
        val hostValid = host.isNotBlank() && docHost == host && committedHost == host
        if (!hostValid) return
        val username = json.optString("username").trim()
        val password = json.optString("password")
        if (password.isNotEmpty()) {
            engine.onCredentialsSubmitted?.invoke(tabId, pageUrl, host, username, password)
        }
    }

    private fun putBoundedImageDocumentPort(tabId: String, documentId: String, port: WebExtension.Port) {
        val key = tabId to documentId
        if (!imageDocumentPorts.containsKey(key) && imageDocumentPorts.size >= MAX_IMAGE_DOC_PORTS) {
            val evictKey = imageDocumentPorts.keys.firstOrNull { it.first != state.visibleTabId }
                ?: imageDocumentPorts.keys.firstOrNull()
            if (evictKey != null) imageDocumentPorts.remove(evictKey)
        }
        imageDocumentPorts[key] = port
    }

    private fun isHttpOrHttpsUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
    }

    private fun isAllowedImageUrl(url: String): Boolean {
        val trimmed = url.trim()
        return isHttpOrHttpsUrl(trimmed) ||
            trimmed.startsWith("data:image/", ignoreCase = true) ||
            trimmed.startsWith("blob:", ignoreCase = true)
    }

    private fun isAllowedMediaUrl(url: String): Boolean {
        val trimmed = url.trim()
        return isHttpOrHttpsUrl(trimmed) || trimmed.startsWith("blob:", ignoreCase = true)
    }

    private fun handlePageContentVisible(tabId: String, json: JSONObject) {
        val expectedUrl = state.lastPageBaseUrls[tabId] ?: state.lastKnownTabs[tabId]?.url
        val curSeq = state.sessionLoadSeq[tabId] ?: 0L
        val seqMatches = (state.sessionStartedSeq[tabId] ?: -1L) == curSeq
        if (seqMatches && isSameBaseHttpUrl(json.optString("documentUrl"), expectedUrl)) {
            state.loadPhases[tabId] = onContentVisiblyRendered(state.loadPhases[tabId])
                ?: PageLoadPhaseState(seq = curSeq, url = expectedUrl.orEmpty(), committed = true, painted = true)
            cancelLoadWatchdog(tabId)
            state.loadRetryCounts.keys.removeAll { it.first == tabId }
            state.pendingOnlineRetries.remove(tabId)
            engine.onFirstPaint?.invoke(tabId)
        }
    }
}
