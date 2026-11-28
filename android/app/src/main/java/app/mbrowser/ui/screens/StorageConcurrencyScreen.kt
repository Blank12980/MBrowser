package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.util.Locale

@Composable
fun StorageConcurrencyScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val cfg = state.concurrencySettings
    val totalMb = state.cacheTotalBytes / (1024.0 * 1024.0)
    var confirmClearCache by remember { mutableStateOf(false) }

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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Кэш сайтов", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        Text(String.format(Locale.US, "%.2f МБ", totalMb), style = MaterialTheme.typography.titleLarge, color = c.ink)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Лимит профиля", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                        Text("${cfg.maxCacheBudgetMb} МБ", style = MaterialTheme.typography.titleLarge, color = c.ink)
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { confirmClearCache = true },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Очистить кэш", color = c.error) }
                    OutlinedButton(
                        onClick = { viewModel.refreshCacheStats() },
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Обновить") }
                    TextButton(
                        onClick = { viewModel.resetConcurrencyToRecommended() },
                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                    ) { Text("Рекомендуемые") }
                }
            }

            item {
                SubheadTitle("Лимиты кэша")
                NumericParamFieldWithWarning(
                    label = "Общий лимит профиля (МБ)",
                    value = cfg.maxCacheBudgetMb,
                    recommendedLabel = "256 – 1024 МБ",
                    isOutOfRecommended = { it < 64 || it > 4096 },
                    riskWarning = "Менее 64 МБ приводит к частой перезагрузке изображений; более 4096 МБ занимает много места на диске.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(maxCacheBudgetMb = v) } },
                )
                Spacer(Modifier.height(8.dp))
                NumericParamFieldWithWarning(
                    label = "Лимит на один сайт (МБ)",
                    value = cfg.perSiteQuotaMb,
                    recommendedLabel = "32 – 128 МБ",
                    isOutOfRecommended = { it < 16 || it > cfg.maxCacheBudgetMb },
                    riskWarning = "Если лимит на сайт больше общего лимита или меньше 16 МБ, кэш сайтов вытесняется нестабильно.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(perSiteQuotaMb = v) } },
                )
            }

            item {
                SubheadTitle("Сжатие")
                MinimalToggleRow(
                    title = "Сжимать изображения",
                    subtitle = "Перед отправкой в ИИ, после генерации и при архивации",
                    checked = cfg.imageCompressionEnabled,
                    onCheckedChange = { v -> viewModel.updateConcurrency { copy(imageCompressionEnabled = v) } },
                )
                Spacer(Modifier.height(8.dp))
                Text("Формат сжатия", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("WebP", "JPEG").forEach { fmt ->
                        FilterChip(
                            selected = cfg.imageCompressionFormat == fmt,
                            onClick = { viewModel.updateConcurrency { copy(imageCompressionFormat = fmt) } },
                            label = { Text(fmt) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                NumericParamFieldWithWarning(
                    label = "Качество сжатия (%)",
                    value = cfg.webpQuality,
                    recommendedLabel = "65 – 85%",
                    isOutOfRecommended = { it < 55 || it > 90 },
                    riskWarning = "Ниже 55% ухудшается распознавание мелкого текста на схемах; выше 90% быстро растёт вес кэша.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(webpQuality = v) } },
                )
                Spacer(Modifier.height(8.dp))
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
                NumericParamFieldWithWarning(
                    label = "Параллельные запросы",
                    value = cfg.maxParallelAiRequests,
                    recommendedLabel = "2 – 8",
                    isOutOfRecommended = { it !in 2..8 },
                    riskWarning = "Более 8 параллельных запросов повышают риск HTTP 429, расхода батареи и перегрузки сети; 1 замедляет пакетный перевод.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(maxParallelAiRequests = v) } },
                )
                Spacer(Modifier.height(8.dp))
                NumericParamFieldWithWarning(
                    label = "Минимум символов в блоке",
                    value = cfg.textChunkMinChars,
                    recommendedLabel = "25 000",
                    isOutOfRecommended = { it < 15_000 || it > 35_000 || it > cfg.textChunkMaxChars },
                    riskWarning = if (cfg.textChunkMinChars > cfg.textChunkMaxChars) {
                        "Минимум превышает максимум — разбиение будет ограничено максимумом."
                    } else {
                        "Слишком мелкие блоки увеличивают число обращений и стоимость; слишком крупные повышают TTFT."
                    },
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(textChunkMinChars = v) } },
                )
                Spacer(Modifier.height(8.dp))
                NumericParamFieldWithWarning(
                    label = "Максимум символов в блоке",
                    value = cfg.textChunkMaxChars,
                    recommendedLabel = "25 000 – 30 000",
                    isOutOfRecommended = { it < 20_000 || it > 40_000 || it < cfg.textChunkMinChars },
                    riskWarning = "Выше 40 000 символов возможен обрыв ответа по max_tokens или таймауту; ниже 20 000 теряется контекст.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(textChunkMaxChars = v) } },
                )
                Spacer(Modifier.height(8.dp))
                NumericParamFieldWithWarning(
                    label = "Повторы при ошибке",
                    value = cfg.maxRetries,
                    recommendedLabel = "1 – 3",
                    isOutOfRecommended = { it > 4 },
                    riskWarning = "Более 4 повторов надолго удерживают очередь при недоступности провайдера.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(maxRetries = v) } },
                )
                Spacer(Modifier.height(8.dp))
                NumericParamFieldWithWarning(
                    label = "Авто-сон вкладок (мин)",
                    value = cfg.autoSleepTabsMinutes,
                    recommendedLabel = "5 – 30 мин",
                    isOutOfRecommended = { it < 2 || it > 120 },
                    riskWarning = "Менее 2 мин вкладки засыпают слишком рано; свыше 120 мин увеличивается расход RAM.",
                    onValueCommit = { v -> viewModel.updateConcurrency { copy(autoSleepTabsMinutes = v) } },
                )
                MinimalToggleRow(
                    title = "Подключать резервную модель",
                    checked = cfg.enableFallbackModel,
                    onCheckedChange = { v -> viewModel.updateConcurrency { copy(enableFallbackModel = v) } },
                )
                MinimalToggleRow(
                    title = "Использовать модель принятия решений",
                    checked = cfg.enableDecisionModelOptimization,
                    onCheckedChange = { v -> viewModel.updateConcurrency { copy(enableDecisionModelOptimization = v) } },
                )
            }

            item { SubheadTitle("Кэш сайтов (${state.siteStorageUsage.size})") }
            if (state.siteStorageUsage.isEmpty()) {
                item {
                    Text(
                        text = "Посайтовый кэш пуст.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
            } else {
                items(state.siteStorageUsage, key = { it.host }) { site ->
                    RuleListRow(
                        title = site.host,
                        detail = "${site.cacheBytes / 1024} КБ · элементов: ${site.entryCount}",
                        leadingIcon = Icons.Outlined.Public,
                        trailing = {
                            Row {
                                TextButton(
                                    onClick = { viewModel.clearSiteCacheAndData(site.host, false) },
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Кэш") }
                                TextButton(
                                    onClick = { viewModel.clearSiteCacheAndData(site.host, true) },
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Всё") }
                            }
                        }
                    )
                }
            }
        }
    }

    if (confirmClearCache) {
        AlertDialog(
            onDismissRequest = { confirmClearCache = false },
            title = { Text("Очистить кэш сайтов?") },
            text = {
                StatusBox(
                    title = String.format(Locale.US, "Кэш профиля · %.2f МБ", totalMb),
                    detail = "Локальный кэш страниц и переведённых изображений будет удалён.",
                    tone = SemanticTone.WARNING,
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.clearAllCache(); confirmClearCache = false },
                    colors = ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.canvas),
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Очистить кэш") }
            },
            dismissButton = { TextButton(onClick = { confirmClearCache = false }) { Text("Отмена") } }
        )
    }
}
