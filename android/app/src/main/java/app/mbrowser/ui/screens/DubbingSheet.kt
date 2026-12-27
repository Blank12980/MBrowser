package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.data.selectableModelsForFeature
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.engine.appStr
import app.mbrowser.engine.sts.StsMode
import app.mbrowser.engine.sts.StsOptions
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.DubbingCoordinator
import app.mbrowser.viewmodel.DubbingCoordinator.ExportKind
import app.mbrowser.viewmodel.DubbingState
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

private const val SUMMARY_MAX_CHARS = 4_000

@Composable
internal fun DubbingSheet(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    suppressed: Boolean = false,
) {
    val coordinator = viewModel.dubbing
    val ui by coordinator.ui.collectAsStateWithLifecycle()
    if (!ui.visible || suppressed) return
    MBrowserBottomSheet(
        title = stringResource(R.string.dub_title),
        onDismiss = coordinator::dismiss,
        dismissible = !ui.saving,
    ) {
        DubbingPanelContent(
            state = state,
            viewModel = viewModel,
            onDismissHost = coordinator::dismiss,
            inlineMode = false,
        )
    }
}

@Composable
internal fun DubbingPanelContent(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onDismissHost: () -> Unit,
    inlineMode: Boolean = false,
) {
    val coordinator = viewModel.dubbing
    val ui by coordinator.ui.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) coordinator.chooseFile(it)
    }
    val movie = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) {
        if (it != null) coordinator.save(it, ExportKind.MOVIE)
    }
    val subtitles = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) {
        if (it != null) coordinator.save(it, ExportKind.SRT)
    }
    val markdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) {
        if (it != null) coordinator.save(it, ExportKind.MARKDOWN)
    }
    val source = ui.file?.lastPathSegment?.substringAfterLast('/')
        ?: ui.selected?.title
        ?: stringResource(R.string.dub_page_player)
    Text(source, style = MaterialTheme.typography.titleMedium, color = MBrowserColors.ink, maxLines = 2)
    if (ui.error.isNotBlank()) StatusBox(stringResource(R.string.dub_op_failed), ui.error, SemanticTone.ERROR)
    when {
        ui.running -> DubbingProgressContent(
            ui = ui,
            onHide = {
                if (inlineMode) coordinator.dismissInline() else coordinator.dismiss()
                onDismissHost()
            },
            onStop = coordinator::stop,
        )
        ui.done -> DubbingDoneContent(
            ui = ui,
            onSaveMovie = { movie.launch(appStr(R.string.dub_file_mp4, "Translation.mp4")) },
            onSaveSrt = { subtitles.launch(appStr(R.string.dub_file_srt, "Transcript.srt")) },
            onSaveMd = { markdown.launch(appStr(R.string.dub_file_md, "Transcript.md")) },
            onSummarize = {
                val snippet = ui.transcriptText.take(SUMMARY_MAX_CHARS)
                if (inlineMode) onDismissHost()
                viewModel.pointText.openAgentWithSnippet(
                    appStr(R.string.dub_ai_summary_prompt, "Make a concise structured summary of this transcript:\n\n%1\$s", snippet),
                )
            },
        )
        else -> {
            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    stringResource(R.string.dub_choose_file),
                    onClick = { picker.launch(arrayOf("audio/*", "video/*")) },
                )
                if (ui.file != null) {
                    MBrowserTextButton(stringResource(R.string.dub_on_page), onClick = { coordinator.chooseFile(null) })
                }
            }
            DubbingForm(
                state = state,
                file = ui.file != null,
                onStart = { opts, llmId -> coordinator.start(opts, llmId, allowHiddenHost = inlineMode) },
                initialOptions = ui.options,
                initialLlmId = ui.llmId,
            ) {
                if (inlineMode) onDismissHost() else coordinator.dismiss()
                viewModel.downloads.openModelCatalogFromNotification()
            }
        }
    }
}

