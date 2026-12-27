package app.mbrowser.engine

import android.util.Log
import app.mbrowser.R
import app.mbrowser.data.AdBlockConfig
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.FingerprintConfig
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.SiteProxyRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val EXT_TAG = "MBrowserGeckoExt"
private const val EXT_ID = "mbrowser-core@mbrowser.app"
private const val EXT_URI = "resource://android/assets/extensions/mbrowser_ext/"
private const val NATIVE_APP = "mbrowser_ext"
private const val PROXY_READY_TIMEOUT_MS = 4_000L
private const val PROXY_RETRY_TIMEOUT_MS = 1_200L
private const val MAX_TAB_COMMAND_ATTEMPTS = 3
private const val TAB_COMMAND_RETRY_DELAY_MS = 200L


internal class GeckoExtensionBridge(
    private val engine: MBrowserGeckoEngine,
    private val state: GeckoSharedRuntimeState,
    private val runtimeProvider: () -> GeckoRuntime,
    private val processRuntimeProvider: () -> GeckoRuntime?,
    private val cancelLoadWatchdog: (String) -> Unit,
    private val onReloadTab: (String, String) -> Unit,
) {

    private val contentPorts = ConcurrentHashMap<String, WebExtension.Port>()
    private val portWaiters = ConcurrentHashMap<String, CompletableDeferred<WebExtension.Port>>()
    private val pendingTabCommands = ConcurrentHashMap<String, PendingTabCommand>()
    private val imageDocumentPorts = ConcurrentHashMap<Pair<String, String>, WebExtension.Port>()
    private val disconnectedSubframeDocIds = ConcurrentHashMap.newKeySet<Pair<String, String>>()
    private val pendingNavGates = mutableListOf<PendingNavGate>()
    private val pendingCosmeticResources = ConcurrentHashMap<String, PendingCosmeticResources>()

    private val configBuilder = GeckoExtensionConfigBuilder(state)
    private val messageHandler = GeckoExtensionMessageHandler(
        engine = engine,
        state = state,
        imageDocumentPorts = imageDocumentPorts,
        completeTabCommand = { reqId, data, port ->
            val pending = pendingTabCommands[reqId]
            val matchesPort = port != null && pending != null && pending.port === port
            if (matchesPort && pendingTabCommands.remove(reqId, pending)) {
                pending.deferred.complete(data)
            }
        },
        onConfigAppliedRevision = ::onConfigAppliedRevision,
        cancelLoadWatchdog = cancelLoadWatchdog,
        postNativeMessage = { payload -> state.runOnMain { runCatching { nativePort?.postMessage(payload) } } },
    )

    val lastContentContextImage: RecentImageContext? get() = messageHandler.lastContentContextImage
    val lastContentContextLink: RecentImageContext? get() = messageHandler.lastContentContextLink
    val lastContentContextAudio: RecentImageContext? get() = messageHandler.lastContentContextAudio
    val fastBlockedHosts: Set<String> get() = configBuilder.fastBlockedHosts
    val hasComplexCustomAdblock: Boolean get() = configBuilder.hasComplexCustomAdblock
    val hasRustSubscriptions: Boolean get() = configBuilder.hasRustSubscriptions
    val lastGlobalCosmeticCss: String get() = configBuilder.lastGlobalCosmeticCss
    val hasActiveProxyConfig: Boolean get() = configBuilder.hasActiveProxyConfig

    @Volatile
    var cachedImagesDefaultPref = true
        private set

    @Volatile
    private var nativePort: WebExtension.Port? = null

    @Volatile
    private var installedExtension: WebExtension? = null

    @Volatile
    private var extensionConfig: JSONObject? = null

    @Volatile
    private var configRevision = 0

    @Volatile
    private var appliedConfigRevision = -1

    private var installingExtension = false

    fun installBuiltInExtension(rt: GeckoRuntime) {
        if (installingExtension || state.disposed) return
        installingExtension = true
        val controller = rt.webExtensionController
        controller.ensureBuiltIn(EXT_URI, EXT_ID).accept(
            { ext ->
                installingExtension = false
                if (ext != null && !state.disposed) {
                    if (ext.metaData?.allowedInPrivateBrowsing == true) {
                        attachExtension(ext)
                    } else {
                        controller.setAllowedInPrivateBrowsing(ext, true).accept(
                            { enabled -> if (enabled != null) attachExtension(enabled) },
                            { err -> Log.e(EXT_TAG, "Could not enable extension in private sessions", err) },
                        )
                    }
                }
            },
            { err ->
                installingExtension = false
                Log.e(EXT_TAG, "Failed to install mbrowser_ext", err)
            },
        )
    }

    fun ensureExtensionAttached(rt: GeckoRuntime) {
        runCatching { rt.webExtensionController.enableExtensionProcessSpawning() }
        val ext = installedExtension
        if (ext == null) {
            installBuiltInExtension(rt)
        } else if (nativePort == null) {
            attachExtension(ext)
        }
    }

    fun attachContentDelegateIfReady(tabId: String, session: GeckoSession) {
        installedExtension?.let { attachContentDelegate(it, tabId, session) }
    }

    fun onPageStartCleanup(tabId: String) {
        contentPorts.remove(tabId)
        imageDocumentPorts.keys.removeAll { it.first == tabId }
        disconnectedSubframeDocIds.removeAll { it.first == tabId }
        pendingCosmeticResources.remove(tabId)
    }

    fun clearTabPorts(tabId: String) {
        portWaiters.remove(tabId)?.cancel()
        contentPorts.remove(tabId)
        imageDocumentPorts.keys.removeAll { it.first == tabId }
        disconnectedSubframeDocIds.removeAll { it.first == tabId }
        pendingCosmeticResources.remove(tabId)
        val iter = pendingNavGates.iterator()
        while (iter.hasNext()) {
            val gate = iter.next()
            if (gate.tabId == tabId) {
                iter.remove()
                gate.result.complete(AllowOrDeny.DENY)
            }
        }
    }

    fun pruneStalePorts(activeSessionIds: Set<String>) {
        imageDocumentPorts.keys.removeAll { it.first !in activeSessionIds }
        disconnectedSubframeDocIds.removeAll { it.first !in activeSessionIds }
    }

    fun broadcastNetworkEpoch(epoch: Int, reason: String) {
        val cur = extensionConfig ?: return
        val cfg = cur.optJSONObject("config") ?: return
        val proxy = cfg.optJSONObject("proxy") ?: return
        proxy.put("networkEpoch", epoch)
        cur.put("revision", ++configRevision)
        Log.d(EXT_TAG, "Bumped networkEpoch=$epoch ($reason)")
        nativePort?.let { port -> runCatching { port.postMessage(cur) } }
    }

    fun broadcastNetworkRestored() {
        val msg = JSONObject().put("type", "tabCommand").put("command", "networkRestored")
        contentPorts.values.forEach { port -> runCatching { port.postMessage(msg) } }
    }

    fun broadcastTrimMemory(aggressive: Boolean) {
        val trimMsg = JSONObject()
            .put("type", "tabCommand")
            .put("command", "trimMemory")
            .put("aggressive", aggressive)
        contentPorts.values.forEach { port -> runCatching { port.postMessage(trimMsg) } }
    }

    fun dispatchCosmeticResources(
        tabId: String,
        url: String,
        loadSeq: Long,
        css: String,
        script: String,
        siteSelectors: List<String>,
    ) {
        if (loadSeq != (state.sessionLoadSeq[tabId] ?: 0L)) return
        if (!isSameBaseHttpUrl(url, state.committedUrls[tabId])) return
        val entry = PendingCosmeticResources(url, loadSeq, css, script, siteSelectors)
        pendingCosmeticResources[tabId] = entry
        state.runOnMain {
            val curSeq = state.sessionLoadSeq[tabId] ?: 0L
            if (entry.loadSeq != curSeq || !isSameBaseHttpUrl(entry.url, state.committedUrls[tabId])) {
                pendingCosmeticResources.remove(tabId, entry)
                return@runOnMain
            }
            val port = contentPorts[tabId] ?: return@runOnMain
            if (runCatching { port.postMessage(entry.toPayload()) }.isSuccess) {
                pendingCosmeticResources.remove(tabId, entry)
            }
        }
    }

    fun sendTabCommand(command: String, tabId: String, extras: JSONObject.() -> Unit = {}) {
        val msg = JSONObject().apply {
            put("type", "tabCommand")
            put("command", command)
            extras()
        }
        state.runOnMain {
            commandPort(tabId, msg)?.let { runCatching { it.postMessage(msg) } }
        }
    }

    suspend fun requestTabCommand(
        command: String,
        tabId: String,
        timeoutMs: Long = PROXY_READY_TIMEOUT_MS,
        extras: JSONObject.() -> Unit = {},
    ): JSONObject? = withTimeoutOrNull(timeoutMs) {
        var resolved: JSONObject? = null
        for (attempt in 0 until MAX_TAB_COMMAND_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            val result = executeSingleTabCommandAttempt(command, tabId, extras)
            if (result != null) {
                resolved = result
                break
            }
            if (attempt < MAX_TAB_COMMAND_ATTEMPTS - 1) {
                delay(TAB_COMMAND_RETRY_DELAY_MS)
            }
        }
        resolved
    }

    fun pushExtensionConfig(
        adBlock: AdBlockConfig,
        proxyProfiles: List<ProxyProfile>,
        siteRules: List<SiteProxyRule>,
        globalProxyId: String,
        incognitoDefaultProxyId: String,
        proxyKillSwitch: Boolean = true,
        tabs: List<BrowserTabState>,
        fingerprint: FingerprintConfig,
        siteCachedImageHosts: List<String> = emptyList(),
        cachedImagesDefault: Boolean = cachedImagesDefaultPref,
        subscriptionBundle: AdBlockActiveBundle? = null,
        siteZoomLevels: Map<String, Int> = emptyMap(),
    ) {
        cachedImagesDefaultPref = cachedImagesDefault
        val payload = configBuilder.buildConfigPayload(
            adBlock,
            proxyProfiles,
            siteRules,
            globalProxyId,
            incognitoDefaultProxyId,
            proxyKillSwitch,
            tabs,
            fingerprint,
            siteCachedImageHosts,
            cachedImagesDefault,
            subscriptionBundle,
            siteZoomLevels,
        )
        applyExtensionPayloadToRuntime(payload, tabs, fingerprint)
    }

    fun runWhenProxyReady(
        tabId: String,
        urlHint: String?,
        incognito: Boolean,
        incognitoProxyEnabled: Boolean = true,
        action: () -> Unit,
    ) {
        state.pendingLoads.remove(tabId)
        if (blockUnsafeNavigation(tabId, urlHint, incognito, incognitoProxyEnabled, requireAck = false)) return
        val task = Runnable {
            if (!blockUnsafeNavigation(tabId, urlHint, incognito, incognitoProxyEnabled)) action()
        }
        val needsGate = hasActiveProxyConfig && appliedConfigRevision != configRevision
        if (!needsGate) {
            task.run()
            return
        }
        state.pendingLoads[tabId] = task
        ensureExtensionAttached(runtimeProvider())
        extensionConfig?.let { cfg -> runCatching { nativePort?.postMessage(cfg) } }
        state.mainHandler.postDelayed({
            handleProxyGateTimeout(tabId, urlHint, task)
        }, PROXY_READY_TIMEOUT_MS)
    }

    fun awaitSafeNavigation(
        tabId: String,
        url: String,
        incognito: Boolean,
        privateEnabled: Boolean,
    ): GeckoResult<AllowOrDeny> {
        val route = configBuilder.resolveProxy(url, incognito, privateEnabled)
        if (route.blocked) {
            engine.onLoadError?.invoke(tabId, url, PROXY_BLOCKED_MESSAGE, true)
            return GeckoResult.fromValue(AllowOrDeny.DENY)
        }
        val ready = !route.required || appliedConfigRevision == configRevision
        if (ready || state.disposed) {
            return GeckoResult.fromValue(if (ready) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }
        val result = GeckoResult<AllowOrDeny>()
        val gate = PendingNavGate(tabId, url, incognito, privateEnabled, result)
        pendingNavGates.add(gate)
        ensureExtensionAttached(runtimeProvider())
        extensionConfig?.let { cfg -> runCatching { nativePort?.postMessage(cfg) } }
        state.mainHandler.postDelayed({ handleNavGateTimeout(gate) }, PROXY_READY_TIMEOUT_MS)
        return result
    }

    fun blockUnsafeNavigation(
        tabId: String,
        url: String?,
        incognito: Boolean,
        privateEnabled: Boolean,
        requireAck: Boolean = true,
    ): Boolean {
        val route = configBuilder.resolveProxy(url, incognito, privateEnabled)
        val awaitingConfig = requireAck && route.required && appliedConfigRevision != configRevision
        if (!route.blocked && !awaitingConfig) return false
        val message = if (route.blocked) {
            PROXY_BLOCKED_MESSAGE
        } else {
            appStr(R.string.proxy_not_ready, "Proxy is not ready yet. Please retry loading.")
        }
        engine.onLoadError?.invoke(tabId, url, message, true)
        return true
    }

    fun onNetworkRestored() {
        if (!state.disposed && state.isNetworkOnline) {
            broadcastNetworkRestored()
            val activeId = if (state.appInForeground) state.visibleTabId else null
            val retryUrl = activeId?.let { state.pendingOnlineRetries.remove(it) }
            if (activeId != null && retryUrl != null && state.sessions[activeId] != null) {
                state.loadRetryCounts.keys.removeAll { it.first == activeId }
                onReloadTab(activeId, retryUrl)
            }
        }
    }

    fun dispose() {
        // GeckoRuntime outlives an Activity. Never let a reconnect bind to the old profile's delegate.
        installedExtension?.setMessageDelegate(null, NATIVE_APP)
        installedExtension = null
        nativePort?.disconnect()
        nativePort = null
        pendingNavGates.toList().forEach { it.result.complete(AllowOrDeny.DENY) }
        pendingNavGates.clear()
        portWaiters.values.forEach { it.cancel() }
        portWaiters.clear()
        pendingTabCommands.values.forEach { it.deferred.cancel() }
        pendingTabCommands.clear()
        contentPorts.clear()
        imageDocumentPorts.clear()
        disconnectedSubframeDocIds.clear()
        pendingCosmeticResources.clear()
    }

    private fun onConfigAppliedRevision(revision: Int) {
        if (revision != configRevision) return
        appliedConfigRevision = configRevision
        val loads = state.pendingLoads.values.toList()
        state.pendingLoads.clear()
        loads.forEach { it.run() }
        val gates = pendingNavGates.toList()
        pendingNavGates.clear()
        gates.forEach(::completeNavGateOnAck)
    }

    private fun completeNavGateOnAck(gate: PendingNavGate) {
        val blocked = blockUnsafeNavigation(
            gate.tabId,
            gate.url,
            gate.incognito,
            gate.privateEnabled,
            requireAck = true,
        )
        gate.result.complete(if (blocked) AllowOrDeny.DENY else AllowOrDeny.ALLOW)
    }
    private fun handleNavGateTimeout(gate: PendingNavGate) =
        GeckoExtensionBridgeHelpers.handleNavGateTimeout(
            state = state,
            configBuilder = configBuilder,
            pendingNavGates = pendingNavGates,
            gate = gate,
            isConfigSynced = { appliedConfigRevision == configRevision },
            retryAttachAndPush = {
                ensureExtensionAttached(runtimeProvider())
                extensionConfig?.let { cfg -> runCatching { nativePort?.postMessage(cfg) } }
            },
            blockUnsafe = ::blockUnsafeNavigation,
        )

    private fun attachExtension(extension: WebExtension) {
        if (state.disposed) return
        installedExtension = extension
        extension.setMessageDelegate(object : WebExtension.MessageDelegate {
            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender,
            ): GeckoResult<Any>? {
                messageHandler.handle(message)
                return null
            }

            override fun onConnect(port: WebExtension.Port) {
                if (state.disposed) {
                    port.disconnect()
                    return
                }
                appliedConfigRevision = -1
                nativePort = port
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        if (nativePort === port) messageHandler.handle(message)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (nativePort == port) {
                            nativePort = null
                            appliedConfigRevision = -1
                        }
                    }
                })
                extensionConfig?.let { cfg -> runCatching { port.postMessage(cfg) } }
                rebindLivePrivateTabs()
            }
        }, NATIVE_APP)
        state.sessions.forEach { (tabId, session) -> attachContentDelegate(extension, tabId, session) }
    }

    private fun rebindLivePrivateTabs() {
        state.sessions.forEach { (tabId, session) ->
            if (session.settings.usePrivateMode) {
                sendTabCommand("bindPrivateTab", tabId) { put("policyId", tabId) }
            }
        }
    }

    private fun attachContentDelegate(extension: WebExtension, tabId: String, session: GeckoSession) {
        session.webExtensionController.setMessageDelegate(extension, object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                val isPrivateSession = session.settings.usePrivateMode
                if (port.sender.isTopLevel) {
                    contentPorts[tabId] = port
                    portWaiters.remove(tabId)?.complete(port)
                    deliverPendingCosmeticResources(tabId, port)
                }
                if (port.sender.isTopLevel && isPrivateSession) {
                    val bindMsg = JSONObject()
                        .put("type", "tabCommand")
                        .put("command", "bindPrivateTab")
                        .put("policyId", tabId)
                    runCatching { port.postMessage(bindMsg) }
                }
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        if (!port.sender.isTopLevel || contentPorts[tabId] == port) {
                            messageHandler.handle(message, tabId, port)
                        }
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        contentPorts.remove(tabId, port)
                        if (!port.sender.isTopLevel) {
                            imageDocumentPorts.entries.filter { it.value == port }.forEach { disconnectedSubframeDocIds.add(it.key) }
                        }
                        imageDocumentPorts.entries.removeAll { it.value == port }
                        pendingTabCommands.entries.forEach { entry ->
                            if (entry.value.port === port) {
                                entry.value.deferred.complete(JSONObject().put("_disconnected", true))
                            }
                        }
                    }
                })
            }
        }, NATIVE_APP)
    }
    private fun deliverPendingCosmeticResources(tabId: String, port: WebExtension.Port) =
        GeckoExtensionBridgeHelpers.deliverPendingCosmeticResources(state, pendingCosmeticResources, tabId, port)

    private fun commandPort(tabId: String, message: JSONObject): WebExtension.Port? {
        val documentId = message.optString("documentId")
        if (documentId.isNotEmpty()) {
            val key = tabId to documentId
            imageDocumentPorts[key]?.let { return it }
            if (key in disconnectedSubframeDocIds) return null
        }
        return contentPorts[tabId]
    }

    private suspend fun executeSingleTabCommandAttempt(
        command: String,
        tabId: String,
        extras: JSONObject.() -> Unit,
    ): JSONObject? {
        val reqId = "req-${UUID.randomUUID()}"
        val deferred = CompletableDeferred<JSONObject>()
        val pending = PendingTabCommand(deferred)
        val msg = JSONObject().apply {
            put("type", "tabCommand")
            put("command", command)
            put("requestId", reqId)
            extras()
        }
        try {
            if (!awaitPortIfMissing(tabId, msg)) return null
            pendingTabCommands[reqId] = pending
            dispatchCommandToPort(tabId, msg, pending, deferred)
            val result = try {
                deferred.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                Log.d(EXT_TAG, "Tab command '$command' cancelled on await for $tabId", e)
                JSONObject().put("_disconnected", true)
            }
            return result.takeIf { !it.optBoolean("_disconnected", false) }
        } finally {
            pendingTabCommands.remove(reqId)
            portWaiters[tabId]?.takeIf { it.isCompleted }?.let { portWaiters.remove(tabId, it) }
        }
    }

    private suspend fun awaitPortIfMissing(tabId: String, msg: JSONObject): Boolean {
        if (commandPort(tabId, msg) != null) return true
        val waiter = portWaiters.getOrPut(tabId) { CompletableDeferred() }
        commandPort(tabId, msg)?.let { waiter.complete(it) }
        return try {
            waiter.await()
            true
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            Log.d(EXT_TAG, "Port waiter cancelled for $tabId while waiting to send command", e)
            false
        }
    }

    private fun dispatchCommandToPort(
        tabId: String,
        msg: JSONObject,
        pending: PendingTabCommand,
        deferred: CompletableDeferred<JSONObject>,
    ) = GeckoExtensionBridgeHelpers.dispatchCommandToPort(state, tabId, msg, pending, deferred, ::commandPort)

    private fun applyExtensionPayloadToRuntime(
        payload: JSONObject,
        tabs: List<BrowserTabState>,
        fingerprint: FingerprintConfig,
    ) = GeckoExtensionBridgeHelpers.applyExtensionPayloadToRuntime(
        state, processRuntimeProvider, payload, tabs, fingerprint,
    ) { nextPayload ->
        if (extensionConfig?.optJSONObject("config")?.toString() != nextPayload.optJSONObject("config")?.toString()) {
            nextPayload.put("revision", ++configRevision)
            extensionConfig = nextPayload
            nativePort?.let { port -> runCatching { port.postMessage(nextPayload) } }
        }
    }

    private fun handleProxyGateTimeout(
        tabId: String,
        urlHint: String?,
        task: Runnable,
    ) = GeckoExtensionBridgeHelpers.handleProxyGateTimeout(
        state = state,
        configBuilder = configBuilder,
        engine = engine,
        isConfigSynced = { appliedConfigRevision == configRevision },
        retryAttachAndPush = {
            ensureExtensionAttached(runtimeProvider())
            extensionConfig?.let { cfg -> runCatching { nativePort?.postMessage(cfg) } }
        },
        tabId = tabId,
        urlHint = urlHint,
        task = task,
    )
}
