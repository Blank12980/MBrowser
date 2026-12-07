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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationPhase
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.ResolvedBookTtsPipeline
import app.mbrowser.engine.book.SleepTimerOption
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserDisclosure
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag
import java.util.Locale

private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L
private const val MB_DIVISOR = 1024.0 * 1024.0
private val BUFFER_MINUTE_PRESETS = listOf(1, 2, 3, 5, 10, 15)
private val SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

private fun formatAudioMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}

private fun formatBytesCompact(bytes: Long): String = when {
    bytes < BYTES_PER_KB -> "$bytes Б"
    bytes < BYTES_PER_MB -> "${bytes / BYTES_PER_KB} КБ"
    else -> String.format(Locale.US, "%.1f МБ", bytes / MB_DIVISOR)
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
    val chapterLabel = sectionTitle.ifBlank { "Глава ${narrationState.sectionIndex + 1}" }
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
                    contentDescription = if (isPlaying) "Пауза" else "Воспроизвести",
                    onClick = { controller.togglePlayPause() },
                    tint = c.accent,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                val statusTitle = when {
                    narrationState.phase == BookNarrationPhase.PREPARING_MARKUP -> "Разметка скиллом…"
                    narrationState.phase == BookNarrationPhase.SYNTHESIZING -> "Синтез речи…"
                    narrationState.phase == BookNarrationPhase.ERROR -> narrationState.errorMessage ?: "Ошибка озвучки"
                    narrationState.isBuffering -> "Буферизация · Чанк ${narrationState.chunkIndex + 1}/$totalChunks"
                    narrationState.phase == BookNarrationPhase.IDLE && narrationState.hasSavedPosition -> {
                        val posText = if (narrationState.positionMs > 0L) " · ${formatAudioMs(narrationState.positionMs)}" else ""
                        "Продолжить · Чанк ${narrationState.chunkIndex + 1}/$totalChunks$posText"
                    }
                    narrationState.phase == BookNarrationPhase.IDLE -> "Озвучка · $chapterLabel"
                    else -> {
                        val chunkLabel = "Чанк ${narrationState.chunkIndex + 1}/$totalChunks"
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
                val subtitle = remember(
                    chapterLabel,
                    narrationState.bufferedAheadMs,
                    narrationState.isReserveSynthesizing,
                    narrationState.sleepTimerOption,
                    narrationState.sleepTimerRemainingMs,
                ) {
                    buildList {
                        add(chapterLabel)
                        if (narrationState.bufferedAheadMs >= 5_000L) {
                            val arrow = if (narrationState.isReserveSynthesizing) "↑" else ""
                            add("Запас +${formatAudioMs(narrationState.bufferedAheadMs)}$arrow")
                        } else if (narrationState.isReserveSynthesizing) {
                            add("Готовим запас…")
                        }
                        when {
                            narrationState.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER -> add("Сон: конец гл.")
                            narrationState.sleepTimerRemainingMs > 0L -> add("Сон ${formatAudioMs(narrationState.sleepTimerRemainingMs)}")
                        }
                    }.joinToString(" · ")
                }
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
                    .clickable { controller.skipByMs(-15_000L) }
                    .padding(horizontal = 7.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "-15с",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = c.ink,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.SkipNext,
                contentDescription = "Следующий чанк",
                onClick = { controller.nextChunk() },
            )
            val speedText = String.format(Locale.US, "%.2g×", narrationState.playbackSpeed)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.surfaceQuiet)
                    .clickable {
                        val speeds = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 0.75f)
                        val curIdx = speeds.indexOfFirst { kotlin.math.abs(it - narrationState.playbackSpeed) < 0.05f }
                        val nextSpeed = speeds[(curIdx + 1) % speeds.size]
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
                contentDescription = "Скрыть плеер",
                onClick = onCloseBar,
            )
        }
    }
}