@Composable
private fun DubbingDoneContent(
    ui: DubbingState,
    onSaveMovie: () -> Unit,
    onSaveSrt: () -> Unit,
    onSaveMd: () -> Unit,
    onSummarize: () -> Unit,
) {
    StatusBox(ui.message, stringResource(R.string.dub_save_before_close), SemanticTone.POSITIVE)
    if (ui.transcriptMode && ui.transcriptText.isNotBlank()) {
        Text(
            text = ui.transcriptText.take(400),
            style = MaterialTheme.typography.bodySmall,
            color = MBrowserColors.inkSecondary,
            maxLines = 6,
        )
    }
    MBrowserActionsRow {
        if (ui.transcriptMode) {
            MBrowserPrimaryButton(
                stringResource(R.string.dub_ai_summary_btn),
                enabled = ui.transcriptText.isNotBlank(),
                onClick = onSummarize,
            )
            MBrowserSecondaryButton("Markdown", enabled = !ui.saving, onClick = onSaveMd)
            MBrowserSecondaryButton(stringResource(R.string.dub_srt_btn), enabled = !ui.saving, onClick = onSaveSrt)
        } else {
            MBrowserPrimaryButton(stringResource(R.string.dub_save_mp4_btn), enabled = !ui.saving, onClick = onSaveMovie)
            MBrowserSecondaryButton(stringResource(R.string.dub_srt_btn), enabled = !ui.saving, onClick = onSaveSrt)
        }
    }
}

@Composable
private fun DubbingProgressContent(
    ui: DubbingState,
    onHide: () -> Unit,
    onStop: () -> Unit,
) {
    Text(ui.message, style = MaterialTheme.typography.bodyMedium, color = MBrowserColors.ink)
    if (ui.progress == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = MBrowserColors.accent)
    else LinearProgressIndicator(progress = { ui.progress }, modifier = Modifier.fillMaxWidth(), color = MBrowserColors.accent)
    if (ui.transcriptMode && ui.transcriptText.isNotBlank()) {
        Text(ui.transcriptText, style = MaterialTheme.typography.bodySmall, color = MBrowserColors.inkSecondary, maxLines = 4)
    }
    val detail = stringResource(if (ui.file == null) R.string.dub_press_play_hint else R.string.dub_minimize_hint)
    StatusBox(stringResource(R.string.dub_menu_hint), detail)
    MBrowserActionsRow {
        MBrowserPrimaryButton(stringResource(R.string.dub_minimize_btn), onClick = onHide)
        MBrowserSecondaryButton(stringResource(R.string.common_stop), onClick = onStop)
    }
}

