package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import app.mbrowser.data.BundledPluginCatalogEntry
import app.mbrowser.data.PluginProxyRuleOverride
import app.mbrowser.data.PluginThemeOverride
import app.mbrowser.data.PluginUiContributionState
import app.mbrowser.data.PluginUiMenuItem
import app.mbrowser.data.PluginUiWidgetCard
import app.mbrowser.engine.PluginPackageRepository
import app.mbrowser.rust.InstalledPluginDto
import app.mbrowser.rust.PluginHookMask
import app.mbrowser.rust.PluginLogEntryDto
import app.mbrowser.rust.PluginPackageInspectionDto
import app.mbrowser.rust.PluginStatePatchDto
import app.mbrowser.rust.PluginUiSnapshotWireDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.RustPluginBridge
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject

data class PendingPluginInstall(
    val packageBytes: ByteArray,
    val inspection: PluginPackageInspectionDto,
    val sourceLabel: String,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is PendingPluginInstall &&
            inspection == other.inspection && sourceLabel == other.sourceLabel)

    override fun hashCode(): Int = 31 * inspection.hashCode() + sourceLabel.hashCode()
}

data class PluginsUiState(
    val installed: List<InstalledPluginDto> = emptyList(),
    val catalog: List<BundledPluginCatalogEntry> = emptyList(),
    val uiSnapshot: PluginUiContributionState = PluginUiContributionState(),
    val pendingInstall: PendingPluginInstall? = null,
    val selectedPluginId: String? = null,
    val selectedLogs: List<PluginLogEntryDto> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

data class PluginNavResult(
    val handled: Boolean = false,
    val action: String = "allow",
    val url: String? = null,
    val query: String? = null,
    val incognito: Boolean = false,
    val banner: String? = null,
)

data class PluginDownloadResult(
    val blocked: Boolean = false,
    val url: String? = null,
    val filename: String? = null,
    val reason: String? = null,
)

/**
 * Coordinates the hybrid native + WASM Rust plugin system, lifecycle, permissions,
 * declarative UI contributions, and fast-path subsystem hook dispatches.
 */
class PluginsCoordinator internal constructor(
    private val appContext: Context,
    private val state: UiStateHolder,
    private val proxyPort: ProxyResolutionPort,
    private val commandExecutor: PluginCommandExecutor,
    private val onSyncEngineConfig: () -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _pluginsState = MutableStateFlow(PluginsUiState())
    val pluginsState: StateFlow<PluginsUiState> = _pluginsState.asStateFlow()
    private val profileEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val mutationMutex = kotlinx.coroutines.sync.Mutex()
    private val activeJobs = java.util.concurrent.CopyOnWriteArrayList<kotlinx.coroutines.Job>()

    val uiContributions: PluginUiContributionState
        get() = _pluginsState.value.uiSnapshot

    private fun runTracked(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        val job = scope.launch(ioDispatcher, block = block)
        activeJobs.add(job)
        job.invokeOnCompletion { activeJobs.remove(job) }
    }

    fun initForProfile(profileId: String, pluginsDir: String, syncConfig: Boolean = true) {
        profileEpoch.incrementAndGet()
        activeJobs.forEach { it.cancel() }
        activeJobs.clear()
        RustPluginBridge.initDir(pluginsDir, profileId)
        val installed = RustPluginBridge.listPlugins()
        val catalog = PluginPackageRepository.readBundledCatalog(appContext)
        val snapshot = queryUiSnapshot()
        _pluginsState.value = PluginsUiState(
            installed = installed,
            catalog = catalog,
            uiSnapshot = snapshot,
        )
        if (syncConfig) onSyncEngineConfig()
    }

    private fun refreshUiContributions() {
        if (!RustPluginBridge.hasHook(PluginHookMask.UI_RENDER)) return
        val epoch = profileEpoch.get()
        runTracked {
            val snapshot = queryUiSnapshot()
            if (profileEpoch.get() == epoch) {
                _pluginsState.update { it.copy(uiSnapshot = snapshot) }
            }
        }
    }

    fun refresh() {
        val epoch = profileEpoch.get()
        runTracked {
            val installed = RustPluginBridge.listPlugins()
            val catalog = if (_pluginsState.value.catalog.isEmpty()) {
                PluginPackageRepository.readBundledCatalog(appContext)
            } else {
                _pluginsState.value.catalog
            }
            val snapshot = queryUiSnapshot()
            if (profileEpoch.get() == epoch) {
                _pluginsState.update {
                    it.copy(installed = installed, catalog = catalog, uiSnapshot = snapshot)
                }
                onSyncEngineConfig()
            }
        }
    }

    fun openPluginDetail(pluginId: String, navigate: () -> Unit) {
        _pluginsState.update { it.copy(selectedPluginId = pluginId, errorMessage = null, statusMessage = null) }
        loadLogs(pluginId)
        navigate()
    }

    fun loadLogs(pluginId: String) {
        scope.launch(ioDispatcher) {
            val entries = RustPluginBridge.logs(pluginId)
            _pluginsState.update { cur ->
                if (cur.selectedPluginId == pluginId) cur.copy(selectedLogs = entries) else cur
            }
        }
    }

    fun inspectBundled(entry: BundledPluginCatalogEntry) {
        _pluginsState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
        scope.launch(ioDispatcher) {
            PluginPackageRepository.readBundledPackage(appContext, entry).fold(
                onSuccess = { bytes -> stageInspection(bytes, "Bundled catalog") },
                onFailure = { err -> fail(err.message ?: "Failed to load bundled plugin") },
            )
        }
    }

    fun inspectLocalUri(uri: Uri) {
        _pluginsState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
        scope.launch(ioDispatcher) {
            PluginPackageRepository.readPackageFromUri(appContext, uri).fold(
                onSuccess = { bytes -> stageInspection(bytes, "SAF file") },
                onFailure = { err -> fail(err.message ?: "Failed to read .mbplugin file") },
            )
        }
    }

    fun inspectRemoteUrl(url: String, expectedSha256: String?) {
        val epoch = profileEpoch.get()
        _pluginsState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = null) }
        runTracked {
            val incog = state.value.activeTab.incognito
            PluginPackageRepository.downloadPackageFromUrl(url, expectedSha256) { target ->
                val r = proxyPort.fetchHttpGetWithProxy(
                    url = target,
                    headers = emptyMap(),
                    incognito = incog,
                    maxBytes = MAX_REMOTE_PLUGIN_BYTES,
                )
                app.mbrowser.engine.ProxyHttpResponse(r.statusCode, emptyMap(), r.bodyBytes)
            }.fold(
                onSuccess = { bytes -> if (profileEpoch.get() == epoch) stageInspection(bytes, "HTTPS URL") },
                onFailure = { err -> if (profileEpoch.get() == epoch) fail(err.message ?: "Failed to download plugin") },
            )
        }
    }

    private fun stageInspection(bytes: ByteArray, sourceLabel: String) {
        val inspection = RustPluginBridge.inspectPackage(bytes)
        if (!inspection.valid || inspection.manifest == null) {
            fail(inspection.error ?: "Invalid .mbplugin package")
            return
        }
        _pluginsState.update {
            it.copy(
                isBusy = false,
                pendingInstall = PendingPluginInstall(bytes, inspection, sourceLabel),
                errorMessage = null,
            )
        }
    }

    fun dismissPendingInstall() {
        _pluginsState.update { it.copy(pendingInstall = null) }
    }

    fun confirmInstall(grantedCapabilities: List<String>, allowIncognito: Boolean) {
        val pending = _pluginsState.value.pendingInstall ?: return
        _pluginsState.update { it.copy(isBusy = true, pendingInstall = null, errorMessage = null) }
        scope.launch(ioDispatcher) {
            val res = RustPluginBridge.installPackage(
                pending.packageBytes,
                grantedCapabilities,
                allowIncognito,
                pending.sourceLabel,
            )
            if (res.ok && res.plugin != null) {
                finishMutation("Installed: ${res.plugin!!.name}")
            } else {
                fail(res.error ?: "Plugin install failed")
            }
        }
    }

    fun setEnabled(pluginId: String, enabled: Boolean) =
        patchPluginState(pluginId, PluginStatePatchDto(enabled = enabled))

    fun setAllowIncognito(pluginId: String, allow: Boolean) =
        patchPluginState(pluginId, PluginStatePatchDto(allowIncognito = allow))

    fun setPriority(pluginId: String, priority: Int) =
        patchPluginState(pluginId, PluginStatePatchDto(priority = priority))

    fun toggleCapability(pluginId: String, capability: String, granted: Boolean) {
        val epoch = profileEpoch.get()
        runTracked {
            mutationMutex.lock()
            try {
                val plugin = RustPluginBridge.listPlugins().firstOrNull { it.id == pluginId } ?: return@runTracked
                val next = plugin.grantedCapabilities.toMutableSet()
                if (granted) next.add(capability) else next.remove(capability)
                val res = RustPluginBridge.setState(
                    pluginId,
                    PluginStatePatchDto(grantedCapabilities = next.toList()),
                )
                if (profileEpoch.get() == epoch) {
                    if (res.ok) finishMutation(null) else fail(res.error ?: "Failed to update plugin")
                }
            } finally {
                mutationMutex.unlock()
            }
        }
    }

    private fun patchPluginState(pluginId: String, patch: PluginStatePatchDto) {
        scope.launch(ioDispatcher) {
            val res = RustPluginBridge.setState(pluginId, patch)
            if (res.ok) {
                finishMutation(null)
            } else {
                fail(res.error ?: "Failed to update plugin")
            }
        }
    }

    fun updateSettings(pluginId: String, settings: JsonObject) {
        scope.launch(ioDispatcher) {
            val res = RustPluginBridge.updateSettings(pluginId, settings)
            if (res.ok) {
                finishMutation("Plugin settings saved")
                loadLogs(pluginId)
            } else {
                fail(res.error ?: "Failed to save plugin settings")
            }
        }
    }

    fun resetFaults(pluginId: String) {
        scope.launch(ioDispatcher) {
            RustPluginBridge.resetFaults(pluginId)
            finishMutation("Fault counter cleared")
            loadLogs(pluginId)
        }
    }

    fun clearStorage(pluginId: String) {
        scope.launch(ioDispatcher) {
            RustPluginBridge.clearStorage(pluginId)
            finishMutation("Plugin storage cleared")
            loadLogs(pluginId)
        }
    }

    fun uninstall(pluginId: String, onRemoved: () -> Unit = {}) {
        val epoch = profileEpoch.get()
        runTracked {
            val ok = RustPluginBridge.uninstall(pluginId)
            if (profileEpoch.get() != epoch) return@runTracked
            if (ok) {
                finishMutation("Plugin removed")
                kotlinx.coroutines.withContext(Dispatchers.Main.immediate) { onRemoved() }
            } else {
                fail("Built-in native plugins cannot be removed")
            }
        }
    }

    fun dispatchUiAction(pluginId: String, actionId: String, payloadJson: String = "{}") {
        scope.launch(ioDispatcher) {
            val tab = state.value.activeTab
            val payload = JSONObject()
                .put("pluginId", pluginId)
                .put("actionId", actionId)
                .put("payloadJson", payloadJson)
                .put("tabId", tab.id)
                .put("activeUrl", tab.url)
                .put("activeTitle", tab.title)
                .put("isIncognito", tab.incognito)
                .toString()
            val raw = RustPluginBridge.dispatchHook("ui_action", payload)
            val resp = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
            resp.optStringOrNull("toast")?.let { state.setStatus(it) }
            commandExecutor.executeJsonCommands(resp.optJSONArray("commands"), pluginId)
            resp.optJSONObject("domPatch")?.let { patch ->
                commandExecutor.applyDomPatch(
                    tab.id,
                    patch.optString("css"),
                    patch.optString("banner"),
                    patch.optString("domOpsJson"),
                    patch.optString("js"),
                    pluginId,
                )
            }
            if (resp.optBoolean("refreshUi", false)) {
                _pluginsState.update { it.copy(uiSnapshot = queryUiSnapshot(), installed = RustPluginBridge.listPlugins()) }
                onSyncEngineConfig()
            }
            loadLogs(pluginId)
        }
    }

    internal fun canRunPlugin(
        pluginId: String,
        incognito: Boolean = false,
        requireDomJs: Boolean = false,
    ): Boolean = _pluginsState.value.installed.firstOrNull { it.id == pluginId }?.let { p ->
        p.enabled && !p.telemetry.faultDisabled && (!incognito || p.allowIncognito) &&
            (!requireDomJs || "dom.js" in p.grantedCapabilities)
    } == true

    // --- Fast-path subsystem hook dispatchers (zero overhead when hook bit is 0) ---

    fun interceptNavigation(input: String, tabId: String, incognito: Boolean): PluginNavResult {
        if (!RustPluginBridge.hasHook(PluginHookMask.BEFORE_NAVIGATE)) return PluginNavResult()
        val payload = JSONObject()
            .put("input", input)
            .put("tabId", tabId)
            .put("isIncognito", incognito)
            .put("source", "omnibox")
            .toString()
        val resp = runCatching { JSONObject(RustPluginBridge.dispatchHook("before_navigate", payload)) }.getOrNull()
            ?: return PluginNavResult()
        commandExecutor.executeJsonCommands(resp.optJSONArray("commands"), sourceIncognito = incognito)
        val action = resp.optString("action", "allow")
        if (action == "allow") return PluginNavResult()
        return PluginNavResult(
            handled = true,
            action = action,
            url = resp.optStringOrNull("url"),
            query = resp.optStringOrNull("query"),
            incognito = incognito || resp.optBoolean("incognito", incognito),
            banner = resp.optStringOrNull("banner"),
        )
    }

    fun onPageEvent(stage: String, tabId: String, url: String, title: String, incognito: Boolean) {
        if (stage == "loaded") refreshUiContributions()
        if (!RustPluginBridge.hasHook(PluginHookMask.PAGE_EVENT)) return
        scope.launch(ioDispatcher) {
            val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
            val payload = JSONObject()
                .put("stage", stage)
                .put("tabId", tabId)
                .put("url", url)
                .put("title", title)
                .put("host", host)
                .put("isIncognito", incognito)
                .toString()
            val resp = runCatching { JSONObject(RustPluginBridge.dispatchHook("page_event", payload)) }.getOrNull()
                ?: return@launch
            val css = resp.optString("css")
            val banner = resp.optString("banner")
            val domOps = resp.optString("domOpsJson")
            val js = resp.optString("js")
            if (listOf(css, banner, domOps, js).any(String::isNotBlank)) {
                val jsOwner = resp.optStringOrNull("jsOwnerPluginId")
                commandExecutor.applyDomPatch(tabId, css, banner, domOps, js, jsOwner, incognito)
            }
            commandExecutor.executeJsonCommands(resp.optJSONArray("commands"), sourceIncognito = incognito)
        }
    }

    fun onTabEvent(kind: String, tabId: String, url: String, title: String, incognito: Boolean) {
        refreshUiContributions()
        if (!RustPluginBridge.hasHook(PluginHookMask.TAB_EVENT)) return
        scope.launch(ioDispatcher) {
            val payload = JSONObject()
                .put("kind", kind)
                .put("tabId", tabId)
                .put("url", url)
                .put("title", title)
                .put("isIncognito", incognito)
                .toString()
            val resp = runCatching { JSONObject(RustPluginBridge.dispatchHook("tab_event", payload)) }.getOrNull()
                ?: return@launch
            commandExecutor.executeJsonCommands(resp.optJSONArray("commands"), sourceIncognito = incognito)
        }
    }

    fun interceptDownload(url: String, filenameHint: String, sourceUrl: String, incognito: Boolean): PluginDownloadResult {
        if (!RustPluginBridge.hasHook(PluginHookMask.DOWNLOAD_INTERCEPT)) return PluginDownloadResult()
        val payload = JSONObject()
            .put("url", url)
            .put("filenameHint", filenameHint)
            .put("sourceUrl", sourceUrl)
            .put("isIncognito", incognito)
            .toString()
        val resp = runCatching { JSONObject(RustPluginBridge.dispatchHook("download_intercept", payload)) }.getOrNull()
            ?: return PluginDownloadResult()
        return when (resp.optString("action", "allow")) {
            "block" -> PluginDownloadResult(blocked = true, reason = resp.optStringOrNull("reason"))
            "modify" -> PluginDownloadResult(url = resp.optStringOrNull("url"), filename = resp.optStringOrNull("filename"))
            else -> PluginDownloadResult()
        }
    }

    fun hookDocumentText(kind: String, title: String, urlOrPath: String, text: String, incognito: Boolean): String {
        if (!RustPluginBridge.hasHook(PluginHookMask.DOCUMENT_TEXT) || text.isEmpty()) return text
        val payload = JSONObject()
            .put("kind", kind)
            .put("title", title)
            .put("urlOrPath", urlOrPath)
            .put("text", text)
            .put("isIncognito", incognito)
            .toString()
        val resp = runCatching { JSONObject(RustPluginBridge.dispatchHook("document_text", payload)) }.getOrNull()
            ?: return text
        return resp.optStringOrNull("textOverride") ?: text
    }

    fun hookTranslateBlocks(
        stage: String,
        targetLang: String,
        pageUrl: String,
        blocks: List<Pair<String, String>>,
        incognito: Boolean,
    ): List<Pair<String, String>> {
        if (!RustPluginBridge.hasHook(PluginHookMask.TRANSLATE_BLOCKS) || blocks.isEmpty()) return blocks
        val arr = JSONArray().apply {
            blocks.forEach { (id, txt) -> put(JSONObject().put("id", id).put("text", txt)) }
        }
        val payload = JSONObject()
            .put("stage", stage)
            .put("targetLang", targetLang)
            .put("pageUrl", pageUrl)
            .put("isIncognito", incognito)
            .put("blocks", arr)
            .toString()
        val resp = runCatching { JSONObject(RustPluginBridge.dispatchHook("translate_blocks", payload)) }.getOrNull()
            ?: return blocks
        val out = resp.optJSONArray("blocks") ?: return blocks
        return buildList {
            for (i in 0 until out.length()) {
                val obj = out.optJSONObject(i) ?: continue
                add(obj.optString("id") to obj.optString("text"))
            }
        }.ifEmpty { blocks }
    }

    private fun queryUiSnapshot(): PluginUiContributionState {
        if (!RustPluginBridge.hasHook(PluginHookMask.UI_RENDER)) return PluginUiContributionState()
        val tab = state.value.activeTab
        val payload = JSONObject()
            .put("activeUrl", tab.url)
            .put("activeTitle", tab.title)
            .put("isIncognito", tab.incognito)
            .put("lang", app.mbrowser.engine.AppLocaleManager.effectiveLanguageCode())
            .put("isDarkTheme", state.value.customization.theme == app.mbrowser.data.ThemePreference.DARK ||
                state.value.customization.theme == app.mbrowser.data.ThemePreference.DARK_HIGH_CONTRAST)
            .toString()
        val raw = RustPluginBridge.dispatchHook("ui_render", payload)
        val wire = runCatching {
            RustBridge.json.decodeFromString<PluginUiSnapshotWireDto>(raw)
        }.getOrDefault(PluginUiSnapshotWireDto())
        return PluginUiContributionState(
            menuItems = wire.menuItems.map {
                PluginUiMenuItem(it.pluginId, it.actionId, it.label, it.labelRu, it.subtitle, it.subtitleRu, it.icon, it.badge)
            },
            widgets = wire.widgets.map {
                PluginUiWidgetCard(
                    it.pluginId, it.widgetId, it.title, it.titleRu, it.body, it.bodyRu,
                    it.badge, it.actionId, it.actionLabel, it.actionLabelRu,
                )
            },
            themeOverride = wire.themeOverride?.takeIf { it.accentColorHex.isNotBlank() }?.let {
                PluginThemeOverride(it.accentColorHex, it.pluginId)
            },
            extraCosmeticCss = wire.extraCosmeticCss,
            proxyRules = wire.proxyRules.map {
                PluginProxyRuleOverride(it.domainPattern, it.proxyUri, it.proxyAllSubresources, it.pluginId)
            },
        )
    }

    private fun finishMutation(message: String?) {
        val installed = RustPluginBridge.listPlugins()
        val snapshot = queryUiSnapshot()
        _pluginsState.update {
            it.copy(
                installed = installed,
                uiSnapshot = snapshot,
                isBusy = false,
                statusMessage = message,
                errorMessage = null,
            )
        }
        if (message != null) state.setStatus(message)
        onSyncEngineConfig()
    }

    private fun fail(message: String) {
        _pluginsState.update { it.copy(isBusy = false, errorMessage = message, statusMessage = null) }
    }

    companion object {
        private const val MAX_REMOTE_PLUGIN_BYTES = 16 * 1024 * 1024
    }
}
