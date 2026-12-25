package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.engine.WebAllowPromptKind
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.flow.StateFlow

@Composable
fun WebPromptHost(
    promptFlow: StateFlow<WebPromptRequest?>,
    onClearPrompt: (String) -> Unit,
) {
    val prompt by promptFlow.collectAsStateWithLifecycle()
    val req = prompt ?: return
    androidx.compose.runtime.key(req.id) {
        when (req) {
            is WebPromptRequest.Choice -> WebChoicePromptSheet(req, onClearPrompt)
            is WebPromptRequest.DateTime -> WebDateTimePromptSheet(req, onClearPrompt)
            is WebPromptRequest.Color -> WebColorPromptSheet(req, onClearPrompt)
            is WebPromptRequest.Alert -> WebAlertPromptSheet(req, onClearPrompt)
            is WebPromptRequest.Confirm -> WebConfirmPromptSheet(req, onClearPrompt)
            is WebPromptRequest.TextInput -> WebTextPromptSheet(req, onClearPrompt)
            is WebPromptRequest.Auth -> WebAuthPromptSheet(req, onClearPrompt)
            is WebPromptRequest.AllowOrDenyPrompt -> WebAllowDenyPromptSheet(req, onClearPrompt)
        }
    }
}

@Composable
private fun WebAlertPromptSheet(
    request: WebPromptRequest.Alert,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            ) {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.prompt_got_it),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = dismiss,
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyLarge,
                color = c.ink,
            )
        }
    }
}

@Composable
private fun WebConfirmPromptSheet(
    request: WebPromptRequest.Confirm,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onConfirm(false)
                    },
                )
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_confirm),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onConfirm(true)
                    },
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyLarge,
                color = c.ink,
            )
        }
    }
}

@Composable
private fun WebTextPromptSheet(
    request: WebPromptRequest.TextInput,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    var value by remember(request.id) { mutableStateOf(request.defaultValue) }
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    val submit: () -> Unit = {
        onClearPrompt(request.id)
        request.onConfirm(value)
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = dismiss,
                )
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_done),
                    modifier = Modifier.weight(1f),
                    onClick = submit,
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }
        MBrowserTextField(
            value = value,
            onValueChange = { value = it },
            placeholder = stringResource(R.string.prompt_enter_text),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
    }
}

@Composable
private fun WebAuthPromptSheet(
    request: WebPromptRequest.Auth,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    var username by remember(request.id) { mutableStateOf(request.initialUsername) }
    var password by remember(request.id) { mutableStateOf(request.initialPassword) }
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }
    val submit: () -> Unit = {
        onClearPrompt(request.id)
        if (request.onlyPassword) {
            request.onConfirmPasswordOnly(password)
        } else {
            request.onConfirmCredentials(username, password)
        }
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_cancel),
                    modifier = Modifier.weight(1f),
                    onClick = dismiss,
                )
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_sign_in),
                    modifier = Modifier.weight(1f),
                    onClick = submit,
                )
            }
        },
    ) {
        if (request.previousFailed) {
            StatusBox(
                title = stringResource(R.string.prompt_auth_rejected),
                detail = stringResource(R.string.prompt_auth_rejected_sub),
                tone = SemanticTone.ERROR,
            )
        }
        if (request.hostUri.isNotBlank()) {
            Text(
                text = request.hostUri,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyMedium,
                color = c.ink,
            )
        }
        if (!request.onlyPassword) {
            MBrowserTextField(
                value = username,
                onValueChange = { username = it },
                label = stringResource(R.string.prompt_username_label),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
        }
        MBrowserTextField(
            value = password,
            onValueChange = { password = it },
            label = stringResource(R.string.prompt_password_label),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
    }
}

@Composable
private fun WebAllowDenyPromptSheet(
    request: WebPromptRequest.AllowOrDenyPrompt,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val (denyLabel, allowLabel) = when (request.kind) {
        WebAllowPromptKind.BEFORE_UNLOAD ->
            stringResource(R.string.common_stay) to stringResource(R.string.common_leave)
        WebAllowPromptKind.REPOST_CONFIRM ->
            stringResource(R.string.common_cancel) to stringResource(R.string.common_retry)
        WebAllowPromptKind.POPUP ->
            stringResource(R.string.prompt_block) to stringResource(R.string.common_allow)
    }
    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(
                    label = denyLabel,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onDecision(false)
                    },
                )
                MBrowserPrimaryButton(
                    label = allowLabel,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onClearPrompt(request.id)
                        request.onDecision(true)
                    },
                )
            }
        },
    ) {
        if (request.message.isNotBlank()) {
            Text(
                text = request.message,
                style = MaterialTheme.typography.bodyLarge,
                color = c.ink,
            )
        }
    }
}
