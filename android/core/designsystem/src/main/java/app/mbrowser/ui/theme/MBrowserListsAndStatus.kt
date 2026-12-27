@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mbrowser.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.mbrowser.core.designsystem.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val LocalInsideRuleList = staticCompositionLocalOf { false }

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
fun MBrowserToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    showBottomDivider: Boolean = true,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = MBrowserColors
    val insideGroup = LocalInsideRuleList.current
    val reducedMotion = LocalReducedMotion.current
    val trackBg by animateColorAsState(
        targetValue = if (checked) c.accent else c.surfaceQuiet,
        animationSpec = tween(if (reducedMotion) 0 else 120, easing = MBrowserPressEaseOut),
        label = "toggleTrack",
    )
    val trackBorder by animateColorAsState(
        targetValue = if (checked) c.accent else c.controlOutline,
        animationSpec = tween(if (reducedMotion) 0 else 120, easing = MBrowserPressEaseOut),
        label = "toggleBorder",
    )
    val thumbColor = if (checked) c.onAccent else c.inkSecondary
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 24.dp else 4.dp,
        animationSpec = tween(if (reducedMotion) 0 else 120, easing = MBrowserPressEaseOut),
        label = "toggleThumb",
    )

    val toggleStateLabel = stringResource(if (checked) R.string.toggle_state_on else R.string.toggle_state_off)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                )
                .heightIn(min = 54.dp)
                .semantics { stateDescription = toggleStateLabel }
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
                            .background(thumbColor),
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
            .background(bgColor),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(barColor),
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