@Composable
internal fun DubbingForm(
    state: MBrowserUiState,
    file: Boolean,
    onStart: (StsOptions, String) -> Unit,
    initialOptions: StsOptions = StsOptions(),
    initialLlmId: String = "",
    onCatalog: () -> Unit,
) {
    val offlineOnly = state.translationSettings.offlineOnly
    val startingOptions = if (offlineOnly && initialOptions.mode !in setOf(StsMode.OFFLINE, StsMode.TRANSCRIBE_ONLY)) {
        initialOptions.copy(
            mode = StsMode.OFFLINE,
            target = "ru",
            voice = "dmitri",
            source = if (initialOptions.source == "auto") "en" else initialOptions.source,
        )
    } else if (offlineOnly && initialOptions.mode == StsMode.OFFLINE && initialOptions.source == "auto") {
        initialOptions.copy(source = "en")
    } else {
        initialOptions
    }
    var config by remember(offlineOnly, initialOptions) { mutableStateOf(startingOptions) }
    val modes = if (offlineOnly) listOf(StsMode.OFFLINE, StsMode.TRANSCRIBE_ONLY) else StsMode.entries
    val routing = state.aiFeatureRouting
    val feature = AiRoutingFeature.TEXT_TRANSLATION
    val validKeys = state.aiApiKeys.map { it.id }.toSet()
    val available = state.aiModels.filter { it.enabled && it.apiKeyId in validKeys }
    val llms = selectableModelsForFeature(feature, available)
    val primary = resolveFeatureModelConfigs(feature, available, routing).primary
    val tts = resolveFeatureModelConfigs(AiRoutingFeature.TTS, available, routing).primary
    var llm by remember(primary, llms, initialLlmId) {
        mutableStateOf(initialLlmId.takeIf { id -> llms.any { it.id == id } } ?: primary?.id.orEmpty())
    }
    val needsCloud = config.mode == StsMode.CLOUD || config.mode == StsMode.HYBRID
    val isTranscript = config.mode == StsMode.TRANSCRIBE_ONLY
    val autoCapable = config.mode == StsMode.HYBRID || isTranscript
    val autoLabel = stringResource(R.string.fp_auto)
    val baseSources = TranslationLanguagePresets.filter { it.first in listOf("en", "ja", "ko", "zh") }
    val sourceLanguages = if (autoCapable) listOf("auto" to autoLabel) + baseSources else baseSources
    MBrowserSelectField(stringResource(R.string.dub_mode_label), modes.map { it.label }, config.mode.label, { choice ->
        val mode = modes.first { it.label == choice }
        val voice = when {
            mode == config.mode -> config.voice
            mode == StsMode.OFFLINE -> "dmitri"
            config.mode == StsMode.OFFLINE -> ""
            else -> config.voice
        }
        val target = if (mode == StsMode.OFFLINE) "ru" else config.target
        val src = if (mode == StsMode.OFFLINE && config.source == "auto") "en" else config.source
        config = config.copy(mode = mode, voice = voice, target = target, source = src)
    })
    if (config.mode != StsMode.CLOUD) {
        SpeechSelect(stringResource(R.string.dub_audio_lang), sourceLanguages, config.source) { config = config.copy(source = it) }
    }
    if (needsCloud) {
        SpeechSelect(stringResource(R.string.dub_target_lang), TranslationLanguagePresets, config.target) {
            config = config.copy(target = it)
        }
        SpeechSelect(stringResource(R.string.dub_translator_label), llms.map { it.id to it.displayName.ifBlank { it.modelId } }, llm) {
            llm = it
        }
        val voices = voicesForTtsModel(state.ttsVoices, tts?.id.orEmpty()).map { it.id to it.name }
        val noTts = stringResource(R.string.mod_no_tts_models_title)
        SpeechSelect(
            stringResource(R.string.dub_voice_named, tts?.displayName ?: noTts),
            listOf("" to stringResource(R.string.dub_voice_from_tts)) + voices,
            config.voice,
        ) {
            config = config.copy(voice = it)
        }
    } else if (!isTranscript) {
        SpeechSelect(
            stringResource(R.string.dub_ru_voice_label),
            listOf(
                "dmitri" to stringResource(R.string.dub_voice_dmitri),
                "irina" to stringResource(R.string.dub_voice_irina),
            ),
            config.voice,
        ) {
            config = config.copy(voice = it)
        }
    }
    if (file && !isTranscript) {
        MBrowserToggleRow(stringResource(R.string.dub_duck_center), stringResource(R.string.dub_duck_center_sub), config.reduceCenter) {
            config = config.copy(reduceCenter = it)
        }
        MBrowserToggleRow(stringResource(R.string.dub_keep_original_track), checked = config.keepOriginal) {
            config = config.copy(keepOriginal = it)
        }
    }
    val ready = !needsCloud || (llms.any { it.id == llm } && tts != null)
    if (!ready) StatusBox(stringResource(R.string.dub_need_llm_tts_hint), tone = SemanticTone.WARNING)
    val detail = when (config.mode) {
        StsMode.CLOUD -> stringResource(R.string.dub_direct_ai_note)
        StsMode.HYBRID -> stringResource(R.string.dub_hybrid_note)
        StsMode.OFFLINE -> stringResource(R.string.dub_local_note, config.source, config.target)
        StsMode.TRANSCRIBE_ONLY -> stringResource(R.string.dub_transcribe_note)
    }
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MBrowserColors.inkSecondary)
    if (config.mode != StsMode.CLOUD) MBrowserTextButton(stringResource(R.string.dub_model_catalog_btn), onClick = onCatalog)
    val startLabel = stringResource(
        when {
            isTranscript && file -> R.string.dub_transcribe_file_btn
            isTranscript -> R.string.dub_subtitles_page_btn
            file -> R.string.dub_translate_file_btn
            else -> R.string.dub_translate_page_btn
        },
    )
    MBrowserPrimaryButton(
        startLabel,
        enabled = ready && (file || !state.showNewTabHome),
        onClick = { onStart(config, llm) },
    )
}

@Composable
private fun SpeechSelect(label: String, items: List<Pair<String, String>>, id: String, onPick: (String) -> Unit) {
    val values = items.mapIndexed { index, entry ->
        if (items.count { it.second == entry.second } > 1) "${entry.second} · ${index + 1}" else entry.second
    }
    val selected = values.getOrNull(items.indexOfFirst { it.first == id }) ?: stringResource(R.string.dub_not_selected)
    MBrowserSelectField(label, values, selected, { picked ->
        items.getOrNull(values.indexOf(picked))?.first?.let(onPick)
    })
}
