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
private const val MAX_SYNC_OFFLINE_TEXT_PER_ITEM = 2_000
private const val MAX_SYNC_OFFLINE_TEXT_TOTAL = 200_000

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
    private val saveMergedPasswords: (String, (List<PasswordVaultEntry>) -> List<PasswordVaultEntry>) -> List<PasswordVaultEntry>,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isPasswordsUnlocked: () -> Boolean = { true },
) {
    private val _syncState = MutableStateFlow(CloudSyncUiState())
    val syncState: StateFlow<CloudSyncUiState> = _syncState.asStateFlow()

    fun clearTransientState() {
        _syncState.value = CloudSyncUiState()
    }

    fun refreshSecretsStatus() {
        val profileId = state.value.activeProfileId
        scope.launch(ioDispatcher) {
            val (token, pass) = persistence.loadCloudSyncSecrets(profileId)
            if (state.value.activeProfileId != profileId) return@launch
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
        if (cleanToken.isEmpty() && passphrase.isEmpty()) return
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
            val (effectiveToken, effectivePass) = persistence.loadCloudSyncSecrets(profileId)
            if (state.value.activeProfileId != profileId) return@launch
            _syncState.update {
                it.copy(
                    hasSavedToken = effectiveToken.isNotBlank(),
                    hasSavedPassphrase = effectivePass.length >= PASSPHRASE_MIN_CHARS,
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
            if (state.value.activeProfileId != profileId) return@launch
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
        if (_syncState.value.isBusy) return
        val snapshot = state.value
        val profileId = snapshot.activeProfileId
        val endpoint = snapshot.cloudSyncConfig.endpointUrl
        _syncState.update { it.copy(isBusy = true, errorMessage = null, healthSummary = null) }
        scope.launch(ioDispatcher) {
            try {
                val result = E2eeSyncEngine.checkHealth(
                    endpointUrl = endpoint,
                    resolveProxy = { targetUrl -> resolveJavaProxy(targetUrl, snapshot) },
                    allowLoopbackHttp = BuildConfig.DEBUG,
                )
                if (state.value.activeProfileId != profileId) return@launch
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
            } finally {
                if (state.value.activeProfileId == profileId) {
                    _syncState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    fun syncNow() {
        launchSyncOperation { st, basePw, req, localPayload ->
            val outcome = E2eeSyncEngine.syncBidirectional(req, localPayload) { url ->
                resolveJavaProxy(url, st)
            }
            val merged = outcome.mergedPayload
            if (!outcome.success || merged == null) {
                SyncOperationResult(errorMessage = outcome.message)
            } else {
                applyMergedPayload(st.activeProfileId, st, basePw, merged, outcome.revision)
                SyncOperationResult(statusMessage = outcome.message)
            }
        }
    }

    fun pushOnly() {
        launchSyncOperation { st, _, req, localPayload ->
            val res = E2eeSyncEngine.push(req, localPayload) { url -> resolveJavaProxy(url, st) }
            when (res.status) {
                CloudSyncPushResult.PushStatus.UPLOADED -> {
                    updateSyncStamp(st.activeProfileId, res.revision)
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
        launchSyncOperation { st, basePw, req, localPayload ->
            val res = E2eeSyncEngine.pull(req.copy(expectedRevision = "")) { url -> resolveJavaProxy(url, st) }
            when (res.status) {
                CloudSyncPullResult.PullStatus.FOUND -> {
                    val remote = res.payload ?: return@launchSyncOperation SyncOperationResult(
                        errorMessage = appStr(R.string.sync_empty_snapshot, "Empty snapshot"),
                    )
                    val merged = E2eeSyncEngine.mergePayloads(localPayload, remote)
                    applyMergedPayload(st.activeProfileId, st, basePw, merged, res.revision)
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
        block: (MBrowserUiState, List<PasswordVaultEntry>, CloudSyncRequest, CloudSyncPayload) -> SyncOperationResult,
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
        val profileId = snapshot.activeProfileId
        _syncState.update { it.copy(isBusy = true, errorMessage = null, lastStatus = null) }
        scope.launch(ioDispatcher) {
            try {
                val (token, passphrase) = persistence.loadCloudSyncSecrets(profileId)
                val request = buildSyncRequestOrReport(snapshot, profileId, token, passphrase) ?: return@launch
                val cfg = snapshot.cloudSyncConfig
                val baselinePasswords = if (cfg.includePasswords) persistence.loadPasswords(profileId) else emptyList()
                val localPayload = buildLocalPayload(snapshot, baselinePasswords)
                val result = block(snapshot, baselinePasswords, request, localPayload)
                if (state.value.activeProfileId == profileId) {
                    _syncState.update {
                        it.copy(
                            isBusy = false,
                            lastStatus = result.statusMessage,
                            errorMessage = result.errorMessage,
                        )
                    }
                }
            } finally {
                if (state.value.activeProfileId == profileId) {
                    _syncState.update { it.copy(isBusy = false) }
                }
            }
        }
    }

    private fun buildSyncRequestOrReport(
        snapshot: MBrowserUiState,
        profileId: String,
        token: String,
        passphrase: String,
    ): CloudSyncRequest? {
        if (state.value.activeProfileId != profileId) return null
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
            return null
        }
        val cfg = snapshot.cloudSyncConfig
        return CloudSyncRequest(
            endpointUrl = cfg.endpointUrl,
            slotId = cfg.slotId,
            bearerToken = token,
            passphrase = passphrase,
            expectedRevision = cfg.lastRevision,
            allowLoopbackHttp = BuildConfig.DEBUG,
        )
    }

    private fun buildLocalPayload(
        st: MBrowserUiState,
        loadedPasswords: List<PasswordVaultEntry>,
    ): CloudSyncPayload {
        val cfg = st.cloudSyncConfig
        return CloudSyncPayload(
            exportedAtMs = System.currentTimeMillis(),
            deviceLabel = Build.MODEL.orEmpty(),
            bookmarks = if (cfg.includeBookmarks) st.bookmarks else emptyList(),
            readingList = if (cfg.includeReadingList) {
                var remainingChars = MAX_SYNC_OFFLINE_TEXT_TOTAL
                st.readingList.map { item ->
                    val budgeted = if (remainingChars > 0 && item.offlineText.isNotEmpty()) {
                        val slice = item.offlineText.take(minOf(MAX_SYNC_OFFLINE_TEXT_PER_ITEM, remainingChars))
                        remainingChars -= slice.length
                        slice
                    } else {
                        ""
                    }
                    item.copy(offlineHtmlPath = "", offlineSizeKb = 0, offlineText = budgeted)
                }
            } else emptyList(),
            opdsCatalogs = if (cfg.includeOpdsCatalogs) st.opdsCatalogs else emptyList(),
            tabGroups = if (cfg.includeBookmarks) st.tabGroups else emptyList(),
            siteProxyRules = if (cfg.includeProxyAndZoomRules) st.siteProxyRules else emptyList(),
            siteZoomLevels = if (cfg.includeProxyAndZoomRules) st.siteZoomLevels else emptyMap(),
            adBlockCustomRules = if (cfg.includeAdBlockCustomRules) st.adBlockConfig.customRules else emptyList(),
            libraryBookProgress = if (cfg.includeLibraryMetadata) st.libraryBooks.map(::toSyncedBook) else emptyList(),
            passwords = loadedPasswords,
        )
    }

    private fun applyMergedPayload(
        profileId: String,
        baseline: MBrowserUiState,
        baselinePasswords: List<PasswordVaultEntry>,
        merged: CloudSyncPayload,
        revision: String,
    ) {
        val cfg = baseline.cloudSyncConfig
        val nowMs = System.currentTimeMillis()
        val reconciledPasswords = if (cfg.includePasswords) {
            saveMergedPasswords(profileId) { livePasswords ->
                reconcilePasswordEntries(livePasswords, baselinePasswords, merged.passwords)
            }
        } else null
        state.update { st ->
            if (st.activeProfileId != profileId) return@update st
            reconcileStateWithSyncedPayload(st, baseline, merged, cfg, reconciledPasswords, revision, nowMs)
        }
        if (state.value.activeProfileId == profileId) {
            syncEngineConfig()
            persistence.persistActiveProfile(immediate = true)
        }
    }

    private fun updateSyncStamp(profileId: String, revision: String) {
        val nowMs = System.currentTimeMillis()
        state.update { st ->
            if (st.activeProfileId != profileId) return@update st
            st.copy(cloudSyncConfig = st.cloudSyncConfig.copy(lastRevision = revision, lastSyncedAtMs = nowMs))
        }
        if (state.value.activeProfileId == profileId) {
            persistence.persistActiveProfile(immediate = true)
        }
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
        metadataUpdatedAtMs = book.metadataUpdatedAtMs,
    )
}

internal fun reconcileStateWithSyncedPayload(
    live: MBrowserUiState,
    baseline: MBrowserUiState,
    merged: CloudSyncPayload,
    cfg: CloudSyncConfig,
    reconciledPasswords: List<PasswordVaultEntry>?,
    revision: String,
    nowMs: Long,
): MBrowserUiState = live.copy(
    bookmarks = if (cfg.includeBookmarks) {
        reconcileTimestampedItems(
            live.bookmarks,
            baseline.bookmarks,
            merged.bookmarks,
            { it.id },
            { E2eeSyncEngine.canonicalizeSyncUrl(it.url).ifBlank { it.id } },
        ) { l, r -> E2eeSyncEngine.mergePayloads(CloudSyncPayload(bookmarks = l), CloudSyncPayload(bookmarks = r)).bookmarks }
    } else live.bookmarks,
    tabGroups = if (cfg.includeBookmarks && merged.tabGroups.isNotEmpty()) {
        reconcileByKey(live.tabGroups, baseline.tabGroups, merged.tabGroups) { it.id }
    } else live.tabGroups,
    readingList = if (cfg.includeReadingList) {
        reconcileTimestampedItems(
            live.readingList,
            baseline.readingList,
            merged.readingList,
            { it.id },
            { E2eeSyncEngine.canonicalizeSyncUrl(it.url).ifBlank { it.id } },
        ) { l, r -> E2eeSyncEngine.mergePayloads(CloudSyncPayload(readingList = l), CloudSyncPayload(readingList = r)).readingList }
    } else live.readingList,
    opdsCatalogs = if (cfg.includeOpdsCatalogs) {
        reconcileTimestampedItems(
            live.opdsCatalogs,
            baseline.opdsCatalogs,
            merged.opdsCatalogs,
            { it.id },
            { E2eeSyncEngine.canonicalizeSyncUrl(it.url).ifBlank { it.id } },
        ) { l, r -> E2eeSyncEngine.mergePayloads(CloudSyncPayload(opdsCatalogs = l), CloudSyncPayload(opdsCatalogs = r)).opdsCatalogs }
    } else live.opdsCatalogs,
    siteProxyRules = if (cfg.includeProxyAndZoomRules) {
        reconcileByKey(live.siteProxyRules, baseline.siteProxyRules, merged.siteProxyRules, E2eeSyncEngine::siteProxyRuleMergeKey)
    } else live.siteProxyRules,
    siteZoomLevels = if (cfg.includeProxyAndZoomRules) {
        reconcileMap(live.siteZoomLevels, baseline.siteZoomLevels, merged.siteZoomLevels)
    } else live.siteZoomLevels,
    adBlockConfig = if (cfg.includeAdBlockCustomRules) {
        val nextRules = reconcileByKey(
            live.adBlockConfig.customRules,
            baseline.adBlockConfig.customRules,
            merged.adBlockCustomRules,
        ) { it }
        live.adBlockConfig.copy(customRules = nextRules)
    } else live.adBlockConfig,
    libraryBooks = if (cfg.includeLibraryMetadata) {
        applySyncedBookProgress(live.libraryBooks, merged.libraryBookProgress)
    } else live.libraryBooks,
    passwords = reconciledPasswords ?: live.passwords,
    cloudSyncConfig = live.cloudSyncConfig.copy(lastRevision = revision, lastSyncedAtMs = nowMs),
    statusBanner = appStr(R.string.sync_e2ee_completed, "E2EE sync complete"),
)

internal fun reconcilePasswordEntries(
    live: List<PasswordVaultEntry>,
    baseline: List<PasswordVaultEntry>,
    merged: List<PasswordVaultEntry>,
): List<PasswordVaultEntry> = reconcileTimestampedItems(
    live = live,
    baseline = baseline,
    merged = merged,
    idOf = { it.id },
    keyOf = E2eeSyncEngine::passwordMergeKey,
    mergePair = { l, r -> E2eeSyncEngine.mergePayloads(CloudSyncPayload(passwords = l), CloudSyncPayload(passwords = r)).passwords },
)

private fun <T> reconcileTimestampedItems(
    live: List<T>,
    baseline: List<T>,
    merged: List<T>,
    idOf: (T) -> String,
    keyOf: (T) -> String,
    mergePair: (List<T>, List<T>) -> List<T>,
): List<T> {
    val liveIds = live.mapTo(HashSet(), idOf)
    val liveKeys = live.mapTo(HashSet(), keyOf)
    val deletedIds = baseline.map(idOf).filterTo(HashSet()) { it !in liveIds }
    val deletedKeys = baseline.map(keyOf).filterTo(HashSet()) { it !in liveKeys }
    val filteredMerged = merged.filter { item -> idOf(item) !in deletedIds && keyOf(item) !in deletedKeys }
    return mergePair(live, filteredMerged)
}

private fun <T> pickRemoteIfUnchanged(live: T, base: T?, merged: T?): T {
    val remoteChanged = base != null && merged != null && merged != base
    return if (remoteChanged && live == base) merged else live
}

private fun <T> reconcileByKey(
    live: List<T>,
    baseline: List<T>,
    merged: List<T>,
    keyOf: (T) -> String,
): List<T> {
    val baseByKey = baseline.associateBy(keyOf)
    val mergedByKey = merged.associateBy(keyOf)
    val liveKeys = live.mapTo(HashSet(), keyOf)
    val updatedLive = live.map { item ->
        val k = keyOf(item)
        pickRemoteIfUnchanged(item, baseByKey[k], mergedByKey[k])
    }
    val remoteAdditions = merged.filter { item ->
        val k = keyOf(item)
        k !in baseByKey && k !in liveKeys
    }
    return updatedLive + remoteAdditions
}

private fun reconcileMap(
    live: Map<String, Int>,
    baseline: Map<String, Int>,
    merged: Map<String, Int>,
): Map<String, Int> {
    val out = linkedMapOf<String, Int>()
    for ((k, liveVal) in live) {
        out[k] = pickRemoteIfUnchanged(liveVal, baseline[k], merged[k])
    }
    for ((k, v) in merged) {
        if (k !in baseline && k !in live) out[k] = v
    }
    return out
}

internal fun applySyncedBookProgress(
    local: List<LibraryBookEntry>,
    synced: List<SyncedBookProgress>,
): List<LibraryBookEntry> {
    if (synced.isEmpty()) return local
    val byStateId = synced.filter { it.bookStateId.isNotBlank() }.associateBy { it.bookStateId }
    val byTitle = synced.associateBy { "${it.title.lowercase()}|${it.author.lowercase()}" }
    return local.map { item ->
        val match = byStateId[item.bookStateId] ?: byTitle["${item.title.lowercase()}|${item.author.lowercase()}"]
            ?: return@map item
        mergeSingleBookProgress(item, match)
    }
}

private fun mergeSingleBookProgress(
    item: LibraryBookEntry,
    match: SyncedBookProgress,
): LibraryBookEntry {
    val progressWins = match.lastOpenedAtMs > item.lastOpenedAtMs || (
        match.lastOpenedAtMs == item.lastOpenedAtMs &&
            compareBookProgressFields(match, item) > 0
        )
    val hasMetaStamp = match.metadataUpdatedAtMs > 0L || item.metadataUpdatedAtMs > 0L
    val metaWins = if (hasMetaStamp) {
        match.metadataUpdatedAtMs > item.metadataUpdatedAtMs || (
            match.metadataUpdatedAtMs == item.metadataUpdatedAtMs &&
                compareBookMetaFields(match, item) > 0
            )
    } else {
        progressWins
    }
    return item.copy(
        progressFraction = if (progressWins) match.progressFraction else item.progressFraction,
        currentLocationLabel = if (progressWins) match.currentLocationLabel else item.currentLocationLabel,
        lastOpenedAtMs = if (progressWins) match.lastOpenedAtMs else item.lastOpenedAtMs,
        shelf = if (metaWins) match.shelf else item.shelf,
        favorite = if (metaWins) match.favorite else item.favorite,
        metadataUpdatedAtMs = if (metaWins) match.metadataUpdatedAtMs else item.metadataUpdatedAtMs,
    )
}

private fun compareBookProgressFields(remote: SyncedBookProgress, local: LibraryBookEntry): Int {
    val fracCmp = remote.progressFraction.compareTo(local.progressFraction)
    if (fracCmp != 0) return fracCmp
    val locCmp = remote.currentLocationLabel.compareTo(local.currentLocationLabel)
    if (locCmp != 0) return locCmp
    return remote.id.compareTo(local.id)
}

private fun compareBookMetaFields(remote: SyncedBookProgress, local: LibraryBookEntry): Int {
    val favCmp = remote.favorite.compareTo(local.favorite)
    if (favCmp != 0) return favCmp
    val shelfCmp = remote.shelf.compareTo(local.shelf)
    if (shelfCmp != 0) return shelfCmp
    return remote.id.compareTo(local.id)
}

