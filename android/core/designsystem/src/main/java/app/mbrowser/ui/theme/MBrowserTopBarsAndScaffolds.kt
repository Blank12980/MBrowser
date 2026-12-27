@file:OptIn(ExperimentalLayoutApi::class)

package app.mbrowser.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import app.mbrowser.core.designsystem.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun MBrowserCompactTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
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
            contentDescription = stringResource(R.string.nav_back),
            onClick = onBack,
            tint = contentColor,
        )
        if (title.isNotEmpty() || !subtitle.isNullOrBlank()) {
            Column(modifier = Modifier.weight(1f)) {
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
                    )
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MBrowserColors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
            .background(c.canvas),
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
                .navBarBottomUnlessIme(),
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
            easing = MBrowserPressEaseOut,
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
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 160, easing = MBrowserPressEaseOut),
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
                animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220, easing = MBrowserPressEaseOut),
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
                        .heightIn(min = MBrowserTokens.TouchTarget)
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
fun MinimalSegmentedTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) = ActionTabRow(tabs = options, selectedIndex = selectedIndex, onSelect = onSelect, modifier = modifier)
