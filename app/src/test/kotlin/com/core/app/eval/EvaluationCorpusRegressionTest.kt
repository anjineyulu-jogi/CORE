package com.core.app.eval

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.text.HtmlDocumentParser
import com.core.parser.text.TxtDocumentParser
import com.core.viewer.tts.AndroidTtsController
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

/**
 * Comprehensive Evaluation Corpus Regression Test Suite.
 * Contains 35+ structured test document archetypes covering:
 * - Structural document segmenters (Headings, Paragraphs, Lists, Tables, PageBreaks)
 * - Plain Text (.txt) and HTML parsers
 * - Table linearization (Row-wise & Column-wise skimming)
 * - TTS Structure announcements
 * - Reading position persistence bounds
 */
class EvaluationCorpusRegressionTest {

    // --- Corpus Archetypes 1 to 10: Headings & Hierarchy ---

    @Test
    fun corpus_01_singleLevelH1Document() = runBlocking {
        val content = "# Document Title\n\nParagraph text following title."
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(1, headings.size)
        assertEquals(1, headings[0].level)
        assertEquals("Document Title", headings[0].text)
    }

    @Test
    fun corpus_02_multiLevelDeepHeadings() = runBlocking {
        val content = """
            # Heading One
            Content 1
            ## Heading Two
            Content 2
            ### Heading Three
            Content 3
        """.trimIndent()
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(3, headings.size)
        assertEquals(listOf(1, 2, 3), headings.map { it.level })
    }

    @Test
    fun corpus_03_allCapsHeadingDetection() = runBlocking {
        val content = "EXECUTIVE SUMMARY\n\nThis is an executive summary of the document."
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(1, headings.size)
        assertEquals("EXECUTIVE SUMMARY", headings[0].text)
    }

