package app.mbrowser.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.ComicCbzExporter
import app.mbrowser.engine.book.ComicExportFormat
import app.mbrowser.engine.book.ComicReadingMode
import app.mbrowser.engine.book.ComicReadingState
import app.mbrowser.engine.book.ComicStateStore
import app.mbrowser.engine.book.ComicTranslatedPageCache
import app.mbrowser.engine.book.computeComicId
import app.mbrowser.engine.translation.decodeOcrBitmap
import app.mbrowser.rust.ComicPageDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.comicImage
import app.mbrowser.rust.comicPages
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserTextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val COMIC_COPY_BUFFER_BYTES = 64 * 1024
private const val MAX_COMIC_ARCHIVE_BYTES = 1024L * 1024 * 1024
private const val COMIC_MAX_DECODE_PX = 2000
private const val PREFETCH_LRU_CAPACITY = 4
private const val PREFETCH_AHEAD_COUNT = 2
private const val NATURAL_KEY_PAD_WIDTH = 20
private const val DARK_COMIC_BG_COLOR = 0xFF101114
private const val FULLSCREEN_PILL_BG_COLOR = 0xCC181A20

@Composable
internal fun LocalComicViewer(
    source: LocalDocumentSource,
    onTranslate: suspend (Bitmap) -> Result<Bitmap>,
    onExit: () -> Unit,
    isInLibrary: Boolean = false,
    isIncognito: Boolean = false,
    targetLang: String = "",
    onAddToLibrary: (() -> Unit)? = null,
    onPageProgressChanged: ((currentPage: Int, totalPages: Int) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stateStore = remember { ComicStateStore(File(context.filesDir, "comic_state")) }
    val translatedCache = remember { ComicTranslatedPageCache(File(context.cacheDir, "comic_translated")) }
    val pageCache = remember(source) { LruCache<Int, Bitmap>(PREFETCH_LRU_CAPACITY) }

    var archive by remember(source) { mutableStateOf<File?>(null) }
    var pages by remember(source) { mutableStateOf<List<ComicPageDto>>(emptyList()) }
    var comicId by remember(source) { mutableStateOf<String?>(null) }
    var current by remember(source) { mutableIntStateOf(0) }
    var readingMode by remember(source) { mutableStateOf(ComicReadingMode.SINGLE_LTR) }
    var original by remember(source) { mutableStateOf<Bitmap?>(null) }
    var translated by remember(source) { mutableStateOf<Bitmap?>(null) }
    var showTranslation by remember(source) { mutableStateOf(false) }
    var job by remember(source) { mutableStateOf<Job?>(null) }
    var message by remember(source) { mutableStateOf<String?>(null) }
    var exportStatus by remember(source) { mutableStateOf<String?>(null) }
    var fullscreen by remember { mutableStateOf(false) }
    var colorFilter by remember { mutableStateOf(loadSavedReaderColorFilter(context)) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var showComicMenuSheet by remember { mutableStateOf(false) }
    var showExportFormatSheet by remember { mutableStateOf(false) }
    var pendingExportFormat by remember { mutableStateOf(ComicExportFormat.JPEG) }

    DialogImmersiveFullscreen(fullscreen)
    val cbr = source.extension == "cbr"

    DisposableEffect(archive) {
        val file = archive
        onDispose { if (source.path == null) file?.delete() }
    }
    DisposableEffect(source) {
        onDispose { pageCache.evictAll() }
    }

    LaunchedEffect(source) {
        var prepared: File? = null
        try {
            val file = withContext(Dispatchers.IO) { prepareComicArchiveFile(context, source) }
            prepared = file
            val loadedPages = withContext(Dispatchers.IO) { loadSortedComicPages(file, cbr) }
            val cid = computeComicId(source.name, source.path ?: source.uri?.toString(), loadedPages.size)
            val saved = if (isIncognito) null else withContext(Dispatchers.IO) { stateStore.load(cid, source.name) }
            if (!isActive) {
                if (source.path == null) file.delete()
                return@LaunchedEffect
            }
            archive = file; prepared = null; pages = loadedPages; comicId = cid
            if (saved != null) {
                readingMode = ComicReadingMode.fromWire(saved.readingModeWire)
                current = saved.lastPageIndex.coerceIn(0, (loadedPages.size - 1).coerceAtLeast(0))
            }
        } catch (cancelled: CancellationException) {
            if (source.path == null) prepared?.delete()
            throw cancelled
        } catch (failure: java.io.IOException) {
            if (source.path == null) prepared?.delete()
            message = failure.message ?: appStr(R.string.comic_open_failed, "Failed to open comic")
        } catch (failure: IllegalStateException) {
            if (source.path == null) prepared?.delete()
            message = failure.message ?: appStr(R.string.comic_open_failed, "Failed to open comic")
        }
    }

    fun persistState(pageIdx: Int, mode: ComicReadingMode) {
        if (isIncognito) return
        val cid = comicId ?: return
        val total = pages.size
        onPageProgressChanged?.invoke(pageIdx, total)
        scope.launch(Dispatchers.IO) {
            stateStore.save(ComicReadingState(cid, source.name, pageIdx, total, mode.wire))
        }
    }

    suspend fun loadOrFetchPageBitmap(idx: Int): Bitmap? {
        val file = archive ?: return null
        val item = pages.getOrNull(idx) ?: return null
        pageCache.get(idx)?.let { return it }
        val loaded = withContext(Dispatchers.IO) { readComicPageBitmap(file, cbr, item) }
        pageCache.put(idx, loaded)
        return loaded
    }

    LaunchedEffect(archive, pages, current, readingMode, comicId) {
        if (archive == null || pages.isEmpty()) return@LaunchedEffect
        persistState(current, readingMode)
        if (readingMode != ComicReadingMode.WEBTOON) {
            original = null
            translated = null
            runCatching {
                val bmp = loadOrFetchPageBitmap(current)
                original = bmp
                val cid = comicId
                if (cid != null && !isIncognito) {
                    val cachedTr = withContext(Dispatchers.IO) { translatedCache.get(cid, current, targetLang) }
                    if (cachedTr != null) translated = cachedTr else showTranslation = false
                }
            }.onFailure { failure ->
                if (failure is CancellationException) throw failure
                message = failure.message
            }
        }
        val file = archive
        if (file != null) {
            for (delta in 1..PREFETCH_AHEAD_COUNT) {
                val nextIdx = current + delta
                val nextItem = pages.getOrNull(nextIdx) ?: continue
                if (pageCache.get(nextIdx) == null) {
                    runCatching {
                        val prefetched = withContext(Dispatchers.IO) { readComicPageBitmap(file, cbr, nextItem) }
                        pageCache.put(nextIdx, prefetched)
                    }
                }
            }
        }
    }

    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.comicbook+zip"),
    ) { uri ->
        val file = archive
        val cid = comicId
        if (uri != null && file != null && job == null) {
            job = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        exportTranslatedComicCbz(
                            context = context, file = file, cbr = cbr,
                            comicId = if (isIncognito) null else cid,
                            targetLang = targetLang, cache = translatedCache,
                            pages = pages, format = pendingExportFormat, uri = uri, onTranslate = onTranslate,
                            onProgress = { done, total ->
                                exportStatus = appStr(R.string.comic_export_progress, "Export CBZ: %1\$d / %2\$d", done, total)
                            },
                        )
                    }
                    exportStatus = null
                    message = appStr(R.string.comic_export_saved, "Translated CBZ saved (%1\$s)", pendingExportFormat.name)
                } catch (cancelled: CancellationException) {
                    exportStatus = null
                    throw cancelled
                } catch (failure: java.io.IOException) {
                    exportStatus = null
                    message = failure.message ?: appStr(R.string.comic_save_failed, "Failed to save CBZ")
                } catch (failure: IllegalStateException) {
                    exportStatus = null
                    message = failure.message ?: appStr(R.string.comic_save_failed, "Failed to save CBZ")
                } finally {
                    job = null
                }
            }
        }
    }

    val c = MBrowserColors
    val composeFilter = remember(colorFilter) { colorFilter.toComposeColorFilter() }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                if (fullscreen) colorFilter.pageBackground(Color(DARK_COMIC_BG_COLOR))
                else colorFilter.pageBackground(c.canvas),
            ),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (fullscreen) Modifier else Modifier.systemBarsPadding()),
        ) {
            if (!fullscreen) {
                MBrowserCompactTopBar(
                    source.name,
                    onBack = onExit,
                    trailing = {
                        MBrowserIconButton(
                            MBrowserIcons.Filter,
                            stringResource(R.string.doc_reading_filter),
                            onClick = { showFilterSheet = true },
                        )
                        MBrowserIconButton(
                            MBrowserIcons.Fullscreen,
                            stringResource(R.string.pdf_fullscreen_short),
                            onClick = { fullscreen = true },
                        )
                        MBrowserIconButton(
                            MBrowserIcons.More,
                            stringResource(R.string.pdf_file_menu),
                            onClick = { showComicMenuSheet = true },
                        )
                    },
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val isRtl = readingMode == ComicReadingMode.MANGA_RTL
                    val leftLabel = stringResource(if (isRtl) R.string.comic_next_short else R.string.common_back)
                    val rightLabel = stringResource(if (isRtl) R.string.comic_prev_short else R.string.comic_forward_btn)
                    val leftEnabled = if (isRtl) current < pages.lastIndex else current > 0
                    val rightEnabled = if (isRtl) current > 0 else current < pages.lastIndex
                    MBrowserTextButton(leftLabel, enabled = leftEnabled && job == null, onClick = {
                        if (isRtl) current++ else current--
                    })
                    Text(
                        text = if (pages.isEmpty()) "" else "${current + 1} / ${pages.size}",
                        modifier = Modifier.weight(1f),
                        color = c.ink,
                    )
                    MBrowserTextButton(rightLabel, enabled = rightEnabled && job == null, onClick = {
                        if (isRtl) current-- else current++
                    })
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    val title = stringResource(
                        when {
                            job != null -> R.string.common_stop
                            showTranslation -> R.string.dock_original
                            translated != null -> R.string.comic_translated_check
                            else -> R.string.tr_translate_page_btn
                        },
                    )
                    MBrowserTextButton(
                        label = title,
                        enabled = original != null || job != null,
                        onClick = {
                            if (job != null) {
                                job?.cancel()
                            } else if (translated != null) {
                                showTranslation = !showTranslation
                            } else {
                                val image = original ?: return@MBrowserTextButton
                                val targetIdx = current
                                val cid = comicId
                                job = scope.launch {
                                    try {
                                        onTranslate(image).onSuccess { resultBmp ->
                                            if (cid != null && !isIncognito) {
                                                withContext(Dispatchers.IO) {
                                                    translatedCache.put(cid, targetIdx, resultBmp, targetLang)
                                                }
                                            }
                                            if (current == targetIdx) {
                                                translated = resultBmp
                                                showTranslation = true
                                            }
                                        }.onFailure { message = it.message ?: appStr(R.string.pt_translation_error, "Translation error") }
                                    } finally {
                                        job = null
                                    }
                                }
                            }
                        },
                    )
                    MBrowserTextButton(
                        label = stringResource(R.string.comic_save_cbz),
                        enabled = job == null && pages.isNotEmpty(),
                        onClick = { showExportFormatSheet = true },
                    )
                }
                val waitingForSinglePage = readingMode != ComicReadingMode.WEBTOON &&
                    message == null &&
                    original == null
                if (job != null || waitingForSinglePage) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.accent)
                }
                (exportStatus ?: message)?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = c.ink) }
            }

            if (readingMode == ComicReadingMode.WEBTOON && pages.isNotEmpty()) {
                ComicWebtoonStrip(
                    pageCount = pages.size,
                    initialPage = current,
                    showTranslated = showTranslation,
                    composeFilter = composeFilter,
                    loadPage = { idx -> loadOrFetchPageBitmap(idx) },
                    loadTranslatedPage = { idx ->
                        val cid = if (isIncognito) null else comicId
                        if (cid == null) return@ComicWebtoonStrip null
                        withContext(Dispatchers.IO) { translatedCache.get(cid, idx, targetLang) }
                    },
                    onVisiblePageChanged = { idx ->
                        if (idx != current && idx in pages.indices) current = idx
                    },
                    onToggleChrome = { fullscreen = !fullscreen },
                    modifier = Modifier.weight(1f),
                )
            } else {
                val displayImg = if (showTranslation) (translated ?: original) else original
                if (displayImg != null) {
                    ComicZoomablePageViewport(
                        image = displayImg,
                        pageIndex = current,
                        readingMode = readingMode,
                        composeFilter = composeFilter,
                        modifier = Modifier.weight(1f),
                        onStepPrev = { if (current > 0 && job == null) current-- },
                        onStepNext = { if (current < pages.lastIndex && job == null) current++ },
                        onToggleChrome = { fullscreen = !fullscreen },
                    )
                }
            }
        }

        if (fullscreen) {
            ComicFullscreenPill(
                current = current,
                lastIndex = pages.lastIndex,
                colorFilter = colorFilter,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
                onPrev = { if (current > 0) current-- },
                onNext = { if (current < pages.lastIndex) current++ },
                onOpenFilter = { showFilterSheet = true },
                onExitFullscreen = { fullscreen = false },
            )
        }
    }

    if (showFilterSheet) {
        ReaderFilterSelectorSheet(
            current = colorFilter,
            onSelect = {
                colorFilter = it
                saveReaderColorFilter(context, it)
            },
            onDismiss = { showFilterSheet = false },
        )
    }

    if (showExportFormatSheet) {
        ComicExportFormatSheet(
            onSelectFormat = { fmt ->
                pendingExportFormat = fmt
                export.launch(source.name.substringBeforeLast('.') + "-translated.cbz")
            },
            onDismiss = { showExportFormatSheet = false },
        )
    }

    if (showComicMenuSheet) {
        ComicFileMenuSheet(
            readingMode = readingMode,
            colorFilter = colorFilter,
            isInLibrary = isInLibrary,
            hasAddToLibrary = onAddToLibrary != null,
            onChangeMode = { nextMode ->
                readingMode = nextMode
                persistState(current, nextMode)
            },
            onAddToLibrary = { onAddToLibrary?.invoke() },
            onOpenFilterSheet = { showFilterSheet = true },
            onClearTranslationCache = {
                comicId?.let { cid -> scope.launch(Dispatchers.IO) { translatedCache.clearForComic(cid) } }
                translated = null
                showTranslation = false
                message = appStr(R.string.comic_cache_cleared, "Page translation cache cleared")
            },
            onEnterFullscreen = { fullscreen = true },
            onDismiss = { showComicMenuSheet = false },
        )
    }
}

