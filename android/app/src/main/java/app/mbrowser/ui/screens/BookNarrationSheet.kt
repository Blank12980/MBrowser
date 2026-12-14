@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.book.BookNarrationController
import app.mbrowser.engine.book.BookNarrationPhase
import app.mbrowser.engine.book.BookNarrationState
import app.mbrowser.engine.book.ResolvedBookTtsPipeline
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserDangerButton
import app.mbrowser.ui.theme.MBrowserDisclosure
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.ui.theme.StatusTag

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
    onOpenModelCatalog: (() -> Unit)? = null,
) {
    val c = MBrowserColors
    var confirmClearCache by remember { mutableStateOf(false) }

    MBrowserBottomSheet(title = stringResource(R.string.nar_sheet_title), onDismiss = onDismiss) {
        if (ttsModels.isEmpty() || activePipeline == null) {
            StatusBox(
                title = stringResource(R.string.nar_no_tts_title),
                detail = stringResource(R.string.nar_no_tts_sub),
                tone = SemanticTone.WARNING,
            )
            MBrowserActionsRow {
                MBrowserPrimaryButton(
                    label = stringResource(R.string.nar_open_ai_models),
                    onClick = {
                        onDismiss()
                        onOpenModelsSettings()
                    },
                )
                if (onOpenModelCatalog != null) {
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.nar_install_piper),
                        onClick = {
                            onDismiss()
                            onOpenModelCatalog()
                        },
                    )
                }
            }
            return@MBrowserBottomSheet
        }

        val totalChunks = narrationState.totalChunksInSection.coerceAtLeast(1)
        if (narrationState.phase == BookNarrationPhase.ERROR) {
            StatusBox(
                title = stringResource(R.string.nar_error_title),
                detail = narrationState.errorMessage ?: stringResource(R.string.nar_chunk_failed),
                tone = SemanticTone.ERROR,
            )
        }

        NarrationNowPlayingCard(
            narrationState = narrationState,
            sectionTitle = sectionTitle,
            totalChunks = totalChunks,
            currentSectionIndex = currentSectionIndex,
            currentSectionTitle = currentSectionTitle,
            currentParagraphIndex = currentParagraphIndex,
            controller = controller,
        )
        NarrationControlsSection(
            narrationState = narrationState,
            controller = controller,
        )
        HorizontalDivider(thickness = 1.dp, color = c.divider)
        NarrationPipelineAndCacheSection(
            narrationState = narrationState,
            totalChunks = totalChunks,
            ttsModels = ttsModels,
            availableVoices = availableVoices,
            activePipeline = activePipeline,
            controller = controller,
            confirmClearCache = confirmClearCache,
            onConfirmClearCacheChange = { confirmClearCache = it },
            onOpenModelsSettings = {
                onDismiss()
                onOpenModelsSettings()
            },
        )
    }
}

