package com.core.viewer.ui.nodes

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Surface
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.core.model.TableSpeech
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.core.model.DocumentNode
import com.core.model.TableCell

/**
 * Interactive Cell-by-Cell Table Navigation Modal.
 * Enables accessible directional stepping across cells with explicit TalkBack announcements.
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

    val totalRows = table.rows.size
    val totalCols = TableSpeech.columnCount(table).coerceAtLeast(1)

    var currentRow by remember { mutableIntStateOf(initialRow.coerceIn(0, totalRows - 1)) }
    var currentCol by remember { mutableIntStateOf(initialCol.coerceIn(0, totalCols - 1)) }

    val haptic = LocalHapticFeedback.current

    val currentCell: TableCell? = table.rows.getOrNull(currentRow)?.let { TableSpeech.cellCovering(it, currentCol) }
    val headerLabel = TableSpeech.headerLabels(table).getOrNull(currentCol).orEmpty()
    val cellIsHeader = currentCell?.isHeader == true

    val announcement = buildString {
        append("Row ${currentRow + 1} of $totalRows, column ${currentCol + 1} of $totalCols. ")
        if (headerLabel.isNotBlank() && !cellIsHeader) {
            append("Header: $headerLabel. ")
        }
        val spoken = currentCell?.text?.trim().orEmpty().ifBlank { "blank" }
        append("Content: $spoken")
        if ((currentCell?.colSpan ?: 1) > 1) append(". Spans ${currentCell?.colSpan} columns")
        if ((currentCell?.rowSpan ?: 1) > 1) append(". Spans ${currentCell?.rowSpan} rows")
    }

    LaunchedEffect(currentRow, currentCol) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                // Focused Cell Card
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics {
                            contentDescription = announcement
                        }
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Row ${currentRow + 1} of $totalRows, column ${currentCol + 1} of $totalCols",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (currentCell != null && (currentCell.colSpan > 1 || currentCell.rowSpan > 1)) {
                                Text(
                                    text = "Covers ${currentCell.colSpan} columns and ${currentCell.rowSpan} rows",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }

                        if (headerLabel.isNotBlank() && !cellIsHeader) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Column Header: $headerLabel",
                                fontSize = 12.sp,
                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = currentCell?.text?.ifBlank { "(Empty Cell)" } ?: "(No cell)",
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .testTag("table_row_list")
                ) {
                    items(totalRows) { index ->
                        val spoken = TableSpeech.rowAnnouncement(table, index)
                        Text(
                            text = spoken,
                            fontSize = (13f * fontScale).sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { currentRow = index }
                                .clearAndSetSemantics { contentDescription = spoken }
                                .padding(vertical = 6.dp)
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
                                currentRow--
                                currentCol = currentCol.coerceIn(0, totalCols - 1)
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
                                currentRow++
                                currentCol = currentCol.coerceIn(0, totalCols - 1)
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

                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = {
                            if (currentCol > 0) {
                                currentCol--
                            } else if (currentRow > 0) {
                                currentRow--
                                currentCol = totalCols - 1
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
                            if (currentCol < totalCols - 1) {
                                currentCol++
                            } else if (currentRow < totalRows - 1) {
                                currentRow++
                                currentCol = 0
                            }
                        },
                        enabled = currentCol < totalCols - 1 || currentRow < totalRows - 1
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
