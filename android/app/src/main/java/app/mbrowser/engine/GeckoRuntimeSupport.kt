package app.mbrowser.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtensionController
import java.io.File

private const val RUNTIME_TAG = "MBrowserGecko"
private const val NETWORK_RESTORE_SETTLE_MS = 400L
private const val EXTENSION_CRASH_THRESHOLD = 5
private const val EXTENSION_CRASH_TIMEFRAME_MS = 60_000L

internal fun resolveGeckoCookieBehavior(blockThirdParty: Boolean): Int =
    if (blockThirdParty) ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS
    else ContentBlocking.CookieBehavior.ACCEPT_ALL

/**
 * Owns [GeckoRuntime] creation, transport preferences (HTTP/3, DoH),
 * and connectivity transition callbacks.
 */
internal class GeckoRuntimeSupport(
    private val context: Context,
    private val state: GeckoSharedRuntimeState,
    private val extensionBridge: GeckoExtensionBridge,
    private val onBumpEpoch: (String) -> Unit,
) {
    private data class TransportPreferences(val http3: Boolean = false, val doh: String = "")

    var preferredColorScheme = GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
    private var transportPreferences = TransportPreferences()
    private var appliedTransportPreferences: TransportPreferences? = null
    private var privateTabsOpen = false
    private var connectivityCallback: ConnectivityManager.NetworkCallback? = null

    companion object {
        var processRuntime: GeckoRuntime? = null
    }

    fun createRuntime(): GeckoRuntime {
        val cookieBehavior = resolveGeckoCookieBehavior(state.blockThirdPartyCookiesPref)
        val configFile = writeGeckoConfigFile()
        val settings = GeckoRuntimeSettings.Builder()
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    .antiTracking(ContentBlocking.AntiTracking.DEFAULT)
                    .cookieBehavior(cookieBehavior)
                    .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_NONE)
                    .strictSocialTrackingProtection(true)
                    .build(),
            )
            .configFilePath(configFile.absolutePath)
            .fissionEnabled(false)
            .largeKeepaliveFactor(1)
            .glMsaaLevel(0)
            .extensionsProcessEnabled(true)
            .extensionsProcessCrashThreshold(EXTENSION_CRASH_THRESHOLD)
            .extensionsProcessCrashTimeframe(EXTENSION_CRASH_TIMEFRAME_MS)
            .preferredColorScheme(preferredColorScheme)
            .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY_PRIVATE)
            .enterpriseRootsEnabled(false)
            .aboutConfigEnabled(false)
            .debugLogging(false)
            .consoleOutput(false)
            .build()
        DataBackupEngine.applyPendingRestoreIfPresent(context.applicationContext)
        val instance = processRuntime
            ?: GeckoRuntime.create(context.applicationContext, settings).also { processRuntime = it }
        instance.delegate = GeckoRuntime.Delegate { processRuntime = null }
        instance.webExtensionController.setExtensionProcessDelegate(
            object : WebExtensionController.ExtensionProcessDelegate {
                override fun onDisabledProcessSpawning() {
                    Log.w(RUNTIME_TAG, "WebExtension process spawning disabled; re-enabling")
                    state.runOnMain { extensionBridge.ensureExtensionAttached(instance) }
                }
            },
        )
        registerNetworkObserver()
        appliedTransportPreferences = null
        applyTransportPreferences(instance)
        extensionBridge.installBuiltInExtension(instance)
        return instance
    }

    fun configureTransport(http3: Boolean, doh: String, hasPrivateTabs: Boolean) {
        transportPreferences = TransportPreferences(http3, doh)
        privateTabsOpen = hasPrivateTabs
        processRuntime?.let(::applyTransportPreferences)
    }

    fun applyTransportPreferences(instance: GeckoRuntime) {
        if (transportPreferences == TransportPreferences() && appliedTransportPreferences == null) return
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val direct = !extensionBridge.hasActiveProxyConfig && !privateTabsOpen && cm?.defaultProxy == null &&
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        val next = if (direct) transportPreferences else TransportPreferences()
        if (next == appliedTransportPreferences) return
        val preceding = appliedTransportPreferences
        if (next.doh.isNotBlank()) {
            instance.settings.setTrustedRecursiveResolverUri(next.doh)
            instance.settings.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_FIRST)
        } else if (preceding?.doh?.isNotBlank() == true) {
            instance.settings.setTrustedRecursiveResolverMode(GeckoRuntimeSettings.TRR_MODE_OFF)
        }
        if (next.http3 != preceding?.http3) {
            setHttp3Pref(next)
        }
        appliedTransportPreferences = next
    }

    fun setPreferredColorScheme(isDark: Boolean?) {
        val scheme = when (isDark) {
            true -> GeckoRuntimeSettings.COLOR_SCHEME_DARK
            false -> GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
            null -> GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
        }
        state.runOnMain {
            preferredColorScheme = scheme
            processRuntime?.settings?.let { s ->
                if (s.preferredColorScheme != scheme) s.setPreferredColorScheme(scheme)
            }
        }
    }

    fun disposeNetworkObserver() {
        connectivityCallback?.let { cb ->
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        connectivityCallback = null
    }

    @androidx.annotation.OptIn(ExperimentalGeckoViewApi::class)
    private fun setHttp3Pref(next: TransportPreferences) {
        GeckoPreferenceController.setGeckoPref(
            "network.http.http3.enable",
            next.http3,
            GeckoPreferenceController.PREF_BRANCH_USER,
        ).accept({}, { error ->
            Log.w(RUNTIME_TAG, "Unable to apply HTTP/3 preference", error)
            if (appliedTransportPreferences == next) appliedTransportPreferences = null
        })
    }

    private fun writeGeckoConfigFile(): File {
        val file = File(context.applicationContext.filesDir, "mbrowser-gecko-config.yaml")
        val yaml = buildGeckoConfigYaml()
        runCatching {
            if (!file.exists() || file.readText() != yaml) {
                file.writeText(yaml)
            }
        }
        return file
    }

    private fun registerNetworkObserver() {
        if (connectivityCallback != null) return
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        state.isNetworkOnline = cm.activeNetwork != null
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var observerState = NetworkObserverState()

            override fun onAvailable(network: Network) {
                val wasOffline = !state.isNetworkOnline
                state.isNetworkOnline = true
                val (next, shouldBump) = evaluateNetworkTransition(observerState, network.toString(), null)
                observerState = next
                if (shouldBump || wasOffline) {
                    onBumpEpoch(if (wasOffline) "network-restored" else "network-available")
                    state.mainHandler.postDelayed({ extensionBridge.onNetworkRestored() }, NETWORK_RESTORE_SETTLE_MS)
                }
            }

            override fun onLost(network: Network) {
                state.isNetworkOnline = false
                observerState = NetworkObserverState()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                state.runOnMain { if (!state.disposed) processRuntime?.let(::applyTransportPreferences) }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val hasVpn = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                val (next, shouldBump) = evaluateNetworkTransition(observerState, network.toString(), hasVpn)
                observerState = next
                if (shouldBump) {
                    onBumpEpoch("network-caps-changed")
                }
            }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) {
            connectivityCallback = cb
        }
    }
}
