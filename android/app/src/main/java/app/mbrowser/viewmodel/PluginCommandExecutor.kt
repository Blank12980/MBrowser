package app.mbrowser.viewmodel

import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.PluginCapabilities
import app.mbrowser.data.PluginCapabilityRisk
import app.mbrowser.engine.AgentPatchValidator
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.rust.RustBridge
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal interface PluginCommandPorts {
    fun notify(message: String)
    fun openTab(url: String, incognito: Boolean)
    fun navigateTab(tabId: String, url: String, replaceHistory: Boolean)
    fun closeTab(tabId: String)
    fun reloadActiveTab()
    fun addBookmark(title: String, url: String, folder: String)
    fun removeBookmark(url: String)
    fun updateSetting(key: String, value: String)
    fun addAdblockRules(rules: List<String>)
    fun setSiteZoom(host: String, zoomPct: Int)
    fun triggerTranslatePage(targetLang: String)
    fun toggleReaderMode()
    fun startDownload(url: String, filenameHint: String, sourceTab: BrowserTabState? = null)
    fun canRunJsForPlugin(pluginId: String, incognito: Boolean = false): Boolean
    fun canRunInIncognito(pluginId: String): Boolean = false
}

/**
 * Validates and executes `HostCommand` side effects emitted by plugins.
 * All DOM patches reuse [AgentPatchValidator] unless the plugin explicitly holds `dom.js`.
 */
