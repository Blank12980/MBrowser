@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.HomeTextPanelStyles
import app.mbrowser.data.HomeWallpaperPositions
import app.mbrowser.data.HomeWallpaperPresets
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.parseHexColor
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File

@Composable
fun SearchSettingsSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val cust = state.customization
    var showAddSearch by remember { mutableStateOf(false) }

    val engineNames = cust.searchEngines.map { it.name }
    val customEngines = cust.searchEngines.filterNot { it.isBuiltIn }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.screen_search_settings)) }
            item {
                MBrowserSelectField(
                    label = stringResource(R.string.search_address_bar),
                    options = engineNames,
                    selected = state.activeSearchEngine.name,
                    onSelect = { chosen ->
                        cust.searchEngines.firstOrNull { it.name == chosen }?.let { se ->
                            viewModel.profiles.updateCustomization { copy(activeSearchEngineId = se.id) }
                        }
                    },
                )
            }
            item {
                MBrowserSelectField(
                    label = stringResource(R.string.search_start_page),
                    options = engineNames,
                    selected = state.homeSearchEngine.name,
                    onSelect = { chosen ->
                        cust.searchEngines.firstOrNull { it.name == chosen }?.let { se ->
                            viewModel.profiles.updateCustomization { copy(homeSearchEngineId = se.id) }
                        }
                    },
                )
            }
            item {
                MBrowserRuleList {
                    MBrowserToggleRow(
                        title = stringResource(R.string.search_suggestions),
                        subtitle = stringResource(R.string.search_suggestions_sub),
                        checked = cust.searchSuggestionsEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.profiles.updateCustomization { copy(searchSuggestionsEnabled = enabled) }
                            if (!enabled) viewModel.integrations.clearSearchSuggestions()
                        },
                        showBottomDivider = false,
                    )
                }
            }
            item {
                MBrowserActionsRow(modifier = Modifier.padding(vertical = 2.dp)) {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.search_add_engine),
                        icon = MBrowserIcons.Plus,
                        onClick = { showAddSearch = true },
                    )
                }
            }
            if (customEngines.isNotEmpty()) {
                item {
                    SubheadTitle(stringResource(R.string.search_added_engines))
                    MBrowserRuleList {
                        customEngines.forEach { se ->
                            RuleListRow(
                                title = se.name,
                                detail = se.urlTemplate,
                                leadingIcon = MBrowserIcons.Search,
                                showChevron = false,
                                trailing = {
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = stringResource(R.string.search_delete_named, se.name),
                                        onClick = { viewModel.profiles.deleteSearchEngine(se.id) },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddSearch) {
        var name by remember { mutableStateOf("") }
        var urlTpl by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }

        MBrowserBottomSheet(title = stringResource(R.string.search_add_engine), onDismiss = { showAddSearch = false }) {
            MBrowserTextField(label = stringResource(R.string.search_name_label), value = name, onValueChange = { name = it })
            MBrowserTextField(
                label = stringResource(R.string.search_url_template),
                value = urlTpl,
                onValueChange = { urlTpl = it; error = null },
                placeholder = "https://search.example/?q={query}",
                errorText = error,
            )
            Text(
                text = stringResource(R.string.search_url_template_hint),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_save),
                    enabled = name.isNotBlank(),
                    onClick = {
                        val trimmed = urlTpl.trim()
                        val hasHttp = trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)
                        if (!hasHttp || !viewModel.profiles.addSearchEngine(name, trimmed)) {
                            error = appStr(
                                R.string.search_url_template_error,
                                "Enter a URL starting with https:// or http:// containing {query}.",
                            )
                        } else {
                            showAddSearch = false
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun HomeSettingsSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val cust = state.customization
    var customBgHex by remember(cust.homeBackgroundColorHex) { mutableStateOf(cust.homeBackgroundColorHex) }
    var homepageDraft by remember(cust.homepageUrl) { mutableStateOf(cust.homepageUrl) }
    var homepageError by remember { mutableStateOf<String?>(null) }
    var showBgPicker by remember { mutableStateOf(false) }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionIntroHeader(stringResource(R.string.home_customize_action)) }
            item {
                SubheadTitle(stringResource(R.string.home_settings_homepage))
                MBrowserTextField(
                    label = stringResource(R.string.home_settings_homepage_url),
                    value = homepageDraft,
                    onValueChange = { homepageDraft = it; homepageError = null },
                    placeholder = "https://www.google.com",
                    errorText = homepageError,
                )
                val homepageInvalidErr = stringResource(R.string.home_settings_homepage_url_error)
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = stringResource(R.string.home_settings_save_url),
                        enabled = homepageDraft.isNotBlank(),
                        onClick = {
                            if (viewModel.profiles.updateHomepageUrl(homepageDraft)) {
                                homepageError = null
                            } else {
                                homepageError = homepageInvalidErr
                            }
                        },
                    )
                }
                MBrowserToggleRow(
                    title = stringResource(R.string.home_settings_open_on_home),
                    subtitle = stringResource(R.string.home_settings_open_on_home_sub),
                    checked = cust.openHomepageUrlOnHomeButton,
                    onCheckedChange = { v -> viewModel.profiles.updateCustomization { copy(openHomepageUrlOnHomeButton = v) } },
                )
            }
            item {
                SubheadTitle(stringResource(R.string.home_settings_bg_section))
                MBrowserSelectField(
                    label = stringResource(R.string.home_settings_bg_type),
                    options = HomeBackgroundType.entries,
                    selected = cust.homeBackgroundType,
                    optionLabel = { it.label },
                    onSelect = { next ->
                        viewModel.profiles.updateCustomization { copy(homeBackgroundType = next, homeConfigured = true) }
                    },
                )
            }
            if (cust.homeBackgroundType == HomeBackgroundType.CUSTOM_COLOR) {
                item {
                    MBrowserTextField(
                        label = stringResource(R.string.home_settings_bg_color),
                        value = customBgHex,
                        onValueChange = { customBgHex = it },
                        placeholder = "#E3EADF",
                    )
                    MBrowserActionsRow {
                        MBrowserSecondaryButton(
                            label = stringResource(R.string.home_settings_apply_color),
                            onClick = {
                                viewModel.profiles.updateCustomization {
                                    copy(homeBackgroundColorHex = customBgHex, homeConfigured = true)
                                }
                            },
                        )
                    }
                }
            }
            if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
                item {
                    HomeBackgroundImageSettingsCard(
                        state = state,
                        viewModel = viewModel,
                        onOpenBgPicker = { showBgPicker = true },
                    )
                }
            }
            item {
                val selectedPanelStyle = HomeTextPanelStyles.normalize(cust.homeTextPanelStyle)
                val panelFromTheme = stringResource(R.string.home_panel_from_theme)
                val panelLight = stringResource(R.string.home_panel_light)
                val panelDark = stringResource(R.string.home_panel_dark)
                val panelHidden = stringResource(R.string.home_panel_hidden)
                SubheadTitle(stringResource(R.string.home_settings_text_backing))
                MBrowserSelectField(
                    label = stringResource(R.string.home_settings_panel_style),
                    options = listOf(
                        HomeTextPanelStyles.FROM_THEME,
                        HomeTextPanelStyles.LIGHT,
                        HomeTextPanelStyles.DARK,
                        HomeTextPanelStyles.HIDDEN,
                    ),
                    selected = selectedPanelStyle,
                    optionLabel = { styleKey ->
                        when (styleKey) {
                            HomeTextPanelStyles.FROM_THEME -> panelFromTheme
                            HomeTextPanelStyles.LIGHT -> panelLight
                            HomeTextPanelStyles.DARK -> panelDark
                            else -> panelHidden
                        }
                    },
                    onSelect = { styleKey ->
                        viewModel.profiles.updateCustomization { copy(homeTextPanelStyle = styleKey, homeConfigured = true) }
                    },
                )
                if (selectedPanelStyle != HomeTextPanelStyles.HIDDEN) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.home_panel_opacity, cust.homeTextPanelOpacity.coerceIn(0, 100)),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                    Slider(
                        value = cust.homeTextPanelOpacity.coerceIn(0, 100).toFloat(),
                        onValueChange = { v ->
                            viewModel.profiles.updateCustomization { copy(homeTextPanelOpacity = v.toInt(), homeConfigured = true) }
                        },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
                    )
                }
            }
            item { HomeSettingsLivePreviewCard(state = state) }
            item {
                SubheadTitle(stringResource(R.string.home_settings_sections))
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                MBrowserToggleRow(stringResource(R.string.home_pinned_sites), checked = cust.showHomePinnedWidget) { v ->
                    viewModel.profiles.updateCustomization { copy(showHomePinnedWidget = v, homeConfigured = true) }
                }
                MBrowserToggleRow(stringResource(R.string.home_continue_reading), checked = cust.showRecentOnNewTab) { v ->
                    viewModel.profiles.updateCustomization { copy(showRecentOnNewTab = v, homeConfigured = true) }
                }
                MBrowserToggleRow(stringResource(R.string.home_settings_clock_date), checked = cust.showHomeClockWidget) { v ->
                    viewModel.profiles.updateCustomization { copy(showHomeClockWidget = v, homeConfigured = true) }
                }
                MBrowserToggleRow(stringResource(R.string.home_settings_shield_stats), checked = cust.showShieldStatsOnNewTab) { v ->
                    viewModel.profiles.updateCustomization { copy(showShieldStatsOnNewTab = v, homeConfigured = true) }
                }
            }
            item {
                MBrowserActionsRow {
                    MBrowserPrimaryButton(label = stringResource(R.string.common_done), onClick = { viewModel.profiles.saveHomeSettings() })
                    MBrowserTextButton(
                        label = stringResource(R.string.home_settings_preview_btn),
                        onClick = {
                            viewModel.profiles.markHomeConfigured()
                            viewModel.tabs.openNewTabHome()
                        },
                    )
                }
            }
        }
    }

    if (showBgPicker) {
        val recentDownloads by viewModel.downloadsFlow.collectAsStateWithLifecycle()
        MBrowserAttachmentPickerSheet(
            title = stringResource(R.string.home_wallpaper_desc),
            allowMultiple = false,
            initialTab = AttachmentPickerTab.GALLERY,
            allowGallery = true,
            allowFiles = true,
            allowCameraPhoto = true,
            allowCameraVideo = false,
            mimeTypes = listOf("image/*"),
            recentDownloads = recentDownloads,
            cameraPrivacyConfig = state.cameraPrivacyConfig,
            onCameraPrivacyChange = { updated -> viewModel.privacy.updateCameraPrivacy { updated } },
            onConfirmItems = { items ->
                val uri = items.firstOrNull()?.uri
                if (uri != null) {
                    viewModel.profiles.updateCustomization {
                        copy(homeWallpaperPreset = HomeWallpaperPresets.CUSTOM_IMAGE, homeConfigured = true)
                    }
                    viewModel.profiles.setHomeBackgroundImageFromUri(uri)
                }
                showBgPicker = false
            },
            onDismiss = { showBgPicker = false },
        )
    }
}

