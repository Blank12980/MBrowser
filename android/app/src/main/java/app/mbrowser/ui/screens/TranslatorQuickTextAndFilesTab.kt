package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.launch

@Composable
internal fun TranslatorQuickTextAndFilesTab(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    lang: String,
    onLangChange: (String) -> Unit,
    onDismiss: () -> Unit,
    inputText: String? = null,
    onInputTextChange: ((String) -> Unit)? = null,
    translatedText: String? = null,
    onTranslatedTextChange: ((String?) -> Unit)? = null,
    translatedLang: String? = null,
    onTranslatedLangChange: ((String) -> Unit)? = null,
) {
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.docs.openDocumentFromUri(uri)
            onDismiss()
        }
    }
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.docs.openDocumentFromUri(uri)
            onDismiss()
        }
    }
    TranslatorQuickTextAndFilesContent(
        defaultTargetLanguage = state.activeTab.targetLanguage,
        lang = lang,
        onLangChange = onLangChange,
        onTranslateSnippet = { query, target ->
            viewModel.translation.translateSnippetQuick(query, targetLanguage = target)
        },
        onReadClipboard = { viewModel.geckoEngine.actions.readClipboardText() },
        onCopyResult = { out ->
            viewModel.geckoEngine.actions.copyToClipboard(
                appStr(R.string.tr_op_text_title, "Text translation"),
                out,
            )
        },
        onAskAgent = { out ->
            viewModel.pointText.attachQuoteToAgent(out)
            onDismiss()
        },
        onPickImage = { imagePicker.launch(arrayOf("image/*")) },
        onPickDocument = { docPicker.launch(arrayOf("*/*")) },
        externalInputText = inputText,
        onExternalInputTextChange = onInputTextChange,
        externalTranslatedText = translatedText,
        onExternalTranslatedTextChange = onTranslatedTextChange,
        externalTranslatedLang = translatedLang,
        onExternalTranslatedLangChange = onTranslatedLangChange,
    )
}

