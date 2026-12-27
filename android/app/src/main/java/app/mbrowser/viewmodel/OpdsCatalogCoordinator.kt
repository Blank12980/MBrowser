package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.OpdsEntry
import app.mbrowser.engine.book.OpdsFeed
import app.mbrowser.engine.book.OpdsLink
import app.mbrowser.engine.book.OpdsParser
import app.mbrowser.engine.supportsLocalDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private const val MAX_OPDS_FEED_BYTES = 8 * 1024 * 1024
private const val MAX_OPDS_BOOK_BYTES = 64 * 1024 * 1024
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val HTTP_UNAUTHORIZED = 401
private const val SHORT_HASH_MOD = 0xFFFFFF
private const val CATALOG_ID_PREFIX_LEN = 8
private const val MAX_FILENAME_BASE_LEN = 48
private const val HEX_RADIX = 16
private const val HTTP_DEFAULT_PORT = 80
private const val HTTPS_DEFAULT_PORT = 443

data class OpdsFeedHistoryItem(
    val url: String,
    val title: String,
    val feed: OpdsFeed,
)

data class OpdsBrowserUiState(
    val activeCatalog: OpdsCatalogEntry? = null,
    val feedStack: List<OpdsFeedHistoryItem> = emptyList(),
    val isLoading: Boolean = false,
    val loadingHref: String? = null,
    val downloadingHref: String? = null,
    val errorMessage: String? = null,
    val authPromptCatalogId: String? = null,
    val searchQuery: String = "",
    val cachedSearchTemplate: String? = null,
) {
    val currentFeedItem: OpdsFeedHistoryItem? get() = feedStack.lastOrNull()
    val currentFeed: OpdsFeed? get() = currentFeedItem?.feed
}

/**
 * Browses, searches, and downloads books from OPDS 1.2 / 2.0 catalogs routed strictly
 * through MBrowser's per-site proxy rules ([ProxyResolutionPort.fetchHttpGetWithProxy]),
 * storing optional Basic Auth credentials in [app.mbrowser.data.SecureVault].
 */