@Composable
private fun NarrationNowPlayingCard(
    narrationState: BookNarrationState,
    sectionTitle: String,
    totalChunks: Int,
    currentSectionIndex: Int,
    currentSectionTitle: String,
    currentParagraphIndex: Int,
    controller: BookNarrationController,
) {
    val c = MBrowserColors
    val isPlaying = narrationState.phase == BookNarrationPhase.PLAYING
    val isBusy = narrationState.phase == BookNarrationPhase.PREPARING_MARKUP ||
        narrationState.phase == BookNarrationPhase.SYNTHESIZING
    val spokenChapterLabel = sectionTitle.ifBlank { stringResource(R.string.nar_chapter_n, narrationState.sectionIndex + 1) }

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
                    append(stringResource(R.string.nar_chunk_of, narrationState.chunkIndex + 1, totalChunks))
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
            val phaseBadgeText = stringResource(
                when {
                    narrationState.isBuffering -> R.string.nar_status_buffering
                    narrationState.phase == BookNarrationPhase.PREPARING_MARKUP -> R.string.nar_status_tagging
                    narrationState.phase == BookNarrationPhase.SYNTHESIZING -> R.string.nar_status_synthesizing
                    narrationState.phase == BookNarrationPhase.PLAYING -> R.string.nar_status_playing
                    narrationState.phase == BookNarrationPhase.PAUSED -> R.string.common_pause
                    narrationState.hasSavedPosition -> R.string.nar_status_saved
                    else -> R.string.common_done
                },
            )
            val badgeTone = when {
                narrationState.phase == BookNarrationPhase.PLAYING && !narrationState.isBuffering -> SemanticTone.POSITIVE
                isBusy || narrationState.isBuffering -> SemanticTone.WARNING
                else -> SemanticTone.NEUTRAL
            }
            StatusTag(text = phaseBadgeText, tone = badgeTone)
        }

        if (narrationState.durationMs > 0L) {
            var draggingSliderMs by remember(narrationState.sectionIndex, narrationState.chunkIndex) {
                mutableStateOf<Float?>(null)
            }
            val maxDur = narrationState.durationMs.toFloat().coerceAtLeast(1f)
            val sliderVal = (draggingSliderMs ?: narrationState.positionMs.toFloat()).coerceIn(0f, maxDur)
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
                    text = formatAudioMs(sliderVal.toLong()),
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

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MBrowserIconButton(
                icon = MBrowserIcons.SkipPrev,
                contentDescription = stringResource(R.string.nar_prev_chunk),
                onClick = { controller.previousChunk() },
            )
            SkipPillButton(label = stringResource(R.string.nar_rewind_15s), onClick = { controller.skipByMs(-15_000L) })

            val primaryLabel = when {
                isBusy -> stringResource(R.string.common_stop)
                isPlaying -> stringResource(R.string.common_pause)
                narrationState.phase == BookNarrationPhase.PAUSED -> stringResource(R.string.common_resume)
                narrationState.hasSavedPosition && narrationState.positionMs > 0L ->
                    stringResource(R.string.nar_resume_with_pos, formatAudioMs(narrationState.positionMs))
                narrationState.hasSavedPosition -> stringResource(R.string.common_resume)
                else -> stringResource(R.string.nar_listen_btn)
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

            SkipPillButton(label = stringResource(R.string.nar_forward_15s), onClick = { controller.skipByMs(15_000L) })
            MBrowserIconButton(
                icon = MBrowserIcons.SkipNext,
                contentDescription = stringResource(R.string.nar_next_chunk),
                onClick = { controller.nextChunk() },
            )
        }

        if (narrationState.hasSavedPosition &&
            (narrationState.phase == BookNarrationPhase.IDLE || narrationState.sectionIndex != currentSectionIndex)
        ) {
            val targetChapterName = currentSectionTitle.ifBlank {
                stringResource(R.string.nar_chapter_n, currentSectionIndex + 1)
            }
            MBrowserTextButton(
                label = stringResource(R.string.nar_listen_from_here, targetChapterName),
                icon = MBrowserIcons.Play,
                onClick = { controller.startFrom(currentSectionIndex, currentParagraphIndex) },
            )
        }
    }
}

