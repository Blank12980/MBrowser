@file:OptIn(
    ExperimentalLayoutApi::class,
    ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)

package app.mbrowser.ui.theme

import android.os.Build
import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.delay

/**
 * 1:1 port of dev/design/prototype.css & prototype.js UI primitives.
 */

@Composable
fun MBrowserCompactTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundColor: Color = MBrowserColors.canvas,
    contentColor: Color = MBrowserColors.ink,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .background(backgroundColor)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MBrowserIconButton(
            icon = MBrowserIcons.Back,
            contentDescription = "Назад",
            onClick = onBack,
            tint = contentColor,
        )
        if (title.isNotEmpty()) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (trailing != null) {
            Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
        }
    }
}

@Composable
fun SectionTopBar(
    title: String,
    onBack: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    MBrowserCompactTopBar(
        title = title,
        onBack = onBack,
        trailing = trailing,
    )
}

@Composable
fun SectionIntroHeader(
    title: String,
    lead: String? = null,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = c.ink,
        )
        if (!lead.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = lead,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
            )
        }
    }
}

/**
 * Standard section screen shell matching prototype `section()` + `.title-row` + `.page-body`.
 * Keeps a calm 52dp borderless top bar while the 30sp section title lives inside the scrolling body.
 */
@Composable
fun MBrowserSectionScaffold(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    topBarTitle: String = "",
    trailingAction: (@Composable RowScope.() -> Unit)? = null,
    stickySubHeader: (@Composable ColumnScope.() -> Unit)? = null,
    wideSplit: Boolean = false,
    content: @Composable BoxScope.(horizontalPadding: Dp) -> Unit,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(c.canvas)
    ) {
        MBrowserCompactTopBar(
            title = topBarTitle,
            onBack = onBack,
            trailing = trailingAction,
        )
        if (stickySubHeader != null) {
            stickySubHeader()
        }
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navBarBottomUnlessIme()
        ) {
            val hPad = if (maxWidth < 345.dp) 16.dp else 20.dp
            val maxContainer = if (wideSplit && maxWidth >= 770.dp) 800.dp else 640.dp
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(max = maxContainer)
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
            ) {
                content(hPad)
            }
        }
    }
}

@Composable
fun SubheadTitle(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MBrowserColors.ink,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 6.dp),
    )
}

val LocalInsideSheet = staticCompositionLocalOf { false }
val LocalInsideRuleList = staticCompositionLocalOf { false }

private val PressEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

@Composable
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val reducedMotion = LocalReducedMotion.current
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 95,
            easing = PressEaseOut,
        ),
        label = "pressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun MBrowserProgressBar(
    progress: Float?,
    modifier: Modifier = Modifier,
    height: Dp = 7.dp,
    color: Color = MBrowserColors.accent,
    trackColor: Color = MBrowserColors.surfaceQuiet,
) {
    val c = MBrowserColors
    val reducedMotion = LocalReducedMotion.current
    val pill = RoundedCornerShape(999.dp)
    val trackModifier = modifier
        .fillMaxWidth()
        .height(height)
        .clip(pill)
        .background(trackColor)
        .let { if (c.isHighContrast) it.border(0.5.dp, c.divider, pill) else it }
    if (progress == null) {
        LinearProgressIndicator(
            modifier = trackModifier,
            color = color,
            trackColor = trackColor,
        )
    } else {
        val animated by animateFloatAsState(
            targetValue = progress.coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 160, easing = PressEaseOut),
            label = "mbProgress",
        )
        Box(modifier = trackModifier) {
            if (animated > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animated.coerceAtLeast(0.015f))
                        .clip(pill)
                        .background(color),
                )
            }
        }
    }
}

@Composable
fun MBrowserSegmentedBar(
    segments: List<Pair<Float, Color>>,
    modifier: Modifier = Modifier,
    height: Dp = 10.dp,
    trackColor: Color = MBrowserColors.surfaceQuiet,
) {
    val c = MBrowserColors
    val reducedMotion = LocalReducedMotion.current
    val pill = RoundedCornerShape(999.dp)
    val visibleSegments = remember(segments) {
        segments.filter { it.first > 0.002f }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(pill)
            .background(trackColor)
            .let { if (c.isHighContrast) it.border(0.5.dp, c.divider, pill) else it },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        visibleSegments.forEachIndexed { idx, (rawWeight, segColor) ->
            val weight by animateFloatAsState(
                targetValue = rawWeight.coerceAtLeast(0.01f),
                animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220, easing = PressEaseOut),
                label = "seg-$idx",
            )
            Box(
                modifier = Modifier
                    .weight(weight)
                    .fillMaxHeight()
                    .background(segColor),
            )
        }
        val used = visibleSegments.sumOf { it.first.toDouble() }.toFloat()
        val remainder = (1f - used).coerceAtLeast(0f)
        if (remainder > 0.005f) {
            Spacer(Modifier.weight(remainder))
        }
    }
}

