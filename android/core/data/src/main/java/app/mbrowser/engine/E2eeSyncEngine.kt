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
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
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
private const val DEFAULT_HTTP_PORT = 80
private const val DEFAULT_HTTPS_PORT = 443
private val SCHEME_PREFIX_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://)(.*)$")
private val SLOT_ID_REGEX = Regex("^[a-zA-Z0-9_-]{3,64}$")
private val ETAG_TOKEN_REGEX = Regex("^[!#\\x23-\\x7E]+$")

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
        require(parsed.userInfo == null && parsed.query == null && parsed.ref == null) {
            dataStr(
                R.string.sync_err_url_parts,
                "Sync Worker URL must not contain credentials, query parameters, or fragments.",
            )
        }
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
        return try {
            json.decodeFromString(plainBytes.decodeToString())
        } catch (_: SerializationException) {
            throw IllegalArgumentException(
                dataStr(R.string.backup_err_corrupt_enc_file, "Corrupted encrypted backup file."),
            )
        }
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
    }.onFailure { if (it is CancellationException) throw it }

    fun pull(
        request: CloudSyncRequest,
        resolveProxy: (String) -> Pair<Proxy, HttpProxyCredentials?> = { Proxy.NO_PROXY to null },
    ): CloudSyncPullResult = runCatching {
        val slotUrl = buildSlotUrl(request.endpointUrl, request.slotId, request.allowLoopbackHttp)
        val headers = buildAuthHeaders(request.bearerToken).toMutableMap()
        if (request.expectedRevision.isNotBlank()) {
            headers["If-None-Match"] = formatStrongEtagHeader(request.expectedRevision)
        }
        val response = ProxyHttpSyncTransport.execute(
            request = SyncHttpRequest(method = "GET", url = slotUrl, headers = headers),
            resolveProxy = resolveProxy,
        )
        interpretPullResponse(response, request.passphrase, request.slotId)
    }.onFailure { if (it is CancellationException) throw it }.getOrElse { err ->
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
            headers["If-Match"] = formatStrongEtagHeader(request.expectedRevision)
        } else {
            headers["If-None-Match"] = "*"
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
    }.onFailure { if (it is CancellationException) throw it }.getOrElse { err ->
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

    fun siteProxyRuleMergeKey(rule: SiteProxyRule): String =
        rule.domainPattern.trim().lowercase(Locale.ROOT)

    fun passwordMergeKey(entry: PasswordVaultEntry): String =
        "${entry.domain.trim().lowercase(Locale.ROOT)}|${entry.username.trim().lowercase(Locale.ROOT)}"

    fun mergePayloads(local: CloudSyncPayload, remote: CloudSyncPayload): CloudSyncPayload =
        mergeSyncPayloads(local, remote)

    fun canonicalizeSyncUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val schemeMatch = SCHEME_PREFIX_REGEX.matchEntire(trimmed) ?: return trimmed
        val scheme = schemeMatch.groupValues[1].lowercase(Locale.ROOT)
        val remainder = schemeMatch.groupValues[2]
        val slashIdx = remainder.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (slashIdx >= 0) remainder.substring(0, slashIdx) else remainder
        val rawSuffix = if (slashIdx >= 0) remainder.substring(slashIdx) else ""
        val suffix = if (rawSuffix.isEmpty() || rawSuffix.startsWith('?') || rawSuffix.startsWith('#')) {
            "/$rawSuffix"
        } else {
            rawSuffix
        }
        val atIdx = authority.lastIndexOf('@')
        val userInfo = if (atIdx >= 0) authority.substring(0, atIdx + 1) else ""
        val hostPort = if (atIdx >= 0) authority.substring(atIdx + 1) else authority
        val normalizedHostPort = normalizeHostPort(hostPort, scheme)
        return "$scheme$userInfo$normalizedHostPort$suffix"
    }

    private fun normalizeHostPort(hostPort: String, scheme: String): String {
        val defaultPort = when (scheme) {
            "http://" -> ":$DEFAULT_HTTP_PORT"
            "https://" -> ":$DEFAULT_HTTPS_PORT"
            else -> ""
        }
        if (hostPort.startsWith('[')) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket > 0) {
                val host = hostPort.substring(0, closeBracket + 1).lowercase(Locale.ROOT)
                val port = hostPort.substring(closeBracket + 1).let { if (it == defaultPort) "" else it }
                return host + port
            }
        }
        val colonIdx = hostPort.lastIndexOf(':')
        return if (colonIdx > 0) {
            val host = hostPort.substring(0, colonIdx).lowercase(Locale.ROOT)
            val port = hostPort.substring(colonIdx).let { if (it == defaultPort) "" else it }
            host + port
        } else {
            hostPort.lowercase(Locale.ROOT)
        }
    }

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

    internal fun formatStrongEtagHeader(rawRevision: String): String {
        val trimmed = rawRevision.trim()
        require(trimmed.isNotEmpty() && !trimmed.startsWith("W/") && !trimmed.startsWith("w/")) {
            dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header")
        }
        val unquoted = if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        require(unquoted.isNotEmpty() && '"' !in unquoted && ETAG_TOKEN_REGEX.matches(unquoted)) {
            dataStr(R.string.proxy_err_header_bad, "Invalid HTTP header")
        }
        return "\"$unquoted\""
    }

    private fun extractRevisionHeader(headers: Map<String, String>): String {
        val direct = headers["x-sync-revision"]?.trim().orEmpty()
        if (direct.isNotEmpty()) return direct
        val etag = headers["etag"]?.trim().orEmpty()
        if (etag.isEmpty() || etag.startsWith("W/") || etag.startsWith("w/")) return ""
        return etag.removeSurrounding("\"").trim()
    }
}
