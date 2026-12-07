package com.core.viewer.ui.nodes

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TableSpeech
import com.core.model.TextAlignment
import com.core.viewer.ui.util.buildHighlightedText
import kotlinx.coroutines.launch

enum class TableDisplayMode {
    GRID,
    ROW_WISE,
    COLUMN_WISE
}

internal fun TableDisplayMode.nextMode(): TableDisplayMode = when (this) {
    TableDisplayMode.GRID -> TableDisplayMode.ROW_WISE
    TableDisplayMode.ROW_WISE -> TableDisplayMode.COLUMN_WISE
    TableDisplayMode.COLUMN_WISE -> TableDisplayMode.GRID
}

internal data class TableGridCell(
    val cell: TableCell,
    val cellIndex: Int,
    val columnIndex: Int,
    val columnSpan: Int
)

internal fun layoutRowCells(row: TableRow, totalCols: Int): List<TableGridCell> {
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
 * Reconstructs a document table using a true 2D grid with horizontal scroll,
 * TalkBack [collectionInfo] / [collectionItemInfo] semantics, 2D occupancy for rowSpan/colSpan,
 * interactive cell inspection, and row-wise / column-wise linearization modes.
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

    val grid = remember(node) { TableSpeech.buildGrid(node) }
    val totalRows = grid.rowCount
    val totalCols = grid.columnCount
    val columnWidthsDp = remember(grid, fontScale) { computeTableColumnWidthsDp(grid, fontScale) }
    val haptic = LocalHapticFeedback.current

    var displayMode by remember { mutableStateOf(initialDisplayMode) }
    var showInteractiveViewer by remember { mutableStateOf(false) }
    var selectedRow by remember { mutableIntStateOf(0) }
    var selectedCol by remember { mutableIntStateOf(0) }
    var wasBannerFocused by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = (8f * fontScale).dp)
    ) {
        TableReaderBanner(
            table = node,
            rowCount = totalRows,
            columnCount = totalCols,
            displayMode = displayMode,
            onCycleDisplayMode = {
                if (enableHaptics) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                displayMode = displayMode.nextMode()
            },
            onInspect = {
                if (enableHaptics) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                selectedRow = 0
                selectedCol = 0
                showInteractiveViewer = true
            },
            enableHaptics = enableHaptics,
            onFocused = {
                if (!wasBannerFocused) {
                    wasBannerFocused = true
                    if (enableHaptics) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                }
            },
            onFocusLost = { wasBannerFocused = false }
        )

        when (displayMode) {
            TableDisplayMode.ROW_WISE -> {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    for (rIdx in 0 until totalRows) {
                        val entry = ReaderListEntry.TableRowEntry(
                            nodeIndex = 0,
                            table = node,
                            rowIndex = rIdx,
                            rowCount = totalRows,
                            columnCount = totalCols,
                            grid = grid,
                            displayMode = TableDisplayMode.ROW_WISE,
                            columnWidthsDp = columnWidthsDp
                        )
                        TableReaderLinearRowCard(
                            entry = entry,
                            fontScale = fontScale,
                            onInspectRow = { rowIdx ->
                                selectedRow = rowIdx
                                selectedCol = 0
                                showInteractiveViewer = true
                            }
                        )
                    }
                }
            }
            TableDisplayMode.COLUMN_WISE -> {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    for (cIdx in 0 until totalCols) {
                        val header = grid.headerLabels.getOrNull(cIdx)?.takeIf { it.isNotBlank() }
                            ?: "Column ${cIdx + 1}"
                        val dataStart = when {
                            grid.bannerRowIndex == 0 && grid.headerRowIndices.isEmpty() -> 1
                            grid.headerRowIndices.isNotEmpty() -> (grid.headerRowIndices.maxOrNull() ?: 0) + 1
                            else -> 0
                        }
                        val values = (dataStart until totalRows).take(40).map { r ->
                            grid.cellCovering(r, cIdx)?.text?.trim()?.takeIf { it.isNotBlank() } ?: "Empty"
                        }
                        val colSummary = if (values.isEmpty()) "Empty" else values.joinToString(" • ")
                        TableReaderColumnCard(
                            header = header,
                            valuesSummary = colSummary,
                            columnIndex = cIdx,
                            columnCount = totalCols,
                            fontScale = fontScale,
                            onInspectColumn = { colIdx ->
                                selectedRow = 0
                                selectedCol = colIdx
                                showInteractiveViewer = true
                            }
                        )
                    }
                }
            }
            TableDisplayMode.GRID -> {
                val horizontalScrollState = rememberScrollState()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .horizontalScroll(horizontalScrollState)
                ) {
                    Column(
                        modifier = Modifier.semantics {
                            isTraversalGroup = true
                            collectionInfo = CollectionInfo(
                                rowCount = totalRows,
                                columnCount = totalCols
                            )
                        }
                    ) {
                        for (rowIndex in 0 until totalRows) {
                            val placements = grid.rowAt(rowIndex)
                            val isHeaderRow = rowIndex in grid.headerRowIndices
                            val isBannerRow = grid.bannerRowIndex == rowIndex
                            val rowBackground = rowBackgroundColor(
                                rowIndex = rowIndex,
                                isHeaderRow = isHeaderRow,
                                isBannerRow = isBannerRow
                            )
                            Row(
                                modifier = Modifier
                                    .height(IntrinsicSize.Max)
                                    .background(rowBackground)
                            ) {
                                for (placement in placements) {
                                    val cellWidthDp = spanWidthDp(
                                        columnWidthsDp = columnWidthsDp,
                                        startCol = placement.columnIndex,
                                        colSpan = placement.columnSpan,
                                        scaleFactor = 1.0f
                                    )
                                    TableGridCellBox(
                                        placement = placement,
                                        rowCount = totalRows,
                                        totalCols = totalCols,
                                        cellWidth = cellWidthDp.dp,
                                        headerDescription = grid.headerLabels.getOrNull(placement.columnIndex),
                                        isHeaderRow = isHeaderRow,
                                        isBannerRow = isBannerRow,
                                        traversalOrder = (rowIndex * 1000 + placement.columnIndex).toFloat(),
                                        fontScale = fontScale,
                                        searchQuery = searchQuery,
                                        enableHaptics = enableHaptics,
                                        onCellClick = { r, c ->
                                            selectedRow = r
                                            selectedCol = c
                                            showInteractiveViewer = true
                                        }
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

@Composable
internal fun TableReaderBanner(
    table: DocumentNode.Table,
    rowCount: Int = table.rows.size,
    columnCount: Int = TableSpeech.columnCount(table),
    displayMode: TableDisplayMode = TableDisplayMode.GRID,
    onCycleDisplayMode: (() -> Unit)? = null,
    onInspect: () -> Unit,
    isActiveCursor: Boolean = false,
    enableHaptics: Boolean = true,
    onFocused: (() -> Unit)? = null,
    onFocusLost: (() -> Unit)? = null
) {
    val summary = remember(rowCount, columnCount, table.caption) {
        buildString {
            append("Table, $rowCount rows, $columnCount columns")
            table.caption?.takeIf { it.isNotBlank() }?.let { append(". Caption: $it") }
        }
    }
    val modeLabel = when (displayMode) {
        TableDisplayMode.GRID -> "Grid"
        TableDisplayMode.ROW_WISE -> "Rows"
        TableDisplayMode.COLUMN_WISE -> "Cols"
    }
    val modeDescription = when (displayMode) {
        TableDisplayMode.GRID -> "Table display mode: Grid. Double tap to switch to Row-wise"
        TableDisplayMode.ROW_WISE -> "Table display mode: Rows. Double tap to switch to Column-wise"
        TableDisplayMode.COLUMN_WISE -> "Table display mode: Columns. Double tap to switch to Grid"
    }
    val haptic = LocalHapticFeedback.current
    var wasFocused by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .readingCursorHighlight(
                isActiveCursor = isActiveCursor,
                onFocused = onFocused,
                enableTapGesture = false
            )
            .onFocusChanged { focusState ->
                if (focusState.isFocused && !wasFocused) {
                    wasFocused = true
                    onFocused?.invoke()
                } else if (!focusState.isFocused && wasFocused) {
                    wasFocused = false
                    onFocusLost?.invoke()
                }
            }
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = "Table ($rowCount × $columnCount)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics { contentDescription = summary }
        )

        if (onCycleDisplayMode != null) {
            OutlinedButton(
                onClick = {
                    if (enableHaptics) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    onCycleDisplayMode()
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .testTag("table_linearize_button")
                    .clearAndSetSemantics {
                        contentDescription = modeDescription
                        role = Role.Button
                        onClick(label = "Switch table view") {
                            onCycleDisplayMode()
                            true
                        }
                    }
            ) {
                Text(
                    text = modeLabel,
                    fontSize = 11.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        OutlinedButton(
            onClick = {
                if (enableHaptics) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                onInspect()
            },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 40.dp)
                .testTag("table_inspect_button")
        ) {
            Icon(Icons.Default.GridOn, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Inspect",
                fontSize = 11.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
internal fun TableReaderGridRow(
    entry: ReaderListEntry.TableRowEntry,
    sharedScrollState: ScrollState,
    fontScale: Float,
    searchQuery: String,
    onInspectCell: (rowIndex: Int, colIndex: Int) -> Unit,
    onFocused: (() -> Unit)? = null,
    enableHaptics: Boolean = true
) {
    val isHeaderRow = entry.isHeaderRow
    val isBannerRow = entry.isBannerRow
    val rowBackground = rowBackgroundColor(
        rowIndex = entry.rowIndex,
        isHeaderRow = isHeaderRow,
        isBannerRow = isBannerRow
    )
    val scaleFactor = fontScale.coerceIn(0.85f, 1.35f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .horizontalScroll(sharedScrollState)
    ) {
        Row(
            modifier = Modifier
                .height(IntrinsicSize.Max)
                .background(rowBackground)
                .semantics {
                    isTraversalGroup = true
                }
        ) {
            for (placement in entry.cells) {
                val cellWidthDp = spanWidthDp(
                    columnWidthsDp = entry.columnWidthsDp,
                    startCol = placement.columnIndex,
                    colSpan = placement.columnSpan,
                    scaleFactor = scaleFactor
                )
                TableGridCellBox(
                    placement = placement,
                    rowCount = entry.rowCount,
                    totalCols = entry.columnCount,
                    cellWidth = cellWidthDp.dp,
                    headerDescription = entry.headers.getOrNull(placement.columnIndex),
                    isHeaderRow = isHeaderRow,
                    isBannerRow = isBannerRow,
                    traversalOrder = placement.columnIndex.toFloat(),
                    fontScale = fontScale,
                    searchQuery = searchQuery,
                    enableHaptics = enableHaptics,
                    onCellClick = onInspectCell,
                    onFocused = onFocused
                )
            }
        }
    }
}

@Composable
internal fun TableReaderLinearRowCard(
    entry: ReaderListEntry.TableRowEntry,
    fontScale: Float,
    onInspectRow: (Int) -> Unit,
    onFocused: (() -> Unit)? = null
) {
    val isHeaderRow = entry.isHeaderRow
    val isBannerRow = entry.isBannerRow
    val rowLabel = when {
        isBannerRow -> "Title Row"
        isHeaderRow -> "Header Row"
        else -> {
            val prefixRows = when {
                entry.grid.headerRowIndices.isNotEmpty() -> (entry.grid.headerRowIndices.maxOrNull() ?: 0) + 1
                entry.grid.bannerRowIndex == 0 -> 1
                else -> 0
            }
            "Row ${(entry.rowIndex - prefixRows + 1).coerceAtLeast(1)}"
        }
    }
    val rowSummary = remember(entry.rowIndex, entry.table, entry.displayMode) {
        buildLinearRowSummary(entry)
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isHeaderRow || isBannerRow) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            }
        ),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .onFocusChanged { if (it.isFocused) onFocused?.invoke() }
            .clearAndSetSemantics {
                contentDescription = "$rowLabel: $rowSummary"
                role = Role.Button
                onClick(label = "Inspect row") {
                    onInspectRow(entry.rowIndex)
                    true
                }
            }
            .clickable { onInspectRow(entry.rowIndex) }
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

@Composable
internal fun TableReaderColumnCard(
    header: String,
    valuesSummary: String,
    columnIndex: Int,
    columnCount: Int,
    fontScale: Float,
    onInspectColumn: (Int) -> Unit,
    onFocused: (() -> Unit)? = null
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .onFocusChanged { if (it.isFocused) onFocused?.invoke() }
            .clearAndSetSemantics {
                contentDescription = "Column ${columnIndex + 1} of $columnCount, $header with values: $valuesSummary"
                role = Role.Button
                onClick(label = "Inspect column") {
                    onInspectColumn(columnIndex)
                    true
                }
            }
            .clickable { onInspectColumn(columnIndex) }
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = header,
                fontSize = (12f * fontScale).sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = valuesSummary,
                fontSize = (13f * fontScale).sp,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun rowBackgroundColor(
    rowIndex: Int,
    isHeaderRow: Boolean,
    isBannerRow: Boolean
) = when {
    isHeaderRow -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    isBannerRow -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
    rowIndex % 2 == 0 -> MaterialTheme.colorScheme.surface
    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
}

internal fun spanWidthDp(
    columnWidthsDp: List<Float>,
    startCol: Int,
    colSpan: Int,
    scaleFactor: Float
): Float {
    if (columnWidthsDp.isEmpty()) return MIN_TABLE_COL_WIDTH_DP
    val endCol = minOf(columnWidthsDp.size, startCol + colSpan.coerceAtLeast(1))
    var total = 0f
    for (c in startCol until endCol) {
        val scaled = (columnWidthsDp[c] * scaleFactor).coerceIn(MIN_TABLE_COL_WIDTH_DP, MAX_TABLE_COL_WIDTH_DP)
        total += scaled
    }
    return total.coerceAtLeast(MIN_TABLE_COL_WIDTH_DP)
}

internal fun buildGridCellAccessibilityDescription(
    placement: TableSpeech.GridCellPlacement,
    rowCount: Int,
    totalCols: Int,
    headerDescription: String?,
    isHeaderRow: Boolean,
    isBannerRow: Boolean
): String {
    val rowNum = placement.rowIndex + 1
    val colNum = placement.columnIndex + 1
    val cellText = placement.cell.text.trim()
    return buildString {
        if (isBannerRow) {
            append("Header Row, Column $colNum of $totalCols: ")
            append(cellText.ifEmpty { "Blank" })
        } else if (isHeaderRow || placement.cell.isHeader) {
            append("Header Row, Column $colNum of $totalCols: ")
            append(cellText.ifEmpty { "Blank" })
        } else {
            append("Row $rowNum of $rowCount, Column $colNum of $totalCols")
            if (!headerDescription.isNullOrBlank() && !headerDescription.equals(cellText, ignoreCase = true)) {
                append(", Header: $headerDescription")
            }
            append(". ")
            if (placement.isRowSpanContinuation) {
                append("Continued from Row ${placement.originRowIndex + 1}")
                if (cellText.isNotEmpty()) append(": $cellText")
            } else {
                append(cellText.ifEmpty { "Blank" })
            }
        }
        if (placement.columnSpan > 1) {
            append(", spans ${placement.columnSpan} columns")
        }
        if (placement.rowSpan > 1 && !placement.isRowSpanContinuation) {
            append(", spans ${placement.rowSpan} rows")
        }
    }
}

private fun buildLinearRowSummary(entry: ReaderListEntry.TableRowEntry): String {
    val nonPadding = entry.cells.filter { !it.isPadding }
    if (nonPadding.isEmpty()) return "Empty"
    val isHeaderOrBanner = entry.isHeaderRow || entry.isBannerRow
    val maxPreviewCols = 24
    val pieces = nonPadding.take(maxPreviewCols).map { placement ->
        val rawText = placement.cell.text.trim()
        val clipped = if (rawText.length > 180) rawText.take(179) + "…" else rawText
        val valueText = when {
            placement.isRowSpanContinuation && clipped.isNotEmpty() -> "$clipped (cont.)"
            clipped.isNotEmpty() -> clipped
            else -> "Empty"
        }
        val hdr = entry.headers.getOrNull(placement.columnIndex)
            ?.takeIf { !isHeaderOrBanner && it.isNotBlank() }
        if (hdr != null) "$hdr: $valueText" else valueText
    }
    val extraCols = (nonPadding.size - maxPreviewCols).coerceAtLeast(0)
    return buildString {
        append(pieces.joinToString(" • "))
        if (extraCols > 0) append(" • … (+$extraCols more cols)")
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TableGridCellBox(
    placement: TableSpeech.GridCellPlacement,
    rowCount: Int,
    totalCols: Int,
    cellWidth: Dp,
    headerDescription: String?,
    isHeaderRow: Boolean,
    isBannerRow: Boolean,
    traversalOrder: Float,
    fontScale: Float,
    searchQuery: String,
    enableHaptics: Boolean,
    onCellClick: (Int, Int) -> Unit,
    onFocused: (() -> Unit)? = null
) {
    val cell = placement.cell
    val isHeader = isHeaderRow || cell.isHeader
    val isContinuation = placement.isRowSpanContinuation

    val accessibilityDescriptor = remember(
        placement,
        rowCount,
        totalCols,
        headerDescription,
        isHeaderRow,
        isBannerRow
    ) {
        buildGridCellAccessibilityDescription(
            placement = placement,
            rowCount = rowCount,
            totalCols = totalCols,
            headerDescription = headerDescription,
            isHeaderRow = isHeaderRow,
            isBannerRow = isBannerRow
        )
    }

    val horizontalPadding = (6f * fontScale).dp
    val verticalPadding = (5f * fontScale).dp
    val baseFontSize = cell.fontSize ?: when {
        isHeader || isBannerRow -> 12f
        else -> 11.5f
    }
    val fontSize = (baseFontSize * fontScale).sp
    val fontWeight = if (!isContinuation && (cell.isBold || isHeader || isBannerRow)) {
        FontWeight.Bold
    } else {
        FontWeight.Normal
    }
    val fontStyle = if (cell.isItalic || isContinuation) FontStyle.Italic else FontStyle.Normal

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

    val displayText = if (isContinuation) {
        val originText = cell.text.trim()
        if (originText.isNotEmpty()) "↳ $originText" else "↳"
    } else {
        cell.text
    }
    val annotatedText = buildHighlightedText(text = displayText, query = searchQuery)
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    val cellModifier = Modifier
        .width(cellWidth)
        .fillMaxHeight()
        .defaultMinSize(minHeight = (36f * fontScale).dp)
        .let { base ->
            if (isContinuation) {
                base.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
            } else {
                base
            }
        }
        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
        .bringIntoViewRequester(bringIntoViewRequester)
        .onFocusChanged { focusState ->
            if (focusState.isFocused) {
                onFocused?.invoke()
                coroutineScope.launch {
                    bringIntoViewRequester.bringIntoView()
                }
            }
        }
        .clearAndSetSemantics {
            this.contentDescription = accessibilityDescriptor
            this.role = Role.Button
            this.traversalIndex = traversalOrder
            this.collectionItemInfo = CollectionItemInfo(
                rowIndex = placement.rowIndex,
                rowSpan = if (isContinuation) 1 else placement.rowSpan,
                columnIndex = placement.columnIndex,
                columnSpan = placement.columnSpan
            )
            this.customActions = listOf(
                CustomAccessibilityAction("Inspect cell") {
                    onCellClick(placement.rowIndex, placement.columnIndex)
                    true
                }
            )
            this.onClick(label = "Inspect cell") {
                coroutineScope.launch {
                    bringIntoViewRequester.bringIntoView()
                }
                onCellClick(placement.rowIndex, placement.columnIndex)
                true
            }
        }
        .clickable {
            if (enableHaptics) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            coroutineScope.launch {
                bringIntoViewRequester.bringIntoView()
            }
            onCellClick(placement.rowIndex, placement.columnIndex)
        }
        .padding(horizontal = horizontalPadding, vertical = verticalPadding)

    Box(
        contentAlignment = boxAlignment,
        modifier = cellModifier
    ) {
        Text(
            text = annotatedText,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontStyle = fontStyle,
            textAlign = composeTextAlign,
            maxLines = if (isContinuation) 2 else Int.MAX_VALUE,
            overflow = if (isContinuation) TextOverflow.Ellipsis else TextOverflow.Clip,
            color = if (isHeader || isBannerRow) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            softWrap = true,
            modifier = Modifier
                .fillMaxWidth()
                .let { if (isContinuation) it.alpha(0.6f) else it }
        )
    }
}
