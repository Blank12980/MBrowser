package app.mbrowser.viewmodel

import android.content.Context
import android.content.Intent
import app.mbrowser.R
import app.mbrowser.data.DefaultData
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.engine.TorProbeResult
import app.mbrowser.engine.TorTransportHelper
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val TOR_TEST_STATUS_ONLINE: String
    get() = appStr(R.string.tor_connected, "Tor connected")

data class TorUiState(
    val orbotInstalled: Boolean = false,
    val isChecking: Boolean = false,
    val lastProbe: TorProbeResult? = null,
    val previousGlobalProxyId: String? = null,
)

/**
 * Coordinates the built-in Orbot / local Tor SOCKS5 (`127.0.0.1:9050`) transport preset,
 * one-tap privacy hardening, and Orbot app status detection.
 */
class TorTransportCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val enginePort: PrivacyEnginePort,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _torState = MutableStateFlow(TorUiState())
    val torState: StateFlow<TorUiState> = _torState.asStateFlow()

    private var refreshJob: Job? = null
    private var previousKillSwitch: Boolean? = null
    private var previousFingerprint: app.mbrowser.data.FingerprintConfig? = null

    fun clearTransientState() {
        refreshJob?.cancel()
        refreshJob = null
        previousKillSwitch = null
        previousFingerprint = null
        _torState.value = TorUiState()
    }

    fun refreshStatus() {
        refreshJob?.cancel()
        val profileId = state.value.activeProfileId
        val installed = TorTransportHelper.isOrbotInstalled(appContext)
        _torState.update { it.copy(orbotInstalled = installed, isChecking = true) }
        val job = scope.launch(ioDispatcher) {
            try {
                val probe = TorTransportHelper.probeLocalSocks5()
                if (state.value.activeProfileId != profileId) return@launch
                _torState.update { it.copy(isChecking = false, lastProbe = probe) }
                if (probe.reachable) {
                    markTorProfileReachable(profileId, probe.latencyMs)
                }
            } finally {
                if (state.value.activeProfileId == profileId) {
                    _torState.update { it.copy(isChecking = false) }
                }
            }
        }
        refreshJob = job
        job.invokeOnCompletion { if (refreshJob === job) refreshJob = null }
    }

    fun enableTorMode(incognitoOnly: Boolean = false) {
        val snapshot = state.value
        val currentGlobal = snapshot.globalProxyId
        if (!incognitoOnly && currentGlobal != DefaultData.TOR_ORBOT_PROXY_ID) {
            _torState.update { it.copy(previousGlobalProxyId = currentGlobal) }
        }
        if (previousKillSwitch == null) previousKillSwitch = snapshot.proxyKillSwitch
        if (previousFingerprint == null) previousFingerprint = snapshot.fingerprintConfig
        state.update { st ->
            val profilesWithTor = ensureTorProfile(st.proxyProfiles)
            val nextGlobal = if (incognitoOnly) st.globalProxyId else DefaultData.TOR_ORBOT_PROXY_ID
            val hardenedFingerprint = st.fingerprintConfig.copy(
                webrtcPolicy = "disable_non_proxied",
                sendClientHints = false,
                blockThirdPartyCookies = true,
                canvasNoise = true,
                audioContextNoise = true,
                webglSpoof = true,
                spoofWebgl2 = true,
            )
            st.copy(
                proxyProfiles = profilesWithTor,
                globalProxyId = nextGlobal,
                incognitoDefaultProxyId = DefaultData.TOR_ORBOT_PROXY_ID,
                proxyKillSwitch = true,
                fingerprintConfig = hardenedFingerprint,
                statusBanner = if (incognitoOnly) {
                    appStr(R.string.tor_enabled_incognito, "Tor (Orbot) enabled for Incognito tabs")
                } else {
                    appStr(R.string.tor_enabled_global_killswitch, "Tor (Orbot) activated browser-wide with Kill Switch")
                },
            )
        }
        enginePort.syncBrowserTransport(state.value)
        enginePort.syncEngineConfig()
        enginePort.bumpNetworkEpoch("tor-mode")
        persistence.persistActiveProfile()
        refreshStatus()
    }

    fun disableTorMode() {
        val fallbackGlobal = _torState.value.previousGlobalProxyId
            ?.takeIf { id -> state.value.proxyProfiles.any { it.id == id } }
            ?: "direct"
        val restoredKillSwitch = previousKillSwitch
        val restoredFingerprint = previousFingerprint
        previousKillSwitch = null
        previousFingerprint = null
        _torState.update { it.copy(previousGlobalProxyId = null) }
        state.update { st ->
            val nextIncognito = if (st.incognitoDefaultProxyId == DefaultData.TOR_ORBOT_PROXY_ID) {
                "direct"
            } else {
                st.incognitoDefaultProxyId
            }
            val nextGlobal = if (st.globalProxyId == DefaultData.TOR_ORBOT_PROXY_ID) {
                fallbackGlobal
            } else {
                st.globalProxyId
            }
            st.copy(
                globalProxyId = nextGlobal,
                incognitoDefaultProxyId = nextIncognito,
                proxyKillSwitch = restoredKillSwitch ?: st.proxyKillSwitch,
                fingerprintConfig = restoredFingerprint ?: st.fingerprintConfig,
                statusBanner = appStr(R.string.tor_route_disabled, "Tor route disabled"),
            )
        }
        enginePort.syncBrowserTransport(state.value)
        enginePort.syncEngineConfig()
        enginePort.bumpNetworkEpoch("tor-disable")
        persistence.persistActiveProfile()
    }

    fun openOrbot(context: Context) {
        val intent = TorTransportHelper.buildOrbotLaunchIntent(context)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { state.setStatus(appStr(R.string.tor_open_orbot_failed, "Could not open Orbot")) }
    }

    private fun ensureTorProfile(profiles: List<ProxyProfile>): List<ProxyProfile> {
        if (profiles.any { it.id == DefaultData.TOR_ORBOT_PROXY_ID }) return profiles
        val builtinTor = DefaultData.defaultProxyProfiles.firstOrNull { it.id == DefaultData.TOR_ORBOT_PROXY_ID }
            ?: ProxyProfile(
                id = DefaultData.TOR_ORBOT_PROXY_ID,
                name = "Tor (Orbot SOCKS5)",
                protocol = ProxyProtocol.SOCKS5,
                host = TorTransportHelper.DEFAULT_TOR_SOCKS_HOST,
                port = TorTransportHelper.DEFAULT_TOR_SOCKS_PORT,
                countryCode = "TOR",
                reachable = false,
                testStatus = "Orbot 127.0.0.1:9050",
            )
        return profiles + builtinTor
    }

    private fun markTorProfileReachable(profileId: String, latencyMs: Long) {
        state.update { st ->
            if (st.activeProfileId != profileId) return@update st
            st.copy(
                proxyProfiles = st.proxyProfiles.map { profile ->
                    if (profile.id == DefaultData.TOR_ORBOT_PROXY_ID) {
                        profile.copy(
                            reachable = true,
                            latencyMs = latencyMs,
                            testStatus = appStr(
                                R.string.tor_status_latency_ms,
                                "%1\$s · %2\$d ms",
                                TOR_TEST_STATUS_ONLINE,
                                latencyMs,
                            ),
                        )
                    } else {
                        profile
                    }
                },
            )
        }
    }
}