@Composable
private fun NarrationPipelineAndCacheSection(
    narrationState: BookNarrationState,
    totalChunks: Int,
    ttsModels: List<AiModelConfig>,
    availableVoices: List<TtsVoice>,
    activePipeline: ResolvedBookTtsPipeline,
    controller: BookNarrationController,
    confirmClearCache: Boolean,
    onConfirmClearCacheChange: (Boolean) -> Unit,
    onOpenModelsSettings: () -> Unit,
) {
    val c = MBrowserColors
    if (ttsModels.size > 1) {
        MBrowserSelectField(
            label = stringResource(R.string.nar_tts_model_label),
            options = ttsModels,
            selected = activePipeline.ttsModel,
            optionLabel = { it.displayName },
            onSelect = { controller.setSelectedTtsModelId(it.id) },
        )
    }

    if (availableVoices.isNotEmpty()) {
        val nameCounts = availableVoices.groupingBy { it.name }.eachCount()
        val voiceLabels = availableVoices.associate { v ->
            val label = if ((nameCounts[v.name] ?: 0) > 1) "${v.name} (${v.voiceId.take(10)})" else v.name
            v.id to label
        }
        val voiceSubtitles = availableVoices.associate { v ->
            val sub = buildString {
                append("ID: ")
                append(v.voiceId)
                if (v.description.isNotBlank()) {
                    append(" · ")
                    append(v.description)
                }
            }
            v.id to sub
        }
        val selectedVoice = activePipeline.voice ?: availableVoices.first()
        MBrowserSelectField(
            label = stringResource(R.string.nar_voice_label),
            options = availableVoices,
            selected = selectedVoice,
            optionLabel = { voiceLabels.getValue(it.id) },
            optionSubtitle = { voiceSubtitles[it.id] },
            onSelect = { controller.setSelectedVoiceId(it.id) },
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
        append(stringResource(R.string.nar_pipeline_model, activePipeline.ttsModel.displayName))
        if (activePipeline.effectiveVoiceLabel.isNotBlank()) {
            append(stringResource(R.string.nar_pipeline_voice, activePipeline.effectiveVoiceLabel))
        }
        if (activePipeline.skillName.isNotBlank()) {
            append(stringResource(R.string.nar_pipeline_skill, activePipeline.skillName))
            val llmEp = activePipeline.llmEndpoint
            if (llmEp != null) {
                append(stringResource(R.string.nar_pipeline_markup, llmEp.modelId))
            } else {
                append(stringResource(R.string.nar_pipeline_no_llm))
            }
        } else {
            append(stringResource(R.string.nar_pipeline_no_skill))
        }
    }
    StatusBox(
        title = stringResource(R.string.nar_active_pipeline),
        detail = pipelineSummary,
        tone = SemanticTone.NEUTRAL,
    )

    if (activePipeline.skillContent.isNotBlank()) {
        if (activePipeline.llmEndpoint != null) {
            MBrowserToggleRow(
                title = stringResource(R.string.nar_skill_toggle_title),
                subtitle = stringResource(
                    R.string.nar_skill_toggle_sub,
                    activePipeline.skillName.ifBlank { "*.md" },
                ),
                checked = narrationState.useSkillMarkup,
                onCheckedChange = { controller.setUseSkillMarkup(it) },
            )
        } else {
            Text(
                text = stringResource(
                    R.string.nar_skill_missing_llm_note,
                    activePipeline.skillName.ifBlank { "*.md" },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = c.warning,
            )
        }
    }

    MBrowserToggleRow(
        title = stringResource(R.string.nar_autoscroll_title),
        checked = narrationState.autoScrollText,
        onCheckedChange = { controller.setAutoScroll(it) },
        showBottomDivider = false,
    )

    if (narrationState.currentChunkMarkedText.isNotBlank()) {
        val markupHeading = stringResource(R.string.nar_chunk_markup_title)
        MBrowserDisclosure(
            title = buildString {
                append(markupHeading)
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
                label = stringResource(R.string.nar_renarrate_chunk),
                icon = MBrowserIcons.Refresh,
                onClick = { controller.regenerateCurrentChunk() },
            )
        }
    }

    val cachedInSec = narrationState.cachedChunkIndices.size
    val cachedBytesLabel = formatBytesCompact(narrationState.totalBookCachedBytes)
    val cacheDetail = stringResource(
        R.string.nar_chapter_cache_stats,
        cachedInSec,
        totalChunks,
        narrationState.totalBookCachedChunks,
        cachedBytesLabel,
    )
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
            text = stringResource(R.string.nar_batch_progress, done, total),
            style = MaterialTheme.typography.labelSmall,
            color = c.accent,
        )
    }
    MBrowserActionsRow {
        MBrowserSecondaryButton(
            label = stringResource(
                if (narrationState.chapterPregenActive) R.string.nar_stop_batch else R.string.nar_narrate_chapter,
            ),
            onClick = { controller.pregenerateCurrentChapter() },
        )
        if (narrationState.totalBookCachedChunks > 0) {
            if (!confirmClearCache) {
                MBrowserTextButton(
                    label = stringResource(R.string.nar_clear_cache),
                    onClick = { onConfirmClearCacheChange(true) },
                )
            } else {
                MBrowserDangerButton(
                    label = stringResource(R.string.nar_confirm_clear),
                    onClick = {
                        onConfirmClearCacheChange(false)
                        controller.clearBookAudioCache()
                    },
                )
            }
        }
        MBrowserTextButton(
            label = stringResource(R.string.nar_configure_tts),
            onClick = onOpenModelsSettings,
        )
    }
}
