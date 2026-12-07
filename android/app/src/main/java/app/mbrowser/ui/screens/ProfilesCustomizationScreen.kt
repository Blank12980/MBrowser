@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import app.mbrowser.data.DefaultData
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.AccentContrastValidator
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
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
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.ui.theme.parseHexColor
import app.mbrowser.ui.theme.resolveThemePalette
import app.mbrowser.ui.theme.toHexString
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File

@Composable
fun ProfilesSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    var showNewProfile by remember { mutableStateOf(false) }
    var showAvatarSheet by remember { mutableStateOf(false) }
    var deletingProfile by remember { mutableStateOf<app.mbrowser.data.BrowserProfile?>(null) }
    val avatarPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { it?.let(viewModel.profiles::setProfileAvatarFromUri) }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        ) {
            item {
                SectionIntroHeader(
                    title = "Профили",
                    lead = "Каждый профиль хранит собственные вкладки, историю, модели и настройки.",
                )
            }
            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
            items(state.profiles, key = { it.id }) { prof ->
                val isActive = prof.id == state.activeProfileId
                val bitmap by produceState<android.graphics.Bitmap?>(null, prof.avatarPath) {
                    value = loadSampledBitmap(144, path = prof.avatarPath)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                    val image = bitmap
                    if (image == null) {
                        Box(Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(c.accentQuiet),
                            contentAlignment = Alignment.Center) {
                            Text(prof.initials, style = MaterialTheme.typography.labelLarge, color = c.ink)
                        }
                    } else {
                        androidx.compose.foundation.Image(
                            image.asImageBitmap(), "Аватар профиля ${prof.name}",
                            Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        RuleListRow(
                            title = prof.name,
                            detail = if (isActive) "Активный профиль" else prof.homepageUrl,
                            active = isActive,
                            showChevron = !isActive,
                            onClick = if (isActive) null else ({ viewModel.profiles.switchProfile(prof.id) }),
                        )
                    }
                    if (state.profiles.size > 1) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Trash,
                            contentDescription = "Удалить профиль ${prof.name}",
                            onClick = { deletingProfile = prof },
                        )
                    }
                }
            }
            item {
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Новый профиль",
                        icon = MBrowserIcons.Plus,
                        onClick = { showNewProfile = true },
                    )
                    MBrowserSecondaryButton("Настроить аватар", onClick = { showAvatarSheet = true })
                }
            }
        }
    }

    if (showAvatarSheet) {
        val presets = listOf(
            Color(0xFF155B5D) to Color(0xFFFFFFFF),
            Color(0xFF365F3D) to Color(0xFFF7F6F1),
            Color(0xFF54436E) to Color(0xFFF3F2E9),
            Color(0xFF825313) to Color(0xFFFDFCF8),
            Color(0xFF20251F) to Color(0xFFA2DDD4),
            Color(0xFF922E2C) to Color(0xFFFDFCF8),
        )
        MBrowserBottomSheet(
            title = "Аватар профиля",
            onDismiss = { showAvatarSheet = false },
        ) {
            Text(
                "Готовые монограммы",
                style = MaterialTheme.typography.labelLarge,
                color = c.ink,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                presets.forEachIndexed { idx, (bg, fg) ->
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(bg)
                            .border(1.dp, c.controlOutline, androidx.compose.foundation.shape.CircleShape)
                            .clickable {
                                showAvatarSheet = false
                                viewModel.profiles.setProfilePresetAvatar(idx)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = state.activeProfile.initials,
                            style = MaterialTheme.typography.titleMedium,
                            color = fg,
                        )
                    }
                }
            }
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = "Выбрать с устройства",
                    onClick = {
                        showAvatarSheet = false
                        avatarPicker.launch(arrayOf("image/*"))
                    },
                )
                if (!state.activeTab.incognito) {
                    MBrowserTextButton(
                        label = "Создать с ассистентом",
                        onClick = {
                            showAvatarSheet = false
                            viewModel.agent.openAvatarAgent()
                        },
                    )
                }
                if (!state.activeProfile.avatarPath.isNullOrBlank()) {
                    MBrowserTextButton(
                        label = "Сбросить",
                        onClick = {
                            showAvatarSheet = false
                            viewModel.profiles.clearProfileAvatar()
                        },
                    )
                }
            }
        }
    }

    if (showNewProfile) {
        var name by remember { mutableStateOf("") }
        MBrowserBottomSheet(
            title = "Новый профиль",
            onDismiss = { showNewProfile = false },
        ) {
            MBrowserTextField(
                label = "Название профиля",
                value = name,
                onValueChange = { name = it },
                placeholder = "Например, Учёба",
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Создать",
                    enabled = name.isNotBlank(),
                    onClick = {
                        viewModel.profiles.createProfile(name, "https://www.google.com", ThemePreference.SYSTEM)
                        showNewProfile = false
                    },
                )
            }
        }
    }

    deletingProfile?.let { targetProf ->
        MBrowserBottomSheet(
            title = "Удалить профиль?",
            onDismiss = { deletingProfile = null },
        ) {
            StatusBox(
                title = targetProf.name,
                detail = "Будут удалены вкладки, история, закладки, пароли и кэш этого профиля.",
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = "Удалить профиль",
                    onClick = {
                        viewModel.profiles.deleteProfile(targetProf.id)
                        deletingProfile = null
                    },
                )
                MBrowserTextButton(label = "Отмена", onClick = { deletingProfile = null })
            }
        }
    }
}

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
                val revealSubtitles = remember {
                    ChromeRevealMode.entries.associate { it.label to it.subtitle }
                }
                val cooldownOptions = remember {
                    listOf(
                        "Без паузы" to 0,
                        "0,5 с" to 500,
                        "0,75 с" to 750,
                        "1 с" to 1000,
                        "1,5 с" to 1500,
                    )
                }
                val selectedCooldown = cooldownOptions.firstOrNull {
                    it.second == cust.chromeToggleCooldownMs
                }?.first ?: "0,75 с"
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
                        viewModel.profiles.updateCustomization {
                            copy(
                                theme = nextTheme,
                                accentColorHex = nextAccent,
                            )
                        }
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
                                    .background(parseHexColor(preset.hex))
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
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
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
                                }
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

        MBrowserBottomSheet(
            title = "Добавить поисковик",
            onDismiss = { showAddSearch = false },
        ) {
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
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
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
                                viewModel.profiles.updateCustomization { copy(homeBackgroundColorHex = customBgHex, homeConfigured = true) }
                            },
                        )
                    }
                }
            }

            if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
                item {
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
                        MBrowserSecondaryButton(
                            label = "Выбрать свой рисунок",
                            icon = MBrowserIcons.Image,
                            onClick = { showBgPicker = true },
                        )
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

            // Live Preview (.wallpaper-preview)
            item {
                val baseColor = when (cust.homeBackgroundType) {
                    HomeBackgroundType.CUSTOM_COLOR -> parseHexColor(cust.homeBackgroundColorHex, c.canvas)
                    else -> c.canvas
                }
                val reference = cust.homeBackgroundImagePath.takeIf {
                    cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE && cust.homeWallpaperPreset == "Своё изображение"
                }
                val previewWidth = with(androidx.compose.ui.platform.LocalDensity.current) {
                    androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.coerceAtMost(640).dp.roundToPx()
                }
                val bmp by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, reference, previewWidth) {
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
                            .let { if (!panelHidden) it.padding(horizontal = 12.dp, vertical = 8.dp) else it }
                    ) {
                        Text(
                            text = "Новая вкладка",
                            style = MaterialTheme.typography.titleMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Serif),
                            color = panelInk,
                        )
                    }
                }
            }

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
                    MBrowserPrimaryButton(
                        label = "Готово",
                        onClick = { viewModel.profiles.saveHomeSettings() },
                    )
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
        MBrowserAttachmentPickerSheet(
            title = "Фон стартовой страницы",
            allowMultiple = false,
            initialTab = AttachmentPickerTab.GALLERY,
            allowGallery = true,
            allowFiles = true,
            allowCameraPhoto = true,
            allowCameraVideo = false,
            mimeTypes = listOf("image/*"),
            recentDownloads = state.downloads,
            cameraPrivacyConfig = state.cameraPrivacyConfig,
            onCameraPrivacyChange = { updated ->
                viewModel.privacy.updateCameraPrivacy { updated }
            },
            onConfirmItems = { items ->
                val uri = items.firstOrNull()?.uri
                if (uri != null) {
                    viewModel.profiles.updateCustomization { copy(homeWallpaperPreset = "Своё изображение", homeConfigured = true) }
                    viewModel.profiles.setHomeBackgroundImageFromUri(uri)
                }
                showBgPicker = false
            },
            onDismiss = { showBgPicker = false },
        )
    }
}

@Composable
fun TranslationSettingsSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) = TranslationSettingsScreen(state = state, viewModel = viewModel, onBack = onBack)

// Legacy wrapper if referenced
@Composable
fun ProfilesCustomizationScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit = { viewModel.chrome.navigateBack() },
) = SettingsHubScreen(state = state, viewModel = viewModel, onBack = onBack)
