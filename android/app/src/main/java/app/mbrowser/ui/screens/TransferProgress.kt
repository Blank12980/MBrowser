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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.data.DownloadTaskEntry
import app.mbrowser.engine.downloadProgress
import app.mbrowser.engine.formatTransferBytes
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.ArchiveProgress

@Composable
internal fun TransferProgress(archive: ArchiveProgress?, download: DownloadTaskEntry?, onDownloads: () -> Unit) {
    if (archive == null && download == null) return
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
                title = "Сохранение страницы",
                subtitle = item.title,
                detail = item.phase,
                progress = item.progress,
                icon = MBrowserIcons.Archive,
                stageIndex = stage,
                stageLabels = listOf("Сбор", "Ресурсы", "Сохранение"),
            )
        }
        download?.let { entry ->
            val progress = downloadProgress(entry)
            val byteSummary = buildString {
                append(formatTransferBytes(entry.downloadedBytes))
                if (entry.totalBytes > 0) append(" / ${formatTransferBytes(entry.totalBytes)}")
            }
            TransferCard(
                cardKey = "download-${entry.id}",
                title = "Скачивание файла",
                subtitle = entry.filename,
                detail = byteSummary,
                progress = progress,
                icon = MBrowserIcons.Download,
                actionLabel = "Загрузки",
                onAction = onDownloads,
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
                    if (expanded) "Свернуть уведомление" else "Развернуть уведомление",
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
            .height(if (expanded) 4.dp else 3.dp)
        if (progress == null) {
            LinearProgressIndicator(barModifier, color = c.accent, trackColor = c.surfaceQuiet)
        } else {
            LinearProgressIndicator(
                progress = { animated },
                modifier = barModifier,
                color = c.accent,
                trackColor = c.surfaceQuiet,
            )
        }
    }
}
