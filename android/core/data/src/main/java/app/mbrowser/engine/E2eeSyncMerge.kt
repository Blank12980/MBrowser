package app.mbrowser.engine

import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.data.SyncedBookProgress
import app.mbrowser.data.TabGroup
import java.util.Locale

private const val DEFAULT_ZOOM_PCT = 100

internal fun mergeSyncPayloads(local: CloudSyncPayload, remote: CloudSyncPayload): CloudSyncPayload {
    val delBookmarks = mergeTombstones(local.deletedBookmarks, remote.deletedBookmarks)
    val delReading = mergeTombstones(local.deletedReadingList, remote.deletedReadingList)
    val delOpds = mergeTombstones(local.deletedOpdsCatalogs, remote.deletedOpdsCatalogs)
    val delGroups = mergeTombstones(local.deletedTabGroups, remote.deletedTabGroups)
    val delProxy = mergeTombstones(local.deletedSiteProxyRules, remote.deletedSiteProxyRules)
    val delZoom = mergeTombstones(local.deletedSiteZoomLevels, remote.deletedSiteZoomLevels)
    val delAdBlock = mergeTombstones(local.deletedAdBlockRules, remote.deletedAdBlockRules)
    val delPasswords = mergeTombstones(local.deletedPasswords, remote.deletedPasswords)
    return CloudSyncPayload(
        formatVersion = maxOf(local.formatVersion, remote.formatVersion),
        exportedAtMs = maxOf(local.exportedAtMs, remote.exportedAtMs),
        deviceLabel = local.deviceLabel.ifBlank { remote.deviceLabel },
        bookmarks = mergeBookmarks(local.bookmarks, remote.bookmarks, delBookmarks),
        readingList = mergeReadingList(local.readingList, remote.readingList, delReading),
        opdsCatalogs = mergeOpdsCatalogs(local.opdsCatalogs, remote.opdsCatalogs, delOpds),
        tabGroups = mergeTabGroups(local.tabGroups, remote.tabGroups, delGroups),
        siteProxyRules = mergeSiteProxyRules(local.siteProxyRules, remote.siteProxyRules, delProxy),
        siteZoomLevels = mergeSiteZoomLevels(local.siteZoomLevels, remote.siteZoomLevels, delZoom),
        adBlockCustomRules = (local.adBlockCustomRules + remote.adBlockCustomRules)
            .distinct()
            .filterNot { (delAdBlock[it] ?: 0L) > 0L },
        libraryBookProgress = mergeBookProgress(local.libraryBookProgress, remote.libraryBookProgress),
        passwords = mergePasswords(local.passwords, remote.passwords, delPasswords),
        deletedBookmarks = delBookmarks,
        deletedReadingList = delReading,
        deletedOpdsCatalogs = delOpds,
        deletedTabGroups = delGroups,
        deletedSiteProxyRules = delProxy,
        deletedSiteZoomLevels = delZoom,
        deletedAdBlockRules = delAdBlock,
        deletedPasswords = delPasswords,
    )
}

