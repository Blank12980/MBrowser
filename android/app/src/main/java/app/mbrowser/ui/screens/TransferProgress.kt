package app.mbrowser.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.downloadProgress
import app.mbrowser.engine.downloadEta
import app.mbrowser.engine.formatTransferBytes
import app.mbrowser.engine.formatTransferTime
import app.mbrowser.engine.translation.ModelTransferProgress
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.viewmodel.ArchiveProgress

@Composable
internal fun TransferProgress(
    archive: ArchiveProgress?,
    download: DownloadTaskEntry?,
    onDownloads: () -> Unit,
    modelTransfers: Collection<ModelTransferProgress>,
    onOpenTranslationModels: () -> Unit,
) {
    if (archive == null && download == null && modelTransfers.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        archive?.let { item ->
            val stage = when {
                item.progress >= 0.78f -> 2
                item.progress >= 0.40f -> 1
                else -> 0
            }
            TransferCard(
                cardKey = "archive-${item.id}",
                title = stringResource(R.string.transfer_saving_page),
                subtitle = item.title,
                detail = item.phase,
                progress = item.progress,
                icon = MBrowserIcons.Archive,
                stageIndex = stage,
                stageLabels = listOf(
                    stringResource(R.string.transfer_step_collect),
                    stringResource(R.string.transfer_step_resources),
                    stringResource(R.string.transfer_step_save),
                ),
            )
        }
        download?.let { entry ->
            val progress = downloadProgress(entry)
            val byteSummary = buildString {
                append(formatTransferBytes(entry.downloadedBytes))
                if (entry.totalBytes > 0) append(" / ${formatTransferBytes(entry.totalBytes)}")
                downloadEta(entry)?.let { append(" · ~${formatTransferTime(it)}") }
            }
            TransferCard(
                cardKey = "download-${entry.id}",
                title = stringResource(R.string.download_notif_active),
                subtitle = entry.filename,
                detail = byteSummary,
                progress = progress,
                icon = MBrowserIcons.Download,
                actionLabel = stringResource(R.string.downloads_channel_name),
                onAction = onDownloads,
            )
        }
        if (modelTransfers.size > 1) {
            TransferCard(
                cardKey = "models",
                title = stringResource(R.string.download_models_title),
                subtitle = stringResource(R.string.transfer_ops_count, modelTransfers.size),
                detail = "",
                progress = null,
                icon = MBrowserIcons.Lang,
                actionLabel = stringResource(R.string.transfer_models_short),
                onAction = onOpenTranslationModels,
            )
        }
        modelTransfers.singleOrNull()?.let { transfer ->
            val speedSuffix = if (transfer.speedBytesPerSec > 0L) {
                stringResource(R.string.transfer_speed_per_sec, formatTransferBytes(transfer.speedBytesPerSec))
            } else {
                ""
            }
            val detail = buildString {
                append(transfer.phase.label)
                if (transfer.totalBytes > 0L) {
                    append(" · ${formatTransferBytes(transfer.downloadedBytes)} / ${formatTransferBytes(transfer.totalBytes)}")
                }
                append(speedSuffix)
                transfer.etaSeconds?.let { append(" · ~${formatTransferTime(it)}") }
            }
            TransferCard(
                cardKey = "model-${transfer.packageId}",
                title = stringResource(
                    if (transfer.isImport) R.string.transfer_import_model else R.string.transfer_download_model,
                ),
                subtitle = transfer.label,
                detail = detail,
                progress = transfer.fraction,
                icon = MBrowserIcons.Lang,
                actionLabel = stringResource(R.string.transfer_models_short),
                onAction = onOpenTranslationModels,
            )
        }
    }
}

@Composable
private fun TransferCard(
    cardKey: String,
    title: String,
    subtitle: String,
    detail: String,
    progress: Float?,
    icon: ImageVector,
    stageIndex: Int? = null,
    stageLabels: List<String> = emptyList(),
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val c = MBrowserColors
    val motion = !LocalReducedMotion.current
    var expanded by rememberSaveable(cardKey) { mutableStateOf(true) }
    val animated by animateFloatAsState(progress ?: 0f, tween(if (motion) 180 else 0), label = "transfer-$cardKey")
    val percent = progress?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
    Column(
        modifier = Modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .clip(MBrowserTokens.ControlShape)
            .background(c.surface)
            .border(1.dp, c.controlOutline, MBrowserTokens.ControlShape),
    ) {
        RuleListRow(
            title = title + if (expanded) "" else percent,
            leadingIcon = icon,
            showChevron = false,
            showBottomDivider = false,
            onClick = { expanded = !expanded },
            trailing = {
                MBrowserIconButton(
                    if (expanded) MBrowserIcons.Collapse else MBrowserIcons.Expand,
                    stringResource(if (expanded) R.string.transfer_collapse_notif else R.string.transfer_expand_notif),
                    onClick = { expanded = !expanded },
                )
            },
        )
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(if (motion) 160 else 0)) + fadeIn(tween(if (motion) 140 else 0)),
            exit = shrinkVertically(tween(if (motion) 130 else 0)) + fadeOut(tween(if (motion) 100 else 0)),
        ) {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (stageIndex != null && stageLabels.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        stageLabels.forEachIndexed { idx, label ->
                            val reached = idx <= stageIndex
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (reached) c.accent else c.divider),
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (reached) c.ink else c.inkSecondary,
                                )
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        detail + percent,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    if (actionLabel != null && onAction != null) {
                        MBrowserTextButton(actionLabel, onClick = onAction)
                    }
                }
            }
        }
        val barModifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (expanded) 16.dp else 0.dp)
            .padding(bottom = if (expanded) 10.dp else 0.dp)
        MBrowserProgressBar(
            progress = if (progress == null) null else animated,
            modifier = barModifier,
            height = if (expanded) 6.dp else 4.dp,
            color = c.accent,
            trackColor = c.surfaceQuiet,
        )
    }
}
