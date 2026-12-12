@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.graphics.Bitmap
import android.media.MediaPlayer
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.mbrowser.data.AudioTranscriptState
import app.mbrowser.data.CleanLinkPreviewState
import app.mbrowser.data.PointLinkContextState
import app.mbrowser.engine.isLoopbackProxyHost
import app.mbrowser.engine.proxySiteHost
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.data.PointTextTranslationState
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun PointLinkDialog(
    contextState: PointLinkContextState,
    viewModel: MBrowserViewModel,
    state: MBrowserUiState,
) {
    val host = remember(contextState.url) { proxySiteHost(contextState.url)?.takeUnless(::isLoopbackProxyHost) }
    var editingRoute by remember(contextState.url) { mutableStateOf(false) }
    if (editingRoute && host != null) {
        ProxyCurrentSiteDialog(
            state = state,
            viewModel = viewModel,
            linkHost = host,
            onDismiss = { editingRoute = false },
            onApplied = viewModel.pointActions::dismissPointLinkContext,
        )
        return
    }
    val c = MBrowserColors
    var showQr by remember(contextState.url) { mutableStateOf(false) }
    val qrBitmap by produceState<Bitmap?>(null, contextState.url, showQr) {
        value = if (showQr) {
            withContext(Dispatchers.Default) { generateQrBitmap(contextState.url) }
        } else null
    }

    MBrowserBottomSheet(
        title = if (showQr) "QR-код ссылки" else "Действия со ссылкой",
        onDismiss = { viewModel.pointActions.dismissPointLinkContext() },
    ) {
        val labelText = contextState.text.ifBlank { contextState.title }.trim()
        if (labelText.isNotBlank() && !showQr) {
            Text(text = labelText, style = MaterialTheme.typography.titleSmall, color = c.ink, maxLines = 2)
        }
        Text(text = contextState.url, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary, maxLines = 3)

        if (showQr) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = qrBitmap
                if (bmp != null) {
                    Box(
                        modifier = Modifier
                            .size(244.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .padding(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "QR-код ссылки",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    CircularProgressIndicator(color = c.accent)
                }
            }
            MBrowserActionsRow {
                qrBitmap?.let { bmp ->
                    MBrowserPrimaryButton(
                        label = "Поделиться QR",
                        icon = MBrowserIcons.Share,
                        onClick = { viewModel.pointActions.shareQrBitmap(bmp, contextState.url) },
                    )
                    MBrowserSecondaryButton(
                        label = "Сохранить",
                        icon = MBrowserIcons.Download,
                        onClick = { viewModel.pointActions.saveQrBitmapToDownloads(bmp, contextState.url) },
                    )
                }
                MBrowserTextButton(label = "Назад", onClick = { showQr = false })
            }
        } else {
            MBrowserRuleList {
                RuleListRow(
                    title = "Перейти по ссылке",
                    leadingIcon = MBrowserIcons.Globe,
                    onClick = { viewModel.pointActions.openPointLinkInCurrentTab(contextState.url) },
                )
                if (host != null) {
                    RuleListRow(
                        title = "Прокси для сайта",
                        detail = host,
                        leadingIcon = MBrowserIcons.Route,
                        onClick = { editingRoute = true },
                    )
                }
                RuleListRow(
                    title = "Скопировать ссылку",
                    leadingIcon = MBrowserIcons.Copy,
                    onClick = {
                        val urlToOpen = contextState.url
                        val titleToOpen = contextState.text.ifBlank { contextState.title }
                        viewModel.pointActions.dismissPointLinkContext()
                        viewModel.privacy.openCleanLinkPreview(urlToOpen, titleToOpen)
                    },
                )
                RuleListRow(
                    title = "Поделиться ссылкой",
                    leadingIcon = MBrowserIcons.Share,
                    onClick = { viewModel.pointActions.sharePointLink(contextState.text.ifBlank { contextState.title }, contextState.url) },
                )
                RuleListRow("Сделать QR с этой ссылкой", leadingIcon = MBrowserIcons.QrCode, onClick = { showQr = true })
                RuleListRow(
                    title = "Открыть в новой вкладке",
                    leadingIcon = MBrowserIcons.Plus,
                    onClick = { viewModel.pointActions.openPointLinkInNewTab(contextState.url, false) },
                )
                RuleListRow(
                    title = "Открыть в новой вкладке в режиме инкогнито",
                    leadingIcon = MBrowserIcons.Private,
                    privateHighlight = true,
                    showBottomDivider = false,
                    onClick = { viewModel.pointActions.openPointLinkInNewTab(contextState.url, incognito = true) },
                )
            }
        }
    }
}

@Composable
fun CleanLinkPreviewDialog(
    preview: CleanLinkPreviewState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(
        title = "Копирование ссылки",
        onDismiss = { viewModel.privacy.dismissCleanLinkPreview() },
    ) {
        if (preview.title.isNotBlank()) {
            Text(preview.title, style = MaterialTheme.typography.titleSmall, color = c.ink, maxLines = 2)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accentQuiet)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Очищенный адрес", style = MaterialTheme.typography.bodySmall, color = c.accent)
            Text(preview.cleanUrl, style = MaterialTheme.typography.labelMedium, color = c.ink)
        }
        if (preview.removedParams.isNotEmpty()) {
            StatusBox(
                title = "Удалено меток отслеживания: ${preview.removedParams.size}",
                detail = preview.removedParams.joinToString(", "),
                tone = SemanticTone.POSITIVE,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceQuiet)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text("Исходный адрес", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                Text(preview.originalUrl, style = MaterialTheme.typography.labelSmall, color = c.inkSecondary, maxLines = 3)
            }
        } else {
            Text("Метки отслеживания не обнаружены", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Копировать очищенную",
                icon = MBrowserIcons.Copy,
                onClick = { viewModel.privacy.copyCleanLink(preview.originalUrl, stripTracking = true) },
            )
            if (preview.removedParams.isNotEmpty()) {
                MBrowserSecondaryButton(
                    label = "Копировать оригинал",
                    onClick = { viewModel.privacy.copyCleanLink(preview.originalUrl, stripTracking = false) },
                )
            }
            MBrowserTextButton(
                label = "Поделиться",
                icon = MBrowserIcons.Share,
                onClick = {
                    viewModel.geckoEngine.actions.shareLink(preview.title, preview.cleanUrl)
                    viewModel.privacy.dismissCleanLinkPreview()
                },
            )
        }
    }
}

