package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.book.ComicExportFormat
import app.mbrowser.engine.book.ComicReadingMode
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.RuleListRow
import kotlinx.coroutines.flow.distinctUntilChanged

private const val MAX_COMIC_ZOOM = 5f
private const val DOUBLE_TAP_COMIC_ZOOM = 2.3f
private const val ZOOM_ACTIVE_EPSILON = 1.02f
private const val ZOOM_PAN_EPSILON = 1.05f
private const val DOUBLE_TAP_RESET_THRESHOLD = 1.15f
private const val PAN_X_FACTOR = 0.5f
private const val PAN_Y_FACTOR = 0.45f
private const val LEFT_TAP_ZONE_END = 0.28f
private const val RIGHT_TAP_ZONE_START = 0.72f
private const val WEBTOON_PLACEHOLDER_HEIGHT_DP = 320

@Composable
internal fun ComicZoomablePageViewport(
    image: Bitmap,
    pageIndex: Int,
    readingMode: ComicReadingMode,
    composeFilter: ColorFilter?,
    modifier: Modifier = Modifier,
    onStepPrev: () -> Unit,
    onStepNext: () -> Unit,
    onToggleChrome: () -> Unit,
) {
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember(pageIndex) { mutableFloatStateOf(1f) }
    var pan by remember(pageIndex) { mutableStateOf(Offset.Zero) }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextZoom = (zoom * zoomChange).coerceIn(1f, MAX_COMIC_ZOOM)
        zoom = nextZoom
        if (nextZoom <= ZOOM_ACTIVE_EPSILON) {
            pan = Offset.Zero
        } else {
            val maxX = viewportSize.width * (nextZoom - 1f) * PAN_X_FACTOR
            val maxY = viewportSize.height * (nextZoom - 1f) * PAN_Y_FACTOR
            pan = Offset(
                (pan.x + panChange.x).coerceIn(-maxX, maxX),
                (pan.y + panChange.y).coerceIn(-maxY, maxY),
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
            .transformable(state = transformState, canPan = { zoom > ZOOM_ACTIVE_EPSILON }, lockRotationOnZoomPan = true)
            .pointerInput(pageIndex, readingMode, zoom) {
                detectTapGestures(
                    onDoubleTap = {
                        if (zoom > DOUBLE_TAP_RESET_THRESHOLD) {
                            zoom = 1f
                            pan = Offset.Zero
                        } else {
                            zoom = DOUBLE_TAP_COMIC_ZOOM
                        }
                    },
                    onTap = { tapOffset ->
                        if (zoom <= ZOOM_PAN_EPSILON && viewportSize.width > 0) {
                            val fracX = tapOffset.x / viewportSize.width.toFloat()
                            when {
                                fracX < LEFT_TAP_ZONE_END -> {
                                    if (readingMode == ComicReadingMode.MANGA_RTL) onStepNext() else onStepPrev()
                                }
                                fracX > RIGHT_TAP_ZONE_START -> {
                                    if (readingMode == ComicReadingMode.MANGA_RTL) onStepPrev() else onStepNext()
                                }
                                else -> onToggleChrome()
                            }
                        } else {
                            onToggleChrome()
                        }
                    },
                )
            }
            .graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            },
        contentAlignment = Alignment.Center,
    ) {
        val ratio = image.width.toFloat() / image.height.coerceAtLeast(1)
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = stringResource(R.string.pdf_page_n, pageIndex + 1),
            modifier = Modifier.fillMaxWidth().aspectRatio(ratio),
            contentScale = ContentScale.Fit,
            colorFilter = composeFilter,
        )
    }
}

