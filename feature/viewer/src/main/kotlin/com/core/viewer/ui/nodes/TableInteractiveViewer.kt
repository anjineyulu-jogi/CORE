package com.core.viewer.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.core.model.DocumentNode
import com.core.model.TableSpeech
import kotlin.math.abs

private const val ROW_LIST_PREVIEW_MAX_COLS = 10
private const val ROW_LIST_PREVIEW_MAX_CELL_CHARS = 80
private const val FOCUSED_CELL_DISPLAY_MAX_CHARS = 2_000

internal fun formatSpanCoverage(colSpan: Int, rowSpan: Int): String {
    val safeCol = colSpan.coerceAtLeast(1)
    val safeRow = rowSpan.coerceAtLeast(1)
    val colLabel = if (safeCol == 1) "1 column" else "$safeCol columns"
    val rowLabel = if (safeRow == 1) "1 row" else "$safeRow rows"
    return "Covers $colLabel and $rowLabel."
}

internal fun buildInteractiveCellAnnouncement(
    rowIndex: Int,
    totalRows: Int,
    colIndex: Int,
    totalCols: Int,
    headerLabel: String,
    isHeaderCell: Boolean,
    placement: TableSpeech.GridCellPlacement?
): String {
    val cell = placement?.cell
    val colSpan = placement?.columnSpan ?: 1
    val rowSpan = placement?.rowSpan ?: 1
    val isContinuation = placement?.isRowSpanContinuation == true
    return buildString {
        append("Row ${rowIndex + 1} of $totalRows, column ${colIndex + 1} of $totalCols.")
        if (colSpan > 1 || rowSpan > 1) {
            append(" ")
            append(formatSpanCoverage(colSpan, rowSpan))
        }
        if (headerLabel.isNotBlank() && !isHeaderCell) {
            append(" Header: $headerLabel.")
        }
        val spoken = cell?.text?.trim().orEmpty().ifBlank { "blank" }
        val boundedSpoken = if (spoken.length > FOCUSED_CELL_DISPLAY_MAX_CHARS) {
            spoken.take(FOCUSED_CELL_DISPLAY_MAX_CHARS - 1) + "…"
        } else {
            spoken
        }
        append(" Content: $boundedSpoken")
        if (isContinuation && placement != null) {
            append(" (continued from row ${placement.originRowIndex + 1})")
        }
    }
}

/**
 * Interactive Cell-by-Cell Table Navigation Modal.
 * Enables accessible directional stepping across cells with explicit TalkBack announcements,
 * 2D rowSpan/colSpan occupancy awareness, and lazy row list synchronization.
 */
