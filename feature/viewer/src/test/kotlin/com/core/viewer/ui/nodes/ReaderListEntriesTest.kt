package com.core.viewer.ui.nodes

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderListEntriesTest {

    @Test
    fun `a table keeps every row and every column in the reading list`() {
        val rows = (1..20).map { rowNumber ->
            TableRow(
                cells = listOf(
                    TableCell(text = "R${rowNumber}C1", isHeader = rowNumber == 1),
                    TableCell(text = "R${rowNumber}C2", isHeader = rowNumber == 1),
                    TableCell(text = "R${rowNumber}C3", isHeader = rowNumber == 1)
                )
            )
        }
        val table = DocumentNode.Table(readingOrder = 1, rows = rows)
        val after = DocumentNode.Paragraph(readingOrder = 2, text = "After the table")
        val entries = readerListEntries(listOf(table, after))
        val cells = entries.filterIsInstance<ReaderListEntry.TableCellEntry>()

        assertEquals(60, cells.size)
        assertEquals(19, cells.last().rowIndex)
        assertEquals(2, cells.last().columnIndex)
        assertTrue(cells.any { it.rowIndex == 12 && it.columnIndex == 1 })
        assertEquals(0, lazyIndexForNode(entries, nodeIndex = 0))
        assertEquals(61, lazyIndexForNode(entries, nodeIndex = 1))
        assertEquals(0, nodeIndexAtLazy(entries, lazyIndex = 30))
        assertEquals(1, nodeIndexAtLazy(entries, lazyIndex = entries.lastIndex))
    }
}
