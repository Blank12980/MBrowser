@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import app.mbrowser.core.designsystem.R
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun MBrowserActionsRow(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

@Composable
fun MBrowserPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val c = MBrowserColors
    val alpha = if (enabled) 1f else 0.48f
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .pressScale(interactionSource, enabled = enabled, pressedScale = 0.97f)
            .heightIn(min = MBrowserTokens.TouchTarget)
            .clip(MBrowserTokens.ControlShape)
            .background(c.accent.copy(alpha = alpha))
            .clickable(interactionSource = interactionSource, indication = LocalIndication.current, enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = c.onAccent,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun MBrowserSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val c = MBrowserColors
    val alpha = if (enabled) 1f else 0.48f
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .pressScale(interactionSource, enabled = enabled, pressedScale = 0.97f)
            .heightIn(min = MBrowserTokens.TouchTarget)
            .clip(MBrowserTokens.ControlShape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.controlOutline.copy(alpha = alpha), MBrowserTokens.ControlShape)
            .clickable(interactionSource = interactionSource, indication = LocalIndication.current, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = c.ink.copy(alpha = alpha), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = c.ink.copy(alpha = alpha),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun MBrowserTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    tint: Color = MBrowserColors.accent,
) {
    val alpha = if (enabled) 1f else 0.48f
    Row(
        modifier = modifier
            .heightIn(min = MBrowserTokens.TouchTarget)
            .clip(MBrowserTokens.ControlShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint.copy(alpha = alpha), modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = tint.copy(alpha = alpha),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun MBrowserDangerButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    MBrowserTextButton(
        label = label,
        onClick = onClick,
        modifier = modifier,
        icon = icon,
        enabled = enabled,
        tint = MBrowserColors.error,
    )
}

@Composable
fun MBrowserIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MBrowserColors.ink,
    iconSize: Dp = 21.dp,
) {
    val alpha = if (enabled) 1f else 0.45f
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pressScale(interactionSource, enabled = enabled, pressedScale = 0.93f)
            .size(MBrowserTokens.TouchTarget)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint.copy(alpha = alpha),
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
fun MBrowserTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    readOnly: Boolean = false,
    enabled: Boolean = true,
    errorText: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    textFieldModifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val overlayKeyboard = LocalKeyboardOverlaysContent.current
    LaunchedEffect(focused, imeBottom, overlayKeyboard) {
        if (focused && !overlayKeyboard) {
            delay(120L)
            bringIntoViewRequester.bringIntoView()
        }
    }
    val borderColor = when {
        !errorText.isNullOrBlank() -> c.error
        focused -> c.accent
        else -> c.controlOutline
    }
    val borderWidth = if (focused) 2.dp else c.controlBorderWidth

    Column(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoViewRequester),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MBrowserTokens.TouchTarget)
                .clip(MBrowserTokens.ControlShape)
                .background(c.surface)
                .border(borderWidth, borderColor, MBrowserTokens.ControlShape)
                .padding(horizontal = 11.dp, vertical = if (singleLine) 8.dp else 10.dp),
            verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leading != null) {
                leading()
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 2.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    readOnly = readOnly,
                    singleLine = singleLine,
                    minLines = minLines,
                    maxLines = maxLines,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = if (enabled) c.ink else c.inkSecondary,
                    ),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    visualTransformation = visualTransformation,
                    interactionSource = interactionSource,
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty() && placeholder.isNotEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = c.inkSecondary,
                                    maxLines = if (singleLine) 1 else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                    modifier = textFieldModifier.fillMaxWidth(),
                )
            }
            if (trailing != null) {
                trailing()
            }
        }
        if (!errorText.isNullOrBlank()) {
            Text(
                text = errorText,
                style = MaterialTheme.typography.bodySmall,
                color = c.error,
            )
        }
    }
}

@Composable
fun MBrowserSelectField(
    label: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    optionSubtitles: Map<String, String> = emptyMap(),
) {
    MBrowserSelectField(
        label = label,
        options = options,
        selected = selected,
        optionLabel = { it },
        onSelect = onSelect,
        modifier = modifier,
        enabled = enabled,
        optionSubtitle = { optionSubtitles[it] },
    )
}

@Composable
fun <T> MBrowserSelectField(
    label: String,
    options: List<T>,
    selected: T,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    optionSubtitle: (T) -> String? = { null },
) {
    val c = MBrowserColors
    var showPicker by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MBrowserTokens.TouchTarget)
                .clip(MBrowserTokens.ControlShape)
                .background(c.surface)
                .border(c.controlBorderWidth, c.controlOutline, MBrowserTokens.ControlShape)
                .clickable(enabled = enabled && options.isNotEmpty()) { showPicker = true }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = optionLabel(selected),
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) c.ink else c.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = MBrowserIcons.Collapse,
                contentDescription = stringResource(R.string.select_field_choose, label),
                tint = c.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }

    if (showPicker) {
        MBrowserBottomSheet(
            title = label,
            onDismiss = { showPicker = false },
        ) {
            MBrowserRuleList {
                options.forEachIndexed { idx, opt ->
                    val isSelected = opt == selected
                    RuleListRow(
                        title = optionLabel(opt),
                        detail = optionSubtitle(opt),
                        active = isSelected,
                        showBottomDivider = idx < options.lastIndex,
                        showChevron = false,
                        onClick = {
                            onSelect(opt)
                            showPicker = false
                        },
                        trailing = if (isSelected) {
                            {
                                Icon(
                                    imageVector = MBrowserIcons.Check,
                                    contentDescription = stringResource(R.string.select_field_selected),
                                    tint = c.accent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        } else null,
                    )
                }
            }
        }
    }
}

@Composable
fun NumericParamFieldWithWarning(
    label: String,
    value: Int,
    recommendedLabel: String,
    isOutOfRecommended: (Int) -> Boolean,
    riskWarning: String,
    onValueCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
    recommendationNote: String = stringResource(R.string.numeric_recommended, recommendedLabel),
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    val parsed = text.toIntOrNull()
    val showWarning = parsed == null || isOutOfRecommended(parsed)

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        MBrowserTextField(
            label = label,
            value = text,
            onValueChange = { raw ->
                val filtered = raw.filter { it.isDigit() }
                text = filtered
                filtered.toIntOrNull()?.let { num ->
                    if (num > 0) onValueCommit(num)
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Text(
            text = recommendationNote,
            style = MaterialTheme.typography.bodySmall,
            color = MBrowserColors.inkSecondary,
        )
        if (showWarning) {
            StatusBox(
                title = if (parsed == null) {
                    stringResource(R.string.numeric_invalid_int)
                } else {
                    stringResource(R.string.numeric_out_of_range)
                },
                detail = if (parsed == null) stringResource(R.string.numeric_saved_after_input) else riskWarning,
                tone = SemanticTone.WARNING,
            )
        }
    }
}
