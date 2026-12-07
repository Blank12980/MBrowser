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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.isModelSelectableForFeature
import app.mbrowser.rust.AgentToolEventDto
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.resolveFeatureModelConfigs
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.agent.OFFLINE_AGENT_LABEL
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.LocalReducedMotion
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.SheetHeaderBar
import app.mbrowser.ui.theme.StatusBox
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1_048_576L
private const val KB_DIVISOR = 1024.0
private const val MB_DIVISOR = 1_048_576.0

private fun formatAttachmentBytes(bytes: Long): String = when {
    bytes < BYTES_PER_KB -> "$bytes Б"
    bytes < BYTES_PER_MB -> String.format(Locale("ru"), "%.1f КБ", bytes / KB_DIVISOR)
    else -> String.format(Locale("ru"), "%.1f МБ", bytes / MB_DIVISOR)
}

@Composable
internal fun AgentActionDialog(
    title: String,
    detail: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmLabel: String = "Подтвердить",
) {
    val c = MBrowserColors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Text(detail, modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()))
        },
        confirmButton = { MBrowserPrimaryButton(confirmLabel, onClick = onConfirm) },
        dismissButton = { MBrowserTextButton("Отмена", onClick = onDismiss) },
        shape = MBrowserTokens.SheetTopShape,
        containerColor = c.surface,
        titleContentColor = c.ink,
        textContentColor = c.inkSecondary,
    )
}

