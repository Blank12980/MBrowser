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


internal data class PendingTabCommand(
    val deferred: CompletableDeferred<JSONObject>,
    @Volatile var port: WebExtension.Port? = null,
)

internal class PendingNavGate(
    val tabId: String,
    val url: String,
    val incognito: Boolean,
    val privateEnabled: Boolean,
    val result: GeckoResult<AllowOrDeny>,
)

internal class PendingCosmeticResources(
    val url: String,
    val loadSeq: Long,
    val css: String,
    val script: String,
    val siteSelectors: List<String>,
) {
    fun toPayload(): JSONObject = JSONObject().apply {
        put("type", "tabCommand")
        put("command", "applyCosmeticResources")
        put("documentUrl", url)
        put("css", css)
        put("script", script)
        put("siteSelectors", JSONArray(siteSelectors))
    }
}

/**
 * Manages the built-in `mbrowser_ext` WebExtension lifecycle, per-tab ports, and RPC commands.
 */

internal object GeckoExtensionBridgeHelpers {
    private const val EXT_TAG = "MBrowserExt"
    private const val PROXY_RETRY_TIMEOUT_MS = 1_500L

    fun applyExtensionPayloadToRuntime(
        state: GeckoSharedRuntimeState,
        processRuntimeProvider: () -> GeckoRuntime?,
        payload: JSONObject,
        tabs: List<BrowserTabState>,
        fingerprint: FingerprintConfig,
        onRevisionApplied: (JSONObject) -> Unit,
    ) {
        state.runOnMain {
            processRuntimeProvider()?.settings?.contentBlocking?.let { cb ->
                val behavior = resolveGeckoCookieBehavior(fingerprint.blockThirdPartyCookies)
                cb.setCookieBehavior(behavior)
                cb.setCookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_NONE)
            }
            state.sessions.forEach { (tid, session) ->
                val tabDesktop = tabs.firstOrNull { it.id == tid }?.desktopMode == true
                session.settings.userAgentOverride =
                    if (!tabDesktop && fingerprint.customUserAgent.isNotBlank()) fingerprint.customUserAgent else null
            }
            onRevisionApplied(payload)
        }
    }

    fun handleProxyGateTimeout(
        state: GeckoSharedRuntimeState,
        configBuilder: GeckoExtensionConfigBuilder,
        engine: MBrowserGeckoEngine,
        isConfigSynced: () -> Boolean,
        retryAttachAndPush: () -> Unit,
        tabId: String,
        urlHint: String?,
        task: Runnable,
    ) {
        if (state.pendingLoads[tabId] !== task) return
        val tab = state.lastKnownTabs[tabId]
        val required = configBuilder.resolveProxy(urlHint, tab?.incognito == true, tab?.incognitoProxyEnabled != false).required
        val canProceedUnacked = isConfigSynced() || !required
        if (canProceedUnacked) {
            state.pendingLoads.remove(tabId)
            task.run()
            return
        }
        // Retry extension spawning/attach once before failing closed so mandatory proxy never leaks direct.
        retryAttachAndPush()
        state.mainHandler.postDelayed({
            if (state.pendingLoads[tabId] !== task) return@postDelayed
            state.pendingLoads.remove(tabId)
            if (isConfigSynced()) {
                task.run()
            } else {
                Log.w(EXT_TAG, "Blocked unproxied load for $tabId: proxy config not applied")
                engine.onLoadError?.invoke(
                    tabId,
                    urlHint,
                    appStr(R.string.proxy_route_uninitialized, "Proxy route is not initialized yet. Please retry loading."),
                    true,
                )
            }
        }, PROXY_RETRY_TIMEOUT_MS)
    }
    fun handleNavGateTimeout(
        state: GeckoSharedRuntimeState,
        configBuilder: GeckoExtensionConfigBuilder,
        pendingNavGates: MutableList<PendingNavGate>,
        gate: PendingNavGate,
        isConfigSynced: () -> Boolean,
        retryAttachAndPush: () -> Unit,
        blockUnsafe: (String, String, Boolean, Boolean, Boolean) -> Boolean,
    ) {
        if (gate !in pendingNavGates) return
        val tab = state.lastKnownTabs[gate.tabId]
        val route = configBuilder.resolveProxy(
            gate.url,
            tab?.incognito ?: gate.incognito,
            tab?.incognitoProxyEnabled ?: gate.privateEnabled,
        )
        if (!route.blocked && (isConfigSynced() || !route.required)) {
            pendingNavGates.remove(gate)
            gate.result.complete(AllowOrDeny.ALLOW)
            return
        }
        retryAttachAndPush()
        state.mainHandler.postDelayed(
            { finishNavGateTimeout(state, pendingNavGates, gate, blockUnsafe) },
            PROXY_RETRY_TIMEOUT_MS,
        )
    }

    private fun finishNavGateTimeout(
        state: GeckoSharedRuntimeState,
        pendingNavGates: MutableList<PendingNavGate>,
        gate: PendingNavGate,
        blockUnsafe: (String, String, Boolean, Boolean, Boolean) -> Boolean,
    ) {
        if (!pendingNavGates.remove(gate)) return
        val tab = state.lastKnownTabs[gate.tabId]
        val blocked = blockUnsafe(
            gate.tabId,
            gate.url,
            tab?.incognito ?: gate.incognito,
            tab?.incognitoProxyEnabled ?: gate.privateEnabled,
            true,
        )
        gate.result.complete(if (blocked) AllowOrDeny.DENY else AllowOrDeny.ALLOW)
    }

    fun deliverPendingCosmeticResources(
        state: GeckoSharedRuntimeState,
        pendingCosmeticResources: java.util.concurrent.ConcurrentHashMap<String, PendingCosmeticResources>,
        tabId: String,
        port: WebExtension.Port,
    ) {
        val pendingCosmetics = pendingCosmeticResources[tabId] ?: return
        val currentUrl = state.committedUrls[tabId]?.takeIf { it.isNotBlank() }.orEmpty()
        val currentSeq = state.sessionLoadSeq[tabId] ?: 0L
        val valid = currentUrl.isNotBlank() &&
            pendingCosmetics.loadSeq == currentSeq &&
            isSameBaseHttpUrl(pendingCosmetics.url, currentUrl)
        if (!valid) {
            pendingCosmeticResources.remove(tabId, pendingCosmetics)
            return
        }
        if (runCatching { port.postMessage(pendingCosmetics.toPayload()) }.isSuccess) {
            pendingCosmeticResources.remove(tabId, pendingCosmetics)
        }
    }

    fun dispatchCommandToPort(
        state: GeckoSharedRuntimeState,
        tabId: String,
        msg: JSONObject,
        pending: PendingTabCommand,
        deferred: CompletableDeferred<JSONObject>,
        findPort: (String, JSONObject) -> WebExtension.Port?,
    ) {
        state.runOnMain {
            val port = findPort(tabId, msg)
            if (port == null) {
                deferred.complete(JSONObject().put("_disconnected", true))
            } else {
                pending.port = port
                if (runCatching { port.postMessage(msg) }.isFailure) {
                    deferred.complete(JSONObject().put("_disconnected", true))
                }
            }
        }
    }
}
