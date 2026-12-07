package com.core.viewer.ui.nodes

import com.core.model.DocumentNode
import com.core.model.TableSpeech

/**
 * One row of the reader list. Tables are emitted as a [TableBanner] followed by one lazy
 * entry per table row ([TableRowEntry] in GRID / ROW_WISE mode) or per column ([TableColumnEntry]
 * in COLUMN_WISE mode) so LazyColumn only composes visible rows without flattening columns.
 */
internal sealed class ReaderListEntry {
    abstract val nodeIndex: Int

    data class Block(
        override val nodeIndex: Int,
        val node: DocumentNode
    ) : ReaderListEntry()

    data class TableBanner(
        override val nodeIndex: Int,
        val table: DocumentNode.Table,
        val rowCount: Int,
        val columnCount: Int,
        val displayMode: TableDisplayMode = TableDisplayMode.GRID
    ) : ReaderListEntry()

    data class TableRowEntry(
        override val nodeIndex: Int,
        val table: DocumentNode.Table,
        val rowIndex: Int,
        val rowCount: Int,
        val columnCount: Int,
        val grid: TableSpeech.TableGrid,
        val displayMode: TableDisplayMode = TableDisplayMode.GRID,
        val columnWidthsDp: List<Float>
    ) : ReaderListEntry() {
        val cells: List<TableSpeech.GridCellPlacement>
            get() = grid.rowAt(rowIndex)

        val headers: List<String>
            get() = grid.headerLabels

        val isHeaderRow: Boolean
            get() = rowIndex in grid.headerRowIndices

        val isBannerRow: Boolean
            get() = grid.bannerRowIndex == rowIndex
    }

    data class TableColumnEntry(
        override val nodeIndex: Int,
        val table: DocumentNode.Table,
        val columnIndex: Int,
        val columnCount: Int,
        val rowCount: Int,
        val header: String,
        val valuesSummary: String
    ) : ReaderListEntry()
}

internal const val MIN_TABLE_COL_WIDTH_DP = 76f
internal const val MAX_TABLE_COL_WIDTH_DP = 220f
private const val WIDTH_SAMPLE_ROWS = 50
private const val COLUMN_PREVIEW_LIMIT = 40

internal fun readerListEntries(
    nodes: List<DocumentNode>,
    tableDisplayModes: Map<Int, TableDisplayMode> = emptyMap()
): List<ReaderListEntry> {
    val entries = ArrayList<ReaderListEntry>(nodes.size)
    nodes.forEachIndexed { index, node ->
        if (node is DocumentNode.Table && node.rows.isNotEmpty()) {
            val grid = TableSpeech.buildGrid(node)
            val columnCount = grid.columnCount
            val rowCount = grid.rowCount
            val mode = tableDisplayModes[index] ?: TableDisplayMode.GRID
            entries.add(
                ReaderListEntry.TableBanner(
                    nodeIndex = index,
                    table = node,
                    rowCount = rowCount,
                    columnCount = columnCount,
                    displayMode = mode
                )
            )
            when (mode) {
                TableDisplayMode.GRID, TableDisplayMode.ROW_WISE -> {
                    val widths = computeTableColumnWidthsDp(grid)
                    for (rowIndex in 0 until rowCount) {
                        entries.add(
                            ReaderListEntry.TableRowEntry(
                                nodeIndex = index,
                                table = node,
                                rowIndex = rowIndex,
                                rowCount = rowCount,
                                columnCount = columnCount,
                                grid = grid,
                                displayMode = mode,
                                columnWidthsDp = widths
                            )
                        )
                    }
                }
                TableDisplayMode.COLUMN_WISE -> {
                    val dataStartRow = dataStartRowIndex(grid)
                    val headers = grid.headerLabels
                    for (colIndex in 0 until columnCount) {
                        val header = headers.getOrNull(colIndex)?.takeIf { it.isNotBlank() }
                            ?: "Column ${colIndex + 1}"
                        val summary = buildColumnPreviewSummary(grid, colIndex, dataStartRow)
                        entries.add(
                            ReaderListEntry.TableColumnEntry(
                                nodeIndex = index,
                                table = node,
                                columnIndex = colIndex,
                                columnCount = columnCount,
                                rowCount = rowCount,
                                header = header,
                                valuesSummary = summary
                            )
                        )
                    }
                }
            }
        } else {
            entries.add(ReaderListEntry.Block(index, node))
        }
    }
    return entries
}