@Composable
fun PointTextDialog(
    textState: PointTextTranslationState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    LaunchedEffect(textState.originalText, textState.targetLanguage) {
        val noCachedResult = !textState.cached && textState.translatedText == null
        if (noCachedResult && !textState.loading && textState.errorMessage == null) {
            viewModel.pointText.translatePointText(forceRegenerate = false)
        }
    }
    MBrowserBottomSheet(
        title = "Перевод фрагмента",
        onDismiss = { viewModel.pointText.dismissPointText() },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TranslationLanguagePresets.forEach { (code, name) ->
                val selected = textState.targetLanguage.equals(code, ignoreCase = true)
                Surface(
                    shape = MBrowserTokens.ControlShape,
                    color = if (selected) c.accentQuiet else c.surfaceQuiet,
                    border = BorderStroke(1.dp, if (selected) c.accent else c.divider),
                    modifier = Modifier
                        .clip(MBrowserTokens.ControlShape)
                        .clickable { viewModel.pointText.setPointTextTargetLanguage(code) },
                ) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) c.accent else c.inkSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.surfaceQuiet)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text("Оригинал", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
            Text(textState.originalText, style = MaterialTheme.typography.bodyMedium, color = c.ink)
        }

        if (textState.loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp), color = c.accent, trackColor = c.surfaceQuiet)
        }
        textState.errorMessage?.let { err ->
            StatusBox(title = "Ошибка перевода", detail = err, tone = SemanticTone.ERROR)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(c.accentQuiet)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Перевод (${translationLanguageLabel(textState.targetLanguage)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.accent,
                )
                if (textState.cached) Text("Из кэша", style = MaterialTheme.typography.labelSmall, color = c.positive)
            }
            Text(
                text = textState.translatedText ?: if (textState.loading) "Выполняем перевод..." else "Нет перевода",
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }

        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = "Копировать",
                onClick = {
                    val toCopy = textState.translatedText ?: textState.originalText
                    viewModel.geckoEngine.actions.copyToClipboard("Перевод фрагмента", toCopy)
                    viewModel.pointText.dismissPointText()
                },
            )
            if (textState.translatedText != null) {
                MBrowserSecondaryButton(
                    label = if (textState.appliedInPage) "Вернуть оригинал" else "На страницу",
                    onClick = { viewModel.pointText.applyOrRestorePointTextInPage() },
                )
            }
            MBrowserTextButton("Перегенерировать", icon = MBrowserIcons.Refresh, onClick = { viewModel.pointText.translatePointText(true) })
            MBrowserTextButton(
                label = "В чат",
                onClick = {
                    viewModel.pointText.attachQuoteToAgent(textState.translatedText ?: textState.originalText)
                    viewModel.pointText.dismissPointText()
                },
            )
        }
    }
}

