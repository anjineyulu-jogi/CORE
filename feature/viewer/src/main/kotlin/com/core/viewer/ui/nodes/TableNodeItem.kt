package com.core.viewer.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.viewer.ui.util.buildHighlightedText

/**
 * Reconstructs a document table using native Compose Column and Row wrappers.
 * Enforces TalkBack spatial navigation using [collectionInfo] and [collectionItemInfo].
 * Supports dynamic font scaling and in-document query search highlight.
 */
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import kotlinx.coroutines.launch

enum class TableDisplayMode {
    GRID,
    ROW_WISE,
    COLUMN_WISE
}

private const val MAX_INLINE_ROWS = 12

private data class TableGridCell(
    val cell: TableCell,
    val cellIndex: Int,
    val columnIndex: Int,
    val columnSpan: Int
)

private fun layoutRowCells(row: TableRow, totalCols: Int): List<TableGridCell> {
    val result = mutableListOf<TableGridCell>()
    var currentCol = 0
    for ((cellIdx, cell) in row.cells.withIndex()) {
        if (currentCol >= totalCols) break
        val span = cell.colSpan.coerceAtLeast(1).coerceAtMost(maxOf(1, totalCols - currentCol))
        result.add(TableGridCell(cell = cell, cellIndex = cellIdx, columnIndex = currentCol, columnSpan = span))
        currentCol += span
    }
    while (currentCol < totalCols) {
        result.add(
            TableGridCell(
                cell = TableCell(text = "", colSpan = 1, rowSpan = 1),
                cellIndex = -1,
                columnIndex = currentCol,
                columnSpan = 1
            )
        )
        currentCol += 1
    }
    return result
}

/**
 * Reconstructs a document table using native Compose Column and Row wrappers.
 * Enforces TalkBack spatial navigation using [collectionInfo] and [collectionItemInfo],
 * supports merged cells (colSpan/rowSpan), boundary haptics, interactive cell inspection,
 * and linearization (row-wise / column-wise) for quick skimming.
 */