@Composable
fun MBrowserRuleList(
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    bordered: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    val bg = containerColor ?: if (LocalInsideSheet.current) c.canvas else c.surface
    CompositionLocalProvider(LocalInsideRuleList provides true) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .let { if (bordered) it.border(BorderStroke(c.controlBorderWidth, c.divider), shape) else it },
            content = content,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RuleListRow(
    title: String,
    detail: String? = null,
    leadingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    active: Boolean = false,
    privateHighlight: Boolean = false,
    showBottomDivider: Boolean = true,
    showChevron: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = MBrowserColors
    val insideGroup = LocalInsideRuleList.current
    val bg = when {
        active && privateHighlight -> c.privateQuiet
        active -> c.accentQuiet
        else -> Color.Transparent
    }
    val iconTint = when {
        privateHighlight -> c.privateInk
        active -> c.accent
        else -> c.inkSecondary
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (insideGroup && active) 4.dp else 0.dp,
                    vertical = if (active) 3.dp else 1.dp,
                )
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .let {
                    when {
                        onClick == null -> it
                        onLongClick != null -> it.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                        else -> it.clickable(onClick = onClick)
                    }
                }
                .heightIn(min = 54.dp)
                .padding(
                    horizontal = if (insideGroup) 14.dp else if (active) 10.dp else 6.dp,
                    vertical = 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(21.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailing != null) {
                trailing()
            } else if (onClick != null && showChevron) {
                Icon(
                    imageVector = MBrowserIcons.Next,
                    contentDescription = null,
                    tint = c.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (showBottomDivider) {
            HorizontalDivider(
                modifier = if (insideGroup) Modifier.padding(horizontal = 14.dp) else Modifier,
                thickness = 1.dp,
                color = c.divider,
            )
        }
    }
}

@Composable
fun ActionTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val reducedMotion = LocalReducedMotion.current
    val outerShape = RoundedCornerShape(14.dp)
    val pillShape = RoundedCornerShape(11.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(outerShape)
            .background(c.surfaceQuiet)
            .border(
                width = if (c.isHighContrast) c.controlBorderWidth else 0.75.dp,
                color = c.divider,
                shape = outerShape,
            )
            .padding(3.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            tabs.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                val pillBg by animateColorAsState(
                    targetValue = if (selected) c.surface else Color.Transparent,
                    animationSpec = tween(if (reducedMotion) 0 else 110),
                    label = "tabPillBg-$idx",
                )
                val textColor by animateColorAsState(
                    targetValue = if (selected) c.ink else c.inkSecondary,
                    animationSpec = tween(if (reducedMotion) 0 else 110),
                    label = "tabPillFg-$idx",
                )
                Box(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .widthIn(min = MBrowserTokens.TouchTarget)
                        .clip(pillShape)
                        .background(pillBg)
                        .let {
                            if (selected) it.border(1.dp, c.divider, pillShape) else it
                        }
                        .clickable { onSelect(idx) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = textColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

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
                        color = if (enabled) c.ink else c.inkSecondary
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
                text = selected,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) c.ink else c.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = MBrowserIcons.Collapse,
                contentDescription = "Выбрать «$label»",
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
                        title = opt,
                        detail = optionSubtitles[opt],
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
                                    contentDescription = "Выбрано",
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
fun MBrowserToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    showBottomDivider: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = MBrowserColors
    val insideGroup = LocalInsideRuleList.current
    val reducedMotion = LocalReducedMotion.current
    val trackBg by animateColorAsState(
        targetValue = if (checked) c.accent else c.surfaceQuiet,
        animationSpec = tween(if (reducedMotion) 0 else 120, easing = PressEaseOut),
        label = "toggleTrack",
    )
    val trackBorder by animateColorAsState(
        targetValue = if (checked) c.accent else c.controlOutline,
        animationSpec = tween(if (reducedMotion) 0 else 120, easing = PressEaseOut),
        label = "toggleBorder",
    )
    val thumbColor = if (checked) c.onAccent else c.inkSecondary
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 24.dp else 4.dp,
        animationSpec = tween(if (reducedMotion) 0 else 120, easing = PressEaseOut),
        label = "toggleThumb",
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Switch) { onCheckedChange(!checked) }
                .heightIn(min = 54.dp)
                .semantics { stateDescription = if (checked) "Включено" else "Выключено" }
                .padding(horizontal = if (insideGroup) 14.dp else 4.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
            }
            Box(
                modifier = Modifier.size(MBrowserTokens.TouchTarget),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 46.dp, height = 26.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(trackBg)
                        .border(c.controlBorderWidth, trackBorder, RoundedCornerShape(999.dp)),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        modifier = Modifier
                            .offset(x = thumbOffset)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(thumbColor)
                    )
                }
            }
        }
        if (showBottomDivider) {
            HorizontalDivider(
                modifier = if (insideGroup) Modifier.padding(horizontal = 14.dp) else Modifier,
                thickness = 1.dp,
                color = c.divider,
            )
        }
    }
}

