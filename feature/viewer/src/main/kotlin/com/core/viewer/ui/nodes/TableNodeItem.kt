package com.core.viewer.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.core.model.DocumentNode
import com.core.model.TableCell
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

/**
 * Reconstructs a document table using native Compose Column and Row wrappers.
 * Enforces TalkBack spatial navigation using [collectionInfo] and [collectionItemInfo],
 * supports merged cells (colSpan/rowSpan), boundary haptics, and interactive cell inspection.
 */
@Composable
fun TableNodeItem(
    node: DocumentNode.Table,
    fontScale: Float = 1.0f,
    searchQuery: String = "",
    enableHaptics: Boolean = true,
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

    var showInteractiveViewer by remember { mutableStateOf(false) }
    var selectedRow by remember { mutableStateOf(0) }
    var selectedCol by remember { mutableStateOf(0) }

    val headerTexts = node.rows.firstOrNull()?.cells?.map { it.text } ?: emptyList()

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
                text = "Table ($totalRows rows, $totalCols columns)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { showInteractiveViewer = true },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier
                    .height(36.dp)
                    .testTag("table_inspect_button")
            ) {
                Icon(Icons.Default.GridOn, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Inspect Cells", fontSize = 12.sp)
            }
        }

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
                    ) {
                        row.cells.forEachIndexed { colIndex, cell ->
                            TableCellComposable(
                                cell = cell,
                                rowIndex = rowIndex,
                                colIndex = colIndex,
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

    val spanMultiplier = cell.colSpan.coerceAtLeast(1)
    val minWidth = (100f * fontScale * spanMultiplier).dp
    val maxWidth = (240f * fontScale * spanMultiplier).dp
    val fontSize = if (isHeader) (14f * fontScale).sp else (13f * fontScale).sp

    val annotatedText = buildHighlightedText(text = cell.text, query = searchQuery)

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .widthIn(min = minWidth, max = maxWidth)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .clickable { onCellClick(rowIndex, colIndex) }
            .padding(horizontal = (12f * fontScale).dp, vertical = (8f * fontScale).dp)
            .clearAndSetSemantics {
                contentDescription = accessibilityDescriptor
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
            fontWeight = if (isHeader) FontWeight.Bold else FontWeight.Normal,
            color = if (isHeader) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}
