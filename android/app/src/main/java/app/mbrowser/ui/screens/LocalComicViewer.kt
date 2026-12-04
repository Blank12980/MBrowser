package app.mbrowser.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.translation.decodeOcrBitmap
import app.mbrowser.rust.ComicPageDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.ui.theme.MBrowserBottomSheet
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserCompactTopBar
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.RuleListRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@Composable
internal fun LocalComicViewer(
    source: LocalDocumentSource,
    onTranslate: suspend (Bitmap) -> Result<Bitmap>,
    onExit: () -> Unit,
    isInLibrary: Boolean = false,
    onAddToLibrary: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var archive by remember(source) { mutableStateOf<File?>(null) }
    var pages by remember(source) { mutableStateOf<List<ComicPageDto>>(emptyList()) }
    var current by remember(source) { mutableIntStateOf(0) }
    var original by remember(source) { mutableStateOf<Bitmap?>(null) }
    var translated by remember(source) { mutableStateOf<Bitmap?>(null) }
    var showTranslation by remember(source) { mutableStateOf(false) }
    var job by remember(source) { mutableStateOf<Job?>(null) }
    var message by remember(source) { mutableStateOf<String?>(null) }
    var fullscreen by remember { mutableStateOf(false) }
    var colorFilter by remember { mutableStateOf(loadSavedReaderColorFilter(context)) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var showComicMenuSheet by remember { mutableStateOf(false) }
    DialogImmersiveFullscreen(fullscreen)
    val cbr = source.extension == "cbr"
    val page = pages.getOrNull(current)

    DisposableEffect(archive) {
        val file = archive
        onDispose { if (source.path == null) file?.delete() }
    }
    DisposableEffect(original) {
        val image = original
        onDispose { image?.recycle() }
    }
    DisposableEffect(translated) {
        val image = translated
        onDispose { image?.recycle() }
    }
    LaunchedEffect(source) {
        try {
            val file = withContext(Dispatchers.IO) {
                source.path?.let(::File) ?: File.createTempFile("comic-", ".${source.extension}", context.cacheDir).also { temp ->
                    try {
                        source.open(context).use { input ->
                            temp.outputStream().use { output ->
                                val bytes = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    ensureActive()
                                    val count = input.read(bytes)
                                    if (count < 0) break
                                    total += count
                                    check(total <= 1024L * 1024 * 1024) { "Архив превышает допустимый объём" }
                                    output.write(bytes, 0, count)
                                }
                            }
                        }
                    } catch (failure: Throwable) {
                        temp.delete()
                        throw failure
                    }
                }
            }
            archive = file
            pages = withContext(Dispatchers.IO) {
                val result = RustBridge.comicPages(file.absolutePath, cbr)
                check(result.error == null) { result.error.orEmpty() }
                result.pages.sortedBy { naturalKey(it.name) }.also {
                    check(it.isNotEmpty()) { "В архиве нет изображений" }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            message = failure.message ?: "Не удалось открыть комикс"
        }
    }

    fun readPage(file: File, item: ComicPageDto): Bitmap =
        checkNotNull(decodeOcrBitmap(RustBridge.comicImage(file.absolutePath, cbr, item.index), 2000)) {
            "Не удалось открыть страницу ${item.name}"
        }

    LaunchedEffect(page) {
        val file = archive ?: return@LaunchedEffect
        val item = page ?: return@LaunchedEffect
        original = null
        translated = null
        showTranslation = false
        try {
            original = withContext(Dispatchers.IO) { readPage(file, item) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            message = failure.message
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.comicbook+zip")) { uri ->
        val file = archive
        if (uri != null && file != null && job == null) job = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val temp = Files.createTempFile(context.cacheDir.toPath(), "translated-comic-", ".cbz").toFile()
                    try {
                        ZipOutputStream(temp.outputStream().buffered()).use { output ->
                            for ((i, item) in pages.withIndex()) {
                                currentCoroutineContext().ensureActive()
                                val image = readPage(file, item)
                                val rendering = try { onTranslate(image).getOrThrow() } finally { image.recycle() }
                                try {
                                    output.putNextEntry(ZipEntry("%04d.png".format(i + 1)))
                                    check(rendering.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Не удалось сохранить страницу" }
                                    output.closeEntry()
                                } finally {
                                    rendering.recycle()
                                }
                            }
                        }
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use { out ->
                            temp.inputStream().use { it.copyTo(out) }
                        }
                    } finally {
                        temp.delete()
                    }
                }
                message = "Переведённый CBZ сохранён"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = failure.message ?: "Не удалось сохранить CBZ"
            } finally {
                job = null
            }
        }
    }

    val c = MBrowserColors
    val composeFilter = remember(colorFilter) { colorFilter.toComposeColorFilter() }

    Box(
        Modifier
            .fillMaxSize()
            .background(if (fullscreen) colorFilter.pageBackground(Color(0xFF101114)) else colorFilter.pageBackground(c.canvas)),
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
                            icon = MBrowserIcons.Filter,
                            contentDescription = "Фильтр чтения",
                            onClick = { showFilterSheet = true },
                        )
                        MBrowserIconButton(
                            icon = MBrowserIcons.Fullscreen,
                            contentDescription = "На весь экран",
                            onClick = { fullscreen = true },
                        )
                        MBrowserIconButton(
                            icon = MBrowserIcons.More,
                            contentDescription = "Меню файла",
                            onClick = { showComicMenuSheet = true },
                        )
                    },
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    MBrowserTextButton("Назад", onClick = { current-- }, enabled = current > 0 && job == null)
                    Text(if (pages.isEmpty()) "" else "${current + 1} / ${pages.size}", Modifier.weight(1f), color = c.ink)
                    MBrowserTextButton("Дальше", onClick = { current++ }, enabled = current < pages.lastIndex && job == null)
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    val title = when {
                        job != null -> "Остановить"
                        showTranslation -> "Оригинал"
                        translated != null -> "Перевод"
                        else -> "Перевести страницу"
                    }
                    MBrowserTextButton(title, onClick = {
                        if (job != null) {
                            job?.cancel()
                        } else if (translated != null) {
                            showTranslation = !showTranslation
                        } else {
                            val image = original ?: return@MBrowserTextButton
                            job = scope.launch {
                                try {
                                    onTranslate(image).onSuccess {
                                        translated = it
                                        showTranslation = true
                                    }.onFailure { message = it.message ?: "Ошибка перевода" }
                                } finally {
                                    job = null
                                }
                            }
                        }
                    }, enabled = original != null || job != null)
                    MBrowserTextButton("Сохранить CBZ", onClick = {
                        export.launch(source.name.substringBeforeLast('.') + "-translated.cbz")
                    }, enabled = job == null && pages.isNotEmpty())
                }
                if (job != null || (message == null && original == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = c.ink) }
            }
            val image = if (showTranslation) translated else original
            if (image != null) {
                val scroll = key(current) { rememberScrollState() }
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)) {
                    Image(
                        image.asImageBitmap(),
                        "Страница ${current + 1}",
                        Modifier.fillMaxWidth().aspectRatio(image.width.toFloat() / image.height),
                        contentScale = ContentScale.FillBounds,
                        colorFilter = composeFilter,
                    )
                }
            }
        }

        if (fullscreen) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 18.dp),
                shape = CircleShape,
                color = Color(0xCC181A20),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (current > 0) {
                        Text(
                            text = "‹ Пред.",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { current-- }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { showFilterSheet = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MBrowserIcons.Filter, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text(
                            text = if (colorFilter == ReaderColorFilter.ORIGINAL) "Фильтр" else colorFilter.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                    if (current < pages.lastIndex) {
                        Text(
                            text = "След. ›",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { current++ }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { fullscreen = false }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(MBrowserIcons.FullscreenExit, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text("Выйти", style = MaterialTheme.typography.labelMedium, color = Color.White)
                    }
                }
            }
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

    if (showComicMenuSheet) {
        MBrowserBottomSheet(title = "Меню файла", onDismiss = { showComicMenuSheet = false }) {
            MBrowserRuleList {
                if (onAddToLibrary != null) {
                    RuleListRow(
                        title = if (isInLibrary) "В библиотеке" else "Добавить в библиотеку",
                        leadingIcon = MBrowserIcons.Book,
                        active = isInLibrary,
                        onClick = {
                            showComicMenuSheet = false
                            if (!isInLibrary) onAddToLibrary()
                        },
                    )
                }
                RuleListRow(
                    title = "Фильтр чтения",
                    detail = colorFilter.label,
                    leadingIcon = MBrowserIcons.Filter,
                    onClick = {
                        showComicMenuSheet = false
                        showFilterSheet = true
                    },
                )
                RuleListRow(
                    title = "На весь экран",
                    leadingIcon = MBrowserIcons.Fullscreen,
                    showBottomDivider = false,
                    onClick = {
                        showComicMenuSheet = false
                        fullscreen = true
                    },
                )
            }
        }
    }
}

private val numericRun = Regex("\\d+")
private fun naturalKey(path: String): String =
    numericRun.replace(path.lowercase(java.util.Locale.ROOT)) { it.value.padStart(20, '0') }
