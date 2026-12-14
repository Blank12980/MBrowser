package app.mbrowser.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserTokens
import java.util.Locale

@Composable
internal fun VoiceInlinePopup(
    onClose: () -> Unit,
    onInsertText: (String) -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    var transcript by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var hasPreview by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf<String?>(null) }

    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    }
    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { isRecording = true; voiceError = null }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isRecording = false; hasPreview = true }
            override fun onError(error: Int) {
                isRecording = false
                hasPreview = true
                voiceError = appStr(
                    R.string.ag_voice_unavail_code,
                    "Speech recognition unavailable (%1\$d). You can type manually.",
                    error,
                )
            }
            override fun onResults(results: Bundle?) {
                isRecording = false
                hasPreview = true
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) transcript = text
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (partial.isNotBlank()) transcript = partial
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        onDispose { recognizer?.destroy() }
    }

    val startListening = {
        if (recognizer == null) {
            hasPreview = true
            voiceError = appStr(
                R.string.ag_voice_no_service,
                "No system speech recognition service is available on this device.",
            )
        } else {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            runCatching { recognizer.startListening(intent) }.onFailure {
                hasPreview = true
                voiceError = appStr(
                    R.string.ag_voice_mic_failed,
                    "Could not start microphone: %1\$s",
                    it.message.orEmpty(),
                )
            }
        }
    }

    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startListening()
        else {
            hasPreview = true
            voiceError = appStr(R.string.ag_voice_perm_denied, "Audio recording permission not granted.")
        }
    }

    val launchVoice = {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasPerm) startListening()
        else audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MBrowserTokens.ControlShape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.divider, MBrowserTokens.ControlShape)
            .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.ag_voice_input), style = MaterialTheme.typography.titleMedium, color = c.ink)
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = stringResource(R.string.ag_close_panel_desc),
                onClick = onClose,
            )
        }

        if (isRecording) {
            val dotAlpha = if (reducedMotion) 1f else {
                val transition = rememberInfiniteTransition(label = "voicePulse")
                transition.animateFloat(
                    initialValue = 1f,
                    targetValue = 0.35f,
                    animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
                    label = "pulse",
                ).value
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .alpha(dotAlpha)
                        .clip(CircleShape)
                        .background(c.error),
                )
                Text(stringResource(R.string.ag_voice_recording), style = MaterialTheme.typography.bodySmall, color = c.error)
            }
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_stop),
                    icon = MBrowserIcons.Stop,
                    onClick = {
                        recognizer?.stopListening()
                        isRecording = false
                        hasPreview = true
                    },
                )
            }
        } else if (hasPreview) {
            voiceError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = c.error)
            }
            MBrowserTextField(
                label = stringResource(R.string.ag_voice_transcript),
                value = transcript,
                onValueChange = { transcript = it },
                singleLine = false,
                minLines = 2,
                maxLines = 4,
            )
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.ag_voice_insert),
                    enabled = transcript.isNotBlank(),
                    onClick = { onInsertText(transcript.trim()) },
                )
                MBrowserTextButton(
                    label = stringResource(R.string.ag_voice_retry),
                    onClick = { launchVoice() },
                )
            }
        } else {
            Text(
                text = stringResource(R.string.ag_voice_hint),
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.ag_voice_record_btn),
                    icon = MBrowserIcons.Mic,
                    onClick = { launchVoice() },
                )
            }
        }
    }
}
