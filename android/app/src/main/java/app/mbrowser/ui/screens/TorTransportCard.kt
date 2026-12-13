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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
                        text = "Режим Tor (Orbot SOCKS5)",
                        style = MaterialTheme.typography.titleMedium,
                        color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    val (tagLabel, tagTone) = when {
                        torGlobalActive -> "Tor активен" to SemanticTone.PRIVATE
                        torIncognitoActive -> "В инкогнито" to SemanticTone.POSITIVE
                        else -> "Выключен" to SemanticTone.NEUTRAL
                    }
                    StatusTag(tagLabel, tagTone)
                }
                Text(
                    text = "Маршрутизация трафика и DNS через локальный Orbot (127.0.0.1:9050) " +
                        "с включённым Kill Switch и усиленным анти-фингерпринтом WebRTC/Client Hints.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
                val orbotSummary = if (torState.orbotInstalled) "Orbot установлен" else "Orbot не установлен"
                val probeSummary = torState.lastProbe?.detail ?: "Нажмите «Проверить» для опроса 127.0.0.1:9050"
                Text(
                    text = "$orbotSummary · $probeSummary",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (torState.lastProbe?.reachable == true) c.ink else c.inkSecondary,
                )
                MBrowserActionsRow {
                    if (torGlobalActive || torIncognitoActive) {
                        MBrowserSecondaryButton(
                            label = "Отключить Tor",
                            icon = MBrowserIcons.Close,
                            onClick = { viewModel.tor.disableTorMode() },
                        )
                    }
                    if (!torGlobalActive) {
                        MBrowserPrimaryButton(
                            label = "Включить Tor",
                            icon = MBrowserIcons.Private,
                            onClick = { viewModel.tor.enableTorMode(incognitoOnly = false) },
                        )
                    }
                    if (!torIncognitoActive || torGlobalActive) {
                        MBrowserSecondaryButton(
                            label = "Только инкогнито",
                            icon = MBrowserIcons.Shield,
                            onClick = { viewModel.tor.enableTorMode(incognitoOnly = true) },
                        )
                    }
                    MBrowserSecondaryButton(
                        label = if (torState.isChecking) "Проверка…" else "Проверить",
                        icon = MBrowserIcons.Refresh,
                        enabled = !torState.isChecking,
                        onClick = { viewModel.tor.refreshStatus() },
                    )
                    MBrowserSecondaryButton(
                        label = if (torState.orbotInstalled) "Открыть Orbot" else "Скачать Orbot",
                        icon = MBrowserIcons.Route,
                        onClick = { viewModel.tor.openOrbot(context) },
                    )
                }
            }
        }

        if (LocalNetworkAccessHelper.requiresRuntimePermission() && !lanGranted) {
            StatusBox(
                title = "Доступ к локальной сети (Android 17)",
                detail = "Разрешите ACCESS_LOCAL_NETWORK для подключения к LAN-прокси и домашним OPDS-серверам.",
                tone = SemanticTone.WARNING,
            )
            MBrowserSecondaryButton(
                label = "Разрешить локальную сеть",
                icon = MBrowserIcons.Settings,
                onClick = { lanLauncher.launch(LocalNetworkAccessHelper.PERMISSION_ACCESS_LOCAL_NETWORK) },
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}
