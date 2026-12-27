@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.FlatWebChoiceRow
import app.mbrowser.engine.WebChoiceType
import app.mbrowser.engine.WebPromptRequest
import app.mbrowser.engine.collectInitiallySelectedChoiceIds
import app.mbrowser.engine.countSelectableWebChoices
import app.mbrowser.engine.filterWebChoices
import app.mbrowser.engine.normalizeHexColor
import app.mbrowser.ui.theme.AccentContrastValidator
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserTokens

@Composable
internal fun WebChoicePromptSheet(
    request: WebPromptRequest.Choice,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val isMultiple = request.type == WebChoiceType.MULTIPLE
    var query by remember(request.id) { mutableStateOf("") }
    val showSearch = remember(request.choices) { countSelectableWebChoices(request.choices) >= 10 }
    val rows = remember(request.choices, query) { filterWebChoices(request.choices, query) }
    val selectedIds = remember(request.id) {
        mutableStateListOf<String>().apply {
            addAll(collectInitiallySelectedChoiceIds(request.choices))
        }
    }
    val listState = rememberLazyListState()

    LaunchedEffect(request.id) {
        val firstSelectedIndex = rows.indexOfFirst { it is FlatWebChoiceRow.Option && it.selected }
        if (firstSelectedIndex > 0) {
            listState.scrollToItem(firstSelectedIndex)
        }
    }

    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        scrollableBody = false,
        footer = if (isMultiple) {
            {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MBrowserSecondaryButton(
                        label = stringResource(R.string.common_reset),
                        enabled = selectedIds.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                        onClick = { selectedIds.clear() },
                    )
                    val doneLabel = if (selectedIds.isNotEmpty()) {
                        stringResource(R.string.prompt_done_count, selectedIds.size)
                    } else {
                        stringResource(R.string.common_done)
                    }
                    MBrowserPrimaryButton(
                        label = doneLabel,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onClearPrompt(request.id)
                            request.onConfirmMultiple(selectedIds.toList())
                        },
                    )
                }
            }
        } else null,
    ) {
        if (request.message.isNotBlank()) {
            Text(text = request.message, style = MaterialTheme.typography.bodySmall, color = c.inkSecondary)
        }
        if (showSearch) {
            MBrowserTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.prompt_search_list),
                leading = {
                    Icon(MBrowserIcons.Search, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(18.dp))
                },
                trailing = if (query.isNotEmpty()) {
                    {
                        MBrowserIconButton(
                            icon = MBrowserIcons.Close,
                            contentDescription = stringResource(R.string.prompt_clear_search),
                            onClick = { query = "" },
                            iconSize = 18.dp,
                        )
                    }
                } else null,
            )
        }
        if (rows.isEmpty()) {
            EmptyStateView(
                icon = MBrowserIcons.Search,
                title = stringResource(R.string.prompt_nothing_found),
                detail = stringResource(
                    if (query.isNotBlank()) R.string.prompt_try_another_query else R.string.prompt_empty_options,
                ),
                actionLabel = if (query.isNotBlank()) stringResource(R.string.prompt_reset_search) else null,
                onAction = if (query.isNotBlank()) { { query = "" } } else null,
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(
                    items = rows,
                    key = { idx, row ->
                        when (row) {
                            is FlatWebChoiceRow.GroupHeader -> "grp-$idx-${row.label}"
                            is FlatWebChoiceRow.Separator -> "sep-$idx"
                            is FlatWebChoiceRow.Option -> "opt-$idx-${row.id}"
                        }
                    },
                ) { _, row ->
                    WebChoiceRowItem(
                        row = row,
                        isMultiple = isMultiple,
                        selectedIds = selectedIds,
                        onToggleMultiple = { id ->
                            if (id in selectedIds) selectedIds.remove(id) else selectedIds.add(id)
                        },
                        onSelectSingle = { id ->
                            onClearPrompt(request.id)
                            request.onConfirmSingle(id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WebChoiceRowItem(
    row: FlatWebChoiceRow,
    isMultiple: Boolean,
    selectedIds: List<String>,
    onToggleMultiple: (String) -> Unit,
    onSelectSingle: (String) -> Unit,
) {
    val c = MBrowserColors
    when (row) {
        is FlatWebChoiceRow.GroupHeader -> {
            Text(
                text = row.label,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (row.disabled) c.inkSecondary.copy(alpha = 0.55f) else c.inkSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 4.dp),
            )
        }
        FlatWebChoiceRow.Separator -> {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), thickness = 1.dp, color = c.divider)
        }
        is FlatWebChoiceRow.Option -> {
            val isSelected = if (isMultiple) row.id in selectedIds else row.selected
            val textAlpha = if (row.disabled) 0.45f else 1f
            val selectedStateText = stringResource(if (isSelected) R.string.prompt_selected else R.string.prompt_not_selected)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .clip(MBrowserTokens.ControlShape)
                    .background(if (isSelected) c.accentQuiet else Color.Transparent)
                    .clickable(
                        enabled = !row.disabled,
                        role = if (isMultiple) Role.Checkbox else Role.RadioButton,
                    ) {
                        if (isMultiple) onToggleMultiple(row.id) else onSelectSingle(row.id)
                    }
                    .semantics { stateDescription = selectedStateText }
                    .padding(
                        start = if (row.indented) 22.dp else 12.dp,
                        end = 12.dp,
                        top = 8.dp,
                        bottom = 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = (if (isSelected) c.accent else c.ink).copy(alpha = textAlpha),
                    modifier = Modifier.weight(1f),
                )
                if (isMultiple) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isSelected) c.accent.copy(alpha = textAlpha) else Color.Transparent)
                            .border(
                                width = 1.5.dp,
                                color = (if (isSelected) c.accent else c.controlOutline).copy(alpha = textAlpha),
                                shape = RoundedCornerShape(6.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isSelected) {
                            Icon(MBrowserIcons.Check, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(14.dp))
                        }
                    }
                } else if (isSelected) {
                    Icon(
                        imageVector = MBrowserIcons.Check,
                        contentDescription = stringResource(R.string.prompt_selected),
                        tint = c.accent.copy(alpha = textAlpha),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun WebColorPromptSheet(
    request: WebPromptRequest.Color,
    onClearPrompt: (String) -> Unit,
) {
    val c = MBrowserColors
    val initialHex = remember(request.id) { normalizeHexColor(request.defaultValue) ?: "#155b5d" }
    var hexInput by remember(request.id) { mutableStateOf(initialHex) }
    val normalizedHex = normalizeHexColor(hexInput)
    val previewColor = normalizedHex?.let { AccentContrastValidator.parseStrictHex(it) }
    val palette = remember(request.predefinedValues) {
        val defaults = listOf(
            "#000000", "#4b5563", "#9ca3af", "#ffffff",
            "#922e2c", "#dc2626", "#ea580c", "#d97706",
            "#365f3d", "#16a34a", "#155b5d", "#0d9488",
            "#2563eb", "#4f46e5", "#54436e", "#9333ea",
            "#db2777", "#e11d48",
        )
        (request.predefinedValues + defaults).distinct()
    }

    val dismiss: () -> Unit = {
        onClearPrompt(request.id)
        request.onDismiss()
    }

    MBrowserBottomSheet(
        title = request.title,
        onDismiss = dismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MBrowserSecondaryButton(label = stringResource(R.string.common_cancel), modifier = Modifier.weight(1f), onClick = dismiss)
                MBrowserPrimaryButton(
                    label = stringResource(R.string.common_apply),
                    enabled = normalizedHex != null,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        normalizedHex?.let { hex ->
                            onClearPrompt(request.id)
                            request.onConfirm(hex)
                        }
                    },
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(MBrowserTokens.ControlShape)
                    .background(previewColor ?: c.surfaceQuiet)
                    .border(c.controlBorderWidth, c.controlOutline, MBrowserTokens.ControlShape),
            )
            MBrowserTextField(
                value = hexInput,
                onValueChange = { hexInput = it },
                label = stringResource(R.string.prompt_color_code),
                placeholder = "#RRGGBB",
                errorText = if (hexInput.isNotBlank() && normalizedHex == null) {
                    stringResource(R.string.prompt_color_format_hint)
                } else null,
                modifier = Modifier.weight(1f),
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            palette.forEach { swatchHex ->
                val swatchColor = AccentContrastValidator.parseStrictHex(swatchHex) ?: return@forEach
                val isSelected = normalizedHex.equals(swatchHex, ignoreCase = true)
                Box(
                    modifier = Modifier
                        .size(MBrowserTokens.TouchTarget)
                        .clip(CircleShape)
                        .background(swatchColor)
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) c.accent else c.controlOutline,
                            shape = CircleShape,
                        )
                        .semantics {
                            contentDescription = swatchHex
                            selected = isSelected
                        }
                        .clickable { hexInput = swatchHex },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        val onSwatch = if (AccentContrastValidator.contrastRatio(swatchColor, Color.White) >= 3.0) {
                            Color.White
                        } else {
                            Color.Black
                        }
                        Icon(
                            MBrowserIcons.Check,
                            contentDescription = stringResource(R.string.prompt_selected),
                            tint = onSwatch,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}
