package app.mbrowser.ui.theme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import app.mbrowser.data.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MBrowserComponentsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun buttonsInputsAndSelectFieldHandleInteractionsAcrossThemes() {
        var textValue by mutableStateOf("")
        var selectedOption by mutableStateOf("Первый")
        var checked by mutableStateOf(false)
        var secondaryClicks = 0
        var dangerClicks = 0
        var iconClicks = 0

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.DARK, accentColorHex = "#33AA99") {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SectionTopBar(
                        title = "Обзор",
                        onBack = {},
                        trailing = {
                            MBrowserIconButton(
                                icon = MBrowserIcons.Settings,
                                contentDescription = "Настройки",
                                onClick = { iconClicks += 1 },
                            )
                        },
                    )
                    SectionIntroHeader(title = "Раздел", lead = "Описание")
                    SubheadTitle(text = "Подзаголовок")
                    MBrowserPrimaryButton(label = "Неактивна", enabled = false, onClick = {})
                    MBrowserSecondaryButton(label = "Вторичная", onClick = { secondaryClicks += 1 })
                    MBrowserDangerButton(label = "Удалить", onClick = { dangerClicks += 1 })
                    MBrowserTextField(
                        value = textValue,
                        onValueChange = { textValue = it },
                        label = "Поле ввода",
                        placeholder = "Введите значение",
                        textFieldModifier = Modifier.testTag("test-field"),
                    )
                    MBrowserSelectField(
                        label = "Выбор режима",
                        options = listOf("Первый", "Второй"),
                        selected = selectedOption,
                        onSelect = { selectedOption = it },
                        optionSubtitles = mapOf("Второй" to "Подробное описание"),
                    )
                    MBrowserRuleList {
                        RuleListRow(
                            title = "Строка списка",
                            detail = "Детали строки",
                            leadingIcon = MBrowserIcons.Search,
                            active = true,
                            onClick = {},
                        )
                        MinimalToggleRow(
                            title = "Переключатель",
                            subtitle = "Включить опцию",
                            checked = checked,
                            onCheckedChange = { checked = it },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Неактивна").assertIsNotEnabled()
        composeRule.onNodeWithText("Вторичная").assertIsEnabled().performClick()
        composeRule.onNodeWithText("Удалить").performScrollTo().performClick()
        composeRule.onNodeWithContentDescription("Настройки").performClick()
        assertEquals(1, secondaryClicks)
        assertEquals(1, dangerClicks)
        assertEquals(1, iconClicks)

        composeRule.onNodeWithTag("test-field").performScrollTo().performTextInput("тест")
        assertEquals("тест", textValue)

        composeRule.onNodeWithText("Переключатель").performScrollTo().performClick()
        assertTrue(checked)

        composeRule.onNodeWithText("Первый").performScrollTo().performClick()
        composeRule.onNodeWithText("Второй").performClick()
        assertEquals("Второй", selectedOption)
    }

    @Test
    fun statusMetricsTabsDisclosuresBannersAndSheetsRenderAllStates() {
        var tabIdx by mutableIntStateOf(0)
        var bannerUndoCount = 0
        var bannerDismissed = false
        var showSheet by mutableStateOf(true)
        var numericValue by mutableIntStateOf(4)

        composeRule.setContent {
            MBrowserTheme(preference = ThemePreference.LIGHT_HIGH_CONTRAST) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ActionTabRow(
                        tabs = listOf("Вкладка 1", "Вкладка 2"),
                        selectedIndex = tabIdx,
                        onSelect = { tabIdx = it },
                    )
                    StatusBox(title = "Внимание", detail = "Проверка предупреждения", tone = SemanticTone.WARNING)
                    StatusPill(text = "Приватно", tone = SemanticTone.PRIVATE)
                    StatusTag(text = "Готово", tone = SemanticTone.POSITIVE)
                    MBrowserProgressBar(progress = 0.65f)
                    MBrowserSegmentedBar(
                        segments = listOf(0.5f to Color.Blue, 0.3f to Color.Green),
                    )
                    MBrowserMetricGrid(
                        items = listOf("Скорость" to "120 мс", "Память" to "42 МБ"),
                    )
                    MBrowserDisclosure(title = "Подробности", subtitle = "Скрытый блок") {
                        Text("Внутреннее содержимое")
                    }
                    UndoSnackbarBanner(
                        message = "Элемент удалён",
                        undoLabel = "Отменить",
                        onUndo = { bannerUndoCount += 1 },
                        onDismiss = { bannerDismissed = true },
                    )
                    NumericParamFieldWithWarning(
                        label = "Лимит потоков",
                        value = numericValue,
                        recommendedLabel = "2–8",
                        isOutOfRecommended = { it !in 2..8 },
                        riskWarning = "Слишком большое значение",
                        onValueCommit = { numericValue = it },
                    )
                    EmptyStateView(
                        icon = MBrowserIcons.Search,
                        title = "Ничего не найдено",
                        detail = "Попробуйте другой запрос",
                        actionLabel = "Повторить",
                        onAction = {},
                    )
                    if (showSheet) {
                        MBrowserBottomSheet(
                            title = "Лист опций",
                            onDismiss = { showSheet = false },
                        ) {
                            Text("Контент нижнего листа")
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Вкладка 2").performClick()
        assertEquals(1, tabIdx)

        composeRule.onNodeWithText("Подробности").performScrollTo().performClick()
        composeRule.onNodeWithText("Внутреннее содержимое").assertIsDisplayed()

        composeRule.onNodeWithText("Отменить").performScrollTo().performClick()
        assertEquals(1, bannerUndoCount)

        composeRule.onNodeWithText("Контент нижнего листа").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            InstrumentationRegistry.getInstrumentation().targetContext.getString(app.mbrowser.core.designsystem.R.string.action_close),
        ).performClick()
        assertFalse(showSheet)
        assertFalse(bannerDismissed)
    }
}
