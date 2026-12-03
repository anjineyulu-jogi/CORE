package com.core.parser.pdf

import com.core.model.DocumentNode
import com.core.parser.pdf.layout.SpatialLayoutSegmenter
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextLine
import com.core.parser.pdf.model.TextWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialLayoutSegmenterTest {

    private val segmenter = SpatialLayoutSegmenter()

    @Test
    fun testTwoColumnAcademicPaperReadingOrder() {
        val pageWidth = 600f
        val pageHeight = 800f

        // Top Banner (Title & Abstract spanning full width)
        val titleLine = createLine(
            text = "Deep Neural Architectures for Accessible Document Readers",
            x = 50f,
            y = 60f,
            width = 500f,
            height = 24f,
            fontSize = 18f,
            isBold = true
        )

        // Left Column (x = 50..250, y = 150..300)
        val leftLine1 = createLine(
            text = "Left column paragraph first sentence.",
            x = 50f,
            y = 150f,
            width = 200f,
            height = 12f,
            fontSize = 10f
        )
        val leftLine2 = createLine(
            text = "Left column paragraph second sentence.",
            x = 50f,
            y = 170f,
            width = 200f,
            height = 12f,
            fontSize = 10f
        )
        val leftLine3 = createLine(
            text = "Left column paragraph conclusion.",
            x = 50f,
            y = 190f,
            width = 200f,
            height = 12f,
            fontSize = 10f
        )

        // Right Column (x = 350..550, y = 150..300)
        val rightLine1 = createLine(
            text = "Right column paragraph opening remark.",
            x = 350f,
            y = 150f,
            width = 200f,
            height = 12f,
            fontSize = 10f
        )
        val rightLine2 = createLine(
            text = "Right column paragraph subsequent remark.",
            x = 350f,
            y = 170f,
            width = 200f,
            height = 12f,
            fontSize = 10f
        )
        val rightLine3 = createLine(
            text = "Right column paragraph closing remark.",
            x = 350f,
            y = 190f,
            width = 200f,
            height = 12f,
            fontSize = 10f
        )

        // Random drawing order in PDF: right line 1 is drawn BEFORE left line 1!
        val rawLines = listOf(
            titleLine,
            rightLine1,
            leftLine1,
            rightLine2,
            leftLine2,
            rightLine3,
            leftLine3
        )

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = rawLines
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)

        // 1. Title Heading must be first
        assertTrue(nodes[0] is DocumentNode.Heading)
        assertEquals("Deep Neural Architectures for Accessible Document Readers", (nodes[0] as DocumentNode.Heading).text)

        // 2. Left column paragraph must come BEFORE right column
        assertTrue(nodes[1] is DocumentNode.Paragraph)
        val leftColText = (nodes[1] as DocumentNode.Paragraph).text
        assertTrue("Left column text should contain left content", leftColText.contains("Left column paragraph"))
        assertTrue("Left column text should not interleave with right content", !leftColText.contains("Right column"))

        // 3. Right column paragraph must follow left column
        assertTrue(nodes[2] is DocumentNode.Paragraph)
        val rightColText = (nodes[2] as DocumentNode.Paragraph).text
        assertTrue("Right column text should contain right content", rightColText.contains("Right column paragraph"))
    }

    @Test
    fun testAccountingTableExtractionWithoutMixing() {
        val pageWidth = 600f
        val pageHeight = 800f

        // Table Header Row: [Asset] [Q1] [Q2]
        val headerLine = createTabularLine(
            words = listOf(
                Pair("Asset Description", 50f),
                Pair("Q1 2026", 250f),
                Pair("Q2 2026", 450f)
            ),
            y = 100f,
            isBold = true
        )

        // Row 1: [Cash] [$50,000] [$65,000]
        val row1 = createTabularLine(
            words = listOf(
                Pair("Cash Equiv", 50f),
                Pair("$50,000", 250f),
                Pair("$65,000", 450f)
            ),
            y = 125f
        )

        // Row 2: [Securities] [$120,000] [$140,000]
        val row2 = createTabularLine(
            words = listOf(
                Pair("Securities", 50f),
                Pair("$120,000", 250f),
                Pair("$140,000", 450f)
            ),
            y = 150f
        )

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = listOf(headerLine, row1, row2)
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)

        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Table)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(3, table.rows.size)

        // Check header row
        val headerCells = table.rows[0].cells
        assertEquals(3, headerCells.size)
        assertEquals("Asset Description", headerCells[0].text)
        assertEquals("Q1 2026", headerCells[1].text)
        assertEquals("Q2 2026", headerCells[2].text)
        assertTrue(headerCells[0].isHeader)

        // Check Row 1 values
        val row1Cells = table.rows[1].cells
        assertEquals("Cash Equiv", row1Cells[0].text)
        assertEquals("$50,000", row1Cells[1].text)
        assertEquals("$65,000", row1Cells[2].text)

        // Check Row 2 values
        val row2Cells = table.rows[2].cells
        assertEquals("Securities", row2Cells[0].text)
        assertEquals("$120,000", row2Cells[1].text)
        assertEquals("$140,000", row2Cells[2].text)
    }

    @Test
    fun testBulletListDetection() {
        val line1 = createLine(text = "• First bullet point", x = 50f, y = 100f, width = 300f, height = 14f, fontSize = 11f)
        val line2 = createLine(text = "• Second bullet point", x = 50f, y = 120f, width = 300f, height = 14f, fontSize = 11f)

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = 600f,
            pageHeight = 800f,
            lines = listOf(line1, line2)
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)
        assertEquals(2, nodes.size)
        assertTrue(nodes[0] is DocumentNode.ListItem)
        assertTrue(nodes[1] is DocumentNode.ListItem)
        assertEquals("First bullet point", (nodes[0] as DocumentNode.ListItem).text)
        assertEquals("Second bullet point", (nodes[1] as DocumentNode.ListItem).text)
    }

    @Test
    fun testParagraphsNotTreatedAsHeadingsWhenTablesOrSmallFontsPresent() {
        val titleLine = createLine(text = "Annual Accessibility Report", x = 50f, y = 50f, width = 400f, height = 22f, fontSize = 18f, isBold = true)
        val sectionHeader = createLine(text = "1. Executive Summary", x = 50f, y = 90f, width = 250f, height = 16f, fontSize = 14f, isBold = true)

        // Normal body paragraph lines at 10.5pt
        val bodyLine1 = createLine(text = "Digital document accessibility requires strict semantic integrity.", x = 50f, y = 120f, width = 450f, height = 12f, fontSize = 10.5f)
        val bodyLine2 = createLine(text = "Screen readers rely on structured markup to deliver coherent speech.", x = 50f, y = 136f, width = 450f, height = 12f, fontSize = 10.5f)

        // Many small font table rows (8pt) which previously skewed the median font size down
        val tableRows = (0..10).map { idx ->
            createTabularLine(
                words = listOf(
                    Pair("Metric $idx", 50f),
                    Pair("Score ${idx * 10}", 250f),
                    Pair("Target 100", 450f)
                ),
                y = 180f + (idx * 16f)
            )
        }

        val allLines = mutableListOf<TextLine>()
        allLines.add(titleLine)
        allLines.add(sectionHeader)
        allLines.add(bodyLine1)
        allLines.add(bodyLine2)
        allLines.addAll(tableRows)

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = 600f,
            pageHeight = 800f,
            lines = allLines
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)

        // Verify Title is Heading Level 1
        assertTrue(nodes[0] is DocumentNode.Heading)
        assertEquals(1, (nodes[0] as DocumentNode.Heading).level)
        assertEquals("Annual Accessibility Report", (nodes[0] as DocumentNode.Heading).text)

        // Verify Section is Heading Level 2
        assertTrue(nodes[1] is DocumentNode.Heading)
        assertEquals(2, (nodes[1] as DocumentNode.Heading).level)
        assertEquals("1. Executive Summary", (nodes[1] as DocumentNode.Heading).text)

        // CRITICAL: Body text lines MUST BE a single Paragraph, NOT individual Headings!
        assertTrue("Expected DocumentNode.Paragraph but was ${nodes[2]::class.simpleName}", nodes[2] is DocumentNode.Paragraph)
        val para = nodes[2] as DocumentNode.Paragraph
        assertTrue(para.text.contains("Digital document accessibility requires strict semantic integrity."))
        assertTrue(para.text.contains("Screen readers rely on structured markup"))

        // Table must follow
        assertTrue(nodes[3] is DocumentNode.Table)
    }

    @Test
    fun testMultiLineHeadingConsolidation() {
        val titleLine1 = createLine(text = "Universal Screen Reader", x = 50f, y = 50f, width = 300f, height = 22f, fontSize = 18f, isBold = true)
        val titleLine2 = createLine(text = "Accessibility for Digital Documents", x = 50f, y = 74f, width = 350f, height = 22f, fontSize = 18f, isBold = true)
        val bodyLine = createLine(text = "This document presents the design architecture of CORE.", x = 50f, y = 120f, width = 450f, height = 12f, fontSize = 11f)

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = 600f,
            pageHeight = 800f,
            lines = listOf(titleLine1, titleLine2, bodyLine)
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)
        assertEquals(2, nodes.size)

        // Title lines consolidated into ONE heading
        assertTrue(nodes[0] is DocumentNode.Heading)
        val heading = nodes[0] as DocumentNode.Heading
        assertEquals("Universal Screen Reader Accessibility for Digital Documents", heading.text)
        assertEquals(1, heading.level)

        // Followed by paragraph
        assertTrue(nodes[1] is DocumentNode.Paragraph)
    }

    @Test
    fun testHyphenatedLineWrapInParagraph() {
        val line1 = createLine(text = "Digital document segmenta-", x = 50f, y = 100f, width = 300f, height = 12f, fontSize = 11f)
        val line2 = createLine(text = "tion requires semantic integrity.", x = 50f, y = 116f, width = 300f, height = 12f, fontSize = 11f)

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = 600f,
            pageHeight = 800f,
            lines = listOf(line1, line2)
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Paragraph)
        assertEquals("Digital document segmentation requires semantic integrity.", (nodes[0] as DocumentNode.Paragraph).text)
    }

    private fun createLine(
        text: String,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        fontSize: Float,
        isBold: Boolean = false
    ): TextLine {
        val word = TextWord(
            text = text,
            x = x,
            y = y,
            width = width,
            height = height,
            fontSize = fontSize,
            isBold = isBold
        )
        return TextLine(
            words = listOf(word),
            text = text,
            x = x,
            y = y,
            width = width,
            height = height,
            avgFontSize = fontSize,
            isBold = isBold
        )
    }

    private fun createTabularLine(
        words: List<Pair<String, Float>>,
        y: Float,
        isBold: Boolean = false
    ): TextLine {
        val textWords = words.map { (txt, xPos) ->
            TextWord(
                text = txt,
                x = xPos,
                y = y,
                width = txt.length * 6f,
                height = 12f,
                fontSize = 11f,
                isBold = isBold
            )
        }
        val fullText = textWords.joinToString("   ") { it.text }
        val minX = textWords.first().x
        val maxX = textWords.last().right
        return TextLine(
            words = textWords,
            text = fullText,
            x = minX,
            y = y,
            width = maxX - minX,
            height = 12f,
            avgFontSize = 11f,
            isBold = isBold
        )
    }

    @Test
    fun testLargeTableWith20RowsAnd6ColumnsDoesNotBreakApart() {
        val pageWidth = 612f
        val pageHeight = 792f
        val lines = mutableListOf<TextLine>()

        // 1. Header Row (6 columns)
        lines.add(
            createTabularLine(
                words = listOf(
                    Pair("Item ID", 50f),
                    Pair("Description", 110f),
                    Pair("Category", 280f),
                    Pair("Qty", 360f),
                    Pair("Price", 420f),
                    Pair("Total", 490f)
                ),
                y = 100f,
                isBold = true
            )
        )

        // 2. Data Rows (Rows 1 to 3)
        for (i in 1..3) {
            lines.add(
                createTabularLine(
                    words = listOf(
                        Pair("SKU-$i", 50f),
                        Pair("Hardware Model $i", 110f),
                        Pair("Hardware", 280f),
                        Pair("$i", 360f),
                        Pair("$$i,000", 420f),
                        Pair("$$i,000", 490f)
                    ),
                    y = 100f + (i * 18f)
                )
            )
        }

        // 3. Row 4: Wrapped cell description (Single cell line belonging to Row 3)
        lines.add(
            createTabularLine(
                words = listOf(
                    Pair("with 3-year warranty", 110f)
                ),
                y = 100f + (3 * 18f) + 9f
            )
        )

        // 4. Data Rows (Rows 5 to 8)
        for (i in 4..7) {
            lines.add(
                createTabularLine(
                    words = listOf(
                        Pair("SKU-$i", 50f),
                        Pair("Service Plan $i", 110f),
                        Pair("Software", 280f),
                        Pair("$i", 360f),
                        Pair("$$i,500", 420f),
                        Pair("$$i,500", 490f)
                    ),
                    y = 175f + ((i - 4) * 18f)
                )
            )
        }

        // 5. Row 9: Table Subheader (Single cell line)
        lines.add(
            createTabularLine(
                words = listOf(
                    Pair("Professional Consulting & Implementation Services", 50f)
                ),
                y = 250f,
                isBold = true
            )
        )

        // 6. Data Rows (Rows 10 to 19)
        for (i in 8..17) {
            lines.add(
                createTabularLine(
                    words = listOf(
                        Pair("SRV-$i", 50f),
                        Pair("Review Tier $i", 110f),
                        Pair("Consulting", 280f),
                        Pair("10", 360f),
                        Pair("$150", 420f),
                        Pair("$1,500", 490f)
                    ),
                    y = 270f + ((i - 8) * 18f)
                )
            )
        }

        // 7. Row 20: Table Total Row (2 cells)
        lines.add(
            createTabularLine(
                words = listOf(
                    Pair("Grand Total Payable", 50f),
                    Pair("$45,250", 490f)
                ),
                y = 455f,
                isBold = true
            )
        )

        // 8. Normal Body Paragraph following the table
        lines.add(
            createLine(
                text = "Note: All pricing listed in the statement above is denominated in USD and subject to terms.",
                x = 50f,
                y = 510f,
                width = 500f,
                height = 12f,
                fontSize = 10f
            )
        )

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = lines
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)

        // Verify exactly 2 nodes: 1 unified Table, followed by 1 Paragraph
        assertEquals("Expected exactly 2 nodes (Table followed by Paragraph)", 2, nodes.size)
        assertTrue("Node 0 must be DocumentNode.Table", nodes[0] is DocumentNode.Table)
        assertTrue("Node 1 must be DocumentNode.Paragraph", nodes[1] is DocumentNode.Paragraph)

        val table = nodes[0] as DocumentNode.Table
        // Verify 6 columns exist
        val headerRow = table.rows[0]
        assertEquals("Table must have 6 columns", 6, headerRow.cells.size)
        assertEquals("Item ID", headerRow.cells[0].text)
        assertEquals("Description", headerRow.cells[1].text)
        assertEquals("Category", headerRow.cells[2].text)
        assertEquals("Qty", headerRow.cells[3].text)
        assertEquals("Price", headerRow.cells[4].text)
        assertEquals("Total", headerRow.cells[5].text)

        // Verify the table contains all rows (at least 18 rows after wrapped description consolidation)
        assertTrue("Table must contain at least 18 rows, actual: ${table.rows.size}", table.rows.size >= 18)

        // Verify wrapped description was consolidated into Row 3 without breaking the table
        val row3Description = table.rows[3].cells[1].text
        assertTrue(
            "Row 3 description should contain consolidated wrapped line: $row3Description",
            row3Description.contains("Hardware Model 3") && row3Description.contains("with 3-year warranty")
        )
    }

    @Test
    fun testTableWithSpacedRowsAndBoldHeadersIsNotWipedOutOrTurnedIntoHeadings() {
        val pageWidth = 612f
        val pageHeight = 1200f
        val lines = mutableListOf<TextLine>()

        // Document Title
        lines.add(
            createLine(
                text = "Annual Accounting Balance Sheet",
                x = 50f,
                y = 50f,
                width = 300f,
                height = 18f,
                fontSize = 18f,
                isBold = true
            )
        )

        // 6 Bold Column Headers (with typical 40pt row spacing)
        lines.add(
            createTabularLine(
                words = listOf(
                    Pair("Account Code", 50f),
                    Pair("Description", 130f),
                    Pair("Debit", 270f),
                    Pair("Credit", 350f),
                    Pair("Tax Code", 430f),
                    Pair("Net Balance", 500f)
                ),
                y = 110f,
                isBold = true
            )
        )

        // 22 Data Rows with 42pt vertical spacing between baselines (common in padded financial reports)
        for (i in 1..22) {
            lines.add(
                createTabularLine(
                    words = listOf(
                        Pair("ACC-100$i", 50f),
                        Pair("Operating Entry $i", 130f),
                        Pair("$$i,250.00", 270f),
                        Pair("$0.00", 350f),
                        Pair("TX-$i", 430f),
                        Pair("$$i,250.00", 500f)
                    ),
                    y = 110f + (i * 42f)
                )
            )
        }

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = lines
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)

        // Assert that the page consists of Title heading followed by ONE unified Table
        assertEquals("Expected Title Heading + 1 unified Table", 2, nodes.size)
        assertTrue("First node must be document Title Heading", nodes[0] is DocumentNode.Heading)
        assertEquals("Annual Accounting Balance Sheet", (nodes[0] as DocumentNode.Heading).text)

        assertTrue("Second node MUST be DocumentNode.Table (not wiped out or fragmented into headings)", nodes[1] is DocumentNode.Table)
        val table = nodes[1] as DocumentNode.Table

        // Ensure headers were NOT turned into DocumentNode.Heading
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals("Only document title should be a heading, no table headers", 1, headings.size)

        // Ensure table has all 23 rows (1 header + 22 data rows) and 6 columns
        assertEquals("Table must retain all 23 rows", 23, table.rows.size)
        assertEquals("Table must have 6 columns", 6, table.rows[0].cells.size)
        assertEquals("Account Code", table.rows[0].cells[0].text)
        assertEquals("Net Balance", table.rows[0].cells[5].text)
        assertTrue("Header cells must be flagged as header", table.rows[0].cells.all { it.isHeader })
        assertTrue("Header cells must be bold", table.rows[0].cells.all { it.isBold })
    }

    @Test
    fun testMultiWordCellWithNormalSpaceDoesNotSplitIntoColumns() {
        val pageWidth = 600f
        val pageHeight = 800f

        // Header: [Item Code] [Product Description] [Price]
        val headerWords = listOf(
            TextWord("Item", 50f, 100f, 25f, 12f, 11f, true),
            TextWord("Code", 80f, 100f, 25f, 12f, 11f, true),
            TextWord("Product", 150f, 100f, 45f, 12f, 11f, true),
            TextWord("Description", 199f, 100f, 70f, 12f, 11f, true),
            TextWord("Price", 350f, 100f, 30f, 12f, 11f, true)
        )
        val headerLine = TextLine(
            words = headerWords,
            text = "Item Code   Product Description   Price",
            x = 50f,
            y = 100f,
            width = 330f,
            height = 12f,
            avgFontSize = 11f,
            isBold = true
        )

        // Row 1: [SKU-101] [Deluxe Office Chair] [$249.99]
        // Standard 4pt word spaces inside cell
        val rowWords = listOf(
            TextWord("SKU-101", 50f, 125f, 45f, 12f, 11f),
            TextWord("Deluxe", 150f, 125f, 40f, 12f, 11f),
            TextWord("Office", 194f, 125f, 35f, 12f, 11f), // gap = 4pt
            TextWord("Chair", 233f, 125f, 30f, 12f, 11f),  // gap = 4pt
            TextWord("$249.99", 350f, 125f, 45f, 12f, 11f)  // column gap = 87pt
        )
        val rowLine = TextLine(
            words = rowWords,
            text = "SKU-101   Deluxe Office Chair   $249.99",
            x = 50f,
            y = 125f,
            width = 345f,
            height = 12f,
            avgFontSize = 11f
        )

        val row2Words = listOf(
            TextWord("SKU-102", 50f, 150f, 45f, 12f, 11f),
            TextWord("Standard", 150f, 150f, 50f, 12f, 11f),
            TextWord("Desk", 204f, 150f, 30f, 12f, 11f), // gap = 4pt
            TextWord("$149.99", 350f, 150f, 45f, 12f, 11f)
        )
        val row2Line = TextLine(
            words = row2Words,
            text = "SKU-102   Standard Desk   $149.99",
            x = 50f,
            y = 150f,
            width = 345f,
            height = 12f,
            avgFontSize = 11f
        )

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = listOf(headerLine, rowLine, row2Line)
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Table)

        val table = nodes[0] as DocumentNode.Table
        assertEquals("Table must have exactly 3 rows", 3, table.rows.size)
        val r1 = table.rows[1].cells
        assertEquals("Table must have exactly 3 columns", 3, r1.size)
        assertEquals("SKU-101", r1[0].text)
        assertEquals("Deluxe Office Chair", r1[1].text)
        assertEquals("$249.99", r1[2].text)
    }

    @Test
    fun testMultiLineWrappedRowConsolidationWithCol0Wrapped() {
        val pageWidth = 600f
        val pageHeight = 800f

        val headerLine = createTabularLine(
            words = listOf(
                Pair("Service Description", 50f),
                Pair("Estimated Hours", 320f),
                Pair("Total Cost", 450f)
            ),
            y = 100f,
            isBold = true
        )

        // Row 1 Baseline 1
        val r1Line1 = createTabularLine(
            words = listOf(
                Pair("Software Architecture & Security Audit", 50f),
                Pair("80 hours", 320f),
                Pair("$12,000", 450f)
            ),
            y = 125f
        )

        // Row 1 Baseline 2 (Wrapped continuation: Both Col 0 and Col 1 wrap, Col 2 is empty)
        val r1Line2 = createTabularLine(
            words = listOf(
                Pair("with Accessibility Verification", 50f),
                Pair("(onsite)", 320f)
            ),
            y = 138f
        )

        // Row 2 Baseline 1 (New row)
        val r2Line = createTabularLine(
            words = listOf(
                Pair("Maintenance Retainer Tier 1", 50f),
                Pair("20 hours", 320f),
                Pair("$3,000", 450f)
            ),
            y = 165f
        )

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = listOf(headerLine, r1Line1, r1Line2, r2Line)
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Table)

        val table = nodes[0] as DocumentNode.Table
        // Row 1 Baseline 2 must be CONSOLIDATED into Row 1, NOT split into a new row!
        assertEquals("Table must have exactly 3 rows (Header + 2 data rows)", 3, table.rows.size)

        val r1Cells = table.rows[1].cells
        assertEquals("Service Description must consolidate both lines",
            "Software Architecture & Security Audit with Accessibility Verification",
            r1Cells[0].text
        )
        assertEquals("Hours must consolidate both lines", "80 hours (onsite)", r1Cells[1].text)
        assertEquals("$12,000", r1Cells[2].text)

        val r2Cells = table.rows[2].cells
        assertEquals("Maintenance Retainer Tier 1", r2Cells[0].text)
        assertEquals("20 hours", r2Cells[1].text)
        assertEquals("$3,000", r2Cells[2].text)
    }

    @Test
    fun testNineRowThreeColumnTablePreservesAllRowsAndParagraphIsNotSwallowed() {
        val pageWidth = 600f
        val pageHeight = 900f
        val lines = mutableListOf<TextLine>()

        // Header: [ID Code] [Department Name] [Budget Allocation]
        lines.add(createTabularLine(
            words = listOf(
                Pair("ID Code", 50f),
                Pair("Department Name", 220f),
                Pair("Budget Allocation", 400f)
            ),
            y = 80f,
            isBold = true
        ))

        // 8 Data Rows (total 9 rows in table)
        for (i in 1..8) {
            val yPos = 80f + (i * 24f)
            val words = mutableListOf<Pair<String, Float>>()
            // Even if some columns are empty, rows must NOT be collapsed
            if (i != 3) words.add(Pair("DEP-00$i", 50f))
            words.add(Pair("Division $i", 220f))
            if (i != 5 && i != 7) words.add(Pair("${'$'}$i,000,000", 400f))

            lines.add(createTabularLine(words = words, y = yPos))
        }

        // Subsequent body paragraph line following the table
        val paragraphLine = createLine(
            text = "The above budgetary table reflects fiscal allocations approved for Q1 through Q4.",
            x = 50f,
            y = 80f + (9 * 24f) + 20f,
            width = 480f,
            height = 12f,
            fontSize = 11f
        )
        lines.add(paragraphLine)

        val pageData = PageSpatialData(
            pageIndex = 0,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = lines
        )

        val nodes = segmenter.segmentPage(pageData, startingReadingOrder = 0)
        assertEquals("Expected exactly 2 nodes (Table followed by Paragraph)", 2, nodes.size)
        assertTrue("Node 0 must be Table", nodes[0] is DocumentNode.Table)
        assertTrue("Node 1 must be Paragraph", nodes[1] is DocumentNode.Paragraph)

        val table = nodes[0] as DocumentNode.Table
        assertEquals("Table must strictly retain all 9 rows", 9, table.rows.size)
        for (r in 0 until 9) {
            assertEquals("Row $r must have 3 columns", 3, table.rows[r].cells.size)
        }

        assertEquals("ID Code", table.rows[0].cells[0].text)
        assertEquals("DEP-001", table.rows[1].cells[0].text)
        assertEquals("Division 1", table.rows[1].cells[1].text)
        assertEquals("${'$'}1,000,000", table.rows[1].cells[2].text)

        val paragraph = nodes[1] as DocumentNode.Paragraph
        assertTrue("Paragraph text must not be empty", paragraph.text.contains("fiscal allocations"))
    }

    @Test
    fun testNegativeNumbersAndRangesDoNotLoseSignOrBecomeBullets() {
        val lines = listOf(
            createLine("-12.5%", x = 50f, y = 100f, width = 60f, height = 12f, fontSize = 11f),
            createLine("-42", x = 50f, y = 140f, width = 30f, height = 12f, fontSize = 11f),
            createLine("-3.1B", x = 50f, y = 180f, width = 45f, height = 12f, fontSize = 11f),
            createLine("-5 to +5", x = 50f, y = 220f, width = 70f, height = 12f, fontSize = 11f),
            createLine("- 5 to +5", x = 50f, y = 260f, width = 75f, height = 12f, fontSize = 11f),
            createLine("- Actual bullet item", x = 50f, y = 300f, width = 180f, height = 12f, fontSize = 11f)
        )

        val nodes = segmenter.segmentPage(PageSpatialData(0, 600f, 800f, lines), startingReadingOrder = 0)
        assertEquals(6, nodes.size)

        assertTrue(nodes[0] is DocumentNode.Paragraph)
        assertEquals("-12.5%", (nodes[0] as DocumentNode.Paragraph).text)

        assertTrue(nodes[1] is DocumentNode.Paragraph)
        assertEquals("-42", (nodes[1] as DocumentNode.Paragraph).text)

        assertTrue(nodes[2] is DocumentNode.Paragraph)
        assertEquals("-3.1B", (nodes[2] as DocumentNode.Paragraph).text)

        assertTrue(nodes[3] is DocumentNode.Paragraph)
        assertEquals("-5 to +5", (nodes[3] as DocumentNode.Paragraph).text)

        assertTrue(nodes[4] is DocumentNode.Paragraph)
        assertEquals("- 5 to +5", (nodes[4] as DocumentNode.Paragraph).text)

        assertTrue(nodes[5] is DocumentNode.ListItem)
        assertEquals("Actual bullet item", (nodes[5] as DocumentNode.ListItem).text)
    }

    @Test
    fun testPlainNumberedBodyLinesNotPromotedToHeadings() {
        val lines = listOf(
            createLine("1. Executive Summary", x = 50f, y = 60f, width = 220f, height = 16f, fontSize = 14f, isBold = true),
            createLine("Please send correspondence to our office:", x = 50f, y = 100f, width = 320f, height = 12f, fontSize = 11f),
            createLine("100 Main Street", x = 50f, y = 130f, width = 120f, height = 12f, fontSize = 11f),
            createLine("2025 Revenue", x = 50f, y = 160f, width = 110f, height = 12f, fontSize = 11f),
            createLine("2.1 Benchmarks", x = 50f, y = 195f, width = 160f, height = 12f, fontSize = 11f, isBold = true)
        )

        val nodes = segmenter.segmentPage(PageSpatialData(0, 600f, 800f, lines), startingReadingOrder = 0)

        val headings = nodes.filterIsInstance<DocumentNode.Heading>().map { it.text }
        assertEquals(listOf("1. Executive Summary", "2.1 Benchmarks"), headings)

        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>().map { it.text }
        assertTrue(paragraphs.any { it.contains("100 Main Street") })
        assertTrue(paragraphs.any { it.contains("2025 Revenue") })
    }

    @Test
    fun testTwoColumnPreservesShortEndingLinesAndGutterStraddlingCells() {
        val pageWidth = 600f
        val lines = listOf(
            createLine("Research Paper Title", x = 50f, y = 50f, width = 500f, height = 22f, fontSize = 18f, isBold = true),
            // Row 1: strong 2-col prose
            createLine("Left column opening sentence of the study.", x = 50f, y = 130f, width = 220f, height = 12f, fontSize = 10f),
            createLine("Right column opening sentence of the study.", x = 330f, y = 130f, width = 220f, height = 12f, fontSize = 10f),
            // Row 2: short paragraph-ending line on left (<25 chars) + long right
            createLine("End.", x = 50f, y = 150f, width = 25f, height = 12f, fontSize = 10f),
            createLine("Right column continues without interruption.", x = 330f, y = 150f, width = 220f, height = 12f, fontSize = 10f),
            // Row 3: slightly gutter-straddling left cell (x=50..315, center=182.5 <= gutter ~300) + right cell
            createLine("Left line slightly crosses the midpoint.", x = 50f, y = 175f, width = 265f, height = 12f, fontSize = 10f),
            createLine("Right column third line stays on right.", x = 330f, y = 175f, width = 220f, height = 12f, fontSize = 10f),
            // Row 4: short line on both sides
            createLine("Done.", x = 50f, y = 200f, width = 30f, height = 12f, fontSize = 10f),
            createLine("Final.", x = 330f, y = 200f, width = 35f, height = 12f, fontSize = 10f)
        )

        val nodes = segmenter.segmentPage(PageSpatialData(0, pageWidth, 800f, lines), startingReadingOrder = 0)

        // Must NOT produce any bogus Table
        assertTrue(nodes.none { it is DocumentNode.Table })
        assertTrue(nodes[0] is DocumentNode.Heading)

        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>()
        val combinedText = paragraphs.joinToString("\n") { it.text }
        assertTrue(combinedText.contains("End."))
        assertTrue(combinedText.contains("Left line slightly crosses the midpoint."))
        assertTrue(combinedText.contains("Done."))
        assertTrue(combinedText.contains("Final."))

        // Verify ALL left column text precedes ALL right column text
        val lastLeftIdx = combinedText.indexOf("Done.")
        val firstRightIdx = combinedText.indexOf("Right column opening")
        assertTrue(
            "All left column lines must be read before right column starts ($lastLeftIdx < $firstRightIdx)",
            lastLeftIdx in 0 until firstRightIdx
        )
    }

    @Test
    fun testBuildTableExpandsNumColsInsteadOfDroppingTrailingCells() {
        val header = createTabularLine(
            words = listOf(
                Pair("Col A", 50f),
                Pair("Col B", 200f),
                Pair("Col C", 350f)
            ),
            y = 100f,
            isBold = true
        )
        // Row 1 omits Col A and shifts cells monotonically: x=200 -> col 1, x=350 -> col 2, x=490 -> col 3 (>= initial numCols 3!)
        val row1 = createTabularLine(
            words = listOf(
                Pair("Val B", 200f),
                Pair("Val C", 350f),
                Pair("Trailing D", 490f)
            ),
            y = 125f
        )

        val nodes = segmenter.segmentPage(
            PageSpatialData(0, 600f, 800f, listOf(header, row1)),
            startingReadingOrder = 0
        )

        assertEquals(1, nodes.size)
        val table = nodes[0] as DocumentNode.Table
        assertEquals(2, table.rows.size)
        assertEquals(4, table.rows[0].cells.size)
        assertEquals(4, table.rows[1].cells.size)
        assertEquals("Val B", table.rows[1].cells[1].text)
        assertEquals("Val C", table.rows[1].cells[2].text)
        assertEquals("Trailing D", table.rows[1].cells[3].text)
    }
}