@Composable
internal fun BookNarrationSheet(
    narrationState: BookNarrationState,
    sectionTitle: String,
    currentParagraphIndex: Int,
    ttsModels: List<AiModelConfig>,
    availableVoices: List<TtsVoice> = emptyList(),
    activePipeline: ResolvedBookTtsPipeline?,
    controller: BookNarrationController,
    onOpenModelsSettings: () -> Unit,
    onDismiss: () -> Unit,
    currentSectionIndex: Int = narrationState.sectionIndex,
    currentSectionTitle: String = "",
) {
    val c = MBrowserColors
    var confirmClearCache by remember { mutableStateOf(false) }

    MBrowserBottomSheet(title = "Озвучка книги", onDismiss = onDismiss) {
        if (ttsModels.isEmpty() || activePipeline == null) {
            StatusBox(
                title = "TTS-модель не настроена",
                detail = "Добавьте модель с ролью «TTS (Текст в речь)» (например Fish Audio или OpenAI TTS) " +
                    "в разделе «Модели ИИ». При желании прикрепите к ней скилл разметки (*.md).",
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = "Открыть Модели ИИ",
                    onClick = {
                        onDismiss()
                        onOpenModelsSettings()
                    },
                )
            }
            return@MBrowserBottomSheet
        }

        val isPlaying = narrationState.phase == BookNarrationPhase.PLAYING
        val isBusy = narrationState.phase == BookNarrationPhase.PREPARING_MARKUP ||
            narrationState.phase == BookNarrationPhase.SYNTHESIZING
        val totalChunks = narrationState.totalChunksInSection.coerceAtLeast(1)
        val spokenChapterLabel = sectionTitle.ifBlank { "Глава ${narrationState.sectionIndex + 1}" }

        if (narrationState.phase == BookNarrationPhase.ERROR) {
            StatusBox(
                title = "Ошибка озвучки",
                detail = narrationState.errorMessage ?: "Не удалось озвучить фрагмент",
                tone = SemanticTone.ERROR,
            )
        }

        // Now-playing / saved-moment playback card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.surfaceQuiet)
                .border(1.dp, c.divider, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = spokenChapterLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val posSubtitle = buildString {
                        append("Чанк ${narrationState.chunkIndex + 1} из $totalChunks")
                        if (narrationState.currentChunkEmotion.isNotBlank()) {
                            append(" · ")
                            append(narrationState.currentChunkEmotion)
                        }
                    }
                    Text(
                        text = posSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val phaseBadgeText = when {
                    narrationState.isBuffering -> "Буферизация…"
                    narrationState.phase == BookNarrationPhase.PREPARING_MARKUP -> "Разметка…"
                    narrationState.phase == BookNarrationPhase.SYNTHESIZING -> "Синтез…"
                    narrationState.phase == BookNarrationPhase.PLAYING -> "Играет"
                    narrationState.phase == BookNarrationPhase.PAUSED -> "Пауза"
                    narrationState.hasSavedPosition -> "Сохранено"
                    else -> "Готово"
                }
                val badgeTone = when {
                    narrationState.phase == BookNarrationPhase.PLAYING && !narrationState.isBuffering -> SemanticTone.POSITIVE
                    isBusy || narrationState.isBuffering -> SemanticTone.WARNING
                    else -> SemanticTone.NEUTRAL
                }
                StatusTag(text = phaseBadgeText, tone = badgeTone)
            }

            // Smooth slider: drags locally and seeks ONLY on release so streaming never stutters
            if (narrationState.durationMs > 0L) {
                var draggingSliderMs by remember(narrationState.sectionIndex, narrationState.chunkIndex) {
                    mutableStateOf<Float?>(null)
                }
                val maxDur = narrationState.durationMs.toFloat().coerceAtLeast(1f)
                val sliderVal = (draggingSliderMs ?: narrationState.positionMs.toFloat()).coerceIn(0f, maxDur)
                val displayPosMs = sliderVal.toLong()
                Slider(
                    value = sliderVal,
                    onValueChange = { draggingSliderMs = it },
                    onValueChangeFinished = {
                        draggingSliderMs?.let { target -> controller.seekToMs(target.toLong()) }
                        draggingSliderMs = null
                    },
                    valueRange = 0f..maxDur,
                    colors = SliderDefaults.colors(
                        thumbColor = c.accent,
                        activeTrackColor = c.accent,
                        inactiveTrackColor = c.divider,
                    ),
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = formatAudioMs(displayPosMs),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = c.inkSecondary,
                    )
                    Text(
                        text = formatAudioMs(narrationState.durationMs),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = c.inkSecondary,
                    )
                }
            }

            // Main ergonomic audiobook transport row: [Prev] [-15с] [Play/Pause] [+15с] [Next]
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MBrowserIconButton(
                    icon = MBrowserIcons.SkipPrev,
                    contentDescription = "Предыдущий чанк",
                    onClick = { controller.previousChunk() },
                )
                SkipPillButton(label = "-15с", onClick = { controller.skipByMs(-15_000L) })

                val primaryLabel = when {
                    isBusy -> "Стоп"
                    isPlaying -> "Пауза"
                    narrationState.phase == BookNarrationPhase.PAUSED -> "Продолжить"
                    narrationState.hasSavedPosition && narrationState.positionMs > 0L ->
                        "Продолжить · ${formatAudioMs(narrationState.positionMs)}"
                    narrationState.hasSavedPosition -> "Продолжить"
                    else -> "Слушать"
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.accent)
                        .clickable {
                            when {
                                narrationState.phase == BookNarrationPhase.IDLE && narrationState.hasSavedPosition ->
                                    controller.resumeFromSavedPosition()
                                narrationState.phase == BookNarrationPhase.IDLE ->
                                    controller.startFrom(currentSectionIndex, currentParagraphIndex)
                                else ->
                                    controller.togglePlayPause()
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (isBusy || narrationState.isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = c.onAccent,
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) MBrowserIcons.Pause else MBrowserIcons.Play,
                            contentDescription = null,
                            tint = c.onAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = primaryLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = c.onAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                SkipPillButton(label = "+15с", onClick = { controller.skipByMs(15_000L) })
                MBrowserIconButton(
                    icon = MBrowserIcons.SkipNext,
                    contentDescription = "Следующий чанк",
                    onClick = { controller.nextChunk() },
                )
            }

            if (narrationState.hasSavedPosition &&
                (narrationState.phase == BookNarrationPhase.IDLE || narrationState.sectionIndex != currentSectionIndex)
            ) {
                val targetChapterName = currentSectionTitle.ifBlank { "Глава ${currentSectionIndex + 1}" }
                MBrowserTextButton(
                    label = "Слушать с открытого места ($targetChapterName)",
                    icon = MBrowserIcons.Play,
                    onClick = { controller.startFrom(currentSectionIndex, currentParagraphIndex) },
                )
            }
        }

        // Live reserve meter + configurable multi-minute reserve presets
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
                    text = "Запас озвучки вперёд",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.inkSecondary,
                )
                val reserveSummary = buildString {
                    append("${formatAudioMs(narrationState.bufferedAheadMs)} / ${narrationState.bufferAheadMinutes}:00")
                    if (narrationState.bufferedAheadChunks > 0) {
                        append(" · ${narrationState.bufferedAheadChunks} ч.")
                    }
                    if (narrationState.isReserveSynthesizing) {
                        append(" · докачка…")
                    }
                }
                Text(
                    text = reserveSummary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (narrationState.isReserveSynthesizing) c.accent else c.inkSecondary,
                )
            }
            MBrowserProgressBar(
                progress = reserveFraction,
                height = 5.dp,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BUFFER_MINUTE_PRESETS.forEach { mins ->
                    val active = narrationState.bufferAheadMinutes == mins
                    SelectableChip(
                        label = "$mins мин",
                        active = active,
                        onClick = { controller.setBufferAheadMinutes(mins) },
                    )
                }
            }
        }

        // Speed selector chips
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Скорость воспроизведения",
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SPEED_PRESETS.forEach { sp ->
                    val active = kotlin.math.abs(narrationState.playbackSpeed - sp) < 0.05f
                    SelectableChip(
                        label = String.format(Locale.US, "%.2g×", sp),
                        active = active,
                        monospace = true,
                        onClick = { controller.setSpeed(sp) },
                    )
                }
            }
        }

        // Sleep timer selector chips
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
                    text = "Таймер сна",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.inkSecondary,
                )
                val timerHint = when {
                    narrationState.sleepTimerOption == SleepTimerOption.END_OF_CHAPTER -> "Пауза в конце главы"
                    narrationState.sleepTimerRemainingMs > 0L -> "Осталось ${formatAudioMs(narrationState.sleepTimerRemainingMs)}"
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

        HorizontalDivider(thickness = 1.dp, color = c.divider)

        // Model & voice pickers
        if (ttsModels.size > 1) {
            val selectedName = activePipeline.ttsModel.displayName
            MBrowserSelectField(
                label = "Модель озвучки",
                options = ttsModels.map { it.displayName },
                selected = selectedName,
                onSelect = { chosen ->
                    ttsModels.firstOrNull { it.displayName == chosen }?.let {
                        controller.setSelectedTtsModelId(it.id)
                    }
                },
            )
        }

        if (availableVoices.isNotEmpty()) {
            val nameCounts = availableVoices.groupingBy { it.name }.eachCount()
            val voiceLabels = availableVoices.associate { v ->
                val label = if ((nameCounts[v.name] ?: 0) > 1) "${v.name} (${v.voiceId.take(10)})" else v.name
                v.id to label
            }
            val voiceSubtitles = availableVoices.associate { v ->
                val label = voiceLabels.getValue(v.id)
                val sub = buildString {
                    append("ID: ")
                    append(v.voiceId)
                    if (v.description.isNotBlank()) {
                        append(" · ")
                        append(v.description)
                    }
                }
                label to sub
            }
            val selectedVoiceLabel = activePipeline.voice?.id?.let { voiceLabels[it] }
                ?: voiceLabels.getValue(availableVoices.first().id)
            MBrowserSelectField(
                label = "Голос",
                options = availableVoices.map { voiceLabels.getValue(it.id) },
                selected = selectedVoiceLabel,
                optionSubtitles = voiceSubtitles,
                onSelect = { chosen ->
                    availableVoices.firstOrNull { voiceLabels[it.id] == chosen }?.let {
                        controller.setSelectedVoiceId(it.id)
                    }
                },
            )
            activePipeline.voice?.description?.takeIf { it.isNotBlank() }?.let { desc ->
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }

        val pipelineSummary = buildString {
            append("Модель: ${activePipeline.ttsModel.displayName}")
            if (activePipeline.effectiveVoiceLabel.isNotBlank()) {
                append(" · Голос: ${activePipeline.effectiveVoiceLabel}")
            }
            if (activePipeline.skillName.isNotBlank()) {
                append("\nСкилл: ${activePipeline.skillName}")
                val llmEp = activePipeline.llmEndpoint
                if (llmEp != null) {
                    append(" · Разметка: ${llmEp.modelId}")
                } else {
                    append(" · Нет доступной LLM-модели для разметки")
                }
            } else {
                append("\nСкилл *.md не прикреплён — текст синтезируется напрямую")
            }
        }
        StatusBox(
            title = "Активный конвейер озвучки",
            detail = pipelineSummary,
            tone = SemanticTone.NEUTRAL,
        )

        if (activePipeline.skillContent.isNotBlank()) {
            if (activePipeline.llmEndpoint != null) {
                MBrowserToggleRow(
                    title = "Разметка скиллом (LLM → инструмент TTS)",
                    subtitle = "Текстовая модель расставит теги по ${activePipeline.skillName.ifBlank { "скиллу" }}",
                    checked = narrationState.useSkillMarkup,
                    onCheckedChange = { controller.setUseSkillMarkup(it) },
                )
            } else {
                Text(
                    text = "Для работы скилла ${activePipeline.skillName.ifBlank { "*.md" }} добавьте включённую текстовую модель (LLM).",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.warning,
                )
            }
        }

        MBrowserToggleRow(
            title = "Автопрокрутка к читаемому абзацу",
            checked = narrationState.autoScrollText,
            onCheckedChange = { controller.setAutoScroll(it) },
            showBottomDivider = false,
        )

        // Current chunk markup preview & regenerate
        if (narrationState.currentChunkMarkedText.isNotBlank()) {
            MBrowserDisclosure(
                title = buildString {
                    append("Разметка чанка")
                    if (narrationState.currentChunkEmotion.isNotBlank()) {
                        append(" · ")
                        append(narrationState.currentChunkEmotion)
                    }
                },
            ) {
                Text(
                    text = narrationState.currentChunkMarkedText,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.ink,
                )
                Spacer(Modifier.height(8.dp))
                MBrowserTextButton(
                    label = "Переозвучить чанк",
                    icon = MBrowserIcons.Refresh,
                    onClick = { controller.regenerateCurrentChunk() },
                )
            }
        }

        // Cached chunks & chapter pregeneration
        val cachedInSec = narrationState.cachedChunkIndices.size
        val cachedBytesLabel = formatBytesCompact(narrationState.totalBookCachedBytes)
        val cacheDetail = "В главе сохранено $cachedInSec из $totalChunks · " +
            "всего по книге ${narrationState.totalBookCachedChunks} чанков ($cachedBytesLabel)"
        Text(
            text = cacheDetail,
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        if (narrationState.chapterPregenActive) {
            val done = narrationState.chapterPregenDone
            val total = narrationState.chapterPregenTotal.coerceAtLeast(1)
            LinearProgressIndicator(
                progress = { (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = c.accent,
                trackColor = c.surfaceQuiet,
            )
            Text(
                text = "Фоновая озвучка главы: $done / $total",
                style = MaterialTheme.typography.labelSmall,
                color = c.accent,
            )
        }
        MBrowserActionsRow {
            MBrowserSecondaryButton(
                label = if (narrationState.chapterPregenActive) "Остановить фоновую озвучку" else "Озвучить всю главу",
                onClick = { controller.pregenerateCurrentChapter() },
            )
            if (narrationState.totalBookCachedChunks > 0) {
                if (!confirmClearCache) {
                    MBrowserTextButton(
                        label = "Очистить кэш",
                        onClick = { confirmClearCache = true },
                    )
                } else {
                    MBrowserDangerButton(
                        label = "Подтвердить очистку",
                        onClick = {
                            confirmClearCache = false
                            controller.clearBookAudioCache()
                        },
                    )
                }
            }
            MBrowserTextButton(
                label = "Настроить TTS",
                onClick = {
                    onDismiss()
                    onOpenModelsSettings()
                },
            )
        }
    }
}

@Composable
private fun SkipPillButton(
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
private fun SelectableChip(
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
