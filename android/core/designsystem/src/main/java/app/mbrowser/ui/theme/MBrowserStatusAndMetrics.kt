package app.mbrowser.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import app.mbrowser.core.designsystem.R
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
                contentDescription = stringResource(
                    if (expanded) R.string.disclosure_collapse else R.string.disclosure_expand,
                ),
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
                contentDescription = stringResource(R.string.banner_dismiss),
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
                    MetricGridTile(item = item, tileShape = tileShape, labelFirst = labelFirst, modifier = Modifier.weight(1f))
                }
                if (pair.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MetricGridTile(
    item: MetricTileData,
    tileShape: RoundedCornerShape,
    labelFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val valueColor = if (item.tone == SemanticTone.NEUTRAL) c.ink else toneForeground(item.tone)
    Column(
        modifier = modifier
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
                    Icon(item.icon, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(15.dp))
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
            MetricTileStandardContent(item = item, valueColor = valueColor)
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

@Composable
private fun MetricTileStandardContent(item: MetricTileData, valueColor: Color) {
    val c = MBrowserColors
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
            Icon(item.icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(17.dp))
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
