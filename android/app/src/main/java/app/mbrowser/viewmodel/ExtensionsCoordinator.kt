package app.mbrowser.viewmodel

import app.mbrowser.R
import app.mbrowser.engine.AddonPermissionPrompt
import app.mbrowser.engine.AmoAddonEntry
import app.mbrowser.engine.AmoCatalogClient
import app.mbrowser.engine.ExtensionsAddonsPort
import app.mbrowser.engine.InstalledWebExtensionInfo
import app.mbrowser.engine.appStr
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

private const val HTTP_OK = 200

data class ExtensionsUiState(
    val installed: List<InstalledWebExtensionInfo> = emptyList(),
    val catalog: List<AmoAddonEntry> = AmoCatalogClient.curatedAddons,
    val searchQuery: String = "",
    val isRefreshingInstalled: Boolean = false,
    val isSearchingAmo: Boolean = false,
    val installingSlug: String? = null,
    val pendingPermissionPrompt: AddonPermissionPrompt? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Coordinates user-installed GeckoView WebExtensions and Mozilla Add-ons (AMO) catalog queries.
 */
class ExtensionsCoordinator internal constructor(
    private val state: UiStateHolder,
    private val addonsController: ExtensionsAddonsPort,
    private val proxyPort: ProxyResolutionPort,
    private val openUrlInTab: (String) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _extensionsState = MutableStateFlow(ExtensionsUiState())
    val extensionsState: StateFlow<ExtensionsUiState> = _extensionsState.asStateFlow()

    private var searchAmoJob: Job? = null
    private val searchAmoGen = AtomicLong(0L)

    init {
        addonsController.onAddonPermissionRequest = { prompt ->
            val previous = _extensionsState.value.pendingPermissionPrompt
            if (previous != null && previous.id != prompt.id) {
                previous.onDecision(false, false)
            }
            _extensionsState.update { it.copy(pendingPermissionPrompt = prompt) }
        }
        addonsController.onCancelAddonPrompt = { promptId ->
            _extensionsState.update { cur ->
                if (cur.pendingPermissionPrompt?.id == promptId) cur.copy(pendingPermissionPrompt = null) else cur
            }
        }
    }

    fun respondToPermissionPrompt(allowed: Boolean, allowPrivate: Boolean? = null) {
        val prompt = _extensionsState.value.pendingPermissionPrompt ?: return
        _extensionsState.update { it.copy(pendingPermissionPrompt = null) }
        prompt.onDecision(allowed, allowPrivate ?: prompt.defaultAllowPrivate)
    }

    fun refreshInstalled() {
        _extensionsState.update { it.copy(isRefreshingInstalled = true, errorMessage = null) }
        scope.launch(ioDispatcher) {
            addonsController.listInstalledUserAddons().fold(
                onSuccess = { list ->
                    _extensionsState.update {
                        it.copy(installed = list, isRefreshingInstalled = false, errorMessage = null)
                    }
                },
                onFailure = { err ->
                    _extensionsState.update {
                        it.copy(
                            isRefreshingInstalled = false,
                            errorMessage = err.message ?: appStr(
                                R.string.ext_load_list_failed,
                                "Could not load extensions list",
                            ),
                        )
                    }
                },
            )
        }
    }

    fun searchAmo(query: String) {
        searchAmoJob?.cancel()
        val gen = searchAmoGen.incrementAndGet()
        val cleanQuery = query.trim()
        _extensionsState.update { it.copy(searchQuery = cleanQuery, errorMessage = null) }
        if (cleanQuery.isEmpty()) {
            _extensionsState.update { it.copy(catalog = AmoCatalogClient.curatedAddons, isSearchingAmo = false) }
            return
        }
        val incognito = state.value.activeTab.incognito
        _extensionsState.update { it.copy(isSearchingAmo = true) }
        val job = scope.launch(ioDispatcher) {
            try {
                val response = runCatching {
                    proxyPort.fetchHttpGetWithProxy(
                        url = AmoCatalogClient.buildSearchUrl(cleanQuery),
                        headers = mapOf("Accept" to "application/json"),
                        incognito = incognito,
                    )
                }
                if (searchAmoGen.get() != gen) return@launch
                applyAmoSearchResponse(response)
            } finally {
                if (searchAmoGen.get() == gen) {
                    _extensionsState.update { it.copy(isSearchingAmo = false) }
                }
            }
        }
        searchAmoJob = job
        job.invokeOnCompletion { if (searchAmoJob === job) searchAmoJob = null }
    }

    private fun applyAmoSearchResponse(response: Result<app.mbrowser.engine.ProxyHttpGetResponse>) {
        response.fold(
            onSuccess = { resp ->
                if (resp.statusCode != HTTP_OK) {
                    _extensionsState.update {
                        it.copy(
                            isSearchingAmo = false,
                            errorMessage = appStr(R.string.ext_amo_http_code, "AMO returned HTTP %1\$d", resp.statusCode),
                        )
                    }
                } else {
                    val parsed = AmoCatalogClient.parseSearchResultsJson(resp.bodyBytes.decodeToString())
                    _extensionsState.update {
                        it.copy(
                            catalog = parsed,
                            isSearchingAmo = false,
                            errorMessage = null,
                        )
                    }
                }
            },
            onFailure = { err ->
                _extensionsState.update {
                    it.copy(
                        isSearchingAmo = false,
                        errorMessage = err.message ?: appStr(
                            R.string.ext_amo_search_error,
                            "Mozilla Add-ons search error",
                        ),
                    )
                }
            },
        )
    }

    fun installFromAmo(entry: AmoAddonEntry, allowPrivate: Boolean = false) {
        if (_extensionsState.value.installingSlug != null) return
        val label = entry.name.ifBlank { entry.slug }
        _extensionsState.update {
            it.copy(installingSlug = entry.slug.ifBlank { entry.guid }, errorMessage = null, statusMessage = null)
        }
        scope.launch(ioDispatcher) {
            val (xpiUrl, resolvedGuid) = resolveAmoDownloadUrl(entry).getOrElse { err ->
                _extensionsState.update {
                    it.copy(
                        installingSlug = null,
                        errorMessage = err.message ?: appStr(R.string.ext_amo_no_xpi, "No .xpi package found on AMO"),
                    )
                }
                return@launch
            }
            if (!AmoCatalogClient.isTrustedAmoXpiUrl(xpiUrl)) {
                _extensionsState.update {
                    it.copy(
                        installingSlug = null,
                        errorMessage = appStr(R.string.ext_untrusted_xpi_url, "Untrusted .xpi package URL: %1\$s", xpiUrl),
                    )
                }
                return@launch
            }
            installAndReport(xpiUrl, label, allowPrivate, expectedExtensionId = resolvedGuid)
        }
    }

    fun installCustomXpi(url: String, allowPrivate: Boolean = false) {
        if (_extensionsState.value.installingSlug != null) return
        val cleanUrl = url.trim()
        if (!AmoCatalogClient.isAllowedCustomXpiUrl(cleanUrl)) {
            _extensionsState.update {
                it.copy(errorMessage = appStr(R.string.addons_invalid_xpi_url, "Enter a valid HTTPS URL for the .xpi file"))
            }
            return
        }
        _extensionsState.update { it.copy(installingSlug = cleanUrl, errorMessage = null, statusMessage = null) }
        scope.launch(ioDispatcher) {
            installAndReport(cleanUrl, cleanUrl.substringAfterLast('/'), allowPrivate)
        }
    }

    fun toggleEnabled(extensionId: String, enabled: Boolean) {
        scope.launch(ioDispatcher) {
            addonsController.setEnabled(extensionId, enabled).fold(
                onSuccess = {
                    val banner = if (enabled) {
                        appStr(R.string.ext_enabled_status, "Extension enabled")
                    } else {
                        appStr(R.string.ext_disabled_status, "Extension disabled")
                    }
                    refreshInstalledAfterMutation(banner)
                },
                onFailure = { err ->
                    _extensionsState.update {
                        it.copy(errorMessage = err.message ?: appStr(R.string.ext_toggle_failed, "Could not update extension state"))
                    }
                },
            )
        }
    }

    fun togglePrivateAllowed(extensionId: String, allowed: Boolean) {
        scope.launch(ioDispatcher) {
            addonsController.setAllowedInPrivateBrowsing(extensionId, allowed).fold(
                onSuccess = {
                    refreshInstalledAfterMutation(appStr(R.string.ext_incognito_updated, "Incognito access updated"))
                },
                onFailure = { err ->
                    _extensionsState.update {
                        it.copy(errorMessage = err.message ?: appStr(R.string.ext_incognito_failed, "Could not update Incognito access"))
                    }
                },
            )
        }
    }

    fun uninstall(extensionId: String) {
        scope.launch(ioDispatcher) {
            addonsController.uninstall(extensionId).fold(
                onSuccess = { refreshInstalledAfterMutation(appStr(R.string.ext_uninstalled_status, "Extension removed")) },
                onFailure = { err ->
                    _extensionsState.update {
                        it.copy(errorMessage = err.message ?: appStr(R.string.ext_uninstall_failed, "Could not remove extension"))
                    }
                },
            )
        }
    }

    fun openOptionsPage(optionsUrl: String) {
        if (optionsUrl.isNotBlank()) {
            openUrlInTab(optionsUrl)
        }
    }

    private fun resolveAmoDownloadUrl(entry: AmoAddonEntry): Result<Pair<String, String?>> {
        val presetGuid = entry.guid.trim().takeIf { it.isNotBlank() }
        if (entry.downloadUrl.isNotBlank()) return Result.success(entry.downloadUrl to presetGuid)
        val slug = entry.slug.ifBlank {
            return Result.failure(IllegalArgumentException(appStr(R.string.ext_empty_amo_slug, "Empty AMO add-on slug")))
        }
        return runCatching {
            val resp = proxyPort.fetchHttpGetWithProxy(
                url = AmoCatalogClient.buildAddonDetailUrl(slug),
                headers = mapOf("Accept" to "application/json"),
                incognito = state.value.activeTab.incognito,
            )
            check(resp.statusCode == HTTP_OK) {
                appStr(R.string.ext_amo_api_http_code, "AMO API returned HTTP %1\$d", resp.statusCode)
            }
            val detail = AmoCatalogClient.parseAddonDetailJson(resp.bodyBytes.decodeToString())
                ?: throw IllegalStateException(
                    appStr(R.string.ext_amo_parse_failed, "Could not parse AMO response for %1\$s", slug),
                )
            val url = detail.downloadUrl.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException(
                    appStr(R.string.ext_amo_no_android_version, "No Android-compatible version found for %1\$s", slug),
                )
            val effectiveGuid = presetGuid ?: detail.guid.trim().takeIf { it.isNotBlank() }
            url to effectiveGuid
        }
    }

    private suspend fun installAndReport(
        xpiUrl: String,
        label: String,
        allowPrivate: Boolean,
        expectedExtensionId: String? = null,
    ) {
        addonsController.installFromUri(xpiUrl, allowPrivate, expectedExtensionId).fold(
            onSuccess = { info ->
                _extensionsState.update { it.copy(installingSlug = null) }
                refreshInstalledAfterMutation(
                    appStr(R.string.ext_installed_named, "Installed: %1\$s", info.name.ifBlank { label }),
                )
            },
            onFailure = { err ->
                _extensionsState.update {
                    it.copy(
                        installingSlug = null,
                        errorMessage = err.message ?: appStr(R.string.ext_install_failed, "Could not install extension"),
                    )
                }
            },
        )
    }

    private suspend fun refreshInstalledAfterMutation(banner: String) {
        val refreshed = addonsController.listInstalledUserAddons().getOrNull()
        _extensionsState.update {
            it.copy(
                installed = refreshed ?: it.installed,
                statusMessage = banner,
                errorMessage = null,
            )
        }
        state.setStatus(banner)
    }
}
