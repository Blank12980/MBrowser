package app.mbrowser.ui.screens

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.mbrowser.data.DefaultData
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.ThemePreference
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.io.File

@Composable
fun ProfilesSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    var showNewProfile by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    text = "Профили хранят собственные вкладки, историю, модели и настройки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MBrowserColors.inkSecondary,
                )
            }
            items(state.profiles, key = { it.id }) { prof ->
                val isActive = prof.id == state.activeProfileId
                RuleListRow(
                    title = prof.name,
                    detail = if (isActive) "Активный профиль" else "Свои вкладки и настройки",
                    leadingIcon = Icons.Outlined.PersonOutline,
                    active = isActive,
                    onClick = { viewModel.switchProfile(prof.id) },
                    trailing = {
                        if (isActive) {
                            StatusPill("Активен", SemanticTone.POSITIVE)
                        } else {
                            TextButton(
                                onClick = { viewModel.switchProfile(prof.id) },
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Выбрать") }
                        }
                    }
                )
            }
            item {
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { showNewProfile = true },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Новый профиль")
                }
            }
        }
    }

    if (showNewProfile) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewProfile = false },
            title = { Text("Новый профиль") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название профиля") },
                    singleLine = true,
                    shape = MBrowserTokens.ControlShape,
                )
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        viewModel.createProfile(name, "https://duckduckgo.com", ThemePreference.SYSTEM)
                        showNewProfile = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Создать") }
            },
            dismissButton = { TextButton(onClick = { showNewProfile = false }) { Text("Отмена") } }
        )
    }
}

@Composable
fun AppearanceSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val cust = state.customization
    var customAccentHex by remember(cust.accentColorHex) { mutableStateOf(cust.accentColorHex) }
    var accentError by remember { mutableStateOf<String?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SubheadTitle("Тема интерфейса")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemePreference.entries.forEach { t ->
                        FilterChip(
                            selected = cust.theme == t,
                            onClick = { viewModel.updateCustomization { copy(theme = t) } },
                            label = { Text(t.label) },
                        )
                    }
                }
            }

            item {
                SubheadTitle("Акцент интерфейса")
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DefaultData.accentPresets.forEach { preset ->
                        val selected = cust.accentColorHex.equals(preset.hex, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .heightIn(min = MBrowserTokens.TouchTarget)
                                .clip(MBrowserTokens.ControlShape)
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) c.accent else c.divider,
                                    shape = MBrowserTokens.ControlShape,
                                )
                                .clickable {
                                    accentError = null
                                    viewModel.updateCustomization { copy(accentColorHex = preset.hex) }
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = customAccentHex,
                        onValueChange = { customAccentHex = it; accentError = null },
                        label = { Text("Цвет HEX (#RRGGBB)") },
                        singleLine = true,
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val check = AccentContrastValidator.validateCustomAccent(customAccentHex, c.isDark)
                            if (check.valid) {
                                accentError = null
                                viewModel.updateCustomization { copy(accentColorHex = customAccentHex.trim()) }
                            } else {
                                accentError = check.errorMessage
                            }
                        },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Применить") }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Цвет текста и фон действия пересчитываются по контрасту WCAG 2.2 (≥ 4.5:1).",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                accentError?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    StatusBox(title = "Недостаточный контраст", detail = err, tone = SemanticTone.ERROR)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        accentError = null
                        val fallbackHex = if (c.isDark) "#A2DDD4" else "#155B5D"
                        viewModel.updateCustomization { copy(accentColorHex = fallbackHex) }
                    },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) { Text("Вернуть стандартный акцент") }
            }

            item {
                RuleListRow(
                    title = "Пример выбранного элемента",
                    detail = "Тема веб-страницы сайта настраивается отдельно",
                    leadingIcon = Icons.Outlined.CheckCircle,
                    active = true,
                    showBottomDivider = false,
                    trailing = { StatusPill("Активен", SemanticTone.POSITIVE) },
                )
            }
        }
    }
}

