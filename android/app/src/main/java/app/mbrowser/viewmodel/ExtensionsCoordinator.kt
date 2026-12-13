package app.mbrowser.viewmodel

import app.mbrowser.engine.AmoAddonEntry
import app.mbrowser.engine.AmoCatalogClient
import app.mbrowser.engine.GeckoAddonsController
import app.mbrowser.engine.InstalledWebExtensionInfo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val HTTP_OK = 200

data class ExtensionsUiState(
    val installed: List<InstalledWebExtensionInfo> = emptyList(),
    val catalog: List<AmoAddonEntry> = AmoCatalogClient.curatedAddons,
    val searchQuery: String = "",
    val isRefreshingInstalled: Boolean = false,
    val isSearchingAmo: Boolean = false,
    val installingSlug: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

/**
 * Coordinates user-installed GeckoView WebExtensions and Mozilla Add-ons (AMO) catalog queries.
 */
class ExtensionsCoordinator internal constructor(
    private val state: UiStateHolder,
    private val addonsController: GeckoAddonsController,
    private val proxyPort: ProxyResolutionPort,
    private val openUrlInTab: (String) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _extensionsState = MutableStateFlow(ExtensionsUiState())
    val extensionsState: StateFlow<ExtensionsUiState> = _extensionsState.asStateFlow()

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
                            errorMessage = err.message ?: "Не удалось загрузить список расширений",
                        )
                    }
                },
            )
        }
    }

    fun searchAmo(query: String) {
        val cleanQuery = query.trim()
        _extensionsState.update { it.copy(searchQuery = cleanQuery, errorMessage = null) }
        if (cleanQuery.isEmpty()) {
            _extensionsState.update { it.copy(catalog = AmoCatalogClient.curatedAddons, isSearchingAmo = false) }
            return
        }
        _extensionsState.update { it.copy(isSearchingAmo = true) }
        scope.launch(ioDispatcher) {
            val response = runCatching {
                proxyPort.fetchHttpGetWithProxy(
                    url = AmoCatalogClient.buildSearchUrl(cleanQuery),
                    headers = mapOf("Accept" to "application/json"),
                    incognito = state.value.activeTab.incognito,
                )
            }
            response.fold(
                onSuccess = { resp ->
                    if (resp.statusCode != HTTP_OK) {
                        _extensionsState.update {
                            it.copy(
                                isSearchingAmo = false,
                                errorMessage = "AMO вернул код HTTP ${resp.statusCode}",
                            )
                        }
                        return@launch
                    }
                    val parsed = AmoCatalogClient.parseSearchResultsJson(resp.bodyBytes.decodeToString())
                    _extensionsState.update {
                        it.copy(
                            catalog = parsed,
                            isSearchingAmo = false,
                            errorMessage = null,
                        )
                    }
                },
                onFailure = { err ->
                    _extensionsState.update {
                        it.copy(
                            isSearchingAmo = false,
                            errorMessage = err.message ?: "Ошибка поиска в каталоге Mozilla Add-ons",
                        )
                    }
                },
            )
        }
    }

    fun installFromAmo(entry: AmoAddonEntry, allowPrivate: Boolean = false) {
        val label = entry.name.ifBlank { entry.slug }
        _extensionsState.update {
            it.copy(installingSlug = entry.slug.ifBlank { entry.guid }, errorMessage = null, statusMessage = null)
        }
        scope.launch(ioDispatcher) {
            val xpiUrl = resolveAmoDownloadUrl(entry).getOrElse { err ->
                _extensionsState.update {
                    it.copy(installingSlug = null, errorMessage = err.message ?: "Не найден файл .xpi на AMO")
                }
                return@launch
            }
            if (!AmoCatalogClient.isTrustedAmoXpiUrl(xpiUrl)) {
                _extensionsState.update {
                    it.copy(installingSlug = null, errorMessage = "Недоверенный адрес пакета .xpi: $xpiUrl")
                }
                return@launch
            }
            installAndReport(xpiUrl, label, allowPrivate)
        }
    }

    fun installCustomXpi(url: String, allowPrivate: Boolean = false) {
        val cleanUrl = url.trim()
        if (!AmoCatalogClient.isAllowedCustomXpiUrl(cleanUrl)) {
            _extensionsState.update { it.copy(errorMessage = "Укажите корректный HTTPS URL файла .xpi") }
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
                    refreshInstalledAfterMutation(if (enabled) "Расширение включено" else "Расширение отключено")
                },
                onFailure = { err ->
                    _extensionsState.update { it.copy(errorMessage = err.message ?: "Не удалось изменить состояние") }
                },
            )
        }
    }

    fun togglePrivateAllowed(extensionId: String, allowed: Boolean) {
        scope.launch(ioDispatcher) {
            addonsController.setAllowedInPrivateBrowsing(extensionId, allowed).fold(
                onSuccess = {
                    refreshInstalledAfterMutation("Доступ в инкогнито обновлён")
                },
                onFailure = { err ->
                    _extensionsState.update { it.copy(errorMessage = err.message ?: "Не удалось обновить режим инкогнито") }
                },
            )
        }
    }

    fun uninstall(extensionId: String) {
        scope.launch(ioDispatcher) {
            addonsController.uninstall(extensionId).fold(
                onSuccess = { refreshInstalledAfterMutation("Расширение удалено") },
                onFailure = { err ->
                    _extensionsState.update { it.copy(errorMessage = err.message ?: "Не удалось удалить расширение") }
                },
            )
        }
    }

    fun openOptionsPage(optionsUrl: String) {
        if (optionsUrl.isNotBlank()) {
            openUrlInTab(optionsUrl)
        }
    }

    private fun resolveAmoDownloadUrl(entry: AmoAddonEntry): Result<String> {
        if (entry.downloadUrl.isNotBlank()) return Result.success(entry.downloadUrl)
        val slug = entry.slug.ifBlank { return Result.failure(IllegalArgumentException("Пустой slug дополнения AMO")) }
        return runCatching {
            val resp = proxyPort.fetchHttpGetWithProxy(
                url = AmoCatalogClient.buildAddonDetailUrl(slug),
                headers = mapOf("Accept" to "application/json"),
                incognito = state.value.activeTab.incognito,
            )
            check(resp.statusCode == HTTP_OK) { "AMO API вернул HTTP ${resp.statusCode}" }
            val detail = AmoCatalogClient.parseAddonDetailJson(resp.bodyBytes.decodeToString())
                ?: throw IllegalStateException("Не удалось разобрать ответ AMO для $slug")
            detail.downloadUrl.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Для $slug не найдена совместимая версия для Android")
        }
    }

    private suspend fun installAndReport(xpiUrl: String, label: String, allowPrivate: Boolean) {
        addonsController.installFromUri(xpiUrl, allowPrivate).fold(
            onSuccess = { info ->
                _extensionsState.update { it.copy(installingSlug = null) }
                refreshInstalledAfterMutation("Установлено: ${info.name.ifBlank { label }}")
            },
            onFailure = { err ->
                _extensionsState.update {
                    it.copy(
                        installingSlug = null,
                        errorMessage = err.message ?: "Не удалось установить расширение",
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
