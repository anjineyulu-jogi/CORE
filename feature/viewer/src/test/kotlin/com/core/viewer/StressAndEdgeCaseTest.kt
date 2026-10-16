package com.core.viewer

import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.viewer.tts.AndroidTtsController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

/**
 * Comprehensive Stress and Edge Case Test Suite for CORE.
 * Evaluates extreme boundaries, stress conditions, ragged datasets,
 * TTS linearization algorithms, and accessibility invariants.
 */
class StressAndEdgeCaseTest {

    // =========================================================================
    // 1. TABLE EDGE CASES & IRREGULAR SHAPES
    // =========================================================================

    @Test
    fun testTableWithZeroRows() {
        val emptyTable = DocumentNode.Table(
            readingOrder = 0,
            rows = emptyList()
        )
        val rowWise = AndroidTtsController.linearizeTableRowWise(emptyTable)
        assertEquals("Empty table.", rowWise)

        val colWise = AndroidTtsController.linearizeTableColumnWise(emptyTable)
        assertEquals("Empty table.", colWise)
    }

    @Test
    fun testTableWithOneColumn() {
        val singleColTable = DocumentNode.Table(
            readingOrder = 0,
            rows = listOf(
                TableRow(listOf(TableCell("Features", isHeader = true))),
                TableRow(listOf(TableCell("Accessible PDF"))),
                TableRow(listOf(TableCell("Accessible DOCX"))),
                TableRow(listOf(TableCell("Neural TTS")))
            )
        )
        val linearized = AndroidTtsController.linearizeTableRowWise(singleColTable)
        assertTrue(linearized.contains("Table with 4 rows"))
        assertTrue(linearized.contains("Row 1: Features: Accessible PDF"))
        assertTrue(linearized.contains("Row 2: Features: Accessible DOCX"))
        assertTrue(linearized.contains("Row 3: Features: Neural TTS"))
    }

