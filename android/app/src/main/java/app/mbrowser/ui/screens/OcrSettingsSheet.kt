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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.OcrSettings
import app.mbrowser.engine.appStr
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

@Composable
internal fun OcrSettingsSheet(
    settings: OcrSettings,
    ocrManager: OcrEngineManager,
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
                    Toast.makeText(
                        context,
                        appStr(R.string.ocr_model_imported, "Model imported: %1\$s", file.name),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                .onFailure { err ->
                    downloadError = err.message ?: appStr(R.string.ocr_model_import_err, "Failed to import model")
                }
        }
    }

    MBrowserBottomSheet(
        title = stringResource(R.string.ocr_sheet_title),
        onDismiss = onDismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_done),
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
            title = stringResource(R.string.ocr_active_mode, currentEngine.label),
            detail = stringResource(
                R.string.ocr_ready_summary,
                ocrManager.availabilitySummary(settings, hasVisionFallback),
            ),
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
                        label = stringResource(R.string.common_stop),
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
                title = stringResource(R.string.ocr_download_err_title),
                detail = downloadError!!,
                tone = SemanticTone.ERROR,
            )
        }

        SubheadTitle(stringResource(R.string.ocr_engine_section))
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

        SubheadTitle(stringResource(R.string.ocr_paddle_title))
        Text(
            text = stringResource(R.string.ocr_paddle_sub),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        val dictOptions = listOf(
            "cyrillic_latin" to stringResource(R.string.ocr_dict_cyr_lat),
            "cjk_en" to stringResource(R.string.ocr_dict_cjk_en),
            "english" to stringResource(R.string.ocr_dict_en),
        )
        MBrowserSelectField(
            label = stringResource(R.string.ocr_dict_section),
            options = dictOptions.map { it.first },
            selected = paddlePackGroup,
            optionLabel = { code -> dictOptions.firstOrNull { it.first == code }?.second ?: code },
            onSelect = { paddlePackGroup = it },
        )
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(
                    if (paddleStatus.ready) R.string.ocr_paddle_redownload else R.string.ocr_paddle_download,
                ),
                icon = MBrowserIcons.Download,
                enabled = downloadLabel == null,
                onClick = {
                    downloadError = null
                    downloadLabel = appStr(R.string.ocr_paddle_preparing, "Preparing PaddleOCR...")
                    downloadProgress = 0.02f
                    downloadJob = scope.launch {
                        try {
                            ocrManager.store.downloadPaddleOcrPack(paddlePackGroup) { stage, prog ->
                                downloadLabel = stage
                                downloadProgress = prog
                            }.onSuccess {
                                downloadLabel = null
                                ocrManager.paddle.releaseSessions()
                                ocrManager.clearCache()
                                refreshTick++
                            }.onFailure { err ->
                                downloadLabel = null
                                downloadError = err.message ?: appStr(
                                    R.string.ocr_paddle_failed,
                                    "Failed to download PaddleOCR",
                                )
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
                    label = stringResource(R.string.common_delete),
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
            MBrowserTextButton(stringResource(R.string.ocr_import_det), onClick = {
                importRole = "paddle_det"
                fileImporter.launch(arrayOf("*/*"))
            })
            MBrowserTextButton(stringResource(R.string.ocr_import_rec), onClick = {
                importRole = "paddle_rec"
                fileImporter.launch(arrayOf("*/*"))
            })
            MBrowserTextButton(stringResource(R.string.ocr_import_dict), onClick = {
                importRole = "paddle_dict"
                fileImporter.launch(arrayOf("*/*"))
            })
        }
        val detMark = if (paddleStatus.detInstalled) "✓" else "—"
        val recMark = if (paddleStatus.recInstalled) "✓" else "—"
        val dictMark = if (paddleStatus.dictInstalled) "✓" else "—"
        Text(
            text = stringResource(R.string.ocr_paddle_files_line, detMark, recMark, dictMark),
            style = MaterialTheme.typography.bodySmall,
            color = if (paddleStatus.ready) c.positive else c.inkSecondary,
        )

        HorizontalDivider(thickness = 1.dp, color = c.divider)
        SubheadTitle(stringResource(R.string.ocr_tess_section))
        MBrowserRuleList {
            tesseractPacks.forEachIndexed { idx, pack ->
                val enabledLang = pack.code in settings.languages
                RuleListRow(
                    title = "${pack.label} (${pack.code})",
                    detail = if (pack.tesseractInstalled) {
                        if (enabledLang) {
                            stringResource(R.string.ocr_tess_installed_active)
                        } else {
                            stringResource(R.string.ocr_tess_installed_size, pack.approxSizeMb)
                        }
                    } else {
                        stringResource(R.string.ocr_tess_not_downloaded, pack.approxSizeMb)
                    },
                    active = pack.tesseractInstalled && enabledLang,
                    showChevron = false,
                    showBottomDivider = idx < tesseractPacks.lastIndex,
                    leadingIcon = if (pack.tesseractInstalled && enabledLang) MBrowserIcons.Check else MBrowserIcons.Lang,
                    trailing = {
                        if (pack.tesseractInstalled) {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_delete),
                                onClick = {
                                    ocrManager.store.deleteTesseractLanguage(pack.code)
                                    ocrManager.clearCache()
                                    refreshTick++
                                },
                            )
                        } else {
                            MBrowserTextButton(
                                label = stringResource(R.string.common_download),
                                enabled = downloadLabel == null,
                                onClick = {
                                    downloadError = null
                                    downloadLabel = appStr(
                                        R.string.ocr_downloading_pack,
                                        "Downloading %1\$s...",
                                        pack.label,
                                    )
                                    downloadProgress = 0.05f
                                    downloadJob = scope.launch {
                                        try {
                                            ocrManager.store.downloadTesseractLanguage(pack.code) { p ->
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
                                                downloadError = err.message ?: appStr(
                                                    R.string.ocr_download_failed_title,
                                                    "Download failed",
                                                )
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
                text = stringResource(R.string.ocr_custom_models_line, extraInstalled.joinToString(", ")),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
        MBrowserSecondaryButton(
            label = stringResource(R.string.ocr_import_traineddata),
            icon = MBrowserIcons.File,
            onClick = {
                importRole = "custom_${System.currentTimeMillis() % 10000}.traineddata"
                fileImporter.launch(arrayOf("*/*"))
            },
        )

        HorizontalDivider(thickness = 1.dp, color = c.divider)
        SubheadTitle(stringResource(R.string.ocr_xiaomi_title))
        Text(
            text = stringResource(R.string.ocr_xiaomi_sub),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserTextField(
            label = "API URL (v1)",
            value = baseUrlInput,
            onValueChange = { baseUrlInput = it },
            placeholder = "http://127.0.0.1:8000/v1",
        )
        MBrowserTextField(
            label = stringResource(R.string.ai_model_id_label),
            value = modelInput,
            onValueChange = { modelInput = it },
            placeholder = "xiaomi-ocr-0",
        )
        MBrowserTextField(
            label = stringResource(R.string.ocr_api_key_if_needed),
            value = apiKeyInput,
            onValueChange = { apiKeyInput = it },
            placeholder = stringResource(R.string.ocr_optional_hint),
        )
        MBrowserRuleList {
            MBrowserToggleRow(
                title = stringResource(R.string.ocr_use_vision_fallback),
                subtitle = stringResource(
                    if (hasVisionFallback) R.string.ocr_vision_available else R.string.ocr_vision_missing,
                ),
                checked = settings.allowVisionFallback,
                showBottomDivider = false,
                onCheckedChange = { onUpdate(settings.copy(allowVisionFallback = it)) },
            )
        }
    }
}