@Composable
fun TableNodeItem(
    node: DocumentNode.Table,
    fontScale: Float = 1.0f,
    searchQuery: String = "",
    enableHaptics: Boolean = true,
    initialDisplayMode: TableDisplayMode = TableDisplayMode.GRID,
    modifier: Modifier = Modifier
) {
    if (node.rows.isEmpty()) return

    val totalRows = node.rows.size
    val totalCols = node.rows.maxOfOrNull { row ->
        row.cells.sumOf { it.colSpan.coerceAtLeast(1) }
    } ?: 0
    val scrollState = rememberScrollState()
    val haptic = LocalHapticFeedback.current

    if (enableHaptics) {
        LaunchedEffect(node.readingOrder) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    var displayMode by remember { mutableStateOf(initialDisplayMode) }
    var showInteractiveViewer by remember { mutableStateOf(false) }
    var selectedRow by remember { mutableStateOf(0) }
    var selectedCol by remember { mutableStateOf(0) }

    val headerTexts = remember(node.rows, totalCols) {
        val headers = MutableList(totalCols) { "" }
        val headerSource = node.rows.firstOrNull()?.takeIf { row -> row.cells.any { it.isHeader } }
            ?: return@remember headers
        for (gridCell in layoutRowCells(headerSource, totalCols)) {
            if (!gridCell.cell.isHeader) continue
            val txt = gridCell.cell.text.trim()
            if (txt.isEmpty()) continue
            for (i in 0 until gridCell.columnSpan) {
                val idx = gridCell.columnIndex + i
                if (idx in 0 until totalCols) {
                    headers[idx] = txt
                }
            }
        }
        headers
    }
    val tableSummary = remember(totalRows, totalCols, node.structureEstimated, node.caption) {
        buildString {
            append("Table, $totalRows rows, $totalCols columns")
            node.caption?.takeIf { it.isNotBlank() }?.let { append(". Caption: $it") }
            if (node.structureEstimated) append(". Structure estimated from layout")
            val shown = minOf(totalRows, MAX_INLINE_ROWS)
            if (totalRows > shown) {
                append(". Showing $shown of $totalRows rows. Inspect reads every row")
            }
        }
    }

    val columnWeights = remember(node.rows, totalCols) {
        val weights = FloatArray(totalCols) { 1.0f }
        val sampleRows = node.rows.take(MAX_INLINE_ROWS)
        for (c in 0 until totalCols) {
            var maxLen = headerTexts.getOrNull(c)?.length ?: 3
            for (row in sampleRows) {
                val gridCells = layoutRowCells(row, totalCols)
                for (gc in gridCells) {
                    if (gc.columnIndex == c && gc.columnSpan == 1) {
                        val len = gc.cell.text.trim().length
                        if (len > maxLen) maxLen = len
                    }
                }
            }
            // Sub-linear scaling (sqrt) balances compact numeric columns with wider narrative text
            weights[c] = kotlin.math.max(1.0f, kotlin.math.min(3.2f, kotlin.math.sqrt(maxLen.toFloat() + 1f)))
        }
        weights
    }
    val totalWeight = remember(columnWeights) {
        columnWeights.sum().coerceAtLeast(1f)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = (12f * fontScale).dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
        ) {
            Text(
                text = if (node.structureEstimated) {
                    "Estimated table ($totalRows × $totalCols)"
                } else {
                    "Table ($totalRows × $totalCols)"
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics { contentDescription = tableSummary }
            )

            // Linearization quick toggle button
            OutlinedButton(
                onClick = {
                    displayMode = when (displayMode) {
                        TableDisplayMode.GRID -> TableDisplayMode.ROW_WISE
                        TableDisplayMode.ROW_WISE -> TableDisplayMode.COLUMN_WISE
                        TableDisplayMode.COLUMN_WISE -> TableDisplayMode.GRID
                    }
                },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier
                    .height(36.dp)
                    .testTag("table_linearize_button")
            ) {
                Text(
                    text = when (displayMode) {
                        TableDisplayMode.GRID -> "Linear: Rows"
                        TableDisplayMode.ROW_WISE -> "Linear: Cols"
                        TableDisplayMode.COLUMN_WISE -> "Grid View"
                    },
                    fontSize = 11.sp
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            OutlinedButton(
                onClick = { showInteractiveViewer = true },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier
                    .height(36.dp)
                    .testTag("table_inspect_button")
            ) {
                Icon(Icons.Default.GridOn, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Inspect", fontSize = 11.sp)
            }
        }

        when (displayMode) {
            TableDisplayMode.ROW_WISE -> {
                // Linearized Row-wise cards
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val displayedRows = node.rows.take(MAX_INLINE_ROWS)
                    displayedRows.forEachIndexed { rIdx, row ->
                        val hasHeaderRow = node.rows.firstOrNull()?.cells?.any { it.isHeader } == true
                        val rowLabel = if (hasHeaderRow && rIdx == 0) {
                            "Header Row"
                        } else {
                            "Row ${if (hasHeaderRow) rIdx else rIdx + 1}"
                        }
                        val gridCells = layoutRowCells(row, totalCols)
                        val rowSummary = gridCells.map { gridCell ->
                            val text = gridCell.cell.text.trim()
                            val hdr = headerTexts.getOrNull(gridCell.columnIndex)?.takeIf { rIdx > 0 && it.isNotBlank() }
                            if (hdr != null) "$hdr: ${if (text.isNotBlank()) text else "Empty"}"
                            else if (text.isNotBlank()) text else "Empty"
                        }.joinToString(" • ")

                        androidx.compose.material3.Card(
                            colors = androidx.compose.material3.CardDefaults.cardColors(
                                containerColor = if (rIdx == 0) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedRow = rIdx
                                    selectedCol = 0
                                    showInteractiveViewer = true
                                }
                                .clearAndSetSemantics {
                                    contentDescription = "$rowLabel: $rowSummary"
                                    role = Role.Button
                                    onClick(label = "Inspect row") {
                                        selectedRow = rIdx
                                        selectedCol = 0
                                        showInteractiveViewer = true
                                        true
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = rowLabel,
                                    fontSize = (11f * fontScale).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = rowSummary,
                                    fontSize = (13f * fontScale).sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                    if (totalRows > MAX_INLINE_ROWS) {
                        androidx.compose.material3.Card(
                            colors = androidx.compose.material3.CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedRow = MAX_INLINE_ROWS
                                    selectedCol = 0
                                    showInteractiveViewer = true
                                }
                                .clearAndSetSemantics {
                                    contentDescription = "Showing first $MAX_INLINE_ROWS of $totalRows rows. Activate to inspect every row."
                                    role = Role.Button
                                    onClick(label = "Inspect every row") {
                                        selectedRow = MAX_INLINE_ROWS
                                        selectedCol = 0
                                        showInteractiveViewer = true
                                        true
                                    }
                                }
                        ) {
                            Text(
                                text = "Showing first $MAX_INLINE_ROWS of $totalRows rows. Tap to inspect full table.",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
            TableDisplayMode.COLUMN_WISE -> {
                // Linearized Column-wise cards
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    (0 until totalCols).forEach { cIdx ->
                        val colHdr = headerTexts.getOrNull(cIdx)?.takeIf { it.isNotBlank() } ?: "Column ${cIdx + 1}"
                        val headerOffset = if (node.rows.firstOrNull()?.cells?.any { it.isHeader } == true) 1 else 0
                        val sampleRows = node.rows.drop(headerOffset).take(MAX_INLINE_ROWS)
                        val values = sampleRows.map { r ->
                            val gridCells = layoutRowCells(r, totalCols)
                            val cellAtCol = gridCells.firstOrNull { cIdx in it.columnIndex until (it.columnIndex + it.columnSpan) }?.cell
                            cellAtCol?.text?.trim()?.takeIf { it.isNotBlank() } ?: "Empty"
                        }
                        val suffix = if (node.rows.size > headerOffset + MAX_INLINE_ROWS) {
                            " • [${node.rows.size - headerOffset - MAX_INLINE_ROWS} more rows]"
                        } else {
                            ""
                        }
                        val colSummary = if (values.isEmpty()) "Empty" else values.joinToString(" • ") + suffix

                        androidx.compose.material3.Card(
                            colors = androidx.compose.material3.CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedRow = 0
                                    selectedCol = cIdx
                                    showInteractiveViewer = true
                                }
                                .clearAndSetSemantics {
                                    contentDescription = "Column $colHdr with values: $colSummary"
                                    role = Role.Button
                                    onClick(label = "Inspect column") {
                                        selectedRow = 0
                                        selectedCol = cIdx
                                        showInteractiveViewer = true
                                        true
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = colHdr,
                                    fontSize = (12f * fontScale).sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = colSummary,
                                    fontSize = (13f * fontScale).sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
            TableDisplayMode.GRID -> {
                BoxWithConstraints(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val availableWidth = maxWidth
                    // Screen fit: on mobile viewports (320-420dp), tables with up to 6 columns can cleanly fit 100% within the screen width
                    // without horizontal scrolling traps by allocating column widths proportionally to content.
                    val minReadableColWidth = (42f * fontScale).dp
                    val canFitOnScreen = (totalCols <= 6) || (availableWidth / maxOf(1, totalCols) >= minReadableColWidth)
                    val needsHorizontalScroll = !canFitOnScreen

                    val finalColumnWidths = remember(columnWeights, availableWidth, totalCols, needsHorizontalScroll, fontScale) {
                        if (!needsHorizontalScroll) {
                            val availableDp = availableWidth.value
                            columnWeights.map { w ->
                                (availableDp * (w / totalWeight)).dp
                            }
                        } else {
                            val baseColDp = (60f * fontScale)
                            columnWeights.map { w ->
                                (baseColDp * (w / 1.5f).coerceIn(1.0f, 2.5f)).dp
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (needsHorizontalScroll) Modifier.horizontalScroll(scrollState)
                                else Modifier
                            )
                    ) {
                        Column(
                            modifier = Modifier
                                .then(if (needsHorizontalScroll) Modifier.wrapContentWidth() else Modifier.fillMaxWidth())
                                .clip(RoundedCornerShape(8.dp))
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .semantics {
                                    isTraversalGroup = true
                                    collectionInfo = CollectionInfo(
                                        rowCount = minOf(totalRows, MAX_INLINE_ROWS),
                                        columnCount = totalCols
                                    )
                                }
                        ) {
                            val displayedRows = node.rows.take(MAX_INLINE_ROWS)
                            displayedRows.forEachIndexed { rowIndex, row ->
                                val gridCells = layoutRowCells(row, totalCols)
                                Row(
                                    modifier = Modifier
                                        .then(if (needsHorizontalScroll) Modifier.wrapContentWidth() else Modifier.fillMaxWidth())
                                        .background(
                                            if (rowIndex % 2 == 0) {
                                                MaterialTheme.colorScheme.surface
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                            }
                                        )
                                ) {
                                    for (gridCell in gridCells) {
                                        val span = gridCell.columnSpan
                                        val cellWidth = if (span <= 1) {
                                            if (gridCell.columnIndex < finalColumnWidths.size) {
                                                finalColumnWidths[gridCell.columnIndex]
                                            } else (availableWidth.value / maxOf(1, totalCols)).dp
                                        } else {
                                            val endCol = minOf(finalColumnWidths.size, gridCell.columnIndex + span)
                                            (gridCell.columnIndex until endCol).map { finalColumnWidths[it].value }.sum().dp
                                        }

                                        TableCellComposable(
                                            cell = gridCell.cell,
                                            rowIndex = rowIndex,
                                            colIndex = gridCell.columnIndex,
                                            totalCols = totalCols,
                                            cellWidth = cellWidth,
                                            headerDescription = headerTexts.getOrNull(gridCell.columnIndex),
                                            fontScale = fontScale,
                                            searchQuery = searchQuery,
                                            onCellClick = { r, column ->
                                                selectedRow = r
                                                selectedCol = column
                                                showInteractiveViewer = true
                                            }
                                        )
                                    }
                                }
                            }
                            if (totalRows > MAX_INLINE_ROWS) {
                                androidx.compose.material3.Card(
                                    colors = androidx.compose.material3.CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            selectedRow = MAX_INLINE_ROWS
                                            selectedCol = 0
                                            showInteractiveViewer = true
                                        }
                                        .padding(8.dp)
                                        .clearAndSetSemantics {
                                            contentDescription = "Showing first $MAX_INLINE_ROWS of $totalRows rows. Activate to inspect every row."
                                            role = Role.Button
                                            onClick(label = "Inspect full table") {
                                                selectedRow = MAX_INLINE_ROWS
                                                selectedCol = 0
                                                showInteractiveViewer = true
                                                true
                                            }
                                        }
                                ) {
                                    Text(
                                        text = "Showing first $MAX_INLINE_ROWS of $totalRows rows. Tap 'Inspect' to explore all rows.",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showInteractiveViewer) {
        TableInteractiveViewer(
            table = node,
            initialRow = selectedRow,
            initialCol = selectedCol,
            fontScale = fontScale,
            onDismissRequest = { showInteractiveViewer = false }
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TableCellComposable(
    cell: TableCell,
    rowIndex: Int,
    colIndex: Int,
    totalCols: Int,
    cellWidth: androidx.compose.ui.unit.Dp,
    headerDescription: String?,
    fontScale: Float,
    searchQuery: String,
    onCellClick: (Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isHeader = cell.isHeader
    val cellText = cell.text.trim()
    val accessibilityDescriptor = buildString {
        append("Row ${rowIndex + 1}, Column ${colIndex + 1}")
        if (isHeader) {
            append(", Header: ")
        } else if (!headerDescription.isNullOrBlank() && !headerDescription.equals(cellText, ignoreCase = true)) {
            append(", $headerDescription: ")
        } else {
            append(": ")
        }
        if (cellText.isNotEmpty()) {
            append(cellText)
        } else {
            append("Blank")
        }
        if (cell.colSpan > 1) {
            append(", spans ${cell.colSpan} columns")
        }
        if (cell.rowSpan > 1) {
            append(", spans ${cell.rowSpan} rows")
        }
    }

    val horizontalPadding = when {
        totalCols <= 3 -> (6f * fontScale).dp
        totalCols <= 5 -> (3.5f * fontScale).dp
        else -> (2.5f * fontScale).dp
    }
    val verticalPadding = when {
        totalCols <= 3 -> (6f * fontScale).dp
        else -> (4.5f * fontScale).dp
    }

    val baseFontSize = cell.fontSize ?: when {
        totalCols <= 3 -> if (isHeader) 13f else 12f
        totalCols <= 5 -> if (isHeader) 11.5f else 10.5f
        else -> if (isHeader) 10.5f else 9.5f
    }
    val fontSize = (baseFontSize * fontScale).sp
    val fontWeight = if (cell.isBold || isHeader) FontWeight.Bold else FontWeight.Normal
    val fontStyle = if (cell.isItalic) FontStyle.Italic else FontStyle.Normal

    val boxAlignment = when (cell.alignment) {
        TextAlignment.CENTER -> Alignment.Center
        TextAlignment.RIGHT -> Alignment.CenterEnd
        else -> Alignment.CenterStart
    }

    val composeTextAlign = when (cell.alignment) {
        TextAlignment.CENTER -> TextAlign.Center
        TextAlignment.RIGHT -> TextAlign.End
        TextAlignment.JUSTIFY -> TextAlign.Justify
        TextAlignment.LEFT -> TextAlign.Start
    }

    val annotatedText = buildHighlightedText(text = cell.text, query = searchQuery)
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val coroutineScope = rememberCoroutineScope()

    Box(
        contentAlignment = boxAlignment,
        modifier = modifier
            .width(cellWidth)
            .defaultMinSize(minHeight = (32f * fontScale).dp)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .bringIntoViewRequester(bringIntoViewRequester)
            .onFocusChanged { focusState ->
                if (focusState.isFocused) {
                    coroutineScope.launch {
                        bringIntoViewRequester.bringIntoView()
                    }
                }
            }
            .clickable {
                coroutineScope.launch {
                    bringIntoViewRequester.bringIntoView()
                }
                onCellClick(rowIndex, colIndex)
            }
            .padding(horizontal = horizontalPadding, vertical = verticalPadding)
            .clearAndSetSemantics {
                this.contentDescription = accessibilityDescriptor
                this.traversalIndex = (rowIndex * 1000 + colIndex).toFloat()
                this.collectionItemInfo = CollectionItemInfo(
                    rowIndex = rowIndex,
                    rowSpan = cell.rowSpan,
                    columnIndex = colIndex,
                    columnSpan = cell.colSpan
                )
                customActions = listOf(
                    CustomAccessibilityAction("Inspect cell") {
                        onCellClick(rowIndex, colIndex)
                        true
                    }
                )
                onClick(label = "Inspect cell") {
                    coroutineScope.launch {
                        bringIntoViewRequester.bringIntoView()
                    }
                    onCellClick(rowIndex, colIndex)
                    true
                }
            }
    ) {
        Text(
            text = annotatedText,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontStyle = fontStyle,
            textAlign = composeTextAlign,
            color = if (isHeader) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            softWrap = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