@Composable
fun MinimalToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    MBrowserToggleRow(
        title = title,
        subtitle = subtitle,
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}

@Composable
fun StatusTag(
    text: String,
    tone: SemanticTone = SemanticTone.NEUTRAL,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val fg = toneForeground(tone)
    val bg = when (tone) {
        SemanticTone.NEUTRAL -> c.surfaceQuiet
        else -> toneBackground(tone)
    }
    val pillShape = RoundedCornerShape(999.dp)
    Box(
        modifier = modifier
            .clip(pillShape)
            .background(bg)
            .border(
                width = if (c.isHighContrast) 1.dp else 0.75.dp,
                color = if (c.isHighContrast) fg.copy(alpha = 0.65f) else fg.copy(alpha = 0.25f),
                shape = pillShape,
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun StatusPill(
    text: String,
    tone: SemanticTone = SemanticTone.NEUTRAL,
    modifier: Modifier = Modifier,
) = StatusTag(text = text, tone = tone, modifier = modifier)

@Composable
fun StatusBox(
    title: String,
    detail: String? = null,
    tone: SemanticTone = SemanticTone.NEUTRAL,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val barColor = when (tone) {
        SemanticTone.NEUTRAL, SemanticTone.POSITIVE -> c.accent
        SemanticTone.WARNING -> c.warning
        SemanticTone.ERROR -> c.error
        SemanticTone.PRIVATE -> c.privateInk
    }
    val bgColor = toneBackground(tone)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(barColor)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = c.ink,
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp),
                    color = c.ink,
                )
            }
        }
    }
}

@Composable
fun EmptyStateView(
    icon: ImageVector,
    title: String,
    detail: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 28.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = c.accent,
            modifier = Modifier.size(27.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp),
            color = c.ink,
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            color = c.inkSecondary,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        val hasPrimary = !actionLabel.isNullOrBlank() && onAction != null
        val hasSecondary = !secondaryActionLabel.isNullOrBlank() && onSecondaryAction != null
        if (hasPrimary || hasSecondary) {
            MBrowserActionsRow {
                if (hasPrimary) {
                    MBrowserPrimaryButton(label = actionLabel, onClick = onAction)
                }
                if (hasSecondary) {
                    MBrowserTextButton(label = secondaryActionLabel, onClick = onSecondaryAction)
                }
            }
        }
    }
}

