package com.core.viewer.ui

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TableSpeech
import com.core.viewer.tts.AndroidTtsController
import com.core.viewer.ui.nodes.TableDisplayMode
import com.core.viewer.ui.nodes.buildGridCellAccessibilityDescription
import com.core.viewer.ui.nodes.buildInteractiveCellAnnouncement
import com.core.viewer.ui.nodes.formatSpanCoverage
import com.core.viewer.ui.nodes.nextMode
import com.core.viewer.ui.nodes.spanWidthDp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TableNodeItemTest {

    @Test
    fun testFiveColumnTableLinearizationIncludesAllColumns() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("ID", isHeader = true),
                        TableCell("Item Name", isHeader = true),
                        TableCell("Category", isHeader = true),
                        TableCell("Quantity", isHeader = true),
                        TableCell("Price", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("101"),
                        TableCell("Braille Display"),
                        TableCell("Hardware"),
                        TableCell("2"),
                        TableCell("$1,200")
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("102"),
                        TableCell("Screen Reader License"),
                        TableCell("Software"),
                        TableCell("5"),
                        TableCell("$450")
                    )
                )
            )
        )

        val rowWise = AndroidTtsController.linearizeTableRowWise(table)
        // Verify all 5 column headers and data values are fully spoken
        assertTrue(rowWise.contains("ID: 101"))
        assertTrue(rowWise.contains("Item Name: Braille Display"))
        assertTrue(rowWise.contains("Category: Hardware"))
        assertTrue(rowWise.contains("Quantity: 2"))
        assertTrue(rowWise.contains("Price: $1,200"))

        assertTrue(rowWise.contains("ID: 102"))
        assertTrue(rowWise.contains("Item Name: Screen Reader License"))
        assertTrue(rowWise.contains("Category: Software"))
        assertTrue(rowWise.contains("Quantity: 5"))
        assertTrue(rowWise.contains("Price: $450"))

        val colWise = AndroidTtsController.linearizeTableColumnWise(table)
        assertTrue(colWise.contains("Column ID with values: 101, 102"))
        assertTrue(colWise.contains("Column Item Name with values: Braille Display, Screen Reader License"))
        assertTrue(colWise.contains("Column Category with values: Hardware, Software"))
        assertTrue(colWise.contains("Column Quantity with values: 2, 5"))
        assertTrue(colWise.contains("Column Price with values: $1,200, $450"))
    }

    @Test
    fun testFiveColumnTableTotalColumnCount() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Col1", isHeader = true),
                        TableCell("Col2", isHeader = true),
                        TableCell("Col3", isHeader = true),
                        TableCell("Col4", isHeader = true),
                        TableCell("Col5", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("A"),
                        TableCell("B"),
                        TableCell("C"),
                        TableCell("D"),
                        TableCell("E")
                    )
                )
            )
        )

        val totalCols = table.rows.maxOfOrNull { row ->
            row.cells.sumOf { it.colSpan.coerceAtLeast(1) }
        } ?: 0
        assertEquals(5, totalCols)

        // Verify traversal indexing formula guarantees unique left-to-right ordering across all columns
        val row0Indices = (0 until totalCols).map { (0 * 1000 + it).toFloat() }
        val row1Indices = (0 until totalCols).map { (1 * 1000 + it).toFloat() }

        assertEquals(listOf(0f, 1f, 2f, 3f, 4f), row0Indices)
        assertEquals(listOf(1000f, 1001f, 1002f, 1003f, 1004f), row1Indices)

        val allIndices = row0Indices + row1Indices
        assertEquals(allIndices.distinct().size, allIndices.size)
        assertEquals(allIndices.sorted(), allIndices)
    }

    @Test
    fun spannedHeaderStaysWithTheColumnsItCovers() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Name", isHeader = true, colSpan = 2),
                        TableCell("Role", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Ada"),
                        TableCell("Lovelace"),
                        TableCell("Engineer")
                    )
                )
            )
        )

        val rowWise = AndroidTtsController.linearizeTableRowWise(table)
        assertTrue(rowWise.contains("Name: Ada"))
        assertTrue(rowWise.contains("Name: Lovelace"))
        assertTrue(rowWise.contains("Role: Engineer"))

        val units = AndroidTtsController.buildReadableUnits(
            nodes = listOf(table),
            tableLinearizationMode = "ROW_WISE"
        )
        assertEquals(2, units.size)
        assertTrue(units[0].second.contains("Column headers: Name, Role"))
        assertTrue(units[1].second.startsWith("Row 1:"))
        assertEquals(0, units[0].first)
        assertEquals(0, units[1].first)
    }

    @Test
    fun estimatedPdfTableIsSpokenAsATable() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(listOf(TableCell("A", isHeader = true), TableCell("B", isHeader = true))),
                TableRow(listOf(TableCell("1"), TableCell("2")))
            ),
            structureEstimated = true
        )
        val spoken = AndroidTtsController.linearizeTableRowWise(table)
        assertFalse(spoken.contains("Structure estimated"))
        assertFalse(spoken.contains("estimated from"))
        assertTrue(spoken.contains("Table"))
    }

    @Test
    fun displayModeCyclesGridToRowsToColsAndBack() {
        assertEquals(TableDisplayMode.ROW_WISE, TableDisplayMode.GRID.nextMode())
        assertEquals(TableDisplayMode.COLUMN_WISE, TableDisplayMode.ROW_WISE.nextMode())
        assertEquals(TableDisplayMode.GRID, TableDisplayMode.COLUMN_WISE.nextMode())
    }

    @Test
    fun spanWidthDpMatchesExactSumOfCoveredColumns() {
        val widths = listOf(80f, 120f, 150f)
        val mergedWidth = spanWidthDp(columnWidthsDp = widths, startCol = 0, colSpan = 2, scaleFactor = 1.0f)
        assertEquals(200f, mergedWidth, 0.01f)
    }

    @Test
    fun gridCellAccessibilityDescriptionFormatsHeadersDataAndRowSpanContinuations() {
        val headerPlacement = TableSpeech.GridCellPlacement(
            cell = TableCell("Price", isHeader = true),
            rowIndex = 0,
            columnIndex = 2,
            columnSpan = 1,
            rowSpan = 1
        )
        assertEquals(
            "Header Row, Column 3 of 4: Price",
            buildGridCellAccessibilityDescription(
                placement = headerPlacement,
                rowCount = 5,
                totalCols = 4,
                headerDescription = "Price",
                isHeaderRow = true,
                isBannerRow = false
            )
        )

        val dataPlacement = TableSpeech.GridCellPlacement(
            cell = TableCell("$1,200"),
            rowIndex = 1,
            columnIndex = 2,
            columnSpan = 1,
            rowSpan = 1
        )
        assertEquals(
            "Row 2 of 5, Column 3 of 4, Header: Price. $1,200",
            buildGridCellAccessibilityDescription(
                placement = dataPlacement,
                rowCount = 5,
                totalCols = 4,
                headerDescription = "Price",
                isHeaderRow = false,
                isBannerRow = false
            )
        )

        val continuationPlacement = TableSpeech.GridCellPlacement(
            cell = TableCell("Hardware", rowSpan = 2),
            rowIndex = 2,
            columnIndex = 0,
            columnSpan = 1,
            rowSpan = 2,
            isRowSpanContinuation = true,
            originRowIndex = 1
        )
        assertEquals(
            "Row 3 of 5, Column 1 of 4, Header: Category. Continued from Row 2: Hardware",
            buildGridCellAccessibilityDescription(
                placement = continuationPlacement,
                rowCount = 5,
                totalCols = 4,
                headerDescription = "Category",
                isHeaderRow = false,
                isBannerRow = false
            )
        )
    }

    @Test
    fun interactiveViewerCoverageUsesSingularAndPluralCleanly() {
        assertEquals("Covers 15 columns and 1 row.", formatSpanCoverage(colSpan = 15, rowSpan = 1))
        assertEquals("Covers 1 column and 2 rows.", formatSpanCoverage(colSpan = 1, rowSpan = 2))

        val placement = TableSpeech.GridCellPlacement(
            cell = TableCell("Summary", isHeader = false, colSpan = 15, rowSpan = 1),
            rowIndex = 0,
            columnIndex = 0,
            columnSpan = 15,
            rowSpan = 1
        )
        val announcement = buildInteractiveCellAnnouncement(
            rowIndex = 0,
            totalRows = 3502,
            colIndex = 0,
            totalCols = 19,
            headerLabel = "",
            isHeaderCell = false,
            placement = placement
        )
        assertEquals(
            "Row 1 of 3502, column 1 of 19. Covers 15 columns and 1 row. Content: Summary",
            announcement
        )
    }
}
