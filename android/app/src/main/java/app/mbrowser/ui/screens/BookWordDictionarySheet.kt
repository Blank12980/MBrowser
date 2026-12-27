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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.mbrowser.engine.book.DictionaryLookupResult
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.appStr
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
    var customCount by remember { mutableIntStateOf(0) }
    var offlineHit by remember(word) { mutableStateOf<DictionaryLookupResult?>(null) }
    LaunchedEffect(word, dictVersion) {
        customCount = OfflineWordDictionary.customEntryCountAsync(context.filesDir)
        offlineHit = OfflineWordDictionary.lookupAsync(context.filesDir, word)
    }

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
                            ?: error(appStr(R.string.dict_read_file_failed, "Could not read file"))
                        val name = uri.lastPathSegment.orEmpty().ifBlank { "dictionary.tsv" }
                        OfflineWordDictionary.importDictionaryBytes(context.filesDir, name, bytes)
                    }
                }
                res.onSuccess { count ->
                    dictVersion++
                    importStatus = appStr(R.string.dict_imported_count, "Imported entries: %1\$d", count)
                }.onFailure { err ->
                    importStatus = err.message ?: appStr(R.string.dict_import_failed, "Dictionary import failed")
                }
            }
        }
    }

    MBrowserBottomSheet(title = stringResource(R.string.dict_title_word, word), onDismiss = onDismiss) {
        val hit = offlineHit
        if (hit != null) {
            StatusBox(
                title = "${hit.matchedLemma} · ${hit.sourceLabel}",
                detail = hit.definition,
                tone = SemanticTone.POSITIVE,
            )
        } else {
            StatusBox(
                title = stringResource(R.string.dict_not_found_title),
                detail = stringResource(R.string.dict_not_found_sub),
                tone = SemanticTone.WARNING,
            )
        }

        if (translating) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.accent)
        }
        onlineTranslation?.let { tr ->
            StatusBox(title = stringResource(R.string.tr_sheet_title), detail = tr, tone = SemanticTone.NEUTRAL)
        }
        importStatus?.let { msg ->
            Text(msg, style = MaterialTheme.typography.bodySmall, color = c.accent, fontWeight = FontWeight.Medium)
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MBrowserRuleList {
                if (onTranslateSnippet != null) {
                    RuleListRow(
                        title = stringResource(R.string.dict_translate_btn),
                        leadingIcon = MBrowserIcons.Lang,
                        onClick = {
                            translating = true
                            scope.launch {
                                try {
                                    onTranslateSnippet(word)
                                        .onSuccess { onlineTranslation = it }
                                        .onFailure {
                                            if (it is CancellationException) throw it
                                            importStatus = it.message ?: appStr(R.string.pt_translation_error, "Translation error")
                                        }
                                } finally {
                                    translating = false
                                }
                            }
                        },
                    )
                }
                if (onAskAi != null) {
                    RuleListRow(
                        title = stringResource(R.string.dict_ask_ai_word),
                        leadingIcon = MBrowserIcons.Agent,
                        onClick = {
                            onDismiss()
                            onAskAi(
                                appStr(
                                    R.string.dict_ask_ai_prompt,
                                    "Explain the meaning of the word \"%1\$s\" and its context",
                                    word,
                                ),
                            )
                        },
                    )
                }
                RuleListRow(
                    title = stringResource(R.string.dict_import_btn),
                    detail = if (customCount > 0) {
                        stringResource(R.string.dict_loaded_count, customCount)
                    } else {
                        stringResource(R.string.dict_empty_personal)
                    },
                    leadingIcon = MBrowserIcons.Book,
                    showBottomDivider = false,
                    onClick = { importDictLauncher.launch(arrayOf("*/*")) },
                )
            }

            MBrowserActionsRow {
                MBrowserSecondaryButton(stringResource(R.string.common_copy), onClick = {
                    val copyText = offlineHit?.let { "$word — ${it.definition}" } ?: onlineTranslation ?: word
                    onCopyWord(AnnotatedString(copyText))
                    onDismiss()
                })
                MBrowserPrimaryButton(stringResource(R.string.common_close), onClick = onDismiss)
            }
        }
    }
}
