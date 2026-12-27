@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mbrowser.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.mbrowser.R
import app.mbrowser.engine.DocumentSection
import app.mbrowser.engine.LocalDocumentWriters
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserTextButton
import app.mbrowser.ui.theme.MBrowserTextField
import kotlin.math.max

@Composable
internal fun SpreadsheetViewerEditor(
    initialSheets: List<DocumentSection>,
    editable: Boolean,
    searchQuery: String,
    onSheetsChanged: (List<DocumentSection>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MBrowserColors
    val defaultFirstSheet = stringResource(R.string.sheet_tab_n, 1)
    val defaultSheetTitle = stringResource(R.string.sheet_tab_default)
    val sheets = remember(initialSheets, defaultFirstSheet, defaultSheetTitle) {
        val normalized = initialSheets.ifEmpty { listOf(DocumentSection(defaultFirstSheet, rows = listOf(listOf("")))) }
            .map { s ->
                val safeRows = s.rows.ifEmpty { listOf(listOf("")) }.map { it.toList() }
                DocumentSection(title = s.title.ifBlank { defaultSheetTitle }, rows = safeRows)
            }
        normalized.toMutableStateList()
    }
    var activeSheetIdx by remember { mutableIntStateOf(0) }
    var selectedRow by remember { mutableIntStateOf(0) }
    var selectedCol by remember { mutableIntStateOf(0) }
    var editBarText by remember { mutableStateOf("") }
    var sortAscending by remember { mutableStateOf(true) }
    var sortRevision by remember { mutableIntStateOf(0) }

    val safeSheetIdx = activeSheetIdx.coerceIn(0, sheets.lastIndex)
    val activeSheet = sheets[safeSheetIdx]
    val activeRows = activeSheet.rows
    val colCount = max(activeRows.maxOfOrNull { it.size } ?: 1, 1)

    LaunchedEffect(safeSheetIdx, selectedRow, selectedCol, activeRows.size, sortRevision) {
        val valAt = activeRows.getOrNull(selectedRow)?.getOrNull(selectedCol).orEmpty()
        editBarText = valAt
    }

    fun emitUpdated() {
        onSheetsChanged(sheets.toList())
    }

    fun commitCell(r: Int, col: Int, value: String) {
        if (r !in activeRows.indices) return
        val row = activeRows[r].toMutableList()
        while (row.size <= col) row.add("")
        row[col] = value
        val nextRows = activeRows.toMutableList()
        nextRows[r] = row
        sheets[safeSheetIdx] = activeSheet.copy(rows = nextRows)
        emitUpdated()
    }

    val colWidths: List<Dp> = remember(activeRows, colCount) {
        (0 until colCount).map { cIdx ->
            val maxChars = activeRows.take(60).maxOfOrNull { it.getOrNull(cIdx)?.length ?: 0 } ?: 4
            ((maxChars.coerceIn(4, 28) * 9) + 22).dp
        }
    }
    val hScroll = rememberScrollState()

    Column(modifier = modifier.fillMaxSize()) {
        // Multi-sheet tab strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surfaceQuiet)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            sheets.forEachIndexed { idx, sheet ->
                val title = sheet.title
                val active = idx == safeSheetIdx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) c.accent else c.surface)
                        .border(1.dp, if (active) c.accent else c.divider, RoundedCornerShape(8.dp))
                        .clickable {
                            activeSheetIdx = idx
                            selectedRow = 0
                            selectedCol = 0
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = title.ifBlank { stringResource(R.string.sheet_tab_n, idx + 1) },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) c.onAccent else c.ink,
                    )
                }
            }
            if (editable) {
                val nextSheetName = stringResource(R.string.sheet_tab_n, sheets.size + 1)
                MBrowserTextButton(stringResource(R.string.sheet_add_btn), onClick = {
                    sheets.add(DocumentSection(title = nextSheetName, rows = listOf(List(colCount) { "" })))
                    activeSheetIdx = sheets.lastIndex
                    selectedRow = 0
                    selectedCol = 0
                    emitUpdated()
                })
            }
        }

        // Formula / active cell editor bar + structural actions
        if (editable) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val cellRef = "${LocalDocumentWriters.columnLetters(selectedCol)}${selectedRow + 1}"
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(c.surfaceQuiet)
                            .border(1.dp, c.divider, RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 8.dp),
                    ) {
                        Text(cellRef, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = c.accent)
                    }
                    MBrowserTextField(
                        label = "",
                        value = editBarText,
                        onValueChange = {
                            editBarText = it
                            commitCell(selectedRow, selectedCol, it)
                        },
                        placeholder = stringResource(R.string.sheet_cell_value),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SheetMiniChip(stringResource(R.string.sheet_add_row)) {
                        val next = activeRows.toMutableList()
                        next.add((selectedRow + 1).coerceAtMost(next.size), List(colCount) { "" })
                        sheets[safeSheetIdx] = activeSheet.copy(rows = next)
                        selectedRow = (selectedRow + 1).coerceAtMost(next.lastIndex)
                        sortRevision++
                        emitUpdated()
                    }
                    SheetMiniChip(stringResource(R.string.sheet_remove_row)) {
                        if (activeRows.size > 1 && selectedRow in activeRows.indices) {
                            val next = activeRows.toMutableList()
                            next.removeAt(selectedRow)
                            sheets[safeSheetIdx] = activeSheet.copy(rows = next)
                            selectedRow = selectedRow.coerceIn(0, next.lastIndex)
                            sortRevision++
                            emitUpdated()
                        }
                    }
                    SheetMiniChip(stringResource(R.string.sheet_add_col)) {
                        val next = activeRows.map { r -> r + "" }
                        sheets[safeSheetIdx] = activeSheet.copy(rows = next)
                        emitUpdated()
                    }
                    SheetMiniChip(stringResource(if (sortAscending) R.string.sheet_sort_asc else R.string.sheet_sort_desc)) {
                        if (activeRows.size > 1) {
                            val header = activeRows.first()
                            val body = activeRows.drop(1).sortedWith { a, b ->
                                val cmp = compareSpreadsheetCells(
                                    a.getOrNull(selectedCol).orEmpty(),
                                    b.getOrNull(selectedCol).orEmpty(),
                                )
                                if (sortAscending) cmp else -cmp
                            }
                            sheets[safeSheetIdx] = activeSheet.copy(rows = listOf(header) + body)
                            sortAscending = !sortAscending
                            sortRevision++
                            emitUpdated()
                        }
                    }
                }
            }
        }

        HorizontalDivider(thickness = 1.dp, color = c.divider)

        // Sticky Column Header Row (A, B, C, ...)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(c.surfaceQuiet)
                .horizontalScroll(hScroll),
        ) {
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .height(32.dp)
                    .border(0.5.dp, c.divider),
                contentAlignment = Alignment.Center,
            ) {
                Text("#", style = MaterialTheme.typography.labelSmall, color = c.inkSecondary)
            }
            for (cIdx in 0 until colCount) {
                val activeCol = cIdx == selectedCol
                Box(
                    modifier = Modifier
                        .width(colWidths[cIdx])
                        .height(32.dp)
                        .background(if (activeCol) c.accentQuiet else Color.Transparent)
                        .border(0.5.dp, c.divider)
                        .clickable { selectedCol = cIdx },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = LocalDocumentWriters.columnLetters(cIdx),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (activeCol) c.accent else c.inkSecondary,
                    )
                }
            }
        }

        // Spreadsheet Data Grid
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(activeRows) { rIdx, row ->
                val isHeaderRow = rIdx == 0
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(hScroll)
                        .background(if (isHeaderRow) c.surfaceQuiet.copy(alpha = 0.55f) else c.surface),
                ) {
                    Box(
                        modifier = Modifier
                            .width(46.dp)
                            .heightIn(min = 38.dp)
                            .background(if (rIdx == selectedRow) c.accentQuiet else c.surfaceQuiet)
                            .border(0.5.dp, c.divider)
                            .clickable { selectedRow = rIdx },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${rIdx + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (rIdx == selectedRow) c.accent else c.inkSecondary,
                        )
                    }
                    for (cIdx in 0 until colCount) {
                        val value = row.getOrNull(cIdx).orEmpty()
                        val selected = rIdx == selectedRow && cIdx == selectedCol
                        val matchesSearch = searchQuery.isNotBlank() && value.contains(searchQuery, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .width(colWidths[cIdx])
                                .heightIn(min = 38.dp)
                                .background(
                                    when {
                                        selected -> c.accentQuiet
                                        matchesSearch -> Color(0x44FFC107)
                                        else -> Color.Transparent
                                    }
                                )
                                .border(if (selected) 1.5.dp else 0.5.dp, if (selected) c.accent else c.divider)
                                .clickable {
                                    selectedRow = rIdx
                                    selectedCol = cIdx
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = value,
                                style = if (isHeaderRow) {
                                    MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                } else {
                                    MaterialTheme.typography.bodySmall
                                },
                                color = c.ink,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetMiniChip(label: String, onClick: () -> Unit) {
    val c = MBrowserColors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(c.surfaceQuiet)
            .border(1.dp, c.divider, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = c.ink)
    }
}

/**
 * Total-order comparator safe for TimSort on mixed numeric / non-numeric columns:
 * finite numbers strictly precede non-numeric text, compared numerically; non-numeric
 * text is compared case-insensitively with a case-sensitive tie-breaker.
 */
internal fun compareSpreadsheetCells(a: String, b: String): Int {
    val numA = a.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    val numB = b.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    return when {
        numA != null && numB != null -> numA.compareTo(numB)
        numA != null -> -1
        numB != null -> 1
        else -> {
            val ci = a.compareTo(b, ignoreCase = true)
            if (ci != 0) ci else a.compareTo(b)
        }
    }
}
