package com.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

class TableSpeechTest {

    @Test
    fun `sparse rowSpan shifts subsequent row cells right without leftward drift`() {
        val table = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Dept", isHeader = true, rowSpan = 2),
                        TableCell("Q1", isHeader = true),
                        TableCell("Q2", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("100"),
                        TableCell("200")
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Sales"),
                        TableCell("150"),
                        TableCell("250")
                    )
                )
            )
        )

        val grid = TableSpeech.buildGrid(table)
        assertEquals(3, grid.columnCount)
        assertEquals(listOf("Dept", "Q1", "Q2"), grid.headerLabels)

        val row1 = grid.rowAt(1)
        assertEquals(3, row1.size)
        assertEquals(0, row1[0].columnIndex)
        assertTrue(row1[0].isRowSpanContinuation)
        assertEquals(0, row1[0].originRowIndex)
        assertEquals("Dept", row1[0].cell.text)

        assertEquals(1, row1[1].columnIndex)
        assertFalse(row1[1].isRowSpanContinuation)
        assertEquals("100", row1[1].cell.text)

        assertEquals(2, row1[2].columnIndex)
        assertEquals("200", row1[2].cell.text)

        assertEquals("Dept", TableSpeech.cellCovering(table, 1, 0)?.text)
        assertEquals("100", TableSpeech.cellCovering(table, 1, 1)?.text)
        assertEquals("200", TableSpeech.cellCovering(table, 1, 2)?.text)

        val spoken = TableSpeech.linearizeRowWise(table)
        assertTrue(spoken.contains("Q1: 100"))
        assertTrue(spoken.contains("Q2: 200"))
        assertTrue(spoken.contains("Dept: Sales"))
    }

    @Test
    fun `pre-padded docx vMerge rowSpan preserves column alignment and exposes origin cell`() {
        val table = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Category", isHeader = true),
                        TableCell("Item", isHeader = true),
                        TableCell("Qty", isHeader = true),
                        TableCell("Status", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Hardware", rowSpan = 2),
                        TableCell("Laptop"),
                        TableCell("5"),
                        TableCell("Shipped")
                    )
                ),
                TableRow(
                    listOf(
                        TableCell(""), // DOCX vMerge continuation placeholder
                        TableCell("Monitor"),
                        TableCell("2 Pending", colSpan = 2)
                    )
                )
            )
        )

        val grid = TableSpeech.buildGrid(table)
        assertEquals(4, grid.columnCount)
        assertEquals("Hardware", TableSpeech.cellCovering(table, 2, 0)?.text)
        assertEquals("Monitor", TableSpeech.cellCovering(table, 2, 1)?.text)
        assertEquals("2 Pending", TableSpeech.cellCovering(table, 2, 2)?.text)
        assertEquals("2 Pending", TableSpeech.cellCovering(table, 2, 3)?.text)

        val row2 = grid.rowAt(2)
        assertEquals(3, row2.size)
        assertTrue(row2[0].isRowSpanContinuation)
        assertEquals(1, row2[0].originRowIndex)
        assertEquals(1, row2[1].columnIndex)
        assertEquals(2, row2[2].columnIndex)
        assertEquals(2, row2[2].columnSpan)
    }

    @Test
    fun `banner row merged across width does not repeat across all column headers`() {
        val bannerWithHeaderFlag = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(listOf(TableCell("ENTERPRISE_LEDGER_SUMMARY", isHeader = true, colSpan = 5))),
                TableRow(
                    listOf(
                        TableCell("ID", isHeader = true),
                        TableCell("Dept", isHeader = true),
                        TableCell("Q1", isHeader = true),
                        TableCell("Q2", isHeader = true),
                        TableCell("Total", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("101"),
                        TableCell("Eng"),
                        TableCell("10"),
                        TableCell("20"),
                        TableCell("30")
                    )
                )
            )
        )

        val grid = TableSpeech.buildGrid(bannerWithHeaderFlag)
        assertEquals(0, grid.bannerRowIndex)
        assertEquals(setOf(0, 1), grid.headerRowIndices)
        assertEquals(listOf("ID", "Dept", "Q1", "Q2", "Total"), grid.headerLabels)
        assertTrue(TableSpeech.rowAnnouncement(bannerWithHeaderFlag, 0, grid).startsWith("Banner:"))
        assertTrue(TableSpeech.rowAnnouncement(bannerWithHeaderFlag, 1, grid).startsWith("Header row:"))
        assertEquals(
            "Row 1 of 1. ID: 101, Dept: Eng, Q1: 10, Q2: 20, Total: 30",
            TableSpeech.rowAnnouncement(bannerWithHeaderFlag, 2, grid)
        )
    }

    @Test
    fun `xlsx unflagged banner row above flagged header row yields real column headers`() {
        val xlsxStyleTable = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(listOf(TableCell("Summary_Merged", isHeader = false, colSpan = 4, isBold = true))),
                TableRow(
                    listOf(
                        TableCell("Code", isHeader = true),
                        TableCell("Region", isHeader = true),
                        TableCell("Units", isHeader = true),
                        TableCell("Revenue", isHeader = true)
                    )
                ),
                TableRow(listOf(TableCell("A1"), TableCell("West"), TableCell("12"), TableCell("$400")))
            )
        )

        val grid = TableSpeech.buildGrid(xlsxStyleTable)
        assertEquals(0, grid.bannerRowIndex)
        assertEquals(setOf(1), grid.headerRowIndices)
        assertEquals(listOf("Code", "Region", "Units", "Revenue"), grid.headerLabels)
    }

    @Test
    fun `multi-row grouped headers combine cleanly with rowSpan and colSpan`() {
        val groupedTable = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Metric", isHeader = true, rowSpan = 2),
                        TableCell("2025", isHeader = true, colSpan = 2)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Q1", isHeader = true),
                        TableCell("Q2", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Revenue"),
                        TableCell("50"),
                        TableCell("75")
                    )
                )
            )
        )

        val grid = TableSpeech.buildGrid(groupedTable)
        assertEquals(3, grid.columnCount)
        assertEquals(listOf("Metric", "2025 - Q1", "2025 - Q2"), grid.headerLabels)
        assertEquals("Row 1 of 1. Metric: Revenue, 2025 - Q1: 50, 2025 - Q2: 75", TableSpeech.rowAnnouncement(groupedTable, 2, grid))
    }

    @Test
    fun `sixteen thousand row table builds grid and row announcements fast`() {
        val rows = ArrayList<TableRow>(16_000)
        rows.add(TableRow((1..10).map { TableCell("Col$it", isHeader = true) }))
        for (r in 1 until 16_000) {
            rows.add(TableRow((1..10).map { TableCell("R${r}C$it") }))
        }
        val massiveTable = DocumentNode.Table(readingOrder = 0, rows = rows)

        val elapsed = measureTimeMillis {
            val grid = TableSpeech.buildGrid(massiveTable)
            assertEquals(10, grid.columnCount)
            assertEquals(16_000, grid.rowCount)
            for (r in 0 until 25) {
                val text = TableSpeech.rowAnnouncement(massiveTable, r, grid, maxCols = 10, maxCellChars = 80)
                assertTrue(text.isNotEmpty())
            }
        }
        assertTrue("16k-row grid + row announcements should run in < 300ms, took ${elapsed}ms", elapsed < 300)
    }
}
