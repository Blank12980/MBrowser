package app.mbrowser.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import app.mbrowser.ui.screens.AddressEditorScreen
import app.mbrowser.ui.screens.AiHubScreen
import app.mbrowser.ui.screens.AiRequestDetailScreen
import app.mbrowser.ui.screens.AiStatsScreen
import app.mbrowser.ui.screens.AppearanceSubScreen
import app.mbrowser.ui.screens.DataBackupScreen
import app.mbrowser.ui.screens.DataMemoryScreen
import app.mbrowser.ui.screens.DeveloperDiagnosticsScreen
import app.mbrowser.ui.screens.DeveloperHubScreen
import app.mbrowser.ui.screens.DeveloperLogsScreen
import app.mbrowser.ui.screens.DeveloperStressScreen
import app.mbrowser.ui.screens.ExtensionsScreen
import app.mbrowser.ui.screens.HelpScreen
import app.mbrowser.ui.screens.HomeSettingsSubScreen
import app.mbrowser.ui.screens.LibraryScreen
import app.mbrowser.ui.screens.ModelsScreen
import app.mbrowser.ui.screens.PluginDetailScreen
import app.mbrowser.ui.screens.PluginsScreen
import app.mbrowser.ui.screens.PrivacyProxyScreen
import app.mbrowser.ui.screens.ProfilesSubScreen
import app.mbrowser.ui.screens.SearchSettingsSubScreen
import app.mbrowser.ui.screens.SettingsHubScreen
import app.mbrowser.ui.screens.StorageConcurrencyScreen
import app.mbrowser.ui.screens.TabsScreen
import app.mbrowser.ui.screens.TranslationSettingsSubScreen
import app.mbrowser.ui.screens.UpdateCenterScreen
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun RootScreenRouter(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    screenState: SaveableStateHolder,
    onBack: () -> Unit,
    onOpenSiteInfo: () -> Unit,
    onOpenAiLogOptions: () -> Unit,
) {
    when (state.activeScreen) {
        MBrowserScreen.BROWSER -> Unit
        MBrowserScreen.ADDRESS_EDITOR -> AddressEditorScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.TABS -> TabsScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.LIBRARY -> screenState.SaveableStateProvider("library-${state.activeProfileId}") {
            LibraryScreen(state, viewModel, onBack)
        }
        MBrowserScreen.PRIVACY -> PrivacyProxyScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
            onOpenSiteInfo = onOpenSiteInfo,
        )
        MBrowserScreen.SETTINGS_HUB -> SettingsHubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.PROFILES -> ProfilesSubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.APPEARANCE -> AppearanceSubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.SEARCH_SETTINGS -> SearchSettingsSubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.HOME_SETTINGS -> HomeSettingsSubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.AI_HUB -> AiHubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.TRANSLATION_SETTINGS -> TranslationSettingsSubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.DATA_MEMORY -> DataMemoryScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.STORAGE -> StorageConcurrencyScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.MODELS -> ModelsScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.EXTENSIONS -> ExtensionsScreen(
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.PLUGINS -> PluginsScreen(
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.PLUGIN_DETAIL -> PluginDetailScreen(
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.AI_STATS -> AiStatsScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
            onOpenLogOptions = onOpenAiLogOptions,
        )
        MBrowserScreen.AI_REQUEST_DETAIL -> AiRequestDetailScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
            onOpenLogOptions = onOpenAiLogOptions,
        )
        MBrowserScreen.HELP_FAQ -> HelpScreen(onBack = onBack)
        MBrowserScreen.UPDATES -> UpdateCenterScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.BACKUP -> DataBackupScreen(
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.DEVELOPER_HUB -> DeveloperHubScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.DEVELOPER_LOGS -> DeveloperLogsScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.DEVELOPER_STRESS -> DeveloperStressScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
        MBrowserScreen.DEVELOPER_DIAGNOSTICS -> DeveloperDiagnosticsScreen(
            state = state,
            viewModel = viewModel,
            onBack = onBack,
        )
    }
}