@Composable
fun SearchSettingsSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val cust = state.customization
    var showAddSearch by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SubheadTitle("Поиск в адресной строке") }
            items(cust.searchEngines, key = { "addr-${it.id}" }) { se ->
                RuleListRow(
                    title = se.name,
                    detail = se.urlTemplate,
                    leadingIcon = Icons.Outlined.Search,
                    active = cust.activeSearchEngineId == se.id,
                    onClick = { viewModel.updateCustomization { copy(activeSearchEngineId = se.id) } },
                )
            }

            item { SubheadTitle("Поиск на стартовой") }
            items(cust.searchEngines, key = { "home-${it.id}" }) { se ->
                RuleListRow(
                    title = se.name,
                    detail = if (se.isBuiltIn) "Встроенный" else se.urlTemplate,
                    leadingIcon = Icons.Outlined.TravelExplore,
                    active = cust.homeSearchEngineId == se.id,
                    onClick = { viewModel.updateCustomization { copy(homeSearchEngineId = se.id) } },
                    trailing = if (!se.isBuiltIn) {
                        {
                            IconButton(
                                onClick = { viewModel.deleteSearchEngine(se.id) },
                                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                            ) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Удалить", tint = c.inkSecondary)
                            }
                        }
                    } else null
                )
            }

            item {
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { showAddSearch = true },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Добавить поисковик")
                }
            }
        }
    }

    if (showAddSearch) {
        var name by remember { mutableStateOf("") }
        var urlTpl by remember { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showAddSearch = false },
            title = { Text("Добавить поисковик") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(
                        value = urlTpl,
                        onValueChange = { urlTpl = it; error = null },
                        label = { Text("Шаблон URL") },
                        placeholder = { Text("https://search.example/?q={query}") },
                        singleLine = true,
                        shape = MBrowserTokens.ControlShape,
                    )
                    Text("Вместо {query} или %s браузер вставит поисковый запрос.", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                    error?.let { StatusBox(title = it, tone = SemanticTone.ERROR) }
                }
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        val trimmed = urlTpl.trim()
                        if (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true) ||
                            (!trimmed.contains("{query}") && !trimmed.contains("%s"))
                        ) {
                            error = "Укажите URL с https:// или http:// и подстановкой {query}."
                        } else {
                            viewModel.addSearchEngine(name, trimmed)
                            showAddSearch = false
                        }
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Добавить") }
            },
            dismissButton = { TextButton(onClick = { showAddSearch = false }) { Text("Отмена") } }
        )
    }
}

