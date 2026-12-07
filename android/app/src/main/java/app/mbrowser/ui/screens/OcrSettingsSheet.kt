@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.ocr.OcrEngineKind
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.Proxy

@Composable
internal fun OcrSettingsSheet(
    settings: OcrSettings,
    ocrManager: OcrEngineManager,
    proxy: Proxy,
    hasVisionFallback: Boolean,
    onUpdate: (OcrSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var refreshTick by remember { mutableIntStateOf(0) }
    val paddleStatus = remember(refreshTick) { ocrManager.store.paddleStatus() }
    val tesseractPacks = remember(refreshTick) { ocrManager.store.availableTesseractLanguages() }
    val installedTess = remember(refreshTick) { ocrManager.store.installedTesseractCodes() }

    var downloadLabel by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var paddlePackGroup by remember { mutableStateOf("cyrillic_latin") }
    var importRole by remember { mutableStateOf("custom") }

    var baseUrlInput by remember(settings.xiaomiBaseUrl) { mutableStateOf(settings.xiaomiBaseUrl) }
    var modelInput by remember(settings.xiaomiModel) { mutableStateOf(settings.xiaomiModel) }
    var apiKeyInput by remember(settings.xiaomiApiKey) { mutableStateOf(settings.xiaomiApiKey) }

    val fileImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val role = importRole
            ocrManager.store.importModelFile(uri, role)
                .onSuccess { file ->
                    ocrManager.clearCache()
                    refreshTick++
                    Toast.makeText(context, "Модель импортирована: ${file.name}", Toast.LENGTH_SHORT).show()
                }
                .onFailure { err ->
                    downloadError = err.message ?: "Ошибка импорта модели"
                }
        }
    }

    MBrowserBottomSheet(
        title = "Распознавание текста (OCR)",
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserPrimaryButton(
                    label = "Готово",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onUpdate(
                            settings.copy(
                                xiaomiBaseUrl = baseUrlInput.trim(),
                                xiaomiModel = modelInput.trim().ifBlank { "xiaomi-ocr-0" },
                                xiaomiApiKey = apiKeyInput.trim(),
                            )
                        )
                        onDismiss()
                    },
                )
            }
        },
    ) {
        val currentEngine = OcrEngineKind.fromWire(settings.preferredEngine)
        StatusBox(
            title = "Активный режим: ${currentEngine.label}",
            detail = "Сейчас готово: ${ocrManager.availabilitySummary(settings, hasVisionFallback)}",
            tone = SemanticTone.NEUTRAL,
        )

        if (downloadLabel != null) {
            val pct = (downloadProgress.coerceIn(0f, 1f) * 100).toInt()
            val cardShape = RoundedCornerShape(14.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(c.accentQuiet)
                    .border(1.dp, c.accent, cardShape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = downloadLabel.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = c.accent,
                    )
                }
                MBrowserProgressBar(
                    progress = if (downloadProgress > 0f) downloadProgress.coerceIn(0f, 1f) else null,
                    height = 7.dp,
                    color = c.accent,
                    trackColor = c.surface,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    MBrowserDangerButton(
                        label = "Остановить",
                        icon = MBrowserIcons.Stop,
                        onClick = {
                            downloadJob?.cancel()
                            downloadJob = null
                            downloadLabel = null
                        },
                    )
                }
            }
        }

        if (!downloadError.isNullOrBlank()) {
            StatusBox(
                title = "Ошибка загрузки модели",
                detail = downloadError!!,
                tone = SemanticTone.ERROR,
            )
        }

        SubheadTitle("Движок распознавания")
        MBrowserRuleList {
            OcrEngineKind.entries.forEachIndexed { idx, kind ->
                RuleListRow(
                    title = kind.label,
                    detail = kind.description,
                    active = currentEngine == kind,
                    showChevron = false,
                    showBottomDivider = idx < OcrEngineKind.entries.lastIndex,
                    leadingIcon = if (currentEngine == kind) MBrowserIcons.Check else MBrowserIcons.TextScan,
                    onClick = {
                        ocrManager.clearCache()
                        onUpdate(settings.copy(preferredEngine = kind.wire))
                    },
                )
            }
        }

        SubheadTitle("PaddleOCR (ONNX офлайн)")
        Text(
            text = "Локальное нейронное распознавание PP-OCRv5/v4: детектор + распознаватель.",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserSelectField(
            label = "Словарь и алфавит",
            options = listOf("Кириллица + Латиница", "Китайский / Японский + EN", "Только English"),
            selected = when (paddlePackGroup) {
                "cjk_en" -> "Китайский / Японский + EN"
                "english" -> "Только English"
                else -> "Кириллица + Латиница"
            },
            onSelect = { label ->
                paddlePackGroup = when (label) {
                    "Китайский / Японский + EN" -> "cjk_en"
                    "Только English" -> "english"
                    else -> "cyrillic_latin"
                }
            },
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = if (paddleStatus.ready) "Перекачать PaddleOCR" else "Скачать PaddleOCR",
                icon = MBrowserIcons.Download,
                enabled = downloadLabel == null,
                onClick = {
                    downloadError = null
                    downloadLabel = "Подготовка PaddleOCR..."
                    downloadProgress = 0.02f
                    downloadJob = scope.launch {
                        try {
                            ocrManager.store.downloadPaddleOcrPack(paddlePackGroup, proxy) { stage, prog ->
                                downloadLabel = stage
                                downloadProgress = prog
                            }.onSuccess {
                                downloadLabel = null
                                ocrManager.paddle.releaseSessions()
                                ocrManager.clearCache()
                                refreshTick++
                            }.onFailure { err ->
                                downloadLabel = null
                                downloadError = err.message ?: "Не удалось скачать PaddleOCR"
                            }
                        } catch (cancelled: CancellationException) {
                            downloadLabel = null
                            throw cancelled
                        } finally {
                            downloadJob = null
                        }
                    }
                },
            )
            if (paddleStatus.detInstalled || paddleStatus.recInstalled || paddleStatus.dictInstalled) {
                MBrowserDangerButton(
                    label = "Удалить",
                    enabled = downloadLabel == null,
                    onClick = {
                        ocrManager.paddle.releaseSessions()
                        ocrManager.store.clearPaddleModels()
                        ocrManager.clearCache()
                        refreshTick++
                    },
                )
            }
        }
        MBrowserActionsRow {
            MBrowserTextButton("Импорт det.onnx", onClick = {
                importRole = "paddle_det"
                fileImporter.launch(arrayOf("*/*"))
            })
            MBrowserTextButton("Импорт rec.onnx", onClick = {
                importRole = "paddle_rec"
                fileImporter.launch(arrayOf("*/*"))
            })
            MBrowserTextButton("Импорт dict.txt", onClick = {
                importRole = "paddle_dict"
                fileImporter.launch(arrayOf("*/*"))
            })
        }
        val detMark = if (paddleStatus.detInstalled) "✓" else "—"
        val recMark = if (paddleStatus.recInstalled) "✓" else "—"
        val dictMark = if (paddleStatus.dictInstalled) "✓" else "—"
        Text(
            text = "Файлы: det.onnx $detMark, rec.onnx $recMark, dict.txt $dictMark",
            style = MaterialTheme.typography.bodySmall,
            color = if (paddleStatus.ready) c.positive else c.inkSecondary,
        )

        HorizontalDivider(thickness = 1.dp, color = c.divider)
        SubheadTitle("Tesseract 5 (офлайн пакеты)")
        MBrowserRuleList {
            tesseractPacks.forEachIndexed { idx, pack ->
                val enabledLang = pack.code in settings.languages
                RuleListRow(
                    title = "${pack.label} (${pack.code})",
                    detail = if (pack.tesseractInstalled) {
                        if (enabledLang) "Установлен и активен" else "Установлен (${pack.approxSizeMb})"
                    } else {
                        "Не скачан · ~${pack.approxSizeMb}"
                    },
                    active = pack.tesseractInstalled && enabledLang,
                    showChevron = false,
                    showBottomDivider = idx < tesseractPacks.lastIndex,
                    leadingIcon = if (pack.tesseractInstalled && enabledLang) MBrowserIcons.Check else MBrowserIcons.Lang,
                    trailing = {
                        if (pack.tesseractInstalled) {
                            MBrowserTextButton(
                                label = "Удалить",
                                onClick = {
                                    ocrManager.store.deleteTesseractLanguage(pack.code)
                                    ocrManager.clearCache()
                                    refreshTick++
                                },
                            )
                        } else {
                            MBrowserTextButton(
                                label = "Скачать",
                                enabled = downloadLabel == null,
                                onClick = {
                                    downloadError = null
                                    downloadLabel = "Загрузка ${pack.label}..."
                                    downloadProgress = 0.05f
                                    downloadJob = scope.launch {
                                        try {
                                            ocrManager.store.downloadTesseractLanguage(pack.code, proxy) { p ->
                                                downloadProgress = p
                                            }.onSuccess {
                                                downloadLabel = null
                                                if (pack.code !in settings.languages) {
                                                    onUpdate(settings.copy(languages = settings.languages + pack.code))
                                                }
                                                ocrManager.clearCache()
                                                refreshTick++
                                            }.onFailure { err ->
                                                downloadLabel = null
                                                downloadError = err.message ?: "Ошибка загрузки"
                                            }
                                        } catch (cancelled: CancellationException) {
                                            downloadLabel = null
                                            throw cancelled
                                        } finally {
                                            downloadJob = null
                                        }
                                    }
                                },
                            )
                        }
                    },
                    onClick = {
                        if (pack.tesseractInstalled) {
                            val next = if (enabledLang) {
                                (settings.languages - pack.code).ifEmpty { listOf(pack.code) }
                            } else {
                                (settings.languages + pack.code).distinct()
                            }
                            ocrManager.clearCache()
                            onUpdate(settings.copy(languages = next))
                        }
                    },
                )
            }
        }
        val extraInstalled = installedTess.filter { code -> tesseractPacks.none { it.code == code } }
        if (extraInstalled.isNotEmpty()) {
            Text(
                text = "Пользовательские модели: ${extraInstalled.joinToString(", ")}",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
        MBrowserSecondaryButton(
            label = "Импортировать свой .traineddata",
            icon = MBrowserIcons.File,
            onClick = {
                importRole = "custom_${System.currentTimeMillis() % 10000}.traineddata"
                fileImporter.launch(arrayOf("*/*"))
            },
        )

        HorizontalDivider(thickness = 1.dp, color = c.divider)
        SubheadTitle("Xiaomi-OCR-0 (VLM парсер)")
        Text(
            text = "OpenAI-совместимый сервер (vLLM, SGLang, Ollama) для Xiaomi-OCR-0 с разбором таблиц OTSL и формул LaTeX.",
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserTextField(
            label = "URL API (v1)",
            value = baseUrlInput,
            onValueChange = { baseUrlInput = it },
            placeholder = "http://127.0.0.1:8000/v1",
        )
        MBrowserTextField(
            label = "ID модели",
            value = modelInput,
            onValueChange = { modelInput = it },
            placeholder = "xiaomi-ocr-0",
        )
        MBrowserTextField(
            label = "API-ключ (если требуется)",
            value = apiKeyInput,
            onValueChange = { apiKeyInput = it },
            placeholder = "Необязательно",
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = "Использовать активную Vision-модель ИИ как резерв",
                subtitle = if (hasVisionFallback) "Vision-модель ИИ доступна" else "Vision-модель в «Моделях ИИ» не найдена",
                checked = settings.allowVisionFallback,
                showBottomDivider = false,
                onCheckedChange = { onUpdate(settings.copy(allowVisionFallback = it)) },
            )
        }
    }
}
