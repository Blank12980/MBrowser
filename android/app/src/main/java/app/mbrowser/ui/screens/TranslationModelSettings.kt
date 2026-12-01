package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.mbrowser.BuildConfig
import app.mbrowser.engine.translation.MlKitTranslation
import app.mbrowser.engine.translation.TranslationEngineKind
import app.mbrowser.engine.translation.TranslationContentProfile
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.ComicSoundEffects
import app.mbrowser.engine.translation.TranslationModelPackage
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.viewmodel.MBrowserViewModel
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale

@Composable
internal fun TranslationModelSettings(settings: TranslationSettings, viewModel: MBrowserViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = viewModel.translationModels
    val packages = remember(store) { store.packages }
    var activeOperation by remember { mutableStateOf<String?>(null) }
    var operationJob by remember { mutableStateOf<Job?>(null) }
    var importModel by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var installed by remember { mutableStateOf(emptySet<String>()) }
    var languages by remember { mutableStateOf(emptySet<String>()) }
    var filter by remember { mutableStateOf("") }
    var showCatalog by remember { mutableStateOf(false) }
    var showLanguages by remember { mutableStateOf(false) }

    suspend fun refresh() {
        installed = withContext(Dispatchers.IO) { packages.filter(store::installed).mapTo(mutableSetOf()) { it.id } }
        languages = MlKitTranslation.installedLanguages()
    }

    fun runOperation(id: String, action: suspend () -> Unit) {
        if (operationJob != null) return
        activeOperation = id
        progress = 0f
        operationJob = scope.launch {
            try {
                action()
                refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                viewModel.notifyStatus(failure.message ?: "Не удалось изменить пакет модели")
            } finally {
                operationJob = null
                activeOperation = null
            }
        }
    }

    LaunchedEffect(store) {
        try {
            refresh()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            languages = emptySet()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = importModel
        importModel = null
        if (uri != null && id != null) runOperation(id) {
            withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openInputStream(uri)) { "Не удалось открыть архив модели" }.use {
                    store.importZip(id, it) { progress = it }
                }
            }
        }
    }

    val engines = TranslationEngineKind.entries.filter { BuildConfig.DEBUG || it != TranslationEngineKind.NLLB }
    TranslationChoice("Профиль контента", settings.contentProfile, TranslationContentProfile.entries, { it.label }) {
        viewModel.updateTranslationSettings(settings.withProfile(it))
    }
    TranslationChoice("Текст", settings.nativeEngine, engines, { it.label }) {
        viewModel.updateTranslationSettings(settings.copy(nativeEngine = it))
    }
    TranslationChoice("Текст на изображениях", settings.imageEngine, engines, { it.label }) {
        viewModel.updateTranslationSettings(settings.copy(imageEngine = it))
    }
    val sourceLanguages = listOf("") + TranslateLanguage.getAllLanguages().sorted()
    val languageLabel: (String) -> String = { code ->
        if (code.isEmpty()) "Авто" else Locale.forLanguageTag(code).getDisplayLanguage(Locale.forLanguageTag("ru"))
    }
    TranslationChoice("Исходный язык", settings.sourceLanguage, sourceLanguages, languageLabel) {
        viewModel.updateTranslationSettings(settings.copy(sourceLanguage = it))
    }
    if (TranslationEngineKind.NLLB in listOf(settings.nativeEngine, settings.imageEngine)) {
        var code by remember(settings.sourceLanguage) { mutableStateOf(settings.sourceLanguage) }
        OutlinedTextField(code, { code = it }, label = { Text("Код языка NLLB, например srp_Cyrl") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        if (code.trim() != settings.sourceLanguage) {
            MBrowserTextButton("Сохранить исходный язык", onClick = {
                viewModel.updateTranslationSettings(settings.copy(sourceLanguage = code.trim()))
            })
        }
    }
    TranslationChoice("Распознавание", settings.ocr, TranslationOcr.entries, { it.label }) {
        viewModel.updateTranslationSettings(settings.copy(ocr = it))
    }
    if (settings.ocr == TranslationOcr.TESSERACT) {
        MBrowserTextButton("Языки Tesseract", onClick = viewModel::openOcrSettings)
    }
    if (settings.ocr != TranslationOcr.PADDLE_VL) {
        MBrowserToggleRow(
            title = "Детектор текста и облачков",
            subtitle = "Размечает границы реплик и текст вне облачков",
            checked = settings.comicDetector,
            onCheckedChange = { viewModel.updateTranslationSettings(settings.copy(comicDetector = it)) },
        )
    }
    if (settings.comicDetector) {
        TranslationChoice("Звуковые эффекты", settings.comicSoundEffects, ComicSoundEffects.entries, { it.label }) {
            viewModel.updateTranslationSettings(settings.copy(comicSoundEffects = it))
        }
    }
    if (settings.ocr == TranslationOcr.PADDLE_VL) {
        var endpoint by remember(settings.paddleVlEndpoint) { mutableStateOf(settings.paddleVlEndpoint) }
        OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Сервер PaddleOCR-VL") }, singleLine = true)
        if (endpoint != settings.paddleVlEndpoint) {
            MBrowserTextButton("Сохранить адрес", onClick = {
                viewModel.updateTranslationSettings(settings.copy(paddleVlEndpoint = endpoint.trim()))
            })
        }
    }
    TranslationChoice("Восстановление фона", settings.retouch, TranslationRetouch.entries, { it.label }) {
        viewModel.updateTranslationSettings(settings.copy(retouch = it))
    }
    TranslationChoice("Отрисовка на веб-странице", settings.composition, TranslationComposition.entries, { it.label }) {
        viewModel.updateTranslationSettings(settings.copy(composition = it))
    }
    TranslationChoice("Блоков в батче", settings.batchItems, listOf(0, 8, 16, 32), {
        if (it == 0) "Авто" else it.toString()
    }) {
        viewModel.updateTranslationSettings(settings.copy(batchItems = it))
    }
    MBrowserToggleRow(
        title = "Только офлайн",
        subtitle = "Используются установленные языковые пакеты",
        checked = settings.offlineOnly,
        onCheckedChange = { viewModel.updateTranslationSettings(settings.copy(offlineOnly = it)) },
    )
    if (TranslationEngineKind.LLM in listOf(settings.nativeEngine, settings.imageEngine)) {
        var testingApi by remember { mutableStateOf(false) }
        MBrowserToggleRow(
            title = "JSON Schema",
            subtitle = "Включите, если выбранный провайдер поддерживает структурированный ответ",
            checked = settings.structuredOutput,
            onCheckedChange = { viewModel.updateTranslationSettings(settings.copy(structuredOutput = it)) },
        )
        MBrowserTextButton(if (testingApi) "Проверяем API…" else "Проверить API перевода", onClick = {
            testingApi = true
            scope.launch {
                try {
                    val sample = viewModel.testTranslationApi(settings)
                    viewModel.notifyStatus("Ответ API · $sample")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    viewModel.notifyStatus(failure.message ?: "Не удалось проверить API перевода")
                } finally {
                    testingApi = false
                }
            }
        }, enabled = !settings.offlineOnly && !testingApi)
    }
    if (operationJob != null) {
        if (progress > 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        MBrowserTextButton("Остановить загрузку", onClick = { operationJob?.cancel() })
    }
    HorizontalDivider()
    MBrowserTextButton("Языки Google ML Kit", onClick = { showLanguages = !showLanguages })
    if (showLanguages) {
        Text("Перевод Google. Для неанглийских пар используется английский как промежуточный язык.",
            style = MaterialTheme.typography.bodySmall, color = MBrowserColors.inkSecondary)
        MBrowserToggleRow(
            title = "Загружать языки только по Wi‑Fi",
            checked = settings.mlKitWifiOnly,
            onCheckedChange = { viewModel.updateTranslationSettings(settings.copy(mlKitWifiOnly = it)) },
        )
        for (code in sourceLanguages.filter(String::isNotEmpty)) {
            val installedLanguage = code in languages
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(languageLabel(code), Modifier.weight(1f))
                if (code == "en") Text("Встроен", color = MBrowserColors.inkSecondary)
                else MBrowserTextButton(
                    if (installedLanguage) "Удалить" else "Скачать",
                    onClick = {
                        runOperation("mlkit:$code") {
                            if (installedLanguage) MlKitTranslation.delete(code)
                            else MlKitTranslation.download(code, settings.mlKitWifiOnly)
                        }
                    },
                    enabled = operationJob == null && (!settings.offlineOnly || installedLanguage),
                )
            }
        }
    }
    MBrowserTextButton("Пакеты моделей", onClick = { showCatalog = !showCatalog })
    if (showCatalog) {
        OutlinedTextField(
            value = filter, onValueChange = { filter = it }, label = { Text("Найти пакет") },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        packages.filter { it.label.contains(filter, true) || it.id.contains(filter, true) }.forEach { pack ->
            TranslationPackageRow(
                pack = pack,
                installed = pack.id in installed,
                updateAvailable = pack.id !in installed && store.hasOlderVersion(pack),
                selected = settings.modelId == pack.id,
                pending = activeOperation == pack.id,
                enabled = operationJob == null,
                online = !settings.offlineOnly,
                onSelect = { viewModel.updateTranslationSettings(settings.copy(modelId = pack.id)) },
                onDownload = { runOperation(pack.id) { store.download(pack.id, viewModel.resolveOcrJavaProxy()) { progress = it } } },
                onDelete = { runOperation(pack.id) { store.delete(pack.id) } },
                onImport = { importModel = pack.id; picker.launch(arrayOf("application/zip", "application/octet-stream")) },
            )
        }
    }
}

@Composable
private fun <T> TranslationChoice(title: String, value: T, choices: List<T>, label: (T) -> String, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Box {
            MBrowserTextButton(label(value), onClick = { expanded = true })
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                choices.forEach { choice ->
                    DropdownMenuItem(text = { Text(label(choice)) }, onClick = {
                        select(choice)
                        expanded = false
                    })
                }
            }
        }
    }
}