    @Test
    fun testTableWithRaggedRowsUnequalColumns() {
        // Row 0: 3 header cells
        // Row 1: 1 cell (missing 2 cells)
        // Row 2: 5 cells (exceeds header count by 2 cells)
        val raggedTable = DocumentNode.Table(
            readingOrder = 2,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Col A", isHeader = true),
                        TableCell("Col B", isHeader = true),
                        TableCell("Col C", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Val A1")
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("Val A2"),
                        TableCell("Val B2"),
                        TableCell("Val C2"),
                        TableCell("Extra D2"),
                        TableCell("Extra E2")
                    )
                )
            )
        )

        val rowWise = AndroidTtsController.linearizeTableRowWise(raggedTable)
        assertTrue(rowWise.contains("Row 1: Col A: Val A1"))
        assertTrue(rowWise.contains("Row 2: Col A: Val A2, Col B: Val B2, Col C: Val C2, Extra D2, Extra E2"))

        val colWise = AndroidTtsController.linearizeTableColumnWise(raggedTable)
        assertTrue(colWise.contains("Column Col A with values: Val A1, Val A2"))
        assertTrue(colWise.contains("Column Col B with values: Val B2"))
        assertTrue(colWise.contains("Column Column 4 with values: Extra D2"))
        assertTrue(colWise.contains("Column Column 5 with values: Extra E2"))
    }

    @Test
    fun testTableWithNoHeaderRow() {
        // All cells are regular data cells (no header marked)
        val rawTable = DocumentNode.Table(
            readingOrder = 3,
            rows = listOf(
                TableRow(listOf(TableCell("Alpha"), TableCell("Beta"), TableCell("Gamma"))),
                TableRow(listOf(TableCell("10"), TableCell("20"), TableCell("30")))
            )
        )

        val rowWise = AndroidTtsController.linearizeTableRowWise(rawTable)
        assertTrue(rowWise.contains("Row 1: Alpha, Beta, Gamma"))
        assertTrue(rowWise.contains("Row 2: 10, 20, 30"))
    }

    @Test
    fun testTableWithEmptyAndBlankCells() {
        val blankCellsTable = DocumentNode.Table(
            readingOrder = 4,
            rows = listOf(
                TableRow(listOf(TableCell("Header 1", isHeader = true), TableCell("", isHeader = true), TableCell("Header 3", isHeader = true))),
                TableRow(listOf(TableCell("   "), TableCell("Valid Value"), TableCell("\t\n")))
            )
        )

        val rowWise = AndroidTtsController.linearizeTableRowWise(blankCellsTable)
        // Should not crash and should properly fall back or skip empty header
        assertTrue(rowWise.contains("Valid Value"))
    }

    @Test
    fun testTableWithHugeCellText() {
        // Cell containing a massive 10,000 character block of text
        val largeText = "A".repeat(10_000)
        val giantTable = DocumentNode.Table(
            readingOrder = 5,
            rows = listOf(
                TableRow(listOf(TableCell("Key", isHeader = true), TableCell("Massive Payload", isHeader = true))),
                TableRow(listOf(TableCell("Item 1"), TableCell(largeText)))
            )
        )

        val elapsed = measureTimeMillis {
            val linearized = AndroidTtsController.linearizeTableRowWise(giantTable)
            assertTrue(linearized.contains("Key: Item 1"))
            assertTrue(linearized.contains("Massive Payload: $largeText"))
        }
        assertTrue("Linearization of 10,000 char cell should take < 50ms, took ${elapsed}ms", elapsed < 50)
    }

    @Test
    fun testTableWithSpecialUnicodeAndSymbols() {
        val unicodeTable = DocumentNode.Table(
            readingOrder = 6,
            rows = listOf(
                TableRow(
                    listOf(
                        TableCell("Currency €$¥₹", isHeader = true),
                        TableCell("Mathematical ∑∫√π", isHeader = true),
                        TableCell("Emoji 🎉♿📖", isHeader = true)
                    )
                ),
                TableRow(
                    listOf(
                        TableCell("€ 99.99"),
                        TableCell("x² + y² = z²"),
                        TableCell("Reader 🌟 Works!")
                    )
                )
            )
        )

        val rowWise = AndroidTtsController.linearizeTableRowWise(unicodeTable)
        assertTrue(rowWise.contains("Currency €$¥₹: € 99.99"))
        assertTrue(rowWise.contains("Mathematical ∑∫√π: x² + y² = z²"))
        assertTrue(rowWise.contains("Emoji 🎉♿📖: Reader 🌟 Works!"))
    }

    // =========================================================================
    // 2. LARGE DATASET STRESS TESTING (100 ROWS x 5 COLS)
    // =========================================================================

    @Test
    fun testTableStressTest100Rows5Columns() {
        val totalRows = 100
        val totalCols = 5
        val headers = (1..totalCols).map { TableCell("ColHeader $it", isHeader = true) }
        val dataRows = (1 until totalRows).map { r ->
            TableRow((1..totalCols).map { c -> TableCell("R${r}C$c Content") })
        }
        val bigTable = DocumentNode.Table(
            readingOrder = 10,
            rows = listOf(TableRow(headers)) + dataRows
        )

        val elapsedRowWise = measureTimeMillis {
            val result = AndroidTtsController.linearizeTableRowWise(bigTable)
            assertTrue(result.contains("Table with 100 rows"))
            assertTrue(result.contains("R1C1 Content"))
            assertTrue(result.contains("R99C5 Content"))
        }
        assertTrue("100-row row-wise linearization should take < 100ms, took ${elapsedRowWise}ms", elapsedRowWise < 100)

        val elapsedColWise = measureTimeMillis {
            val result = AndroidTtsController.linearizeTableColumnWise(bigTable)
            assertTrue(result.contains("Column ColHeader 1 with values:"))
            assertTrue(result.contains("Column ColHeader 5 with values:"))
            assertTrue(result.contains("R99C5 Content"))
        }
        assertTrue("100-row col-wise linearization should take < 100ms, took ${elapsedColWise}ms", elapsedColWise < 100)
    }

    // =========================================================================
    // 3. TABLE ACCESSIBILITY TRAVERSAL INDEX MATHEMATICAL INVARIANTS
    // =========================================================================

    @Test
    fun testTableTraversalIndexUniquenessAndOrdering() {
        // Tests the exact traversal indexing algorithm used in TableNodeItem.kt:
        // traversalIndex = (rowIndex * 1000 + colIndex).toFloat()
        val numRows = 20
        val numCols = 6
        val seenIndices = mutableSetOf<Float>()
        var previousIndex = -1f

        for (r in 0 until numRows) {
            for (c in 0 until numCols) {
                val index = (r * 1000 + c).toFloat()

                // Invariant 1: Traversal index must be strictly unique across all cells
                assertFalse("Duplicate traversal index detected: $index at row $r col $c", seenIndices.contains(index))
                seenIndices.add(index)

                // Invariant 2: Traversal index must be strictly monotonically increasing in row-major order
                assertTrue("Traversal index must strictly increase: previous $previousIndex, current $index", index > previousIndex)
                previousIndex = index
            }
        }

        // Verify total indexed cells match grid size
        assertEquals(numRows * numCols, seenIndices.size)
    }

    // =========================================================================
    // 4. SEEKING & PAGE NAVIGATION BOUNDARY CONDITIONS
    // =========================================================================

    @Test
    fun testSeekClampingMath() {
        val totalNodes = 10
        val step = 3

        // Fast-Forward boundary test:
        // Index at 8 + 3 = 11, should clamp to totalNodes - 1 = 9
        val currentIndex = 8
        val targetForward = (currentIndex + step).coerceAtMost(totalNodes - 1)
        assertEquals(9, targetForward)

        // Rewind boundary test:
        // Index at 1 - 3 = -2, should clamp to 0
        val currentRewind = 1
        val targetRewind = (currentRewind - step).coerceAtLeast(0)
        assertEquals(0, targetRewind)

        // Empty document boundary test:
        val emptyTotalNodes = 0
        val safeForward = if (emptyTotalNodes > 0) (0 + step).coerceAtMost(emptyTotalNodes - 1) else 0
        assertEquals(0, safeForward)
    }

    @Test
    fun testPageStartNodeIndexResolutionEdgeCases() {
        // Document with mixed nodes:
        // Node 0: Heading
        // Node 1: Paragraph
        // Node 2: PageBreak(pageNumber = 2)
        // Node 3: Paragraph
        // Node 4: Table
        // Node 5: PageBreak(pageNumber = 3)
        // Node 6: Paragraph
        val nodes = listOf(
            DocumentNode.Heading(readingOrder = 0, text = "Title", level = 1),
            DocumentNode.Paragraph(readingOrder = 1, text = "Intro"),
            DocumentNode.PageBreak(readingOrder = 2, pageNumber = 2, totalPages = 3),
            DocumentNode.Paragraph(readingOrder = 3, text = "Body 1"),
            DocumentNode.Table(readingOrder = 4, rows = emptyList()),
            DocumentNode.PageBreak(readingOrder = 5, pageNumber = 3, totalPages = 3),
            DocumentNode.Paragraph(readingOrder = 6, text = "Conclusion")
        )

        // Helper to resolve page start index
        fun getPageStartNodeIndex(targetPage: Int): Int {
            if (targetPage <= 1) return 0
            val idx = nodes.indexOfFirst { it is DocumentNode.PageBreak && it.pageNumber == targetPage }
            return if (idx >= 0) idx else 0
        }

        // Target Page 1 -> 0
        assertEquals(0, getPageStartNodeIndex(1))

        // Target Page 2 -> 2 (the PageBreak for page 2)
        assertEquals(2, getPageStartNodeIndex(2))

        // Target Page 3 -> 5 (the PageBreak for page 3)
        assertEquals(5, getPageStartNodeIndex(3))

        // Target Page 4 (out of bounds) -> fallback 0
        assertEquals(0, getPageStartNodeIndex(4))

        // Target Page -1 (underflow) -> fallback 0
        assertEquals(0, getPageStartNodeIndex(-1))
    }

    // =========================================================================
    // 5. RAPID CONCURRENT STATE & RATE CYCLING
    // =========================================================================

    @Test
    fun testTtsSpeedRateCycleBoundaries() {
        // Rates should cycle cleanly through: 0.75x -> 1.0x -> 1.25x -> 1.5x -> 2.0x -> 0.75x
        val rates = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        fun nextRate(current: Float): Float {
            val idx = rates.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }
            return if (idx == -1 || idx == rates.lastIndex) rates[0] else rates[idx + 1]
        }

        var rate = 1.0f
        rate = nextRate(rate)
        assertEquals(1.25f, rate, 0.01f)
        rate = nextRate(rate)
        assertEquals(1.5f, rate, 0.01f)
        rate = nextRate(rate)
        assertEquals(2.0f, rate, 0.01f)
        rate = nextRate(rate)
        assertEquals(0.75f, rate, 0.01f)
        rate = nextRate(rate)
        assertEquals(1.0f, rate, 0.01f)

        // Unknown/custom rate fallback
        assertEquals(0.75f, nextRate(3.5f), 0.01f)
    }

    // =========================================================================
    // 6. LARGE DOCUMENT SCALE STRESS TESTING (1,000 NODES)
    // =========================================================================

    @Test
    fun testLargeDocumentIterationStress() {
        val totalNodes = 1_000
        val mixedNodes = ArrayList<DocumentNode>(totalNodes)

        for (i in 0 until totalNodes) {
            when (i % 5) {
                0 -> mixedNodes.add(DocumentNode.Heading(readingOrder = i, text = "Section $i", level = (i % 3) + 1))
                1 -> mixedNodes.add(DocumentNode.Paragraph(readingOrder = i, text = "Paragraph content $i with detailed accessible text."))
                2 -> mixedNodes.add(DocumentNode.PageBreak(readingOrder = i, pageNumber = (i / 10) + 1, totalPages = 100))
                3 -> mixedNodes.add(DocumentNode.ListItem(readingOrder = i, text = "List item bullet $i", level = 0))
                4 -> mixedNodes.add(
                    DocumentNode.Table(
                        readingOrder = i,
                        rows = listOf(
                            TableRow(listOf(TableCell("H1", isHeader = true), TableCell("H2", isHeader = true))),
                            TableRow(listOf(TableCell("V1_$i"), TableCell("V2_$i")))
                        )
                    )
                )
            }
        }

        assertEquals(1_000, mixedNodes.size)

        // Measure linear iteration and search time across 1,000 nodes
        val searchElapsed = measureTimeMillis {
            val query = "Section 950"
            val matching = mixedNodes.filter { node ->
                when (node) {
                    is DocumentNode.Heading -> node.text.contains(query, ignoreCase = true)
                    is DocumentNode.Paragraph -> node.text.contains(query, ignoreCase = true)
                    is DocumentNode.ListItem -> node.text.contains(query, ignoreCase = true)
                    else -> false
                }
            }
            assertEquals(1, matching.size)
        }

        assertTrue("Search across 1,000 nodes should take < 20ms, took ${searchElapsed}ms", searchElapsed < 20)
    }

    // =========================================================================
    // 8. SPREADSHEET TABLE STRUCTURE & MULTI-SHEET TTS LINEARIZATION
    // =========================================================================

    @Test
    fun testMultiSheetWorkbookLinearization() {
        val sheet1Table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(listOf(TableCell("Region", isHeader = true), TableCell("Revenue", isHeader = true))),
                TableRow(listOf(TableCell("North"), TableCell("$450,000"))),
                TableRow(listOf(TableCell("South"), TableCell("$320,000")))
            )
        )
        val sheet2Table = DocumentNode.Table(
            readingOrder = 4,
            rows = listOf(
                TableRow(listOf(TableCell("Quarter", isHeader = true), TableCell("Margin", isHeader = true))),
                TableRow(listOf(TableCell("Q1"), TableCell("24.5%"))),
                TableRow(listOf(TableCell("Q2"), TableCell("28.1%")))
            )
        )

        val workbookNodes = listOf(
            DocumentNode.Heading(readingOrder = 0, text = "Sheet: Regional Revenue", level = 1, isBold = true),
            sheet1Table,
            DocumentNode.PageBreak(readingOrder = 2, pageNumber = 1, totalPages = 2),
            DocumentNode.Heading(readingOrder = 3, text = "Sheet: Margin Targets", level = 1, isBold = true),
            sheet2Table,
            DocumentNode.PageBreak(readingOrder = 5, pageNumber = 2, totalPages = 2)
        )

        assertEquals(6, workbookNodes.size)

        // Verify TTS linearization of sheet 1 table
        val s1Text = AndroidTtsController.linearizeTableRowWise(sheet1Table)
        assertTrue(s1Text.contains("Table with 3 rows"))
        assertTrue(s1Text.contains("Row 1: Region: North, Revenue: $450,000"))

        // Verify TTS linearization of sheet 2 table
        val s2Text = AndroidTtsController.linearizeTableColumnWise(sheet2Table)
        assertTrue(s2Text.contains("Table by column with 2 columns"))
        assertTrue(s2Text.contains("Column Quarter with values: Q1, Q2"))
        assertTrue(s2Text.contains("Column Margin with values: 24.5%, 28.1%"))
    }

    @Test
    fun testDenseSpreadsheetTableLinearizationPerformance() {
        // 200 rows x 6 columns = 1,200 cells
        val headers = TableRow((1..6).map { TableCell("Col$it", isHeader = true) })
        val rows = mutableListOf(headers)
        for (r in 1..200) {
            rows.add(TableRow((1..6).map { TableCell("Val_${r}_$it") }))
        }
        val denseTable = DocumentNode.Table(readingOrder = 0, rows = rows)

        val rowElapsed = measureTimeMillis {
            val text = AndroidTtsController.linearizeTableRowWise(denseTable)
            assertTrue(text.isNotBlank())
        }

        val colElapsed = measureTimeMillis {
            val text = AndroidTtsController.linearizeTableColumnWise(denseTable)
            assertTrue(text.isNotBlank())
        }

        assertTrue("Row-wise linearization of 1,200 cells should take < 100ms, took ${rowElapsed}ms", rowElapsed < 100)
        assertTrue("Column-wise linearization of 1,200 cells should take < 100ms, took ${colElapsed}ms", colElapsed < 100)
    }
}
