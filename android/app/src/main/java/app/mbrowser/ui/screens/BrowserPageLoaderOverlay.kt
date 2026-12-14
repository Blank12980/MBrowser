package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mbrowser.R
import app.mbrowser.data.PageLoadState
import app.mbrowser.ui.theme.MBrowserActionsRow
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserProgressBar
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTestTags
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTokens
import app.mbrowser.ui.theme.SemanticTone
import app.mbrowser.ui.theme.StatusBox
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private const val LOADER_REVEAL_MIN_PROGRESS = 20
private const val LOADER_REVEAL_MIN_ELAPSED_MS = 3_000L
private const val LOADER_ELAPSED_TICK_MS = 500L
private const val LOADER_MILLIS_PER_SECOND = 1_000f

/** Читает активную загрузку сам, чтобы её шаги не перекомпоновывали весь экран сайта. */
@Composable
internal fun ActivePageLoadOverlay(
    loadFlow: StateFlow<PageLoadState?>,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onRevealPage: () -> Unit,
) {
    val loadState by loadFlow.collectAsStateWithLifecycle()
    loadState?.let {
        PageTransitionLoaderOverlay(
            loadState = it,
            onStop = onStop,
            onRetry = onRetry,
            onRevealPage = onRevealPage,
        )
    }
}

/** Полоса прогресса в панели: единственный потребитель шагов прогресса страницы. */
@Composable
internal fun DockProgressBar(progressFlow: StateFlow<Int>) {
    val progress by progressFlow.collectAsStateWithLifecycle()
    if (progress in 1..99) {
        val c = MBrowserColors
        MBrowserProgressBar(
            progress = progress / 100f,
            height = 3.dp,
            color = c.accent,
            trackColor = c.surfaceQuiet,
        )
    }
}