@Composable
private fun HomeBackgroundImageSettingsCard(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onOpenBgPicker: () -> Unit,
) {
    val c = MBrowserColors
    val cust = state.customization
    val presets = listOfNotNull(
        HomeWallpaperPresets.COAST,
        HomeWallpaperPresets.CONTOURS,
        if (!cust.homeBackgroundImagePath.isNullOrBlank()) HomeWallpaperPresets.CUSTOM_IMAGE else null,
    )
    val selectedPreset = HomeWallpaperPresets.normalize(cust.homeWallpaperPreset)
        .takeIf { it in presets } ?: HomeWallpaperPresets.COAST
    val presetCoast = stringResource(R.string.home_preset_coast)
    val presetContours = stringResource(R.string.home_preset_contours)
    val presetCustom = stringResource(R.string.home_preset_custom_image)
    MBrowserSelectField(
        label = stringResource(R.string.home_wallpaper_pattern),
        options = presets,
        selected = selectedPreset,
        optionLabel = { key ->
            when (key) {
                HomeWallpaperPresets.COAST -> presetCoast
                HomeWallpaperPresets.CONTOURS -> presetContours
                else -> presetCustom
            }
        },
        onSelect = { p ->
            viewModel.profiles.updateCustomization { copy(homeWallpaperPreset = p, homeConfigured = true) }
        },
    )
    Spacer(Modifier.height(10.dp))
    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
        MBrowserSecondaryButton(
            label = stringResource(R.string.home_choose_custom_image),
            icon = MBrowserIcons.Image,
            onClick = onOpenBgPicker,
        )
    }
    Text(
        text = cust.homeBackgroundImagePath?.let { File(it).name }
            ?: stringResource(R.string.home_choose_custom_image_hint),
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(top = 4.dp),
    )
    Spacer(Modifier.height(10.dp))
    val posTop = stringResource(R.string.home_pos_top)
    val posCenter = stringResource(R.string.home_pos_center)
    val posBottom = stringResource(R.string.home_pos_bottom)
    MBrowserSelectField(
        label = stringResource(R.string.home_bg_position),
        options = listOf(HomeWallpaperPositions.TOP, HomeWallpaperPositions.CENTER, HomeWallpaperPositions.BOTTOM),
        selected = HomeWallpaperPositions.normalize(cust.homeWallpaperPosition),
        optionLabel = { pos ->
            when (pos) {
                HomeWallpaperPositions.TOP -> posTop
                HomeWallpaperPositions.CENTER -> posCenter
                else -> posBottom
            }
        },
        onSelect = { pos ->
            viewModel.profiles.updateCustomization { copy(homeWallpaperPosition = pos, homeConfigured = true) }
        },
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = stringResource(R.string.home_bg_dim, (cust.homeBackgroundDimAlpha * 100).toInt()),
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
    )
    Slider(
        value = cust.homeBackgroundDimAlpha.coerceIn(0f, 1f),
        onValueChange = { v ->
            viewModel.profiles.updateCustomization { copy(homeBackgroundDimAlpha = v, homeConfigured = true) }
        },
        valueRange = 0f..1f,
        colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent),
    )
}

