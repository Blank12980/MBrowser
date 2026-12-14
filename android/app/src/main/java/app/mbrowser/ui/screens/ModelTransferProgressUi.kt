package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.formatTransferBytes
import app.mbrowser.engine.formatTransferTime
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import kotlinx.coroutines.delay

@Composable
internal fun ModelDownloadProgressCard(
    transfer: ModelTransferProgress,
    onPause: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.accentQuiet)
            .border(1.dp, c.accent, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = transfer.label,
                style = MaterialTheme.typography.titleMedium,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.size(8.dp))
            StatusTag(
                text = transfer.percent?.let { "$it%" } ?: transfer.phase.label,
                tone = SemanticTone.NEUTRAL,
            )
        }
        ModelDownloadProgressTelemetry(transfer = transfer)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MBrowserTextButton(label = stringResource(R.string.tr_back_to_models), onClick = onOpenCatalog)
            if (onPause != null) {
                MBrowserSecondaryButton(
                    label = stringResource(if (transfer.isImport) R.string.common_stop else R.string.common_pause),
                    onClick = onPause,
                )
            }
        }
    }
}

@Composable
internal fun ModelDownloadProgressTelemetry(transfer: ModelTransferProgress) {
    val c = MBrowserColors
    var elapsedSec by remember(transfer.startedAtMs) { mutableIntStateOf(0) }
    if (transfer.indeterminate) {
        LaunchedEffect(transfer.startedAtMs) {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - transfer.startedAtMs) / 1000L).toInt().coerceAtLeast(0)
                delay(1000L)
            }
        }
    }
    MBrowserProgressBar(progress = transfer.fraction, height = 8.dp, color = c.accent, trackColor = c.surface)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val leftSummary = if (transfer.indeterminate) {
            stringResource(R.string.tr_play_phase, transfer.phase.label, elapsedSec)
        } else {
            val speedFmt = if (transfer.speedBytesPerSec > 0L) {
                stringResource(R.string.tr_speed_bps, formatTransferBytes(transfer.speedBytesPerSec))
            } else null
            buildString {
                append(transfer.phase.label)
                if (transfer.totalBytes > 0L) {
                    val downloaded = formatTransferBytes(transfer.downloadedBytes)
                    val total = formatTransferBytes(transfer.totalBytes)
                    append(" · $downloaded / $total")
                }
                if (speedFmt != null) append(speedFmt)
                transfer.etaSeconds?.takeIf { it > 0L }?.let { eta ->
                    append(" · ~${formatTransferTime(eta)}")
                }
            }
        }
        Text(
            text = leftSummary,
            style = MaterialTheme.typography.labelMedium,
            color = c.ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        transfer.percent?.let { pct ->
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = c.accent,
            )
        }
    }
    if (transfer.totalFiles > 1 && transfer.currentFileName.isNotBlank()) {
        Text(
            text = stringResource(R.string.tr_file_progress, transfer.currentFileIndex, transfer.totalFiles, transfer.currentFileName),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun RecommendedCoreBundleBanner(
    missingCount: Int,
    totalCount: Int,
    offlineOnly: Boolean,
    onDownload: () -> Unit,
) {
    StatusBox(
        title = stringResource(R.string.tr_core_pack_title, missingCount, totalCount),
        detail = stringResource(R.string.tr_core_pack_sub),
        tone = SemanticTone.NEUTRAL,
    )
    MBrowserActionsRow(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        MBrowserSecondaryButton(
            label = stringResource(R.string.tr_core_pack_btn),
            enabled = !offlineOnly,
            onClick = onDownload,
        )
    }
}