@Composable
private fun TranslationPackageRow(
    pack: TranslationModelPackage,
    installed: Boolean,
    updateAvailable: Boolean,
    selected: Boolean,
    pending: Boolean,
    enabled: Boolean,
    online: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onImport: () -> Unit,
) {
    val size = remember(pack.bytes) {
        NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(pack.bytes / (1024.0 * 1024))
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(pack.label, style = MaterialTheme.typography.titleSmall)
        Text(listOf("$size МБ", pack.licenseId.ifEmpty { "Условия у автора" }, "Установлен".takeIf { installed })
            .filterNotNull().joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MBrowserColors.inkSecondary)
        Row {
            if (installed) {
                if (pack.runtime in setOf("tflite", "marian")) {
                    MBrowserTextButton(if (selected) "Выбран" else "Выбрать", onClick = onSelect, enabled = !selected && enabled)
                }
                MBrowserTextButton("Удалить", onClick = onDelete, enabled = enabled)
            } else {
                MBrowserTextButton(
                    if (pending) "Загружается" else if (updateAvailable) "Обновить" else "Скачать",
                    onClick = onDownload,
                    enabled = enabled && online,
                )
                MBrowserTextButton("Импортировать", onClick = onImport, enabled = enabled)
            }
        }
        HorizontalDivider()
    }
}
