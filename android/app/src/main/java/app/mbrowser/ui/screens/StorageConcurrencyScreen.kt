@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserMetricGrid
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.NumericParamFieldWithWarning
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SectionIntroHeader
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.util.Locale

@Composable
fun StorageConcurrencyScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onBack: () -> Unit,
) {
    val c = MBrowserColors
    val cfg = state.concurrencySettings
    val storage = state.deviceStorageBreakdown
    val totalMb = state.cacheTotalBytes / (1024.0 * 1024.0)
    var confirmClearCache by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.diagnostics.refreshDeviceStorageBreakdown()
        viewModel.diagnostics.refreshCacheStats()
    }

    var cacheLimitText by remember(cfg.maxCacheBudgetMb) { mutableStateOf(cfg.maxCacheBudgetMb.toString()) }
    var perSiteLimitText by remember(cfg.perSiteQuotaMb) { mutableStateOf(cfg.perSiteQuotaMb.toString()) }
    var ttlHoursText by remember(cfg.cacheTtlHours) { mutableStateOf(cfg.cacheTtlHours.toString()) }
    var autoSleepMinutesText by remember(cfg.autoSleepTabsMinutes) { mutableStateOf(cfg.autoSleepTabsMinutes.toString()) }
    var cacheLimitError by remember { mutableStateOf<String?>(null) }
    var dohText by remember(cfg.browserDohResolver) { mutableStateOf(cfg.browserDohResolver) }
    var dohError by remember { mutableStateOf(false) }

    var workersText by remember(cfg.maxParallelAiRequests) { mutableStateOf(cfg.maxParallelAiRequests.toString()) }
    var maxRetriesText by remember(cfg.maxRetries) { mutableStateOf(cfg.maxRetries.toString()) }
    var chunkMinText by remember(cfg.textChunkMinChars) { mutableStateOf(cfg.textChunkMinChars.toString()) }
    var chunkMaxText by remember(cfg.textChunkMaxChars) { mutableStateOf(cfg.textChunkMaxChars.toString()) }
    var chunkError by remember { mutableStateOf<String?>(null) }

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
                    title = "Лимиты и потоки",
                    lead = "Пределы кэша, сжатие и параллельные запросы",
                )
            }

            item {
                MBrowserMetricGrid(
                    items = listOf(
                        "Кэш сайтов" to String.format(Locale("ru"), "%.1f МБ", totalMb),
                        "Лимит профиля" to "${cfg.maxCacheBudgetMb} МБ",
                        "Свободно на устройстве" to formatFileSizeRu(storage.deviceFreeBytes),
                        "Всего на устройстве" to formatFileSizeRu(storage.deviceTotalBytes),
                    )
                )
                Spacer(Modifier.height(8.dp))
                SubheadTitle("Хранилище браузера и устройства")
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                RuleListRow(
                    title = "Кэш Rust",
                    detail = formatFileSizeRu(storage.rustCacheBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = "Данные GeckoView",
                    detail = formatFileSizeRu(storage.geckoBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = "Оффлайн-архивы",
                    detail = formatFileSizeRu(storage.archivesBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = "Загрузки",
                    detail = formatFileSizeRu(storage.downloadsBytes),
                    showChevron = false,
                )
                RuleListRow(
                    title = "OCR-модели",
                    detail = formatFileSizeRu(storage.ocrModelsBytes),
                    showChevron = false,
                )
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = "Очистить кэш",
                        onClick = { confirmClearCache = true },
                    )
                    MBrowserTextButton(
                        label = "Обновить",
                        onClick = {
                            viewModel.diagnostics.refreshCacheStats()
                            viewModel.diagnostics.refreshDeviceStorageBreakdown()
                        },
                    )
                }
            }

            item {
                SubheadTitle("Скачивание файлов и моделей")
                MBrowserSelectField(
                    label = "Параллельные соединения на файл",
                    options = listOf("1", "2", "4"),
                    selected = cfg.downloadConnections.toString(),
                    onSelect = { choice -> viewModel.privacy.updateConcurrency { copy(downloadConnections = choice.toInt()) } },
                )
                MBrowserToggleRow(
                    title = "Модели только по нетарифицируемой сети",
                    subtitle = "Для локальных моделей, которые скачивает MBrowser",
                    checked = cfg.modelDownloadsUnmeteredOnly,
                    onCheckedChange = { value -> viewModel.privacy.updateConcurrency { copy(modelDownloadsUnmeteredOnly = value) } },
                )
                MBrowserToggleRow(
                    title = "Загружать по Wi-Fi и мобильной сети",
                    subtitle = "Эксперимент для крупных HTTPS-файлов. Расходует мобильный трафик",
                    checked = cfg.downloadOverWifiAndMobile,
                    onCheckedChange = { value -> viewModel.privacy.updateConcurrency { copy(downloadOverWifiAndMobile = value) } },
                )
            }

            item {
                SubheadTitle("Сеть браузера")
                MBrowserToggleRow(
                    title = "HTTP/3",
                    subtitle = "Эксперимент для прямых соединений",
                    checked = cfg.browserHttp3Experiment,
                    onCheckedChange = { value -> viewModel.privacy.updateConcurrency { copy(browserHttp3Experiment = value) } },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = "HTTPS-адрес DNS-сервера (DoH)",
                    value = dohText,
                    onValueChange = { dohText = it; dohError = false },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                if (dohError) Text("Укажите действительный HTTPS-адрес", color = c.error)
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = "Сохранить DNS",
                        onClick = { dohError = !viewModel.privacy.updateBrowserDohResolver(dohText) },
                    )
                }
                Text(
                    "Пустой адрес использует обычный DNS. Прокси, VPN и вкладки инкогнито приостанавливают обе настройки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }

            item {
                SubheadTitle("Лимиты кэша")
                MBrowserTextField(
                    label = "Общий лимит профиля, МБ",
                    value = cacheLimitText,
                    onValueChange = { cacheLimitText = it.filter(Char::isDigit); cacheLimitError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = "Лимит на один сайт, МБ",
                    value = perSiteLimitText,
                    onValueChange = { perSiteLimitText = it.filter(Char::isDigit); cacheLimitError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) {
                        MBrowserTextField(
                            label = "Срок кэша (часы)",
                            value = ttlHoursText,
                            onValueChange = { ttlHoursText = it.filter(Char::isDigit); cacheLimitError = null },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                    Box(Modifier.weight(1f)) {
                        MBrowserTextField(
                            label = "Сон вкладок (мин)",
                            value = autoSleepMinutesText,
                            onValueChange = { autoSleepMinutesText = it.filter(Char::isDigit); cacheLimitError = null },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }
                }
                cacheLimitError?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.error,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Сохранить лимиты кэша",
                        onClick = {
                            val total = cacheLimitText.toIntOrNull()?.takeIf { it > 0 }
                            val perSite = perSiteLimitText.toIntOrNull()?.takeIf { it > 0 }
                            val ttl = ttlHoursText.toIntOrNull()?.takeIf { it > 0 }
                            val sleepMins = autoSleepMinutesText.toIntOrNull()?.takeIf { it >= 0 }
                            when {
                                total == null || perSite == null ->
                                    cacheLimitError = "Укажите корректные числа (лимиты и срок кэша > 0, сон вкладок >= 0)."
                                ttl == null || sleepMins == null ->
                                    cacheLimitError = "Укажите корректные числа (лимиты и срок кэша > 0, сон вкладок >= 0)."
                                perSite > total ->
                                    cacheLimitError = "Лимит на сайт должен быть не больше общего лимита профиля."
                                else -> {
                                    cacheLimitError = null
                                    viewModel.privacy.updateConcurrency {
                                        copy(
                                            maxCacheBudgetMb = total,
                                            perSiteQuotaMb = perSite,
                                            cacheTtlHours = ttl,
                                            autoSleepTabsMinutes = sleepMins,
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
            }

            item { SubheadTitle("Кэш сайтов") }
            if (state.siteStorageUsage.isEmpty()) {
                item {
                    Text(
                        text = "Посайтовый кэш пуст.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
            } else {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                items(state.siteStorageUsage, key = { it.host }) { site ->
                    RuleListRow(
                        title = site.host,
                        detail = "${formatFileSizeRu(site.cacheBytes)} · элементов: ${site.entryCount}",
                        leadingIcon = MBrowserIcons.Globe,
                        showChevron = false,
                        trailing = {
                            Row {
                                MBrowserTextButton(
                                    label = "Кэш",
                                    onClick = {
                                        viewModel.diagnostics.clearSiteCacheAndData(site.host, clearSiteData = false, clearCache = true)
                                    },
                                )
                                MBrowserTextButton(
                                    label = "Данные",
                                    onClick = {
                                        viewModel.diagnostics.clearSiteCacheAndData(site.host, clearSiteData = true, clearCache = false)
                                    },
                                )
                                MBrowserDangerButton(
                                    label = "Всё",
                                    onClick = {
                                        viewModel.diagnostics.clearSiteCacheAndData(site.host, clearSiteData = true, clearCache = true)
                                    },
                                )
                            }
                        }
                    )
                }
            }

            item {
                SubheadTitle("Сжатие")
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                MBrowserToggleRow(
                    title = "Кэшировать фото сайтов по умолчанию",
                    subtitle = "Сжатый локальный кэш изображений",
                    checked = state.customization.cacheSiteImagesByDefault,
                    onCheckedChange = { v -> viewModel.profiles.updateCustomization { copy(cacheSiteImagesByDefault = v) } },
                )
                MBrowserToggleRow(
                    title = "Сжимать изображения",
                    subtitle = "WebP, JPEG или PNG",
                    checked = cfg.imageCompressionEnabled,
                    onCheckedChange = { v -> viewModel.privacy.updateConcurrency { copy(imageCompressionEnabled = v) } },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserSelectField(
                    label = "Формат",
                    options = listOf("WebP", "JPEG", "PNG"),
                    selected = cfg.imageCompressionFormat,
                    onSelect = { fmt -> viewModel.privacy.updateConcurrency { copy(imageCompressionFormat = fmt) } },
                )
                Spacer(Modifier.height(10.dp))
                NumericParamFieldWithWarning(
                    label = "Качество сжатия (%)",
                    value = cfg.webpQuality,
                    recommendedLabel = "65 – 85%",
                    isOutOfRecommended = { it < 55 || it > 90 },
                    riskWarning = "Ниже 55% ухудшается распознавание мелкого текста на схемах; выше 90% быстро растёт вес кэша.",
                    onValueCommit = { v -> viewModel.privacy.updateConcurrency { copy(webpQuality = v) } },
                )
                Spacer(Modifier.height(10.dp))
                NumericParamFieldWithWarning(
                    label = "Макс. сторона изображения (px)",
                    value = cfg.maxImageDimensionPx,
                    recommendedLabel = "1024 – 1600 px",
                    isOutOfRecommended = { it < 768 || it > 2048 },
                    riskWarning = "Ниже 768 px падает точность OCR; выше 2048 px возрастают затраты токенов Vision и памяти.",
                    onValueCommit = { v -> viewModel.privacy.updateConcurrency { copy(maxImageDimensionPx = v) } },
                )
            }

            item {
                SubheadTitle("Обработка ИИ")
                val parsedWorkers = workersText.toIntOrNull()
                val workersWarning = when {
                    parsedWorkers == null || parsedWorkers <= 0 -> "Введите положительное целое число."
                    parsedWorkers > 16 -> "Выше рекомендованного диапазона. Одновременные запросы " +
                        "могут расходовать больше памяти и заряда, увеличить нагрев и чаще упираться в ограничения."
                    parsedWorkers < 2 -> "Ниже рекомендованного диапазона. " +
                        "Перевод длинных страниц и обработка очереди займут больше времени."
                    else -> null
                }

                MBrowserTextField(
                    label = "Параллельные запросы",
                    value = workersText,
                    onValueChange = { workersText = it.filter(Char::isDigit) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Рекомендуется 2–16 параллельных запросов (для Гибрида оптимально 8–16).",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                if (workersWarning != null) {
                    Spacer(Modifier.height(8.dp))
                    StatusBox(
                        title = "Вне рекомендуемого диапазона",
                        detail = workersWarning,
                        tone = SemanticTone.WARNING,
                    )
                }

                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = "Макс. повторов при ошибке (0–5)",
                    value = maxRetriesText,
                    onValueChange = { maxRetriesText = it.filter(Char::isDigit); chunkError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = "Минимум символов в блоке",
                    value = chunkMinText,
                    onValueChange = { chunkMinText = it.filter(Char::isDigit); chunkError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(10.dp))
                MBrowserTextField(
                    label = "Максимум символов в блоке",
                    value = chunkMaxText,
                    onValueChange = { chunkMaxText = it.filter(Char::isDigit); chunkError = null },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    errorText = chunkError,
                )

                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Сохранить настройки ИИ",
                        onClick = {
                            val w = workersText.toIntOrNull()?.takeIf { it > 0 }
                            val retries = maxRetriesText.toIntOrNull()?.takeIf { it in 0..5 }
                            val minC = chunkMinText.toIntOrNull()?.takeIf { it > 0 }
                            val maxC = chunkMaxText.toIntOrNull()?.takeIf { it > 0 }
                            when {
                                w == null || retries == null -> chunkError = "Потоки и блоки > 0, повторов от 0 до 5."
                                minC == null || maxC == null -> chunkError = "Потоки и блоки > 0, повторов от 0 до 5."
                                minC > maxC -> chunkError = "Минимум должен быть меньше максимума или равен ему."
                                else -> {
                                    chunkError = null
                                    viewModel.privacy.updateConcurrency {
                                        copy(
                                            maxParallelAiRequests = w,
                                            maxRetries = retries,
                                            textChunkMinChars = minC,
                                            textChunkMaxChars = maxC,
                                        )
                                    }
                                }
                            }
                        },
                    )
                }

                HorizontalDivider(thickness = 1.dp, color = c.divider)
                MBrowserToggleRow(
                    title = "Подключать резервную модель",
                    checked = cfg.enableFallbackModel,
                    onCheckedChange = { v -> viewModel.privacy.updateConcurrency { copy(enableFallbackModel = v) } },
                )
                MBrowserToggleRow(
                    title = "Использовать модель принятия решений",
                    checked = cfg.enableDecisionModelOptimization,
                    onCheckedChange = { v -> viewModel.privacy.updateConcurrency { copy(enableDecisionModelOptimization = v) } },
                )
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = "Сбросить пределы",
                        onClick = { viewModel.privacy.resetConcurrencyToRecommended() },
                    )
                }
            }
        }
    }

    if (confirmClearCache) {
        MBrowserBottomSheet(
            title = "Очистка кэша",
            onDismiss = { confirmClearCache = false },
        ) {
            StatusBox(
                title = "Очистить кэш сайтов?",
                detail = String.format(Locale("ru"), "Кэш профиля · %.1f МБ", totalMb),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserDangerButton(
                    label = "Очистить кэш",
                    onClick = { viewModel.diagnostics.clearAllCache(); confirmClearCache = false },
                )
                MBrowserTextButton(label = "Отмена", onClick = { confirmClearCache = false })
            }
        }
    }
}
