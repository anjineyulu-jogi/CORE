package com.core.viewer.ui.nodes

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TableSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

class ReaderListEntriesTest {

    @Test
    fun `a table defaults to GRID mode and emits one banner plus one lazy entry per row`() {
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

        val banners = entries.filterIsInstance<ReaderListEntry.TableBanner>()
        val rowEntries = entries.filterIsInstance<ReaderListEntry.TableRowEntry>()

        assertEquals(1, banners.size)
        assertEquals(TableDisplayMode.GRID, banners.single().displayMode)
        assertEquals(20, rowEntries.size)
        assertEquals(TableDisplayMode.GRID, rowEntries.first().displayMode)
        assertTrue(rowEntries.first().isHeaderRow)
        assertEquals(19, rowEntries.last().rowIndex)
        assertEquals(3, rowEntries.last().cells.size)

        assertEquals(0, lazyIndexForNode(entries, nodeIndex = 0))
        assertEquals(21, lazyIndexForNode(entries, nodeIndex = 1))
        assertEquals(0, nodeIndexAtLazy(entries, lazyIndex = 10))
        assertEquals(1, nodeIndexAtLazy(entries, lazyIndex = entries.lastIndex))
    }

    @Test
    fun `display mode map switches a table cleanly between GRID, ROW_WISE, and COLUMN_WISE`() {
        val table = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(listOf(TableCell("ID", isHeader = true), TableCell("Name", isHeader = true))),
                TableRow(listOf(TableCell("1"), TableCell("Ada"))),
                TableRow(listOf(TableCell("2"), TableCell("Grace")))
            )
        )

        val rowWiseEntries = readerListEntries(
            nodes = listOf(table),
            tableDisplayModes = mapOf(0 to TableDisplayMode.ROW_WISE)
        )
        val rowWiseBanner = rowWiseEntries.filterIsInstance<ReaderListEntry.TableBanner>().single()
        val rowWiseRows = rowWiseEntries.filterIsInstance<ReaderListEntry.TableRowEntry>()
        assertEquals(TableDisplayMode.ROW_WISE, rowWiseBanner.displayMode)
        assertEquals(3, rowWiseRows.size)
        assertTrue(rowWiseRows.all { it.displayMode == TableDisplayMode.ROW_WISE })

        val colWiseEntries = readerListEntries(
            nodes = listOf(table),
            tableDisplayModes = mapOf(0 to TableDisplayMode.COLUMN_WISE)
        )
        val colWiseBanner = colWiseEntries.filterIsInstance<ReaderListEntry.TableBanner>().single()
        val colEntries = colWiseEntries.filterIsInstance<ReaderListEntry.TableColumnEntry>()
        assertEquals(TableDisplayMode.COLUMN_WISE, colWiseBanner.displayMode)
        assertEquals(2, colEntries.size)
        assertEquals("ID", colEntries[0].header)
        assertEquals("1 • 2", colEntries[0].valuesSummary)
        assertEquals("Name", colEntries[1].header)
        assertEquals("Ada • Grace", colEntries[1].valuesSummary)
    }

    @Test
    fun `column widths are deterministic, uniform across rows, and clamped between 76dp and 220dp`() {
        val table = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("A", isHeader = true),
                        TableCell("Medium Column", isHeader = true),
                        TableCell("Extremely Long Narrative Header That Exceeds Two Hundred Twenty Dp Easily", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("1"),
                        TableCell("Value"),
                        TableCell("Very long narrative cell content that repeats and wraps cleanly inside 220dp.")
                    )
                )
            )
        )

        val grid = TableSpeech.buildGrid(table)
        val widths = computeTableColumnWidthsDp(grid)
        assertEquals(3, widths.size)
        assertTrue("Narrow column width ${widths[0]} must be >= 76dp", widths[0] >= MIN_TABLE_COL_WIDTH_DP)
        assertTrue("Wide column width ${widths[2]} must be <= 220dp", widths[2] <= MAX_TABLE_COL_WIDTH_DP)
        assertEquals(MAX_TABLE_COL_WIDTH_DP, widths[2], 0.01f)
    }

    @Test
    fun `table row entry keeps rowSpan continuation at exact column index`() {
        val table = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Group", isHeader = true, rowSpan = 2),
                        TableCell("Metric", isHeader = true),
                        TableCell("Score", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Latency"),
                        TableCell("12ms")
                    )
                )
            )
        )

        val entries = readerListEntries(listOf(table))
        val row1 = entries.filterIsInstance<ReaderListEntry.TableRowEntry>()[1]
        assertEquals(3, row1.cells.size)
        assertEquals(0, row1.cells[0].columnIndex)
        assertTrue(row1.cells[0].isRowSpanContinuation)
        assertEquals("Group", row1.cells[0].cell.text)
        assertEquals(1, row1.cells[1].columnIndex)
        assertEquals("Latency", row1.cells[1].cell.text)
        assertEquals(2, row1.cells[2].columnIndex)
        assertEquals("12ms", row1.cells[2].cell.text)
    }

    @Test
    fun `massive 16000 row table builds lazy entries and column preview fast without ANR`() {
        val rows = ArrayList<TableRow>(16_000)
        rows.add(TableRow((1..8).map { TableCell("Col$it", isHeader = true) }))
        for (r in 1 until 16_000) {
            rows.add(TableRow((1..8).map { TableCell("V_${r}_$it") }))
        }
        val massiveTable = DocumentNode.Table(readingOrder = 0, rows = rows)

        val gridMs = measureTimeMillis {
            val entries = readerListEntries(listOf(massiveTable))
            assertEquals(16_001, entries.size)
        }
        assertTrue("16k-row GRID entries should build fast, took ${gridMs}ms", gridMs < 500)

        val colMs = measureTimeMillis {
            val colEntries = readerListEntries(
                nodes = listOf(massiveTable),
                tableDisplayModes = mapOf(0 to TableDisplayMode.COLUMN_WISE)
            ).filterIsInstance<ReaderListEntry.TableColumnEntry>()
            assertEquals(8, colEntries.size)
            assertTrue(colEntries[0].valuesSummary.contains("more rows"))
        }
        assertTrue("16k-row COLUMN_WISE summary should build fast, took ${colMs}ms", colMs < 200)
    }
}
