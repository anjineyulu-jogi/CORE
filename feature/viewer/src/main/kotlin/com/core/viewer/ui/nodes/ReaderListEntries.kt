package com.core.viewer.ui.nodes

import com.core.model.DocumentNode
import com.core.model.TableCell

/**
 * One row of the reader list. Tables are expanded so every cell is its own
 * list row and TalkBack can swipe to it, including cells that start off screen.
 */
internal sealed class ReaderListEntry {
    abstract val nodeIndex: Int

    data class Block(
        override val nodeIndex: Int,
        val node: DocumentNode
    ) : ReaderListEntry()

    data class TableBanner(
        override val nodeIndex: Int,
        val table: DocumentNode.Table
    ) : ReaderListEntry()

    data class TableCellEntry(
        override val nodeIndex: Int,
        val table: DocumentNode.Table,
        val rowIndex: Int,
        val columnIndex: Int,
        val cell: TableCell,
        val rowCount: Int,
        val columnCount: Int,
        val header: String?
    ) : ReaderListEntry()
}

internal fun readerListEntries(nodes: List<DocumentNode>): List<ReaderListEntry> {
    val entries = ArrayList<ReaderListEntry>(nodes.size)
    nodes.forEachIndexed { index, node ->
        if (node is DocumentNode.Table && node.rows.isNotEmpty()) {
            val columnCount = tableColumnCount(node)
            val headers = tableHeaderTexts(node, columnCount)
            entries.add(ReaderListEntry.TableBanner(index, node))
            node.rows.forEachIndexed { rowIndex, row ->
                for (gridCell in layoutRowCells(row, columnCount)) {
                    entries.add(
                        ReaderListEntry.TableCellEntry(
                            nodeIndex = index,
                            table = node,
                            rowIndex = rowIndex,
                            columnIndex = gridCell.columnIndex,
                            cell = gridCell.cell,
                            rowCount = node.rows.size,
                            columnCount = columnCount,
                            header = headers.getOrNull(gridCell.columnIndex)?.takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        } else {
            entries.add(ReaderListEntry.Block(index, node))
        }
    }
    return entries
}

internal fun lazyIndexForNode(entries: List<ReaderListEntry>, nodeIndex: Int): Int {
    val found = entries.indexOfFirst { it.nodeIndex == nodeIndex }
    return if (found >= 0) found else nodeIndex.coerceAtLeast(0)
}

internal fun nodeIndexAtLazy(entries: List<ReaderListEntry>, lazyIndex: Int): Int {
    return entries.getOrNull(lazyIndex)?.nodeIndex ?: lazyIndex.coerceAtLeast(0)
}

internal fun tableColumnCount(table: DocumentNode.Table): Int {
    return table.rows.maxOfOrNull { row ->
        row.cells.sumOf { it.colSpan.coerceAtLeast(1) }
    } ?: 0
}

internal fun tableHeaderTexts(table: DocumentNode.Table, totalCols: Int): List<String> {
    val headers = MutableList(totalCols) { "" }
    val headerSource = table.rows.firstOrNull()?.takeIf { row -> row.cells.any { it.isHeader } }
        ?: return headers
    for (gridCell in layoutRowCells(headerSource, totalCols)) {
        if (!gridCell.cell.isHeader) continue
        val text = gridCell.cell.text.trim()
        if (text.isEmpty()) continue
        for (offset in 0 until gridCell.columnSpan) {
            val index = gridCell.columnIndex + offset
            if (index in headers.indices) headers[index] = text
        }
    }
    return headers
}
