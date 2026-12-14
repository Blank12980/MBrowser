package app.mbrowser.viewmodel

import android.os.Build
import app.mbrowser.BuildConfig
import app.mbrowser.R
import app.mbrowser.data.CloudSyncConfig
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.ProxyProfile
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.SyncedBookProgress
import app.mbrowser.engine.CloudSyncPullResult
import app.mbrowser.engine.CloudSyncPushResult
import app.mbrowser.engine.CloudSyncRequest
import app.mbrowser.engine.E2eeSyncEngine
import app.mbrowser.engine.HttpProxyCredentials
import app.mbrowser.engine.appStr
import app.mbrowser.engine.proxyEndpointHost
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Proxy

private const val PASSPHRASE_MIN_CHARS = 12

data class CloudSyncUiState(
    val isBusy: Boolean = false,
    val hasSavedToken: Boolean = false,
    val hasSavedPassphrase: Boolean = false,
    val healthSummary: String? = null,
    val lastStatus: String? = null,
    val errorMessage: String? = null,
)

/**
 * Coordinates end-to-end encrypted profile synchronization with a self-hosted Cloudflare Workers
 * sync gateway, routing traffic through MBrowser's configured proxy profile.
 */
class CloudSyncCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val syncEngineConfig: () -> Unit,
    private val saveMergedPasswords: (String, List<PasswordVaultEntry>) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isPasswordsUnlocked: () -> Boolean = { true },
) {
    private val _syncState = MutableStateFlow(CloudSyncUiState())
    val syncState: StateFlow<CloudSyncUiState> = _syncState.asStateFlow()

    fun refreshSecretsStatus() {
        val profileId = state.value.activeProfileId
        scope.launch(ioDispatcher) {
            val (token, pass) = persistence.loadCloudSyncSecrets(profileId)
            _syncState.update {
                it.copy(
                    hasSavedToken = token.isNotBlank(),
                    hasSavedPassphrase = pass.length >= PASSPHRASE_MIN_CHARS,
                )
            }
        }
    }

    fun updateConfig(update: CloudSyncConfig.() -> CloudSyncConfig) {
        state.update { it.copy(cloudSyncConfig = it.cloudSyncConfig.update()) }
        persistence.persistActiveProfile()
    }

    fun saveSecrets(bearerToken: String, passphrase: String) {
        val cleanToken = bearerToken.trim()
        if (passphrase.isNotEmpty() && passphrase.length < PASSPHRASE_MIN_CHARS) {
            _syncState.update {
                it.copy(
                    errorMessage = appStr(
                        R.string.sync_key_min_length,
                        "E2EE encryption key must be at least %1\$d characters.",
                        PASSPHRASE_MIN_CHARS,
                    ),
                )
            }
            return
        }
        val profileId = state.value.activeProfileId
        scope.launch(ioDispatcher) {
            persistence.saveCloudSyncSecrets(profileId, cleanToken, passphrase)
            _syncState.update {
                it.copy(
                    hasSavedToken = cleanToken.isNotBlank(),
                    hasSavedPassphrase = passphrase.length >= PASSPHRASE_MIN_CHARS,
                    errorMessage = null,
                    lastStatus = appStr(
                        R.string.sync_secrets_saved,
                        "Token and E2EE key saved in SecureVault",
                    ),
                )
            }
        }
    }

    fun clearSecrets() {
        val profileId = state.value.activeProfileId
        scope.launch(ioDispatcher) {
            persistence.clearCloudSyncSecrets(profileId)
            _syncState.update {
                it.copy(
                    hasSavedToken = false,
                    hasSavedPassphrase = false,
                    errorMessage = null,
                    lastStatus = appStr(R.string.sync_secrets_cleared, "Sync secrets removed from SecureVault"),
                )
            }
        }
    }

    fun testConnection() {
        val snapshot = state.value
        val endpoint = snapshot.cloudSyncConfig.endpointUrl
        _syncState.update { it.copy(isBusy = true, errorMessage = null, healthSummary = null) }
        scope.launch(ioDispatcher) {
            val result = E2eeSyncEngine.checkHealth(
                endpointUrl = endpoint,
                resolveProxy = { targetUrl -> resolveJavaProxy(targetUrl, snapshot) },
                allowLoopbackHttp = BuildConfig.DEBUG,
            )
            result.fold(
                onSuccess = { msg ->
                    _syncState.update { it.copy(isBusy = false, healthSummary = msg, errorMessage = null) }
                },
                onFailure = { err ->
                    _syncState.update {
                        it.copy(
                            isBusy = false,
                            healthSummary = null,
                            errorMessage = err.message ?: appStr(
                                R.string.sync_worker_connect_failed,
                                "Could not connect to Sync Worker",
                            ),
                        )
                    }
                },
            )
        }
    }

    fun syncNow() {
        launchSyncOperation { st, req, localPayload ->
            val outcome = E2eeSyncEngine.syncBidirectional(req, localPayload) { url ->
                resolveJavaProxy(url, st)
            }
            val merged = outcome.mergedPayload
            if (!outcome.success || merged == null) {
                SyncOperationResult(errorMessage = outcome.message)
            } else {
                applyMergedPayload(st.activeProfileId, st.cloudSyncConfig, merged, outcome.revision)
                SyncOperationResult(statusMessage = outcome.message)
            }
        }
    }

    fun pushOnly() {
        launchSyncOperation { st, req, localPayload ->
            val res = E2eeSyncEngine.push(req, localPayload) { url -> resolveJavaProxy(url, st) }
            when (res.status) {
                CloudSyncPushResult.PushStatus.UPLOADED -> {
                    updateSyncStamp(res.revision)
                    SyncOperationResult(
                        statusMessage = appStr(
                            R.string.sync_pushed_slot_bytes,
                            "Uploaded to slot (%1\$d B)",
                            res.sizeBytes,
                        ),
                    )
                }
                else -> SyncOperationResult(
                    errorMessage = res.errorMessage ?: appStr(R.string.sync_push_error, "Upload error"),
                )
            }
        }
    }

    fun pullAndMerge() {
        launchSyncOperation { st, req, localPayload ->
            val res = E2eeSyncEngine.pull(req.copy(expectedRevision = "")) { url -> resolveJavaProxy(url, st) }
            when (res.status) {
                CloudSyncPullResult.PullStatus.FOUND -> {
                    val remote = res.payload ?: return@launchSyncOperation SyncOperationResult(
                        errorMessage = appStr(R.string.sync_empty_snapshot, "Empty snapshot"),
                    )
                    val merged = E2eeSyncEngine.mergePayloads(localPayload, remote)
                    applyMergedPayload(st.activeProfileId, st.cloudSyncConfig, merged, res.revision)
                    SyncOperationResult(
                        statusMessage = appStr(R.string.sync_pulled_merged, "Downloaded and merged with cloud slot"),
                    )
                }
                CloudSyncPullResult.PullStatus.NOT_FOUND ->
                    SyncOperationResult(errorMessage = appStr(R.string.sync_slot_empty_404, "Server slot is still empty (404)"))
                else -> SyncOperationResult(
                    errorMessage = res.errorMessage ?: appStr(R.string.sync_pull_error, "Download error"),
                )
            }
        }
    }

    private data class SyncOperationResult(
        val statusMessage: String? = null,
        val errorMessage: String? = null,
    )

    private fun launchSyncOperation(
        block: (MBrowserUiState, CloudSyncRequest, CloudSyncPayload) -> SyncOperationResult,
    ) {
        if (_syncState.value.isBusy) return
        val snapshot = state.value
        if (snapshot.cloudSyncConfig.includePasswords && !isPasswordsUnlocked()) {
            _syncState.update {
                it.copy(
                    errorMessage = appStr(
                        R.string.sync_unlock_passwords_first,
                        "Unlock passwords with biometrics before syncing passwords.",
                    ),
                )
            }
            return
        }
        _syncState.update { it.copy(isBusy = true, errorMessage = null, lastStatus = null) }
        scope.launch(ioDispatcher) {
            val (token, passphrase) = persistence.loadCloudSyncSecrets(snapshot.activeProfileId)
            if (token.isBlank() || passphrase.length < PASSPHRASE_MIN_CHARS) {
                _syncState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = appStr(
                            R.string.sync_save_token_and_key_first,
                            "Save the Bearer token and E2EE key first (min. %1\$d chars).",
                            PASSPHRASE_MIN_CHARS,
                        ),
                    )
                }
                return@launch
            }
            val cfg = snapshot.cloudSyncConfig
            val request = CloudSyncRequest(
                endpointUrl = cfg.endpointUrl,
                slotId = cfg.slotId,
                bearerToken = token,
                passphrase = passphrase,
                expectedRevision = cfg.lastRevision,
                allowLoopbackHttp = BuildConfig.DEBUG,
            )
            val localPayload = buildLocalPayload(snapshot)
            val result = block(snapshot, request, localPayload)
            _syncState.update {
                it.copy(
                    isBusy = false,
                    lastStatus = result.statusMessage,
                    errorMessage = result.errorMessage,
                )
            }
        }
    }

    private fun buildLocalPayload(st: MBrowserUiState): CloudSyncPayload {
        val cfg = st.cloudSyncConfig
        return CloudSyncPayload(
            exportedAtMs = System.currentTimeMillis(),
            deviceLabel = Build.MODEL.orEmpty(),
            bookmarks = if (cfg.includeBookmarks) st.bookmarks else emptyList(),
            readingList = if (cfg.includeReadingList) st.readingList else emptyList(),
            opdsCatalogs = if (cfg.includeOpdsCatalogs) st.opdsCatalogs else emptyList(),
            tabGroups = if (cfg.includeBookmarks) st.tabGroups else emptyList(),
            siteProxyRules = if (cfg.includeProxyAndZoomRules) st.siteProxyRules else emptyList(),
            siteZoomLevels = if (cfg.includeProxyAndZoomRules) st.siteZoomLevels else emptyMap(),
            adBlockCustomRules = if (cfg.includeAdBlockCustomRules) st.adBlockConfig.customRules else emptyList(),
            libraryBookProgress = if (cfg.includeLibraryMetadata) st.libraryBooks.map(::toSyncedBook) else emptyList(),
            passwords = if (cfg.includePasswords) persistence.loadPasswords(st.activeProfileId) else emptyList(),
        )
    }

    private fun applyMergedPayload(
        profileId: String,
        cfg: CloudSyncConfig,
        merged: CloudSyncPayload,
        revision: String,
    ) {
        val nowMs = System.currentTimeMillis()
        if (cfg.includePasswords && merged.passwords.isNotEmpty()) {
            saveMergedPasswords(profileId, merged.passwords)
        }
        state.update { st ->
            st.copy(
                bookmarks = if (cfg.includeBookmarks) merged.bookmarks else st.bookmarks,
                tabGroups = if (cfg.includeBookmarks && merged.tabGroups.isNotEmpty()) merged.tabGroups else st.tabGroups,
                readingList = if (cfg.includeReadingList) merged.readingList else st.readingList,
                opdsCatalogs = if (cfg.includeOpdsCatalogs) merged.opdsCatalogs else st.opdsCatalogs,
                siteProxyRules = if (cfg.includeProxyAndZoomRules) merged.siteProxyRules else st.siteProxyRules,
                siteZoomLevels = if (cfg.includeProxyAndZoomRules) merged.siteZoomLevels else st.siteZoomLevels,
                adBlockConfig = if (cfg.includeAdBlockCustomRules) {
                    st.adBlockConfig.copy(customRules = merged.adBlockCustomRules)
                } else st.adBlockConfig,
                libraryBooks = if (cfg.includeLibraryMetadata) {
                    applySyncedBookProgress(st.libraryBooks, merged.libraryBookProgress)
                } else st.libraryBooks,
                passwords = if (cfg.includePasswords) merged.passwords else st.passwords,
                cloudSyncConfig = st.cloudSyncConfig.copy(lastRevision = revision, lastSyncedAtMs = nowMs),
                statusBanner = appStr(R.string.sync_e2ee_completed, "E2EE sync complete"),
            )
        }
        syncEngineConfig()
        persistence.persistActiveProfile(immediate = true)
    }

    private fun updateSyncStamp(revision: String) {
        val nowMs = System.currentTimeMillis()
        state.update { st ->
            st.copy(cloudSyncConfig = st.cloudSyncConfig.copy(lastRevision = revision, lastSyncedAtMs = nowMs))
        }
        persistence.persistActiveProfile(immediate = true)
    }

    private fun resolveJavaProxy(
        url: String,
        snapshot: MBrowserUiState,
    ): Pair<Proxy, HttpProxyCredentials?> {
        val profile: ProxyProfile = proxyPort.resolveEffectiveProxyForUrl(
            url = url,
            incognito = false,
            documentUrl = null,
            privateProxyEnabled = false,
            state = snapshot,
        ) ?: return Proxy.NO_PROXY to null
        val proxy = Proxy(
            if (profile.protocol == ProxyProtocol.SOCKS5) Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(proxyEndpointHost(profile.host), profile.port),
        )
        val creds = profile.takeIf { it.username.isNotBlank() }?.let { HttpProxyCredentials(it.username, it.password) }
        return proxy to creds
    }

    private fun toSyncedBook(book: LibraryBookEntry): SyncedBookProgress = SyncedBookProgress(
        id = book.id,
        bookStateId = book.bookStateId,
        title = book.title,
        author = book.author,
        shelf = book.shelf,
        favorite = book.favorite,
        progressFraction = book.progressFraction,
        currentLocationLabel = book.currentLocationLabel,
        lastOpenedAtMs = book.lastOpenedAtMs,
    )

    private fun applySyncedBookProgress(
        local: List<LibraryBookEntry>,
        synced: List<SyncedBookProgress>,
    ): List<LibraryBookEntry> {
        if (synced.isEmpty()) return local
        val byStateId = synced.filter { it.bookStateId.isNotBlank() }.associateBy { it.bookStateId }
        val byTitle = synced.associateBy { "${it.title.lowercase()}|${it.author.lowercase()}" }
        return local.map { item ->
            val match = byStateId[item.bookStateId] ?: byTitle["${item.title.lowercase()}|${item.author.lowercase()}"]
            if (match != null && match.lastOpenedAtMs >= item.lastOpenedAtMs) {
                item.copy(
                    shelf = match.shelf,
                    favorite = match.favorite,
                    progressFraction = maxOf(item.progressFraction, match.progressFraction),
                    currentLocationLabel = match.currentLocationLabel.ifBlank { item.currentLocationLabel },
                    lastOpenedAtMs = match.lastOpenedAtMs,
                )
            } else {
                item
            }
        }
    }
}
