@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatAttachmentBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes Б"
    bytes < 1048576L -> String.format(Locale("ru"), "%.1f КБ", bytes / 1024.0)
    else -> String.format(Locale("ru"), "%.1f МБ", bytes / 1048576.0)
}

@Composable
fun AgentScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onClose: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    var promptInput by remember(state.activeTab.incognito, state.activeProfileId) { mutableStateOf("") }
    var composerPanel by remember { mutableStateOf("") } // "" | "attach" | "voice"
    var pickerTab by remember(state.activeTab.incognito, state.activeProfileId) { mutableStateOf<AttachmentPickerTab?>(null) }
    var showModelPickerModal by remember { mutableStateOf(false) }
    var historySearch by remember { mutableStateOf("") }
    var expandedPatchId by remember { mutableStateOf<String?>(null) }

    val starterActions = listOf(
        Triple("Проверить факты", "Проверь достоверность ключевых фактов и утверждений на текущей странице.", "fact_check"),
        Triple("Переписать код страницы", "Перепиши стили/код страницы: сделай чистую читаемую вёрстку и убери лишние блоки.", "modify_code"),
        Triple("Просмотреть источники", "Найди и покажи первоисточники и связанные публикации по теме страницы.", "search_sources"),
    )

    val hostDomain = remember(state.activeTab.url, state.showNewTabHome) {
        if (state.showNewTabHome) ""
        else runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }.getOrDefault("").ifBlank { state.activeTab.title }
    }
    val llmModels = remember(state.aiModels) {
        state.aiModels.filter { it.enabled && it.role == AiModelRole.LLM }.sortedBy { it.priority }
    }
    val selectedModelLabel = remember(state.agentSelectedModelId, llmModels) {
        state.agentSelectedModelId?.let { id -> llmModels.firstOrNull { it.id == id }?.displayName } ?: "Авто"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.surface)
    ) {
        SheetHeaderBar(
            title = if (state.showAgentHistory) "История чатов" else "Ассистент",
            onClose = onClose,
            extraActions = {
                if (state.showAgentHistory) {
                    MBrowserIconButton(
                        icon = MBrowserIcons.Back,
                        contentDescription = "Назад к чату",
                        onClick = { viewModel.closeAgentHistory() },
                    )
                } else if (!state.isAgentBusy) {
                    if (state.activeAgentConversation?.isPrivate == true && !state.isSavingPrivateConversation) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Archive,
                            contentDescription = "Сохранить копию в обычной истории",
                            onClick = viewModel::savePrivateAgentConversation,
                        )
                    }
                    MBrowserIconButton(
                        icon = MBrowserIcons.History,
                        contentDescription = "История чатов",
                        onClick = { viewModel.openAgentHistory() },
                    )
                }
            }
        )

        if (state.showAgentHistory) {
            val dateFormat = remember { SimpleDateFormat("dd.MM · HH:mm", Locale.US) }
            val filtered = remember(state.currentSessionConversations, historySearch) {
                val q = historySearch.trim().lowercase()
                state.currentSessionConversations
                    .sortedByDescending { it.updatedAtMs }
                    .filter { q.isEmpty() || it.title.lowercase().contains(q) || it.sourceDomain.lowercase().contains(q) }
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.activeTab.incognito) {
                    Text(
                        text = "История текущей приватной сессии.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.privateInk,
                    )
                }
                MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                    MBrowserPrimaryButton(
                        label = "Новый чат",
                        icon = MBrowserIcons.Plus,
                        onClick = { viewModel.startNewAgentConversation(); promptInput = "" },
                    )
                }
                if (state.currentSessionConversations.isNotEmpty()) {
                    MBrowserTextField(
                        label = "Поиск по чатам",
                        value = historySearch,
                        onValueChange = { historySearch = it },
                        placeholder = "Название или сайт",
                    )
                }
                if (filtered.isEmpty()) {
                    EmptyStateView(
                        icon = MBrowserIcons.History,
                        title = if (state.currentSessionConversations.isEmpty()) "История пока пуста" else "Совпадений нет",
                        detail = if (state.currentSessionConversations.isEmpty()) {
                            "Отправьте первое сообщение, чтобы начать беседу."
                        } else {
                            "Попробуйте изменить поисковый запрос."
                        },
                    )
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                        items(filtered, key = { it.id }) { conv ->
                            RuleListRow(
                                title = conv.title,
                                detail = listOfNotNull(
                                    conv.sourceDomain.takeIf { it.isNotBlank() },
                                    dateFormat.format(Date(conv.updatedAtMs)),
                                ).joinToString(" · "),
                                leadingIcon = MBrowserIcons.Agent,
                                active = conv.id == state.activeAgentConversationId,
                                onClick = { viewModel.selectAgentConversation(conv.id) },
                            )
                        }
                    }
                }
            }
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val bottomComposerPad = if (state.isAgentBusy) 20.dp else if (composerPanel.isNotEmpty()) 268.dp else 148.dp
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = bottomComposerPad),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Page context, quote & attachment sources
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (hostDomain.isNotBlank()) {
                                if (state.agentUsePageContext) {
                                    RuleListRow(
                                        title = "Страница",
                                        detail = hostDomain,
                                        showChevron = false,
                                        trailing = {
                                            MBrowserIconButton(
                                                icon = MBrowserIcons.Close,
                                                contentDescription = "Убрать страницу",
                                                onClick = { viewModel.setAgentUsePageContext(false) },
                                            )
                                        },
                                    )
                                } else {
                                    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                                        MBrowserTextButton(
                                            label = "Добавить страницу",
                                            onClick = { viewModel.setAgentUsePageContext(true) },
                                        )
                                    }
                                }
                            }
                            state.pendingQuote?.let { q ->
                                RuleListRow(
                                    title = "Цитата",
                                    detail = q.text,
                                    showChevron = false,
                                    trailing = {
                                        MBrowserIconButton(
                                            icon = MBrowserIcons.Close,
                                            contentDescription = "Убрать цитату",
                                            onClick = { viewModel.clearPendingAgentContext() },
                                        )
                                    },
                                )
                            }
                            state.pendingAttachment?.let { att ->
                                RuleListRow(
                                    title = "Вложение",
                                    detail = "${att.filename} · ${formatAttachmentBytes(att.sizeBytes)}",
                                    showChevron = false,
                                    trailing = {
                                        MBrowserIconButton(
                                            icon = MBrowserIcons.Close,
                                            contentDescription = "Убрать вложение",
                                            onClick = { viewModel.clearPendingAgentContext() },
                                        )
                                    },
                                )
                            }
                            if ((hostDomain.isNotBlank() && state.agentUsePageContext) || state.pendingQuote != null || state.pendingAttachment != null) {
                                Text(
                                    text = "Выбранные материалы будут отправлены провайдеру.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }

                    if (state.agentMessages.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = MBrowserIcons.Agent,
                                title = "Чем помочь?",
                                detail = if (hostDomain.isNotBlank()) {
                                    "Задайте вопрос по странице или попросите пояснить фрагмент."
                                } else {
                                    "Введите вопрос, чтобы начать разговор."
                                },
                            )
                            if (hostDomain.isNotBlank() && state.agentUsePageContext) {
                                MBrowserActionsRow(modifier = Modifier.padding(top = 4.dp)) {
                                    MBrowserSecondaryButton(
                                        label = "Кратко о странице",
                                        onClick = {
                                            viewModel.runAgentTask(
                                                "Сделай структурированный краткий пересказ текущей страницы.",
                                                explicitMode = "summarize",
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        if (hostDomain.isNotBlank() && state.agentUsePageContext) {
                            item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                            items(starterActions) { (title, prompt, mode) ->
                                RuleListRow(
                                    title = title,
                                    detail = prompt,
                                    leadingIcon = MBrowserIcons.Next,
                                    onClick = { viewModel.runAgentTask(prompt, explicitMode = mode) },
                                )
                            }
                        }
                    } else {
                        items(state.agentMessages, key = { it.id }) { msg ->
                            if (msg.isUser) {
                                // .message.user: right-indented quiet surface bubble, no border
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 24.dp)
                                        .clip(MBrowserTokens.ControlShape)
                                        .background(c.surfaceQuiet)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    msg.quote?.let { q ->
                                        Text(
                                            text = "«${q.text}» · ${q.pageTitle}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = c.inkSecondary,
                                        )
                                    }
                                    if (msg.attachments.isNotEmpty()) {
                                        Text(
                                            text = "Вложения: ${msg.attachments.joinToString { it.filename }}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = c.inkSecondary,
                                        )
                                    }
                                    Text(
                                        text = msg.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = c.ink,
                                    )
                                }
                            } else {
                                // .message assistant: clean typography directly on sheet surface (no card box)
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "Ассистент",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = c.ink,
                                        )
                                        msg.decisionSummary?.takeIf { it.isNotBlank() }?.let { dec ->
                                            StatusTag(dec.take(36), SemanticTone.POSITIVE)
                                        }
                                    }
                                    Text(
                                        text = msg.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = c.ink,
                                    )
                                    if (msg.sources.isNotEmpty()) {
                                        MBrowserRuleList {
                                            msg.sources.forEach { src ->
                                                RuleListRow(
                                                    title = src.title,
                                                    detail = src.url,
                                                    leadingIcon = MBrowserIcons.Globe,
                                                    onClick = { viewModel.navigateToInput(src.url) },
                                                )
                                            }
                                        }
                                    }
                                    if (!msg.domPatchCss.isNullOrBlank() || !msg.domPatchBanner.isNullOrBlank()) {
                                        val expanded = expandedPatchId == msg.id
                                        MBrowserControlledDisclosure(
                                            title = "Предлагаемая правка абзаца",
                                            expanded = expanded,
                                            onToggle = { expandedPatchId = if (expanded) null else msg.id },
                                        ) {
                                            Text(
                                                text = listOfNotNull(msg.domPatchBanner, msg.domPatchCss).joinToString("\n"),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = c.inkSecondary,
                                            )
                                        }
                                        MBrowserActionsRow(modifier = Modifier.padding(vertical = 2.dp)) {
                                            MBrowserSecondaryButton(
                                                label = if (msg.domPatchApplied) "Отменить изменения" else "Применить к странице",
                                                onClick = {
                                                    viewModel.applyOrUndoAgentPatch(
                                                        msg.id,
                                                        msg.domPatchCss,
                                                        msg.domPatchBanner,
                                                        remove = msg.domPatchApplied,
                                                    )
                                                },
                                            )
                                            MBrowserTextButton(
                                                label = "Новый чат",
                                                onClick = { viewModel.startNewAgentConversation(); promptInput = "" },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.isAgentBusy) {
                        item {
                            StatusBox(
                                title = "Готовлю ответ",
                                detail = "Можно остановить запрос.",
                                tone = SemanticTone.NEUTRAL,
                            )
                            MBrowserActionsRow {
                                MBrowserSecondaryButton(
                                    label = "Остановить",
                                    icon = MBrowserIcons.Stop,
                                    onClick = { viewModel.abortAgentTask() },
                                )
                            }
                        }
                    }

                    state.agentLastError?.takeIf { !state.isAgentBusy }?.let { err ->
                        item {
                            StatusBox(
                                title = "Провайдер не ответил",
                                detail = "$err\nЗапрос и выбранный источник сохранены.",
                                tone = SemanticTone.ERROR,
                            )
                            val lastUserPrompt = state.agentMessages.lastOrNull { it.isUser }?.text
                            if (!lastUserPrompt.isNullOrBlank()) {
                                MBrowserActionsRow {
                                    MBrowserPrimaryButton(
                                        label = "Повторить",
                                        onClick = { viewModel.runAgentTask(lastUserPrompt) },
                                    )
                                }
                            }
                        }
                    }
                }

                // Floating Composer (.chat-compose + .chat-input, exact match to agent-composer.js)
                if (!state.isAgentBusy) {
                    val canSend = promptInput.isNotBlank() || state.agentPendingAttachments.isNotEmpty()
                    val interactionSource = remember { MutableInteractionSource() }
                    val focused by interactionSource.collectIsFocusedAsState()

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.38f to c.surface.copy(alpha = 0.94f),
                                    1f to c.surface,
                                )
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
                            // .chat-attachments
                            if (state.agentPendingAttachments.isNotEmpty()) {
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
                                            value = if (att.isImage) loadSampledBitmap(
                                                thumbSize, path = att.localPath, bytes = att.memoryBytes,
                                            ) else null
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
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(RoundedCornerShape(8.dp)),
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
                                                contentDescription = "Убрать «${att.filename}»",
                                                onClick = { viewModel.removeAgentAttachment(att.localPath) },
                                                iconSize = 18.dp,
                                            )
                                        }
                                    }
                                }
                            }

                            // Growing multiline textarea (min 48dp, max ~5 lines)
                            BasicTextField(
                                value = promptInput,
                                onValueChange = { promptInput = it },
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
                                                text = "Задать вопрос",
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = c.inkSecondary,
                                            )
                                        }
                                        inner()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // .composer-actions: "+" on left; Model pill, Mic, and 68x48 capsule Send on right
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 3.dp, end = 3.dp, bottom = 3.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MBrowserIconButton(
                                    icon = MBrowserIcons.Plus,
                                    contentDescription = "Прикрепить файл или изображение",
                                    onClick = {
                                        composerPanel = if (composerPanel == "attach") "" else "attach"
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
                                                composerPanel = ""
                                                showModelPickerModal = true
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
                                        contentDescription = "Голосовой ввод",
                                        onClick = {
                                            composerPanel = if (composerPanel == "voice") "" else "voice"
                                        },
                                    )

                                    // .send-button: exact 68x48dp, 24dp radius capsule, upward Send arrow
                                    Box(
                                        modifier = Modifier
                                            .size(width = 68.dp, height = 48.dp)
                                            .clip(RoundedCornerShape(24.dp))
                                            .background(if (canSend) c.accent else c.surfaceQuiet)
                                            .clickable(enabled = canSend) {
                                                val text = promptInput.trim().ifBlank {
                                                    "Вложения: ${state.agentPendingAttachments.joinToString { it.filename }}"
                                                }
                                                composerPanel = ""
                                                viewModel.runAgentTask(text, explicitMode = "chat")
                                                promptInput = ""
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = MBrowserIcons.Send,
                                            contentDescription = "Отправить",
                                            tint = if (canSend) c.onAccent else c.inkSecondary,
                                            modifier = Modifier.size(21.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // Inline .composer-popup for Attachments & Voice Input (no AlertDialog)
                        if (composerPanel == "attach") {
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
                                    Text("Прикрепить", style = MaterialTheme.typography.titleMedium, color = c.ink)
                                    MBrowserIconButton(
                                        icon = MBrowserIcons.Close,
                                        contentDescription = "Закрыть панель ввода",
                                        onClick = { composerPanel = "" },
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    MBrowserSecondaryButton(
                                        label = "Камера",
                                        icon = MBrowserIcons.Camera,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            composerPanel = ""
                                            pickerTab = AttachmentPickerTab.CAMERA
                                        },
                                    )
                                    MBrowserSecondaryButton(
                                        label = "Фото",
                                        icon = MBrowserIcons.Image,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            composerPanel = ""
                                            pickerTab = AttachmentPickerTab.GALLERY
                                        },
                                    )
                                    MBrowserSecondaryButton(
                                        label = "Файлы",
                                        icon = MBrowserIcons.File,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            composerPanel = ""
                                            pickerTab = AttachmentPickerTab.FILES
                                        },
                                    )
                                }
                            }
                        } else if (composerPanel == "voice") {
                            VoiceInlinePopup(
                                onClose = { composerPanel = "" },
                                onInsertText = { recognized ->
                                    promptInput = if (promptInput.isBlank()) recognized else "$promptInput $recognized"
                                    composerPanel = ""
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    pickerTab?.let { tab ->
        MBrowserAttachmentPickerSheet(
            title = when (tab) {
                AttachmentPickerTab.CAMERA, AttachmentPickerTab.GALLERY -> "Прикрепить фото"
                AttachmentPickerTab.FILES -> "Прикрепить файлы"
            },
            allowMultiple = true,
            initialTab = if (tab == AttachmentPickerTab.FILES) AttachmentPickerTab.FILES else AttachmentPickerTab.GALLERY,
            allowGallery = true,
            allowFiles = true,
            allowCamera = true,
            startInCamera = (tab == AttachmentPickerTab.CAMERA),
            mimeTypes = if (tab == AttachmentPickerTab.FILES) listOf("*/*") else listOf("image/*"),
            recentDownloads = state.downloads,
            privateAttachments = state.activeTab.incognito,
            onConfirmItems = { items ->
                items.forEach { item ->
                    viewModel.addAgentAttachmentFromUri(
                        uri = item.uri,
                        isImage = item.isImage,
                        uncompressed = item.uncompressed,
                        pickedBytes = item.memoryBytes,
                    )
                }
                pickerTab = null
            },
            onDismiss = { pickerTab = null },
        )
    }

    // Model Picker Sheet (composerModalLayer)
    if (showModelPickerModal) {
        val autoAgentResolution = remember(
            state.aiModels,
            state.aiFeatureRouting,
            state.concurrencySettings.enableFallbackModel,
        ) {
            resolveFeatureModelConfigs(
                feature = AiRoutingFeature.AGENT,
                models = state.aiModels,
                routing = state.aiFeatureRouting,
                enableFallbackModel = state.concurrencySettings.enableFallbackModel,
            ) { viewModel.resolveModelRuntime(it) != null }
        }
        MBrowserBottomSheet(
            title = "Модель",
            onDismiss = { showModelPickerModal = false },
        ) {
            MBrowserRuleList {
                RuleListRow(
                    title = "Автовыбор",
                    detail = autoAgentResolution.primary?.let {
                        if (autoAgentResolution.usingExplicitRoute) "По маршрутизации: ${it.displayName}"
                        else "По умолчанию: ${it.displayName}"
                    } ?: "По настройкам ассистента",
                    active = state.agentSelectedModelId == null,
                    showBottomDivider = llmModels.isNotEmpty(),
                    showChevron = false,
                    onClick = { viewModel.setAgentSelectedModel(null); showModelPickerModal = false },
                    trailing = if (state.agentSelectedModelId == null) {
                        { Icon(MBrowserIcons.Check, contentDescription = "Выбрано", tint = c.accent, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
                llmModels.forEachIndexed { idx, m ->
                    val isSel = state.agentSelectedModelId == m.id
                    RuleListRow(
                        title = m.displayName,
                        detail = m.modelId,
                        active = isSel,
                        showBottomDivider = idx < llmModels.lastIndex,
                        showChevron = false,
                        onClick = { viewModel.setAgentSelectedModel(m.id); showModelPickerModal = false },
                        trailing = if (isSel) {
                            { Icon(MBrowserIcons.Check, contentDescription = "Выбрано", tint = c.accent, modifier = Modifier.size(20.dp)) }
                        } else null,
                    )
                }
            }
            if (llmModels.isEmpty()) {
                Text(
                    text = "Пользовательские LLM модели пока не добавлены.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun VoiceInlinePopup(
    onClose: () -> Unit,
    onInsertText: (String) -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current
    var transcript by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var hasPreview by remember { mutableStateOf(false) }
    var voiceError by remember { mutableStateOf<String?>(null) }

    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    }
    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { isRecording = true; voiceError = null }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isRecording = false; hasPreview = true }
            override fun onError(error: Int) {
                isRecording = false
                hasPreview = true
                voiceError = "Распознавание речи недоступно ($error). Вы можете ввести текст вручную."
            }
            override fun onResults(results: Bundle?) {
                isRecording = false
                hasPreview = true
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isNotBlank()) transcript = text
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (partial.isNotBlank()) transcript = partial
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        onDispose { recognizer?.destroy() }
    }

    val startListening = {
        if (recognizer == null) {
            hasPreview = true
            voiceError = "Системная служба распознавания речи отсутствует на этом устройстве."
        } else {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            runCatching { recognizer.startListening(intent) }.onFailure {
                hasPreview = true
                voiceError = "Не удалось запустить микрофон: ${it.message}"
            }
        }
    }

    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else {
            hasPreview = true
            voiceError = "Разрешение на запись аудио не выдано."
        }
    }

    val launchVoice = {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) startListening()
        else audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MBrowserTokens.ControlShape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.divider, MBrowserTokens.ControlShape)
            .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Голосовой ввод", style = MaterialTheme.typography.titleMedium, color = c.ink)
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = "Закрыть панель ввода",
                onClick = onClose,
            )
        }

        if (isRecording) {
            val dotAlpha = if (reducedMotion) 1f else {
                val transition = rememberInfiniteTransition(label = "voicePulse")
                transition.animateFloat(
                    initialValue = 1f,
                    targetValue = 0.35f,
                    animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
                    label = "pulse",
                ).value
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .alpha(dotAlpha)
                        .clip(CircleShape)
                        .background(c.error)
                )
                Text("Запись речи…", style = MaterialTheme.typography.bodySmall, color = c.error)
            }
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = "Остановить",
                    icon = MBrowserIcons.Stop,
                    onClick = {
                        recognizer?.stopListening()
                        isRecording = false
                        hasPreview = true
                    },
                )
            }
        } else if (hasPreview) {
            voiceError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = c.error)
            }
            MBrowserTextField(
                label = "Распознанный текст",
                value = transcript,
                onValueChange = { transcript = it },
                singleLine = false,
                minLines = 2,
                maxLines = 4,
            )
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = "Вставить в сообщение",
                    enabled = transcript.isNotBlank(),
                    onClick = { onInsertText(transcript.trim()) },
                )
                MBrowserTextButton(
                    label = "Заново",
                    onClick = { launchVoice() },
                )
            }
        } else {
            Text(
                text = "Нажмите для записи. Распознанный текст можно проверить до отправки.",
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                MBrowserPrimaryButton(
                    label = "Записать",
                    icon = MBrowserIcons.Mic,
                    onClick = { launchVoice() },
                )
            }
        }
    }
}
