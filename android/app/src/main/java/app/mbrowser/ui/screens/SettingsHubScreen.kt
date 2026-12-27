package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
import app.mbrowser.R
import app.mbrowser.engine.AppUpdateEngine
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.AppUpdateUiState
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun SettingsHubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val updateState by viewModel.appUpdateState.collectAsStateWithLifecycle()
    SettingsHubScreenContent(
        state = state,
        updateState = updateState,
        onNavigate = viewModel.chrome::navigateScreen,
        onBack = onBack,
    )
}

@Composable
internal fun SettingsHubScreenContent(
    state: MBrowserUiState,
    updateState: AppUpdateUiState,
    onNavigate: (MBrowserScreen) -> Unit,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val hasAvailableUpdate = updateState.updateAvailable ||
        AppUpdateEngine.isNewerVersion(state.customization.lastKnownRemoteVersion, BuildConfig.VERSION_NAME)
    val availableTag = updateState.latestRelease?.tagName ?: state.customization.lastKnownRemoteVersion
    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.SETTINGS_HUB_SCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.common_settings)) }

            item {
                SubheadTitle(stringResource(R.string.settings_sec_browser))
                MBrowserRuleList {
                    RuleListRow(
                        title = stringResource(R.string.screen_profiles),
                        detail = state.activeProfile.name,
                        leadingIcon = MBrowserIcons.User,
                        onClick = { onNavigate(MBrowserScreen.PROFILES) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_appearance),
                        detail = state.customization.theme.label,
                        leadingIcon = MBrowserIcons.Palette,
                        onClick = { onNavigate(MBrowserScreen.APPEARANCE) },
                    )
                    SettingsLanguageRow()
                    RuleListRow(
                        title = stringResource(R.string.screen_search_settings),
                        detail = state.activeSearchEngine.name,
                        leadingIcon = MBrowserIcons.Search,
                        onClick = { onNavigate(MBrowserScreen.SEARCH_SETTINGS) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_home_settings),
                        detail = stringResource(R.string.settings_home_sub),
                        leadingIcon = MBrowserIcons.Home,
                        onClick = { onNavigate(MBrowserScreen.HOME_SETTINGS) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_extensions),
                        detail = stringResource(R.string.settings_ext_sub),
                        leadingIcon = MBrowserIcons.Layers,
                        onClick = { onNavigate(MBrowserScreen.EXTENSIONS) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_plugins),
                        detail = stringResource(R.string.settings_plugins_sub),
                        leadingIcon = MBrowserIcons.Settings,
                        onClick = { onNavigate(MBrowserScreen.PLUGINS) },
                    )
                }
            }

            item {
                SubheadTitle(stringResource(R.string.settings_sec_data_ai))
                MBrowserRuleList {
                    RuleListRow(
                        title = stringResource(R.string.screen_privacy),
                        detail = stringResource(R.string.settings_privacy_sub),
                        leadingIcon = MBrowserIcons.Shield,
                        onClick = { onNavigate(MBrowserScreen.PRIVACY) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_data_memory),
                        detail = stringResource(R.string.settings_data_memory_sub),
                        leadingIcon = MBrowserIcons.Device,
                        onClick = { onNavigate(MBrowserScreen.DATA_MEMORY) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_backup),
                        detail = stringResource(R.string.settings_backup_sub),
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { onNavigate(MBrowserScreen.BACKUP) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_storage),
                        detail = stringResource(R.string.settings_storage_sub),
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { onNavigate(MBrowserScreen.STORAGE) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_ai_hub),
                        detail = stringResource(R.string.settings_ai_hub_sub),
                        leadingIcon = MBrowserIcons.Agent,
                        onClick = { onNavigate(MBrowserScreen.AI_HUB) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.screen_help_faq),
                        detail = stringResource(R.string.settings_help_sub),
                        leadingIcon = MBrowserIcons.Help,
                        onClick = { onNavigate(MBrowserScreen.HELP_FAQ) },
                    )
                }
            }

            item {
                SubheadTitle(stringResource(R.string.settings_sec_updates_diag))
                MBrowserRuleList {
                    RuleListRow(
                        title = stringResource(R.string.screen_updates),
                        detail = if (hasAvailableUpdate && availableTag.isNotBlank()) {
                            stringResource(R.string.settings_update_available, availableTag)
                        } else {
                            stringResource(R.string.settings_version_github, BuildConfig.VERSION_NAME)
                        },
                        leadingIcon = MBrowserIcons.Download,
                        trailing = if (hasAvailableUpdate) {
                            {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StatusTag(text = stringResource(R.string.settings_badge_new), tone = SemanticTone.POSITIVE)
                                    Icon(
                                        imageVector = MBrowserIcons.Next,
                                        contentDescription = null,
                                        tint = c.inkSecondary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        } else null,
                        onClick = { onNavigate(MBrowserScreen.UPDATES) },
                    )
                    RuleListRow(
                        title = stringResource(R.string.settings_dev_title),
                        detail = stringResource(R.string.settings_dev_sub),
                        leadingIcon = MBrowserIcons.Settings,
                        onClick = { onNavigate(MBrowserScreen.DEVELOPER_HUB) },
                    )
                }
            }
        }
    }
}
