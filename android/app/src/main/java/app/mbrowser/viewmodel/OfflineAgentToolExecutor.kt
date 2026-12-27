package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.agent.OfflineAction
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.engine.appStr
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.InetAddress
import java.net.URI
import java.util.Locale

private const val MAX_BOOKMARKS_LIST = 12
private const val MAX_SEARCH_BOOK_RESULTS = 6
private const val MAX_DOC_EXCERPT_CHARS = 2_800
private const val MAX_BOOK_SNIPPET_CHARS = 240
private const val MAX_SEARCH_CHARS = 300
private const val MAX_URL_CHARS = 2048
private const val MAX_PORT = 65535

/**
 * Handles Level 2 Offline Agent tools (`summarize_document`, `search_book`, `bookmarks`,
 * `translate_page`, `reader_mode`, `toggle_proxy`) cleanly out of [OfflineAgentCoordinator].
 */
internal object OfflineAgentToolExecutor {
    suspend fun execute(
        action: OfflineAction,
        query: String,
        curState: MBrowserUiState,
        navHooks: OfflineAgentNavHooks,
        incognito: Boolean = false,
        sensitiveReadOccurred: Boolean = false,
        untrustedContextLoaded: Boolean = false,
        approve: suspend (String, String) -> Boolean,
    ): OfflineObservation = when (action) {
        OfflineAction.SUMMARIZE_DOCUMENT ->
            if (incognito) {
                incognitoRefused(appStr(R.string.offline_docs_hidden_incognito, "Regular documents are hidden in Incognito."))
            } else {
                summarizeDocument(curState, navHooks)
            }
        OfflineAction.SEARCH_BOOK ->
            if (incognito) {
                incognitoRefused(appStr(R.string.offline_books_hidden_incognito, "Library and books are hidden in Incognito."))
            } else {
                searchBook(query, curState, navHooks)
            }
        OfflineAction.BOOKMARKS ->
            if (incognito) {
                incognitoRefused(appStr(R.string.offline_bookmarks_hidden_incognito, "Regular bookmarks are hidden in Incognito."))
            } else {
                listOrSearchBookmarks(query, curState.bookmarks)
            }
        OfflineAction.TRANSLATE_PAGE ->
            translatePage(curState, navHooks, approve, sensitiveReadOccurred)
        OfflineAction.READER_MODE ->
            toggleReaderModeSafely(navHooks, approve, untrustedContextLoaded)
        OfflineAction.TOGGLE_PROXY -> toggleProxy(navHooks, approve)
        else -> OfflineObservation(appStr(R.string.offline_unknown_command, "Unknown command."), terminal = false)
    }

    private fun incognitoRefused(message: String): OfflineObservation =
        OfflineObservation(message, terminal = true)

    private suspend fun toggleReaderModeSafely(
        navHooks: OfflineAgentNavHooks,
        approve: suspend (String, String) -> Boolean,
        untrustedContextLoaded: Boolean,
    ): OfflineObservation {
        if (untrustedContextLoaded &&
            !approve(
                appStr(R.string.offline_confirm_reader_mode, "Toggle reader mode?"),
                appStr(R.string.offline_requested_with_web_context, "Requested while active web page content was present."),
            )
        ) {
            return OfflineObservation(appStr(R.string.offline_reader_cancelled, "Reader mode toggle cancelled."), terminal = true)
        }
        navHooks.toggleReaderMode()
        return OfflineObservation(appStr(R.string.offline_reader_toggled, "Reader mode toggled."), terminal = true)
    }

    private suspend fun summarizeDocument(
        curState: MBrowserUiState,
        navHooks: OfflineAgentNavHooks,
    ): OfflineObservation {
        val doc = curState.localDocument
        val title = doc?.name
            ?: curState.libraryBooks.firstOrNull()?.title
            ?: appStr(R.string.offline_doc_fallback_title, "Document")
        val excerpt = navHooks.readActiveDocumentExcerpt(MAX_DOC_EXCERPT_CHARS)
        return if (excerpt.isNullOrBlank()) {
            OfflineObservation(
                appStr(
                    R.string.offline_no_open_readable_doc,
                    "No readable document or book is currently open. Open a book or PDF and try again.",
                ),
                terminal = true,
            )
        } else {
            OfflineObservation(
                appStr(
                    R.string.offline_doc_excerpt_header,
                    "Document contents '%1\$s':" + "\n%2\$s",
                    title,
                    excerpt,
                ),
                terminal = false,
            )
        }
    }

