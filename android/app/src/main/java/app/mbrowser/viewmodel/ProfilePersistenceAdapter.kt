package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserProfile
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.ProfileStateWriter
import app.mbrowser.data.clearCloudSyncSecrets
import app.mbrowser.data.loadCloudSyncSecrets
import app.mbrowser.data.loadOpdsCredentials
import app.mbrowser.data.removeOpdsCredentials
import app.mbrowser.data.saveCloudSyncSecrets
import app.mbrowser.data.saveOpdsCredentials
import app.mbrowser.rust.withinImageBudget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Bridges [MBrowserRepository] and [ProfileStateWriter] for active profile snapshot persistence,
 * debounced persistence scheduling, and cross-coordinator [ProfilePersistencePort] access.
 */
internal class ProfilePersistenceAdapter(
    private val repo: MBrowserRepository,
    private val stateHolder: UiStateHolder,
    private val scope: CoroutineScope,
) : ProfilePersistencePort {
    private val writer = ProfileStateWriter(repo::saveProfileState)
    private var debouncedPersistJob: Job? = null
    private var lastQueuedKey: Pair<String, PersistedProfileState>? = null

    @Volatile
    override var suppressPersistenceForPendingRestart: Boolean = false

    override suspend fun flushActiveProfileAndWait(): Boolean = flushNowAndWait(immediateSnapshot = true)

    suspend fun flushNowAndWait(immediateSnapshot: Boolean = true): Boolean {
        if (suppressPersistenceForPendingRestart) return false
        if (immediateSnapshot) {
            val st = stateHolder.value
            val snapshot = buildSnapshot(st)
            synchronized(this) { lastQueuedKey = st.activeProfileId to snapshot }
            return writer.flushNowAndWait(st.activeProfileId, snapshot)
        }
        return writer.flushNowAndWait()
    }

    override fun persistActiveProfile(immediate: Boolean) {
        if (suppressPersistenceForPendingRestart) return
        val st = stateHolder.value
        val snapshot = buildSnapshot(st)
        synchronized(this) {
            if (immediate) {
                lastQueuedKey = st.activeProfileId to snapshot
                writer.flushNow(st.activeProfileId, snapshot)
            } else {
                val candidate = st.activeProfileId to snapshot
                if (lastQueuedKey == candidate) return
                lastQueuedKey = candidate
                writer.enqueue(st.activeProfileId, snapshot)
            }
        }
    }

    private fun buildSnapshot(st: MBrowserUiState): PersistedProfileState = PersistedProfileState(
        tabs = st.tabs.filterNot { it.incognito }.map { if (it.readerMode) it.copy(readerMode = false) else it },
        closedTabs = st.closedTabs.filterNot { it.tab.incognito }.map { rec ->
            if (rec.tab.readerMode) rec.copy(tab = rec.tab.copy(readerMode = false)) else rec
        },
        activeTabId = st.activeTabId.takeUnless { st.activeTab.incognito }
            ?: st.tabs.firstOrNull { !it.incognito }?.id.orEmpty(),
        tabGroups = st.tabGroups,
        bookmarks = st.bookmarks,
        libraryBooks = st.libraryBooks,
        readingList = st.readingList,
        history = st.history,
        downloads = st.downloads.filterNot { it.notificationPrivate },
        proxyProfiles = st.proxyProfiles,
        siteProxyRules = st.siteProxyRules,
        globalProxyId = st.globalProxyId,
        incognitoDefaultProxyId = st.incognitoDefaultProxyId,
        proxyKillSwitch = st.proxyKillSwitch,
        adBlockConfig = st.adBlockConfig,
        fingerprintConfig = st.fingerprintConfig,
        cameraPrivacyConfig = st.cameraPrivacyConfig,
        sitePermissions = st.sitePermissions,
        aiProviders = st.aiProviders,
        aiApiKeys = st.aiApiKeys,
        aiModels = st.aiModels,
        ttsVoices = st.ttsVoices,
        aiFeatureRouting = st.aiFeatureRouting,
        concurrencySettings = st.concurrencySettings,
        aiLogs = st.aiLogs.take(AiModelsCoordinator.MAX_AI_LOG_ENTRIES).withinImageBudget(),
        logVisibility = st.logVisibility,
        readerPreferences = st.readerPreferences,
        customization = st.customization,
        ocrSettings = st.ocrSettings,
        translationSettings = st.translationSettings,
        agentConversations = st.agentConversations.take(MAX_SAVED_CONVERSATIONS),
        activeConversationId = st.activeAgentConversationId.takeIf { id -> st.agentConversations.any { it.id == id } },
        siteCachedImageHosts = st.siteCachedImageHosts,
        siteZoomLevels = st.siteZoomLevels,
        opdsCatalogs = st.opdsCatalogs,
        cloudSyncConfig = st.cloudSyncConfig,
    )

    fun scheduleDebouncedPersist() {
        debouncedPersistJob?.cancel()
        debouncedPersistJob = scope.launch {
            delay(DEBOUNCE_PERSIST_MS)
            persistActiveProfile()
        }
    }

    override fun cancelPendingPersist() {
        debouncedPersistJob?.cancel()
    }

    override fun saveProfiles(profiles: List<BrowserProfile>, activeProfileId: String) =
        repo.saveProfiles(profiles, activeProfileId)

    override fun loadLatestProfileState(profile: BrowserProfile): PersistedProfileState =
        writer.latest(profile.id) ?: repo.loadProfileState(profile)

    override fun loadPasswords(profileId: String): List<PasswordVaultEntry> = repo.loadPasswords(profileId)

    override fun deleteProfileFiles(profileId: String) = repo.deleteProfileFiles(profileId)

    override fun pruneTabSessionStates(profileId: String, activeTabIds: Set<String>) =
        repo.pruneTabSessionStates(profileId, activeTabIds)

    override fun cacheDirectoryPath(profileId: String): String = repo.cacheDirectoryPath(profileId)

    override fun saveOpdsCredentials(profileId: String, catalogId: String, username: String, password: String) =
        repo.saveOpdsCredentials(profileId, catalogId, username, password)

    override fun loadOpdsCredentials(profileId: String, catalogId: String): Pair<String, String>? =
        repo.loadOpdsCredentials(profileId, catalogId)

    override fun removeOpdsCredentials(profileId: String, catalogId: String) =
        repo.removeOpdsCredentials(profileId, catalogId)

    override fun saveCloudSyncSecrets(profileId: String, bearerToken: String, passphrase: String) =
        repo.saveCloudSyncSecrets(profileId, bearerToken, passphrase)

    override fun loadCloudSyncSecrets(profileId: String): Pair<String, String> =
        repo.loadCloudSyncSecrets(profileId)

    override fun clearCloudSyncSecrets(profileId: String) =
        repo.clearCloudSyncSecrets(profileId)

    fun close() = writer.close()

    private companion object {
        const val DEBOUNCE_PERSIST_MS = 450L
        const val MAX_SAVED_CONVERSATIONS = 40
    }
}
