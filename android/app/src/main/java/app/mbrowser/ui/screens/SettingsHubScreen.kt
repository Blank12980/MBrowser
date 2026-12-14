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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.BuildConfig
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
            item { SectionIntroHeader("Настройки") }

            item {
                SubheadTitle("Браузер")
                MBrowserRuleList {
                    RuleListRow(
                        title = "Профили",
                        detail = state.activeProfile.name,
                        leadingIcon = MBrowserIcons.User,
                        onClick = { onNavigate(MBrowserScreen.PROFILES) },
                    )
                    RuleListRow(
                        title = "Оформление",
                        detail = state.customization.theme.label,
                        leadingIcon = MBrowserIcons.Palette,
                        onClick = { onNavigate(MBrowserScreen.APPEARANCE) },
                    )
                    RuleListRow(
                        title = "Поисковые системы",
                        detail = state.activeSearchEngine.name,
                        leadingIcon = MBrowserIcons.Search,
                        onClick = { onNavigate(MBrowserScreen.SEARCH_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Стартовая страница",
                        detail = "Фон, плашка и виджеты",
                        leadingIcon = MBrowserIcons.Home,
                        onClick = { onNavigate(MBrowserScreen.HOME_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Расширения (AMO)",
                        detail = "Каталог Mozilla Add-ons и установка .xpi",
                        leadingIcon = MBrowserIcons.Layers,
                        onClick = { onNavigate(MBrowserScreen.EXTENSIONS) },
                    )
                }
            }

            item {
                SubheadTitle("Данные и ИИ")
                MBrowserRuleList {
                    RuleListRow(
                        title = "Приватность",
                        detail = "Блокировка, прокси, камера и разрешения",
                        leadingIcon = MBrowserIcons.Shield,
                        onClick = { onNavigate(MBrowserScreen.PRIVACY) },
                    )
                    RuleListRow(
                        title = "Данные и память",
                        detail = "Хранилище, память и очистка",
                        leadingIcon = MBrowserIcons.Device,
                        onClick = { onNavigate(MBrowserScreen.DATA_MEMORY) },
                    )
                    RuleListRow(
                        title = "Резервная копия и перенос",
                        detail = "Экспорт и импорт профилей, сессий и моделей",
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { onNavigate(MBrowserScreen.BACKUP) },
                    )
                    RuleListRow(
                        title = "Лимиты и потоки",
                        detail = "Кэш, сжатие и пределы",
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { onNavigate(MBrowserScreen.STORAGE) },
                    )
                    RuleListRow(
                        title = "ИИ и перевод",
                        detail = "Перевод, распознавание, модели, маршрутизация и статистика",
                        leadingIcon = MBrowserIcons.Agent,
                        onClick = { onNavigate(MBrowserScreen.AI_HUB) },
                    )
                    RuleListRow(
                        title = "Справка",
                        detail = "Ответы на вопросы о браузере",
                        leadingIcon = MBrowserIcons.Help,
                        onClick = { onNavigate(MBrowserScreen.HELP_FAQ) },
                    )
                }
            }

            item {
                SubheadTitle("Обновления и диагностика")
                MBrowserRuleList {
                    RuleListRow(
                        title = "Центр обновлений",
                        detail = if (hasAvailableUpdate && availableTag.isNotBlank()) {
                            "Доступна версия $availableTag"
                        } else {
                            "Версия ${BuildConfig.VERSION_NAME} · релизы GitHub"
                        },
                        leadingIcon = MBrowserIcons.Download,
                        trailing = if (hasAvailableUpdate) {
                            {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    StatusTag(text = "Новая", tone = SemanticTone.POSITIVE)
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
                        title = "Для разработчиков",
                        detail = "Журнал, стресс-тест и проверки",
                        leadingIcon = MBrowserIcons.Settings,
                        onClick = { onNavigate(MBrowserScreen.DEVELOPER_HUB) },
                    )
                }
            }
        }
    }
}
