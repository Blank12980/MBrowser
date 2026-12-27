package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ReadingListEntry
import app.mbrowser.engine.agent.OfflineAgentContext
import app.mbrowser.engine.agent.OfflineObservation
import app.mbrowser.engine.appStr
import kotlinx.coroutines.Job
import org.json.JSONObject

private const val OAC_MAX_FIND_LINES = 5
private const val OAC_MAX_FIND_CHARS = 900
private const val OAC_MAX_CONFIRM_DETAIL = 160
private val OAC_VALID_THEMES = setOf("system", "light", "dark")

internal data class OfflineTurnSecurityState(
    var sensitiveReadOccurred: Boolean = false,
    var untrustedContextLoaded: Boolean = false,
)

internal data class OfflineBrowserContext(
    val tab: BrowserTabState,
    val tabs: List<BrowserTabState>,
    val saved: List<ReadingListEntry>,
    val dom: JSONObject?,
    val pageText: String,
    override val promptData: String,
) : OfflineAgentContext {
    override val scope: String = "${tab.id}|${tab.url}|${dom?.optInt("scrollY")}"
}

internal suspend fun handleOfflineNewTabHelper(
    origin: BrowserTabState,
    security: OfflineTurnSecurityState,
    navHooks: OfflineAgentNavHooks,
    approve: suspend (String, String) -> Boolean,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation {
    val blocked = security.untrustedContextLoaded && !approve(
        appStr(R.string.offline_confirm_new_tab, "Open new tab?"),
        appStr(R.string.offline_requested_with_web_context, "Requested while active web page content was present."),
    )
    return if (blocked) {
        result(appStr(R.string.offline_new_tab_cancelled, "Opening tab cancelled."), true)
    } else {
        navHooks.createTab(origin.incognito)
        result(appStr(R.string.offline_new_tab_opened, "New tab opened."), true)
    }
}

internal suspend fun openOfflineSavedByIdHelper(
    context: OfflineBrowserContext,
    curState: MBrowserUiState,
    id: Int,
    security: OfflineTurnSecurityState,
    navHooks: OfflineAgentNavHooks,
    approve: suspend (String, String) -> Boolean,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation {
    val item = context.saved.getOrNull(id - 1)?.takeIf { it in curState.readingList }
        ?: return result(
            appStr(R.string.offline_saved_num_unavailable, "Offline copy with that number is unavailable."),
            false,
        )
    if (security.untrustedContextLoaded &&
        !approve(
            appStr(R.string.offline_confirm_open_saved, "Open offline copy?"),
            item.title.take(OAC_MAX_CONFIRM_DETAIL),
        )
    ) {
        return result(appStr(R.string.offline_open_saved_cancelled, "Opening offline copy cancelled."), true)
    }
    navHooks.openOfflineReadingItem(item)
    return result(
        appStr(R.string.offline_opening_saved_named, "Opening offline copy \"%1\$s\".", item.title),
        true,
    )
}

internal fun findTextOnOfflinePageHelper(
    curState: MBrowserUiState,
    context: OfflineBrowserContext,
    query: String,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation {
    if (!curState.agentUsePageContext || context.pageText.isBlank()) {
        return result(appStr(R.string.offline_find_needs_page_text, "Page text is required to search."), false)
    }
    val hits = context.pageText.lineSequence().filter { it.contains(query, true) }.take(OAC_MAX_FIND_LINES)
        .joinToString("\n").take(OAC_MAX_FIND_CHARS)
        .ifBlank { appStr(R.string.offline_find_no_matches, "No matches found in available page text.") }
    return result(hits, false)
}

internal suspend fun applyOfflineThemeHelper(
    query: String,
    origin: BrowserTabState,
    job: Job,
    actionsHandler: AgentActionsHandler,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation {
    if (query !in OAC_VALID_THEMES) {
        return result(appStr(R.string.offline_valid_themes, "Available themes: system, light, dark."), false)
    }
    val response = actionsHandler.handleAgentAction(
        JSONObject().put("kind", "setSetting").put("args", JSONObject().put("setting", "theme").put("value", query)),
        origin,
        job,
    )
    return result(
        if (response.optString("status") == "applied") {
            appStr(R.string.offline_theme_changed, "Theme updated.")
        } else {
            appStr(R.string.offline_theme_cancelled, "Theme change cancelled.")
        },
        true,
    )
}

internal suspend fun handleOfflineBackHelper(
    origin: BrowserTabState,
    navHooks: OfflineAgentNavHooks,
    approve: suspend (String, String) -> Boolean,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation {
    if (!origin.isOffline && !origin.canGoBack) {
        return result(appStr(R.string.offline_no_prev_page, "No previous page."), true)
    }
    if (!origin.isOffline &&
        !approve(appStr(R.string.offline_confirm_go_back, "Go to previous page?"), origin.title.take(OAC_MAX_CONFIRM_DETAIL))
    ) {
        return result(appStr(R.string.offline_nav_cancelled, "Navigation cancelled."), true)
    }
    navHooks.browserBack()
    return result(appStr(R.string.offline_went_back, "Went back."), true)
}

internal suspend fun handleOfflineForwardHelper(
    origin: BrowserTabState,
    navHooks: OfflineAgentNavHooks,
    approve: suspend (String, String) -> Boolean,
    result: (String, Boolean) -> OfflineObservation,
): OfflineObservation {
    if (!origin.canGoForward || origin.isOffline) {
        return result(appStr(R.string.offline_no_next_page, "No next page."), true)
    }
    if (!approve(appStr(R.string.offline_confirm_go_forward, "Go to next page?"), origin.title.take(OAC_MAX_CONFIRM_DETAIL))) {
        return result(appStr(R.string.offline_nav_cancelled, "Navigation cancelled."), true)
    }
    navHooks.goForward(origin.id)
    return result(appStr(R.string.offline_went_forward, "Went forward."), true)
}
