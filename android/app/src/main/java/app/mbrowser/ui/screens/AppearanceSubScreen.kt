@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import app.mbrowser.data.DefaultData
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.AccentContrastValidator
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.parseHexColor
import app.mbrowser.ui.theme.resolveThemePalette
import app.mbrowser.ui.theme.toHexString
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun AppearanceSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val cust = state.customization
    val systemDark = isSystemInDarkTheme()
    val appliedHex = remember(c.accent) { c.accent.toHexString() }
    var customAccentHex by remember(cust.accentColorHex, c.isDark, c.isHighContrast, appliedHex) {
        val candidate = cust.accentColorHex.trim()
        val initial = if (
            candidate.isNotEmpty() &&
            AccentContrastValidator.validateCustomAccent(candidate, c.isDark, c.isHighContrast).valid
        ) candidate else appliedHex
        mutableStateOf(initial)
    }
    var accentError by remember { mutableStateOf<String?>(null) }
    var accentNote by remember { mutableStateOf<String?>(null) }
    val presets = remember(c.isDark, c.isHighContrast) {
        DefaultData.accentPresetsForTheme(c.isDark, c.isHighContrast)
    }

    val themeSubtitles = mapOf(
        ThemePreference.SYSTEM.label to "Повторяет системную тему устройства",
        ThemePreference.LIGHT.label to "Тёплый светлый фон · стандартный контраст",
        ThemePreference.LIGHT_HIGH_CONTRAST.label to "Светлый фон · повышенный контраст WCAG AAA и усиленные границы",
        ThemePreference.DARK.label to "Тёплый тёмный фон · стандартный контраст",
        ThemePreference.DARK_HIGH_CONTRAST.label to "Чистый чёрный OLED-фон · максимальный контраст и чёткие границы",
    )

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(MBrowserTestTags.APPEARANCE_SUBSCREEN)
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "Оформление",
                    lead = "Тема и настраиваемый акцент проверяются по контрасту независимо от режима сайтов.",
                )
            }

            item {
                MBrowserRuleList {
                    MBrowserToggleRow(
                        title = "Автоматически скрывать шапку",
                        subtitle = "При прокрутке вниз или касании страницы",
                        checked = cust.autoHideChrome,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(autoHideChrome = enabled) }
                            if (!enabled) viewModel.chrome.restoreChrome()
                        },
                    )
                    MBrowserToggleRow(
                        title = "Скрывать по одиночному нажатию",
                        subtitle = "Касание пустой области страницы",
                        checked = cust.chromeHideOnSingleTap,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(chromeHideOnSingleTap = enabled) }
                        },
                    )
                    MBrowserToggleRow(
                        title = "Не показывать при переходах по сайту",
                        subtitle = "Удобно при чтении глав манги подряд",
                        checked = cust.keepChromeHiddenOnSameHostNavigation,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization {
                                copy(keepChromeHiddenOnSameHostNavigation = enabled)
                            }
                        },
                    )
                    MBrowserToggleRow(
                        title = "Клавиатура поверх интерфейса",
                        subtitle = "В выключенном режиме экран поднимается над клавиатурой",
                        checked = cust.keyboardOverlaysContent,
                        showBottomDivider = false,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(keyboardOverlaysContent = enabled) }
                        },
                    )
                }
            }

            item {
                val revealSubtitles = remember { ChromeRevealMode.entries.associate { it.label to it.subtitle } }
                val cooldownOptions = remember {
                    listOf("Без паузы" to 0, "0,5 с" to 500, "0,75 с" to 750, "1 с" to 1000, "1,5 с" to 1500)
                }
                val selectedCooldown = cooldownOptions.firstOrNull { it.second == cust.chromeToggleCooldownMs }?.first ?: "0,75 с"
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MBrowserSelectField(
                        label = "Как возвращать шапку",
                        options = ChromeRevealMode.entries.map { it.label },
                        selected = cust.chromeRevealMode.label,
                        optionSubtitles = revealSubtitles,
                        onSelect = { label ->
                            val mode = ChromeRevealMode.entries.firstOrNull { it.label == label }
                                ?: ChromeRevealMode.SCROLL_OR_DOUBLE_TAP
                            viewModel.profiles.updateCustomization { copy(chromeRevealMode = mode) }
                        },
                    )
                    MBrowserSelectField(
                        label = "Пауза между скрытием и показом",
                        options = cooldownOptions.map { it.first },
                        selected = selectedCooldown,
                        onSelect = { label ->
                            val ms = cooldownOptions.firstOrNull { it.first == label }?.second ?: 750
                            viewModel.profiles.updateCustomization { copy(chromeToggleCooldownMs = ms) }
                        },
                    )
                    MBrowserSelectField(
                        label = "Чувствительность прокрутки",
                        options = ChromeScrollSensitivity.entries.map { it.label },
                        selected = cust.chromeScrollSensitivity.label,
                        onSelect = { label ->
                            val sens = ChromeScrollSensitivity.entries.firstOrNull { it.label == label }
                                ?: ChromeScrollSensitivity.MEDIUM
                            viewModel.profiles.updateCustomization { copy(chromeScrollSensitivity = sens) }
                        },
                    )
                }
            }

            item {
                MBrowserSelectField(
                    label = "Тема интерфейса",
                    options = ThemePreference.entries.map { it.label },
                    selected = cust.theme.label,
                    optionSubtitles = themeSubtitles,
                    onSelect = { label ->
                        val nextTheme = ThemePreference.entries.firstOrNull { it.label == label } ?: ThemePreference.SYSTEM
                        val nextPalette = resolveThemePalette(nextTheme, systemDark)
                        val nextAccent = if (cust.accentColorHex.isBlank()) {
                            ""
                        } else {
                            val adapted = AccentContrastValidator.adaptAccentForTheme(
                                cust.accentColorHex,
                                nextPalette.isDark,
                                nextPalette.isHighContrast,
                            )
                            if (adapted.valid) adapted.accentColor.toHexString() else ""
                        }
                        accentError = null
                        accentNote = null
                        viewModel.profiles.updateCustomization { copy(theme = nextTheme, accentColorHex = nextAccent) }
                    },
                )
            }

            item {
                val durations = listOf(2, 3, 5, 8, 10, 15, 30)
                MBrowserSelectField(
                    label = "Время показа уведомлений",
                    options = durations.map { "$it с" },
                    selected = "${cust.bannerDurationSeconds} с",
                    onSelect = { label ->
                        viewModel.profiles.updateCustomization { copy(bannerDurationSeconds = label.substringBefore(' ').toInt()) }
                    },
                )
            }

            item {
                SubheadTitle("Акцент интерфейса")
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    presets.forEach { preset ->
                        val selected = appliedHex.equals(preset.hex, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .heightIn(min = MBrowserTokens.TouchTarget)
                                .clip(MBrowserTokens.ControlShape)
                                .background(if (selected) c.accentQuiet else c.surface)
                                .border(
                                    width = if (selected) 2.dp else c.controlBorderWidth,
                                    color = if (selected) c.accent else c.divider,
                                    shape = MBrowserTokens.ControlShape,
                                )
                                .clickable {
                                    val adapted = AccentContrastValidator.adaptAccentForTheme(preset.hex, c.isDark, c.isHighContrast)
                                    val finalHex = adapted.accentColor.toHexString()
                                    customAccentHex = finalHex
                                    accentError = null
                                    accentNote = null
                                    viewModel.profiles.updateCustomization { copy(accentColorHex = finalHex) }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(parseHexColor(preset.hex)),
                            )
                            Text(preset.name, style = MaterialTheme.typography.bodySmall, color = c.ink)
                        }
                    }
                }
            }

            item {
                MBrowserTextField(
                    label = "Цвет HEX",
                    value = customAccentHex,
                    onValueChange = { customAccentHex = it; accentError = null; accentNote = null },
                    placeholder = appliedHex,
                    errorText = accentError,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = accentNote ?: "Цвет текста и фон действия пересчитываются по контрасту автоматически.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (accentNote != null) c.accent else c.inkSecondary,
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Применить",
                        onClick = {
                            val adapted = AccentContrastValidator.adaptAccentForTheme(customAccentHex, c.isDark, c.isHighContrast)
                            if (adapted.valid) {
                                val resolvedHex = if (customAccentHex.trim().isEmpty()) "" else adapted.accentColor.toHexString()
                                accentError = null
                                accentNote = if (adapted.adjusted) {
                                    "Оттенок адаптирован до $resolvedHex для читаемого контраста."
                                } else null
                                if (resolvedHex.isNotEmpty()) customAccentHex = resolvedHex
                                viewModel.profiles.updateCustomization { copy(accentColorHex = resolvedHex) }
                            } else {
                                accentError = adapted.errorMessage
                            }
                        },
                    )
                    MBrowserTextButton(
                        label = "Вернуть стандартный акцент",
                        onClick = {
                            accentError = null
                            accentNote = null
                            viewModel.profiles.updateCustomization { copy(accentColorHex = "") }
                        },
                    )
                }
            }

            item {
                MBrowserRuleList {
                    RuleListRow(
                        title = "Пример выбранного элемента",
                        detail = "Тема страницы сайта настраивается отдельно",
                        leadingIcon = MBrowserIcons.Check,
                        active = true,
                        showChevron = false,
                        trailing = { StatusTag("Активен", SemanticTone.POSITIVE) },
                    )
                }
            }
        }
    }
}