    private suspend fun searchBook(
        query: String,
        curState: MBrowserUiState,
        navHooks: OfflineAgentNavHooks,
    ): OfflineObservation {
        val hits = navHooks.searchBookContent(query, MAX_SEARCH_BOOK_RESULTS)
        if (!hits.isNullOrBlank()) {
            return OfflineObservation(hits, terminal = false)
        }
        val libMatches = filterLibraryBooks(curState.libraryBooks, query)
        val unknownAuthor = appStr(R.string.offline_unknown_author, "unknown author")
        return if (libMatches.isNotEmpty()) {
            val formatted = libMatches.joinToString("\n") { "• ${it.title} (${it.format}) — ${it.author.ifBlank { unknownAuthor }}" }
            OfflineObservation(
                appStr(R.string.offline_found_in_library, "Found in library:\n%1\$s", formatted),
                terminal = false,
            )
        } else {
            OfflineObservation(
                appStr(
                    R.string.offline_no_book_matches,
                    "No matches for \"%1\$s\" found in the open book or library.",
                    query,
                ),
                false,
            )
        }
    }

    private fun filterLibraryBooks(books: List<LibraryBookEntry>, query: String): List<LibraryBookEntry> =
        books.filter { book ->
            book.title.contains(query, ignoreCase = true) ||
                book.author.contains(query, ignoreCase = true) ||
                book.shelf.contains(query, ignoreCase = true)
        }.take(MAX_SEARCH_BOOK_RESULTS)

    private fun listOrSearchBookmarks(query: String, bookmarks: List<BookmarkEntry>): OfflineObservation {
        if (bookmarks.isEmpty()) {
            return OfflineObservation(appStr(R.string.offline_bookmarks_empty, "Bookmarks list is empty."), terminal = false)
        }
        val showAll = query == "*" || query.equals("все", ignoreCase = true) || query.equals("all", ignoreCase = true)
        val filtered = if (showAll) {
            bookmarks.take(MAX_BOOKMARKS_LIST)
        } else {
            bookmarks.filter { bm ->
                bm.title.contains(query, ignoreCase = true) ||
                    bm.url.contains(query, ignoreCase = true) ||
                    bm.folder.contains(query, ignoreCase = true) ||
                    bm.tags.any { it.contains(query, ignoreCase = true) }
            }.take(MAX_BOOKMARKS_LIST)
        }
        val text = if (filtered.isEmpty()) {
            appStr(R.string.offline_bookmarks_not_found, "No bookmarks found for \"%1\$s\".", query)
        } else {
            filtered.mapIndexed { idx, bm ->
                val folderTag = if (bm.folder.isNotBlank()) " [${bm.folder}]" else ""
                "${idx + 1}. ${bm.title.take(MAX_BOOK_SNIPPET_CHARS)}$folderTag — ${bm.url}"
            }.joinToString("\n")
        }
        return OfflineObservation(text, terminal = false)
    }

    private suspend fun translatePage(
        curState: MBrowserUiState,
        navHooks: OfflineAgentNavHooks,
        approve: suspend (String, String) -> Boolean,
        sensitiveReadOccurred: Boolean,
    ): OfflineObservation {
        val usesCloud = isCloudTranslationConfigured(curState.translationSettings)
        val shouldConfirm = usesCloud || sensitiveReadOccurred
        if (shouldConfirm) {
            val detail = buildString {
                append(
                    appStr(
                        R.string.offline_translation_mode_info,
                        "Translation mode: %1\$s.",
                        curState.translationSettings.effectivePipelineMode().label,
                    ),
                )
                if (sensitiveReadOccurred) {
                    append(
                        appStr(
                            R.string.offline_translation_privacy_note,
                            "\nConversation context contains private data; external translation may send page content.",
                        ),
                    )
                }
            }
            val allowed = approve(appStr(R.string.offline_confirm_translate_page, "Translate page?"), detail)
            if (!allowed) {
                return OfflineObservation(appStr(R.string.offline_translate_cancelled, "Page translation cancelled."), terminal = true)
            }
        }
        navHooks.translateActivePage()
        return OfflineObservation(appStr(R.string.offline_translate_started, "Started translating current page."), terminal = true)
    }

    private fun isCloudTranslationConfigured(settings: TranslationSettings): Boolean {
        if (settings.offlineOnly) return false
        val cloudNative = settings.nativeEngine == TranslationEngineKind.LLM ||
            settings.nativeEngine == TranslationEngineKind.LEGACY
        val cloudImages = settings.imageEngine == TranslationEngineKind.LLM ||
            settings.imageEngine == TranslationEngineKind.LEGACY
        return settings.effectivePipelineMode() != TranslationPipelineMode.OFFLINE || cloudNative || cloudImages
    }

    private suspend fun toggleProxy(
        navHooks: OfflineAgentNavHooks,
        approve: suspend (String, String) -> Boolean,
    ): OfflineObservation {
        val allowed = approve(
            appStr(R.string.offline_confirm_toggle_proxy, "Switch proxy?"),
            appStr(
                R.string.offline_toggle_proxy_detail,
                "Changes network routing for the current tab or site.",
            ),
        )
        if (!allowed) {
            return OfflineObservation(appStr(R.string.offline_toggle_proxy_cancelled, "Proxy switch cancelled."), terminal = true)
        }
        val changed = navHooks.toggleQuickProxy()
        return OfflineObservation(
            if (changed) {
                appStr(R.string.offline_proxy_toggled, "Proxy settings toggled.")
            } else {
                appStr(R.string.offline_no_active_proxy_rule, "No active proxy rule for the current tab.")
            },
            terminal = true,
        )
    }

