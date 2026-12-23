package app.mbrowser.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.viewmodel.FindInPageState

private const val PULL_TRIGGER_THRESHOLD = 0.99f
private const val MATCH_WEIGHT_SEMI = 0.92f

@Composable
internal fun BrowserFindInPageBar(
    findState: FindInPageState,
    onQueryChange: (String) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleCase: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 640.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag(MBrowserTestTags.FIND_IN_PAGE_BAR),
        shape = MBrowserTokens.ControlShape,
        color = c.surface,
        shadowElevation = 4.dp,
        border = BorderStroke(c.controlBorderWidth, c.controlOutline),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = findState.query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onNext() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(MBrowserTestTags.FIND_IN_PAGE_INPUT),
                    decorationBox = { inner ->
                        if (findState.query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.find_in_page),
                                style = MaterialTheme.typography.bodyMedium,
                                color = c.inkSecondary,
                            )
                        }
                        inner()
                    },
                )
            }
            if (findState.query.isNotEmpty()) {
                val countText = when {
                    findState.failed -> stringResource(R.string.common_error)
                    findState.searching -> "…"
                    findState.total > 0 -> "${findState.current}/${findState.total}"
                    else -> "0/0"
                }
                val countColor = when {
                    findState.failed -> c.error
                    findState.searching -> c.inkSecondary
                    findState.total > 0 -> c.ink
                    else -> c.error
                }
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                    color = countColor,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .testTag(MBrowserTestTags.FIND_IN_PAGE_COUNT),
                )
            }
            Box(
                modifier = Modifier
                    .heightIn(min = MBrowserTokens.TouchTarget)
                    .clip(MBrowserTokens.BadgeShape)
                    .background(if (findState.matchCase) c.accentQuiet else c.surfaceQuiet)
                    .border(
                        width = c.controlBorderWidth,
                        color = if (findState.matchCase) c.accent else c.divider,
                        shape = MBrowserTokens.BadgeShape,
                    )
                    .clickable(onClick = onToggleCase)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Aa",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (findState.matchCase) c.accent else c.inkSecondary,
                )
            }
            MBrowserIconButton(
                icon = MBrowserIcons.Expand,
                contentDescription = stringResource(R.string.find_prev_match),
                onClick = onPrev,
                modifier = Modifier.testTag(MBrowserTestTags.FIND_IN_PAGE_PREV),
                iconSize = 18.dp,
            )
            MBrowserIconButton(
                icon = MBrowserIcons.Collapse,
                contentDescription = stringResource(R.string.find_next_match),
                onClick = onNext,
                modifier = Modifier.testTag(MBrowserTestTags.FIND_IN_PAGE_NEXT),
                iconSize = 18.dp,
            )
            MBrowserIconButton(
                icon = MBrowserIcons.Close,
                contentDescription = stringResource(R.string.find_close),
                onClick = onClose,
                modifier = Modifier.testTag(MBrowserTestTags.FIND_IN_PAGE_CLOSE),
                iconSize = 18.dp,
            )
        }
    }
}

@Composable
internal fun PullToRefreshIndicatorStrip(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val readyToRelease = progress >= PULL_TRIGGER_THRESHOLD
    Surface(
        modifier = modifier.padding(top = 14.dp),
        shape = RoundedCornerShape(20.dp),
        color = if (readyToRelease) c.accent else c.surface.copy(alpha = MATCH_WEIGHT_SEMI),
        shadowElevation = 4.dp,
        border = BorderStroke(c.controlBorderWidth, if (readyToRelease) c.accent else c.divider),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = MBrowserIcons.Refresh,
                contentDescription = null,
                tint = if (readyToRelease) c.onAccent else c.accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(
                    if (readyToRelease) R.string.pull_release_refresh else R.string.pull_to_refresh,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = if (readyToRelease) c.onAccent else c.ink,
            )
        }
    }
}