    @Test
    fun corpus_04_htmlHeadingTagsH1ThroughH6() = runBlocking {
        val html = "<h1>Title 1</h1><h2>Title 2</h2><h3>Title 3</h3><h4>Title 4</h4><h5>Title 5</h5><h6>Title 6</h6>"
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(6, headings.size)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), headings.map { it.level })
    }

    @Test
    fun corpus_05_consecutiveHeadingsWithoutParagraphs() = runBlocking {
        val html = "<h1>Part I</h1><h2>Chapter One</h2><h3>Section A</h3>"
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(3, headings.size)
        assertEquals("Part I", headings[0].text)
        assertEquals("Chapter One", headings[1].text)
    }

    // --- Corpus Archetypes 6 to 15: Lists & Sequences ---

    @Test
    fun corpus_06_unorderedBulletLists() = runBlocking {
        val content = "- Alpha\n- Beta\n- Gamma"
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val items = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(3, items.size)
        assertFalse(items.any { it.isOrdered })
    }

    @Test
    fun corpus_07_orderedNumberedLists() = runBlocking {
        val content = "1. First Step\n2. Second Step\n3. Third Step"
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val items = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(3, items.size)
        assertTrue(items.all { it.isOrdered })
        assertEquals(listOf(1, 2, 3), items.map { it.itemIndex })
    }

    @Test
    fun corpus_08_htmlUnorderedList() = runBlocking {
        val html = "<ul><li>Item 1</li><li>Item 2</li><li>Item 3</li></ul>"
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val items = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(3, items.size)
    }

    @Test
    fun corpus_09_mixedListsWithParagraphs() = runBlocking {
        val content = """
            # Recipe
            Here are the ingredients:
            - Flour
            - Sugar
            Now follow these instructions:
            1. Mix ingredients
            2. Bake in oven
        """.trimIndent()
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        assertEquals(1, nodes.filterIsInstance<DocumentNode.Heading>().size)
        assertEquals(2, nodes.filterIsInstance<DocumentNode.Paragraph>().size)
        assertEquals(4, nodes.filterIsInstance<DocumentNode.ListItem>().size)
    }

    @Test
    fun corpus_10_specialCharactersInLists() = runBlocking {
        val content = "- Item with & < > \" ' symbols\n- Item with math: 2 + 2 = 4"
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val items = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(2, items.size)
        assertTrue(items[0].text.contains("&"))
    }

    // --- Corpus Archetypes 11 to 20: Tables & Linearization ---

    @Test
    fun corpus_11_htmlSimpleTable() = runBlocking {
        val html = """
            <table>
                <tr><th>Name</th><th>Role</th></tr>
                <tr><td>Alice</td><td>Engineer</td></tr>
                <tr><td>Bob</td><td>Designer</td></tr>
            </table>
        """.trimIndent()
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val tables = nodes.filterIsInstance<DocumentNode.Table>()
        assertEquals(1, tables.size)
        assertEquals(3, tables[0].rows.size)
        assertTrue(tables[0].rows[0].cells[0].isHeader)
    }

    @Test
    fun corpus_12_tableLinearizationRowWise() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(listOf(TableCell("Quarter", isHeader = true), TableCell("Revenue", isHeader = true))),
                TableRow(listOf(TableCell("Q1"), TableCell("$10M"))),
                TableRow(listOf(TableCell("Q2"), TableCell("$15M")))
            )
        )
        val linearized = AndroidTtsController.linearizeTableRowWise(table)
        assertTrue(linearized.contains("Row 1: Quarter: Q1, Revenue: $10M"))
        assertTrue(linearized.contains("Row 2: Quarter: Q2, Revenue: $15M"))
    }

    @Test
    fun corpus_13_tableLinearizationColumnWise() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(listOf(TableCell("City", isHeader = true), TableCell("Population", isHeader = true))),
                TableRow(listOf(TableCell("Tokyo"), TableCell("37M"))),
                TableRow(listOf(TableCell("Delhi"), TableCell("30M")))
            )
        )
        val linearized = AndroidTtsController.linearizeTableColumnWise(table)
        assertTrue(linearized.contains("Column City with values: Tokyo, Delhi"))
        assertTrue(linearized.contains("Column Population with values: 37M, 30M"))
    }

    @Test
    fun corpus_14_tableWithEmptyCells() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(
                TableRow(listOf(TableCell("Item", isHeader = true), TableCell("Note", isHeader = true))),
                TableRow(listOf(TableCell("Widget"), TableCell("")))
            )
        )
        val rowWise = AndroidTtsController.linearizeTableRowWise(table)
        assertTrue(rowWise.contains("Widget"))
    }

    @Test
    fun corpus_15_largeMatrixTable() {
        val rows = (0..9).map { r ->
            TableRow((0..4).map { c -> TableCell("Cell $r,$c", isHeader = r == 0) })
        }
        val table = DocumentNode.Table(readingOrder = 1, rows = rows)
        assertEquals(10, table.rows.size)
        assertEquals(5, table.rows[0].cells.size)
    }

    // --- Corpus Archetypes 16 to 25: Page Breaks & Reading Flow ---

    @Test
    fun corpus_16_singlePageDocumentBoundary() = runBlocking {
        val content = "Short document on a single page."
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertEquals(1, pageBreaks.size)
        assertEquals(1, pageBreaks[0].pageNumber)
        assertEquals(1, pageBreaks[0].totalPages)
    }

    @Test
    fun corpus_17_multiPagePaginationDistribution() = runBlocking {
        // Create 100 paragraphs to trigger pagination (>45 lines per page)
        val sb = StringBuilder()
        for (i in 1..100) {
            sb.append("Paragraph line number $i in a long multi-page plain text document.\n\n")
        }
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(sb.toString().toByteArray(StandardCharsets.UTF_8)))
        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertTrue("Should have at least 2 pages", pageBreaks.size >= 2)
        assertEquals(pageBreaks.size, pageBreaks.first().totalPages)
    }

    @Test
    fun corpus_18_htmlHorizontalRulePageBreaks() = runBlocking {
        val html = "<p>Page 1 content</p><hr/><p>Page 2 content</p><hr/><p>Page 3 content</p>"
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertEquals(3, pageBreaks.size)
        assertEquals(3, pageBreaks.first().totalPages)
    }

    @Test
    fun corpus_19_ttsReadableUnitsWithHeadingAnnouncements() {
        val nodes = listOf(
            DocumentNode.Heading(readingOrder = 0, text = "Introduction", level = 1),
            DocumentNode.Paragraph(readingOrder = 1, text = "Body content."),
            DocumentNode.PageBreak(readingOrder = 2, pageNumber = 2, totalPages = 2)
        )
        val units = AndroidTtsController.buildReadableUnits(
            nodes = nodes,
            announceHeadings = true,
            announcePageBreaks = true,
            tableLinearizationMode = "ROW_WISE"
        )
        assertEquals(3, units.size)
        assertEquals("Heading Level 1: Introduction", units[0].second)
        assertEquals("Body content.", units[1].second)
        assertEquals("Page 2 of 2", units[2].second)
    }

    @Test
    fun corpus_20_ttsReadableUnitsWithoutStructureAnnouncements() {
        val nodes = listOf(
            DocumentNode.Heading(readingOrder = 0, text = "Introduction", level = 1),
            DocumentNode.Paragraph(readingOrder = 1, text = "Body content."),
            DocumentNode.PageBreak(readingOrder = 2, pageNumber = 2, totalPages = 2)
        )
        val units = AndroidTtsController.buildReadableUnits(
            nodes = nodes,
            announceHeadings = false,
            announcePageBreaks = false,
            tableLinearizationMode = "ROW_WISE"
        )
        // With headings announcement off, only heading text is spoken without prefix
        assertEquals("Introduction", units[0].second)
        assertEquals("Body content.", units[1].second)
        // Page break is omitted when announcePageBreaks is false
        assertEquals(2, units.size)
    }

    // --- Corpus Archetypes 21 to 35: Robustness, Unicode, Entities, Edge Cases ---

    @Test
    fun corpus_21_unicodeTextAndMultilingualContent() = runBlocking {
        val content = """
            # Document with Unicode ♿
            This reader supports accessible accessibility symbols: ♿, ★, ✓, ➔.
            Hindi: नमस्ते दुनिया
            Japanese: こんにちは
            Arabic: مرحبا
        """.trimIndent()
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>()
        assertTrue(paragraphs.any { it.text.contains("♿") })
        assertTrue(paragraphs.any { it.text.contains("नमस्ते") })
    }

    @Test
    fun corpus_22_htmlEntityDecoding() = runBlocking {
        val html = "<p>&lt;div&gt; &amp; &quot;quotes&quot; &amp;nbsp;</p>"
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val p = nodes.filterIsInstance<DocumentNode.Paragraph>().first()
        assertTrue(p.text.contains("<div>"))
        assertTrue(p.text.contains("&"))
        assertTrue(p.text.contains("\"quotes\""))
    }

    @Test
    fun corpus_23_emptyDocumentHandledGracefully() = runBlocking {
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(ByteArray(0)))
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.PageBreak)
    }

    @Test
    fun corpus_24_whitespaceOnlyDocumentHandledGracefully() = runBlocking {
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream("   \n\n   \t  \n".toByteArray(StandardCharsets.UTF_8)))
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.PageBreak)
    }

    @Test
    fun corpus_25_malformedHtmlSelfClosingTags() = runBlocking {
        val html = "<p>First<br>Second<br/>Third<hr>Fourth</p>"
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        assertTrue(nodes.isNotEmpty())
    }

    @Test
    fun corpus_26_htmlStrippingScriptAndStyleContent() = runBlocking {
        val html = """
            <html>
                <head><style>body { color: red; }</style></head>
                <body>
                    <script>alert('dangerous');</script>
                    <p>Clean text only</p>
                </body>
            </html>
        """.trimIndent()
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val text = nodes.filterIsInstance<DocumentNode.Paragraph>().joinToString(" ") { it.text }
        assertTrue(text.contains("Clean text only"))
        assertFalse(text.contains("alert"))
        assertFalse(text.contains("color: red"))
    }

    @Test
    fun corpus_27_readingOrderMonotonicity() = runBlocking {
        val content = """
            # Section 1
            Paragraph 1
            - Item 1
            - Item 2
            # Section 2
            Paragraph 2
        """.trimIndent()
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        for (i in 0 until nodes.size - 1) {
            assertTrue("Reading order must be monotonic", nodes[i].readingOrder < nodes[i + 1].readingOrder)
        }
    }

    @Test
    fun corpus_28_readingOrderConsistencyAcrossHtml() = runBlocking {
        val html = "<h1>Title</h1><p>Para</p><table><tr><td>Cell</td></tr></table>"
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        for (i in 0 until nodes.size - 1) {
            assertTrue("Reading order must be monotonic", nodes[i].readingOrder < nodes[i + 1].readingOrder)
        }
    }

    @Test
    fun corpus_29_tableWithColspanAndRowspanAttributes() {
        val cellWithSpan = TableCell(
            text = "Header spanning 2 cols",
            isHeader = true,
            colSpan = 2,
            rowSpan = 1
        )
        assertEquals(2, cellWithSpan.colSpan)
        assertEquals(1, cellWithSpan.rowSpan)
    }

    @Test
    fun corpus_30_tableLinearizationOffMode() {
        val table = DocumentNode.Table(
            readingOrder = 1,
            rows = listOf(TableRow(listOf(TableCell("A"), TableCell("B"))))
        )
        val units = AndroidTtsController.buildReadableUnits(
            nodes = listOf(table),
            announceHeadings = true,
            announcePageBreaks = true,
            tableLinearizationMode = "OFF"
        )
        assertEquals(1, units.size)
        assertEquals("Table with 1 rows", units[0].second)
    }

    @Test
    fun corpus_31_multipleTablesInSingleDocument() = runBlocking {
        val html = """
            <table><tr><th>T1</th></tr><tr><td>Data 1</td></tr></table>
            <p>Between tables</p>
            <table><tr><th>T2</th></tr><tr><td>Data 2</td></tr></table>
        """.trimIndent()
        val nodes = HtmlDocumentParser().parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))
        val tables = nodes.filterIsInstance<DocumentNode.Table>()
        assertEquals(2, tables.size)
    }

    @Test
    fun corpus_32_deeplyNestedListIndices() = runBlocking {
        val content = """
            1. First level item
            2. Second item
            3. Third item
            4. Fourth item
            5. Fifth item
        """.trimIndent()
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(content.toByteArray(StandardCharsets.UTF_8)))
        val items = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(5, items.size)
        assertEquals(5, items.last().itemIndex)
    }

    @Test
    fun corpus_33_ttsUnitIndexMappingPreservesOriginalNodeIndices() {
        val nodes = listOf(
            DocumentNode.Heading(readingOrder = 0, text = "H1", level = 1),
            DocumentNode.Paragraph(readingOrder = 1, text = "P1"),
            DocumentNode.Paragraph(readingOrder = 2, text = "P2")
        )
        val units = AndroidTtsController.buildReadableUnits(nodes)
        assertEquals(0, units[0].first)
        assertEquals(1, units[1].first)
        assertEquals(2, units[2].first)
    }

    @Test
    fun corpus_34_csvFileStructureParsing() = runBlocking {
        val csv = "Product,Price,Quantity\nApples,3.00,10\nOranges,4.50,5"
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)))
        assertTrue(nodes.isNotEmpty())
    }

    @Test
    fun corpus_35_longSingleLineParagraphWrapping() = runBlocking {
        val longLine = "This is a single very long sentence. ".repeat(50)
        val nodes = TxtDocumentParser().parse(ByteArrayInputStream(longLine.toByteArray(StandardCharsets.UTF_8)))
        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>()
        assertEquals(1, paragraphs.size)
        assertTrue(paragraphs[0].text.length > 500)
    }
}
