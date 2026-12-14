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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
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
    val resources = LocalResources.current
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
        ThemePreference.SYSTEM to stringResource(R.string.theme_sub_system),
        ThemePreference.LIGHT to stringResource(R.string.theme_sub_light),
        ThemePreference.LIGHT_HIGH_CONTRAST to stringResource(R.string.theme_sub_light_hc),
        ThemePreference.DARK to stringResource(R.string.theme_sub_dark),
        ThemePreference.DARK_HIGH_CONTRAST to stringResource(R.string.theme_sub_dark_hc),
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
                    title = stringResource(R.string.screen_appearance),
                    lead = stringResource(R.string.appearance_lead),
                )
            }

            item {
                MBrowserRuleList {
                    MBrowserToggleRow(
                        title = stringResource(R.string.appearance_auto_hide_chrome),
                        subtitle = stringResource(R.string.appearance_auto_hide_chrome_sub),
                        checked = cust.autoHideChrome,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(autoHideChrome = enabled) }
                            if (!enabled) viewModel.chrome.restoreChrome()
                        },
                    )
                    MBrowserToggleRow(
                        title = stringResource(R.string.appearance_hide_single_tap),
                        subtitle = stringResource(R.string.appearance_hide_single_tap_sub),
                        checked = cust.chromeHideOnSingleTap,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(chromeHideOnSingleTap = enabled) }
                        },
                    )
                    MBrowserToggleRow(
                        title = stringResource(R.string.appearance_keep_hidden_nav),
                        subtitle = stringResource(R.string.appearance_keep_hidden_nav_sub),
                        checked = cust.keepChromeHiddenOnSameHostNavigation,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization {
                                copy(keepChromeHiddenOnSameHostNavigation = enabled)
                            }
                        },
                    )
                    MBrowserToggleRow(
                        title = stringResource(R.string.appearance_keyboard_overlay),
                        subtitle = stringResource(R.string.appearance_keyboard_overlay_sub),
                        checked = cust.keyboardOverlaysContent,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(keyboardOverlaysContent = enabled) }
                        },
                    )
                    MBrowserToggleRow(
                        title = stringResource(R.string.appearance_pull_to_refresh),
                        subtitle = stringResource(R.string.appearance_pull_to_refresh_sub),
                        checked = cust.pullToRefreshEnabled,
                        showBottomDivider = false,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(pullToRefreshEnabled = enabled) }
                        },
                    )
                }
            }

            item {
                val cooldownOptions = listOf(
                    0 to stringResource(R.string.appearance_cooldown_none),
                    500 to stringResource(R.string.appearance_cooldown_0_5s),
                    750 to stringResource(R.string.appearance_cooldown_0_75s),
                    1000 to stringResource(R.string.appearance_cooldown_1s),
                    1500 to stringResource(R.string.appearance_cooldown_1_5s),
                )
                val selectedCooldownMs = cooldownOptions.firstOrNull { it.first == cust.chromeToggleCooldownMs }?.first ?: 750
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MBrowserSelectField(
                        label = stringResource(R.string.appearance_reveal_mode),
                        options = ChromeRevealMode.entries,
                        selected = cust.chromeRevealMode,
                        optionLabel = { it.label },
                        optionSubtitle = { it.subtitle },
                        onSelect = { mode ->
                            viewModel.profiles.updateCustomization { copy(chromeRevealMode = mode) }
                        },
                    )
                    MBrowserSelectField(
                        label = stringResource(R.string.appearance_cooldown_label),
                        options = cooldownOptions.map { it.first },
                        selected = selectedCooldownMs,
                        optionLabel = { ms -> cooldownOptions.firstOrNull { it.first == ms }?.second.orEmpty() },
                        onSelect = { ms ->
                            viewModel.profiles.updateCustomization { copy(chromeToggleCooldownMs = ms) }
                        },
                    )
                    MBrowserSelectField(
                        label = stringResource(R.string.appearance_scroll_sensitivity),
                        options = ChromeScrollSensitivity.entries,
                        selected = cust.chromeScrollSensitivity,
                        optionLabel = { it.label },
                        onSelect = { sens ->
                            viewModel.profiles.updateCustomization { copy(chromeScrollSensitivity = sens) }
                        },
                    )
                }
            }

            item {
                AppearanceLanguageSelector()
            }

            item {
                MBrowserSelectField(
                    label = stringResource(R.string.agent_setting_theme),
                    options = ThemePreference.entries,
                    selected = cust.theme,
                    optionLabel = { it.label },
                    optionSubtitle = { themeSubtitles[it] },
                    onSelect = { nextTheme ->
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
                val durationLabels = durations.associateWith { stringResource(R.string.appearance_seconds_short, it) }
                MBrowserSelectField(
                    label = stringResource(R.string.appearance_banner_duration),
                    options = durations,
                    selected = cust.bannerDurationSeconds,
                    optionLabel = { sec -> durationLabels[sec].orEmpty() },
                    onSelect = { sec ->
                        viewModel.profiles.updateCustomization { copy(bannerDurationSeconds = sec) }
                    },
                )
            }

            item {
                SubheadTitle(stringResource(R.string.appearance_accent_title))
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
                    label = stringResource(R.string.appearance_hex_label),
                    value = customAccentHex,
                    onValueChange = { customAccentHex = it; accentError = null; accentNote = null },
                    placeholder = appliedHex,
                    errorText = accentError,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = accentNote ?: stringResource(R.string.appearance_accent_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (accentNote != null) c.accent else c.inkSecondary,
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.common_apply),
                        onClick = {
                            val adapted = AccentContrastValidator.adaptAccentForTheme(customAccentHex, c.isDark, c.isHighContrast)
                            if (adapted.valid) {
                                val resolvedHex = if (customAccentHex.trim().isEmpty()) "" else adapted.accentColor.toHexString()
                                accentError = null
                                accentNote = if (adapted.adjusted) {
                                    resources.getString(R.string.appearance_accent_adapted, resolvedHex)
                                } else null
                                if (resolvedHex.isNotEmpty()) customAccentHex = resolvedHex
                                viewModel.profiles.updateCustomization { copy(accentColorHex = resolvedHex) }
                            } else {
                                accentError = adapted.errorMessageRes?.let { resources.getString(it) } ?: adapted.errorMessage
                            }
                        },
                    )
                    MBrowserTextButton(
                        label = stringResource(R.string.appearance_reset_accent),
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
                        title = stringResource(R.string.appearance_sample_title),
                        detail = stringResource(R.string.appearance_sample_sub),
                        leadingIcon = MBrowserIcons.Check,
                        active = true,
                        showChevron = false,
                        trailing = { StatusTag(stringResource(R.string.appearance_sample_active), SemanticTone.POSITIVE) },
                    )
                }
            }
        }
    }
}
