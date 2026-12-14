package app.mbrowser.viewmodel

import android.graphics.BitmapFactory
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import app.mbrowser.rust.RustBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal object SiteImageCacheCodec {
    private const val MAX_HEADER_BYTES = 96

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun cacheKey(url: String): String = "site_img_v2:${sha256Hex(url.substringBefore('#'))}"

    fun encode(mime: String, bytes: ByteArray, expiresAt: Long): ByteArray =
        "$mime\t$expiresAt\n".toByteArray(Charsets.UTF_8) + bytes

    fun dataUrl(mime: String, bytes: ByteArray): String =
        "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"

    fun decode(raw: ByteArray, nowMs: Long = System.currentTimeMillis()): Pair<String, ByteArray>? {
        val newlineIdx = raw.indexOf('\n'.code.toByte())
        if (newlineIdx <= 0 || newlineIdx >= MAX_HEADER_BYTES) return null
        val header = raw.copyOfRange(0, newlineIdx).toString(Charsets.UTF_8)
        val expiresAt = header.substringAfter('\t', "").toLongOrNull() ?: return null
        if (expiresAt <= nowMs) return null
        val mime = header.substringBefore('\t')
        if (!mime.startsWith("image/", ignoreCase = true)) return null
        val bytes = raw.copyOfRange(newlineIdx + 1, raw.size)
        return if (bytes.isEmpty()) null else mime to bytes
    }

    fun isHostEnabled(host: String, siteCachedImageHosts: List<String>, defaultEnabled: Boolean): Boolean {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        if (siteCachedImageHosts.any { it.equals("!$normalized", ignoreCase = true) }) return false
        val explicitlyIncluded = siteCachedImageHosts.any { pattern ->
            !pattern.startsWith("!") && run {
                val clean = pattern.trim().lowercase(Locale.ROOT).removePrefix("*.")
                normalized == clean || normalized.endsWith(".$clean")
            }
        }
        return explicitlyIncluded || defaultEnabled
    }
}