internal fun computeTableColumnWidthsDp(
    grid: TableSpeech.TableGrid,
    fontScale: Float = 1.0f
): List<Float> {
    val totalCols = grid.columnCount
    if (totalCols <= 0) return emptyList()
    val maxLens = IntArray(totalCols)
    for (c in 0 until totalCols) {
        maxLens[c] = grid.headerLabels.getOrNull(c)?.length ?: 0
    }
    val sampleCount = minOf(grid.rowCount, WIDTH_SAMPLE_ROWS)
    for (r in 0 until sampleCount) {
        for (placement in grid.rowPlacements(r)) {
            if (placement.isPadding) continue
            val textLen = placement.cell.text.trim().length
            val span = placement.columnSpan.coerceAtLeast(1)
            val perColLen = if (span == 1) textLen else (textLen + span - 1) / span
            val endCol = minOf(totalCols, placement.columnIndex + span)
            for (c in placement.columnIndex until endCol) {
                if (perColLen > maxLens[c]) {
                    maxLens[c] = perColLen
                }
            }
        }
    }
    val scale = fontScale.coerceIn(0.85f, 1.4f)
    return List(totalCols) { c ->
        val rawDp = (58f + maxLens[c] * 7.2f) * scale
        rawDp.coerceIn(MIN_TABLE_COL_WIDTH_DP, MAX_TABLE_COL_WIDTH_DP)
    }
}

private fun dataStartRowIndex(grid: TableSpeech.TableGrid): Int {
    var start = 0
    if (grid.bannerRowIndex == 0) start = 1
    val maxHeader = grid.headerRowIndices.maxOrNull()
    if (maxHeader != null) {
        start = maxOf(start, maxHeader + 1)
    }
    return start
}

private fun buildColumnPreviewSummary(
    grid: TableSpeech.TableGrid,
    columnIndex: Int,
    dataStartRow: Int
): String {
    if (dataStartRow >= grid.rowCount) return "Empty"
    val previewLimit = minOf(grid.rowCount, dataStartRow + COLUMN_PREVIEW_LIMIT)
    val values = ArrayList<String>(previewLimit - dataStartRow)
    for (r in dataStartRow until previewLimit) {
        val txt = grid.cellCovering(r, columnIndex)?.text?.trim()?.takeIf { it.isNotBlank() } ?: "Empty"
        values.add(txt)
    }
    val remaining = (grid.rowCount - previewLimit).coerceAtLeast(0)
    return buildString {
        append(values.joinToString(" • "))
        if (remaining > 0) {
            append(" • … (+$remaining more rows)")
        }
    }.ifBlank { "Empty" }
}

internal fun lazyIndexForNode(entries: List<ReaderListEntry>, nodeIndex: Int): Int {
    val found = entries.indexOfFirst { it.nodeIndex == nodeIndex }
    return if (found >= 0) found else nodeIndex.coerceAtLeast(0)
}

internal fun nodeIndexAtLazy(entries: List<ReaderListEntry>, lazyIndex: Int): Int {
    return entries.getOrNull(lazyIndex)?.nodeIndex ?: lazyIndex.coerceAtLeast(0)
}

internal fun tableColumnCount(table: DocumentNode.Table): Int {
    return TableSpeech.columnCount(table)
}

internal fun tableHeaderTexts(table: DocumentNode.Table, totalCols: Int): List<String> {
    val labels = TableSpeech.headerLabels(table)
    return if (labels.size == totalCols) labels else List(totalCols) { labels.getOrNull(it).orEmpty() }
}
