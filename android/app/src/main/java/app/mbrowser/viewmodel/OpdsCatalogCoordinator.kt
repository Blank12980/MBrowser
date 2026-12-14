package app.mbrowser.viewmodel

import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.OpdsCatalogEntry
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.OpdsEntry
import app.mbrowser.engine.book.OpdsFeed
import app.mbrowser.engine.book.OpdsLink
import app.mbrowser.engine.book.OpdsParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.UUID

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
        _uiState.value = OpdsBrowserUiState(activeCatalog = catalog, isLoading = true, loadingHref = catalog.url)
        openFeedUrl(catalog.url, pushHistory = true)
    }

    fun closeCatalog() {
        _uiState.value = OpdsBrowserUiState()
    }

    fun navigateBackFeed(): Boolean {
        val stack = _uiState.value.feedStack
        if (stack.size <= 1) {
            closeCatalog()
            return false
        }
        _uiState.update { it.copy(feedStack = stack.dropLast(1), errorMessage = null) }
        return true
    }

    fun openFeedUrl(url: String, pushHistory: Boolean = true) {
        val catalog = _uiState.value.activeCatalog ?: return
        val profileId = state.value.activeProfileId
        _uiState.update { it.copy(isLoading = true, loadingHref = url, errorMessage = null) }
        scope.launch {
            val result = withContext(ioDispatcher) { fetchAndParseFeed(profileId, catalog, url) }
            if (_uiState.value.activeCatalog?.id != catalog.id) return@launch
            result.onSuccess { outcome ->
                handleFeedOutcome(catalog, url, pushHistory, outcome)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        loadingHref = null,
                        errorMessage = err.message ?: appStr(R.string.opds_load_error, "OPDS loading error"),
                    )
                }
            }
        }
    }

    fun searchInCatalog(query: String) {
        val trimmed = query.trim()
        val catalog = _uiState.value.activeCatalog ?: return
        val feed = _uiState.value.currentFeed ?: return
        if (trimmed.isEmpty()) return
        _uiState.update { it.copy(searchQuery = trimmed, isLoading = true, errorMessage = null) }
        val profileId = state.value.activeProfileId
        scope.launch {
            val templateResult = withContext(ioDispatcher) {
                resolveSearchTemplate(profileId, catalog, feed, _uiState.value.cachedSearchTemplate)
            }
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
                    openFeedUrl(OpdsParser.expandSearchTemplate(template, trimmed), pushHistory = true)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message ?: appStr(R.string.opds_search_failed, "Could not run search"),
                    )
                }
            }
        }
    }

    fun downloadAcquisition(entry: OpdsEntry, link: OpdsLink, openImmediately: Boolean = false) {
        val catalog = _uiState.value.activeCatalog ?: return
        val profileId = state.value.activeProfileId
        _uiState.update { it.copy(downloadingHref = link.href, errorMessage = null) }
        scope.launch {
            val downloaded = withContext(ioDispatcher) { fetchBookFile(profileId, catalog, entry, link) }
            downloaded.onSuccess { tempFile ->
                docs.addLocalDocumentToLibrary(LocalDocumentSource(tempFile.name, path = tempFile.absolutePath)) { added, msg ->
                    _uiState.update { it.copy(downloadingHref = null) }
                    state.setStatus(msg)
                    if (openImmediately) {
                        val importedEntry = state.value.libraryBooks.firstOrNull {
                            it.filename.equals(tempFile.name, ignoreCase = true) ||
                                it.title.equals(entry.title, ignoreCase = true)
                        }
                        if (importedEntry != null) {
                            docs.openLibraryBook(importedEntry)
                        } else if (tempFile.isFile) {
                            state.update { it.copy(localDocument = LocalDocumentSource(tempFile.name, path = tempFile.absolutePath)) }
                        }
                    } else if (added) {
                        tempFile.delete()
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        downloadingHref = null,
                        errorMessage = err.message ?: appStr(R.string.opds_book_download_error, "Book download error"),
                    )
                }
            }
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
        val ext = inferExtFromLink(entry, link, resp.headers["content-disposition"].orEmpty())
        val safeBase = entry.title.replace(Regex("""[^\p{L}\p{N}._-]+"""), "_").trim('_').ifBlank { "book" }.take(MAX_FILENAME_BASE_LEN)
        val suffixHash = (link.href.hashCode() and SHORT_HASH_MOD).toString(HEX_RADIX)
        val dir = File(cacheDir, "opds_dl").apply { mkdirs() }
        val file = File(dir, "${safeBase}_$suffixHash$ext")
        file.writeBytes(resp.bodyBytes)
        file
    }

    private fun authHeadersFor(profileId: String, catalog: OpdsCatalogEntry, targetUrl: String): Map<String, String> {
        if (!isSameCatalogOrigin(catalog.url, targetUrl)) return emptyMap()
        val creds = persistence.loadOpdsCredentials(profileId, catalog.id) ?: return emptyMap()
        val raw = "${creds.first}:${creds.second}".toByteArray(Charsets.UTF_8)
        val token = Base64.encodeToString(raw, Base64.NO_WRAP)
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

    private fun inferExtFromLink(entry: OpdsEntry, link: OpdsLink, disposition: String): String {
        val filenameHint = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)
            .find(disposition)?.groupValues?.get(1).orEmpty()
        val combined = "$filenameHint ${link.href}".lowercase(Locale.ROOT)
        val formatLabel = OpdsParser.formatLabelForLink(link)
        return when {
            ".fb2.zip" in combined || formatLabel == "FB2.ZIP" -> ".fb2.zip"
            formatLabel == "EPUB" -> ".epub"
            formatLabel == "FB2" -> ".fb2"
            formatLabel == "PDF" -> ".pdf"
            formatLabel == "MOBI" -> ".mobi"
            formatLabel == "AZW3" -> ".azw3"
            formatLabel == "CBZ" -> ".cbz"
            formatLabel == "CBR" -> ".cbr"
            entry.title.isNotBlank() -> ".epub"
            else -> ".epub"
        }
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
