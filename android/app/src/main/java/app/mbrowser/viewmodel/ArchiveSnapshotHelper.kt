package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.engine.ProxyRouteBlocked
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.work.WorkManager
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.ArchiveWorkInput
import app.mbrowser.engine.DownloadManagerEngine
import app.mbrowser.engine.DownloadNotifications
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.OfflinePageFiles
import app.mbrowser.engine.PageArchiveWorker
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.appStr
import app.mbrowser.engine.isSupportedImageFilename
import app.mbrowser.engine.supportsLocalDocument
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.screens.mimeTypeForFilename
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID


internal data class OfflineOrigin(
    val tabId: String,
    val screen: MBrowserScreen,
    val stack: List<MBrowserScreen>,
    val wasHome: Boolean,
    val libraryTab: LibrarySubTab,
)


internal object ArchiveSnapshotHelper {
    private const val MILLIS_PER_HOUR = 3_600_000L
    private const val ASSET_FETCH_CONCURRENCY = 4
    private const val MAX_ASSET_BYTES = 12 * 1024 * 1024
    private const val MAX_FALLBACK_BUDGET = 24L * 1024L * 1024L

    suspend fun resolvePendingSnapshotAssets(
        st: MBrowserUiState,
        proxyPort: ProxyResolutionPort,
        ioDispatcher: CoroutineDispatcher,
        tab: BrowserTabState,
        snapshot: JSONObject,
        pending: JSONArray,
        extractImagesSeparately: Boolean,
    ) {
        val sourceUrl = tab.offlineSourceUrl ?: snapshot.optString("url").ifBlank { tab.url }
        val host = runCatching { Uri.parse(sourceUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val ttlMs = st.concurrencySettings.cacheTtlHours.coerceAtLeast(1).toLong() * MILLIS_PER_HOUR
        val sem = Semaphore(ASSET_FETCH_CONCURRENCY)
        val entries = (0 until pending.length()).mapNotNull { i ->
            pending.optJSONObject(i)?.let { obj ->
                val token = obj.optString("token")
                val url = obj.optString("url")
                val refPolicy = obj.optString("referrerPolicy")
                if (token.isNotBlank() && url.isNotBlank()) Triple(token, url, refPolicy) else null
            }
        }
        val fetchedResults = coroutineScope {
            entries.map { (token, url, refPolicy) ->
                async(ioDispatcher) {
                    sem.withPermit { fetchSnapshotAsset(st, proxyPort, tab, host, ttlMs, sourceUrl, token, url, refPolicy) }
                }
            }.awaitAll()
        }
        applyResolvedSnapshotAssets(snapshot, fetchedResults, extractImagesSeparately)
    }

    private fun isAllowedSnapshotAssetUrl(st: MBrowserUiState, tab: BrowserTabState, sourceUrl: String, url: String): Boolean {
        val parsed = runCatching { java.net.URL(url) }.getOrNull() ?: return false
        if (parsed.protocol !in setOf("http", "https")) return false
        val route = runCatching {
            st.proxyRouting().resolve(url, tab.incognito, tab.incognitoProxyEnabled, sourceUrl)
        }.getOrNull() ?: return false
        if (route.blocked) return false
        return route.profile != null || app.mbrowser.engine.NetworkAddressPolicy.isLexicallyPublicHost(parsed.host)
    }

    private fun fetchSnapshotAsset(
        st: MBrowserUiState,
        proxyPort: ProxyResolutionPort,
        tab: BrowserTabState,
        host: String,
        ttlMs: Long,
        sourceUrl: String,
        token: String,
        url: String,
        refPolicy: String,
    ): Pair<String, Pair<ByteArray, String>?> {
        if (!isAllowedSnapshotAssetUrl(st, tab, sourceUrl, url)) return token to null
        val fromCache = if (!tab.incognito && host.isNotBlank()) {
            runCatching {
                val raw = RustBridge.cacheGet(host, SiteImageCacheCodec.cacheKey(url), ttlMs)
                if (raw.isNotEmpty()) SiteImageCacheCodec.decode(raw)?.let { it.second to it.first } else null
            }.getOrNull()
        } else null
        val fetched = fromCache ?: proxyPort.fetchBytesWithProxy(
            url = url,
            incognito = tab.incognito,
            imageDocumentUrl = sourceUrl,
            imageReferrerPolicy = refPolicy,
            maxBytes = MAX_ASSET_BYTES,
        ) ?: return token to null
        val bytes = fetched.first
        if (bytes.isEmpty()) return token to null
        val detectedMime = OfflinePageFiles.detectOfflineImageMime(bytes, fetched.second) ?: run {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            bounds.outMimeType?.takeIf { it.startsWith("image/", ignoreCase = true) }
        } ?: return token to null
        return token to (bytes to detectedMime)
    }

    private fun applyResolvedSnapshotAssets(
        snapshot: JSONObject,
        fetchedResults: List<Pair<String, Pair<ByteArray, String>?>>,
        extractImagesSeparately: Boolean,
    ) {
        val replacements = linkedMapOf<String, String>()
        val unresolved = linkedSetOf<String>()
        val imagesArr = snapshot.optJSONArray("images") ?: JSONArray()
        var nextImgIndex = imagesArr.length()
        var fallbackBytes = 0L
        for ((token, payload) in fetchedResults) {
            if (payload == null || fallbackBytes + payload.first.size > MAX_FALLBACK_BUDGET) {
                unresolved += token
                continue
            }
            val (bytes, mime) = payload
            fallbackBytes += bytes.size
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            if (extractImagesSeparately) {
                val name = "img_${nextImgIndex++}"
                imagesArr.put(JSONObject().put("filename", name).put("data", b64))
                replacements[token] = "assets/$name.asset"
            } else {
                replacements[token] = "data:$mime;base64,$b64"
            }
        }
        snapshot.put(
            "htmlSnapshot",
            OfflinePageFiles.applyPendingAssetsToHtml(snapshot.getString("htmlSnapshot"), replacements, unresolved),
        )
        snapshot.put("images", imagesArr)
        snapshot.put("skippedResources", snapshot.optInt("skippedResources") + unresolved.size)
    }

}

internal fun buildReadingListEntry(
    snapshot: JSONObject,
    tab: BrowserTabState,
    archivesDirectory: File,
): Pair<ReadingListEntry, Int> {
    val id = "rl-${UUID.randomUUID()}"
    val file = OfflinePageFiles.write(File(archivesDirectory, "snapshot-$id.html"), snapshot.getString("htmlSnapshot"))
    val plain = snapshot.optString("excerpt")
    return ReadingListEntry(
        id = id,
        url = tab.offlineSourceUrl ?: tab.url,
        title = snapshot.optString("title").ifBlank { tab.title },
        excerpt = plain.take(READING_EXCERPT_LIMIT),
        offlineHtmlPath = file.absolutePath,
        offlineText = plain,
        offlineSizeKb = (file.length() / READING_BYTES_PER_KB).toInt().coerceAtLeast(1),
    ) to snapshot.optInt("skippedResources")
}
