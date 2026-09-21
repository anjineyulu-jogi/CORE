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
}
