package app.mbrowser.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTokens

@Composable
internal fun BiometricLockGate(
    title: String,
    subtitle: String,
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
            .padding(24.dp)
            .testTag(MBrowserTestTags.BIOMETRIC_LOCK_GATE),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 420.dp),
            shape = MBrowserTokens.ComposerShape,
            color = c.surface,
            border = BorderStroke(c.controlBorderWidth, c.divider),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = MBrowserIcons.Site,
                    contentDescription = null,
                    tint = c.accent,
                    modifier = Modifier.size(34.dp),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                MBrowserPrimaryButton(
                    label = stringResource(R.string.biometric_unlock),
                    icon = MBrowserIcons.Key,
                    onClick = onUnlock,
                    modifier = Modifier.testTag(MBrowserTestTags.BIOMETRIC_UNLOCK_BUTTON),
                )
            }
        }
    }
}