@Composable
fun MBrowserDisclosure(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badge: (@Composable () -> Unit)? = null,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by remember(initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    MBrowserControlledDisclosure(
        title = title,
        expanded = expanded,
        onToggle = { expanded = !expanded },
        modifier = modifier,
        subtitle = subtitle,
        badge = badge,
        content = content,
    )
}

@Composable
fun MBrowserControlledDisclosure(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badge: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val reducedMotion = LocalReducedMotion.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onToggle)
                .heightIn(min = MBrowserTokens.TouchTarget)
                .padding(horizontal = 4.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (badge != null) {
                    badge()
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = c.inkSecondary,
                    )
                }
            }
            Icon(
                imageVector = if (expanded) MBrowserIcons.Expand else MBrowserIcons.Collapse,
                contentDescription = if (expanded) "Свернуть" else "Развернуть",
                tint = c.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = if (reducedMotion) fadeIn(tween(0)) else expandVertically(tween(140)) + fadeIn(tween(140)),
            exit = if (reducedMotion) fadeOut(tween(0)) else shrinkVertically(tween(120)) + fadeOut(tween(120)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                content = content,
            )
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
fun MBrowserBanner(
    message: String,
    undoLabel: String? = null,
    onUndo: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .clip(MBrowserTokens.ControlShape)
            .background(c.accentQuiet)
            .let {
                if (c.isHighContrast) it.border(1.dp, c.controlOutline, MBrowserTokens.ControlShape) else it
            }
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp),
            color = c.ink,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!undoLabel.isNullOrBlank() && onUndo != null) {
            MBrowserTextButton(label = undoLabel, onClick = onUndo)
        } else {
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = "Закрыть уведомление",
                onClick = onDismiss,
                tint = c.ink,
            )
        }
    }
}

@Composable
fun UndoSnackbarBanner(
    message: String,
    undoLabel: String? = null,
    onUndo: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) = MBrowserBanner(
    message = message,
    undoLabel = undoLabel,
    onUndo = onUndo,
    onDismiss = onDismiss,
    modifier = modifier,
)

@Immutable
data class MetricTileData(
    val label: String,
    val value: String,
    val caption: String? = null,
    val icon: ImageVector? = null,
    val tone: SemanticTone = SemanticTone.NEUTRAL,
)

