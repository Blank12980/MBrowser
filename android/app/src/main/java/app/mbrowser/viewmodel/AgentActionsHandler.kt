package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.data.ReaderTheme
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.AgentPatchValidator
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal interface AgentSettingsHooks {
    fun updateCustomization(update: CustomizationConfig.() -> CustomizationConfig)
    fun updateReaderPreferences(update: ReaderPreferences.() -> ReaderPreferences)
    fun restoreChrome()
    fun syncEngineConfig()
}

/**
 * Handles AI assistant interactive confirmations, setting changes,
 * image-generation confirmations, and DOM patch application/undo.
 */
internal class AgentActionsHandler(
    private val state: UiStateHolder,
    private val geckoEngine: MBrowserGeckoEngine,
    private val settingsHooks: AgentSettingsHooks,
) {
    private val approvalMutex = Mutex()
    private var agentApproval: CompletableDeferred<Boolean>? = null

    fun decideAgentAction(id: String, allowed: Boolean) {
        if (state.value.agentConfirmation?.id != id) return
        state.update { it.copy(agentConfirmation = null) }
        agentApproval?.complete(allowed)
        agentApproval = null
    }

    suspend fun awaitAgentApproval(request: AgentConfirmation, job: Job): Boolean = approvalMutex.withLock {
        val approval = CompletableDeferred<Boolean>(job)
        agentApproval = approval
        state.update { it.copy(agentConfirmation = request) }
        try {
            approval.await()
        } catch (_: CancellationException) {
            false
        } finally {
            if (state.value.agentConfirmation?.id == request.id) {
                decideAgentAction(request.id, false)
            } else if (agentApproval === approval) {
                agentApproval = null
            }
        }
    }

    fun agentSettings(): JSONObject {
        val st = state.value
        val cfg = st.customization
        val engines = JSONArray().apply {
            cfg.searchEngines.forEach { se ->
                put(JSONObject().put("id", se.id).put("name", se.name))
            }
        }
        return JSONObject()
            .put("profileName", st.activeProfile.name)
            .put("theme", cfg.theme.name.lowercase())
            .put("accentColor", cfg.accentColorHex)
            .put("addressSearchEngine", cfg.activeSearchEngineId)
            .put("homeSearchEngine", cfg.homeSearchEngineId)
            .put("availableSearchEngines", engines)
            .put("autoHideChrome", cfg.autoHideChrome)
            .put("chromePinned", cfg.chromePinned)
            .put("chromeRevealMode", cfg.chromeRevealMode.name)
            .put("chromeToggleCooldownMs", cfg.chromeToggleCooldownMs)
            .put("keyboardOverlaysContent", cfg.keyboardOverlaysContent)
            .put("readerTheme", st.readerPreferences.theme.name.lowercase())
            .put("readerFontSizeSp", st.readerPreferences.fontSizeSp)
            .put("bannerDurationSeconds", cfg.bannerDurationSeconds)
    }

    private data class AgentSettingResolution(
        val theme: ThemePreference? = null,
        val readerTheme: ReaderTheme? = null,
        val searchEngine: app.mbrowser.data.SearchEngineEntry? = null,
        val toggle: Boolean? = null,
        val settingLabel: String = "",
        val isValid: Boolean = false,
    )

    suspend fun handleAgentAction(event: JSONObject, tab: BrowserTabState, job: Job): JSONObject {
        fun valid() = job.isActive && state.value.activeProfileId == tab.profileId &&
            state.value.activeTab.incognito == tab.incognito && state.value.showAgentSheet
        val declined = JSONObject().put("status", "declined").put("allowed", false)
        if (!valid()) return declined
        val kind = event.optString("kind")
        return if (kind == "confirmFetch") {
            handleConfirmFetch(event, job, declined, ::valid)
        } else {
            handleSettingOrImageAction(event, kind == "confirmImage", job, declined, ::valid)
        }
    }

    private suspend fun handleConfirmFetch(
        event: JSONObject,
        job: Job,
        declined: JSONObject,
        isValid: () -> Boolean,
    ): JSONObject {
        val url = event.optString("url")
        val text = event.optString("text").ifBlank { url }
        val request = AgentConfirmation(
            id = UUID.randomUUID().toString(),
            title = appStr(R.string.agent_confirm_external_title, "Allow external request from assistant?"),
            detail = text,
        )
        return if (awaitAgentApproval(request, job) && isValid()) JSONObject().put("allowed", true) else declined
    }

    private suspend fun handleSettingOrImageAction(
        event: JSONObject,
        image: Boolean,
        job: Job,
        declined: JSONObject,
        isValid: () -> Boolean,
    ): JSONObject {
        val args = event.optJSONObject("args")
        val setting = args?.optString("setting").orEmpty()
        val rawValue = args?.optString("value").orEmpty().trim()
        val resolved = resolveAgentSetting(setting, rawValue)
        if (!image && !resolved.isValid) {
            return JSONObject().put("status", "invalid")
        }
        val request = buildApprovalConfirmation(event, image, resolved)
        return when {
            !awaitAgentApproval(request, job) || !isValid() -> declined
            image -> JSONObject().put("allowed", true)
            else -> {
                applySettingChange(
                    setting,
                    resolved.theme,
                    resolved.readerTheme,
                    resolved.searchEngine,
                    resolved.toggle,
                )
                JSONObject().put("status", "applied").put("value", agentSettings().opt(setting))
            }
        }
    }

    private fun resolveAgentSetting(setting: String, rawValue: String): AgentSettingResolution {
        val value = rawValue.lowercase()
        val stNow = state.value
        val settingLabel = settingLabelForKey(setting)
        val theme = if (setting == "theme") ThemePreference.entries.firstOrNull { it.name.equals(value, true) } else null
        val readerTheme =
            if (setting == "readerTheme") ReaderTheme.entries.firstOrNull { it.name.equals(value, true) } else null
        val searchEngine = if (setting == "addressSearchEngine" || setting == "homeSearchEngine") {
            stNow.customization.searchEngines.firstOrNull {
                it.id.equals(value, true) || it.name.equals(rawValue, true)
            }
        } else null
        val toggle = value.toBooleanStrictOrNull()
        val valid = settingLabel.isNotBlank() && when (setting) {
            "theme" -> theme != null
            "readerTheme" -> readerTheme != null
            "addressSearchEngine", "homeSearchEngine" -> searchEngine != null
            else -> toggle != null
        }
        return AgentSettingResolution(theme, readerTheme, searchEngine, toggle, settingLabel, valid)
    }

    private fun buildApprovalConfirmation(
        event: JSONObject,
        image: Boolean,
        resolved: AgentSettingResolution,
    ): AgentConfirmation {
        val detail = if (image) {
            buildImageApprovalDetail(event)
        } else {
            val newValue = resolved.theme?.label
                ?: resolved.readerTheme?.label
                ?: resolved.searchEngine?.name
                ?: if (resolved.toggle == true) {
                    appStr(R.string.common_enable, "Enable")
                } else {
                    appStr(R.string.common_disable, "Disable")
                }
            "${resolved.settingLabel} · $newValue"
        }
        val title = if (image) {
            appStr(R.string.agent_confirm_generate_image, "Generate image?")
        } else {
            appStr(R.string.agent_confirm_change_setting, "Change browser setting?")
        }
        return AgentConfirmation(id = UUID.randomUUID().toString(), title = title, detail = detail)
    }

    fun applyOrUndoAgentPatch(message: AgentChatMessage, remove: Boolean) {
        val tab = state.value.activeTab
        val sameTab = message.patchTabId == null || message.patchTabId == tab.id
        if (!sameTab || message.patchPageUrl != tab.url || state.value.showNewTabHome) {
            state.update {
                it.copy(
                    statusBanner = appStr(
                        R.string.agent_patch_open_target_page,
                        "Open the page where the patch was suggested",
                    ),
                )
            }
            return
        }
        val css = message.domPatchCss.orEmpty()
        if (!remove) {
            val validation = AgentPatchValidator.validate(css, message.domOpsJson, message.domPatchJs)
            if (!validation.isValid) {
                state.update {
                    it.copy(
                        statusBanner = validation.errorMessage ?: appStr(
                            R.string.agent_patch_forbidden_constructs,
                            "Patch contains forbidden constructs",
                        ),
                    )
                }
                return
            }
        }
        if (remove) {
            geckoEngine.sendTabCommand("undoAgentPatch", tab.id)
        } else {
            geckoEngine.sendTabCommand("applyAgentPatch", tab.id) {
                put("css", css)
                put("banner", message.domPatchBanner.orEmpty())
                put("domOpsJson", message.domOpsJson.orEmpty())
            }
        }
        state.update { st ->
            val updateMsgs: (AgentConversation) -> AgentConversation = { conv ->
                conv.copy(messages = conv.messages.map { m ->
                    if (m.id == message.id) m.copy(domPatchApplied = !remove) else m
                })
            }
            st.copy(
                agentConversations = st.agentConversations.map(updateMsgs),
                privateAgentConversations = st.privateAgentConversations.map(updateMsgs),
                statusBanner = if (remove) {
                    appStr(R.string.agent_patch_undone, "Page changes reverted")
                } else {
                    appStr(R.string.agent_patch_applied, "Patch applied to page")
                },
            )
        }
    }

    private fun buildImageApprovalDetail(event: JSONObject): String {
        val names = event.optJSONArray("references")
        return buildString {
            append(
                appStr(
                    R.string.agent_image_cost_detail,
                    "Model %1\$s. The provider may charge for this request.\n\n",
                    event.optString("model"),
                ),
            )
            append(event.optString("text"))
            if (names != null && names.length() > 0) {
                append('\n').append('\n')
                    .append(appStr(R.string.agent_image_references_header, "References to be sent"))
                    .append('\n')
                append((0 until names.length()).joinToString(separator = "\n") { names.optString(it) })
            }
        }
    }

    private fun applySettingChange(
        setting: String,
        theme: ThemePreference?,
        readerTheme: ReaderTheme?,
        searchEngine: app.mbrowser.data.SearchEngineEntry?,
        toggle: Boolean?,
    ) {
        when (setting) {
            "theme", "autoHideChrome", "chromePinned", "keyboardOverlaysContent", "addressSearchEngine", "homeSearchEngine" -> {
                settingsHooks.updateCustomization {
                    when (setting) {
                        "theme" -> copy(theme = requireNotNull(theme))
                        "autoHideChrome" -> copy(autoHideChrome = requireNotNull(toggle))
                        "chromePinned" -> copy(chromePinned = requireNotNull(toggle))
                        "keyboardOverlaysContent" -> copy(keyboardOverlaysContent = requireNotNull(toggle))
                        "addressSearchEngine" -> copy(activeSearchEngineId = requireNotNull(searchEngine).id)
                        "homeSearchEngine" -> copy(homeSearchEngineId = requireNotNull(searchEngine).id)
                        else -> this
                    }
                }
                if (setting == "chromePinned" || (setting == "autoHideChrome" && toggle == false)) {
                    settingsHooks.restoreChrome()
                }
            }
            "readerTheme" -> {
                settingsHooks.updateReaderPreferences { copy(theme = requireNotNull(readerTheme)) }
            }
        }
    }

    private fun settingLabelForKey(setting: String): String = when (setting) {
        "theme" -> appStr(R.string.agent_setting_theme, "UI theme")
        "autoHideChrome" -> appStr(R.string.agent_setting_auto_hide_chrome, "Auto-hide toolbar")
        "chromePinned" -> appStr(R.string.agent_setting_chrome_pinned, "Pin toolbar")
        "keyboardOverlaysContent" -> appStr(R.string.agent_setting_keyboard_overlay, "Keyboard overlays content")
        "addressSearchEngine" -> appStr(R.string.agent_setting_address_search, "Address bar search engine")
        "homeSearchEngine" -> appStr(R.string.agent_setting_home_search, "Start page search engine")
        "readerTheme" -> appStr(R.string.agent_setting_reader_theme, "Reader mode theme")
        else -> ""
    }
}
