@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun LocalModelImportSheet(
    viewModel: MBrowserViewModel,
    onDismiss: () -> Unit,
) {
    var nameInput by remember { mutableStateOf("") }
    var urlInput by remember { mutableStateOf("") }
    var shaInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val pickGguf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.translation.localLlms.importFromUri(uri, nameInput.trim().takeIf { it.isNotEmpty() })
            onDismiss()
        }
    }

    MBrowserBottomSheet(title = stringResource(R.string.llm_import_title), onDismiss = onDismiss) {
        Text(
            text = stringResource(R.string.llm_import_lead),
            style = MaterialTheme.typography.bodySmall,
            color = MBrowserColors.inkSecondary,
        )
        MBrowserTextField(
            value = nameInput,
            onValueChange = { nameInput = it },
            label = stringResource(R.string.llm_display_name_opt),
        )
        MBrowserSecondaryButton(
            label = stringResource(R.string.llm_pick_gguf),
            icon = MBrowserIcons.File,
            onClick = { pickGguf.launch(arrayOf("*/*")) },
        )
        MBrowserTextField(
            value = urlInput,
            onValueChange = {
                urlInput = it
                errorMsg = null
            },
            label = stringResource(R.string.llm_https_url_label),
            placeholder = "https://huggingface.co/.../model.gguf",
        )
        MBrowserTextField(
            value = shaInput,
            onValueChange = { shaInput = it.trim().lowercase() },
            label = stringResource(R.string.llm_sha256_opt),
            placeholder = stringResource(R.string.llm_sha256_hint),
        )
        val err = errorMsg
        if (err != null) {
            Text(text = err, style = MaterialTheme.typography.bodySmall, color = MBrowserColors.error)
        }
        val httpsOnlyErr = stringResource(R.string.llm_https_only_err)
        MBrowserActionsRow {
            MBrowserPrimaryButton(
                label = stringResource(R.string.llm_download_https),
                icon = MBrowserIcons.Download,
                onClick = {
                    val trimmedUrl = urlInput.trim()
                    if (!trimmedUrl.startsWith("https://", ignoreCase = true)) {
                        errorMsg = httpsOnlyErr
                        return@MBrowserPrimaryButton
                    }
                    viewModel.translation.localLlms.downloadFromHttpsUrl(
                        rawUrl = trimmedUrl,
                        customDisplayName = nameInput.trim().takeIf { it.isNotEmpty() },
                        expectedSha256 = shaInput.trim().takeIf { it.isNotEmpty() },
                    )
                    onDismiss()
                },
            )
            MBrowserTextButton(label = stringResource(R.string.common_cancel), onClick = onDismiss)
        }
    }
}