@Composable
internal fun TranslatorQuickTextAndFilesContent(
    defaultTargetLanguage: String,
    lang: String,
    onLangChange: (String) -> Unit,
    onTranslateSnippet: suspend (String, String) -> Result<String>,
    onReadClipboard: () -> String,
    onCopyResult: (String) -> Unit,
    onAskAgent: (String) -> Unit,
    onPickImage: () -> Unit,
    onPickDocument: () -> Unit,
    externalInputText: String? = null,
    onExternalInputTextChange: ((String) -> Unit)? = null,
    externalTranslatedText: String? = null,
    onExternalTranslatedTextChange: ((String?) -> Unit)? = null,
    externalTranslatedLang: String? = null,
    onExternalTranslatedLangChange: ((String) -> Unit)? = null,
) {
    val c = MBrowserColors
    val scope = rememberCoroutineScope()
    var localInput by remember { mutableStateOf("") }
    var localTranslated by remember { mutableStateOf<String?>(null) }
    var localLang by remember { mutableStateOf(lang) }
    val inputText = externalInputText ?: localInput
    val setInputText: (String) -> Unit = { next ->
        if (onExternalInputTextChange != null) onExternalInputTextChange(next) else localInput = next
    }
    val translatedText = if (onExternalTranslatedTextChange != null) externalTranslatedText else localTranslated
    val setTranslatedText: (String?) -> Unit = { next ->
        if (onExternalTranslatedTextChange != null) onExternalTranslatedTextChange(next) else localTranslated = next
    }
    val translatedLang = externalTranslatedLang ?: localLang
    val setTranslatedLang: (String) -> Unit = { next ->
        if (onExternalTranslatedLangChange != null) onExternalTranslatedLangChange(next) else localLang = next
    }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var translating by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var reqToken by remember { mutableIntStateOf(0) }

    fun cancelActiveTranslation() {
        reqToken++
        activeJob?.cancel()
        activeJob = null
        translating = false
    }

    val isPresetLang = TranslationLanguagePresets.any { it.first.equals(lang, true) }
    val selectedLangCode = TranslationLanguagePresets.firstOrNull { it.first.equals(lang, true) }?.first ?: "__custom__"
    val otherCodeLabel = stringResource(R.string.pt_other_code)
    MBrowserSelectField(
        label = stringResource(R.string.tr_translate_to_label),
        options = TranslationLanguagePresets.map { it.first } + "__custom__",
        selected = selectedLangCode,
        optionLabel = { code -> if (code == "__custom__") otherCodeLabel else translationLanguageLabel(code) },
        onSelect = { code ->
            cancelActiveTranslation()
            if (code != "__custom__") onLangChange(code)
            else if (isPresetLang) onLangChange("fr")
        },
    )
    if (!isPresetLang) {
        MBrowserTextField(
            label = stringResource(R.string.pt_lang_code_iso),
            value = lang,
            onValueChange = {
                cancelActiveTranslation()
                onLangChange(it)
            },
            placeholder = "fr, es, zh",
        )
    }

    MBrowserTextField(
        label = stringResource(R.string.tr_quick_text_input_label),
        value = inputText,
        onValueChange = {
            setInputText(it)
            errorMsg = null
        },
        placeholder = stringResource(R.string.tr_quick_text_hint),
        singleLine = false,
    )

    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
        MBrowserPrimaryButton(
            label = stringResource(if (translating) R.string.tr_quick_translating else R.string.tr_quick_translate_btn),
            enabled = inputText.isNotBlank() && !translating,
            onClick = {
                cancelActiveTranslation()
                val query = inputText.trim()
                val target = lang.trim().ifBlank { defaultTargetLanguage }
                val token = ++reqToken
                translating = true
                errorMsg = null
                activeJob = scope.launch {
                    try {
                        val res = onTranslateSnippet(query, target)
                        if (token != reqToken) return@launch
                        res.onSuccess { out ->
                            setTranslatedText(out)
                            setTranslatedLang(target)
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                            errorMsg = err.message ?: appStr(R.string.tr_quick_failed, "Could not translate text")
                        }
                    } finally {
                        if (token == reqToken) {
                            translating = false
                            activeJob = null
                        }
                    }
                }
            },
        )
        MBrowserTextButton(
            label = stringResource(R.string.addr_paste_short),
            onClick = {
                val clip = onReadClipboard().trim()
                if (clip.isNotEmpty()) {
                    cancelActiveTranslation()
                    setInputText(clip)
                    errorMsg = null
                }
            },
        )
        if (inputText.isNotEmpty() || translatedText != null || translating) {
            MBrowserTextButton(
                label = stringResource(R.string.common_clear),
                onClick = {
                    cancelActiveTranslation()
                    setInputText("")
                    setTranslatedText(null)
                    errorMsg = null
                },
            )
        }
    }

    if (translating) {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().height(4.dp),
            color = c.accent,
            trackColor = c.surfaceQuiet,
        )
    }
    errorMsg?.let { err ->
        StatusBox(title = stringResource(R.string.pt_translation_error), detail = err, tone = SemanticTone.ERROR)
    }
    translatedText?.let { out ->
        QuickTextTranslationResultCard(
            translatedText = out,
            targetLangLabel = translationLanguageLabel(translatedLang),
            onCopy = { onCopyResult(out) },
            onAskAgent = { onAskAgent(out) },
        )
    }

    SubheadTitle(stringResource(R.string.tr_photos_docs_section))
    MBrowserRuleList {
        RuleListRow(
            title = stringResource(R.string.tr_translate_photo_comic),
            detail = stringResource(R.string.tr_translate_photo_comic_sub),
            leadingIcon = MBrowserIcons.Image,
            onClick = onPickImage,
        )
        RuleListRow(
            title = stringResource(R.string.tr_open_doc_book),
            detail = "PDF, EPUB, FB2, CBZ, CBR, DOCX, TXT",
            leadingIcon = MBrowserIcons.File,
            showBottomDivider = false,
            onClick = onPickDocument,
        )
    }
}

@Composable
private fun QuickTextTranslationResultCard(
    translatedText: String,
    targetLangLabel: String,
    onCopy: () -> Unit,
    onAskAgent: () -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(c.accentQuiet)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.pt_translation_lang_paren, targetLangLabel),
                style = MaterialTheme.typography.bodySmall,
                color = c.accent,
            )
        }
        Text(
            text = translatedText,
            style = MaterialTheme.typography.bodyMedium,
            color = c.ink,
        )
        MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
            MBrowserSecondaryButton(label = stringResource(R.string.common_copy), icon = MBrowserIcons.Copy, onClick = onCopy)
            MBrowserTextButton(label = stringResource(R.string.pt_to_chat), onClick = onAskAgent)
        }
    }
}
