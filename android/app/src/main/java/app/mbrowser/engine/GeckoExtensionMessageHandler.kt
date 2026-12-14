package app.mbrowser.engine

import android.os.SystemClock
import app.mbrowser.data.BlockedTrackerEvent
import app.mbrowser.data.PointImageContextState
import app.mbrowser.data.PointLinkContextState
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.ConcurrentHashMap

private const val MAX_ADBLOCK_BATCH_EVENTS = 80
private const val MAX_OBSERVED_IMAGES = 40
private const val MAX_DISCOVERED_ITEMS = 60
private const val MAX_SCROLL_PCT = 100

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
        if (requestId.isBlank() || url.isBlank()) return
        state.uploadStagingExecutor.execute {
            val decision = app.mbrowser.rust.RustBridge.checkAdblock(url, sourceUrl, resourceType)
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

    private fun handleAdBlockedBatch(json: JSONObject) {
        val events = json.optJSONArray("events") ?: return
        val salt = SystemClock.elapsedRealtimeNanos()
        val blocked = buildList {
            for (index in 0 until minOf(events.length(), MAX_ADBLOCK_BATCH_EVENTS)) {
                val event = events.optJSONObject(index) ?: continue
                add(
                    BlockedTrackerEvent(
                        id = "blk-$salt-$index",
                        domain = event.optString("domain"),
                        url = event.optString("url"),
                        rule = event.optString("rule"),
                        engine = event.optString("engine", "AdGuard"),
                        timestampMs = event.optLong("timestampMs", System.currentTimeMillis()),
                    ),
                )
            }
        }
        engine.onAdsBlocked?.invoke(blocked, json.optInt("count", blocked.size).coerceAtLeast(blocked.size))
    }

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
                if (audioUrl.isBlank()) return
                lastContentContextAudio = RecentImageContext(tabId, audioUrl, SystemClock.elapsedRealtime())
                val documentId = json.optString("documentId")
                if (documentId.isNotBlank()) imageDocumentPorts[tabId to documentId] = contentPort
                engine.onLongPressAudio?.invoke(audioUrl, json.optString("title", "Audio"), documentId)
            }
        }
    }

    private fun handleContextImage(json: JSONObject, tabId: String, contentPort: WebExtension.Port?) {
        if (contentPort == null) return
        val id = json.optString("imageId")
        val url = json.optString("imageUrl")
        val documentId = json.optString("documentId")
        if (id.isBlank() || url.isBlank() || documentId.isBlank()) return
        imageDocumentPorts[tabId to documentId] = contentPort
        lastContentContextImage = RecentImageContext(
            tabId,
            json.optString("displayedUrl").ifBlank { url },
            SystemClock.elapsedRealtime(),
        )
        engine.onLongPressImage?.invoke(
            tabId,
            PointImageContextState(
                imageId = id,
                imageUrl = url,
                documentId = documentId,
                documentUrl = json.optString("documentUrl").ifBlank { null },
                alt = json.optString("alt"),
                hasCachedTranslation = json.optBoolean("hasCachedTranslation"),
                showingTranslated = json.optBoolean("showingTranslated"),
                isCachedLocally = json.optBoolean("usingCachedImage"),
                linkUrl = json.optString("linkUrl").ifBlank { null },
            ),
        )
    }

    private fun handleDiscoveryMessage(type: String, json: JSONObject, tabId: String?) {
        if (tabId == null) return
        val docId = json.optString("documentId")
        val docUrl = json.optString("documentUrl")
        if (docId.isBlank() || docUrl.isBlank()) return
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
                if (imgId.isNotBlank() && imgUrl.startsWith("http", ignoreCase = true)) add(imgId to imgUrl)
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
        if (knownTab?.incognito == true) return
        val pageUrl = json.optString("documentUrl").trim()
            .ifBlank { state.lastPageBaseUrls[tabId] ?: knownTab?.url.orEmpty() }
        if (!pageUrl.startsWith("https://", ignoreCase = true)) return
        val host = json.optString("host").trim().lowercase()
        val username = json.optString("username").trim()
        val password = json.optString("password")
        if (host.isNotBlank() && password.isNotEmpty()) {
            engine.onCredentialsSubmitted?.invoke(tabId, pageUrl, host, username, password)
        }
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