@Composable
fun HomeSettingsSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val cust = state.customization
    var customBgHex by remember(cust.homeBackgroundColorHex) { mutableStateOf(cust.homeBackgroundColorHex) }

    val bgImagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.updateCustomization { copy(homeWallpaperPreset = "Своё изображение", homeConfigured = true) }
            viewModel.setHomeBackgroundImageFromUri(uri)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Live Preview matching prototype.js wallpaperPreview()
            item {
                val baseColor = when (cust.homeBackgroundType) {
                    HomeBackgroundType.CUSTOM_COLOR -> parseHexColor(cust.homeBackgroundColorHex, c.canvas)
                    else -> c.canvas
                }
                val bmp = remember(cust.homeBackgroundType, cust.homeWallpaperPreset, cust.homeBackgroundImagePath) {
                    if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE &&
                        cust.homeWallpaperPreset == "Своё изображение" &&
                        !cust.homeBackgroundImagePath.isNullOrBlank()
                    ) {
                        val f = File(cust.homeBackgroundImagePath)
                        if (f.exists()) BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() else null
                    } else null
                }
                val panelHidden = cust.homeTextPanelStyle == "Скрыта"
                val alpha = cust.homeTextPanelOpacity.coerceIn(82, 100) / 100f
                val panelBg = when (cust.homeTextPanelStyle) {
                    "Светлая" -> Color(0xFFF7F6F1).copy(alpha = alpha)
                    "Тёмная" -> Color(0xFF171917).copy(alpha = alpha)
                    "Скрыта" -> Color.Transparent
                    else -> c.canvas.copy(alpha = alpha)
                }
                val panelInk = when (cust.homeTextPanelStyle) {
                    "Светлая" -> Color(0xFF20251F)
                    "Тёмная" -> Color(0xFFF3F2E9)
                    else -> c.ink
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(MBrowserTokens.ControlShape)
                        .background(baseColor)
                        .border(1.dp, c.divider, MBrowserTokens.ControlShape),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Предпросмотр фона",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            BuiltInWallpaperCanvas(preset = cust.homeWallpaperPreset, isDark = c.isDark)
                        }
                        if (cust.homeBackgroundDimAlpha > 0f) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = cust.homeBackgroundDimAlpha.coerceIn(0f, 0.8f))))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .padding(16.dp)
                            .clip(MBrowserTokens.ControlShape)
                            .background(panelBg)
                            .let { if (!panelHidden) it.padding(horizontal = 14.dp, vertical = 10.dp) else it }
                    ) {
                        Text("Новая вкладка", style = MaterialTheme.typography.titleLarge, color = panelInk)
                    }
                }
            }

            item {
                SubheadTitle("Фон стартовой")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeBackgroundType.entries.forEach { bt ->
                        FilterChip(
                            selected = cust.homeBackgroundType == bt,
                            onClick = { viewModel.updateCustomization { copy(homeBackgroundType = bt, homeConfigured = true) } },
                            label = { Text(bt.label) },
                        )
                    }
                }
            }

            if (cust.homeBackgroundType == HomeBackgroundType.CUSTOM_COLOR) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = customBgHex,
                            onValueChange = { customBgHex = it },
                            label = { Text("Цвет фона HEX") },
                            singleLine = true,
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { viewModel.updateCustomization { copy(homeBackgroundColorHex = customBgHex, homeConfigured = true) } },
                            shape = MBrowserTokens.ControlShape,
                            modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                        ) { Text("Применить") }
                    }
                }
            }

            if (cust.homeBackgroundType == HomeBackgroundType.IMAGE_FILE) {
                item {
                    val presets = listOfNotNull("Берег", "Контуры", if (!cust.homeBackgroundImagePath.isNullOrBlank()) "Своё изображение" else null)
                    Text("Фоновый рисунок", style = MaterialTheme.typography.titleMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        presets.forEach { p ->
                            FilterChip(
                                selected = cust.homeWallpaperPreset == p,
                                onClick = { viewModel.updateCustomization { copy(homeWallpaperPreset = p, homeConfigured = true) } },
                                label = { Text(p) },
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { bgImagePicker.launch(arrayOf("image/*")) },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Выбрать свой рисунок") }
                    Spacer(Modifier.height(6.dp))
                    Text("Положение", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Сверху", "По центру", "Снизу").forEach { pos ->
                            FilterChip(
                                selected = cust.homeWallpaperPosition == pos,
                                onClick = { viewModel.updateCustomization { copy(homeWallpaperPosition = pos, homeConfigured = true) } },
                                label = { Text(pos) },
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Затемнение: ${(cust.homeBackgroundDimAlpha * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = cust.homeBackgroundDimAlpha,
                        onValueChange = { v -> viewModel.updateCustomization { copy(homeBackgroundDimAlpha = v, homeConfigured = true) } },
                        valueRange = 0f..0.80f,
                    )
                }
            }

            item {
                SubheadTitle("Подложка текста")
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Из темы", "Светлая", "Тёмная", "Скрыта").forEach { styleName ->
                        FilterChip(
                            selected = cust.homeTextPanelStyle == styleName,
                            onClick = { viewModel.updateCustomization { copy(homeTextPanelStyle = styleName, homeConfigured = true) } },
                            label = { Text(styleName) },
                        )
                    }
                }
                if (cust.homeTextPanelStyle != "Скрыта") {
                    Spacer(Modifier.height(6.dp))
                    Text("Непрозрачность плашки: ${cust.homeTextPanelOpacity}%", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = cust.homeTextPanelOpacity.toFloat(),
                        onValueChange = { v -> viewModel.updateCustomization { copy(homeTextPanelOpacity = v.toInt(), homeConfigured = true) } },
                        valueRange = 82f..100f,
                    )
                }
            }

            item {
                SubheadTitle("Разделы стартовой")
                MinimalToggleRow("Закреплённые сайты", checked = cust.showHomePinnedWidget) { v ->
                    viewModel.updateCustomization { copy(showHomePinnedWidget = v, homeConfigured = true) }
                }
                MinimalToggleRow("Продолжить чтение", checked = cust.showRecentOnNewTab) { v ->
                    viewModel.updateCustomization { copy(showRecentOnNewTab = v, homeConfigured = true) }
                }
                MinimalToggleRow("Часы и дата", checked = cust.showHomeClockWidget) { v ->
                    viewModel.updateCustomization { copy(showHomeClockWidget = v, homeConfigured = true) }
                }
                MinimalToggleRow("Статистика защиты", checked = cust.showShieldStatsOnNewTab) { v ->
                    viewModel.updateCustomization { copy(showShieldStatsOnNewTab = v, homeConfigured = true) }
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { viewModel.saveHomeSettings() },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Готово") }
                    OutlinedButton(
                        onClick = {
                            viewModel.markHomeConfigured()
                            viewModel.openNewTabHome()
                        },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Посмотреть стартовую") }
                }
            }
        }
    }
}

@Composable
fun TranslationSettingsSubScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val visible = !state.customization.translationBarHidden
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MinimalToggleRow(
                title = "Показывать плашку перевода",
                subtitle = "Оригинал, перевод и текущий язык на странице",
                checked = visible,
                onCheckedChange = { v -> viewModel.setTranslationBarVisible(v) },
            )
            Text(
                text = "Скрытие плашки сохраняет перевод на текущей странице. Вернуть её можно в любой момент здесь.",
                style = MaterialTheme.typography.bodySmall,
                color = MBrowserColors.inkSecondary,
            )
        }
    }
}

// Keep legacy wrapper so any unused references remain valid if needed
@Composable
fun ProfilesCustomizationScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) = SettingsHubScreen(state = state, viewModel = viewModel)
