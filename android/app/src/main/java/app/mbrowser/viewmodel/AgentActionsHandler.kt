package app.mbrowser.viewmodel

import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.ReaderPreferences
import app.mbrowser.data.ReaderTheme
import app.mbrowser.data.ThemePreference
import app.mbrowser.engine.MBrowserGeckoEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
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
    private val persistence: ProfilePersistencePort,
    private val geckoEngine: MBrowserGeckoEngine,
    private val settingsHooks: AgentSettingsHooks,
) {
    private var agentApproval: CompletableDeferred<Boolean>? = null

    fun decideAgentAction(id: String, allowed: Boolean) {
        if (state.value.agentConfirmation?.id != id) return
        state.update { it.copy(agentConfirmation = null) }
        agentApproval?.complete(allowed)
        agentApproval = null
    }

    suspend fun awaitAgentApproval(request: AgentConfirmation, job: Job): Boolean {
        val approval = CompletableDeferred<Boolean>(job)
        agentApproval = approval
        state.update { it.copy(agentConfirmation = request) }
        return try {
            approval.await()
        } catch (_: CancellationException) {
            false
        } finally {
            if (state.value.agentConfirmation?.id == request.id) {
                decideAgentAction(request.id, false)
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
            .put("adGuardEnabled", st.adBlockConfig.adGuardEnabled)
            .put("uBlockEnabled", st.adBlockConfig.uBlockEnabled)
            .put("blockThirdPartyCookies", st.fingerprintConfig.blockThirdPartyCookies)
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
        val image = event.optString("kind") == "confirmImage"
        val args = event.optJSONObject("args")
        val setting = args?.optString("setting").orEmpty()
        val rawValue = args?.optString("value").orEmpty().trim()
        val resolved = resolveAgentSetting(setting, rawValue)
        if (!image && !resolved.isValid) {
            return JSONObject().put("status", "invalid")
        }
        val request = buildApprovalConfirmation(event, image, setting, resolved)
        return when {
            !awaitAgentApproval(request, job) || !valid() -> declined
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
        val settingLabel = SETTING_LABELS[setting].orEmpty()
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
        setting: String,
        resolved: AgentSettingResolution,
    ): AgentConfirmation {
        val isPrivacyWeakening = resolved.toggle == false && setting in PRIVACY_SETTINGS
        val detail = if (image) {
            buildImageApprovalDetail(event)
        } else {
            val newValue = resolved.theme?.label
                ?: resolved.readerTheme?.label
                ?: resolved.searchEngine?.name
                ?: if (resolved.toggle == true) "Включить" else "Выключить"
            buildString {
                append("${resolved.settingLabel} · $newValue")
                if (isPrivacyWeakening) {
                    append('\n').append('\n')
                    append("Внимание: отключение этой защиты снижает приватность на сайтах.")
                }
            }
        }
        val title = when {
            image -> "Создать изображение?"
            isPrivacyWeakening -> "Отключить защиту браузера?"
            else -> "Изменить настройку браузера?"
        }
        return AgentConfirmation(id = UUID.randomUUID().toString(), title = title, detail = detail)
    }

    fun applyOrUndoAgentPatch(message: AgentChatMessage, remove: Boolean) {
        val tab = state.value.activeTab
        if (message.patchPageUrl != tab.url || state.value.showNewTabHome) {
            state.update { it.copy(statusBanner = "Откройте страницу, для которой предложена правка") }
            return
        }
        val css = message.domPatchCss.orEmpty()
        if (!remove && UNSAFE_CSS_REGEX.containsMatchIn(css)) {
            state.update { it.copy(statusBanner = "Правка запрашивает внешние ресурсы") }
            return
        }
        val js = message.domPatchJs.orEmpty()
        if (!remove && js.isNotBlank() && UNSAFE_JS_REGEX.containsMatchIn(js)) {
            state.update { it.copy(statusBanner = "Правка JS содержит запрещённые сетевые или приватные операции") }
            return
        }
        if (remove) {
            geckoEngine.sendTabCommand("undoAgentPatch", tab.id)
        } else {
            geckoEngine.sendTabCommand("applyAgentPatch", tab.id) {
                put("css", css)
                put("banner", message.domPatchBanner.orEmpty())
                put("domOpsJson", message.domOpsJson.orEmpty())
                put("js", js)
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
                statusBanner = if (remove) "Изменения страницы отменены" else "Правка применена к странице",
            )
        }
    }

    private fun buildImageApprovalDetail(event: JSONObject): String {
        val names = event.optJSONArray("references")
        return buildString {
            append("Модель ${event.optString("model")}. Провайдер может списать плату за запрос.\n\n")
            append(event.optString("text"))
            if (names != null && names.length() > 0) {
                append('\n').append('\n').append("Референсы, которые будут отправлены").append('\n')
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
            "adGuardEnabled", "uBlockEnabled" -> {
                state.update { st ->
                    st.copy(
                        adBlockConfig = if (setting == "adGuardEnabled") {
                            st.adBlockConfig.copy(adGuardEnabled = requireNotNull(toggle))
                        } else {
                            st.adBlockConfig.copy(uBlockEnabled = requireNotNull(toggle))
                        },
                    )
                }
                settingsHooks.syncEngineConfig()
                persistence.persistActiveProfile()
            }
            "blockThirdPartyCookies" -> {
                state.update { st ->
                    st.copy(fingerprintConfig = st.fingerprintConfig.copy(blockThirdPartyCookies = requireNotNull(toggle)))
                }
                settingsHooks.syncEngineConfig()
                persistence.persistActiveProfile()
            }
            "readerTheme" -> {
                settingsHooks.updateReaderPreferences { copy(theme = requireNotNull(readerTheme)) }
            }
        }
    }

    private companion object {
        val UNSAFE_CSS_REGEX = Regex("""(?i)url\s*\(|@import|\\|image-set\s*\(""")
        val UNSAFE_JS_REGEX = Regex(
            """(?i)\b(fetch|XMLHttpRequest|WebSocket|EventSource|sendBeacon|cookie|""" +
                """localStorage|sessionStorage|indexedDB|eval|Function|importScripts)\b|""" +
                """\bimport\s*\(|\blocation\s*\.\s*(href|assign|replace)|window\s*\.\s*open\s*\(|<\s*script\b""",
        )
        val PRIVACY_SETTINGS = setOf("adGuardEnabled", "uBlockEnabled", "blockThirdPartyCookies")
        val SETTING_LABELS = mapOf(
            "theme" to "Тема интерфейса",
            "autoHideChrome" to "Автоматически скрывать шапку",
            "chromePinned" to "Закрепить шапку",
            "keyboardOverlaysContent" to "Клавиатура поверх интерфейса",
            "addressSearchEngine" to "Поиск в адресной строке",
            "homeSearchEngine" to "Поиск на стартовой",
            "adGuardEnabled" to "Блокировка рекламы (AdGuard)",
            "uBlockEnabled" to "Защита от трекеров (uBlock)",
            "blockThirdPartyCookies" to "Блокировка сторонних cookie",
            "readerTheme" to "Тема режима чтения",
        )
    }
}
