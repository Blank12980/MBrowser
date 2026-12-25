package app.mbrowser.viewmodel

import android.content.Context
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.engine.MBrowserGeckoEngine
import kotlinx.coroutines.CoroutineScope

internal data class Level3CoordinatorsWiring(
    val appContext: Context,
    val repo: MBrowserRepository,
    val stateHolder: UiStateHolder,
    val persistencePort: ProfilePersistencePort,
    val privacy: PrivacyProxyCoordinator,
    val geckoEngine: MBrowserGeckoEngine,
    val engineBinder: () -> GeckoEngineBinder,
    val tabs: () -> NavigationTabsCoordinator,
    val isPasswordsUnlocked: () -> Boolean,
    val scope: CoroutineScope,
)

internal fun createCloudSyncCoordinator(deps: Level3CoordinatorsWiring): CloudSyncCoordinator = CloudSyncCoordinator(
    state = deps.stateHolder,
    persistence = deps.persistencePort,
    proxyPort = deps.privacy,
    syncEngineConfig = { deps.engineBinder().syncEngineConfig() },
    saveMergedPasswords = { profileId, transform ->
        deps.repo.updatePasswords(profileId, transform)
    },
    scope = deps.scope,
    isPasswordsUnlocked = deps.isPasswordsUnlocked,
)

internal fun createExtensionsCoordinator(deps: Level3CoordinatorsWiring): ExtensionsCoordinator = ExtensionsCoordinator(
    state = deps.stateHolder,
    addonsController = deps.geckoEngine.addons,
    proxyPort = deps.privacy,
    openUrlInTab = { url ->
        val safe = url.trim()
        if (safe.startsWith("moz-extension://", ignoreCase = true) || safe.startsWith("https://", ignoreCase = true)) {
            deps.tabs().createTab(incognito = false, url = safe)
            val active = deps.stateHolder.value.activeTab
            deps.geckoEngine.loadUrl(
                tabId = active.id,
                url = safe,
                replaceHistory = false,
                tabHint = active,
                fingerprintHint = deps.stateHolder.value.fingerprintConfig,
            )
        }
    },
    scope = deps.scope,
)

internal fun createTorTransportCoordinator(deps: Level3CoordinatorsWiring): TorTransportCoordinator = TorTransportCoordinator(
    appContext = deps.appContext,
    state = deps.stateHolder,
    persistence = deps.persistencePort,
    enginePort = createPrivacyEnginePort(deps.geckoEngine, deps.engineBinder, deps.tabs),
    scope = deps.scope,
)