    suspend fun executeNetworkAction(
        action: OfflineAction,
        curState: MBrowserUiState,
        origin: BrowserTabState,
        query: String,
        sensitiveReadOccurred: Boolean,
        navHooks: OfflineAgentNavHooks,
        domAction: suspend (String) -> JSONObject?,
        approve: suspend (String, String) -> Boolean,
        changed: OfflineObservation,
        freshState: () -> MBrowserUiState = { curState },
    ): OfflineObservation {
        val fromDom = action == OfflineAction.CLICK_LINK || action == OfflineAction.DOWNLOAD_LINK
        val url = when {
            fromDom -> domAction("resolve_link")?.optString("href").orEmpty()
            action == OfflineAction.SEARCH -> curState.activeSearchEngine.buildSearchUrl(
                query.take(MAX_SEARCH_CHARS),
                Uri.encode(query.take(MAX_SEARCH_CHARS)),
            )
            else -> query
        }
        val validated = runCatching { URI(url).parseServerAuthority() }.getOrNull()
            ?.takeIf { isValidNetworkUri(it, url) }
            ?: return OfflineObservation(
                appStr(R.string.offline_url_unavailable, "Address is unavailable or page link changed."),
                false,
            )
        val host = validated.host.orEmpty()
        val blockedObs = OfflineObservation(
            appStr(R.string.offline_local_url_forbidden, "Navigating to local or internal network addresses is forbidden."),
            true,
        )
        val (title, detail) = buildApprovalPrompt(validated, action == OfflineAction.DOWNLOAD_LINK, sensitiveReadOccurred)
        val outcome: OfflineObservation = when {
            !isLexicallyPublicHost(host) -> blockedObs
            !approve(title, detail) -> OfflineObservation(
                appStr(R.string.offline_network_action_cancelled, "Network action cancelled."),
                true,
            )
            !hasConfiguredProxyRoute(freshState(), origin, url) && !isDnsPublicNetworkHost(host) -> blockedObs
            fromDom && domAction("resolve_link")?.optString("href") != url -> changed
            else -> {
                val downloading = action == OfflineAction.DOWNLOAD_LINK
                if (downloading) navHooks.startDownload(url) else navHooks.navigateToUrl(url, origin.isOffline)
                OfflineObservation(
                    if (downloading) {
                        appStr(R.string.offline_download_added, "Download added.")
                    } else {
                        appStr(R.string.offline_opening_site_named, "Opening site %1\$s.", host)
                    },
                    true,
                )
            }
        }
        return outcome
    }

    private fun buildApprovalPrompt(
        validated: URI,
        downloading: Boolean,
        sensitiveReadOccurred: Boolean,
    ): Pair<String, String> {
        val title = when {
            sensitiveReadOccurred -> appStr(R.string.offline_confirm_external_nav, "Open external link after reading data?")
            downloading -> appStr(R.string.offline_confirm_download_file, "Download file?")
            else -> appStr(R.string.offline_confirm_open_url, "Open web address?")
        }
        val detail = if (sensitiveReadOccurred) {
            appStr(
                R.string.offline_verify_private_url,
                "Conversation contains private data — verify URL before navigating:\n%1\$s",
                validated.toASCIIString(),
            )
        } else {
            validated.toASCIIString()
        }
        return title to detail
    }

    private fun hasConfiguredProxyRoute(curState: MBrowserUiState, origin: BrowserTabState, url: String): Boolean {
        val route = runCatching {
            curState.proxyRouting().resolve(url, origin.incognito, origin.incognitoProxyEnabled)
        }.getOrNull() ?: return false
        return route.profile != null || route.blocked
    }

    private fun isValidNetworkUri(uri: URI, rawUrl: String): Boolean {
        val schemeOk = uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https")
        return schemeOk && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            uri.port in -1..MAX_PORT && rawUrl.length <= MAX_URL_CHARS
    }

    internal fun isLexicallyPublicHost(rawHost: String): Boolean =
        app.mbrowser.engine.NetworkAddressPolicy.isLexicallyPublicHost(rawHost)

    private suspend fun isDnsPublicNetworkHost(rawHost: String): Boolean {
        val host = app.mbrowser.engine.NetworkAddressPolicy.normalizeHost(rawHost)
        return withContext(Dispatchers.IO) {
            runCatching {
                val addrs = InetAddress.getAllByName(host)
                addrs.isNotEmpty() && addrs.none(app.mbrowser.engine.NetworkAddressPolicy::isNonPublicAddress)
            }.getOrDefault(false)
        }
    }
}