@Composable
private fun HomeSettingsLivePreviewCard(state: MBrowserUiState) {
    val c = MBrowserColors
    val cust = state.customization
    val baseColor = when (cust.homeBackgroundType) {
        HomeBackgroundType.CUSTOM_COLOR -> parseHexColor(cust.homeBackgroundColorHex, c.canvas)
        else -> c.canvas
    }
    val reference = cust.homeBackgroundImagePath.takeIf {
        cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE &&
            HomeWallpaperPresets.normalize(cust.homeWallpaperPreset) == HomeWallpaperPresets.CUSTOM_IMAGE
    }
    val previewWidth = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.coerceAtMost(640).dp.roundToPx()
    }
    val bmp by produceState<ImageBitmap?>(null, reference, previewWidth) {
        value = loadSampledBitmap(previewWidth, path = reference)?.asImageBitmap()
    }
    val panelStyle = HomeTextPanelStyles.normalize(cust.homeTextPanelStyle)
    val panelHidden = panelStyle == HomeTextPanelStyles.HIDDEN
    val alpha = cust.homeTextPanelOpacity.coerceIn(0, 100) / 100f
    val lightPanelBase = if (c.isHighContrast) MBrowserTokens.LightHcCanvas else MBrowserTokens.LightCanvas
    val darkPanelBase = if (c.isHighContrast) MBrowserTokens.DarkHcCanvas else MBrowserTokens.DarkCanvas
    val panelBg = when (panelStyle) {
        HomeTextPanelStyles.LIGHT -> lightPanelBase.copy(alpha = alpha)
        HomeTextPanelStyles.DARK -> darkPanelBase.copy(alpha = alpha)
        HomeTextPanelStyles.HIDDEN -> Color.Transparent
        else -> c.canvas.copy(alpha = alpha)
    }
    val panelInk = when (panelStyle) {
        HomeTextPanelStyles.LIGHT -> if (c.isHighContrast) MBrowserTokens.LightHcInk else MBrowserTokens.LightInk
        HomeTextPanelStyles.DARK -> if (c.isHighContrast) MBrowserTokens.DarkHcInk else MBrowserTokens.DarkInk
        else -> c.ink
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(2.4f)
            .heightIn(min = 84.dp)
            .clip(MBrowserTokens.ControlShape)
            .background(baseColor)
            .border(c.controlBorderWidth, c.divider, MBrowserTokens.ControlShape),
        contentAlignment = Alignment.Center,
    ) {
        if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
            val preview = bmp
            if (preview != null) {
                Image(
                    bitmap = preview,
                    contentDescription = stringResource(R.string.home_bg_preview_desc),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                BuiltInWallpaperCanvas(preset = cust.homeWallpaperPreset, isDark = c.isDark)
            }
            if (cust.homeBackgroundDimAlpha > 0f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = cust.homeBackgroundDimAlpha.coerceIn(0f, 1f))))
            }
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(panelBg)
                .let { if (!panelHidden) it.padding(horizontal = 12.dp, vertical = 8.dp) else it },
        ) {
            Text(
                text = stringResource(R.string.nav_new_tab),
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                color = panelInk,
            )
        }
    }
}