@Composable
fun TableInteractiveViewer(
    table: DocumentNode.Table,
    initialRow: Int = 0,
    initialCol: Int = 0,
    fontScale: Float = 1.0f,
    onDismissRequest: () -> Unit
) {
    if (table.rows.isEmpty()) return

    val grid = remember(table) { TableSpeech.buildGrid(table) }
    val totalRows = grid.rowCount
    val totalCols = grid.columnCount.coerceAtLeast(1)
    val headers = grid.headerLabels

    fun rowColLimit(rowIdx: Int): Int {
        return grid.rowColumnCount(rowIdx).coerceIn(1, totalCols)
    }

    val safeInitRow = initialRow.coerceIn(0, totalRows - 1)
    val safeInitCol = initialCol.coerceIn(0, rowColLimit(safeInitRow) - 1)

    var currentRow by remember(table) { mutableIntStateOf(safeInitRow) }
    var currentCol by remember(table) { mutableIntStateOf(safeInitCol) }

    val haptic = LocalHapticFeedback.current
    val rowListState = rememberLazyListState(initialFirstVisibleItemIndex = safeInitRow)

    LaunchedEffect(currentRow) {
        val firstVisible = rowListState.firstVisibleItemIndex
        if (abs(currentRow - firstVisible) > 12) {
            rowListState.scrollToItem(currentRow)
        } else {
            rowListState.animateScrollToItem(currentRow)
        }
    }

    val currentPlacement = grid.placementAt(currentRow, currentCol)
    val currentCell = currentPlacement?.cell
    val headerLabel = headers.getOrNull(currentCol).orEmpty()
    val cellIsHeader = currentCell?.isHeader == true || currentRow in grid.headerRowIndices

    val announcement = remember(
        currentRow,
        currentCol,
        totalRows,
        totalCols,
        headerLabel,
        cellIsHeader,
        currentPlacement
    ) {
        buildInteractiveCellAnnouncement(
            rowIndex = currentRow,
            totalRows = totalRows,
            colIndex = currentCol,
            totalCols = totalCols,
            headerLabel = headerLabel,
            isHeaderCell = cellIsHeader,
            placement = currentPlacement
        )
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier
            .testTag("table_interactive_viewer")
            .fillMaxWidth(0.95f)
            .padding(16.dp),
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text("Done")
            }
        },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Cell inspection",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onDismissRequest) {
                    Icon(Icons.Default.Close, contentDescription = "Close cell inspection")
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Focused Cell Card with Polite liveRegion so stepping auto-announces in TalkBack
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("focused_cell_card")
                        .clearAndSetSemantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = announcement
                        }
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Row ${currentRow + 1} of $totalRows, column ${currentCol + 1} of $totalCols",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (currentPlacement != null && (currentPlacement.columnSpan > 1 || currentPlacement.rowSpan > 1)) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = formatSpanCoverage(currentPlacement.columnSpan, currentPlacement.rowSpan),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }

                        if (headerLabel.isNotBlank() && !cellIsHeader) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Column Header: $headerLabel",
                                fontSize = 12.sp,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (currentPlacement?.isRowSpanContinuation == true) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Continued from row ${currentPlacement.originRowIndex + 1}",
                                fontSize = 11.sp,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        val rawCellText = currentCell?.text?.trim().orEmpty()
                        val displayCellText = when {
                            rawCellText.isEmpty() -> "(Empty Cell)"
                            rawCellText.length > FOCUSED_CELL_DISPLAY_MAX_CHARS ->
                                rawCellText.take(FOCUSED_CELL_DISPLAY_MAX_CHARS - 1) + "…"
                            else -> rawCellText
                        }
                        Text(
                            text = displayCellText,
                            fontSize = (16f * fontScale).sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "All rows",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                LazyColumn(
                    state = rowListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .testTag("table_row_list")
                ) {
                    itemsIndexed(table.rows) { index, _ ->
                        val spoken = remember(table, index, grid) {
                            TableSpeech.rowAnnouncement(
                                table = table,
                                rowIndex = index,
                                grid = grid,
                                maxCols = ROW_LIST_PREVIEW_MAX_COLS,
                                maxCellChars = ROW_LIST_PREVIEW_MAX_CELL_CHARS
                            )
                        }
                        val isSelectedRow = index == currentRow
                        Text(
                            text = spoken,
                            fontSize = (13f * fontScale).sp,
                            fontWeight = if (isSelectedRow) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (isSelectedRow) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    } else {
                                        Color.Transparent
                                    }
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentRow = index
                                    currentCol = currentCol.coerceIn(0, rowColLimit(index) - 1)
                                }
                                .clearAndSetSemantics { contentDescription = spoken }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Directional Navigation Controls
                Text(
                    text = "Navigate Cells:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            if (currentRow > 0) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val nextRow = currentRow - 1
                                currentRow = nextRow
                                currentCol = currentCol.coerceIn(0, rowColLimit(nextRow) - 1)
                            }
                        },
                        enabled = currentRow > 0
                    ) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Previous Row")
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Row Up")
                    }

                    OutlinedButton(
                        onClick = {
                            if (currentRow < totalRows - 1) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val nextRow = currentRow + 1
                                currentRow = nextRow
                                currentCol = currentCol.coerceIn(0, rowColLimit(nextRow) - 1)
                            }
                        },
                        enabled = currentRow < totalRows - 1
                    ) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Next Row")
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Row Down")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                val currentRowLimit = rowColLimit(currentRow)
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            if (currentCol > 0) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentCol--
                            } else if (currentRow > 0) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val prevRow = currentRow - 1
                                currentRow = prevRow
                                currentCol = rowColLimit(prevRow) - 1
                            }
                        },
                        enabled = currentCol > 0 || currentRow > 0
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous Cell")
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Prev Cell")
                    }

                    OutlinedButton(
                        onClick = {
                            if (currentCol < currentRowLimit - 1) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentCol++
                            } else if (currentRow < totalRows - 1) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentRow++
                                currentCol = 0
                            }
                        },
                        enabled = currentCol < currentRowLimit - 1 || currentRow < totalRows - 1
                    ) {
                        Text("Next Cell")
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next Cell")
                    }
                }
            }
        }
    )
}
