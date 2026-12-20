package app.mbrowser.engine

import app.mbrowser.core.data.R
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.CloudSyncPayload
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.data.PasswordVaultEntry
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.data.SiteProxyRule
import app.mbrowser.data.SyncedBookProgress
import app.mbrowser.data.TabGroup
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.Proxy
import java.net.URL
import java.util.Locale

private const val HTTP_OK = 200
private const val HTTP_NOT_MODIFIED = 304
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_NOT_FOUND = 404
private const val HTTP_PRECONDITION_FAILED = 412
private const val HTTP_PAYLOAD_TOO_LARGE = 413
private const val HASH_MULTIPLIER = 31
private val SCHEME_PREFIX_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://)(.*)$")
private val SLOT_ID_REGEX = Regex("^[a-zA-Z0-9_-]{3,64}$")

data class CloudSyncRequest(
    val endpointUrl: String,
    val slotId: String,
    val bearerToken: String,
    val passphrase: String,
    val expectedRevision: String = "",
    val allowLoopbackHttp: Boolean = false,
)

data class CloudSyncPullResult(
    val status: PullStatus,
    val revision: String = "",
    val payload: CloudSyncPayload? = null,
    val errorMessage: String? = null,
) {
    enum class PullStatus { FOUND, NOT_FOUND, NOT_MODIFIED, ERROR }
}

data class CloudSyncPushResult(
    val status: PushStatus,
    val revision: String = "",
    val sizeBytes: Int = 0,
    val errorMessage: String? = null,
) {
    enum class PushStatus { UPLOADED, CONFLICT, ERROR }
}

data class CloudSyncOutcome(
    val success: Boolean,
    val revision: String = "",
    val mergedPayload: CloudSyncPayload? = null,
    val message: String,
)

/**
 * Zero-knowledge E2EE cloud sync client compatible with `workers/sync-gateway`.
 * All snapshots are encrypted locally with [BackupVaultCrypto] (AES-256-GCM) before leaving the device.
 */