@Composable
internal fun PageTransitionLoaderOverlay(
    loadState: PageLoadState,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onRevealPage: () -> Unit,
) {
    val c = MBrowserColors
    val logListState = rememberLazyListState()
    LaunchedEffect(loadState.logs.size) {
        if (loadState.logs.isNotEmpty()) {
            logListState.scrollToItem(loadState.logs.lastIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag(MBrowserTestTags.PAGE_LOADER_OVERLAY)
            .background(c.canvas)
            .clickable(enabled = true, onClick = {})
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(c.accentQuiet),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(MBrowserIcons.Globe, contentDescription = null, tint = c.accent, modifier = Modifier.size(21.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = loadState.host.ifBlank { stringResource(R.string.loader_title) },
                        style = MaterialTheme.typography.titleLarge,
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = loadState.targetUrl,
                        style = MaterialTheme.typography.labelMedium,
                        color = c.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LinearProgressIndicator(
                    progress = { (loadState.progress.coerceIn(1, 100)) / 100f },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)),
                    color = if (loadState.isInsecureWarning) c.warning else c.accent,
                    trackColor = c.surfaceQuiet,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = loadState.stageLabel, style = MaterialTheme.typography.bodySmall, color = c.ink)
                    LoaderProgressElapsedText(progress = loadState.progress, startedAtMs = loadState.startedAtMs)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LoaderMetricTile(
                    label = stringResource(R.string.loader_route),
                    value = loadState.routeLabel,
                    modifier = Modifier.weight(1f),
                )
                LoaderMetricTile(
                    label = stringResource(R.string.loader_protocol),
                    value = loadState.protocolLabel,
                    warning = loadState.isInsecureWarning,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LoaderElapsedMetricTile(startedAtMs = loadState.startedAtMs, modifier = Modifier.weight(1f))
                LoaderMetricTile(
                    label = stringResource(R.string.loader_blocks_redirects),
                    value = "${loadState.blockedCount} / ${loadState.redirectedCount}",
                    modifier = Modifier.weight(1f),
                )
            }

            if (loadState.isInsecureWarning) {
                StatusBox(
                    title = stringResource(R.string.tracker_connection_insecure),
                    detail = stringResource(R.string.loader_insecure_msg),
                    tone = SemanticTone.WARNING,
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(MBrowserTokens.CardShape)
                    .background(c.surface)
                    .border(1.dp, c.divider, MBrowserTokens.CardShape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(text = stringResource(R.string.loader_log_title), style = MaterialTheme.typography.titleSmall, color = c.ink)
                HorizontalDivider(thickness = 1.dp, color = c.divider)
                LazyColumn(
                    state = logListState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(
                        items = loadState.logs,
                        key = { idx, entry -> "$idx:${entry.elapsedMs}:${entry.stage}" },
                    ) { _, entry ->
                        Text(
                            text = stringResource(R.string.loader_log_entry, entry.elapsedMs, entry.stage, entry.message),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                            ),
                            color = if (entry.isWarning) c.warning else c.inkSecondary,
                        )
                    }
                }
            }

            MBrowserActionsRow {
                MBrowserSecondaryButton(
                    label = stringResource(R.string.common_stop),
                    icon = MBrowserIcons.Stop,
                    onClick = onStop,
                )
                MBrowserTextButton(
                    label = stringResource(R.string.common_retry),
                    icon = MBrowserIcons.Refresh,
                    onClick = onRetry,
                )
                LoaderRevealButton(
                    progress = loadState.progress,
                    startedAtMs = loadState.startedAtMs,
                    onRevealPage = onRevealPage,
                )
            }
        }
    }
}

@Composable
private fun rememberLoaderElapsedText(startedAtMs: Long): String {
    var nowMs by remember(startedAtMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtMs) {
        while (true) {
            delay(LOADER_ELAPSED_TICK_MS)
            nowMs = System.currentTimeMillis()
        }
    }
    val elapsedMs = (nowMs - startedAtMs).coerceAtLeast(0L)
    return stringResource(R.string.loader_elapsed_sec, elapsedMs / LOADER_MILLIS_PER_SECOND)
}

@Composable
private fun LoaderProgressElapsedText(progress: Int, startedAtMs: Long) {
    val c = MBrowserColors
    val elapsedText = rememberLoaderElapsedText(startedAtMs)
    Text(
        text = "$progress% · $elapsedText",
        style = MaterialTheme.typography.labelMedium,
        color = c.inkSecondary,
    )
}

@Composable
private fun LoaderElapsedMetricTile(startedAtMs: Long, modifier: Modifier = Modifier) {
    val elapsedText = rememberLoaderElapsedText(startedAtMs)
    LoaderMetricTile(label = stringResource(R.string.loader_timeout), value = elapsedText, modifier = modifier)
}

@Composable
private fun LoaderRevealButton(
    progress: Int,
    startedAtMs: Long,
    onRevealPage: () -> Unit,
) {
    val progressReady = progress >= LOADER_REVEAL_MIN_PROGRESS
    var elapsedReady by remember(startedAtMs) {
        mutableStateOf(System.currentTimeMillis() - startedAtMs >= LOADER_REVEAL_MIN_ELAPSED_MS)
    }
    LaunchedEffect(startedAtMs, progressReady) {
        if (!progressReady && !elapsedReady) {
            val remaining = LOADER_REVEAL_MIN_ELAPSED_MS - (System.currentTimeMillis() - startedAtMs)
            if (remaining > 0L) delay(remaining)
            elapsedReady = true
        }
    }
    if (progressReady || elapsedReady) {
        MBrowserTextButton(
            label = stringResource(R.string.loader_show_page),
            onClick = onRevealPage,
            modifier = Modifier.testTag(MBrowserTestTags.PAGE_LOADER_SHOW_NOW_BUTTON),
        )
    }
}

@Composable
private fun LoaderMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
) {
    val c = MBrowserColors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(c.surfaceQuiet)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = c.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (warning) c.warning else c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
