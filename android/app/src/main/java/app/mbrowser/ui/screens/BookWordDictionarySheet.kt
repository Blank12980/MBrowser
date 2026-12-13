package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mbrowser.engine.book.OfflineWordDictionary
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BookWordDictionarySheet(
    word: String,
    onTranslateSnippet: (suspend (String) -> Result<String>)?,
    onAskAi: ((String) -> Unit)?,
    onCopyWord: (AnnotatedString) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dictVersion by remember { mutableIntStateOf(0) }
    val customCount = remember(dictVersion) { OfflineWordDictionary.customEntryCount(context.filesDir) }
    val offlineHit = remember(word, dictVersion) { OfflineWordDictionary.lookup(context.filesDir, word) }

    var translating by remember(word) { mutableStateOf(false) }
    var onlineTranslation by remember(word) { mutableStateOf<String?>(null) }
    var importStatus by remember { mutableStateOf<String?>(null) }

    val importDictLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: error("Не удалось прочитать файл")
                        val name = uri.lastPathSegment.orEmpty().ifBlank { "dictionary.tsv" }
                        OfflineWordDictionary.importDictionaryBytes(context.filesDir, name, bytes)
                    }
                }
                res.onSuccess { count ->
                    dictVersion++
                    importStatus = "Импортировано статей: $count"
                }.onFailure { err ->
                    importStatus = err.message ?: "Ошибка импорта словаря"
                }
            }
        }
    }

    MBrowserBottomSheet(title = "Словарь: $word", onDismiss = onDismiss) {
        if (offlineHit != null) {
            StatusBox(
                title = "${offlineHit.matchedLemma} · ${offlineHit.sourceLabel}",
                detail = offlineHit.definition,
                tone = SemanticTone.POSITIVE,
            )
        } else {
            StatusBox(
                title = "Слово не найдено в офлайн-словаре",
                detail = "Используйте переводчик или импортируйте свой словарь (.tsv, .txt, .dsl).",
                tone = SemanticTone.WARNING,
            )
        }

        if (translating) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
        }
        onlineTranslation?.let { tr ->
            StatusBox(title = "Перевод", detail = tr, tone = SemanticTone.NEUTRAL)
        }
        importStatus?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = c.accent, fontWeight = FontWeight.Medium)
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MBrowserRuleList {
                if (onTranslateSnippet != null) {
                    RuleListRow(
                        title = "Перевести через переводчик",
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = {
                            translating = true
                            scope.launch {
                                onTranslateSnippet(word)
                                    .onSuccess { onlineTranslation = it }
                                    .onFailure { importStatus = it.message ?: "Ошибка перевода" }
                                translating = false
                            }
                        },
                    )
                }
                if (onAskAi != null) {
                    RuleListRow(
                        title = "Спросить ИИ о слове",
                        leadingIcon = MBrowserIcons.Agent,
                        onClick = {
                            onDismiss()
                            onAskAi("Объясни значение слова «$word» и его контекст")
                        },
                    )
                }
                RuleListRow(
                    title = "Импортировать словарь (.tsv / .txt / .dsl)",
                    detail = if (customCount > 0) "Загружено статей: $customCount" else "Личный словарь пуст",
                    leadingIcon = MBrowserIcons.Book,
                    showBottomDivider = false,
                    onClick = { importDictLauncher.launch(arrayOf("*/*")) },
                )
            }

            MBrowserActionsRow {
                MBrowserSecondaryButton("Копировать", onClick = {
                    val copyText = offlineHit?.let { "$word — ${it.definition}" } ?: onlineTranslation ?: word
                    onCopyWord(AnnotatedString(copyText))
                    onDismiss()
                })
                MBrowserPrimaryButton("Закрыть", onClick = onDismiss)
            }
        }
    }
}
