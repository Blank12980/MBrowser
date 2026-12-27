package app.mbrowser.data

import kotlinx.serialization.Serializable

/**
 * Per-profile settings and last known revision for self-hosted Cloudflare Workers E2EE sync.
 * Secrets (bearer token and E2EE passphrase) are stored separately in [SecureVault].
 */
@Serializable
data class CloudSyncConfig(
    val endpointUrl: String = "",
    val slotId: String = "default",
    val includeBookmarks: Boolean = true,
    val includeReadingList: Boolean = true,
    val includeLibraryMetadata: Boolean = true,
    val includeOpdsCatalogs: Boolean = true,
    val includeProxyAndZoomRules: Boolean = true,
    val includeAdBlockCustomRules: Boolean = true,
    val includePasswords: Boolean = false,
    val lastRevision: String = "",
    val lastSyncedAtMs: Long = 0L,
)

@Serializable
data class SyncedBookProgress(
    val id: String,
    val bookStateId: String = "",
    val title: String,
    val author: String = "",
    val shelf: String = "Читаю",
    val favorite: Boolean = false,
    val progressFraction: Float = 0f,
    val currentLocationLabel: String = "",
    val lastOpenedAtMs: Long = 0L,
    val metadataUpdatedAtMs: Long = 0L,
)

@Serializable
data class CloudSyncPayload(
    val formatVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val deviceLabel: String = "",
    val bookmarks: List<BookmarkEntry> = emptyList(),
    val readingList: List<ReadingListEntry> = emptyList(),
    val opdsCatalogs: List<OpdsCatalogEntry> = emptyList(),
    val tabGroups: List<TabGroup> = emptyList(),
    val siteProxyRules: List<SiteProxyRule> = emptyList(),
    val siteZoomLevels: Map<String, Int> = emptyMap(),
    val adBlockCustomRules: List<String> = emptyList(),
    val libraryBookProgress: List<SyncedBookProgress> = emptyList(),
    val passwords: List<PasswordVaultEntry> = emptyList(),
    val deletedBookmarks: Map<String, Long> = emptyMap(),
    val deletedReadingList: Map<String, Long> = emptyMap(),
    val deletedOpdsCatalogs: Map<String, Long> = emptyMap(),
    val deletedTabGroups: Map<String, Long> = emptyMap(),
    val deletedSiteProxyRules: Map<String, Long> = emptyMap(),
    val deletedSiteZoomLevels: Map<String, Long> = emptyMap(),
    val deletedAdBlockRules: Map<String, Long> = emptyMap(),
    val deletedPasswords: Map<String, Long> = emptyMap(),
)
