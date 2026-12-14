package app.mbrowser.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.Bitmap
import app.mbrowser.R
import app.mbrowser.engine.appStr
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
internal fun AgentComposerPanel(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    promptInput: String,
    onPromptChange: (String) -> Unit,
    composerPanel: String,
    onComposerPanelChange: (String) -> Unit,
    selectedModelLabel: String,
    onOpenModelPicker: () -> Unit,
    onOpenPickerTab: (AttachmentPickerTab) -> Unit,
) {
    val c = MBrowserColors
    val canSend = promptInput.isNotBlank() || state.agentPendingAttachments.isNotEmpty() || state.pendingAttachment != null
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.38f to c.surface.copy(alpha = 0.94f),
                    1f to c.surface,
                ),
            )
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(if (c.isDark) 10.dp else 6.dp, MBrowserTokens.ComposerShape)
                .clip(MBrowserTokens.ComposerShape)
                .background(c.canvas)
                .border(
                    width = if (focused) 2.dp else c.controlBorderWidth,
                    color = if (focused) c.accent else c.controlOutline,
                    shape = MBrowserTokens.ComposerShape,
                )
                .padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (state.agentPendingAttachments.isNotEmpty()) {
                PendingAttachmentsStrip(state = state, viewModel = viewModel)
            }

            BasicTextField(
                value = promptInput,
                onValueChange = onPromptChange,
                maxLines = 5,
                interactionSource = interactionSource,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(start = 9.dp, end = 9.dp, top = 11.dp, bottom = 3.dp),
                    ) {
                        if (promptInput.isEmpty()) {
                            Text(
                                text = stringResource(R.string.ag_ask_hint),
                                style = MaterialTheme.typography.bodyLarge,
                                color = c.inkSecondary,
                            )
                        }
                        inner()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(MBrowserTestTags.AGENT_INPUT_FIELD),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 3.dp, end = 3.dp, bottom = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MBrowserIconButton(
                    icon = MBrowserIcons.Plus,
                    contentDescription = stringResource(R.string.ag_attach_desc),
                    onClick = {
                        onComposerPanelChange(if (composerPanel == "attach") "" else "attach")
                    },
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = MBrowserTokens.TouchTarget)
                            .widthIn(max = 114.dp)
                            .clip(CircleShape)
                            .background(c.surfaceQuiet)
                            .clickable {
                                onComposerPanelChange("")
                                onOpenModelPicker()
                            }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = MBrowserIcons.Layers,
                            contentDescription = null,
                            tint = c.ink,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = selectedModelLabel,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    MBrowserIconButton(
                        icon = MBrowserIcons.Mic,
                        contentDescription = stringResource(R.string.ag_voice_input),
                        onClick = {
                            onComposerPanelChange(if (composerPanel == "voice") "" else "voice")
                        },
                    )

                    Box(
                        modifier = Modifier
                            .size(width = 68.dp, height = 48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .testTag(MBrowserTestTags.AGENT_SEND_BUTTON)
                            .background(if (canSend) c.accent else c.surfaceQuiet)
                            .clickable(enabled = canSend) {
                                val allNames = (listOfNotNull(state.pendingAttachment) + state.agentPendingAttachments)
                                    .distinctBy { it.localPath }
                                    .joinToString { it.filename }
                                val text = promptInput.trim().ifBlank {
                                    appStr(R.string.ag_attachments_line, "Attachments: %1\$s", allNames)
                                }
                                onComposerPanelChange("")
                                viewModel.agent.runAgentTask(text, explicitMode = "chat")
                                onPromptChange("")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MBrowserIcons.Send,
                            contentDescription = stringResource(R.string.ag_send),
                            tint = if (canSend) c.onAccent else c.inkSecondary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }

        if (composerPanel == "attach") {
            AttachSourceInlinePanel(
                onClose = { onComposerPanelChange("") },
                onPickTab = { tab ->
                    onComposerPanelChange("")
                    onOpenPickerTab(tab)
                },
            )
        } else if (composerPanel == "voice") {
            VoiceInlinePopup(
                onClose = { onComposerPanelChange("") },
                onInsertText = { recognized ->
                    onPromptChange(if (promptInput.isBlank()) recognized else "$promptInput $recognized")
                    onComposerPanelChange("")
                },
            )
        }
    }
}

@Composable
private fun PendingAttachmentsStrip(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 6.dp, end = 6.dp, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        state.agentPendingAttachments.forEach { att ->
            val thumbSize = with(LocalDensity.current) { 48.dp.roundToPx() }
            val thumb by produceState<Bitmap?>(null, att, thumbSize) {
                value = if (att.isImage) {
                    loadSampledBitmap(thumbSize, path = att.localPath, bytes = att.memoryBytes)
                } else null
            }
            Row(
                modifier = Modifier
                    .widthIn(max = 250.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceQuiet)
                    .padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val thumbnail = thumb
                if (thumbnail != null) {
                    Image(
                        bitmap = thumbnail.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                    )
                } else {
                    Icon(
                        imageVector = MBrowserIcons.File,
                        contentDescription = null,
                        tint = c.inkSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = att.filename,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatAttachmentBytes(att.sizeBytes),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = c.inkSecondary,
                        maxLines = 1,
                    )
                }
                MBrowserIconButton(
                    icon = MBrowserIcons.Close,
                    contentDescription = stringResource(R.string.ag_remove_named, att.filename),
                    onClick = { viewModel.agent.removeAgentAttachment(att.localPath) },
                    iconSize = 18.dp,
                )
            }
        }
    }
}

@Composable
private fun AttachSourceInlinePanel(
    onClose: () -> Unit,
    onPickTab: (AttachmentPickerTab) -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MBrowserTokens.ControlShape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.divider, MBrowserTokens.ControlShape)
            .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.ag_attach_title), style = MaterialTheme.typography.titleMedium, color = c.ink)
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = stringResource(R.string.ag_close_panel_desc),
                onClick = onClose,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MBrowserSecondaryButton(
                label = stringResource(R.string.media_camera_short),
                icon = MBrowserIcons.Camera,
                modifier = Modifier.weight(1f),
                onClick = { onPickTab(AttachmentPickerTab.CAMERA) },
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.ag_photos_short),
                icon = MBrowserIcons.Image,
                modifier = Modifier.weight(1f),
                onClick = { onPickTab(AttachmentPickerTab.GALLERY) },
            )
            MBrowserSecondaryButton(
                label = stringResource(R.string.ag_files_short),
                icon = MBrowserIcons.File,
                modifier = Modifier.weight(1f),
                onClick = { onPickTab(AttachmentPickerTab.FILES) },
            )
        }
    }
}