@Composable
fun AudioTranscriptDialog(
    audioState: AudioTranscriptState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    var isPlayingTts by remember { mutableStateOf(false) }
    val activePlayer = remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(audioState.audioUrl) {
        onDispose {
            runCatching { activePlayer.value?.stop() }
            runCatching { activePlayer.value?.release() }
            activePlayer.value = null
            isPlayingTts = false
        }
    }

    MBrowserBottomSheet(
        title = "Расшифровка аудио",
        onDismiss = { viewModel.pointText.dismissAudioTranscript() },
    ) {
        Text(audioState.title, style = MaterialTheme.typography.titleMedium, color = c.ink)
        Text(audioState.audioUrl, style = MaterialTheme.typography.labelMedium, color = c.inkSecondary, maxLines = 2)
        if (audioState.loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp), color = c.accent, trackColor = c.surfaceQuiet)
        }
        if (audioState.transcript.isNotBlank()) {
            StatusBox(title = "Расшифровка", detail = audioState.transcript, tone = SemanticTone.POSITIVE)
        }
        MBrowserActionsRow {
            MBrowserPrimaryButton("Перевести речь", enabled = !audioState.loading, onClick = { viewModel.dubbing.open(audioState) })
            MBrowserSecondaryButton("Распознать речь", onClick = { viewModel.pointText.transcribeActiveAudio() })
            if (audioState.transcript.isNotBlank()) {
                val ttsBtnLabel = when {
                    isPlayingTts -> "Остановить"
                    audioState.ttsAudioBase64 != null -> "Воспроизвести TTS"
                    else -> "Озвучить текст"
                }
                MBrowserSecondaryButton(
                    label = ttsBtnLabel,
                    onClick = {
                        val b64 = audioState.ttsAudioBase64
                        if (isPlayingTts) {
                            runCatching { activePlayer.value?.stop() }
                            runCatching { activePlayer.value?.release() }
                            activePlayer.value = null
                            isPlayingTts = false
                        } else if (!b64.isNullOrBlank()) {
                            runCatching {
                                val bytes = Base64.decode(b64, Base64.DEFAULT)
                                val tmp = File(context.cacheDir, "tts_preview.mp3").apply { writeBytes(bytes) }
                                val mp = MediaPlayer().apply {
                                    setDataSource(tmp.absolutePath)
                                    prepare()
                                    setOnCompletionListener {
                                        isPlayingTts = false
                                        release()
                                        if (activePlayer.value === this) activePlayer.value = null
                                    }
                                    start()
                                }
                                activePlayer.value?.release()
                                activePlayer.value = mp
                                isPlayingTts = true
                            }
                        } else {
                            viewModel.pointText.synthesizeTranscriptSpeech()
                        }
                    },
                )
                MBrowserTextButton(
                    label = "В чат",
                    onClick = {
                        viewModel.pointText.attachQuoteToAgent(audioState.transcript)
                        viewModel.pointText.dismissAudioTranscript()
                    },
                )
            }
        }
    }
}