private fun mergeTombstones(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> {
    if (a.isEmpty()) return b
    if (b.isEmpty()) return a
    val out = LinkedHashMap<String, Long>(a)
    for ((k, v) in b) {
        val prev = out[k]
        if (prev == null || v > prev) out[k] = v
    }
    return out
}

private fun isTombstoned(tombstones: Map<String, Long>, keys: List<String>, itemTs: Long): Boolean {
    val newest = keys.filter { it.isNotEmpty() }.maxOfOrNull { tombstones[it] ?: -1L } ?: -1L
    return newest >= 0L && newest >= itemTs
}

private fun mergeTabGroups(
    local: List<TabGroup>,
    remote: List<TabGroup>,
    tombstones: Map<String, Long>,
): List<TabGroup> = (local + remote)
    .filterNot { (tombstones[it.id] ?: 0L) > 0L }
    .groupBy { it.id }
    .values
    .map { dupes -> dupes.reduce { acc, next -> if (tabGroupComparator.compare(acc, next) >= 0) acc else next } }

private val tabGroupComparator = compareBy<TabGroup>(
    { it.name },
    { it.colorKey },
    { it.collapsed },
    { it.id },
)

private fun mergeSiteProxyRules(
    local: List<SiteProxyRule>,
    remote: List<SiteProxyRule>,
    tombstones: Map<String, Long>,
): List<SiteProxyRule> = (local + remote)
    .filterNot { (tombstones[E2eeSyncEngine.siteProxyRuleMergeKey(it)] ?: 0L) > 0L }
    .groupBy(E2eeSyncEngine::siteProxyRuleMergeKey)
    .values
    .map { dupes -> dupes.reduce { acc, next -> if (siteProxyComparator.compare(acc, next) >= 0) acc else next } }

private val siteProxyComparator = compareBy<SiteProxyRule>(
    { it.proxyProfileId },
    { it.domainPattern },
)

private fun mergeSiteZoomLevels(
    local: Map<String, Int>,
    remote: Map<String, Int>,
    tombstones: Map<String, Long>,
): Map<String, Int> {
    val out = LinkedHashMap<String, Int>()
    val keys = (local.keys + remote.keys).filterNot { (tombstones[it] ?: 0L) > 0L }.sorted()
    for (k in keys) {
        val l = local[k]
        val r = remote[k]
        out[k] = when {
            l == null -> r ?: DEFAULT_ZOOM_PCT
            r == null -> l
            else -> if (kotlin.math.abs(l - DEFAULT_ZOOM_PCT) > kotlin.math.abs(r - DEFAULT_ZOOM_PCT)) l else maxOf(l, r)
        }
    }
    return out
}

private fun mergeBookmarks(
    local: List<BookmarkEntry>,
    remote: List<BookmarkEntry>,
    tombstones: Map<String, Long>,
): List<BookmarkEntry> {
    val byId = LinkedHashMap<String, BookmarkEntry>()
    val withoutId = mutableListOf<BookmarkEntry>()
    for (item in local + remote) {
        if (item.id.isBlank()) {
            withoutId += item
        } else {
            val prev = byId[item.id]
            byId[item.id] = if (prev == null) item else pickBookmarkWinner(prev, item)
        }
    }
    val byUrl = LinkedHashMap<String, BookmarkEntry>()
    for (item in byId.values + withoutId) {
        val key = E2eeSyncEngine.canonicalizeSyncUrl(item.url).ifBlank { item.id }
        val prev = byUrl[key]
        byUrl[key] = if (prev == null) item else pickBookmarkWinner(prev, item)
    }
    return byUrl.values.filterNot { item ->
        val key = E2eeSyncEngine.canonicalizeSyncUrl(item.url)
        isTombstoned(tombstones, listOf(item.id, key), maxOf(item.effectiveUpdatedAtMs, item.updatedAtMs, item.createdAtMs))
    }
}

private fun pickBookmarkWinner(a: BookmarkEntry, b: BookmarkEntry): BookmarkEntry =
    if (bookmarkComparator.compare(a, b) >= 0) a else b

private val bookmarkComparator = compareBy<BookmarkEntry>(
    { it.effectiveUpdatedAtMs },
    { it.updatedAtMs },
    { it.createdAtMs },
    { it.url },
    { it.title },
    { it.folder },
    { it.pinnedOnNewTab },
    { it.note },
    { it.tags.joinToString(",") },
    { it.id },
)

private fun mergeReadingList(
    local: List<ReadingListEntry>,
    remote: List<ReadingListEntry>,
    tombstones: Map<String, Long>,
): List<ReadingListEntry> {
    val localMap = LinkedHashMap<String, ReadingListEntry>()
    for (item in local) {
        val key = E2eeSyncEngine.canonicalizeSyncUrl(item.url).ifBlank { item.id }
        val prev = localMap[key]
        localMap[key] = if (prev == null) item else mergeSingleReadingPair(prev, item, preserveLocal = true)
    }
    val remoteMap = LinkedHashMap<String, ReadingListEntry>()
    for (item in remote) {
        val key = E2eeSyncEngine.canonicalizeSyncUrl(item.url).ifBlank { item.id }
        val prev = remoteMap[key]
        remoteMap[key] = if (prev == null) item else mergeSingleReadingPair(prev, item, preserveLocal = false)
    }
    val out = ArrayList<ReadingListEntry>(localMap.size + remoteMap.size)
    val seenKeys = HashSet<String>()
    for ((key, localItem) in localMap) {
        seenKeys += key
        val remoteItem = remoteMap[key]
        out += if (remoteItem == null) localItem else mergeSingleReadingPair(localItem, remoteItem, preserveLocal = true)
    }
    for ((key, remoteItem) in remoteMap) {
        if (key !in seenKeys) out += remoteItem.copy(offlineHtmlPath = "", offlineSizeKb = 0)
    }
    return out.filterNot { item ->
        val key = E2eeSyncEngine.canonicalizeSyncUrl(item.url)
        isTombstoned(tombstones, listOf(item.id, key), maxOf(item.savedAtMs, item.progressUpdatedAtMs))
    }
}

private fun mergeSingleReadingPair(
    a: ReadingListEntry,
    b: ReadingListEntry,
    preserveLocal: Boolean,
): ReadingListEntry {
    val metaWinner = if (readingMetaComparator.compare(a, b) >= 0) a else b
    val progressWinner = if (readingProgressComparator.compare(a, b) >= 0) a else b
    val text = metaWinner.offlineText.ifBlank { if (preserveLocal) a.offlineText else b.offlineText }
    return if (preserveLocal) {
        a.copy(
            url = metaWinner.url.ifBlank { a.url },
            title = metaWinner.title,
            excerpt = metaWinner.excerpt,
            offlineText = text,
            savedAtMs = metaWinner.savedAtMs,
            savedScrollPct = progressWinner.savedScrollPct,
            savedScrollY = progressWinner.savedScrollY,
            completed = progressWinner.completed,
            progressUpdatedAtMs = progressWinner.progressUpdatedAtMs,
        )
    } else {
        metaWinner.copy(
            offlineHtmlPath = "",
            offlineSizeKb = 0,
            offlineText = text,
            savedScrollPct = progressWinner.savedScrollPct,
            savedScrollY = progressWinner.savedScrollY,
            completed = progressWinner.completed,
            progressUpdatedAtMs = progressWinner.progressUpdatedAtMs,
        )
    }
}

private val readingMetaComparator = compareBy<ReadingListEntry>(
    { it.savedAtMs },
    { it.title },
    { it.excerpt },
    { it.id },
)

private val readingProgressComparator = compareBy<ReadingListEntry>(
    { it.progressUpdatedAtMs },
    { it.savedAtMs },
    { it.completed },
    { it.savedScrollPct },
    { it.savedScrollY },
    { it.title },
    { it.id },
)

private fun mergeOpdsCatalogs(
    local: List<OpdsCatalogEntry>,
    remote: List<OpdsCatalogEntry>,
    tombstones: Map<String, Long>,
): List<OpdsCatalogEntry> = (local + remote)
    .groupBy { E2eeSyncEngine.canonicalizeSyncUrl(it.url).ifBlank { it.id } }
    .values
    .map { dupes -> dupes.reduce { acc, next -> if (opdsComparator.compare(acc, next) >= 0) acc else next } }
    .filterNot { item ->
        val key = E2eeSyncEngine.canonicalizeSyncUrl(item.url)
        isTombstoned(tombstones, listOf(item.id, key), item.addedAtMs)
    }

private val opdsComparator = compareBy<OpdsCatalogEntry>(
    { it.addedAtMs },
    { it.title },
    { it.subtitle },
    { it.hasCredentials },
    { it.id },
)

private fun mergeBookProgress(
    local: List<SyncedBookProgress>,
    remote: List<SyncedBookProgress>,
): List<SyncedBookProgress> = (local + remote)
    .groupBy(::bookMergeKey)
    .values
    .map { dupes -> dupes.reduce(::mergeSyncedBookPair) }

private fun mergeSyncedBookPair(a: SyncedBookProgress, b: SyncedBookProgress): SyncedBookProgress {
    val progWinner = if (bookProgressComparator.compare(a, b) >= 0) a else b
    val metaWinner = if (compareBookMetadata(a, b) >= 0) a else b
    return progWinner.copy(
        shelf = metaWinner.shelf,
        favorite = metaWinner.favorite,
        metadataUpdatedAtMs = metaWinner.metadataUpdatedAtMs,
    )
}

private fun compareBookMetadata(a: SyncedBookProgress, b: SyncedBookProgress): Int {
    val cmp = a.metadataUpdatedAtMs.compareTo(b.metadataUpdatedAtMs)
    if (cmp != 0) return cmp
    if (a.metadataUpdatedAtMs == 0L && b.metadataUpdatedAtMs == 0L) {
        val openedCmp = a.lastOpenedAtMs.compareTo(b.lastOpenedAtMs)
        if (openedCmp != 0) return openedCmp
    }
    return bookMetaTieComparator.compare(a, b)
}

private val bookProgressComparator = compareBy<SyncedBookProgress>(
    { it.lastOpenedAtMs },
    { it.progressFraction },
    { it.currentLocationLabel },
    { it.id },
)

private val bookMetaTieComparator = compareBy<SyncedBookProgress>(
    { it.favorite },
    { it.shelf },
    { it.title },
    { it.author },
    { it.id },
)

private fun bookMergeKey(book: SyncedBookProgress): String {
    val stateId = book.bookStateId.trim()
    if (stateId.isNotEmpty()) return "state:$stateId"
    val title = book.title.trim().lowercase(Locale.ROOT)
    val author = book.author.trim().lowercase(Locale.ROOT)
    return "meta:$title|$author"
}

private fun mergePasswords(
    local: List<PasswordVaultEntry>,
    remote: List<PasswordVaultEntry>,
    tombstones: Map<String, Long>,
): List<PasswordVaultEntry> = (local + remote)
    .groupBy(E2eeSyncEngine::passwordMergeKey)
    .values
    .map { dupes -> dupes.reduce { acc, next -> if (passwordComparator.compare(acc, next) >= 0) acc else next } }
    .filterNot { item ->
        isTombstoned(tombstones, listOf(item.id, E2eeSyncEngine.passwordMergeKey(item)), item.updatedAtMs)
    }

private val passwordComparator = compareBy<PasswordVaultEntry>(
    { it.updatedAtMs },
    { it.password },
    { it.note },
    { it.domain },
    { it.username },
    { it.id },
)
