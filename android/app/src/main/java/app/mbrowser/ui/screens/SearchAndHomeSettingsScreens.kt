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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.HomeBackgroundType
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
            item { SectionIntroHeader("Поисковые системы") }
            item {
                MBrowserSelectField(
                    label = "Поиск в адресной строке",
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
                    label = "Поиск на стартовой",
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
                        title = "Поисковые подсказки",
                        subtitle = "Отправляет ввод в выбранный поисковик через прокси. Всегда отключено в Инкогнито.",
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
                        label = "Добавить поисковик",
                        icon = MBrowserIcons.Plus,
                        onClick = { showAddSearch = true },
                    )
                }
            }
            if (customEngines.isNotEmpty()) {
                item {
                    SubheadTitle("Добавленные поисковики")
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
                                        contentDescription = "Удалить ${se.name}",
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

        MBrowserBottomSheet(title = "Добавить поисковик", onDismiss = { showAddSearch = false }) {
            MBrowserTextField(label = "Название", value = name, onValueChange = { name = it })
            MBrowserTextField(
                label = "Шаблон URL",
                value = urlTpl,
                onValueChange = { urlTpl = it; error = null },
                placeholder = "https://search.example/?q={query}",
                errorText = error,
            )
            Text(
                text = "Вместо {query} браузер вставит поисковый запрос.",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Сохранить",
                    enabled = name.isNotBlank(),
                    onClick = {
                        val trimmed = urlTpl.trim()
                        val hasHttp = trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)
                        val hasPlaceholder = trimmed.contains("{query}") || trimmed.contains("%s")
                        if (!hasHttp || !hasPlaceholder) {
                            error = "Укажите URL с https:// или http:// и подстановкой {query}."
                        } else {
                            viewModel.profiles.addSearchEngine(name, trimmed)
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
    var showBgPicker by remember { mutableStateOf(false) }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionIntroHeader("Настроить стартовую") }
            item {
                SubheadTitle("Домашняя страница")
                MBrowserTextField(
                    label = "Адрес домашней страницы",
                    value = homepageDraft,
                    onValueChange = { homepageDraft = it },
                    placeholder = "https://www.google.com",
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Сохранить адрес",
                        enabled = homepageDraft.isNotBlank(),
                        onClick = { viewModel.profiles.updateHomepageUrl(homepageDraft) },
                    )
                }
                MBrowserToggleRow(
                    title = "Открывать сайт по кнопке «Домой»",
                    subtitle = "Иначе открывается стартовая страница MBrowser",
                    checked = cust.openHomepageUrlOnHomeButton,
                    onCheckedChange = { v -> viewModel.profiles.updateCustomization { copy(openHomepageUrlOnHomeButton = v) } },
                )
            }
            item {
                SubheadTitle("Фон стартовой")
                MBrowserSelectField(
                    label = "Тип фона",
                    options = HomeBackgroundType.entries.map { it.label },
                    selected = cust.homeBackgroundType.label,
                    onSelect = { label ->
                        val next = HomeBackgroundType.entries.firstOrNull { it.label == label } ?: HomeBackgroundType.THEME_SURFACE
                        viewModel.profiles.updateCustomization { copy(homeBackgroundType = next, homeConfigured = true) }
                    },
                )
            }
            if (cust.homeBackgroundType == HomeBackgroundType.CUSTOM_COLOR) {
                item {
                    MBrowserTextField(
                        label = "Цвет фона",
                        value = customBgHex,
                        onValueChange = { customBgHex = it },
                        placeholder = "#E3EADF",
                    )
                    MBrowserActionsRow {
                        MBrowserSecondaryButton(
                            label = "Применить цвет",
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
                SubheadTitle("Подложка текста")
                MBrowserSelectField(
                    label = "Плашка под текстом",
                    options = listOf("Из темы", "Светлая", "Тёмная", "Скрыта"),
                    selected = cust.homeTextPanelStyle,
                    onSelect = { styleName ->
                        viewModel.profiles.updateCustomization { copy(homeTextPanelStyle = styleName, homeConfigured = true) }
                    },
                )
                if (cust.homeTextPanelStyle != "Скрыта") {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "Непрозрачность плашки: ${cust.homeTextPanelOpacity.coerceIn(0, 100)}%",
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
                SubheadTitle("Разделы стартовой")
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                MBrowserToggleRow("Закреплённые сайты", checked = cust.showHomePinnedWidget) { v ->
                    viewModel.profiles.updateCustomization { copy(showHomePinnedWidget = v, homeConfigured = true) }
                }
                MBrowserToggleRow("Продолжить чтение", checked = cust.showRecentOnNewTab) { v ->
                    viewModel.profiles.updateCustomization { copy(showRecentOnNewTab = v, homeConfigured = true) }
                }
                MBrowserToggleRow("Часы и дата", checked = cust.showHomeClockWidget) { v ->
                    viewModel.profiles.updateCustomization { copy(showHomeClockWidget = v, homeConfigured = true) }
                }
                MBrowserToggleRow("Статистика защиты", checked = cust.showShieldStatsOnNewTab) { v ->
                    viewModel.profiles.updateCustomization { copy(showShieldStatsOnNewTab = v, homeConfigured = true) }
                }
            }
            item {
                MBrowserActionsRow {
                    MBrowserPrimaryButton(label = "Готово", onClick = { viewModel.profiles.saveHomeSettings() })
                    MBrowserTextButton(
                        label = "Посмотреть стартовую",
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
            title = "Фон стартовой страницы",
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
                        copy(homeWallpaperPreset = "Своё изображение", homeConfigured = true)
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
        "Берег",
        "Контуры",
        if (!cust.homeBackgroundImagePath.isNullOrBlank()) "Своё изображение" else null,
    )
    MBrowserSelectField(
        label = "Фоновый рисунок",
        options = presets,
        selected = cust.homeWallpaperPreset.takeIf { it in presets } ?: "Берег",
        onSelect = { p ->
            viewModel.profiles.updateCustomization { copy(homeWallpaperPreset = p, homeConfigured = true) }
        },
    )
    Spacer(Modifier.height(10.dp))
    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
        MBrowserSecondaryButton(label = "Выбрать свой рисунок", icon = MBrowserIcons.Image, onClick = onOpenBgPicker)
    }
    Text(
        text = cust.homeBackgroundImagePath?.let { File(it).name } ?: "Можно выбрать изображение с устройства.",
        style = MaterialTheme.typography.bodySmall,
        color = c.inkSecondary,
        modifier = Modifier.padding(top = 4.dp),
    )
    Spacer(Modifier.height(10.dp))
    MBrowserSelectField(
        label = "Положение",
        options = listOf("Сверху", "По центру", "Снизу"),
        selected = cust.homeWallpaperPosition,
        onSelect = { pos ->
            viewModel.profiles.updateCustomization { copy(homeWallpaperPosition = pos, homeConfigured = true) }
        },
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = "Затемнение: ${(cust.homeBackgroundDimAlpha * 100).toInt()}%",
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
        cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE && cust.homeWallpaperPreset == "Своё изображение"
    }
    val previewWidth = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.coerceAtMost(640).dp.roundToPx()
    }
    val bmp by produceState<ImageBitmap?>(null, reference, previewWidth) {
        value = loadSampledBitmap(previewWidth, path = reference)?.asImageBitmap()
    }
    val panelHidden = cust.homeTextPanelStyle == "Скрыта"
    val alpha = cust.homeTextPanelOpacity.coerceIn(0, 100) / 100f
    val lightPanelBase = if (c.isHighContrast) MBrowserTokens.LightHcCanvas else MBrowserTokens.LightCanvas
    val darkPanelBase = if (c.isHighContrast) MBrowserTokens.DarkHcCanvas else MBrowserTokens.DarkCanvas
    val panelBg = when (cust.homeTextPanelStyle) {
        "Светлая" -> lightPanelBase.copy(alpha = alpha)
        "Тёмная" -> darkPanelBase.copy(alpha = alpha)
        "Скрыта" -> Color.Transparent
        else -> c.canvas.copy(alpha = alpha)
    }
    val panelInk = when (cust.homeTextPanelStyle) {
        "Светлая" -> if (c.isHighContrast) MBrowserTokens.LightHcInk else MBrowserTokens.LightInk
        "Тёмная" -> if (c.isHighContrast) MBrowserTokens.DarkHcInk else MBrowserTokens.DarkInk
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
                    contentDescription = "Предпросмотр фона стартовой",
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
                text = "Новая вкладка",
                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Serif),
                color = panelInk,
            )
        }
    }
}