internal class PluginCommandExecutor(
    private val state: UiStateHolder,
    private val geckoEngine: MBrowserGeckoEngine?,
    private val ports: PluginCommandPorts,
) {
    fun executeCommands(
        commandsJson: String,
        sourcePluginId: String? = null,
        sourceIncognito: Boolean = state.value.activeTab.incognito,
    ) {
        val array = runCatching {
            RustBridge.json.parseToJsonElement(commandsJson) as? JsonArray
        }.getOrNull() ?: return
        array.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            executeSingle(obj, sourcePluginId, sourceIncognito)
        }
    }

    fun executeJsonCommands(
        commands: JSONArray?,
        sourcePluginId: String? = null,
        sourceIncognito: Boolean = state.value.activeTab.incognito,
    ) {
        if (commands == null) return
        for (i in 0 until commands.length()) {
            val obj = commands.optJSONObject(i)
            val mapped = obj?.let {
                runCatching { RustBridge.json.parseToJsonElement(it.toString()).jsonObject }.getOrNull()
            }
            if (mapped != null) executeSingle(mapped, sourcePluginId, sourceIncognito)
        }
    }

    fun applyDomPatch(
        tabId: String,
        css: String,
        banner: String,
        domOpsJson: String,
        js: String,
        sourcePluginId: String? = null,
        sourceIncognito: Boolean = state.value.activeTab.incognito,
    ) {
        val targetId = tabId.ifBlank { state.value.activeTabId }
        val targetTab = state.value.tabs.firstOrNull { it.id == targetId } ?: return
        if (!canAccessTab(targetTab, sourcePluginId, sourceIncognito)) return
        val allowJs = js.isNotBlank() &&
            sourcePluginId != null &&
            ports.canRunJsForPlugin(sourcePluginId, targetTab.incognito)
        val validation = AgentPatchValidator.validate(css, domOpsJson, if (allowJs) null else js)
        if (!validation.isValid) {
            ports.notify(validation.errorMessage ?: "Plugin DOM patch rejected")
            return
        }
        geckoEngine?.sendTabCommand("applyPluginPatch", targetId) {
            put("css", css)
            put("banner", banner)
            put("domOpsJson", domOpsJson)
            put("js", if (allowJs) js else "")
            put("allowJs", allowJs)
        }
    }

    private fun canAccessTab(
        targetTab: BrowserTabState,
        sourcePluginId: String?,
        sourceIncognito: Boolean,
    ): Boolean {
        if (!targetTab.incognito) return true
        if (!sourceIncognito) return false
        return sourcePluginId == null || ports.canRunInIncognito(sourcePluginId)
    }

    private fun executeSingle(cmd: JsonObject, sourcePluginId: String?, sourceIncognito: Boolean) {
        val kind = cmd.strAny("kind")
        when (kind) {
            "show_toast" -> cmd.strAny("message").takeIf { it.isNotBlank() }?.let(ports::notify)
            "open_tab" -> cmd.strAny("url").takeIf(::isSafeWebUrl)?.let { url ->
                val requestedIncog = cmd.boolAny("incognito")
                ports.openTab(url, sourceIncognito || requestedIncog)
            }
            "navigate_tab" -> cmd.strAny("url").takeIf(::isSafeWebUrl)?.let { url ->
                val targetId = cmd.strAny("tab_id", "tabId").ifBlank { state.value.activeTabId }
                val targetTab = state.value.tabs.firstOrNull { it.id == targetId } ?: return
                if (!canAccessTab(targetTab, sourcePluginId, sourceIncognito)) return
                ports.navigateTab(
                    targetId,
                    url,
                    cmd.boolAny("replace_history", "replaceHistory"),
                )
            }
            "close_tab" -> cmd.strAny("tab_id", "tabId").takeIf { it.isNotBlank() }?.let { targetId ->
                val targetTab = state.value.tabs.firstOrNull { it.id == targetId } ?: return
                if (!canAccessTab(targetTab, sourcePluginId, sourceIncognito)) return
                ports.closeTab(targetId)
            }
            "reload_tab" -> ports.reloadActiveTab()
            "add_bookmark" -> if (!sourceIncognito) executeAddBookmark(cmd)
            "remove_bookmark" -> if (!sourceIncognito) {
                cmd.strAny("url").takeIf { it.isNotBlank() }?.let(ports::removeBookmark)
            }
            "inject_dom_patch" -> applyDomPatch(
                tabId = cmd.strAny("tab_id", "tabId"),
                css = cmd.strAny("css"),
                banner = cmd.strAny("banner"),
                domOpsJson = cmd.strAny("dom_ops_json", "domOpsJson"),
                js = cmd.strAny("js"),
                sourcePluginId = sourcePluginId,
                sourceIncognito = sourceIncognito,
            )
            "update_setting" -> executeUpdateSetting(cmd)
            "add_adblock_rules" -> executeAddAdblockRules(cmd)
            "set_site_zoom" -> executeSetSiteZoom(cmd)
            "trigger_translate_page" -> ports.triggerTranslatePage(cmd.strAny("target_lang", "targetLang"))
            "toggle_reader_mode" -> ports.toggleReaderMode()
            "start_download" -> cmd.strAny("url").takeIf(::isSafeWebUrl)?.let { url ->
                val sourceTab = state.value.tabs.firstOrNull { it.incognito == sourceIncognito && it.id == state.value.activeTabId }
                    ?: state.value.activeTab.takeIf { it.incognito == sourceIncognito }
                ports.startDownload(url, cmd.strAny("filename_hint", "filenameHint"), sourceTab)
            }
        }
    }

    private fun executeAddBookmark(cmd: JsonObject) {
        val url = cmd.strAny("url")
        if (!isSafeWebUrl(url)) return
        ports.addBookmark(cmd.strAny("title").ifBlank { url }, url, cmd.strAny("folder").ifBlank { "General" })
    }

    private fun executeUpdateSetting(cmd: JsonObject) {
        val key = cmd.strAny("key")
        val value = (cmd["value"] as? JsonPrimitive)?.contentOrNull ?: return
        if (key in SAFE_PLUGIN_SETTINGS) {
            ports.updateSetting(key, value)
        }
    }

    private fun executeAddAdblockRules(cmd: JsonObject) {
        val arr = cmd["rules"] as? JsonArray ?: return
        val rules = arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .filter { it.isNotEmpty() && it.length <= MAX_RULE_LEN }
            .take(MAX_RULES_BATCH)
        if (rules.isNotEmpty()) ports.addAdblockRules(rules)
    }

    private fun executeSetSiteZoom(cmd: JsonObject) {
        val host = cmd.strAny("host").trim().lowercase()
        val pct = cmd.intAny("zoom_pct", "zoomPct") ?: return
        if (host.isNotBlank()) ports.setSiteZoom(host, pct.coerceIn(MIN_ZOOM_PCT, MAX_ZOOM_PCT))
    }

    private fun JsonObject.strAny(vararg keys: String): String {
        for (k in keys) {
            val v = (this[k] as? JsonPrimitive)?.contentOrNull
            if (v != null) return v
        }
        return ""
    }

    private fun JsonObject.boolAny(vararg keys: String): Boolean {
        for (k in keys) {
            val p = this[k] as? JsonPrimitive ?: continue
            p.booleanOrNull?.let { return it }
            p.contentOrNull?.toBooleanStrictOrNull()?.let { return it }
        }
        return false
    }

    private fun JsonObject.intAny(vararg keys: String): Int? {
        for (k in keys) {
            val p = this[k] as? JsonPrimitive ?: continue
            p.intOrNull?.let { return it }
            p.contentOrNull?.toIntOrNull()?.let { return it }
        }
        return null
    }

    companion object {
        private const val MIN_ZOOM_PCT = 50
        private const val MAX_ZOOM_PCT = 200
        private const val MAX_RULE_LEN = 512
        private const val MAX_RULES_BATCH = 64
        private const val ASCII_CONTROL_LIMIT = 0x20
        private const val ASCII_DEL = 0x7F
        val SAFE_PLUGIN_SETTINGS = setOf(
            "theme",
            "readerTheme",
            "autoHideChrome",
            "chromePinned",
            "pullToRefreshEnabled",
        )

        fun isSafeWebUrl(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty() || trimmed.any { it.code < ASCII_CONTROL_LIMIT || it.code == ASCII_DEL }) {
                return false
            }
            val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val scheme = parsed.scheme?.lowercase() ?: return false
            return (scheme == "http" || scheme == "https") &&
                !parsed.host.isNullOrBlank() &&
                parsed.userInfo.isNullOrEmpty()
        }

        fun hasHighRiskCap(caps: List<String>): Boolean =
            caps.any { PluginCapabilities.describe(it).risk == PluginCapabilityRisk.HIGH }
    }
}

internal fun JSONObject.optStringOrNull(key: String): String? =
    if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null
