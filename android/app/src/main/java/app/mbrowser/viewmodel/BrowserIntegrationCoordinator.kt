package app.mbrowser.viewmodel

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import app.mbrowser.R
import app.mbrowser.data.CustomizationConfig
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.SearchEngineEntry
import app.mbrowser.engine.AdBlockListId
import app.mbrowser.engine.AdBlockSubscriptionCatalog
import app.mbrowser.engine.AdBlockSubscriptionStore
import app.mbrowser.engine.AppShortcutsManager
import app.mbrowser.engine.BiometricAvailability
import app.mbrowser.engine.BiometricLockController
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.SearchSuggestionsClient
import app.mbrowser.engine.TabPreviewStore
import app.mbrowser.engine.appStr
import app.mbrowser.engine.parseHttpHost
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val MIN_ZOOM_PCT = 50
private const val MAX_ZOOM_PCT = 200
private const val DEFAULT_ZOOM_PCT = 100
private const val SUGGESTION_DEBOUNCE_MS = 250L
private const val SUGGESTION_MAX_BYTES = 128 * 1024
private const val SUBSCRIPTION_AUTO_UPDATE_MS = 24L * 60L * 60L * 1000L
private const val SUBSCRIPTION_MAX_BYTES = 8 * 1024 * 1024
private val processAutoUpdatingAdBlock = AtomicBoolean(false)

data class BiometricSessionState(
    val passwordsUnlocked: Boolean = false,
    val incognitoUnlocked: Boolean = false,
)

internal interface IntegrationActionHooks {
    fun updateCustomization(block: CustomizationConfig.() -> CustomizationConfig)
    fun syncEngineConfig()
    fun updateAdBlock(block: app.mbrowser.data.AdBlockConfig.() -> app.mbrowser.data.AdBlockConfig)
    fun upsertDownload(entry: DownloadTaskEntry)
    fun openPdfFile(file: File, title: String)
    fun openExternalUrl(url: String, incognito: Boolean? = null)
    fun createIncognitoTab()
    fun openAssistantWithPrompt(prompt: String, openSheet: Boolean = true)
    fun navigateScreen(screen: MBrowserScreen)
}

internal data class IntegrationPlatformDeps(
    val appContext: Context,
    val repo: MBrowserRepository,
    val geckoEngine: MBrowserGeckoEngine,
    val subscriptionStore: AdBlockSubscriptionStore,
    val tabPreviews: TabPreviewStore,
    val biometricAvailability: () -> BiometricAvailability = { BiometricLockController.availability(appContext) },
    val biometricAuthenticate: (
        Activity,
        String,
        String,
        () -> Unit,
        (String) -> Unit,
    ) -> Unit = BiometricLockController::authenticate,
    val isReady: () -> Boolean = { true },
)

/**
 * Coordinates Level 1 platform integrations: biometric lock, per-site page zoom,
 * print/save-PDF, tab previews, live AdBlock subscription updates, search suggestions,
 * and Android share/process-text/shortcut intents.
 */
