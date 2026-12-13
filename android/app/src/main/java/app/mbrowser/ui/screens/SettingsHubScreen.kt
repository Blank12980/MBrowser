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
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun SettingsHubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val updateState by viewModel.appUpdateState.collectAsStateWithLifecycle()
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
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.PROFILES) },
                    )
                    RuleListRow(
                        title = "Оформление",
                        detail = state.customization.theme.label,
                        leadingIcon = MBrowserIcons.Palette,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.APPEARANCE) },
                    )
                    RuleListRow(
                        title = "Поисковые системы",
                        detail = state.activeSearchEngine.name,
                        leadingIcon = MBrowserIcons.Search,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.SEARCH_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Стартовая страница",
                        detail = "Фон, плашка и виджеты",
                        leadingIcon = MBrowserIcons.Home,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.HOME_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Перевод страниц",
                        detail = "Движки, модели для операций и плашка",
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Расширения (AMO)",
                        detail = "Каталог Mozilla Add-ons и установка .xpi",
                        leadingIcon = MBrowserIcons.Layers,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.EXTENSIONS) },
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
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.PRIVACY) },
                    )
                    RuleListRow(
                        title = "Данные и память",
                        detail = "Хранилище, память и очистка",
                        leadingIcon = MBrowserIcons.Device,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DATA_MEMORY) },
                    )
                    RuleListRow(
                        title = "Резервная копия и перенос",
                        detail = "Экспорт и импорт профилей, сессий и моделей",
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.BACKUP) },
                    )
                    RuleListRow(
                        title = "Лимиты и потоки",
                        detail = "Кэш, сжатие и пределы",
                        leadingIcon = MBrowserIcons.Archive,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.STORAGE) },
                    )
                    RuleListRow(
                        title = "Модели ИИ",
                        detail = "Модели, маршрутизация, ключи и провайдеры",
                        leadingIcon = MBrowserIcons.Agent,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.MODELS) },
                    )
                    RuleListRow(
                        title = "Статистика и журнал ИИ",
                        detail = "Расход, токены и подробности запросов",
                        leadingIcon = MBrowserIcons.History,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.AI_STATS) },
                    )
                    RuleListRow(
                        title = "Справка",
                        detail = "Ответы на вопросы о браузере",
                        leadingIcon = MBrowserIcons.Help,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.HELP_FAQ) },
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
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.UPDATES) },
                    )
                    RuleListRow(
                        title = "Для разработчиков",
                        detail = "Журнал, стресс-тест и проверки",
                        leadingIcon = MBrowserIcons.Settings,
                        onClick = { viewModel.chrome.navigateScreen(MBrowserScreen.DEVELOPER_HUB) },
                    )
                }
            }
        }
    }
}
