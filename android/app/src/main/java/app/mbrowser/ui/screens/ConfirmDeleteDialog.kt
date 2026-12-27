package app.mbrowser.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox

@Composable
internal fun ConfirmDeleteDialog(
    title: String,
    detail: String,
    confirmLabel: String = stringResource(R.string.common_delete),
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(
        title = title,
        onDismiss = onDismiss,
    ) {
        StatusBox(title = title, detail = detail, tone = SemanticTone.ERROR)
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = stringResource(R.string.common_cancel),
                onClick = onDismiss,
            )
            MBrowserDangerButton(
                label = confirmLabel,
                onClick = {
                    onConfirm()
                    onDismiss()
                },
            )
        }
    }
}