internal class SiteImageCacheCoordinator(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val geckoEngine: MBrowserGeckoEngine,
    private val syncEngineConfig: () -> Unit,
    private val refreshCacheStats: () -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val siteImageCacheSemaphore = Semaphore(1)
    private val siteImageCacheJobs = ConcurrentHashMap<String, Job>()
    private val siteImageLookupJobs = ConcurrentHashMap<String, Job>()

    fun isSiteCachedImagesEnabled(host: String): Boolean {
        val st = state.value
        return SiteImageCacheCodec.isHostEnabled(host, st.siteCachedImageHosts, st.customization.cacheSiteImagesByDefault)
    }

    fun setSiteUseCachedImages(host: String, enabled: Boolean) {
        val normalized = host.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return
        state.update { st ->
            val filtered = st.siteCachedImageHosts.filterNot {
                it.equals(normalized, ignoreCase = true) || it.equals("!$normalized", ignoreCase = true)
            }
            val next = if (enabled) filtered + normalized else filtered + "!$normalized"
            val updatedPoint = st.pointImageContext?.let { ctx ->
                val ctxHost = parseHost(ctx.documentUrl ?: st.activeTab.url)
                if (ctxHost.equals(normalized, ignoreCase = true)) ctx.copy(useCachedImagesEnabled = enabled) else ctx
            }
            st.copy(
                siteCachedImageHosts = next,
                pointImageContext = updatedPoint,
                statusBanner = if (enabled) {
                    appStr(R.string.site_img_cache_enabled, "Cached images enabled for %1\$s", normalized)
                } else {
                    appStr(R.string.site_img_cache_disabled, "Cached images disabled for %1\$s", normalized)
                },
            )
        }
        syncEngineConfig()
        persistence.persistActiveProfile()
        val activeTab = state.value.activeTab
        val activeHost = parseHost(activeTab.url)
        if (!activeTab.incognito && activeHost.equals(normalized, ignoreCase = true)) {
            geckoEngine.sendTabCommand("setSiteCachedImagesMode", activeTab.id) { put("enabled", enabled) }
        }
    }

    fun cancelTabJobs(tabId: String) {
        siteImageCacheJobs.remove(tabId)?.cancel()
        siteImageLookupJobs.remove(tabId)?.cancel()
    }

    fun handleLookupCachedImages(
        tabId: String,
        documentId: String,
        documentUrl: String,
        images: List<Pair<String, String>>,
    ) {
        val tab = state.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.incognito) return
        val host = parseHost(documentUrl)
        if (host.isBlank() || !isSiteCachedImagesEnabled(host)) return

        val ttlMs = cacheTtlMs()
        val docBaseUrl = documentUrl.substringBefore('#')
        siteImageLookupJobs.remove(tabId)?.cancel()
        val job = scope.launch(ioDispatcher) {
            val hits = JSONArray()
            for ((imgId, url) in images) {
                ensureActive()
                val curState = state.value
                val curTab = curState.tabs.firstOrNull { it.id == tabId }
                if (curState.activeProfileId != tab.profileId || curTab == null || curTab.url.substringBefore('#') != docBaseUrl) {
                    return@launch
                }
                val raw = RustBridge.cacheGet(host, SiteImageCacheCodec.cacheKey(url), ttlMs)
                val decoded = if (raw.isNotEmpty()) SiteImageCacheCodec.decode(raw) else null
                if (decoded != null) {
                    hits.put(
                        JSONObject()
                            .put("imageId", imgId)
                            .put("imageUrl", url)
                            .put("dataUrl", "data:${decoded.first};base64,${Base64.encodeToString(decoded.second, Base64.NO_WRAP)}"),
                    )
                }
            }
            if (hits.length() > 0) {
                geckoEngine.sendTabCommand("applyCachedImages", tabId) {
                    put("documentId", documentId)
                    put("documentUrl", documentUrl)
                    put("items", hits)
                }
            }
        }
        siteImageLookupJobs[tabId] = job
        job.invokeOnCompletion { siteImageLookupJobs.remove(tabId, job) }
    }

    fun handlePageImagesObserved(
        tabId: String,
        documentId: String,
        documentUrl: String,
        images: List<Pair<String, String>>,
    ) {
        val tab = state.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.incognito) return
        val host = parseHost(documentUrl)
        if (host.isBlank() || !isSiteCachedImagesEnabled(host)) return

        val ttlMs = cacheTtlMs()
        val cfg = state.value.concurrencySettings
        val docBaseUrl = documentUrl.substringBefore('#')
        siteImageCacheJobs.remove(tabId)?.cancel()
        val job = scope.launch(ioDispatcher) {
            var storedAny = false
            for ((_, url) in images) {
                ensureActive()
                val curState = state.value
                val curTab = curState.tabs.firstOrNull { it.id == tabId }
                val tabAlive = curState.activeProfileId == tab.profileId &&
                    curTab != null &&
                    curTab.url.substringBefore('#') == docBaseUrl
                if (!tabAlive) return@launch
                if (cacheObservedSiteImage(tab, host, documentId, documentUrl, url, ttlMs, cfg)) {
                    storedAny = true
                }
            }
            if (storedAny && state.value.activeScreen == MBrowserScreen.STORAGE) {
                refreshCacheStats()
            }
        }
        siteImageCacheJobs[tabId] = job
        job.invokeOnCompletion { siteImageCacheJobs.remove(tabId, job) }
    }

    private suspend fun cacheObservedSiteImage(
        tab: BrowserTabState,
        host: String,
        documentId: String,
        documentUrl: String,
        url: String,
        ttlMs: Long,
        cfg: ConcurrencyAndCacheSettings,
    ): Boolean {
        val key = SiteImageCacheCodec.cacheKey(url)
        return siteImageCacheSemaphore.withPermit {
            var stored = false
            if (SiteImageCacheCodec.decode(RustBridge.cacheGet(host, key, ttlMs)) == null) {
                val cached = geckoEngine.requestTabCommand("readCachedImage", tab.id, timeoutMs = SITE_IMAGE_READ_TIMEOUT_MS) {
                    put("documentId", documentId)
                    put("documentUrl", documentUrl)
                    put("imageUrl", url)
                }
                val expiresAt = cached?.optLong("expiresAt") ?: 0L
                val rawBytes = if (cached != null && expiresAt > System.currentTimeMillis()) {
                    extractValidCachedImageBytes(cached, documentId, url)
                } else null
                val compressed = rawBytes?.let { compressObservedSiteImage(it, cfg) }
                if (compressed != null && state.value.activeProfileId == tab.profileId) {
                    RustBridge.cachePut(
                        host,
                        key,
                        "site_image",
                        SiteImageCacheCodec.encode(compressed.first, compressed.second, expiresAt),
                    )
                    stored = true
                }
            }
            stored
        }
    }

    private fun extractValidCachedImageBytes(cached: JSONObject, documentId: String, url: String): ByteArray? {
        if (cached.optString("documentId") != documentId || cached.optString("sourceUrl") != url) return null
        val data = cached.optString("dataUrl").takeIf { it.startsWith("data:image/", ignoreCase = true) } ?: return null
        return proxyPort.fetchBytesWithProxy(data, maxBytes = SITE_IMAGE_CACHE_MAX_BYTES)?.first?.takeIf(ByteArray::isNotEmpty)
    }

    private fun compressObservedSiteImage(rawBytes: ByteArray, cfg: ConcurrencyAndCacheSettings): Pair<String, ByteArray>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val origMime = bounds.outMimeType?.takeIf { it.startsWith("image/", true) } ?: return null
        var storeBytes = rawBytes
        var storeMime = origMime
        if (cfg.imageCompressionEnabled && origMime != "image/gif" && RustBridge.isNativeLoaded) {
            val comp = RustBridge.compressImageWithOptions(
                rawBytes = rawBytes,
                maxDim = cfg.maxImageDimensionPx,
                quality = cfg.webpQuality,
                compressionEnabled = true,
                formatPref = cfg.imageCompressionFormat,
            )
            val compDecoded = comp.dataBase64.takeIf { it.isNotBlank() }?.let {
                runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
            }
            if (compDecoded != null && compDecoded.isNotEmpty() && compDecoded.size <= rawBytes.size) {
                storeBytes = compDecoded
                storeMime = comp.mimeType
            }
        }
        return storeMime to storeBytes
    }

    private fun cacheTtlMs(): Long =
        state.value.concurrencySettings.cacheTtlHours.coerceAtLeast(1).toLong() * MILLIS_PER_HOUR

    private fun parseHost(rawUrl: String): String =
        runCatching { URI(rawUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")

    private companion object {
        const val SITE_IMAGE_CACHE_MAX_BYTES = 512 * 1024
        const val SITE_IMAGE_READ_TIMEOUT_MS = 2_500L
        const val MILLIS_PER_HOUR = 3_600_000L
    }
}
