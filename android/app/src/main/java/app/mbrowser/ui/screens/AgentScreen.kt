package app.mbrowser.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.mbrowser.data.AiModelRole
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AgentScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
    onClose: () -> Unit,
) {
    val c = MBrowserColors
    val context = LocalContext.current
    var promptInput by remember { mutableStateOf("") }
    var showAttachModal by remember { mutableStateOf(false) }
    var showModelPickerModal by remember { mutableStateOf(false) }
    var showVoiceModal by remember { mutableStateOf(false) }
    var historySearch by remember { mutableStateOf("") }
    var expandedPatchId by remember { mutableStateOf<String?>(null) }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { viewModel.addAgentAttachmentFromUri(it, isImage = true) }
    }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { viewModel.addAgentAttachmentFromUri(it, isImage = false) }
    }

    val starterActions = listOf(
        Triple("Пересказать страницу", "Сделай структурированный краткий пересказ текущей страницы с главными выводами.", "summarize"),
        Triple("Проверить факты", "Проверь достоверность ключевых фактов и утверждений на текущей странице.", "fact_check"),
        Triple("Переписать код страницы", "Перепиши стили/код страницы: сделай чистую читаемую вёрстку и убери лишние блоки.", "modify_code"),
        Triple("Просмотреть источники", "Найди и покажи первоисточники и связанные публикации по теме страницы.", "search_sources"),
    )

    val hostDomain = remember(state.activeTab.url, state.showNewTabHome) {
        if (state.showNewTabHome) "" else runCatching { Uri.parse(state.activeTab.url).host.orEmpty() }.getOrDefault("").ifBlank { state.activeTab.title }
    }
    val llmModels = remember(state.aiModels) {
        state.aiModels.filter { it.enabled && it.role == AiModelRole.LLM }.sortedBy { it.priority }
    }
    val selectedModelLabel = remember(state.agentSelectedModelId, llmModels) {
        state.agentSelectedModelId?.let { id -> llmModels.firstOrNull { it.id == id }?.displayName } ?: "Автовыбор"
    }

    Column(modifier = Modifier.fillMaxSize().background(c.surface)) {
        // Sheet Header with History / New Chat / Close (48x48 targets)
        SheetHeaderBar(
            title = if (state.showAgentHistory) "История чатов" else "Ассистент",
            onClose = onClose,
            extraActions = {
                if (state.showAgentHistory) {
                    IconButton(
                        onClick = { viewModel.closeAgentHistory() },
                        modifier = Modifier.size(MBrowserTokens.TouchTarget),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Назад к чату", tint = c.ink)
                    }
                } else {
                    if (!state.isAgentBusy) {
                        IconButton(
                            onClick = { viewModel.openAgentHistory() },
                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                        ) {
                            Icon(Icons.Outlined.History, contentDescription = "История чатов", tint = c.ink)
                        }
                    }
                    IconButton(
                        onClick = { viewModel.startNewAgentConversation(); promptInput = "" },
                        modifier = Modifier.size(MBrowserTokens.TouchTarget),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "Новый чат", tint = c.ink)
                    }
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
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
                if (state.activeTab.incognito) {
                    StatusBox(
                        title = "История текущей приватной сессии",
                        detail = "Беседы удалятся после закрытия вкладок инкогнито.",
                        tone = SemanticTone.PRIVATE,
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Button(
                    onClick = { viewModel.startNewAgentConversation(); promptInput = "" },
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MBrowserTokens.TouchTarget),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Новый чат")
                }
                Spacer(Modifier.height(10.dp))
                if (state.currentSessionConversations.isNotEmpty()) {
                    OutlinedTextField(
                        value = historySearch,
                        onValueChange = { historySearch = it },
                        placeholder = { Text("Поиск по чатам") },
                        singleLine = true,
                        shape = MBrowserTokens.ControlShape,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                }
                if (filtered.isEmpty()) {
                    EmptyStateView(
                        icon = Icons.Outlined.History,
                        title = "История пока пуста",
                        detail = "Отправьте первое сообщение, чтобы начать беседу.",
                    )
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(filtered, key = { it.id }) { conv ->
                            RuleListRow(
                                title = conv.title,
                                detail = listOfNotNull(conv.sourceDomain.takeIf { it.isNotBlank() }, dateFormat.format(Date(conv.updatedAtMs))).joinToString(" · "),
                                leadingIcon = Icons.Outlined.AutoAwesome,
                                active = conv.id == state.activeAgentConversationId,
                                onClick = { viewModel.selectAgentConversation(conv.id) },
                            )
                        }
                    }
                }
            }
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 152.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Page Context, Quote & Attached Files Strip
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (hostDomain.isNotBlank()) {
                                if (state.agentUsePageContext) {
                                    RuleListRow(
                                        title = "Страница",
                                        detail = hostDomain,
                                        leadingIcon = Icons.Outlined.Public,
                                        trailing = {
                                            IconButton(
                                                onClick = { viewModel.setAgentUsePageContext(false) },
                                                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                            ) {
                                                Icon(Icons.Outlined.Close, contentDescription = "Убрать страницу", modifier = Modifier.size(18.dp))
                                            }
                                        },
                                    )
                                } else {
                                    OutlinedButton(
                                        onClick = { viewModel.setAgentUsePageContext(true) },
                                        shape = MBrowserTokens.ControlShape,
                                        modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                    ) { Text("Добавить страницу") }
                                }
                            }
                            state.pendingQuote?.let { q ->
                                RuleListRow(
                                    title = "Цитата",
                                    detail = q.text,
                                    leadingIcon = Icons.Outlined.FormatQuote,
                                    trailing = {
                                        IconButton(
                                            onClick = { viewModel.clearPendingAgentContext() },
                                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                        ) {
                                            Icon(Icons.Outlined.Close, contentDescription = "Убрать цитату", modifier = Modifier.size(18.dp))
                                        }
                                    },
                                )
                            }
                            state.pendingAttachment?.let { att ->
                                RuleListRow(
                                    title = "Вложение",
                                    detail = "${att.filename} · ${att.sizeBytes / 1024} КБ",
                                    leadingIcon = Icons.Outlined.AttachFile,
                                    trailing = {
                                        IconButton(
                                            onClick = { viewModel.clearPendingAgentContext() },
                                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                        ) {
                                            Icon(Icons.Outlined.Close, contentDescription = "Убрать вложение", modifier = Modifier.size(18.dp))
                                        }
                                    },
                                )
                            }
                            if ((hostDomain.isNotBlank() && state.agentUsePageContext) || state.pendingQuote != null || state.pendingAttachment != null || state.agentPendingAttachments.isNotEmpty()) {
                                Text(
                                    text = "Выбранные материалы будут отправлены провайдеру.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                )
                            }
                        }
                    }

                    if (state.agentMessages.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Outlined.AutoAwesome,
                                title = "Чем помочь?",
                                detail = if (hostDomain.isNotBlank()) "Задайте вопрос по странице или выберите готовый сценарий." else "Введите вопрос, чтобы начать разговор.",
                            )
                        }
                        items(starterActions) { (title, prompt, mode) ->
                            RuleListRow(
                                title = title,
                                detail = prompt,
                                leadingIcon = Icons.Outlined.NorthEast,
                                onClick = { viewModel.runAgentTask(prompt, explicitMode = mode) },
                            )
                        }
                    } else {
                        items(state.agentMessages, key = { it.id }) { msg ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MBrowserTokens.ControlShape)
                                    .background(if (msg.isUser) c.surfaceQuiet else c.canvas)
                                    .border(1.dp, c.divider, MBrowserTokens.ControlShape)
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (msg.isUser) "Вы" else "Ассистент",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (msg.isUser) c.inkSecondary else c.accent,
                                    )
                                    msg.decisionSummary?.takeIf { it.isNotBlank() }?.let { dec ->
                                        StatusPill(dec.take(32), SemanticTone.POSITIVE)
                                    }
                                }
                                msg.quote?.let { q ->
                                    Text("«${q.text}» · ${q.pageTitle}", style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
                                }
                                if (msg.attachments.isNotEmpty()) {
                                    Text(
                                        text = "Вложения: ${msg.attachments.joinToString { it.filename }}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = c.inkSecondary,
                                    )
                                }
                                Text(msg.text, style = MaterialTheme.typography.bodyMedium, color = c.ink)

                                if (msg.sources.isNotEmpty()) {
                                    HorizontalDivider(thickness = 1.dp, color = c.divider)
                                    Text("Источники", style = MaterialTheme.typography.labelMedium, color = c.inkSecondary)
                                    msg.sources.forEach { src ->
                                        RuleListRow(
                                            title = src.title,
                                            detail = src.url,
                                            leadingIcon = Icons.Outlined.Link,
                                            onClick = { viewModel.navigateToInput(src.url) },
                                        )
                                    }
                                }

                                if (!msg.domPatchCss.isNullOrBlank() || !msg.domPatchBanner.isNullOrBlank()) {
                                    HorizontalDivider(thickness = 1.dp, color = c.divider)
                                    val expanded = expandedPatchId == msg.id
                                    RuleListRow(
                                        title = "Предлагаемая правка страницы",
                                        detail = if (expanded) "Скрыть детали" else "Показать предлагаемый код",
                                        leadingIcon = Icons.Outlined.Code,
                                        showBottomDivider = false,
                                        onClick = { expandedPatchId = if (expanded) null else msg.id },
                                    )
                                    if (expanded) {
                                        Text(
                                            text = listOfNotNull(msg.domPatchBanner, msg.domPatchCss).joinToString("\n"),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = c.inkSecondary,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.applyOrUndoAgentPatch(
                                                    msg.id,
                                                    msg.domPatchCss,
                                                    msg.domPatchBanner,
                                                    remove = msg.domPatchApplied,
                                                )
                                            },
                                            shape = MBrowserTokens.ControlShape,
                                            modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                        ) {
                                            Text(if (msg.domPatchApplied) "Отменить изменения" else "Применить к странице")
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
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { viewModel.abortAgentTask() },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Остановить")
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
                            Spacer(Modifier.height(8.dp))
                            val lastUserPrompt = state.agentMessages.lastOrNull { it.isUser }?.text
                            if (!lastUserPrompt.isNullOrBlank()) {
                                Button(
                                    onClick = { viewModel.runAgentTask(lastUserPrompt) },
                                    shape = MBrowserTokens.ControlShape,
                                    modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                                ) { Text("Повторить") }
                            }
                        }
                    }
                }

                // Floating Composer over Bottom of Chat (matches agent-composer.js)
                if (!state.isAgentBusy) {
                    val canSend = promptInput.isNotBlank() || state.agentPendingAttachments.isNotEmpty()
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .clip(MBrowserTokens.ComposerShape)
                            .background(c.canvas)
                            .border(1.dp, c.controlOutline, MBrowserTokens.ComposerShape)
                            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (state.agentPendingAttachments.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                state.agentPendingAttachments.forEach { att ->
                                    InputChip(
                                        selected = false,
                                        onClick = { viewModel.removeAgentAttachment(att.localPath) },
                                        label = { Text(att.filename, maxLines = 1) },
                                        trailingIcon = {
                                            Icon(Icons.Outlined.Close, contentDescription = "Убрать", modifier = Modifier.size(16.dp))
                                        },
                                    )
                                }
                            }
                        }

                        BasicTextField(
                            value = promptInput,
                            onValueChange = { promptInput = it },
                            maxLines = 5,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink),
                            cursorBrush = SolidColor(c.accent),
                            decorationBox = { inner ->
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                                ) {
                                    if (promptInput.isEmpty()) {
                                        Text("Спросите об этой странице...", style = MaterialTheme.typography.bodyLarge, color = c.inkSecondary)
                                    }
                                    inner()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { showAttachModal = true },
                                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = "Прикрепить файл", tint = c.ink)
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = MBrowserTokens.TouchTarget)
                                        .clip(MBrowserTokens.ControlShape)
                                        .background(c.surfaceQuiet)
                                        .border(1.dp, c.divider, MBrowserTokens.ControlShape)
                                        .clickable { showModelPickerModal = true }
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = selectedModelLabel,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.ink,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 120.dp),
                                    )
                                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Выбрать модель", tint = c.inkSecondary, modifier = Modifier.size(16.dp))
                                }

                                IconButton(
                                    onClick = { showVoiceModal = true },
                                    modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                ) {
                                    Icon(Icons.Outlined.Mic, contentDescription = "Голосовой ввод", tint = c.ink)
                                }

                                // 68x48dp rounded-end Send button
                                Box(
                                    modifier = Modifier
                                        .size(width = 68.dp, height = 48.dp)
                                        .clip(RoundedCornerShape(24.dp))
                                        .background(if (canSend) c.accent else c.surfaceQuiet)
                                        .clickable(enabled = canSend) {
                                            val text = promptInput.trim().ifBlank {
                                                "Вложения: ${state.agentPendingAttachments.joinToString { it.filename }}"
                                            }
                                            viewModel.runAgentTask(text, explicitMode = "chat")
                                            promptInput = ""
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.Send,
                                        contentDescription = "Отправить",
                                        tint = if (canSend) c.onAccent else c.inkSecondary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Attach Modal
    if (showAttachModal) {
        AlertDialog(
            onDismissRequest = { showAttachModal = false },
            title = { Text("Добавить вложение") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    RuleListRow(
                        title = "Изображения",
                        detail = "JPG, PNG, WebP с устройства",
                        leadingIcon = Icons.Outlined.Image,
                        onClick = {
                            showAttachModal = false
                            imagePicker.launch(arrayOf("image/*"))
                        },
                    )
                    RuleListRow(
                        title = "Файлы",
                        detail = "Документы, архивы и текст",
                        leadingIcon = Icons.Outlined.AttachFile,
                        showBottomDivider = false,
                        onClick = {
                            showAttachModal = false
                            filePicker.launch(arrayOf("*/*"))
                        },
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showAttachModal = false }) { Text("Закрыть") } },
        )
    }

    // Model Picker Modal
    if (showModelPickerModal) {
        AlertDialog(
            onDismissRequest = { showModelPickerModal = false },
            title = { Text("Модель для чата") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    RuleListRow(
                        title = "Автовыбор",
                        detail = "Приоритетная модель + Decision оптимизация",
                        leadingIcon = Icons.Outlined.AutoAwesome,
                        active = state.agentSelectedModelId == null,
                        onClick = { viewModel.setAgentSelectedModel(null); showModelPickerModal = false },
                    )
                    if (llmModels.isEmpty()) {
                        Text(
                            text = "Пользовательские LLM модели пока не добавлены.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else {
                        llmModels.forEach { m ->
                            RuleListRow(
                                title = m.displayName,
                                detail = m.modelId,
                                leadingIcon = Icons.Outlined.Memory,
                                active = state.agentSelectedModelId == m.id,
                                onClick = { viewModel.setAgentSelectedModel(m.id); showModelPickerModal = false },
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showModelPickerModal = false }) { Text("Закрыть") } },
        )
    }

    // Voice Input Modal using real Android SpeechRecognizer
    if (showVoiceModal) {
        VoiceInputModal(
            onDismiss = { showVoiceModal = false },
            onInsertText = { recognized ->
                promptInput = if (promptInput.isBlank()) recognized else "$promptInput $recognized"
                showVoiceModal = false
            },
        )
    }
}

@Composable
private fun VoiceInputModal(
    onDismiss: () -> Unit,
    onInsertText: (String) -> Unit,
) {
    val context = LocalContext.current
    var transcript by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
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
            override fun onEndOfSpeech() { isRecording = false }
            override fun onError(error: Int) {
                isRecording = false
                voiceError = "Распознавание речи недоступно ($error). Вы можете ввести текст вручную."
            }
            override fun onResults(results: Bundle?) {
                isRecording = false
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
            voiceError = "Системная служба распознавания речи отсутствует на этом устройстве."
        } else {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            runCatching { recognizer.startListening(intent) }.onFailure {
                voiceError = "Не удалось запустить микрофон: ${it.message}"
            }
        }
    }

    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListening()
        else voiceError = "Разрешение на запись аудио не выдано."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Голосовой ввод") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusBox(
                    title = if (isRecording) "Идёт запись речи…" else "Нажмите для записи",
                    detail = if (isRecording) "Говорите запрос. Текст появится ниже для проверки." else "Распознанный текст вставляется в черновик до отправки.",
                    tone = if (isRecording) SemanticTone.POSITIVE else SemanticTone.NEUTRAL,
                )
                voiceError?.let {
                    StatusBox(title = "Внимание", detail = it, tone = SemanticTone.WARNING)
                }
                OutlinedTextField(
                    value = transcript,
                    onValueChange = { transcript = it },
                    label = { Text("Распознанный текст") },
                    minLines = 2,
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (isRecording) {
                                recognizer?.stopListening()
                                isRecording = false
                            } else {
                                val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (hasPerm) startListening()
                                else audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        shape = MBrowserTokens.ControlShape,
                    ) {
                        Text(if (isRecording) "Остановить" else "Записать")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = transcript.isNotBlank(),
                onClick = { onInsertText(transcript.trim()) },
                shape = MBrowserTokens.ControlShape,
            ) { Text("Вставить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
