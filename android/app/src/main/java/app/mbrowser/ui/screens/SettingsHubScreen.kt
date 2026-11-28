package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun SettingsHubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item { SubheadTitle("Браузер") }
            item {
                RuleListRow(
                    title = "Профили",
                    detail = state.activeProfile.name,
                    leadingIcon = Icons.Outlined.PersonOutline,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.PROFILES) },
                )
            }
            item {
                RuleListRow(
                    title = "Оформление",
                    detail = "Тема и акцент",
                    leadingIcon = Icons.Outlined.Palette,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.APPEARANCE) },
                )
            }
            item {
                RuleListRow(
                    title = "Поисковые системы",
                    detail = state.activeSearchEngine.name,
                    leadingIcon = Icons.Outlined.Search,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.SEARCH_SETTINGS) },
                )
            }
            item {
                RuleListRow(
                    title = "Стартовая страница",
                    detail = "Фон, плашка и виджеты",
                    leadingIcon = Icons.Outlined.Home,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.HOME_SETTINGS) },
                )
            }
            item {
                RuleListRow(
                    title = "Перевод страниц",
                    detail = "Отображение плашки перевода",
                    leadingIcon = Icons.Outlined.Translate,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.TRANSLATION_SETTINGS) },
                )
            }

            item { SubheadTitle("Данные и ИИ") }
            item {
                RuleListRow(
                    title = "Приватность",
                    detail = "Блокировка, прокси и разрешения",
                    leadingIcon = Icons.Outlined.Shield,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.PRIVACY) },
                )
            }
            item {
                RuleListRow(
                    title = "Память и потоки",
                    detail = "Кэш, сжатие и пределы",
                    leadingIcon = Icons.Outlined.Memory,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.STORAGE) },
                )
            }
            item {
                RuleListRow(
                    title = "Модели ИИ",
                    detail = "Модели, ключи и провайдеры (${state.aiModels.size})",
                    leadingIcon = Icons.Outlined.AutoAwesome,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.MODELS) },
                )
            }
            item {
                RuleListRow(
                    title = "Статистика и журнал ИИ",
                    detail = "Расход, токены и подробности запросов",
                    leadingIcon = Icons.Outlined.Analytics,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
                )
            }
            item {
                RuleListRow(
                    title = "Справка",
                    detail = "Ответы на вопросы о браузере",
                    leadingIcon = Icons.Outlined.HelpOutline,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.HELP_FAQ) },
                )
            }

            item { SubheadTitle("Диагностика") }
            item {
                RuleListRow(
                    title = "Для разработчиков",
                    detail = "Журнал, стресс-тест и проверки",
                    leadingIcon = Icons.Outlined.Build,
                    showBottomDivider = false,
                    onClick = { viewModel.navigateScreen(MBrowserScreen.DEVELOPER_HUB) },
                )
            }
        }
    }
}
