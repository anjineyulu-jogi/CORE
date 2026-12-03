package com.core.parser.text

import com.core.model.DocumentNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class TxtAndHtmlParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun testTxtParser_stripsBomsAndIgnoresPunctuationOrNumberOnlyLinesAsHeadings() = runBlocking {
        val parser = TxtDocumentParser()

        val utf8WithBom = ("\uFEFF" + "# Real Heading\n---\n===\n12345\n$1,000.00\nBody line.")
            .toByteArray(StandardCharsets.UTF_8)
        val utf8Nodes = parser.parse(ByteArrayInputStream(utf8WithBom))
        val utf8Headings = utf8Nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(1, utf8Headings.size)
        assertEquals("Real Heading", utf8Headings[0].text)

        val paragraphs = utf8Nodes.filterIsInstance<DocumentNode.Paragraph>().joinToString(" ") { it.text }
        assertTrue(paragraphs.contains("---"))
        assertTrue(paragraphs.contains("12345"))
        assertTrue(paragraphs.contains("$1,000.00"))

        // UTF-16LE BOM
        val leBytes = ByteArrayOutputStream().apply {
            write(0xFF)
            write(0xFE)
            write("# UTF16 Title\nHello UTF16 world.".toByteArray(StandardCharsets.UTF_16LE))
        }.toByteArray()
        val leNodes = parser.parse(ByteArrayInputStream(leBytes))
        assertEquals("UTF16 Title", leNodes.filterIsInstance<DocumentNode.Heading>().single().text)
        assertEquals("Hello UTF16 world.", leNodes.filterIsInstance<DocumentNode.Paragraph>().single().text)
    }

    @Test
    fun testTxtParser_splitsUnbrokenDenseLogAndOpens3_5MbPagedSessionQuickly() = runBlocking {
        val parser = TxtDocumentParser()
        val file = tempFolder.newFile("massive_log.txt")
        val line = "2026-12-02T14:00:00Z INFO WorkerThread-14 Processing batch record payload without blank lines.\n"
        val repeatCount = (3_550_000 / line.length) + 1
        file.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
            repeat(repeatCount) {
                writer.write(line)
            }
        }
        assertTrue("Generated file should be >3.4 MB", file.length() > 3_400_000L)

        val startMs = System.currentTimeMillis()
        val session = parser.openSession(file)
        val page1 = session.loadPage(0)
        val elapsedMs = System.currentTimeMillis() - startMs

        session.use {
            assertTrue("openSession + loadPage(0) should be fast, took ${elapsedMs}ms", elapsedMs < 1_000)
            assertTrue("Should produce multiple virtual pages", it.totalPages > 100)
            val pb = page1.first() as DocumentNode.PageBreak
            assertEquals(0, pb.readingOrder)
            assertEquals(1, pb.pageNumber)
            assertEquals(it.totalPages, pb.totalPages)

            val paragraphs = page1.filterIsInstance<DocumentNode.Paragraph>()
            assertTrue(paragraphs.isNotEmpty())
            assertTrue(paragraphs.all { p -> p.text.length <= 2_000 })

            val lastPage = it.loadPage(it.totalPages - 1)
            assertEquals(it.totalPages, (lastPage.first() as DocumentNode.PageBreak).pageNumber)
        }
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
        assertFalse(listItems[0].isOrdered)

        val tables = nodes.filterIsInstance<DocumentNode.Table>()
        assertEquals(1, tables.size)
        assertEquals(3, tables[0].rows.size)
        assertEquals("Metric", tables[0].rows[0].cells[0].text)
        assertEquals("4.5:1", tables[0].rows[1].cells[1].text)

        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertTrue(pageBreaks.size >= 2)
    }

    @Test
    fun testHtmlParser_handlesOrderedListsEntitiesLinksImagesAndNestedTables() = runBlocking {
        val html = """
            <html>
            <head><style>.x { color: red; }</style><script>var a = "<p>fake</p>";</script></head>
            <body>
                <!-- Ignored comment -->
                <p>Read the <a href="https://example.com/docs?a=1&amp;b=2">accessibility guide</a> &mdash; &#8364;10 &#x2605;!</p>
                <a href="https://example.com/home">Standalone Home Link</a>
                <img src="logo.png" alt="CORE Logo"/>
                <ol start="3">
                    <li>Third item</li>
                    <li>Fourth item</li>
                </ol>
                <table>
                    <tr><th colspan="2">Summary</th></tr>
                    <tr>
                        <td rowspan="2">Outer<table><tr><td>Inner A</td></tr></table></td>
                        <td>Value</td>
                    </tr>
                </table>
            </body>
            </html>
        """.trimIndent()

        val parser = HtmlDocumentParser()
        val nodes = parser.parse(ByteArrayInputStream(html.toByteArray(StandardCharsets.UTF_8)))

        val para = nodes.filterIsInstance<DocumentNode.Paragraph>().single()
        assertEquals("Read the accessibility guide \u2014 \u20AC10 \u2605!", para.text)
        assertEquals(1, para.links.size)
        val link = para.links[0]
        assertEquals("accessibility guide", para.text.substring(link.start, link.end))
        assertEquals("https://example.com/docs?a=1&b=2", link.url)

        val standaloneLink = nodes.filterIsInstance<DocumentNode.Link>().single()
        assertEquals("Standalone Home Link", standaloneLink.text)
        assertEquals("https://example.com/home", standaloneLink.url)

        val img = nodes.filterIsInstance<DocumentNode.Image>().single()
        assertEquals("CORE Logo", img.contentDescription)

        val listItems = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(2, listItems.size)
        assertTrue(listItems[0].isOrdered)
        assertEquals(3, listItems[0].itemIndex)
        assertEquals(4, listItems[1].itemIndex)

        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(2, table.rows.size)
        assertEquals(2, table.rows[0].cells[0].colSpan)
        assertEquals(2, table.rows[1].cells[0].rowSpan)
        assertTrue(table.rows[1].cells[0].text.contains("Outer"))
        assertTrue(table.rows[1].cells[0].text.contains("Inner A"))
    }

    @Test
    fun testHtmlParser_streamsAndPages3_5MbFileFastAndSupportsCancellation() = runBlocking {
        val parser = HtmlDocumentParser()
        val file = tempFolder.newFile("massive_doc.html")
        val block = "<p>Linear streaming HTML paragraph with entity &amp; <a href=\"https://example.org\">link</a> inside.</p>\n"
        val repeatCount = (3_500_000 / block.length) + 1
        file.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
            writer.write("<html><body>\n<h1>Massive HTML</h1>\n")
            repeat(repeatCount) {
                writer.write(block)
            }
            writer.write("</body></html>")
        }
        assertTrue("Generated HTML should be >3.4 MB", file.length() > 3_400_000L)

        val startMs = System.currentTimeMillis()
        val session = parser.openSession(file)
        val page0 = session.loadPage(0)
        val elapsedMs = System.currentTimeMillis() - startMs

        session.use {
            assertTrue("openSession + loadPage(0) should finish fast, took ${elapsedMs}ms", elapsedMs < 1_500)
            assertTrue(it.totalPages > 100)
            assertEquals(1, (page0.first() as DocumentNode.PageBreak).pageNumber)
            assertEquals("Massive HTML", page0.filterIsInstance<DocumentNode.Heading>().first().text)
        }

        // Verify cooperative cancellation stops parse() promptly without hanging
        var caughtCancel = false
        val job = launch(Dispatchers.Default) {
            try {
                file.inputStream().use { parser.parse(it) }
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }
        yield()
        val cancelStart = System.currentTimeMillis()
        job.cancelAndJoin()
        val cancelElapsed = System.currentTimeMillis() - cancelStart
        assertTrue("Cancellation should return promptly (<500ms), took ${cancelElapsed}ms", cancelElapsed < 500)
        assertTrue("Job should have cancelled cleanly", caughtCancel || job.isCancelled)
    }
}
