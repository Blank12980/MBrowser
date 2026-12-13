package app.mbrowser.viewmodel

import app.mbrowser.data.BookmarkEntry
import app.mbrowser.data.LibraryBookEntry
import app.mbrowser.engine.agent.OfflineAction
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationPipelineMode
import app.mbrowser.engine.translation.TranslationSettings

private const val MAX_BOOKMARKS_LIST = 12
private const val MAX_SEARCH_BOOK_RESULTS = 6
private const val MAX_DOC_EXCERPT_CHARS = 2_800
private const val MAX_BOOK_SNIPPET_CHARS = 240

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
        approve: suspend (String, String) -> Boolean,
    ): OfflineObservation = when (action) {
        OfflineAction.SUMMARIZE_DOCUMENT -> summarizeDocument(curState, navHooks)
        OfflineAction.SEARCH_BOOK -> searchBook(query, curState, navHooks)
        OfflineAction.BOOKMARKS -> listOrSearchBookmarks(query, curState.bookmarks)
        OfflineAction.TRANSLATE_PAGE -> translatePage(curState, navHooks, approve)
        OfflineAction.READER_MODE -> {
            navHooks.toggleReaderMode()
            OfflineObservation("Режим чтения переключён.", terminal = true)
        }
        OfflineAction.TOGGLE_PROXY -> toggleProxy(navHooks, approve)
        else -> OfflineObservation("Неизвестная команда.", terminal = false)
    }

    private suspend fun summarizeDocument(
        curState: MBrowserUiState,
        navHooks: OfflineAgentNavHooks,
    ): OfflineObservation {
        val doc = curState.localDocument
        val title = doc?.name ?: curState.libraryBooks.firstOrNull()?.title ?: "Документ"
        val excerpt = navHooks.readActiveDocumentExcerpt(MAX_DOC_EXCERPT_CHARS)
        return if (excerpt.isNullOrBlank()) {
            OfflineObservation(
                "Сейчас нет открытого документа или книги с читаемым текстом. Откройте книгу или PDF и повторите.",
                terminal = true,
            )
        } else {
            OfflineObservation("Содержимое документа «$title»:\n$excerpt", terminal = false)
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
        return if (libMatches.isNotEmpty()) {
            val formatted = libMatches.joinToString("\n") { "• ${it.title} (${it.format}) — ${it.author.ifBlank { "автор неизвестен" }}" }
            OfflineObservation("Найдено в библиотеке:\n$formatted", terminal = false)
        } else {
            OfflineObservation("Совпадений по «$query» в открытой книге и библиотеке не найдено.", false)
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
            return OfflineObservation("Список закладок пуст.", terminal = false)
        }
        val showAll = query == "*" || query.equals("все", ignoreCase = true)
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
            "По запросу «$query» закладок не найдено."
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
    ): OfflineObservation {
        val usesCloud = isCloudTranslationConfigured(curState.translationSettings)
        if (usesCloud) {
            val allowed = approve(
                "Перевести страницу через сеть?",
                "Выбран облачный или гибридный переводчик (${curState.translationSettings.effectivePipelineMode().label}).",
            )
            if (!allowed) return OfflineObservation("Перевод страницы отменён.", terminal = true)
        }
        navHooks.translateActivePage()
        return OfflineObservation("Запущен перевод текущей страницы.", terminal = true)
    }

    private fun isCloudTranslationConfigured(settings: TranslationSettings): Boolean =
        !settings.offlineOnly &&
            (settings.effectivePipelineMode() == TranslationPipelineMode.HYBRID || settings.nativeEngine == TranslationEngineKind.LLM)

    private suspend fun toggleProxy(
        navHooks: OfflineAgentNavHooks,
        approve: suspend (String, String) -> Boolean,
    ): OfflineObservation {
        val allowed = approve(
            "Переключить прокси?",
            "Изменит маршрутизацию сетевых запросов для текущей вкладки/сайта.",
        )
        if (!allowed) return OfflineObservation("Переключение прокси отменено.", terminal = true)
        val changed = navHooks.toggleQuickProxy()
        return OfflineObservation(
            if (changed) "Настройки прокси переключены." else "Нет активного правила прокси для текущей вкладки.",
            terminal = true,
        )
    }
}
