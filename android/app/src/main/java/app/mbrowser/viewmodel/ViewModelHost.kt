package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.HttpFileTransfer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Proxy

private const val DEFAULT_PROXY_GET_MAX_BYTES = 8 * 1024 * 1024
private const val HTTP_NOT_IMPLEMENTED = 501

/**
 * Shared reactive state container passed to domain coordinators so coordinators can update
 * [MBrowserUiState] cleanly without holding a back-reference to [MBrowserViewModel].
 */
internal class UiStateHolder(initial: MBrowserUiState = MBrowserUiState()) {
    private val _state = MutableStateFlow(initial)
    val flow: StateFlow<MBrowserUiState> = _state.asStateFlow()
    var value: MBrowserUiState
        get() = _state.value
        set(next) {
            _state.value = next
        }

    fun update(transform: (MBrowserUiState) -> MBrowserUiState) {
        _state.update(transform)
    }

    fun setStatus(message: String?) {
        _state.update { it.copy(statusBanner = message) }
    }
}

internal interface ProfilePersistencePort {
    var suppressPersistenceForPendingRestart: Boolean
    fun persistActiveProfile(immediate: Boolean = false)
    suspend fun flushActiveProfileAndWait(): Boolean = true
    fun cancelPendingPersist()
    fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String)
    fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState
    fun loadPasswords(profileId: String): List<PasswordVaultEntry>
    fun deleteProfileFiles(profileId: String)
    fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>)
    fun cacheDirectoryPath(profileId: String): String
    fun saveOpdsCredentials(profileId: String, catalogId: String, username: String, password: String) = Unit
    fun loadOpdsCredentials(profileId: String, catalogId: String): Pair<String, String>? = null
    fun removeOpdsCredentials(profileId: String, catalogId: String) = Unit
    fun saveCloudSyncSecrets(profileId: String, bearerToken: String, passphrase: String) = Unit
    fun loadCloudSyncSecrets(profileId: String): Pair<String, String> = "" to ""
    fun clearCloudSyncSecrets(profileId: String) = Unit
}

internal interface AppEventLogger {
    fun log(category: String, level: String, message: String, metadata: Map<String, String> = emptyMap())
    fun notifyStatus(message: String)
}

internal interface ProxyResolutionPort {
    fun resolveEffectiveProxyForUrl(
        url: String,
        incognito: Boolean = false,
        documentUrl: String? = null,
        privateProxyEnabled: Boolean = false,
        state: MBrowserUiState,
    ): ProxyProfile?

    fun modelTransferOptions(url: String, state: MBrowserUiState): HttpFileTransfer.Options

    fun fetchBytesWithProxy(
        url: String,
        incognito: Boolean = false,
        imageDocumentUrl: String? = null,
        imageReferrerPolicy: String = "",
        maxBytes: Int = Int.MAX_VALUE,
        bypassCache: Boolean = false,
    ): Pair<ByteArray, String>?

    fun fetchHttpGetWithProxy(
        url: String,
        headers: Map<String, String> = emptyMap(),
        incognito: Boolean = false,
        maxBytes: Int = DEFAULT_PROXY_GET_MAX_BYTES,
    ): app.mbrowser.engine.ProxyHttpGetResponse = app.mbrowser.engine.ProxyHttpGetResponse(
        statusCode = HTTP_NOT_IMPLEMENTED,
        finalUrl = url,
        headers = emptyMap(),
        bodyBytes = ByteArray(0),
    )
}

internal interface AiRuntimeResolverPort {
    fun resolveModelRuntime(model: app.mbrowser.data.AiModelConfig, state: MBrowserUiState): ResolvedAiModelRuntime?
    fun resolveFeatureModels(
        feature: app.mbrowser.data.AiRoutingFeature,
        state: MBrowserUiState,
    ): Pair<ResolvedAiModelRuntime?, ResolvedAiModelRuntime?>
    fun resolveJavaProxyForRuntime(rt: ResolvedAiModelRuntime): Pair<Proxy, app.mbrowser.engine.HttpProxyCredentials?>
}
