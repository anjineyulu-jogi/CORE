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
@Composable
fun TableNodeItem(
    node: DocumentNode.Table,
    fontScale: Float = 1.0f,
    searchQuery: String = "",
    modifier: Modifier = Modifier
) {
    if (node.rows.isEmpty()) return

    val totalRows = node.rows.size
    val totalCols = node.rows.maxOfOrNull { it.cells.size } ?: 0
    val scrollState = rememberScrollState()

    val headerTexts = node.rows.firstOrNull()?.cells?.map { it.text } ?: emptyList()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = (12f * fontScale).dp)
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
                            searchQuery = searchQuery
                        )
                    }
                }
            }
        }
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
    modifier: Modifier = Modifier
) {
    val isHeader = cell.isHeader || rowIndex == 0
    val accessibilityDescriptor = buildString {
        if (isHeader) {
            append("Header: ")
        } else if (!headerDescription.isNullOrBlank()) {
            append("$headerDescription: ")
        }
        append(cell.text)
        append(", Row ${rowIndex + 1}, Column ${colIndex + 1}")
    }

    val minWidth = (100f * fontScale).dp
    val maxWidth = (240f * fontScale).dp
    val fontSize = if (isHeader) (14f * fontScale).sp else (13f * fontScale).sp

    val annotatedText = buildHighlightedText(text = cell.text, query = searchQuery)

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .widthIn(min = minWidth, max = maxWidth)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .padding(horizontal = (12f * fontScale).dp, vertical = (8f * fontScale).dp)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibilityDescriptor
                collectionItemInfo = CollectionItemInfo(
                    rowIndex = rowIndex,
                    rowSpan = 1,
                    columnIndex = colIndex,
                    columnSpan = 1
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
