package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mbrowser.data.StorageCategory
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserProgressBar
import kotlin.math.roundToInt

internal const val DATA_NOT_MEASURED = "—"
private const val PERCENT_SCALE = 100f

internal fun sizeOrDash(measured: Boolean, bytes: Long): String =
    if (measured) formatFileSizeRu(bytes) else DATA_NOT_MEASURED

internal fun sharePercentLabel(share: Float): String {
    val pct = (share * PERCENT_SCALE).roundToInt()
    return when {
        share <= 0f -> "0%"
        pct == 0 -> "<1%"
        else -> "$pct%"
    }
}

@Composable
internal fun AnalyticsCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface)
            .border(c.controlBorderWidth, c.divider, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
internal fun LegendMetricColumn(
    dotColor: Color,
    title: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MemoryGaugeRow(
    title: String,
    valueText: String,
    progress: Float,
    barColor: Color,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = c.ink,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = c.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        MBrowserProgressBar(progress = progress, height = 6.dp, color = barColor)
    }
}

@Composable
internal fun TabLegendChip(
    label: String,
    count: Int,
    dotColor: Color,
) {
    val c = MBrowserColors
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(c.surfaceQuiet)
            .border(0.75.dp, c.divider, shape)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
        Text(text = "$label: $count", style = MaterialTheme.typography.labelMedium, color = c.ink, maxLines = 1)
    }
}

@Composable
internal fun StorageAnalyticsRow(
    category: StorageCategory,
    share: Float,
    dotColor: Color,
    showDivider: Boolean,
    onClick: (() -> Unit)?,
) {
    val c = MBrowserColors
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .let { if (onClick != null) it.clickable(onClick = onClick) else it }
                .padding(vertical = 8.dp, horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = category.id.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${formatFileSizeRu(category.bytes)} · ${sharePercentLabel(share)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.ink,
                    maxLines = 1,
                )
                if (onClick != null) {
                    Icon(MBrowserIcons.Next, contentDescription = null, tint = c.inkSecondary, modifier = Modifier.size(16.dp))
                }
            }
            MBrowserProgressBar(progress = share, height = 4.dp, color = dotColor)
            Text(
                text = category.id.detail,
                style = MaterialTheme.typography.bodySmall,
                color = c.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showDivider) {
            HorizontalDivider(thickness = 1.dp, color = c.divider)
        }
    }
}
