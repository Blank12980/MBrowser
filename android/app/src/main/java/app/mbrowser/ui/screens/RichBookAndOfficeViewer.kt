@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mbrowser.engine.DocumentFormat
import app.mbrowser.engine.DocumentImage
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocument
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserIconButton
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserSecondaryButton
import app.mbrowser.ui.theme.MBrowserTextButton

internal enum class BookReaderTheme(val label: String, val bg: Color, val ink: Color, val secondary: Color) {
    SYSTEM("Обычная", Color.Transparent, Color.Unspecified, Color.Unspecified),
    SEPIA("Сепия", Color(0xFFF4ECD8), Color(0xFF3E3022), Color(0xFF6B5842)),
    NIGHT("Ночь", Color(0xFF13151A), Color(0xFFE4E6EB), Color(0xFF9EA5B5)),
}

@Composable
internal fun RichBookAndOfficeViewer(
    docName: String,
    document: LocalDocument,
    currentSectionIdx: Int,
    onSectionChange: (Int) -> Unit,
    editMode: Boolean,
    editableSections: List<DocumentSection>,
    onEditableSectionsChange: (List<DocumentSection>) -> Unit,
    onOpenImage: (DocumentImage) -> Unit,
    modifier: Modifier = Modifier,
    colorFilter: ReaderColorFilter = ReaderColorFilter.ORIGINAL,
    fullscreen: Boolean = false,
) {
    val baseColors = MBrowserColors
    val c = remember(baseColors, colorFilter) { colorFilter.applyToPalette(baseColors) }
    val imageColorFilter = remember(colorFilter) { colorFilter.toComposeColorFilter() }
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mbrowser_book_prefs", Context.MODE_PRIVATE) }

    var readerTheme by remember { mutableStateOf(BookReaderTheme.SYSTEM) }
    var fontSizeSp by remember { mutableIntStateOf(prefs.getInt("font_sp", 16).coerceIn(13, 26)) }
    var serifFont by remember { mutableStateOf(prefs.getBoolean("serif", false)) }

    // Restore saved reading position on open
    LaunchedEffect(docName, document.sections.size) {
        val savedIdx = prefs.getInt("pos_$docName", -1)
        if (savedIdx in document.sections.indices && currentSectionIdx == 0) {
            onSectionChange(savedIdx)
        }
    }
    LaunchedEffect(docName, currentSectionIdx) {
        prefs.edit().putInt("pos_$docName", currentSectionIdx).apply()
    }

    val safeIdx = currentSectionIdx.coerceIn(0, (document.sections.size - 1).coerceAtLeast(0))
    val activeSection = document.sections.getOrElse(safeIdx) { DocumentSection("") }

    val pageBg = if (colorFilter != ReaderColorFilter.ORIGINAL || readerTheme == BookReaderTheme.SYSTEM) c.canvas else readerTheme.bg
    val pageInk = if (colorFilter != ReaderColorFilter.ORIGINAL || readerTheme == BookReaderTheme.SYSTEM) c.ink else readerTheme.ink
    val pageSecondary = if (colorFilter != ReaderColorFilter.ORIGINAL || readerTheme == BookReaderTheme.SYSTEM) c.inkSecondary else readerTheme.secondary
    val fontFamily = if (serifFont) FontFamily.Serif else FontFamily.SansSerif

    Column(modifier = modifier.fillMaxSize().background(pageBg)) {
        // Reader typography & theme strip when not editing
        if (!fullscreen && !editMode && document.format != DocumentFormat.PRESENTATION) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surfaceQuiet)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BookReaderTheme.entries.forEach { t ->
                    OfficeChip(t.label, active = readerTheme == t) { readerTheme = t }
                }
                OfficeChip(if (serifFont) "Шрифт: Serif" else "Шрифт: Sans", active = serifFont) {
                    serifFont = !serifFont
                    prefs.edit().putBoolean("serif", serifFont).apply()
                }
                OfficeChip("A−", active = false) {
                    fontSizeSp = (fontSizeSp - 1).coerceAtLeast(13)
                    prefs.edit().putInt("font_sp", fontSizeSp).apply()
                }
                OfficeChip("${fontSizeSp}sp", active = false) { }
                OfficeChip("A+", active = false) {
                    fontSizeSp = (fontSizeSp + 1).coerceAtMost(26)
                    prefs.edit().putInt("font_sp", fontSizeSp).apply()
                }
            }
        }

        if (editMode) {
            // Structured Word / Slide Editor
            val isPres = document.format == DocumentFormat.PRESENTATION
            val edIdx = safeIdx.coerceIn(0, (editableSections.size - 1).coerceAtLeast(0))
            val cur = editableSections.getOrElse(edIdx) { DocumentSection(if (isPres) "Слайд 1" else "Раздел 1", "") }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    editableSections.forEachIndexed { idx, s ->
                        OfficeChip(
                            label = if (isPres) "Слайд ${idx + 1}" else "Раздел ${idx + 1}",
                            active = idx == edIdx,
                        ) { onSectionChange(idx) }
                    }
                    OfficeChip(if (isPres) "+ Слайд" else "+ Раздел", active = false) {
                        val next = editableSections + DocumentSection(
                            if (isPres) "Слайд ${editableSections.size + 1}" else "Новый раздел",
                            "",
                        )
                        onEditableSectionsChange(next)
                        onSectionChange(next.lastIndex)
                    }
                    if (editableSections.size > 1) {
                        OfficeChip("Удалить", active = false) {
                            val next = editableSections.toMutableList().apply { removeAt(edIdx) }
                            onEditableSectionsChange(next)
                            onSectionChange(edIdx.coerceIn(0, next.lastIndex))
                        }
                    }
                }
                OutlinedTextField(
                    value = cur.title,
                    onValueChange = { newTitle ->
                        val next = editableSections.toMutableList()
                        next[edIdx] = cur.copy(title = newTitle)
                        onEditableSectionsChange(next)
                    },
                    label = { Text(if (isPres) "Заголовок слайда" else "Заголовок раздела") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cur.text,
                    onValueChange = { newText ->
                        val next = editableSections.toMutableList()
                        next[edIdx] = cur.copy(text = newText)
                        onEditableSectionsChange(next)
                    },
                    label = { Text(if (isPres) "Текст слайда" else "Содержимое раздела") },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        } else if (document.format == DocumentFormat.PRESENTATION) {
            // Styled 16:9 Slide Deck View
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                document.sections.forEachIndexed { idx, slide ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = if (idx == safeIdx) 2.dp else 1.dp,
                                color = if (idx == safeIdx) c.accent else c.divider,
                                shape = RoundedCornerShape(16.dp),
                            )
                            .clickable { onSectionChange(idx) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surface),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = slide.title.ifBlank { "Слайд ${idx + 1}" },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = c.ink,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${idx + 1}/${document.sections.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.inkSecondary,
                                )
                            }
                            HorizontalDivider(thickness = 1.dp, color = c.divider)
                            Box(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                                SelectionContainer {
                                    Text(
                                        text = slide.text,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
                                        color = c.ink,
                                    )
                                }
                            }
                        }
                    }
                }
                if (document.images.isNotEmpty()) {
                    EmbeddedImagesStrip(document.images, c.inkSecondary, onOpenImage, imageColorFilter)
                }
            }
        } else {
            // Rich Book / DOCX Reading View
            val paragraphs = remember(activeSection.text) {
                activeSection.text.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
            }
            SelectionContainer(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                    contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (activeSection.title.isNotBlank()) {
                        item {
                            Text(
                                text = activeSection.title,
                                style = MaterialTheme.typography.titleLarge.copy(fontFamily = fontFamily, fontWeight = FontWeight.Bold),
                                color = pageInk,
                            )
                            HorizontalDivider(thickness = 1.dp, color = c.divider, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                    itemsIndexed(paragraphs) { _, para ->
                        Text(
                            text = para,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = fontFamily,
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp + 8).sp,
                            ),
                            color = pageInk,
                        )
                    }
                    if (document.images.isNotEmpty() && safeIdx == 0) {
                        item {
                            EmbeddedImagesStrip(document.images, pageSecondary, onOpenImage, imageColorFilter)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmbeddedImagesStrip(
    images: List<DocumentImage>,
    labelColor: Color,
    onOpenImage: (DocumentImage) -> Unit,
    colorFilter: androidx.compose.ui.graphics.ColorFilter? = null,
) {
    val c = MBrowserColors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Иллюстрации (${images.size})",
            style = MaterialTheme.typography.labelLarge,
            color = labelColor,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            images.forEach { img ->
                val bmp = remember(img) {
                    runCatching {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeByteArray(img.bytes, 0, img.bytes.size, opts)
                    }.getOrNull()
                }
                if (bmp != null) {
                    Box(
                        modifier = Modifier
                            .size(width = 128.dp, height = 112.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, c.divider, RoundedCornerShape(12.dp))
                            .clickable { onOpenImage(img) },
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = img.caption,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            colorFilter = colorFilter,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfficeChip(label: String, active: Boolean, onClick: () -> Unit) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) c.accent else c.surface)
            .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) c.onAccent else c.ink,
        )
    }
}
