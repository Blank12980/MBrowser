@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.*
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
    val totalMb = state.cacheTotalBytes / (1024.0 * 1024.0)
    var confirmClearCache by remember { mutableStateOf(false) }

    var cacheLimitText by remember(cfg.maxCacheBudgetMb) { mutableStateOf(cfg.maxCacheBudgetMb.toString()) }
    var perSiteLimitText by remember(cfg.perSiteQuotaMb) { mutableStateOf(cfg.perSiteQuotaMb.toString()) }
    var cacheLimitError by remember { mutableStateOf<String?>(null) }

    var workersText by remember(cfg.maxParallelAiRequests) { mutableStateOf(cfg.maxParallelAiRequests.toString()) }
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
            item { SectionIntroHeader("Память и потоки") }

            item {
                MBrowserMetricGrid(
                    items = listOf(
                        "Кэш сайтов" to String.format(Locale("ru"), "%.1f МБ", totalMb),
                        "Лимит профиля" to "${cfg.maxCacheBudgetMb} МБ",
                    )
                )
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = "Очистить кэш",
                        onClick = { confirmClearCache = true },
                    )
                    MBrowserTextButton(
                        label = "Обновить",
                        onClick = { viewModel.refreshCacheStats() },
                    )
                }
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
                    errorText = cacheLimitError,
                )
                MBrowserActionsRow {
                    MBrowserPrimaryButton(
                        label = "Сохранить лимиты кэша",
                        onClick = {
                            val total = cacheLimitText.toIntOrNull()
                            val perSite = perSiteLimitText.toIntOrNull()
                            if (total == null || total <= 0 || perSite == null || perSite <= 0) {
                                cacheLimitError = "Укажите положительное целое число в МБ."
                            } else if (perSite > total) {
                                cacheLimitError = "Лимит на сайт должен быть не больше общего лимита профиля."
                            } else {
                                cacheLimitError = null
                                viewModel.updateConcurrency { copy(maxCacheBudgetMb = total, perSiteQuotaMb = perSite) }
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
                        detail = "${site.cacheBytes / 1024} КБ · элементов: ${site.entryCount}",
                        leadingIcon = MBrowserIcons.Globe,
                        showChevron = false,
                        trailing = {
                            Row {
                                MBrowserTextButton(
                                    label = "Кэш",
                                    onClick = { viewModel.clearSiteCacheAndData(site.host, false) },
                                )
                                MBrowserDangerButton(
                                    label = "Всё",
                                    onClick = { viewModel.clearSiteCacheAndData(site.host, true) },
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
                    title = "Сжимать изображения",
                    subtitle = "WebP или JPEG",
                    checked = cfg.imageCompressionEnabled,
                    onCheckedChange = { v -> viewModel.updateConcurrency { copy(imageCompressionEnabled = v) } },
                )
                Spacer(Modifier.height(10.dp))
                MBrowserSelectField(
                    label = "Формат",
                    options = listOf("WebP", "JPEG"),
                    selected = cfg.imageCompressionFormat,
                    onSelect = { fmt -> viewModel.updateConcurrency { copy(imageCompressionFormat = fmt) } },
                )
                Spacer(Modifier.height(10.dp))
                NumericParamFieldWithWarning(
                    label = "Качество сжатия (%)",
                    value = cfg.webpQuality,
                    recommendedLabel = "65 – 85%",
                    isOutOfRecommended = { it < 55 || it > 90 },
                    riskWarning = "Ниже 55% ухудшается распознавание мелкого текста на схемах; выше 90% быстро растёт вес кэша.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(webpQuality = v) } },
                )
                Spacer(Modifier.height(10.dp))
                NumericParamFieldWithWarning(
                    label = "Макс. сторона изображения (px)",
                    value = cfg.maxImageDimensionPx,
                    recommendedLabel = "1024 – 1600 px",
                    isOutOfRecommended = { it < 768 || it > 2048 },
                    riskWarning = "Ниже 768 px падает точность OCR; выше 2048 px возрастают затраты токенов Vision и памяти.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(maxImageDimensionPx = v) } },
                )
            }

            item {
                SubheadTitle("Обработка ИИ")
                val parsedWorkers = workersText.toIntOrNull()
                val workersWarning = when {
                    parsedWorkers == null || parsedWorkers <= 0 -> "Введите положительное целое число."
                    parsedWorkers > 8 -> "Выше рекомендованного диапазона. Одновременные запросы могут расходовать больше памяти и заряда, увеличить нагрев и чаще упираться в ограничения провайдера."
                    parsedWorkers < 2 -> "Ниже рекомендованного диапазона. Перевод длинных страниц и обработка очереди займут больше времени."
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
                    text = "Рекомендуется 2–8 параллельных запросов.",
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
                            val w = workersText.toIntOrNull()
                            val minC = chunkMinText.toIntOrNull()
                            val maxC = chunkMaxText.toIntOrNull()
                            if (w == null || w <= 0 || minC == null || minC <= 0 || maxC == null || maxC <= 0) {
                                chunkError = "Все значения должны быть положительными целыми числами."
                            } else if (minC > maxC) {
                                chunkError = "Минимум должен быть меньше максимума или равен ему."
                            } else {
                                chunkError = null
                                viewModel.updateConcurrency {
                                    copy(maxParallelAiRequests = w, textChunkMinChars = minC, textChunkMaxChars = maxC)
                                }
                            }
                        },
                    )
                }

                HorizontalDivider(thickness = 1.dp, color = c.divider)
                MBrowserToggleRow(
                    title = "Подключать резервную модель",
                    checked = cfg.enableFallbackModel,
                    onCheckedChange = { v -> viewModel.updateConcurrency { copy(enableFallbackModel = v) } },
                )
                MBrowserToggleRow(
                    title = "Использовать модель принятия решений",
                    checked = cfg.enableDecisionModelOptimization,
                    onCheckedChange = { v -> viewModel.updateConcurrency { copy(enableDecisionModelOptimization = v) } },
                )
                MBrowserActionsRow {
                    MBrowserTextButton(
                        label = "Сбросить пределы",
                        onClick = { viewModel.resetConcurrencyToRecommended() },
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
                    onClick = { viewModel.clearAllCache(); confirmClearCache = false },
                )
                MBrowserTextButton(label = "Отмена", onClick = { confirmClearCache = false })
            }
        }
    }
}
