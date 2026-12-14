package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun AiHubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    AiHubScreenContent(
        state = state,
        onNavigate = viewModel.chrome::navigateScreen,
        onBack = onBack,
    )
}

@Composable
internal fun AiHubScreenContent(
    state: MBrowserUiState,
    onNavigate: (MBrowserScreen) -> Unit,
    onBack: () -> Unit,
) {
    val translation = state.translationSettings
    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.AI_HUB_SCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "ИИ и перевод",
                    lead = "Перевод, распознавание, модели, маршрутизация и статистика",
                )
            }
            item {
                MBrowserRuleList {
                    RuleListRow(
                        title = "Перевод и распознавание",
                        detail = "${translation.effectivePipelineMode().label} · " +
                            "${translation.contentProfile.label} · OCR, речь и офлайн-модели",
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = { onNavigate(MBrowserScreen.TRANSLATION_SETTINGS) },
                    )
                    RuleListRow(
                        title = "Модели ИИ",
                        detail = "Моделей: ${state.aiModels.size} · офлайн-ассистент, голоса, маршрутизация и ключи",
                        leadingIcon = MBrowserIcons.Agent,
                        onClick = { onNavigate(MBrowserScreen.MODELS) },
                    )
                    RuleListRow(
                        title = "Статистика и журнал ИИ",
                        detail = "Запросов: ${state.aiLogs.size} · расход, токены и подробности",
                        leadingIcon = MBrowserIcons.History,
                        showBottomDivider = false,
                        onClick = { onNavigate(MBrowserScreen.AI_STATS) },
                    )
                }
            }
        }
    }
}
