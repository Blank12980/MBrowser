package app.mbrowser.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.DefaultData
import app.mbrowser.engine.LocalNetworkAccessHelper
import app.mbrowser.ui.theme.HairlineCard
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun TorTransportCard(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val torState by viewModel.tor.torState.collectAsStateWithLifecycle()
    val torGlobalActive = state.globalProxyId == DefaultData.TOR_ORBOT_PROXY_ID
    val torIncognitoActive = state.incognitoDefaultProxyId == DefaultData.TOR_ORBOT_PROXY_ID

    var lanGranted by remember { mutableStateOf(LocalNetworkAccessHelper.isGranted(context)) }
    val lanLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        lanGranted = granted || LocalNetworkAccessHelper.isGranted(context)
    }

    LaunchedEffect(Unit) { viewModel.tor.refreshStatus() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HairlineCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.tor_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    val (tagLabel, tagTone) = when {
                        torGlobalActive -> stringResource(R.string.tor_status_active) to SemanticTone.PRIVATE
                        torIncognitoActive -> stringResource(R.string.tor_status_incognito) to SemanticTone.POSITIVE
                        else -> stringResource(R.string.tor_status_off) to SemanticTone.NEUTRAL
                    }
                    StatusTag(tagLabel, tagTone)
                }
                Text(
                    text = stringResource(R.string.tor_detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                val orbotSummary = stringResource(
                    if (torState.orbotInstalled) R.string.tor_orbot_installed else R.string.tor_orbot_not_installed,
                )
                val probeSummary = torState.lastProbe?.detail ?: stringResource(R.string.tor_probe_hint)
                Text(
                    text = "$orbotSummary · $probeSummary",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (torState.lastProbe?.reachable == true) c.ink else c.inkSecondary,
                )
                MBrowserActionsRow {
                    if (torGlobalActive || torIncognitoActive) {
                        MBrowserSecondaryButton(
                            label = stringResource(R.string.tor_disable_btn),
                            icon = MBrowserIcons.Close,
                            onClick = { viewModel.tor.disableTorMode() },
                        )
                    }
                    if (!torGlobalActive) {
                        MBrowserPrimaryButton(
                            label = stringResource(R.string.tor_enable_btn),
                            icon = MBrowserIcons.Private,
                            onClick = { viewModel.tor.enableTorMode(incognitoOnly = false) },
                        )
                    }
                    if (!torIncognitoActive || torGlobalActive) {
                        MBrowserSecondaryButton(
                            label = stringResource(R.string.tor_incognito_only_btn),
                            icon = MBrowserIcons.Shield,
                            onClick = { viewModel.tor.enableTorMode(incognitoOnly = true) },
                        )
                    }
                    MBrowserSecondaryButton(
                        label = stringResource(if (torState.isChecking) R.string.tor_checking else R.string.tor_check_btn),
                        icon = MBrowserIcons.Refresh,
                        enabled = !torState.isChecking,
                        onClick = { viewModel.tor.refreshStatus() },
                    )
                    MBrowserSecondaryButton(
                        label = stringResource(if (torState.orbotInstalled) R.string.tor_open_orbot else R.string.tor_download_orbot),
                        icon = MBrowserIcons.Route,
                        onClick = { viewModel.tor.openOrbot(context) },
                    )
                }
            }
        }

        if (LocalNetworkAccessHelper.requiresRuntimePermission() && !lanGranted) {
            StatusBox(
                title = stringResource(R.string.lan_access_title),
                detail = stringResource(R.string.lan_access_sub),
                tone = SemanticTone.WARNING,
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.lan_allow_btn),
                icon = MBrowserIcons.Settings,
                onClick = { lanLauncher.launch(LocalNetworkAccessHelper.PERMISSION_ACCESS_LOCAL_NETWORK) },
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}