object E2eeSyncEngine {
    private val loopbackHosts = setOf("127.0.0.1", "localhost", "::1")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun normalizeEndpointUrl(rawUrl: String, allowLoopbackHttp: Boolean = false): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { dataStr(R.string.sync_err_url_missing, "Specify the Sync Worker URL.") }
        val parsed = URL(trimmed)
        val proto = parsed.protocol.lowercase(Locale.ROOT)
        val host = parsed.host.orEmpty().lowercase(Locale.ROOT).removeSurrounding("[", "]")
        val isLocalDebug = allowLoopbackHttp && proto == "http" && host in loopbackHosts
        require(proto == "https" || isLocalDebug) {
            dataStr(
                R.string.sync_err_https_required,
                "Cloud sync requires HTTPS (HTTP is allowed only for localhost in debug builds).",
            )
        }
        require(host.isNotBlank()) { dataStr(R.string.sync_err_bad_host, "Invalid Sync Worker host.") }
        return trimmed
    }

    fun validateSlotId(slotId: String): String {
        val clean = slotId.trim()
        require(SLOT_ID_REGEX.matches(clean)) {
            dataStr(
                R.string.sync_err_slot_format,
                "Slot ID must be 3–64 characters: a-z, A-Z, 0-9, _, -.",
            )
        }
        return clean
    }

    fun encryptPayload(payload: CloudSyncPayload, passphrase: String, slotId: String = ""): ByteArray {
        val rawJson = json.encodeToString(payload).encodeToByteArray()
        val aad = if (slotId.isNotBlank()) "sync:${validateSlotId(slotId)}" else ""
        return BackupVaultCrypto.encryptBytes(rawJson, passphrase, aadContext = aad)
    }

    fun decryptPayload(ciphertext: ByteArray, passphrase: String, slotId: String = ""): CloudSyncPayload {
        val aad = if (slotId.isNotBlank()) "sync:${validateSlotId(slotId)}" else ""
        val plainBytes = BackupVaultCrypto.decryptBytes(ciphertext, passphrase, aadContext = aad)
        return json.decodeFromString(plainBytes.decodeToString())
    }

    fun checkHealth(
        endpointUrl: String,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?> = { Proxy.NO_PROXY to null },
        allowLoopbackHttp: Boolean = false,
    ): Result<String> = runCatching {
        val base = normalizeEndpointUrl(endpointUrl, allowLoopbackHttp)
        val response = ProxyHttpSyncTransport.execute(
            request = SyncHttpRequest(method = "GET", url = "$base/v1/health"),
            resolveProxy = resolveProxy,
        )
        if (response.statusCode != HTTP_OK) {
            throw IOException(
                dataStr(R.string.sync_gateway_status, "Sync Gateway returned %1\$d", response.statusCode),
            )
        }
        dataStr(R.string.sync_gateway_ok, "Sync Gateway reachable (HTTP 200)")
    }

    fun pull(
        request: CloudSyncRequest,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?> = { Proxy.NO_PROXY to null },
    ): CloudSyncPullResult = runCatching {
        val slotUrl = buildSlotUrl(request.endpointUrl, request.slotId, request.allowLoopbackHttp)
        val headers = buildAuthHeaders(request.bearerToken).toMutableMap()
        if (request.expectedRevision.isNotBlank()) {
            headers["If-None-Match"] = request.expectedRevision
        }
        val response = ProxyHttpSyncTransport.execute(
            request = SyncHttpRequest(method = "GET", url = slotUrl, headers = headers),
            resolveProxy = resolveProxy,
        )
        interpretPullResponse(response, request.passphrase, request.slotId)
    }.getOrElse { err ->
        CloudSyncPullResult(
            status = CloudSyncPullResult.PullStatus.ERROR,
            errorMessage = err.message ?: dataStr(
                R.string.sync_err_download_snapshot,
                "Failed to download sync snapshot",
            ),
        )
    }

    fun push(
        request: CloudSyncRequest,
        payload: CloudSyncPayload,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?> = { Proxy.NO_PROXY to null },
    ): CloudSyncPushResult = runCatching {
        val slotUrl = buildSlotUrl(request.endpointUrl, request.slotId, request.allowLoopbackHttp)
        require(request.bearerToken.isNotBlank()) {
            dataStr(R.string.sync_err_bearer_missing, "Specify the Sync Worker Bearer access token.")
        }
        val ciphertext = encryptPayload(payload, request.passphrase, request.slotId)
        val headers = buildAuthHeaders(request.bearerToken).toMutableMap()
        headers["Content-Type"] = "application/octet-stream"
        if (request.expectedRevision.isNotBlank()) {
            headers["If-Match"] = request.expectedRevision
        }
        val response = ProxyHttpSyncTransport.execute(
            request = SyncHttpRequest(
                method = "PUT",
                url = slotUrl,
                headers = headers,
                bodyBytes = ciphertext,
            ),
            resolveProxy = resolveProxy,
        )
        interpretPushResponse(response, ciphertext.size)
    }.getOrElse { err ->
        CloudSyncPushResult(
            status = CloudSyncPushResult.PushStatus.ERROR,
            errorMessage = err.message ?: dataStr(
                R.string.sync_err_upload_snapshot,
                "Failed to upload sync snapshot",
            ),
        )
    }

    fun syncBidirectional(
        request: CloudSyncRequest,
        localPayload: CloudSyncPayload,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?> = { Proxy.NO_PROXY to null },
    ): CloudSyncOutcome {
        val pullFirst = pull(request.copy(expectedRevision = ""), resolveProxy)
        if (pullFirst.status == CloudSyncPullResult.PullStatus.ERROR) {
            return CloudSyncOutcome(
                false,
                message = pullFirst.errorMessage ?: dataStr(R.string.sync_err_read_slot, "Failed to read sync slot"),
            )
        }
        val mergedInitial = pullFirst.payload?.let { mergePayloads(localPayload, it) } ?: localPayload
        val pushFirst = push(request.copy(expectedRevision = pullFirst.revision), mergedInitial, resolveProxy)
        if (pushFirst.status == CloudSyncPushResult.PushStatus.UPLOADED) {
            return CloudSyncOutcome(
                success = true,
                revision = pushFirst.revision,
                mergedPayload = mergedInitial,
                message = dataStr(R.string.sync_done_bytes, "E2EE sync complete (%1\$d B)", pushFirst.sizeBytes),
            )
        }
        if (pushFirst.status != CloudSyncPushResult.PushStatus.CONFLICT) {
            return CloudSyncOutcome(
                false,
                message = pushFirst.errorMessage ?: dataStr(R.string.sync_err_push, "Failed to upload snapshot"),
            )
        }
        return retrySyncAfterConflict(request, localPayload, resolveProxy)
    }

    private fun retrySyncAfterConflict(
        request: CloudSyncRequest,
        localPayload: CloudSyncPayload,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?>,
    ): CloudSyncOutcome {
        val pullLatest = pull(request.copy(expectedRevision = ""), resolveProxy)
        if (pullLatest.status == CloudSyncPullResult.PullStatus.ERROR) {
            return CloudSyncOutcome(
                false,
                message = pullLatest.errorMessage ?: dataStr(R.string.sync_err_revision_conflict, "Revision conflict"),
            )
        }
        val mergedLatest = pullLatest.payload?.let { mergePayloads(localPayload, it) } ?: localPayload
        val pushRetry = push(request.copy(expectedRevision = pullLatest.revision), mergedLatest, resolveProxy)
        return if (pushRetry.status == CloudSyncPushResult.PushStatus.UPLOADED) {
            CloudSyncOutcome(
                success = true,
                revision = pushRetry.revision,
                mergedPayload = mergedLatest,
                message = dataStr(
                    R.string.sync_done_merged_bytes,
                    "E2EE sync complete after merge (%1\$d B)",
                    pushRetry.sizeBytes,
                ),
            )
        } else {
            CloudSyncOutcome(
                false,
                message = pushRetry.errorMessage ?: dataStr(
                    R.string.sync_err_conflict_unresolved,
                    "Failed to resolve revision conflict",
                ),
            )
        }
    }

    fun mergePayloads(local: CloudSyncPayload, remote: CloudSyncPayload): CloudSyncPayload = CloudSyncPayload(
        formatVersion = maxOf(local.formatVersion, remote.formatVersion),
        exportedAtMs = maxOf(local.exportedAtMs, remote.exportedAtMs),
        deviceLabel = local.deviceLabel.ifBlank { remote.deviceLabel },
        bookmarks = mergeBookmarks(local.bookmarks, remote.bookmarks),
        readingList = mergeReadingList(local.readingList, remote.readingList),
        opdsCatalogs = mergeOpdsCatalogs(local.opdsCatalogs, remote.opdsCatalogs),
        tabGroups = (local.tabGroups + remote.tabGroups).distinctBy { it.id },
        siteProxyRules = (local.siteProxyRules + remote.siteProxyRules)
            .distinctBy { "${it.domainPattern.lowercase(Locale.ROOT)}|${it.proxyProfileId}" },
        siteZoomLevels = remote.siteZoomLevels + local.siteZoomLevels,
        adBlockCustomRules = (local.adBlockCustomRules + remote.adBlockCustomRules).distinct(),
        libraryBookProgress = mergeBookProgress(local.libraryBookProgress, remote.libraryBookProgress),
        passwords = mergePasswords(local.passwords, remote.passwords),
    )

    fun canonicalizeSyncUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val schemeMatch = SCHEME_PREFIX_REGEX.matchEntire(trimmed) ?: return trimmed
        val scheme = schemeMatch.groupValues[1].lowercase(Locale.ROOT)
        val remainder = schemeMatch.groupValues[2]
        val slashIdx = remainder.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (slashIdx >= 0) remainder.substring(0, slashIdx) else remainder
        val suffix = if (slashIdx >= 0) remainder.substring(slashIdx) else ""
        val atIdx = authority.lastIndexOf('@')
        val userInfo = if (atIdx >= 0) authority.substring(0, atIdx + 1) else ""
        val hostPort = if (atIdx >= 0) authority.substring(atIdx + 1) else authority
        val normalizedHostPort = normalizeHostPort(hostPort)
        return "$scheme$userInfo$normalizedHostPort$suffix"
    }

    private fun normalizeHostPort(hostPort: String): String {
        if (hostPort.startsWith('[')) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket > 0) {
                val host = hostPort.substring(0, closeBracket + 1).lowercase(Locale.ROOT)
                return host + hostPort.substring(closeBracket + 1)
            }
        }
        val colonIdx = hostPort.lastIndexOf(':')
        return if (colonIdx > 0) {
            hostPort.substring(0, colonIdx).lowercase(Locale.ROOT) + hostPort.substring(colonIdx)
        } else {
            hostPort.lowercase(Locale.ROOT)
        }
    }

    private fun mergeBookmarks(
        local: List<BookmarkEntry>,
        remote: List<BookmarkEntry>,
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
            val key = canonicalizeSyncUrl(item.url).ifBlank { item.id }
            val prev = byUrl[key]
            byUrl[key] = if (prev == null) item else pickBookmarkWinner(prev, item)
        }
        return byUrl.values.toList()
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
    ): List<ReadingListEntry> {
        val localMap = LinkedHashMap<String, ReadingListEntry>()
        for (item in local) {
            val key = canonicalizeSyncUrl(item.url).ifBlank { item.id }
            val prev = localMap[key]
            localMap[key] = if (prev == null) item else mergeSingleReadingPair(prev, item, preserveLocal = true)
        }
        val remoteMap = LinkedHashMap<String, ReadingListEntry>()
        for (item in remote) {
            val key = canonicalizeSyncUrl(item.url).ifBlank { item.id }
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
            if (key !in seenKeys) {
                out += remoteItem.copy(offlineHtmlPath = "", offlineSizeKb = 0)
            }
        }
        return out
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
    ): List<OpdsCatalogEntry> = (local + remote)
        .groupBy { canonicalizeSyncUrl(it.url).ifBlank { it.id } }
        .values
        .map { dupes ->
            dupes.reduce { acc, next ->
                if (opdsComparator.compare(acc, next) >= 0) acc else next
            }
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
        .groupBy { bookMergeKey(it) }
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
        return "meta:$title|$author|${book.id.hashCode() * HASH_MULTIPLIER}"
    }

    private fun mergePasswords(
        local: List<PasswordVaultEntry>,
        remote: List<PasswordVaultEntry>,
    ): List<PasswordVaultEntry> = (local + remote)
        .groupBy { "${it.domain.trim().lowercase(Locale.ROOT)}|${it.username}" }
        .values
        .map { dupes ->
            dupes.reduce { acc, next ->
                if (passwordComparator.compare(acc, next) >= 0) acc else next
            }
        }

    private val passwordComparator = compareBy<PasswordVaultEntry>(
        { it.updatedAtMs },
        { it.password },
        { it.note },
        { it.domain },
        { it.username },
        { it.id },
    )

    private fun interpretPullResponse(
        response: SyncHttpResponse,
        passphrase: String,
        slotId: String,
    ): CloudSyncPullResult = when (response.statusCode) {
        HTTP_NOT_FOUND -> CloudSyncPullResult(CloudSyncPullResult.PullStatus.NOT_FOUND)
        HTTP_NOT_MODIFIED -> CloudSyncPullResult(
            CloudSyncPullResult.PullStatus.NOT_MODIFIED,
            revision = extractRevisionHeader(response.headers),
        )
        HTTP_UNAUTHORIZED -> CloudSyncPullResult(
            CloudSyncPullResult.PullStatus.ERROR,
            errorMessage = dataStr(R.string.sync_err_401, "Rejected by server (401): check Bearer token"),
        )
        HTTP_OK -> {
            val payload = decryptPayload(response.bodyBytes, passphrase, slotId)
            CloudSyncPullResult(
                status = CloudSyncPullResult.PullStatus.FOUND,
                revision = extractRevisionHeader(response.headers),
                payload = payload,
            )
        }
        else -> CloudSyncPullResult(
            CloudSyncPullResult.PullStatus.ERROR,
            errorMessage = dataStr(R.string.sync_err_http_server, "Server error (HTTP %1\$d)", response.statusCode),
        )
    }

    private fun interpretPushResponse(
        response: SyncHttpResponse,
        uploadedBytes: Int,
    ): CloudSyncPushResult = when (response.statusCode) {
        HTTP_OK -> {
            val rev = extractRevisionHeader(response.headers)
            CloudSyncPushResult(CloudSyncPushResult.PushStatus.UPLOADED, revision = rev, sizeBytes = uploadedBytes)
        }
        HTTP_PRECONDITION_FAILED -> CloudSyncPushResult(
            CloudSyncPushResult.PushStatus.CONFLICT,
            revision = extractRevisionHeader(response.headers),
            errorMessage = dataStr(R.string.sync_err_412, "Server has a newer revision (HTTP 412)"),
        )
        HTTP_UNAUTHORIZED -> CloudSyncPushResult(
            CloudSyncPushResult.PushStatus.ERROR,
            errorMessage = dataStr(R.string.sync_err_401, "Rejected by server (401): check Bearer token"),
        )
        HTTP_PAYLOAD_TOO_LARGE -> CloudSyncPushResult(
            CloudSyncPushResult.PushStatus.ERROR,
            errorMessage = dataStr(R.string.sync_err_413, "Snapshot exceeds server size limit (413)"),
        )
        else -> CloudSyncPushResult(
            CloudSyncPushResult.PushStatus.ERROR,
            errorMessage = dataStr(R.string.sync_err_push_http, "Upload failed (HTTP %1\$d)", response.statusCode),
        )
    }

    private fun buildSlotUrl(endpointUrl: String, slotId: String, allowLoopbackHttp: Boolean): String {
        val base = normalizeEndpointUrl(endpointUrl, allowLoopbackHttp)
        val slot = validateSlotId(slotId)
        return "$base/v1/sync/$slot"
    }

    private fun buildAuthHeaders(bearerToken: String): Map<String, String> {
        require(bearerToken.isNotBlank()) {
            dataStr(R.string.sync_err_bearer_missing, "Specify the Sync Worker Bearer access token.")
        }
        return mapOf("Authorization" to "Bearer ${bearerToken.trim()}")
    }

    private fun extractRevisionHeader(headers: Map<String, String>): String {
        val direct = headers["x-sync-revision"]?.trim().orEmpty()
        if (direct.isNotEmpty()) return direct
        return headers["etag"]?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
    }
}
