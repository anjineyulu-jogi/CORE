package com.core.viewer.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import com.core.model.TextAlignment
import com.core.viewer.ui.util.buildHighlightedText

/**
 * Reconstructs a document table using native Compose Column and Row wrappers.
 * Enforces TalkBack spatial navigation using [collectionInfo] and [collectionItemInfo].
 * Supports dynamic font scaling and in-document query search highlight.
 */
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag

enum class TableDisplayMode {
    GRID,
    ROW_WISE,
    COLUMN_WISE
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
    val totalCols = node.rows.maxOfOrNull { it.cells.size } ?: 0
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

    val headerTexts = node.rows.firstOrNull()?.cells?.map { it.text.trim() } ?: emptyList()

    val columnWidths = remember(node.rows, fontScale, totalCols) {
        val widths = FloatArray(totalCols) { (80f * fontScale) }
        for (row in node.rows) {
            for ((cIdx, cell) in row.cells.withIndex()) {
                if (cIdx < totalCols && cell.colSpan == 1) {
                    val longestLine = cell.text.lines().maxOfOrNull { it.length } ?: cell.text.length
                    val estimatedDp = (longestLine * 8.5f * fontScale + 24f).coerceIn(80f * fontScale, 280f * fontScale)
                    if (estimatedDp > widths[cIdx]) {
                        widths[cIdx] = estimatedDp
                    }
                }
            }
        }
        widths.map { it.dp }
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
                text = "Table ($totalRows rows, $totalCols cols)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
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
                    node.rows.forEachIndexed { rIdx, row ->
                        val rowLabel = if (rIdx == 0 && row.cells.any { it.isHeader }) "Header Row" else "Row ${rIdx + 1}"
                        val rowSummary = row.cells.mapIndexed { cIdx, cell ->
                            val hdr = headerTexts.getOrNull(cIdx)?.takeIf { rIdx > 0 && it.isNotBlank() }
                            if (hdr != null) "$hdr: ${cell.text.trim()}" else cell.text.trim()
                        }.filter { it.isNotBlank() }.joinToString(" • ")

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
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "$rowLabel: $rowSummary"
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
                        val values = node.rows.drop(1).mapNotNull { it.cells.getOrNull(cIdx)?.text?.trim()?.takeIf { t -> t.isNotBlank() } }
                        val colSummary = if (values.isEmpty()) "Empty" else values.joinToString(" • ")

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
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Column $colHdr with values: $colSummary"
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
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .semantics {
                                isTraversalGroup = true
                                collectionInfo = CollectionInfo(
                                    rowCount = totalRows,
                                    columnCount = totalCols
                                )
                            }
                    ) {
                node.rows.forEachIndexed { rowIndex, row ->
                    Row(
                        modifier = Modifier
                            .height(IntrinsicSize.Min)
                            .background(
                                if (rowIndex % 2 == 0) {
                                    MaterialTheme.colorScheme.surface
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                }
                            )
                            .semantics {
                                isTraversalGroup = true
                                traversalIndex = rowIndex.toFloat()
                            }
                    ) {
                        row.cells.forEachIndexed { colIndex, cell ->
                            val cellWidth = if (colIndex < columnWidths.size) {
                                if (cell.colSpan <= 1) {
                                    columnWidths[colIndex]
                                } else {
                                    val endCol = minOf(columnWidths.size, colIndex + cell.colSpan)
                                    (colIndex until endCol).sumOf { columnWidths[it].value.toDouble() }.toFloat().dp
                                }
                            } else (120f * fontScale).dp

                            TableCellComposable(
                                cell = cell,
                                rowIndex = rowIndex,
                                colIndex = colIndex,
                                cellWidth = cellWidth,
                                headerDescription = headerTexts.getOrNull(colIndex),
                                fontScale = fontScale,
                                searchQuery = searchQuery,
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
private fun TableCellComposable(
    cell: TableCell,
    rowIndex: Int,
    colIndex: Int,
    cellWidth: androidx.compose.ui.unit.Dp,
    headerDescription: String?,
    fontScale: Float,
    searchQuery: String,
    onCellClick: (Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isHeader = cell.isHeader || rowIndex == 0
    val accessibilityDescriptor = buildString {
        if (isHeader) {
            append("Header ")
        } else if (!headerDescription.isNullOrBlank() && !headerDescription.equals(cell.text, ignoreCase = true)) {
            append("$headerDescription: ")
        }
        append(cell.text)
        if (cell.colSpan > 1) {
            append(", spans ${cell.colSpan} columns")
        }
        if (cell.rowSpan > 1) {
            append(", spans ${cell.rowSpan} rows")
        }
    }

    val baseFontSize = cell.fontSize ?: if (isHeader) 14f else 13f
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

    Box(
        contentAlignment = boxAlignment,
        modifier = modifier
            .width(cellWidth)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .clickable { onCellClick(rowIndex, colIndex) }
            .padding(horizontal = (10f * fontScale).dp, vertical = (8f * fontScale).dp)
            .clearAndSetSemantics {
                contentDescription = accessibilityDescriptor
                this.traversalIndex = colIndex.toFloat()
                collectionItemInfo = CollectionItemInfo(
                    rowIndex = rowIndex,
                    rowSpan = cell.rowSpan,
                    columnIndex = colIndex,
                    columnSpan = cell.colSpan
                )
            }
    ) {
        Text(
            text = annotatedText,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontStyle = fontStyle,
            textAlign = composeTextAlign,
            color = if (isHeader) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