@Composable
private fun AgentRunDetails(
    reasoning: String,
    tokens: Long?,
    tools: List<AgentToolEventDto>,
    isLive: Boolean = false,
    hasAnswerText: Boolean = true,
) {
    val c = MBrowserColors
    var expanded by remember { mutableStateOf(false) }
    var userToggled by remember { mutableStateOf(false) }
    LaunchedEffect(isLive, hasAnswerText, reasoning.isNotBlank()) {
        if (isLive && !userToggled) {
            expanded = reasoning.isNotBlank() && !hasAnswerText
        }
    }
    if (reasoning.isNotBlank() || tokens != null) {
        MBrowserControlledDisclosure(
            title = if (tokens == null) "Рассуждение модели" else "Рассуждение модели · $tokens токенов",
            expanded = expanded,
            onToggle = {
                userToggled = true
                expanded = !expanded
            },
        ) {
            Text(
                text = reasoning.ifBlank { "Провайдер передал количество токенов." },
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
    }
    if (tools.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tools.forEach { tool ->
                val name = when (tool.name) {
                    "generate_image" -> "Генерация изображения"
                    "search_web" -> "Поиск в интернете"
                    "read_current_page" -> "Чтение текущей страницы"
                    "read_public_page" -> "Чтение внешней страницы"
                    "get_browser_settings" -> "Чтение настроек"
                    "set_browser_setting" -> "Изменение настройки"
                    else -> tool.name
                }
                val statusLabel = when (tool.state) {
                    "running" -> "Выполняется"
                    "declined" -> "Отменено"
                    "error" -> "Ошибка"
                    else -> "Готово"
                }
                val lineText = listOf(name, statusLabel, tool.text).filter(String::isNotBlank).joinToString(" · ")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.surfaceQuiet)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (tool.state) {
                        "running" -> CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = c.accent,
                        )
                        "error" -> Icon(MBrowserIcons.Warning, contentDescription = null, tint = c.error, modifier = Modifier.size(15.dp))
                        "declined" -> Icon(
                            imageVector = MBrowserIcons.Warning,
                            contentDescription = null,
                            tint = c.warning,
                            modifier = Modifier.size(15.dp),
                        )
                        else -> Icon(MBrowserIcons.Check, contentDescription = null, tint = c.positive, modifier = Modifier.size(15.dp))
                    }
                    Text(
                        text = lineText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (tool.state == "error") c.error else c.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatAttachmentsBlock(
    attachments: List<AgentAttachment>,
    onOpenAttachment: (AgentAttachment) -> Unit,
) {
    val c = MBrowserColors
    val images = attachments.filter { it.isImage }
    val files = attachments.filterNot { it.isImage }
    if (images.size == 1) {
        val img = images.first()
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AttachmentImage(
                img,
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 210.dp)
                    .clip(MBrowserTokens.ControlShape)
                    .clickable { onOpenAttachment(img) },
                768,
            )
            Text(
                text = "${img.filename} · ${formatAttachmentBytes(img.sizeBytes)}",
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else if (images.size > 1) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            images.chunked(2).forEachIndexed { rowIdx, rowImgs ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowImgs.forEachIndexed { colIdx, img ->
                        val refIndex = rowIdx * 2 + colIdx + 1
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(112.dp)
                                .clip(MBrowserTokens.ControlShape)
                                .clickable { onOpenAttachment(img) },
                        ) {
                            AttachmentImage(img, Modifier.fillMaxSize(), 512)
                            Text(
                                text = "#$refIndex",
                                style = MaterialTheme.typography.labelMedium,
                                color = c.ink,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp)
                                    .clip(MBrowserTokens.BadgeShape)
                                    .background(c.surface.copy(alpha = 0.88f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (rowImgs.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
    files.forEach { file ->
        val extTag = file.filename.substringAfterLast('.', "").uppercase(Locale.ROOT).take(5)
        RuleListRow(
            title = file.filename,
            detail = listOfNotNull(extTag.takeIf { it.isNotBlank() }, formatAttachmentBytes(file.sizeBytes)).joinToString(" · "),
            leadingIcon = MBrowserIcons.File,
            showBottomDivider = false,
            onClick = { onOpenAttachment(file) },
        )
    }
}

@Composable
private fun AttachmentImage(attachment: AgentAttachment, modifier: Modifier, size: Int) {
    val c = MBrowserColors
    val bitmap by produceState<Bitmap?>(null, attachment, size) {
        value = loadSampledBitmap(size, path = attachment.localPath, bytes = attachment.memoryBytes)
    }
    val image = bitmap
    if (image == null) {
        Box(modifier.background(c.surfaceQuiet), contentAlignment = Alignment.Center) {
            Icon(MBrowserIcons.Image, attachment.filename, tint = c.inkSecondary)
        }
    } else {
        Image(image.asImageBitmap(), attachment.filename, modifier.background(c.surfaceQuiet), contentScale = ContentScale.Fit)
    }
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
    var pendingPatch by remember { mutableStateOf<AgentChatMessage?>(null) }
    var avatar by remember { mutableStateOf<AgentAttachment?>(null) }
    var previewImage by remember { mutableStateOf<AgentAttachment?>(null) }

    LaunchedEffect(state.agentDraftSeed) {
        state.agentDraftSeed?.let {
            promptInput = it
            viewModel.agent.consumeAgentDraftSeed()
        }
    }

    pendingPatch?.let { message ->
        val patchDetail = buildString {
            message.patchPageUrl?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
            message.domPatchCss?.takeIf { it.isNotBlank() }?.let { appendLine("CSS: ${it.take(240)}") }
            message.domOpsJson?.takeIf { it.isNotBlank() }?.let { appendLine("DOM: ${it.take(240)}") }
            message.domPatchJs?.takeIf { it.isNotBlank() }?.let { appendLine("JS: ${it.take(240)}") }
        }.trim()
        AgentActionDialog("Применить правку страницы?", patchDetail,
            onDismiss = { pendingPatch = null },
            onConfirm = { pendingPatch = null; viewModel.agent.applyOrUndoAgentPatch(message, remove = false) })
    }
    avatar?.let { attachment ->
        AgentActionDialog("Заменить аватар профиля?", "Будет использовано изображение из ответа ассистента.",
            onDismiss = { avatar = null },
            onConfirm = { avatar = null; viewModel.profiles.setProfileAvatar(attachment) })
    }
    previewImage?.let { attachment ->
        MBrowserBottomSheet(
            title = attachment.filename,
            onDismiss = { previewImage = null },
            footer = {
                MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                    MBrowserPrimaryButton(
                        label = "Сохранить в загрузки",
                        icon = MBrowserIcons.Download,
                        onClick = {
                            viewModel.pointText.saveAgentImageToDownloads(attachment)
                            previewImage = null
                        },
                    )
                    MBrowserSecondaryButton(
                        label = "Редактор / OCR",
                        icon = MBrowserIcons.TextScan,
                        onClick = {
                            previewImage = null
                            viewModel.docs.openAgentAttachment(attachment)
                        },
                    )
                    if (!state.activeTab.incognito) {
                        MBrowserSecondaryButton(
                            label = "На аватар",
                            onClick = {
                                previewImage = null
                                avatar = attachment
                            },
                        )
                    }
                }
            },
        ) {
            AttachmentImage(attachment, Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 420.dp), 1440)
        }
    }

    val offlineAgentSelected = state.agentSelectedModelId == OFFLINE_AGENT_ID
    val starterActions = if (offlineAgentSelected) listOf(
        Triple("Вкладки", "Покажи вкладки", "chat"),
        Triple("История", "Открой историю", "chat"),
        Triple("Коротко о странице", "Кратко перескажи текущую страницу.", "summarize"),
    ) else listOf(
        Triple("Проверить факты", "Проверь достоверность ключевых фактов и утверждений на текущей странице.", "fact_check"),
        Triple(
            "Переписать код страницы",
            "Перепиши стили/код страницы: сделай чистую читаемую вёрстку и убери лишние блоки.",
            "modify_code",
        ),
        Triple("Просмотреть источники", "Найди и покажи первоисточники и связанные публикации по теме страницы.", "search_sources"),
    )

    val hostDomain = remember(state.activeTab.url, state.showNewTabHome) {
        if (state.showNewTabHome) ""
        else runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }.getOrDefault("").ifBlank { state.activeTab.title }
    }
    val llmModels = remember(state.aiModels) {
        state.aiModels.filter { isModelSelectableForFeature(AiRoutingFeature.AGENT, it) }.sortedBy { it.priority }
    }
    val selectedModelLabel = remember(state.agentSelectedModelId, llmModels) {
        if (offlineAgentSelected) OFFLINE_AGENT_LABEL
        else state.agentSelectedModelId?.let { id -> llmModels.firstOrNull { it.id == id }?.displayName } ?: "Авто"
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
                        onClick = { viewModel.agent.closeAgentHistory() },
                    )
                } else if (!state.isAgentBusy) {
                    if (state.activeAgentConversation?.isPrivate == true && !state.isSavingPrivateConversation) {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Archive,
                            contentDescription = "Сохранить копию в обычной истории",
                            onClick = viewModel.agent::savePrivateAgentConversation,
                        )
                    }
                    MBrowserIconButton(
                        icon = MBrowserIcons.History,
                        contentDescription = "История чатов",
                        onClick = { viewModel.agent.openAgentHistory() },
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
                        onClick = { viewModel.agent.startNewAgentConversation(); promptInput = "" },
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
                                onClick = { viewModel.agent.selectAgentConversation(conv.id) },
                            )
                        }
                    }
                }
            }
        } else {
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val listState = rememberLazyListState()
                val liveReply by viewModel.agentLiveReply.collectAsStateWithLifecycle()
                val live = liveReply?.takeIf { it.conversationId == state.activeAgentConversation?.id }
                val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
                LaunchedEffect(state.activeAgentConversationId, state.agentMessages.size, state.isAgentBusy, imeBottom) {
                    withFrameNanos { }
                    val last = listState.layoutInfo.totalItemsCount - 1
                    if (last >= 0) listState.scrollToItem(last)
                }
                LaunchedEffect(live?.text, live?.reasoning, live?.tools?.size, live?.sources?.size) {
                    val layout = listState.layoutInfo
                    val last = layout.visibleItemsInfo.lastOrNull()
                    val isNearBottom = last != null &&
                        last.index == layout.totalItemsCount - 1 &&
                        last.offset + last.size <= layout.viewportEndOffset + 160
                    if (isNearBottom && !listState.isScrollInProgress) {
                        listState.scrollBy(160f)
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp),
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
                                                onClick = { viewModel.agent.setAgentUsePageContext(false) },
                                            )
                                        },
                                    )
                                } else {
                                    MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                                        MBrowserTextButton(
                                            label = "Добавить страницу",
                                            onClick = { viewModel.agent.setAgentUsePageContext(true) },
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
                                            onClick = { viewModel.agent.clearPendingAgentContext() },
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
                                            onClick = { viewModel.agent.clearPendingAgentContext() },
                                        )
                                    },
                                )
                            }
                            val hasPageSource = hostDomain.isNotBlank() && state.agentUsePageContext
                            val hasSelectedSources =
                                hasPageSource || state.pendingQuote != null || state.pendingAttachment != null
                            if (hasSelectedSources) {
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
                                            viewModel.agent.runAgentTask(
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
                                    onClick = { viewModel.agent.runAgentTask(prompt, explicitMode = mode) },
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
                                    val msgAttachments = msg.attachments.ifEmpty { listOfNotNull(msg.attachment) }
                                    if (msgAttachments.isNotEmpty()) {
                                        ChatAttachmentsBlock(msgAttachments) { attachment ->
                                            if (attachment.isImage) previewImage = attachment
                                            else viewModel.docs.openAgentAttachment(attachment)
                                        }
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
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        MBrowserMark(Modifier.size(28.dp))
                                        Text("Ассистент", style = MaterialTheme.typography.titleMedium, color = c.ink)
                                    }
                                    AgentRunDetails(msg.reasoningText, msg.reasoningTokens, msg.toolEvents)
                                    if (msg.text.isNotBlank()) {
                                        SelectionContainer {
                                            MarkdownContent(msg.text)
                                        }
                                    }
                                    if (msg.attachments.isNotEmpty()) {
                                        ChatAttachmentsBlock(msg.attachments) { attachment ->
                                            if (attachment.isImage) previewImage = attachment
                                            else viewModel.docs.openAgentAttachment(attachment)
                                        }
                                        val firstImg = msg.attachments.firstOrNull { it.isImage }
                                        if (firstImg != null && !state.activeTab.incognito) {
                                            MBrowserActionsRow(modifier = Modifier.padding(vertical = 0.dp)) {
                                                MBrowserTextButton(
                                                    label = "Сохранить в загрузки",
                                                    icon = MBrowserIcons.Download,
                                                    onClick = { viewModel.pointText.saveAgentImageToDownloads(firstImg) },
                                                )
                                                MBrowserTextButton(label = "На аватар профиля", onClick = { avatar = firstImg })
                                            }
                                        }
                                    }
                                    if (msg.sources.isNotEmpty()) {
                                        MBrowserRuleList {
                                            msg.sources.forEach { src ->
                                                RuleListRow(
                                                    title = src.title,
                                                    detail = src.url,
                                                    leadingIcon = MBrowserIcons.Globe,
                                                    onClick = { viewModel.tabs.navigateToInput(src.url) },
                                                )
                                            }
                                        }
                                    }
                                    val domPatchPreview = listOfNotNull(
                                        msg.domPatchBanner,
                                        msg.domPatchCss,
                                        msg.domOpsJson,
                                        msg.domPatchJs,
                                    ).joinToString("\n")
                                    if (domPatchPreview.isNotBlank()) {
                                        val expanded = expandedPatchId == msg.id
                                        MBrowserControlledDisclosure(
                                            title = "Предлагаемая правка страницы",
                                            expanded = expanded,
                                            onToggle = { expandedPatchId = if (expanded) null else msg.id },
                                        ) {
                                            Text(
                                                text = domPatchPreview,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = c.inkSecondary,
                                            )
                                        }
                                        MBrowserActionsRow(modifier = Modifier.padding(vertical = 2.dp)) {
                                            MBrowserSecondaryButton(
                                                label = if (msg.domPatchApplied) "Отменить изменения" else "Применить к странице",
                                                onClick = {
                                                    if (msg.domPatchApplied) viewModel.agent.applyOrUndoAgentPatch(msg, remove = true)
                                                    else pendingPatch = msg
                                                },
                                            )
                                            MBrowserTextButton(
                                                label = "Новый чат",
                                                onClick = { viewModel.agent.startNewAgentConversation(); promptInput = "" },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (live != null) {
                        item(key = "agent-live") {
                            var nowMs by remember(live.startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }
                            LaunchedEffect(live.startedAtMs) {
                                while (true) {
                                    nowMs = System.currentTimeMillis()
                                    kotlinx.coroutines.delay(250L)
                                }
                            }
                            val elapsedSec = String.format(Locale.US, "%.1f с", ((nowMs - live.startedAtMs).coerceAtLeast(0L)) / 1000f)
                            val liveMetrics = listOfNotNull(
                                elapsedSec,
                                live.ttftMs?.let { "Первый текст · ${it} мс" },
                                if (live.inputTokens != null || live.outputTokens != null) {
                                    "${live.inputTokens ?: 0}→${live.outputTokens ?: 0} ток."
                                } else null,
                            ).joinToString(" · ")
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MBrowserMark(Modifier.size(28.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = listOf(live.phase, live.model).filter { it.isNotBlank() }.joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = liveMetrics,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = c.inkSecondary,
                                        )
                                    }
                                }
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    color = c.accent,
                                    trackColor = c.surfaceQuiet,
                                )
                                AgentRunDetails(
                                    reasoning = live.reasoning,
                                    tokens = live.reasoningTokens,
                                    tools = live.tools,
                                    isLive = true,
                                    hasAnswerText = live.text.isNotBlank(),
                                )
                                if (live.text.isNotEmpty()) {
                                    SelectionContainer {
                                        MarkdownContent(live.text)
                                    }
                                }
                                if (live.sources.isNotEmpty()) {
                                    MBrowserRuleList {
                                        live.sources.forEach { src ->
                                            RuleListRow(
                                                title = src.title,
                                                detail = src.url,
                                                leadingIcon = MBrowserIcons.Globe,
                                                onClick = { viewModel.tabs.navigateToInput(src.url) },
                                            )
                                        }
                                    }
                                }
                                MBrowserActionsRow {
                                    MBrowserSecondaryButton(
                                        label = "Остановить",
                                        icon = MBrowserIcons.Stop,
                                        onClick = viewModel.agent::abortAgentTask,
                                    )
                                }
                            }
                        }
                    }

                    state.agentLastError?.takeIf { !state.isAgentBusy }?.let { err ->
                        item {
                            StatusBox(
                                title = "Не удалось завершить запрос",
                                detail = err,
                                tone = SemanticTone.ERROR,
                            )
                            if (state.agentMessages.any { it.isUser }) {
                                MBrowserActionsRow {
                                    MBrowserPrimaryButton(
                                        label = "Повторить",
                                        onClick = viewModel.agent::retryAgentTask,
                                    )
                                }
                            }
                        }
                    }
                }

                // Floating Composer (.chat-compose + .chat-input, exact match to agent-composer.js)
                if (!state.isAgentBusy) {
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
                                                onClick = { viewModel.agent.removeAgentAttachment(att.localPath) },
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
                                                val allNames = (listOfNotNull(state.pendingAttachment) + state.agentPendingAttachments)
                                                    .distinctBy { it.localPath }
                                                    .joinToString { it.filename }
                                                val text = promptInput.trim().ifBlank { "Вложения: $allNames" }
                                                composerPanel = ""
                                                viewModel.agent.runAgentTask(text, explicitMode = "chat")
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
            allowCameraPhoto = true,
            allowCameraVideo = false,
            startInCamera = (tab == AttachmentPickerTab.CAMERA),
            mimeTypes = if (tab == AttachmentPickerTab.FILES) listOf("*/*") else listOf("image/*"),
            recentDownloads = state.downloads,
            cameraPrivacyConfig = state.cameraPrivacyConfig,
            isIncognitoSession = state.activeTab.incognito,
            onCameraPrivacyChange = { updated ->
                if (!state.activeTab.incognito) {
                    viewModel.privacy.updateCameraPrivacy { updated }
                }
            },
            privateAttachments = state.activeTab.incognito,
            onEditPhoto = { srcUri, memBytes, onResult ->
                val editTitle = srcUri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "Редактирование"
                viewModel.docs.openLocalMedia(
                    app.mbrowser.engine.LocalMediaSource(
                        title = editTitle,
                        uri = if (memBytes == null) srcUri else null,
                        bytes = memBytes,
                        openInEditMode = true,
                        onApplyEditedFile = { file ->
                            val outUri = androidx.core.content.FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                            onResult(outUri)
                        },
                    )
                )
            },
            onConfirmItems = { items ->
                items.forEach { item ->
                    viewModel.agent.addAgentAttachmentFromUri(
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
        val revision by viewModel.translation.modelCatalogRevision.collectAsStateWithLifecycle()
        val offlineInstalled = remember(revision) { viewModel.translation.isOfflineAgentInstalled() }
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
            ) { viewModel.aiModels.resolveModelRuntime(it) != null }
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
                    showBottomDivider = true,
                    showChevron = false,
                    onClick = { viewModel.agent.setAgentSelectedModel(null); showModelPickerModal = false },
                    trailing = if (state.agentSelectedModelId == null) {
                        { Icon(MBrowserIcons.Check, contentDescription = "Выбрано", tint = c.accent, modifier = Modifier.size(20.dp)) }
                    } else null,
                )
                RuleListRow(
                    title = OFFLINE_AGENT_LABEL,
                    detail = if (offlineInstalled) "Работает без облачного провайдера" else "Скачать веса · 580 МБ",
                    active = offlineAgentSelected,
                    showBottomDivider = llmModels.isNotEmpty(),
                    showChevron = !offlineInstalled,
                    onClick = {
                        showModelPickerModal = false
                        if (offlineInstalled) viewModel.agent.setAgentSelectedModel(OFFLINE_AGENT_ID)
                        else viewModel.chrome.navigateScreen(MBrowserScreen.MODELS)
                    },
                    trailing = if (offlineAgentSelected) {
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
                        onClick = { viewModel.agent.setAgentSelectedModel(m.id); showModelPickerModal = false },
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