@Composable
private fun ComicFullscreenPill(
    current: Int,
    lastIndex: Int,
    colorFilter: ReaderColorFilter,
    modifier: Modifier,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onOpenFilter: () -> Unit,
    onExitFullscreen: () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = Color(FULLSCREEN_PILL_BG_COLOR),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (current > 0) {
                Text(
                    text = stringResource(R.string.comic_prev_arrow),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onPrev).padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            Row(
                modifier = Modifier.clip(CircleShape).clickable(onClick = onOpenFilter).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(MBrowserIcons.Filter, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text(
                    text = if (colorFilter == ReaderColorFilter.ORIGINAL) stringResource(R.string.pdf_filter) else colorFilter.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
            if (current < lastIndex) {
                Text(
                    text = stringResource(R.string.comic_next_arrow),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.clip(CircleShape).clickable(onClick = onNext).padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            Row(
                modifier = Modifier.clip(CircleShape).clickable(onClick = onExitFullscreen).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(MBrowserIcons.FullscreenExit, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.pdf_exit_fullscreen), style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
        }
    }
}

private suspend fun prepareComicArchiveFile(context: Context, source: LocalDocumentSource): File {
    source.path?.let { return File(it) }
    val temp = File.createTempFile("comic-", ".${source.extension}", context.cacheDir)
    runCatching {
        source.open(context).use { input ->
            temp.outputStream().use { output ->
                val bytes = ByteArray(COMIC_COPY_BUFFER_BYTES)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(bytes)
                    if (count < 0) break
                    total += count
                    check(total <= MAX_COMIC_ARCHIVE_BYTES) {
                        appStr(R.string.comic_archive_too_large, "Archive exceeds maximum size")
                    }
                    output.write(bytes, 0, count)
                }
            }
        }
    }.onFailure { failure ->
        temp.delete()
        throw failure
    }
    return temp
}

private fun loadSortedComicPages(file: File, cbr: Boolean): List<ComicPageDto> {
    val result = RustBridge.comicPages(file.absolutePath, cbr)
    check(result.error == null) { result.error.orEmpty() }
    return result.pages.sortedBy { naturalKey(it.name) }.also {
        check(it.isNotEmpty()) { appStr(R.string.comic_no_images, "No images found in archive") }
    }
}

private fun readComicPageBitmap(file: File, cbr: Boolean, item: ComicPageDto): Bitmap =
    checkNotNull(decodeOcrBitmap(RustBridge.comicImage(file.absolutePath, cbr, item.index), COMIC_MAX_DECODE_PX)) {
        appStr(R.string.comic_open_page_failed, "Failed to open page %1\$s", item.name)
    }

private suspend fun exportTranslatedComicCbz(
    context: Context,
    file: File,
    cbr: Boolean,
    comicId: String?,
    targetLang: String,
    cache: ComicTranslatedPageCache,
    pages: List<ComicPageDto>,
    format: ComicExportFormat,
    uri: Uri,
    onTranslate: suspend (Bitmap) -> Result<Bitmap>,
    onProgress: (done: Int, total: Int) -> Unit,
) {
    val tmp = File.createTempFile("comic-export-", ".cbz", context.cacheDir)
    try {
        tmp.outputStream().use { out ->
            ComicCbzExporter.export(
                outputStream = out, pageCount = pages.size, format = format,
                loadPage = { idx ->
                    val cached = comicId?.let { cache.get(it, idx, targetLang) }
                    if (cached != null) cached else {
                        val original = readComicPageBitmap(file, cbr, pages[idx])
                        val translated = try {
                            onTranslate(original).getOrThrow()
                        } finally {
                            original.recycle()
                        }
                        if (comicId != null) cache.put(comicId, idx, translated, targetLang)
                        translated
                    }
                },
                onProgress = onProgress,
            )
        }
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { dest ->
            tmp.inputStream().use { input -> input.copyTo(dest) }
        }
    } finally {
        tmp.delete()
    }
}

private val numericRun = Regex("""\d+""")
private fun naturalKey(path: String): String =
    numericRun.replace(path.lowercase(java.util.Locale.ROOT)) { it.value.padStart(NATURAL_KEY_PAD_WIDTH, '0') }
