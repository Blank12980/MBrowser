package app.mbrowser.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.data.*
import app.mbrowser.ui.theme.*
import app.mbrowser.viewmodel.MBrowserScreen
import app.mbrowser.viewmodel.MBrowserUiState
import app.mbrowser.viewmodel.MBrowserViewModel

@Composable
fun ModelsScreen(
    state: MBrowserUiState,
    viewModel: MBrowserViewModel,
) {
    val c = MBrowserColors
    var activeTab by remember { mutableIntStateOf(0) } // 0=Модели, 1=Ключи API, 2=Провайдеры
    var roleFilter by remember { mutableStateOf<AiModelRole?>(null) }

    var showProviderDialog by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<AiProvider?>(null) }

    var showKeyDialog by remember { mutableStateOf(false) }
    var editingKey by remember { mutableStateOf<AiApiKey?>(null) }

    var showModelDialog by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<AiModelConfig?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        ActionTabRow(
            tabs = listOf(
                "Модели (${state.aiModels.size})",
                "Ключи API (${state.aiApiKeys.size})",
                "Провайдеры (${state.aiProviders.size})",
            ),
            selectedIndex = activeTab,
            onSelect = { activeTab = it },
        )

        when (activeTab) {
            0 -> {
                val filtered = remember(state.aiModels, roleFilter) {
                    if (roleFilter == null) state.aiModels else state.aiModels.filter { it.role == roleFilter }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).align(Alignment.CenterHorizontally).padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(selected = roleFilter == null, onClick = { roleFilter = null }, label = { Text("Все") })
                            AiModelRole.entries.forEach { r ->
                                FilterChip(selected = roleFilter == r, onClick = { roleFilter = r }, label = { Text(r.label) })
                            }
                        }
                    }

                    if (filtered.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Outlined.AutoAwesome,
                                title = "Модели не добавлены",
                                detail = "Архитектура: Провайдер -> Ключ API -> Модель (опционально с предпочитаемым подпровайдером).",
                            )
                        }
                    } else {
                        items(filtered, key = { it.id }) { m ->
                            val runtime = viewModel.resolveModelRuntime(m)
                            val detail = buildString {
                                append(m.role.label)
                                append(" · ")
                                append(if (m.priority == 1) "основная" else "резервная (#${m.priority})")
                                runtime?.let { append(" · ${it.provider.name}") }
                                m.preferredSubProvider?.let { append(" -> $it") }
                            }
                            RuleListRow(
                                title = m.displayName,
                                detail = "$detail\n${m.modelId}",
                                leadingIcon = Icons.Outlined.AutoAwesome,
                                onClick = { editingModel = m; showModelDialog = true },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Switch(checked = m.enabled, onCheckedChange = { viewModel.toggleAiModelEnabled(m.id) })
                                        IconButton(
                                            onClick = { viewModel.deleteAiModel(m.id) },
                                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                        ) {
                                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Удалить", tint = c.inkSecondary)
                                        }
                                    }
                                }
                            )
                        }
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    if (state.aiApiKeys.isEmpty()) activeTab = if (state.aiProviders.isEmpty()) 2 else 1
                                    else { editingModel = null; showModelDialog = true }
                                },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Text(if (state.aiApiKeys.isEmpty()) "Сначала добавьте ключ" else "Настроить модель")
                            }
                            OutlinedButton(
                                onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Статистика") }
                        }
                    }
                }
            }

            1 -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).align(Alignment.CenterHorizontally).padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.aiApiKeys.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Outlined.Key,
                                title = "Ключи не добавлены",
                                detail = "Ключ API привязывается к Провайдеру и хранится в Android Keystore AES-256.",
                            )
                        }
                    } else {
                        items(state.aiApiKeys, key = { it.id }) { k ->
                            val prov = state.aiProviders.firstOrNull { it.id == k.providerId }
                            val tail = if (k.secretKey.isBlank()) "пусто" else "•••• ${k.secretKey.takeLast(4)}"
                            RuleListRow(
                                title = k.label,
                                detail = "${prov?.name ?: k.providerId} · $tail",
                                leadingIcon = Icons.Outlined.Key,
                                onClick = { editingKey = k; showKeyDialog = true },
                                trailing = {
                                    IconButton(
                                        onClick = { viewModel.deleteApiKey(k.id) },
                                        modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                    ) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Удалить", tint = c.inkSecondary)
                                    }
                                }
                            )
                        }
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    if (state.aiProviders.isEmpty()) activeTab = 2
                                    else { editingKey = null; showKeyDialog = true }
                                },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) {
                                Text(if (state.aiProviders.isEmpty()) "Сначала добавьте провайдера" else "Добавить ключ")
                            }
                            OutlinedButton(
                                onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Статистика") }
                        }
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().widthIn(max = 640.dp).align(Alignment.CenterHorizontally).padding(horizontal = 16.dp),
                    contentPadding = PaddingValues(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.aiProviders.isEmpty()) {
                        item {
                            EmptyStateView(
                                icon = Icons.Outlined.Public,
                                title = "Провайдеры не добавлены",
                                detail = "Добавьте провайдера (OpenRouter, OpenAI, Gemini или локальный сервер), чтобы подключать ключи и модели.",
                            )
                        }
                    } else {
                        items(state.aiProviders, key = { it.id }) { p ->
                            RuleListRow(
                                title = p.name,
                                detail = "${p.baseUrl} · маршрут: ${p.defaultProxyProfileId}",
                                leadingIcon = Icons.Outlined.Public,
                                onClick = { editingProvider = p; showProviderDialog = true },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (p.supportsSubProviders) StatusPill("Подпровайдеры", SemanticTone.NEUTRAL)
                                        IconButton(
                                            onClick = { viewModel.deleteProvider(p.id) },
                                            modifier = Modifier.size(MBrowserTokens.TouchTarget),
                                        ) {
                                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Удалить", tint = c.inkSecondary)
                                        }
                                    }
                                }
                            )
                        }
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { editingProvider = null; showProviderDialog = true },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Добавить провайдера") }
                            OutlinedButton(
                                onClick = { viewModel.navigateScreen(MBrowserScreen.AI_STATS) },
                                shape = MBrowserTokens.ControlShape,
                                modifier = Modifier.heightIn(min = MBrowserTokens.TouchTarget),
                            ) { Text("Статистика") }
                        }
                    }
                }
            }
        }
    }

    // 1. Add/Edit Provider Dialog
    if (showProviderDialog) {
        var name by remember { mutableStateOf(editingProvider?.name ?: "") }
        var baseUrl by remember { mutableStateOf(editingProvider?.baseUrl ?: "") }
        var proxyId by remember { mutableStateOf(editingProvider?.defaultProxyProfileId ?: "global") }
        var supportsSub by remember { mutableStateOf(editingProvider?.supportsSubProviders ?: false) }
        var notes by remember { mutableStateOf(editingProvider?.notes ?: "") }

        AlertDialog(
            onDismissRequest = { showProviderDialog = false },
            title = { Text(if (editingProvider == null) "Новый провайдер" else "Настройка провайдера") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Быстрая подстановка:", style = MaterialTheme.typography.labelMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DefaultData.providerPresets.forEach { tpl ->
                            FilterChip(
                                selected = name == tpl.name,
                                onClick = {
                                    name = tpl.name
                                    baseUrl = tpl.baseUrl
                                    supportsSub = tpl.supportsSubProviders
                                },
                                label = { Text(tpl.name) },
                            )
                        }
                    }
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Базовый URL") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    MinimalToggleRow(
                        title = "Подпровайдеры",
                        subtitle = "Например Google / Anthropic через OpenRouter",
                        checked = supportsSub,
                        onCheckedChange = { supportsSub = it },
                    )
                    Text("Маршрут:", style = MaterialTheme.typography.labelMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = proxyId == "global", onClick = { proxyId = "global" }, label = { Text("Наследовать") })
                        FilterChip(selected = proxyId == "direct", onClick = { proxyId = "direct" }, label = { Text("Прямой") })
                        state.proxyProfiles.filter { it.id != "direct" }.forEach { p ->
                            FilterChip(selected = proxyId == p.id, onClick = { proxyId = p.id }, label = { Text(p.name) })
                        }
                    }
                    OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Заметка") }, shape = MBrowserTokens.ControlShape)
                }
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank() && baseUrl.isNotBlank(),
                    onClick = {
                        viewModel.addOrUpdateProvider(name, baseUrl, proxyId, supportsSub, notes, editingProvider?.id)
                        showProviderDialog = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showProviderDialog = false }) { Text("Отмена") } }
        )
    }

    // 2. Add/Edit API Key Dialog
    if (showKeyDialog) {
        var selectedProvId by remember { mutableStateOf(editingKey?.providerId ?: state.aiProviders.firstOrNull()?.id.orEmpty()) }
        val selectedProvider = state.aiProviders.firstOrNull { it.id == selectedProvId }
        var label by remember { mutableStateOf(editingKey?.label ?: "") }
        var secret by remember { mutableStateOf(editingKey?.secretKey ?: "") }
        var baseUrlOverride by remember(selectedProvId) {
            mutableStateOf(editingKey?.baseUrlOverride ?: selectedProvider?.baseUrl.orEmpty())
        }
        var proxyOverride by remember { mutableStateOf(editingKey?.proxyProfileIdOverride ?: "") }

        AlertDialog(
            onDismissRequest = { showKeyDialog = false },
            title = { Text(if (editingKey == null) "Новый ключ API" else "Настройка ключа") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Провайдер:", style = MaterialTheme.typography.labelMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.aiProviders.forEach { p ->
                            FilterChip(selected = selectedProvId == p.id, onClick = { selectedProvId = p.id }, label = { Text(p.name) })
                        }
                    }
                    OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Название ключа") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = secret, onValueChange = { secret = it }, label = { Text("Ключ API") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = baseUrlOverride, onValueChange = { baseUrlOverride = it }, label = { Text("Base URL (от провайдера)") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    Text("Маршрут:", style = MaterialTheme.typography.labelMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = proxyOverride.isEmpty(), onClick = { proxyOverride = "" }, label = { Text("Наследовать") })
                        FilterChip(selected = proxyOverride == "direct", onClick = { proxyOverride = "direct" }, label = { Text("Прямой") })
                        state.proxyProfiles.filter { it.id != "direct" }.forEach { p ->
                            FilterChip(selected = proxyOverride == p.id, onClick = { proxyOverride = p.id }, label = { Text(p.name) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = selectedProvId.isNotBlank() && secret.isNotBlank(),
                    onClick = {
                        viewModel.addOrUpdateApiKey(
                            label = label,
                            providerId = selectedProvId,
                            secretKey = secret,
                            baseUrlOverride = baseUrlOverride,
                            proxyProfileIdOverride = proxyOverride.ifBlank { null },
                            existingId = editingKey?.id,
                        )
                        showKeyDialog = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showKeyDialog = false }) { Text("Отмена") } }
        )
    }

    // 3. Add/Edit Model Dialog
    if (showModelDialog) {
        var selectedKeyId by remember { mutableStateOf(editingModel?.apiKeyId ?: state.aiApiKeys.firstOrNull()?.id.orEmpty()) }
        val selectedKey = state.aiApiKeys.firstOrNull { it.id == selectedKeyId }
        val selectedProv = state.aiProviders.firstOrNull { it.id == selectedKey?.providerId }

        var modelId by remember { mutableStateOf(editingModel?.modelId ?: "") }
        var displayName by remember { mutableStateOf(editingModel?.displayName ?: "") }
        var role by remember { mutableStateOf(editingModel?.role ?: AiModelRole.LLM) }
        var supportsVision by remember { mutableStateOf(editingModel?.supportsVision ?: true) }
        var preferredSubProvider by remember { mutableStateOf(editingModel?.preferredSubProvider ?: "") }
        var priority by remember { mutableStateOf((editingModel?.priority ?: 1).toString()) }
        var ctxWindow by remember { mutableStateOf(editingModel?.metadata?.contextWindow ?: "") }
        var maxOut by remember { mutableStateOf(editingModel?.metadata?.maxOutputTokens?.toString() ?: "") }
        var desc by remember { mutableStateOf(editingModel?.metadata?.description ?: "") }
        var proxyOverride by remember { mutableStateOf(editingModel?.proxyProfileIdOverride ?: "") }

        AlertDialog(
            onDismissRequest = { showModelDialog = false },
            title = { Text(if (editingModel == null) "Новая модель" else "Настройка модели") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ключ:", style = MaterialTheme.typography.labelMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.aiApiKeys.forEach { k ->
                            val pName = state.aiProviders.firstOrNull { it.id == k.providerId }?.name ?: ""
                            FilterChip(selected = selectedKeyId == k.id, onClick = { selectedKeyId = k.id }, label = { Text("${k.label} ($pName)") })
                        }
                    }
                    selectedProv?.let {
                        Text("Base URL: ${selectedKey?.baseUrlOverride ?: it.baseUrl}", style = MaterialTheme.typography.labelMedium, color = c.accent)
                    }

                    Text("Роль:", style = MaterialTheme.typography.labelMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AiModelRole.entries.forEach { r ->
                            FilterChip(selected = role == r, onClick = { role = r }, label = { Text(r.label) })
                        }
                    }
                    OutlinedTextField(value = modelId, onValueChange = { modelId = it }, label = { Text("Идентификатор модели") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("Название модели") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = preferredSubProvider, onValueChange = { preferredSubProvider = it }, label = { Text("Предпочитаемый подпровайдер (опц.)") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = priority, onValueChange = { priority = it }, label = { Text("Приоритет (1 = основная)") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    MinimalToggleRow("Поддержка Vision", checked = supportsVision) { supportsVision = it }

                    HorizontalDivider(thickness = 1.dp, color = c.divider)
                    OutlinedTextField(value = ctxWindow, onValueChange = { ctxWindow = it }, label = { Text("Контекст (напр. 1M)") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = maxOut, onValueChange = { maxOut = it }, label = { Text("Max output tokens") }, singleLine = true, shape = MBrowserTokens.ControlShape)
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Описание") }, shape = MBrowserTokens.ControlShape)

                    Text("Маршрут:", style = MaterialTheme.typography.labelMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = proxyOverride.isEmpty(), onClick = { proxyOverride = "" }, label = { Text("Наследовать") })
                        FilterChip(selected = proxyOverride == "direct", onClick = { proxyOverride = "direct" }, label = { Text("Прямой") })
                        state.proxyProfiles.filter { it.id != "direct" }.forEach { p ->
                            FilterChip(selected = proxyOverride == p.id, onClick = { proxyOverride = p.id }, label = { Text(p.name) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = selectedKeyId.isNotBlank() && modelId.isNotBlank(),
                    onClick = {
                        viewModel.addOrUpdateAiModel(
                            modelId = modelId,
                            displayName = displayName,
                            apiKeyId = selectedKeyId,
                            role = role,
                            supportsVision = supportsVision,
                            preferredSubProvider = preferredSubProvider.ifBlank { null },
                            priority = priority.toIntOrNull() ?: 1,
                            proxyProfileIdOverride = proxyOverride.ifBlank { null },
                            metadata = AiModelMetadata(
                                contextWindow = ctxWindow.trim(),
                                maxOutputTokens = maxOut.toIntOrNull(),
                                description = desc.trim(),
                            ),
                            existingId = editingModel?.id,
                        )
                        showModelDialog = false
                    },
                    shape = MBrowserTokens.ControlShape,
                ) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showModelDialog = false }) { Text("Отмена") } }
        )
    }
}