class OpdsCatalogCoordinator internal constructor(
    private val cacheDir: File,
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val docs: LocalLibraryDocumentsCoordinator,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _uiState = MutableStateFlow(OpdsBrowserUiState())
    val uiState: StateFlow<OpdsBrowserUiState> = _uiState.asStateFlow()

    private val navigationLock = Any()
    private var activeNavigationJob: Job? = null
    private var activeDownloadJob: Job? = null
    private val navigationGeneration = AtomicLong(0L)

    fun clearTransientState() {
        cancelActiveNavigation()
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        _uiState.value = OpdsBrowserUiState()
    }

    private fun cancelActiveNavigation(): Long = synchronized(navigationLock) {
        val next = navigationGeneration.incrementAndGet()
        activeNavigationJob?.cancel()
        activeNavigationJob = null
        next
    }

    private fun isCurrentNavigation(gen: Long, catalogId: String): Boolean =
        navigationGeneration.get() == gen && _uiState.value.activeCatalog?.id == catalogId

    fun addCatalog(title: String, rawUrl: String, username: String = "", password: String = "") {
        val cleanUrl = normalizeCatalogUrl(rawUrl)
        if (cleanUrl == null) {
            state.setStatus(appStr(R.string.opds_invalid_url, "Enter a valid HTTP/HTTPS OPDS catalog URL"))
            return
        }
        val cleanTitle = title.trim().ifBlank {
            runCatching { URI(cleanUrl).host }.getOrNull().orEmpty()
                .ifBlank { appStr(R.string.opds_default_title, "OPDS Catalog") }
        }
        val id = "opds-${UUID.randomUUID().toString().take(CATALOG_ID_PREFIX_LEN)}"
        val hasCreds = username.isNotBlank() || password.isNotBlank()
        val entry = OpdsCatalogEntry(
            id = id,
            title = cleanTitle,
            url = cleanUrl,
            subtitle = runCatching { URI(cleanUrl).host.orEmpty() }.getOrDefault(""),
            hasCredentials = hasCreds,
        )
        val profileId = state.value.activeProfileId
        if (hasCreds) persistence.saveOpdsCredentials(profileId, id, username.trim(), password)
        state.update { st ->
            st.copy(
                opdsCatalogs = listOf(entry) + st.opdsCatalogs,
                statusBanner = appStr(R.string.opds_catalog_added, "Catalog added: %1\$s", cleanTitle),
            )
        }
        persistence.persistActiveProfile()
        openCatalog(entry)
    }

    fun updateCatalogCredentials(catalogId: String, username: String, password: String) {
        val profileId = state.value.activeProfileId
        val hasCreds = username.isNotBlank() || password.isNotBlank()
        if (hasCreds) {
            persistence.saveOpdsCredentials(profileId, catalogId, username.trim(), password)
        } else {
            persistence.removeOpdsCredentials(profileId, catalogId)
        }
        val updatedCatalog = state.value.opdsCatalogs.firstOrNull { it.id == catalogId }?.copy(hasCredentials = hasCreds)
        state.update { st ->
            st.copy(opdsCatalogs = st.opdsCatalogs.map { if (it.id == catalogId) it.copy(hasCredentials = hasCreds) else it })
        }
        persistence.persistActiveProfile()
        _uiState.update {
            it.copy(
                activeCatalog = if (it.activeCatalog?.id == catalogId) updatedCatalog else it.activeCatalog,
                authPromptCatalogId = null,
            )
        }
        if (updatedCatalog != null && _uiState.value.activeCatalog?.id == catalogId) {
            val targetUrl = _uiState.value.currentFeedItem?.url ?: updatedCatalog.url
            openFeedUrl(targetUrl, pushHistory = _uiState.value.feedStack.isEmpty())
        }
    }

    fun dismissAuthPrompt() {
        _uiState.update { it.copy(authPromptCatalogId = null) }
    }

    fun removeCatalog(catalogId: String) {
        val profileId = state.value.activeProfileId
        persistence.removeOpdsCredentials(profileId, catalogId)
        state.update { st -> st.copy(opdsCatalogs = st.opdsCatalogs.filterNot { it.id == catalogId }) }
        persistence.persistActiveProfile()
        if (_uiState.value.activeCatalog?.id == catalogId) closeCatalog()
    }

    fun openCatalog(catalog: OpdsCatalogEntry) {
        cancelActiveNavigation()
        _uiState.value = OpdsBrowserUiState(activeCatalog = catalog, isLoading = true, loadingHref = catalog.url)
        openFeedUrl(catalog.url, pushHistory = false)
    }

    fun closeCatalog() {
        cancelActiveNavigation()
        _uiState.value = OpdsBrowserUiState()
    }

    fun navigateBackFeed(): Boolean {
        val stack = _uiState.value.feedStack
        if (stack.size <= 1) {
            closeCatalog()
            return false
        }
        cancelActiveNavigation()
        _uiState.update {
            it.copy(
                feedStack = stack.dropLast(1),
                isLoading = false,
                loadingHref = null,
                errorMessage = null,
            )
        }
        return true
    }

    fun openFeedUrl(url: String, pushHistory: Boolean = true) {
        val catalog = _uiState.value.activeCatalog ?: return
        val profileId = state.value.activeProfileId
        val reqGen = cancelActiveNavigation()
        _uiState.update { it.copy(isLoading = true, loadingHref = url, errorMessage = null) }
        val job = scope.launch {
            executeFeedNavigation(reqGen, profileId, catalog, url, pushHistory)
        }
        if (activeNavigationJob === job) activeNavigationJob = null
    }

    fun searchInCatalog(query: String) {
        val trimmed = query.trim()
        val catalog = _uiState.value.activeCatalog ?: return
        val feed = _uiState.value.currentFeed ?: return
        if (trimmed.isEmpty()) return
        val cachedTemplate = _uiState.value.cachedSearchTemplate
        val reqGen = cancelActiveNavigation()
        _uiState.update { it.copy(searchQuery = trimmed, isLoading = true, errorMessage = null) }
        val profileId = state.value.activeProfileId
        val job = scope.launch {
            val templateResult = withContext(ioDispatcher) {
                resolveSearchTemplate(profileId, catalog, feed, cachedTemplate)
            }
            if (!isCurrentNavigation(reqGen, catalog.id)) return@launch
            templateResult.onSuccess { template ->
                if (template.isNullOrBlank()) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = appStr(
                                R.string.opds_search_unsupported,
                                "Search is not supported by this OPDS catalog",
                            ),
                        )
                    }
                } else {
                    _uiState.update { it.copy(cachedSearchTemplate = template) }
                    executeFeedNavigation(
                        reqGen = reqGen,
                        profileId = profileId,
                        catalog = catalog,
                        url = OpdsParser.expandSearchTemplate(template, trimmed),
                        pushHistory = true,
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: appStr(R.string.opds_search_failed, "Could not run search"),
                    )
                }
            }
        }
        if (activeNavigationJob === job) activeNavigationJob = null
    }

    private suspend fun executeFeedNavigation(
        reqGen: Long,
        profileId: String,
        catalog: OpdsCatalogEntry,
        url: String,
        pushHistory: Boolean,
    ) {
        if (!isCurrentNavigation(reqGen, catalog.id)) return
        _uiState.update { it.copy(isLoading = true, loadingHref = url, errorMessage = null) }
        val result = withContext(ioDispatcher) { fetchAndParseFeed(profileId, catalog, url) }
        if (!isCurrentNavigation(reqGen, catalog.id)) return
        result.onSuccess { outcome ->
            handleFeedOutcome(catalog, url, pushHistory, outcome)
        }.onFailure { err ->
            if (err is CancellationException) throw err
            _uiState.update {
                it.copy(
                    isLoading = false,
                    loadingHref = null,
                    errorMessage = err.message ?: appStr(R.string.opds_load_error, "OPDS loading error"),
                )
            }
        }
    }

    fun downloadAcquisition(entry: OpdsEntry, link: OpdsLink, openImmediately: Boolean = false) {
        val catalog = _uiState.value.activeCatalog ?: return
        val profileId = state.value.activeProfileId
        activeDownloadJob?.cancel()
        _uiState.update { it.copy(downloadingHref = link.href, errorMessage = null) }
        val job = scope.launch {
            try {
                val downloaded = withContext(ioDispatcher) { fetchBookFile(profileId, catalog, entry, link) }
                if (state.value.activeProfileId != profileId || _uiState.value.activeCatalog?.id != catalog.id) {
                    downloaded.getOrNull()?.delete()
                    return@launch
                }
                downloaded.onSuccess { tempFile ->
                    docs.importBookWithOutcome(LocalDocumentSource(tempFile.name, path = tempFile.absolutePath)) { outcome ->
                        _uiState.update { cur ->
                            if (cur.downloadingHref == link.href) cur.copy(downloadingHref = null) else cur
                        }
                        if (state.value.activeProfileId == profileId) state.setStatus(outcome.message)
                        handleDownloadedAcquisitionOutcome(catalog.id, tempFile, outcome, openImmediately)
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    _uiState.update {
                        it.copy(
                            downloadingHref = null,
                            errorMessage = err.message ?: appStr(R.string.opds_book_download_error, "Book download error"),
                        )
                    }
                }
            } finally {
                _uiState.update { cur ->
                    if (cur.downloadingHref == link.href && cur.activeCatalog?.id == catalog.id) {
                        cur.copy(downloadingHref = null)
                    } else {
                        cur
                    }
                }
            }
        }
        activeDownloadJob = job
        job.invokeOnCompletion { if (activeDownloadJob === job) activeDownloadJob = null }
    }

    private fun handleDownloadedAcquisitionOutcome(
        catalogId: String,
        tempFile: File,
        outcome: LibraryImportOutcome,
        openImmediately: Boolean,
    ) {
        val importedEntry = outcome.entry
        if (importedEntry != null) {
            scope.launch(ioDispatcher) { tempFile.delete() }
            if (openImmediately && !docs.openLibraryBook(importedEntry)) {
                reportUnsupportedOpdsFormat(catalogId)
            }
            return
        }
        if (openImmediately) {
            if (!docs.openTemporaryLocalDocument(tempFile)) {
                reportUnsupportedOpdsFormat(catalogId)
            }
        } else {
            scope.launch(ioDispatcher) { tempFile.delete() }
        }
    }

    private fun reportUnsupportedOpdsFormat(catalogId: String) {
        val msg = appStr(R.string.doc_unsupported_viewer_format, "This format cannot be opened in the built-in viewer")
        state.setStatus(msg)
        if (_uiState.value.activeCatalog?.id == catalogId) {
            _uiState.update { it.copy(errorMessage = msg) }
        }
    }

    private fun handleFeedOutcome(
        catalog: OpdsCatalogEntry,
        requestedUrl: String,
        pushHistory: Boolean,
        outcome: FeedFetchOutcome,
    ) {
        if (outcome.unauthorized) {
            _uiState.update { it.copy(isLoading = false, loadingHref = null, authPromptCatalogId = catalog.id) }
            return
        }
        val feed = outcome.feed ?: return
        val item = OpdsFeedHistoryItem(
            url = outcome.finalUrl.ifBlank { requestedUrl },
            title = feed.title.ifBlank { catalog.title },
            feed = feed,
        )
        _uiState.update { st ->
            val nextStack = when {
                pushHistory -> st.feedStack + item
                st.feedStack.isEmpty() -> listOf(item)
                else -> st.feedStack.dropLast(1) + item
            }
            st.copy(
                feedStack = nextStack,
                isLoading = false,
                loadingHref = null,
                errorMessage = null,
                cachedSearchTemplate = feed.searchUrlTemplate ?: st.cachedSearchTemplate,
            )
        }
    }

    private data class FeedFetchOutcome(
        val feed: OpdsFeed? = null,
        val finalUrl: String = "",
        val unauthorized: Boolean = false,
    )

    private fun fetchAndParseFeed(profileId: String, catalog: OpdsCatalogEntry, url: String): Result<FeedFetchOutcome> = runCatching {
        val headers = authHeadersFor(profileId, catalog, url) + mapOf(
            "Accept" to "application/atom+xml, application/opds+json, application/xml, text/xml;q=0.9, */*;q=0.8",
        )
        val resp = proxyPort.fetchHttpGetWithProxy(url, headers = headers, maxBytes = MAX_OPDS_FEED_BYTES)
        if (resp.statusCode == HTTP_UNAUTHORIZED) {
            return@runCatching FeedFetchOutcome(unauthorized = true)
        }
        check(resp.statusCode in HTTP_OK_MIN..HTTP_OK_MAX) {
            appStr(R.string.opds_http_status, "OPDS server returned HTTP %1\$d", resp.statusCode)
        }
        val mime = resp.headers["content-type"].orEmpty()
        val parsed = OpdsParser.parse(resp.bodyBytes, mime, resp.finalUrl.ifBlank { url })
        FeedFetchOutcome(feed = parsed, finalUrl = resp.finalUrl.ifBlank { url })
    }

    private fun resolveSearchTemplate(
        profileId: String,
        catalog: OpdsCatalogEntry,
        feed: OpdsFeed,
        cached: String?,
    ): Result<String?> = runCatching {
        feed.searchUrlTemplate?.let { return@runCatching it }
        cached?.let { return@runCatching it }
        val descUrl = feed.openSearchDescriptionUrl ?: return@runCatching null
        val resp = proxyPort.fetchHttpGetWithProxy(
            descUrl,
            headers = authHeadersFor(profileId, catalog, descUrl),
            maxBytes = MAX_OPDS_FEED_BYTES,
        )
        check(resp.statusCode in HTTP_OK_MIN..HTTP_OK_MAX) { "OpenSearch HTTP ${resp.statusCode}" }
        OpdsParser.parseOpenSearchTemplate(resp.bodyBytes, resp.finalUrl.ifBlank { descUrl })
    }

    private fun fetchBookFile(
        profileId: String,
        catalog: OpdsCatalogEntry,
        entry: OpdsEntry,
        link: OpdsLink,
    ): Result<File> = runCatching {
        val resp = proxyPort.fetchHttpGetWithProxy(
            url = link.href,
            headers = authHeadersFor(profileId, catalog, link.href),
            maxBytes = MAX_OPDS_BOOK_BYTES,
        )
        check(resp.statusCode != HTTP_UNAUTHORIZED) {
            appStr(R.string.opds_auth_required, "OPDS authentication required (HTTP 401)")
        }
        check(resp.statusCode in HTTP_OK_MIN..HTTP_OK_MAX) {
            appStr(R.string.opds_book_download_http, "Book download error: HTTP %1\$d", resp.statusCode)
        }
        check(resp.bodyBytes.isNotEmpty()) {
            appStr(R.string.opds_empty_book_file, "Server returned an empty book file")
        }
        val ext = inferExtFromLink(link, resp.headers["content-disposition"].orEmpty(), resp.headers["content-type"].orEmpty())
        val safeBase = entry.title.replace(Regex("""[^\p{L}\p{N}._-]+"""), "_").trim('_').ifBlank { "book" }.take(MAX_FILENAME_BASE_LEN)
        val suffixHash = (link.href.hashCode() and SHORT_HASH_MOD).toString(HEX_RADIX)
        val dir = File(cacheDir, "opds_dl").apply { mkdirs() }
        val file = File(dir, "${safeBase}_$suffixHash$ext")
        try {
            file.writeBytes(resp.bodyBytes)
        } catch (ioe: java.io.IOException) {
            file.delete()
            throw ioe
        }
        file
    }

    private fun authHeadersFor(profileId: String, catalog: OpdsCatalogEntry, targetUrl: String): Map<String, String> {
        if (!isSameCatalogOrigin(catalog.url, targetUrl)) return emptyMap()
        val creds = persistence.loadOpdsCredentials(profileId, catalog.id) ?: return emptyMap()
        val raw = "${creds.first}:${creds.second}".toByteArray(Charsets.UTF_8)
        val token = Base64.getEncoder().encodeToString(raw)
        return mapOf("Authorization" to "Basic $token")
    }

    private fun isSameCatalogOrigin(catalogUrl: String, targetUrl: String): Boolean {
        val originUri = runCatching { java.net.URI(catalogUrl.trim()) }.getOrNull() ?: return false
        val targetUri = runCatching { java.net.URI(targetUrl.trim()) }.getOrNull() ?: return false
        val originScheme = originUri.scheme?.lowercase(Locale.ROOT) ?: return false
        val targetScheme = targetUri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (originScheme == "https" && targetScheme != "https") return false
        if (originScheme != targetScheme) return false
        val originHost = originUri.host?.lowercase(Locale.ROOT) ?: return false
        val targetHost = targetUri.host?.lowercase(Locale.ROOT) ?: return false
        if (originHost != targetHost) return false
        return effectivePort(originUri) == effectivePort(targetUri)
    }

    private fun effectivePort(uri: java.net.URI): Int {
        if (uri.port > 0) return uri.port
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "https" -> HTTPS_DEFAULT_PORT
            "http" -> HTTP_DEFAULT_PORT
            else -> -1
        }
    }

    private fun inferExtFromLink(link: OpdsLink, disposition: String, contentType: String): String {
        val filenameHint = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)
            .find(disposition)?.groupValues?.get(1).orEmpty()
        val combined = "$filenameHint ${link.href} $contentType".lowercase(Locale.ROOT)
        val formatLabel = OpdsParser.formatLabelForLink(link)
        val knownExt = when {
            ".fb2.zip" in combined || formatLabel == "FB2.ZIP" -> ".fb2.zip"
            formatLabel == "EPUB" -> ".epub"
            formatLabel == "FB2" -> ".fb2"
            formatLabel == "PDF" -> ".pdf"
            formatLabel == "MOBI" -> ".mobi"
            formatLabel == "AZW3" -> ".azw3"
            formatLabel == "CBZ" -> ".cbz"
            formatLabel == "CBR" -> ".cbr"
            formatLabel == "DJVU" || ".djvu" in combined || ".djv" in combined || "djvu" in combined -> ".djvu"
            else -> null
        }
        if (knownExt != null) return knownExt
        val urlPath = runCatching { URI(link.href).path.orEmpty() }.getOrDefault("")
        val candidateName = filenameHint.ifBlank { urlPath.substringAfterLast('/') }
        val rawExt = candidateName.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
        return if (rawExt.matches(Regex("[a-z0-9]{1,8}"))) ".$rawExt" else ".bin"
    }

    private fun normalizeCatalogUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val parsed = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val proto = parsed.scheme?.lowercase(Locale.ROOT)
        return if ((proto == "http" || proto == "https") && !parsed.host.isNullOrBlank()) withScheme else null
    }
}
