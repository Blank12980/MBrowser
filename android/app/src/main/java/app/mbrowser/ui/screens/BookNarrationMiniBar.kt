@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationPhase
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.SleepTimerOption
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserProgressBar
import java.util.Locale

private const val MS_PER_SECOND = 1000L
private const val SECONDS_PER_MINUTE = 60L
private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L
private const val MB_DIVISOR = 1024.0 * 1024.0
private const val SKIP_BACK_MS = -15_000L
private const val RESERVE_MIN_VISIBLE_MS = 5_000L
private const val SPEED_STEP_EPSILON = 0.05f
private val MINI_BAR_SPEED_CYCLE = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 0.75f)
private val BUFFER_MINUTE_PRESETS = listOf(1, 2, 3, 5, 10, 15)
private val SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

internal fun formatAudioMs(ms: Long): String {
    val totalSec = (ms / MS_PER_SECOND).coerceAtLeast(0L)
    val min = totalSec / SECONDS_PER_MINUTE
    val sec = totalSec % SECONDS_PER_MINUTE
    return String.format(Locale.US, "%d:%02d", min, sec)
}

internal fun formatBytesCompact(bytes: Long): String = when {
    bytes < BYTES_PER_KB -> appStr(R.string.nar_bytes_b, "%1\$d B", bytes.toInt())
    bytes < BYTES_PER_MB -> appStr(R.string.nar_bytes_kb, "%1\$d KB", (bytes / BYTES_PER_KB).toInt())
    else -> appStr(
        R.string.nar_bytes_mb,
        "%1\$s MB",
        String.format(Locale.getDefault(), "%.1f", bytes / MB_DIVISOR),
    )
}

@Composable
internal fun BookNarrationMiniBar(
    narrationState: BookNarrationState,
    sectionTitle: String,
    controller: BookNarrationController,
    onOpenSheet: () -> Unit,
    onCloseBar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val isBusy = narrationState.phase == BookNarrationPhase.PREPARING_MARKUP ||
        narrationState.phase == BookNarrationPhase.SYNTHESIZING ||
        narrationState.isBuffering
    val isPlaying = narrationState.phase == BookNarrationPhase.PLAYING
    val chapterLabel = sectionTitle.ifBlank { stringResource(R.string.nar_chapter_n, narrationState.sectionIndex + 1) }
    val totalChunks = narrationState.totalChunksInSection.coerceAtLeast(1)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(c.surface)
            .clickable(onClick = onOpenSheet),
    ) {
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        if (isBusy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = c.accent,
                trackColor = c.surfaceQuiet,
            )
        } else if (narrationState.durationMs > 0L) {
            val fraction = (narrationState.positionMs.toFloat() / narrationState.durationMs.toFloat()).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = c.accent,
                trackColor = c.surfaceQuiet,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isBusy) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { controller.togglePlayPause() },
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = c.accent,
                    )
                }
            } else {
                MBrowserIconButton(
                    icon = if (isPlaying) MBrowserIcons.Pause else MBrowserIcons.Play,
                    contentDescription = stringResource(if (isPlaying) R.string.common_pause else R.string.common_play),
                    onClick = { controller.togglePlayPause() },
                    tint = c.accent,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                val statusTitle = when {
                    narrationState.phase == BookNarrationPhase.PREPARING_MARKUP ->
                        stringResource(R.string.nar_tagging_skill)
                    narrationState.phase == BookNarrationPhase.SYNTHESIZING ->
                        stringResource(R.string.nar_synthesizing)
                    narrationState.phase == BookNarrationPhase.ERROR ->
                        narrationState.errorMessage ?: stringResource(R.string.nar_error_title)
                    narrationState.isBuffering -> stringResource(
                        R.string.nar_buffering_chunk,
                        narrationState.chunkIndex + 1,
                        totalChunks,
                    )
                    narrationState.phase == BookNarrationPhase.IDLE && narrationState.hasSavedPosition -> {
                        val posText = if (narrationState.positionMs > 0L) " · ${formatAudioMs(narrationState.positionMs)}" else ""
                        stringResource(
                            R.string.nar_resume_chunk_pos,
                            narrationState.chunkIndex + 1,
                            totalChunks,
                            posText,
                        )
                    }
                    narrationState.phase == BookNarrationPhase.IDLE ->
                        stringResource(R.string.nar_playing_chapter, chapterLabel)
                    else -> {
                        val chunkLabel = stringResource(
                            R.string.nar_chunk_short,
                            narrationState.chunkIndex + 1,
                            totalChunks,
                        )
                        val timeLabel = if (narrationState.durationMs > 0L) {
                            " · ${formatAudioMs(narrationState.positionMs)} / ${formatAudioMs(narrationState.durationMs)}"
                        } else ""
                        "$chunkLabel$timeLabel"
                    }
                }
                Text(
                    text = statusTitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (narrationState.phase == BookNarrationPhase.ERROR) c.error else c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildList {
                    add(chapterLabel)
                    if (narrationState.bufferedAheadMs >= RESERVE_MIN_VISIBLE_MS) {
                        val arrow = if (narrationState.isReserveSynthesizing) "↑" else ""
                        add(
                            stringResource(
                                R.string.nar_buffer_ahead_val,
                                formatAudioMs(narrationState.bufferedAheadMs),
                                arrow,
                            ),
                        )
                    } else if (narrationState.isReserveSynthesizing) {
                        add(stringResource(R.string.nar_preparing_buffer))
                    }
                    when {
                        narrationState.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER ->
                            add(stringResource(R.string.nar_sleep_chapter_end))
                        narrationState.sleepTimerRemainingMs > 0L ->
                            add(stringResource(R.string.nar_sleep_remaining_short, formatAudioMs(narrationState.sleepTimerRemainingMs)))
                    }
                }.joinToString(" · ")
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.surfaceQuiet)
                    .clickable { controller.skipByMs(SKIP_BACK_MS) }
                    .padding(horizontal = 7.dp, vertical = 6.dp),
            ) {
                Text(
                    text = stringResource(R.string.nar_rewind_15s),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = c.ink,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.SkipNext,
                contentDescription = stringResource(R.string.nar_next_chunk),
                onClick = { controller.nextChunk() },
            )
            val speedText = String.format(Locale.US, "%.2g×", narrationState.playbackSpeed)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.surfaceQuiet)
                    .clickable {
                        val curIdx = MINI_BAR_SPEED_CYCLE.indexOfFirst {
                            kotlin.math.abs(it - narrationState.playbackSpeed) < SPEED_STEP_EPSILON
                        }
                        val nextSpeed = MINI_BAR_SPEED_CYCLE[(curIdx + 1) % MINI_BAR_SPEED_CYCLE.size]
                        controller.setSpeed(nextSpeed)
                    }
                    .padding(horizontal = 7.dp, vertical = 6.dp),
            ) {
                Text(
                    text = speedText,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = c.ink,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = stringResource(R.string.nar_hide_player),
                onClick = onCloseBar,
            )
        }
    }
}

