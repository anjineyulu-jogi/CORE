package com.core.parser.text

import com.core.model.DocumentNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class TxtAndHtmlParserTest {

    @Test
    fun testTxtParser_parsesHeadingsListsAndParagraphs() = runBlocking {
        val txtContent = """
            # Document Overview
            This is the first introductory paragraph in the plain text document.
            
            ## Key Points
            - Point A: First item
            - Point B: Second item
            
            1. Numbered Item One
            2. Numbered Item Two
            
            SECTION CONCLUSION
            The document concludes with a final note.
        """.trimIndent()

        val parser = TxtDocumentParser()
        val nodes = parser.parse(ByteArrayInputStream(txtContent.toByteArray(StandardCharsets.UTF_8)))

        assertTrue("Should have page break", nodes.any { it is DocumentNode.PageBreak })
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(3, headings.size)
        assertEquals("Document Overview", headings[0].text)
        assertEquals(1, headings[0].level)
        assertEquals("Key Points", headings[1].text)
        assertEquals(2, headings[1].level)
        assertEquals("SECTION CONCLUSION", headings[2].text)

        val listItems = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(4, listItems.size)
        assertEquals("Point A: First item", listItems[0].text)
        assertEquals("Point B: Second item", listItems[1].text)
        assertEquals("Numbered Item One", listItems[2].text)
        assertTrue(listItems[2].isOrdered)

        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>()
        assertEquals(2, paragraphs.size)
    }

    @Test
    fun testHtmlParser_parsesStructureAndTable() = runBlocking {
        val htmlContent = """
            <!DOCTYPE html>
            <html>
            <head><title>Test Page</title></head>
            <body>
                <h1>Accessible Web Content</h1>
                <p>This is a paragraph explaining accessibility.</p>
                <ul>
                    <li>First consideration</li>
                    <li>Second consideration</li>
                </ul>
                <hr/>
                <h2>Table of Metrics</h2>
                <table>
                    <tr><th>Metric</th><th>Target</th></tr>
                    <tr><td>Contrast</td><td>4.5:1</td></tr>
                    <tr><td>Touch Target</td><td>48dp</td></tr>
                </table>
            </body>
            </html>
        """.trimIndent()

        val parser = HtmlDocumentParser()
        val nodes = parser.parse(ByteArrayInputStream(htmlContent.toByteArray(StandardCharsets.UTF_8)))

        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(2, headings.size)
        assertEquals("Accessible Web Content", headings[0].text)
        assertEquals(1, headings[0].level)
        assertEquals("Table of Metrics", headings[1].text)
        assertEquals(2, headings[1].level)

        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>()
        assertEquals(1, paragraphs.size)
        assertEquals("This is a paragraph explaining accessibility.", paragraphs[0].text)

        val listItems = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(2, listItems.size)
        assertEquals("First consideration", listItems[0].text)

        val tables = nodes.filterIsInstance<DocumentNode.Table>()
        assertEquals(1, tables.size)
        assertEquals(3, tables[0].rows.size)
        assertEquals("Metric", tables[0].rows[0].cells[0].text)
        assertEquals("4.5:1", tables[0].rows[1].cells[1].text)

        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertTrue(pageBreaks.size >= 2)
    }
}