@Composable
internal fun ComicWebtoonStrip(
    pageCount: Int,
    initialPage: Int,
    showTranslated: Boolean,
    composeFilter: ColorFilter?,
    loadPage: suspend (Int) -> Bitmap?,
    loadTranslatedPage: suspend (Int) -> Bitmap?,
    onVisiblePageChanged: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialPage.coerceAtLeast(0))

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { idx -> onVisiblePageChanged(idx) }
    }

    var viewportWidth by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    val zoomState = rememberTransformableState { zoomChange, panChange, _ ->
        val next = (zoom * zoomChange).coerceIn(1f, MAX_COMIC_ZOOM)
        zoom = next
        if (next <= ZOOM_ACTIVE_EPSILON) {
            panX = 0f
        } else {
            val maxX = viewportWidth.width * (next - 1f) * PAN_X_FACTOR
            panX = (panX + panChange.x).coerceIn(-maxX, maxX)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportWidth = it }
            .transformable(state = zoomState, canPan = { zoom > ZOOM_ACTIVE_EPSILON }, lockRotationOnZoomPan = true)
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        if (zoom > DOUBLE_TAP_RESET_THRESHOLD) {
                            zoom = 1f
                            panX = 0f
                        } else {
                            zoom = DOUBLE_TAP_COMIC_ZOOM
                        }
                    },
                    onTap = { onToggleChrome() },
                )
            }
            .graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = panX
            },
        contentPadding = PaddingValues(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        items(pageCount, key = { it }) { idx ->
            var bmp by remember(idx, showTranslated) { mutableStateOf<Bitmap?>(null) }
            var failed by remember(idx, showTranslated) { mutableStateOf(false) }
            LaunchedEffect(idx, showTranslated) {
                failed = false
                bmp = try {
                    val loaded = if (showTranslated) {
                        loadTranslatedPage(idx) ?: loadPage(idx)
                    } else {
                        loadPage(idx)
                    }
                    if (loaded == null) failed = true
                    loaded
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: java.io.IOException) {
                    failed = true
                    null
                } catch (_: IllegalStateException) {
                    failed = true
                    null
                }
            }
            val currentBmp = bmp
            if (currentBmp != null) {
                val ratio = currentBmp.width.toFloat() / currentBmp.height.coerceAtLeast(1)
                Image(
                    bitmap = currentBmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.pdf_page_n, idx + 1),
                    modifier = Modifier.fillMaxWidth().aspectRatio(ratio),
                    contentScale = ContentScale.FillWidth,
                    colorFilter = composeFilter,
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxWidth().height(WEBTOON_PLACEHOLDER_HEIGHT_DP.dp).background(c.surfaceQuiet),
                    contentAlignment = Alignment.Center,
                ) {
                    if (failed) {
                        Text(
                            text = stringResource(R.string.comic_open_page_failed, (idx + 1).toString()),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                    } else {
                        CircularProgressIndicator(color = c.accent)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ComicExportFormatSheet(
    onSelectFormat: (ComicExportFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MBrowserColors
    MBrowserBottomSheet(title = stringResource(R.string.comic_export_format_title), onDismiss = onDismiss) {
        Text(
            stringResource(R.string.comic_export_format_sub),
            style = MaterialTheme.typography.bodySmall,
            color = c.inkSecondary,
        )
        MBrowserRuleList {
            ComicExportFormat.entries.forEachIndexed { idx, fmt ->
                RuleListRow(
                    title = fmt.label,
                    leadingIcon = MBrowserIcons.Download,
                    showBottomDivider = idx < ComicExportFormat.entries.lastIndex,
                    onClick = {
                        onDismiss()
                        onSelectFormat(fmt)
                    },
                )
            }
        }
    }
}

@Composable
internal fun ComicFileMenuSheet(
    readingMode: ComicReadingMode,
    colorFilter: ReaderColorFilter,
    isInLibrary: Boolean,
    hasAddToLibrary: Boolean,
    onChangeMode: (ComicReadingMode) -> Unit,
    onAddToLibrary: () -> Unit,
    onOpenFilterSheet: () -> Unit,
    onClearTranslationCache: () -> Unit,
    onEnterFullscreen: () -> Unit,
    onDismiss: () -> Unit,
) {
    MBrowserBottomSheet(title = stringResource(R.string.comic_settings_title), onDismiss = onDismiss) {
        MBrowserRuleList {
            ComicReadingMode.entries.forEach { mode ->
                RuleListRow(
                    title = mode.label,
                    leadingIcon = MBrowserIcons.Layout,
                    active = readingMode == mode,
                    onClick = {
                        onChangeMode(mode)
                        onDismiss()
                    },
                )
            }
            if (hasAddToLibrary) {
                RuleListRow(
                    title = stringResource(if (isInLibrary) R.string.doc_in_library else R.string.doc_add_to_library),
                    leadingIcon = MBrowserIcons.Book,
                    active = isInLibrary,
                    onClick = {
                        onDismiss()
                        if (!isInLibrary) onAddToLibrary()
                    },
                )
            }
            RuleListRow(
                title = stringResource(R.string.doc_reading_filter),
                detail = colorFilter.label,
                leadingIcon = MBrowserIcons.Filter,
                onClick = {
                    onDismiss()
                    onOpenFilterSheet()
                },
            )
            RuleListRow(
                title = stringResource(R.string.comic_clear_cache),
                leadingIcon = MBrowserIcons.Trash,
                onClick = {
                    onClearTranslationCache()
                    onDismiss()
                },
            )
            RuleListRow(
                title = stringResource(R.string.pdf_fullscreen_short),
                leadingIcon = MBrowserIcons.Fullscreen,
                showBottomDivider = false,
                onClick = {
                    onDismiss()
                    onEnterFullscreen()
                },
            )
        }
    }
}