@Composable
internal fun SkipPillButton(
    label: String,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(c.surface)
            .border(1.dp, c.divider, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            color = c.ink,
        )
    }
}

@Composable
internal fun SelectableChip(
    label: String,
    active: Boolean,
    monospace: Boolean = false,
    onClick: () -> Unit,
) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) c.accent else c.surfaceQuiet)
            .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            style = if (monospace) {
                MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
            } else {
                MaterialTheme.typography.labelMedium
            },
            color = if (active) c.onAccent else c.ink,
        )
    }
}

@Composable
internal fun NarrationControlsSection(
    narrationState: BookNarrationState,
    controller: BookNarrationController,
) {
    val c = MBrowserColors
    val targetReserveMs = narrationState.bufferAheadMinutes.coerceIn(1, 15) * 60_000L
    val reserveFraction = (narrationState.bufferedAheadMs.toFloat() / targetReserveMs.toFloat()).coerceIn(0f, 1f)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.nar_prefetch_label),
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
            )
            val chunksSuffix = if (narrationState.bufferedAheadChunks > 0) {
                stringResource(R.string.nar_chunks_suffix, narrationState.bufferedAheadChunks)
            } else ""
            val prefetchSuffix = if (narrationState.isReserveSynthesizing) {
                stringResource(R.string.nar_prefetching_suffix)
            } else ""
            val reserveSummary = buildString {
                append("${formatAudioMs(narrationState.bufferedAheadMs)} / ${narrationState.bufferAheadMinutes}:00")
                append(chunksSuffix)
                append(prefetchSuffix)
            }
            Text(
                text = reserveSummary,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = if (narrationState.isReserveSynthesizing) c.accent else c.inkSecondary,
            )
        }
        MBrowserProgressBar(progress = reserveFraction, height = 5.dp)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BUFFER_MINUTE_PRESETS.forEach { mins ->
                SelectableChip(
                    label = stringResource(R.string.nar_mins_val, mins),
                    active = narrationState.bufferAheadMinutes == mins,
                    onClick = { controller.setBufferAheadMinutes(mins) },
                )
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.nar_playback_speed),
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SPEED_PRESETS.forEach { sp ->
                SelectableChip(
                    label = String.format(Locale.US, "%.2g×", sp),
                    active = kotlin.math.abs(narrationState.playbackSpeed - sp) < SPEED_STEP_EPSILON,
                    monospace = true,
                    onClick = { controller.setSpeed(sp) },
                )
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.nar_sleep_timer),
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
            )
            val timerHint = when {
                narrationState.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER ->
                    stringResource(R.string.nar_sleep_pause_chapter)
                narrationState.sleepTimerRemainingMs > 0L ->
                    stringResource(R.string.nar_time_remaining, formatAudioMs(narrationState.sleepTimerRemainingMs))
                else -> null
            }
            if (timerHint != null) {
                Text(
                    text = timerHint,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = c.accent,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SleepTimerOption.entries.forEach { opt ->
                SelectableChip(
                    label = opt.label,
                    active = narrationState.sleepTimerOption == opt,
                    onClick = { controller.setSleepTimer(opt) },
                )
            }
        }
    }
}