@Composable
fun MBrowserRichMetricGrid(
    items: List<MetricTileData>,
    modifier: Modifier = Modifier,
    labelFirst: Boolean = false,
) {
    val c = MBrowserColors
    val tileShape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { item ->
                    val valueColor = when (item.tone) {
                        SemanticTone.NEUTRAL -> c.ink
                        else -> toneForeground(item.tone)
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(tileShape)
                            .background(c.surface)
                            .border(c.controlBorderWidth, c.divider, tileShape)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (labelFirst) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (item.icon != null) {
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = null,
                                        tint = c.inkSecondary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = item.value,
                                style = MBrowserTypographyExtra.metricValue,
                                color = valueColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            if (item.icon != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.inkSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = null,
                                        tint = c.accent,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                                Text(
                                    text = item.value,
                                    style = MBrowserTypographyExtra.metricValue,
                                    color = valueColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Text(
                                    text = item.value,
                                    style = MBrowserTypographyExtra.metricValue,
                                    color = valueColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = item.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = c.inkSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (!item.caption.isNullOrBlank()) {
                            Text(
                                text = item.caption,
                                style = MaterialTheme.typography.labelMedium,
                                color = c.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (pair.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun MBrowserMetricGrid(
    items: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
    labelFirst: Boolean = false,
) {
    MBrowserRichMetricGrid(
        items = items.map { (label, value) -> MetricTileData(label = label, value = value) },
        modifier = modifier,
        labelFirst = labelFirst,
    )
}

@Composable
fun SheetHeaderBar(
    title: String,
    onClose: () -> Unit,
    extraActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (extraActions != null) extraActions()
                MBrowserIconButton(
                    icon = MBrowserIcons.Close,
                    contentDescription = "Закрыть",
                    onClick = onClose,
                )
            }
        }
        HorizontalDivider(thickness = 1.dp, color = c.divider)
    }
}

@Composable
fun MBrowserBottomSheet(
    title: String,
    onDismiss: () -> Unit,
    extraHeaderActions: (@Composable RowScope.() -> Unit)? = null,
    scrollableBody: Boolean = true,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val overlayKeyboard = LocalKeyboardOverlaysContent.current
    MBrowserModalSheet(onDismiss, overlayKeyboard) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .then(if (overlayKeyboard) Modifier else Modifier.imePadding())
                .navBarBottomUnlessIme(overlayKeyboard)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(c.divider),
                )
            }
            SheetHeaderBar(
                title = title,
                onClose = onDismiss,
                extraActions = extraHeaderActions,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .let { if (scrollableBody) it.verticalScroll(rememberScrollState()) else it }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = body,
            )
            if (footer != null) {
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    content = footer,
                )
            }
        }
    }
}

@Composable
fun MBrowserModalSheet(
    onDismiss: () -> Unit,
    overlayKeyboard: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    CompositionLocalProvider(LocalInsideSheet provides true) {
        if (!overlayKeyboard) {
            ModalBottomSheet(
                onDismissRequest = onDismiss,
                modifier = Modifier.statusBarsPadding().padding(top = 12.dp),
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = c.surface,
                scrimColor = c.scrim,
                shape = MBrowserTokens.SheetTopShape,
                contentWindowInsets = { WindowInsets(0) },
                dragHandle = null,
                content = {
                    SheetRefreshRate()
                    DialogKeyboardMode(false)
                    if (c.isHighContrast || c.isDark) {
                        HorizontalDivider(thickness = c.controlBorderWidth, color = c.divider)
                    }
                    content()
                },
            )
        } else {
            // Material's sheet applies IME padding to its outer layout.
            Dialog(
                onDismissRequest = onDismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                SheetRefreshRate(disableWindowAnimation = true)
                DialogKeyboardMode(true)
                val reducedMotion = LocalReducedMotion.current
                val opening = remember { Animatable(if (reducedMotion) 1f else 0f) }
                LaunchedEffect(reducedMotion) {
                    if (reducedMotion) opening.snapTo(1f)
                    else opening.animateTo(1f, tween(durationMillis = 220, easing = PressEaseOut))
                }
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.matchParentSize().drawBehind {
                        drawRect(c.scrim.copy(alpha = c.scrim.alpha * opening.value))
                    }.clickable(onClick = onDismiss))
                    Surface(
                        modifier = Modifier.align(Alignment.BottomCenter).statusBarsPadding().padding(top = 12.dp)
                            .widthIn(max = 480.dp).fillMaxWidth()
                            .graphicsLayer {
                                val fraction = opening.value
                                translationY = (1f - fraction) * 32.dp.toPx()
                                alpha = fraction
                            }
                            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                        shape = MBrowserTokens.SheetTopShape,
                        color = c.surface,
                        border = if (c.isHighContrast || c.isDark) BorderStroke(c.controlBorderWidth, c.divider) else null,
                    ) {
                        Column(content = content)
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetRefreshRate(disableWindowAnimation: Boolean = false) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val reducedMotion = LocalReducedMotion.current
    DisposableEffect(view, window, reducedMotion, disableWindowAnimation) {
        if (disableWindowAnimation) window?.setWindowAnimations(0)
        if (!reducedMotion) {
            if (Build.VERSION.SDK_INT >= 35) {
                view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
            } else if (window != null) {
                val display = view.display
                val mode = display?.mode
                val fastest = display?.supportedModes?.filter {
                    it.physicalWidth == mode?.physicalWidth && it.physicalHeight == mode.physicalHeight
                }?.maxOfOrNull { it.refreshRate }
                if (fastest != null && fastest > 60f) {
                    window.attributes = window.attributes.apply { preferredRefreshRate = fastest }
                }
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= 35 && !reducedMotion) {
                view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
            }
        }
    }
}

@Composable
fun MinimalSegmentedTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) = ActionTabRow(tabs = options, selectedIndex = selectedIndex, onSelect = onSelect, modifier = modifier)

@Composable
fun NumericParamFieldWithWarning(
    label: String,
    value: Int,
    recommendedLabel: String,
    isOutOfRecommended: (Int) -> Boolean,
    riskWarning: String,
    onValueCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
    recommendationNote: String = "Рекомендуется: $recommendedLabel",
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
                title = if (parsed == null) "Введите положительное целое число" else "Вне рекомендуемого диапазона",
                detail = if (parsed == null) "Значение сохранится после ввода числа." else riskWarning,
                tone = SemanticTone.WARNING,
            )
        }
    }
}

val LocalKeyboardOverlaysContent = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
fun Modifier.navBarBottomUnlessIme(
    overlayKeyboard: Boolean = LocalKeyboardOverlaysContent.current,
): Modifier = if (overlayKeyboard) {
    this.navigationBarsPadding()
} else {
    this.windowInsetsPadding(
        WindowInsets.navigationBars.exclude(WindowInsets.ime).only(WindowInsetsSides.Bottom)
    )
}

/** Compose applies IME insets to the content; ensure the dialog window resizes unless overlay mode is active. */
@Composable
fun DialogKeyboardMode(overlaysContent: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
    androidx.compose.runtime.SideEffect {
        @Suppress("DEPRECATION")
        window?.setSoftInputMode(
            if (overlaysContent) android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            else android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
    }
}