class BrowserIntegrationCoordinator internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val proxyPort: ProxyResolutionPort,
    private val deps: IntegrationPlatformDeps,
    private val hooks: IntegrationActionHooks,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val appContext = deps.appContext
    private val repo = deps.repo
    private val geckoEngine = deps.geckoEngine
    val subscriptionStore: AdBlockSubscriptionStore = deps.subscriptionStore
    val tabPreviews: TabPreviewStore = deps.tabPreviews
    private val _biometricState = MutableStateFlow(BiometricSessionState())
    val biometricState: StateFlow<BiometricSessionState> = _biometricState.asStateFlow()

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    private val _adBlockUpdating = MutableStateFlow(false)
    val adBlockUpdating: StateFlow<Boolean> = _adBlockUpdating.asStateFlow()

    private var suggestionRequestSeq = 0L
    private var lastSuggestionEngineId: String? = null

    private var suggestionJob: Job? = null
    private var pendingStartupAction: (() -> Unit)? = null

    @Volatile
    private var suppressNextBackgroundLockForSystemPicker = false

    fun suppressNextBackgroundLockForSystemPicker() {
        suppressNextBackgroundLockForSystemPicker = true
    }

    private fun consumeSystemPickerLockSuppression(): Boolean {
        val current = suppressNextBackgroundLockForSystemPicker
        suppressNextBackgroundLockForSystemPicker = false
        return current
    }

    fun runPendingStartupAction() {
        val action = pendingStartupAction ?: return
        pendingStartupAction = null
        action()
    }

    fun canUseBiometricLock(): Boolean = deps.biometricAvailability() == BiometricAvailability.AVAILABLE

    fun isPasswordsAccessAllowed(): Boolean =
        !state.value.customization.biometricLockPasswords || _biometricState.value.passwordsUnlocked

    private data class BiometricLockCopy(
        val verifyDisableDetail: String,
        val disableTitle: String,
        val disableSubtitle: String,
    )

    fun setBiometricLockPasswords(enabled: Boolean, activity: Activity? = null) {
        updateBiometricLock(
            enabled = enabled,
            currentlyEnabled = state.value.customization.biometricLockPasswords,
            activity = activity,
            copy = BiometricLockCopy(
                verifyDisableDetail = appStr(
                    R.string.security_verify_disable_passwords_detail,
                    "Verify your identity to disable password protection",
                ),
                disableTitle = appStr(R.string.security_disable_passwords_title, "Disable password lock"),
                disableSubtitle = appStr(
                    R.string.security_remove_password_protection,
                    "Verify your identity to remove password protection",
                ),
            ),
            applyEnabled = { value ->
                hooks.updateCustomization { copy(biometricLockPasswords = value) }
                if (!value) _biometricState.update { it.copy(passwordsUnlocked = false) }
            },
        )
    }

    fun setBiometricLockIncognito(enabled: Boolean, activity: Activity? = null) {
        updateBiometricLock(
            enabled = enabled,
            currentlyEnabled = state.value.customization.biometricLockIncognito,
            activity = activity,
            copy = BiometricLockCopy(
                verifyDisableDetail = appStr(
                    R.string.security_verify_disable_incognito_detail,
                    "Verify your identity to disable Incognito lock",
                ),
                disableTitle = appStr(R.string.security_disable_incognito_title, "Disable Incognito lock"),
                disableSubtitle = appStr(
                    R.string.security_remove_incognito_protection,
                    "Verify your identity to remove private tabs protection",
                ),
            ),
            applyEnabled = { value ->
                hooks.updateCustomization { copy(biometricLockIncognito = value) }
                if (!value) _biometricState.update { it.copy(incognitoUnlocked = false) }
            },
        )
    }

    private fun updateBiometricLock(
        enabled: Boolean,
        currentlyEnabled: Boolean,
        activity: Activity?,
        copy: BiometricLockCopy,
        applyEnabled: (Boolean) -> Unit,
    ) {
        val avail = deps.biometricAvailability()
        when {
            enabled && avail != BiometricAvailability.AVAILABLE -> reportUnavailableBiometric(avail, enabling = true)
            enabled -> applyEnabled(true)
            !currentlyEnabled -> applyEnabled(false)
            avail != BiometricAvailability.AVAILABLE -> reportUnavailableBiometric(avail, enabling = false)
            activity == null -> state.setStatus(copy.verifyDisableDetail)
            else -> deps.biometricAuthenticate(activity, copy.disableTitle, copy.disableSubtitle, { applyEnabled(false) }, state::setStatus)
        }
    }

    private fun reportUnavailableBiometric(avail: BiometricAvailability, enabling: Boolean) {
        val msg = when (avail) {
            BiometricAvailability.TEMPORARILY_UNAVAILABLE -> appStr(
                R.string.security_auth_temporarily_unavailable,
                "System authentication is temporarily unavailable. Lock remains enabled.",
            )
            BiometricAvailability.UNAVAILABLE_NO_ENROLLMENT -> if (enabling) {
                appStr(R.string.security_setup_screen_lock, "Set up a screen lock or biometrics on your device")
            } else {
                appStr(
                    R.string.security_auth_enrollment_lost,
                    "Device screen lock or biometrics are not set up. Re-enable screen lock in system settings to disable protection.",
                )
            }
            BiometricAvailability.AVAILABLE -> return
        }
        state.setStatus(msg)
    }

    fun unlockPasswords(activity: Activity) {
        val avail = deps.biometricAvailability()
        if (avail != BiometricAvailability.AVAILABLE) {
            reportUnavailableBiometric(avail, enabling = false)
            return
        }
        deps.biometricAuthenticate(
            activity,
            appStr(R.string.security_passwords_access_title, "Password access"),
            appStr(R.string.security_passwords_access_detail, "Verify your identity to view saved passwords"),
            { _biometricState.update { it.copy(passwordsUnlocked = true) } },
            state::setStatus,
        )
    }

    fun unlockIncognito(activity: Activity) {
        val avail = deps.biometricAvailability()
        if (avail != BiometricAvailability.AVAILABLE) {
            reportUnavailableBiometric(avail, enabling = false)
            return
        }
        deps.biometricAuthenticate(
            activity,
            appStr(R.string.security_private_tabs_title, "Private tabs"),
            appStr(R.string.security_private_tabs_detail, "Verify your identity to access Incognito tabs"),
            { _biometricState.update { it.copy(incognitoUnlocked = true) } },
            state::setStatus,
        )
    }

    fun lockAllOnBackground() {
        BiometricLockController.cancelActivePrompt()
        val keepPasswordsUnlocked = consumeSystemPickerLockSuppression()
        _biometricState.update { cur ->
            BiometricSessionState(
                passwordsUnlocked = if (keepPasswordsUnlocked) cur.passwordsUnlocked else false,
                incognitoUnlocked = false,
            )
        }
        val incognitoIds = state.value.tabs.filter { it.incognito }.map { it.id }
        if (incognitoIds.isNotEmpty()) tabPreviews.clearIncognito(incognitoIds)
    }

    private fun clearIncognitoPreviews(tabIds: Collection<String>? = null) {
        val ids = tabIds ?: state.value.tabs.filter { it.incognito }.map { it.id }
        if (ids.isNotEmpty()) tabPreviews.clearIncognito(ids)
    }

    fun zoomForHost(host: String): Int {
        val clean = host.trim().lowercase()
        if (clean.isBlank()) return DEFAULT_ZOOM_PCT
        return (state.value.siteZoomLevels[clean] ?: DEFAULT_ZOOM_PCT).coerceIn(MIN_ZOOM_PCT, MAX_ZOOM_PCT)
    }

    fun setSiteZoom(host: String, percent: Int) {
        val clean = host.trim().lowercase()
        if (clean.isBlank()) return
        val clamped = percent.coerceIn(MIN_ZOOM_PCT, MAX_ZOOM_PCT)
        state.update { st ->
            val next = if (clamped == DEFAULT_ZOOM_PCT) {
                st.siteZoomLevels - clean
            } else {
                st.siteZoomLevels + (clean to clamped)
            }
            st.copy(siteZoomLevels = next)
        }
        val activeTab = state.value.activeTab
        if (parseHttpHost(activeTab.url) == clean) {
            geckoEngine.sendTabCommand("setPageZoom", activeTab.id) { put("zoomPercent", clamped) }
        }
        hooks.syncEngineConfig()
        persistence.persistActiveProfile()
    }

    fun stepSiteZoom(host: String, delta: Int) = setSiteZoom(host, zoomForHost(host) + delta)

    fun resetSiteZoom(host: String) = setSiteZoom(host, DEFAULT_ZOOM_PCT)

    fun printActivePage() {
        val tab = state.value.activeTab
        if (!geckoEngine.pageActions.printActivePage(tab.id)) {
            state.setStatus(appStr(R.string.print_launch_failed, "Could not start page printing"))
        }
    }

    fun saveActivePageAsPdf() {
        val profileId = state.value.activeProfileId
        val tab = state.value.activeTab
        val maxTitleChars = 48
        val safeTitle = tab.title.ifBlank { parseHttpHost(tab.url).ifBlank { "page" } }
            .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]+"""), "_")
            .take(maxTitleChars)
        val filename = "$safeTitle.pdf"
        val targetFile = if (tab.incognito) {
            File(File(appContext.cacheDir, "incognito_pdf").apply { mkdirs() }, "${UUID.randomUUID()}-$filename")
        } else {
            val publicDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: repo.downloadsDirectory()
            File(File(publicDir, "pdf/${UUID.randomUUID()}").apply { mkdirs() }, filename)
        }
        geckoEngine.pageActions.saveActivePageAsPdf(tab.id, targetFile, tab.isPdfPage) { res ->
            if (state.value.activeProfileId != profileId) {
                if (tab.incognito) targetFile.delete()
                return@saveActivePageAsPdf
            }
            res.onSuccess { savedFile ->
                if (!tab.incognito) {
                    val bytes = savedFile.length()
                    hooks.upsertDownload(
                        DownloadTaskEntry(
                            id = "pdf-${UUID.randomUUID()}",
                            filename = savedFile.name,
                            sourceUrl = tab.url,
                            localPath = savedFile.absolutePath,
                            kind = "file",
                            downloadedBytes = bytes,
                            totalBytes = bytes,
                            completed = true,
                        ),
                    )
                }
                state.setStatus(appStr(R.string.pdf_saved_named, "PDF saved: %1\$s", savedFile.name))
                hooks.openPdfFile(savedFile, tab.title.ifBlank { savedFile.name })
            }.onFailure { err ->
                state.setStatus(err.message ?: appStr(R.string.pdf_save_failed, "Could not save PDF"))
            }
        }
    }

    fun capturePreviewForTab(tabId: String, incognito: Boolean) {
        if (tabId.isBlank() || state.value.activeTabId != tabId || state.value.showNewTabHome) return
        geckoEngine.pageActions.captureActiveTabPixels { bitmap: Bitmap? ->
            if (bitmap != null) {
                tabPreviews.put(tabId, bitmap, incognito)
            }
        }
    }

    fun evictTabPreview(tabId: String) = tabPreviews.evict(tabId)

    fun onAddressQueryChanged(query: String, engineOverride: SearchEngineEntry? = null) {
        suggestionJob?.cancel()
        val reqSeq = ++suggestionRequestSeq
        val st = state.value
        val engine = engineOverride ?: if (st.showNewTabHome) st.homeSearchEngine else st.activeSearchEngine
        val enabled = st.customization.searchSuggestionsEnabled
        val incognito = st.activeTab.incognito
        if (!SearchSuggestionsClient.shouldQuery(query, enabled, incognito, engine)) {
            lastSuggestionEngineId = engine.id
            _searchSuggestions.value = emptyList()
            return
        }
        if (lastSuggestionEngineId != engine.id) {
            _searchSuggestions.value = emptyList()
            lastSuggestionEngineId = engine.id
        }
        suggestionJob = scope.launch {
            delay(SUGGESTION_DEBOUNCE_MS)
            val result = withContext(ioDispatcher) {
                SearchSuggestionsClient.fetch(query, enabled, incognito, engine) { suggestUrl ->
                    proxyPort.fetchBytesWithProxy(
                        url = suggestUrl,
                        incognito = false,
                        maxBytes = SUGGESTION_MAX_BYTES,
                    )?.first
                }
            }
            ensureActive()
            if (reqSeq == suggestionRequestSeq) _searchSuggestions.value = result
        }
    }

    fun clearSearchSuggestions() {
        suggestionRequestSeq++
        suggestionJob?.cancel()
        lastSuggestionEngineId = null
        _searchSuggestions.value = emptyList()
    }

    fun maybeAutoUpdateAdBlockSubscriptions() {
        val cfg = state.value.adBlockConfig
        if (!cfg.autoUpdateSubscriptions) return
        if (nowMs() - cfg.lastSubscriptionsUpdateMs < SUBSCRIPTION_AUTO_UPDATE_MS) return
        refreshAdBlockSubscriptions(force = false)
    }

    fun refreshAdBlockSubscriptions(force: Boolean) {
        if (_adBlockUpdating.value) return
        val cfg = state.value.adBlockConfig
        if (!force && !cfg.autoUpdateSubscriptions) return
        val specs = AdBlockSubscriptionCatalog.all.filter { it.id.isEnabled(cfg) }
        if (specs.isEmpty()) {
            if (force) state.setStatus(appStr(R.string.adblock_no_active_subs, "No active AdBlock subscriptions to update"))
            return
        }
        val profileId = state.value.activeProfileId
        val acquiredAutoLock = !force && processAutoUpdatingAdBlock.compareAndSet(false, true)
        if (!force && !acquiredAutoLock) return
        _adBlockUpdating.value = true
        scope.launch {
            try {
                val counts = cfg.subscriptionRuleCounts.toMutableMap()
                val updatedAt = cfg.subscriptionUpdatedAtMs.toMutableMap()
                val ts = nowMs()
                val succeeded = downloadAndSaveSubscriptions(specs, counts, updatedAt, ts)
                if (state.value.activeProfileId == profileId) {
                    applySubscriptionUpdateResult(force, specs.size, succeeded, ts, counts, updatedAt)
                }
            } finally {
                _adBlockUpdating.value = false
                if (acquiredAutoLock) processAutoUpdatingAdBlock.set(false)
            }
        }
    }

    private suspend fun downloadAndSaveSubscriptions(
        specs: List<app.mbrowser.engine.AdBlockSubscriptionSpec>,
        counts: MutableMap<String, Int>,
        updatedAt: MutableMap<String, Long>,
        ts: Long,
    ): Int = withContext(ioDispatcher) {
        var succeeded = 0
        for (spec in specs) {
            currentCoroutineContext().ensureActive()
            val bytes = runCatching {
                proxyPort.fetchBytesWithProxy(
                    url = spec.url,
                    incognito = false,
                    maxBytes = SUBSCRIPTION_MAX_BYTES,
                    bypassCache = true,
                )?.first
            }.getOrNull() ?: continue
            currentCoroutineContext().ensureActive()
            subscriptionStore.saveDownloadedList(spec.id, bytes, ts).onSuccess { count ->
                counts[spec.id.key] = count
                updatedAt[spec.id.key] = ts
                succeeded += 1
            }
        }
        succeeded
    }

    private fun applySubscriptionUpdateResult(
        force: Boolean,
        totalCount: Int,
        succeeded: Int,
        ts: Long,
        counts: Map<String, Int>,
        updatedAt: Map<String, Long>,
    ) {
        if (succeeded > 0) {
            hooks.updateAdBlock {
                copy(
                    lastSubscriptionsUpdateMs = ts,
                    subscriptionRuleCounts = counts,
                    subscriptionUpdatedAtMs = updatedAt,
                )
            }
            if (force) {
                state.setStatus(
                    appStr(R.string.adblock_updated_count, "AdBlock lists updated: %1\$d of %2\$d", succeeded, totalCount),
                )
            }
        } else if (force) {
            state.setStatus(
                appStr(R.string.adblock_update_failed, "Could not update AdBlock lists (check network or proxy)"),
            )
        }
    }

    fun handleSharedText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!deps.isReady()) {
            pendingStartupAction = { handleSharedText(trimmed) }
            return
        }
        val firstUrl = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(trimmed)?.value
        if (firstUrl != null) {
            hooks.openExternalUrl(firstUrl, null)
        } else {
            hooks.openAssistantWithPrompt(
                appStr(R.string.prompt_explain_shared_text, "Analyze and help with this text:\n%1\$s", trimmed),
                openSheet = true,
            )
        }
    }

    fun handleProcessText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!deps.isReady()) {
            pendingStartupAction = { handleProcessText(trimmed) }
            return
        }
        hooks.openAssistantWithPrompt(
            appStr(
                R.string.prompt_process_text_explain,
                "Translate to English and briefly explain:\n%1\$s",
                trimmed,
            ),
            openSheet = true,
        )
    }

    fun handleShortcutAction(action: String?) {
        if (action == null) return
        if (!deps.isReady()) {
            pendingStartupAction = { handleShortcutAction(action) }
            return
        }
        when (action) {
            AppShortcutsManager.ACTION_NEW_PRIVATE_TAB -> hooks.createIncognitoTab()
            AppShortcutsManager.ACTION_OPEN_ASSISTANT -> hooks.openAssistantWithPrompt("", openSheet = true)
            AppShortcutsManager.ACTION_OPEN_LIBRARY -> hooks.navigateScreen(MBrowserScreen.LIBRARY)
        }
    }

    fun removeCustomAdBlockRule(rule: String) {
        hooks.updateAdBlock { copy(customRules = customRules.filterNot { it == rule }) }
    }
}
