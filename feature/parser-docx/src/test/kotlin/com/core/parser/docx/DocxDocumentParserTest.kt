package com.core.parser.docx

import com.core.model.DocumentNode
import com.core.model.SpanType
import com.core.model.TableSpeech
import com.core.model.TextAlignment
import com.core.parser.api.ParserException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocxDocumentParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val parser = DocxDocumentParser()

    private fun buildDocxBytes(entries: Map<String, ByteArray>): ByteArray {
        return ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                for ((name, data) in entries) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(data)
                    zos.closeEntry()
                }
            }
            baos.toByteArray()
        }
    }

    private fun buildDocxFile(name: String, entries: Map<String, ByteArray>): File {
        val file = tempFolder.newFile(name)
        file.writeBytes(buildDocxBytes(entries))
        return file
    }

    @Test
    fun `supports docx mime type`() {
        assertTrue(parser.canParse("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertTrue(parser.canParse("application/msword"))
        assertTrue(parser.canParse("sample.docx"))
    }

    @Test
    fun `parses docx xml with headings, paragraphs, and tables`() = runBlocking {
        val sampleXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p>
                        <w:pPr>
                            <w:pStyle w:val="Heading1"/>
                        </w:pPr>
                        <w:r><w:t>Executive Summary</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:r><w:t>This is the first paragraph describing CORE architecture.</w:t></w:r>
                    </w:p>
                    <w:tbl>
                        <w:tr>
                            <w:tc><w:p><w:r><w:t>Column A</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Column B</w:t></w:r></w:p></w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc><w:p><w:r><w:t>Val 1</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Val 2</w:t></w:r></w:p></w:tc>
                        </w:tr>
                    </w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to sampleXml.toByteArray(Charsets.UTF_8)))
        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(3, nodes.size)

        val heading = nodes[0] as DocumentNode.Heading
        assertEquals("Executive Summary", heading.text)
        assertEquals(1, heading.level)

        val paragraph = nodes[1] as DocumentNode.Paragraph
        assertEquals("This is the first paragraph describing CORE architecture.", paragraph.text)

        val table = nodes[2] as DocumentNode.Table
        assertEquals(2, table.rows.size)
        assertEquals(2, table.rows[0].cells.size)
        assertTrue(table.rows[0].cells[0].isHeader)
        assertEquals("Column A", table.rows[0].cells[0].text)
        assertEquals("Val 1", table.rows[1].cells[0].text)
    }

    @Test
    fun `parses list items and inline styled spans from docx`() = runBlocking {
        val sampleXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p>
                        <w:pPr>
                            <w:numPr>
                                <w:ilvl w:val="0"/>
                                <w:numId w:val="1"/>
                            </w:numPr>
                        </w:pPr>
                        <w:r><w:t>First bullet point</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:r>
                            <w:rPr><w:b/></w:rPr>
                            <w:t>Bold Text </w:t>
                        </w:r>
                        <w:r>
                            <w:rPr><w:i/></w:rPr>
                            <w:t>Italic Text</w:t>
                        </w:r>
                    </w:p>
                    <w:tbl>
                        <w:tr>
                            <w:tc>
                                <w:tcPr>
                                    <w:gridSpan w:val="2"/>
                                </w:tcPr>
                                <w:p><w:r><w:t>Merged Span Cell</w:t></w:r></w:p>
                            </w:tc>
                        </w:tr>
                    </w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to sampleXml.toByteArray(Charsets.UTF_8)))
        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(3, nodes.size)

        val listItem = nodes[0] as DocumentNode.ListItem
        assertEquals("First bullet point", listItem.text)
        assertFalse(listItem.isOrdered)

        val paragraph = nodes[1] as DocumentNode.Paragraph
        assertEquals("Bold Text Italic Text", paragraph.text)
        assertEquals(2, paragraph.spans.size)
        assertEquals(SpanType.BOLD, paragraph.spans[0].type)
        assertEquals(SpanType.ITALIC, paragraph.spans[1].type)

        val table = nodes[2] as DocumentNode.Table
        assertEquals(2, table.rows[0].cells[0].colSpan)
        assertEquals("Merged Span Cell", table.rows[0].cells[0].text)
    }

    @Test
    fun `nested tables do not bleed into parent cell and sdt content controls are unwrapped`() = runBlocking {
        val sampleXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:tbl>
                        <w:sdt>
                            <w:sdtContent>
                                <w:tr>
                                    <w:tc>
                                        <w:p><w:r><w:t>Parent Cell Text</w:t></w:r></w:p>
                                        <w:tbl>
                                            <w:tr>
                                                <w:tc><w:p><w:r><w:t>Nested Table Should Not Bleed</w:t></w:r></w:p></w:tc>
                                            </w:tr>
                                        </w:tbl>
                                    </w:tc>
                                    <w:tc>
                                        <w:sdt>
                                            <w:sdtContent>
                                                <w:p><w:r><w:t>Sdt Enclosed Cell Text</w:t></w:r></w:p>
                                            </w:sdtContent>
                                        </w:sdt>
                                    </w:tc>
                                </w:tr>
                            </w:sdtContent>
                        </w:sdt>
                    </w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to sampleXml.toByteArray(Charsets.UTF_8)))
        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(1, nodes.size)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(1, table.rows.size)
        assertEquals(2, table.rows[0].cells.size)

        val cell1 = table.rows[0].cells[0]
        assertEquals("Parent Cell Text", cell1.text)
        assertFalse(cell1.text.contains("Nested Table Should Not Bleed"))

        val cell2 = table.rows[0].cells[1]
        assertEquals("Sdt Enclosed Cell Text", cell2.text)
    }

    @Test
    fun `parses table alignment, font styling, and preserves distinct rows for vMerge`() = runBlocking {
        val sampleXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p>
                        <w:pPr>
                            <w:jc w:val="center"/>
                        </w:pPr>
                        <w:r>
                            <w:rPr>
                                <w:b/>
                                <w:sz w:val="32"/>
                            </w:rPr>
                            <w:t>Centered Document Title</w:t>
                        </w:r>
                    </w:p>
                    <w:tbl>
                        <w:tr>
                            <w:tc>
                                <w:p>
                                    <w:pPr><w:jc w:val="left"/></w:pPr>
                                    <w:r><w:rPr><w:b/></w:rPr><w:t>Header 1</w:t></w:r>
                                </w:p>
                            </w:tc>
                            <w:tc>
                                <w:p>
                                    <w:pPr><w:jc w:val="right"/></w:pPr>
                                    <w:r><w:rPr><w:b/></w:rPr><w:t>Amount</w:t></w:r>
                                </w:p>
                            </w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc>
                                <w:p><w:r><w:t>Product A line 1</w:t></w:r></w:p>
                            </w:tc>
                            <w:tc>
                                <w:tcPr><w:vMerge w:val="restart"/></w:tcPr>
                                <w:p>
                                    <w:pPr><w:jc w:val="right"/></w:pPr>
                                    <w:r><w:t>${'$'}100.00</w:t></w:r>
                                </w:p>
                            </w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc>
                                <w:p><w:r><w:t>Product A line 2</w:t></w:r></w:p>
                            </w:tc>
                            <w:tc>
                                <w:tcPr><w:vMerge/></w:tcPr>
                                <w:p><w:r><w:t></w:t></w:r></w:p>
                            </w:tc>
                        </w:tr>
                    </w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to sampleXml.toByteArray(Charsets.UTF_8)))
        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(2, nodes.size)

        val p = nodes[0] as DocumentNode.Paragraph
        assertEquals(TextAlignment.CENTER, p.alignment)
        assertEquals(16f, p.fontSize ?: 0f, 0.1f)
        assertTrue(p.isBold)

        val table = nodes[1] as DocumentNode.Table
        assertEquals(3, table.rows.size)
        assertEquals("Product A line 1", table.rows[1].cells[0].text)
        assertEquals("${'$'}100.00", table.rows[1].cells[1].text)
        assertEquals(2, table.rows[1].cells[1].rowSpan)
        assertEquals(TextAlignment.RIGHT, table.rows[1].cells[1].alignment)
        assertEquals("Product A line 2", table.rows[2].cells[0].text)
        assertEquals("", table.rows[2].cells[1].text)
    }

    @Test
    fun `three by four vMerge table remains 3 rows by 4 columns with accurate rowSpan and colSpan`() = runBlocking {
        val sampleXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:tbl>
                        <w:tr>
                            <w:tc><w:p><w:r><w:t>Category</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Item</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Qty</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Status</w:t></w:r></w:p></w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc>
                                <w:tcPr><w:vMerge w:val="restart"/></w:tcPr>
                                <w:p><w:r><w:t>Hardware</w:t></w:r></w:p>
                            </w:tc>
                            <w:tc><w:p><w:r><w:t>Laptop</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>5</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Shipped</w:t></w:r></w:p></w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc>
                                <w:tcPr><w:vMerge/></w:tcPr>
                                <w:p/>
                            </w:tc>
                            <w:tc><w:p><w:r><w:t>Monitor</w:t></w:r></w:p></w:tc>
                            <w:tc>
                                <w:tcPr><w:gridSpan w:val="2"/></w:tcPr>
                                <w:p><w:r><w:t>2 Pending Delivery</w:t></w:r></w:p>
                            </w:tc>
                        </w:tr>
                    </w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to sampleXml.toByteArray(Charsets.UTF_8)))
        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(1, nodes.size)

        val table = nodes[0] as DocumentNode.Table
        assertEquals("3x4 table must stay strictly 3 rows", 3, table.rows.size)
        assertEquals(4, TableSpeech.columnCount(table))
        assertEquals(4, table.rows[0].cells.size)
        assertEquals(4, table.rows[1].cells.size)
        assertEquals(3, table.rows[2].cells.size) // 1 + 1 + colSpan(2) = 4 columns

        assertEquals("Hardware", table.rows[1].cells[0].text)
        assertEquals(2, table.rows[1].cells[0].rowSpan)
        assertEquals("Laptop", table.rows[1].cells[1].text)
        assertEquals("Monitor", table.rows[2].cells[1].text)
        assertEquals("2 Pending Delivery", table.rows[2].cells[2].text)
        assertEquals(2, table.rows[2].cells[2].colSpan)
        assertEquals("Monitor", TableSpeech.cellCovering(table.rows[2], 1)?.text)
        assertEquals("2 Pending Delivery", TableSpeech.cellCovering(table.rows[2], 3)?.text)
    }

    @Test
    fun `nine row three column table preserves all rows and columns without mixing`() = runBlocking {
        val rowsBuilder = StringBuilder()
        rowsBuilder.append("""
            <w:tr>
                <w:tc><w:p><w:r><w:t>Header 1</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>Header 2</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>Header 3</w:t></w:r></w:p></w:tc>
            </w:tr>
        """.trimIndent())

        for (i in 1..8) {
            val c1 = if (i == 3) "" else "Row $i Col 1"
            val c2 = if (i == 5) "" else "Row $i Col 2"
            val c3 = if (i == 2 || i == 7) "" else "Row $i Col 3"
            rowsBuilder.append("""
                <w:tr>
                    <w:tc><w:p><w:r><w:t>$c1</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>$c2</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>$c3</w:t></w:r></w:p></w:tc>
                </w:tr>
            """.trimIndent())
        }

        val sampleXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:tbl>$rowsBuilder</w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to sampleXml.toByteArray(Charsets.UTF_8)))
        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(1, nodes.size)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(9, table.rows.size)
        for (r in 0 until 9) {
            assertEquals(3, table.rows[r].cells.size)
        }
        assertEquals("Header 1", table.rows[0].cells[0].text)
        assertEquals("Row 1 Col 1", table.rows[1].cells[0].text)
        assertEquals("", table.rows[2].cells[2].text)
        assertEquals("", table.rows[3].cells[0].text)
        assertEquals("Row 3 Col 2", table.rows[3].cells[1].text)
        assertEquals("Row 8 Col 3", table.rows[8].cells[2].text)
    }

    @Test
    fun `mid-sentence hyperlink preserves full paragraph text and InlineLink while standalone link emits Link`() = runBlocking {
        val relsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://core.example.org/guide" TargetMode="External"/>
                <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://core.example.org/home" TargetMode="External"/>
            </Relationships>
        """.trimIndent()

        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                <w:body>
                    <w:p>
                        <w:r><w:t>Read the </w:t></w:r>
                        <w:hyperlink r:id="rId1">
                            <w:r>
                                <w:rPr><w:u w:val="single"/></w:rPr>
                                <w:t>accessibility guide</w:t>
                            </w:r>
                        </w:hyperlink>
                        <w:r><w:t> before continuing.</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:hyperlink r:id="rId2">
                            <w:r><w:t>Visit Home Page</w:t></w:r>
                        </w:hyperlink>
                    </w:p>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(
            mapOf(
                "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                "word/document.xml" to docXml.toByteArray(Charsets.UTF_8)
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(2, nodes.size)

        val para = nodes[0] as DocumentNode.Paragraph
        assertEquals("Read the accessibility guide before continuing.", para.text)
        assertEquals(1, para.links.size)
        val inlineLink = para.links[0]
        assertEquals("accessibility guide", para.text.substring(inlineLink.start, inlineLink.end))
        assertEquals("https://core.example.org/guide", inlineLink.url)
        assertEquals(1, para.spans.size)
        assertEquals(SpanType.UNDERLINE, para.spans[0].type)

        val standalone = nodes[1] as DocumentNode.Link
        assertEquals("Visit Home Page", standalone.text)
        assertEquals("https://core.example.org/home", standalone.url)
    }

    @Test
    fun `paragraph containing both text and drawing emits both Paragraph and Image in reading order`() = runBlocking {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val relsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rIdImg1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/diagram.png"/>
            </Relationships>
        """.trimIndent()

        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                <w:body>
                    <w:p>
                        <w:r><w:t>Architecture overview below:</w:t></w:r>
                        <w:r>
                            <w:drawing>
                                <wp:inline>
                                    <wp:docPr id="1" name="Diagram" descr="System architecture diagram"/>
                                    <a:graphic>
                                        <a:graphicData>
                                            <a:blip r:embed="rIdImg1"/>
                                        </a:graphicData>
                                    </a:graphic>
                                </wp:inline>
                            </w:drawing>
                        </w:r>
                    </w:p>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(
            mapOf(
                "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                "word/media/diagram.png" to fakePng,
                "word/document.xml" to docXml.toByteArray(Charsets.UTF_8)
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(2, nodes.size)

        val para = nodes[0] as DocumentNode.Paragraph
        assertEquals("Architecture overview below:", para.text)

        val img = nodes[1] as DocumentNode.Image
        assertEquals("System architecture diagram", img.contentDescription)
        assertTrue(img.imageBytes!!.contentEquals(fakePng))
    }

    @Test
    fun `explicit page breaks and sectPr breaks emit real PageBreak nodes`() = runBlocking {
        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p><w:r><w:t>Page 1 content</w:t></w:r></w:p>
                    <w:p><w:r><w:br w:type="page"/></w:r></w:p>
                    <w:p><w:r><w:t>Page 2 content</w:t></w:r></w:p>
                    <w:p>
                        <w:pPr>
                            <w:sectPr><w:type w:val="nextPage"/></w:sectPr>
                        </w:pPr>
                        <w:r><w:t>End of section 2</w:t></w:r>
                    </w:p>
                    <w:p><w:r><w:t>Page 3 content</w:t></w:r></w:p>
                    <w:sectPr/>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to docXml.toByteArray(Charsets.UTF_8)))
        val nodes = parser.parse(ByteArrayInputStream(zipBytes))

        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertEquals(2, pageBreaks.size)
        assertEquals(2, pageBreaks[0].pageNumber)
        assertEquals(3, pageBreaks[0].totalPages)
        assertEquals(3, pageBreaks[1].pageNumber)
        assertEquals(3, pageBreaks[1].totalPages)

        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>().map { it.text }
        assertEquals(listOf("Page 1 content", "Page 2 content", "End of section 2", "Page 3 content"), paragraphs)
    }

    @Test
    fun `numbering xml resolves ordered decimal and bullet lists accurately even with ListParagraph style`() = runBlocking {
        val numberingXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:abstractNum w:abstractNumId="10">
                    <w:lvl w:ilvl="0">
                        <w:start w:val="1"/>
                        <w:numFmt w:val="decimal"/>
                    </w:lvl>
                </w:abstractNum>
                <w:abstractNum w:abstractNumId="20">
                    <w:lvl w:ilvl="0">
                        <w:numFmt w:val="bullet"/>
                    </w:lvl>
                </w:abstractNum>
                <w:num w:numId="5">
                    <w:abstractNumId w:val="10"/>
                </w:num>
                <w:num w:numId="6">
                    <w:abstractNumId w:val="20"/>
                </w:num>
            </w:numbering>
        """.trimIndent()

        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p>
                        <w:pPr>
                            <w:pStyle w:val="ListParagraph"/>
                            <w:numPr><w:ilvl w:val="0"/><w:numId w:val="5"/></w:numPr>
                        </w:pPr>
                        <w:r><w:t>Step one</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:pPr>
                            <w:pStyle w:val="ListParagraph"/>
                            <w:numPr><w:ilvl w:val="0"/><w:numId w:val="5"/></w:numPr>
                        </w:pPr>
                        <w:r><w:t>Step two</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:pPr>
                            <w:pStyle w:val="ListParagraph"/>
                            <w:numPr><w:ilvl w:val="0"/><w:numId w:val="6"/></w:numPr>
                        </w:pPr>
                        <w:r><w:t>Bullet item</w:t></w:r>
                    </w:p>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(
            mapOf(
                "word/numbering.xml" to numberingXml.toByteArray(Charsets.UTF_8),
                "word/document.xml" to docXml.toByteArray(Charsets.UTF_8)
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(3, nodes.size)

        val item1 = nodes[0] as DocumentNode.ListItem
        val item2 = nodes[1] as DocumentNode.ListItem
        val item3 = nodes[2] as DocumentNode.ListItem

        assertTrue(item1.isOrdered)
        assertEquals(1, item1.itemIndex)
        assertTrue(item2.isOrdered)
        assertEquals(2, item2.itemIndex)
        assertFalse(item3.isOrdered)
    }

    @Test
    fun `rejects xml doctype xxe billion laughs bomb fast`() = runBlocking {
        val bombXml = """<?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE lolz [
                <!ENTITY lol "lol">
                <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
            ]>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p><w:r><w:t>&lol2;</w:t></w:r></w:p>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = buildDocxBytes(mapOf("word/document.xml" to bombXml.toByteArray(Charsets.UTF_8)))
        try {
            parser.parse(ByteArrayInputStream(zipBytes))
            fail("Expected ParserException for DOCTYPE XML bomb")
        } catch (e: ParserException) {
            assertTrue(e.message!!.contains("DOCTYPE", ignoreCase = true) || e.message!!.contains("Malformed", ignoreCase = true))
        }
    }

    @Test
    fun `rejects zip bomb exceeding entry uncompressed cap`() = runBlocking {
        // 33 MB of harmless XML text exceeds the 32 MB XML entry cap
        val padding = "A".repeat(1024 * 1024)
        val xmlBuilder = StringBuilder()
        xmlBuilder.append("""<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>""")
        repeat(33) {
            xmlBuilder.append(padding)
        }
        xmlBuilder.append("</w:t></w:r></w:p></w:body></w:document>")

        val docxFile = buildDocxFile(
            "xml_bomb.docx",
            mapOf("word/document.xml" to xmlBuilder.toString().toByteArray(Charsets.UTF_8))
        )

        try {
            parser.openSession(docxFile)
            fail("Expected ParserException for >32 MB XML entry")
        } catch (e: ParserException) {
            assertTrue(e.message!!.contains("exceeds", ignoreCase = true))
        }
    }

    @Test
    fun `rejects oversized media image exceeding 10 MB cap on demand`() = runBlocking {
        val oversizedImage = ByteArray(10 * 1024 * 1024 + 1024) { 0x42 }
        val relsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rIdBig" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/huge.png"/>
            </Relationships>
        """.trimIndent()
        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                <w:body>
                    <w:p>
                        <w:r>
                            <w:drawing>
                                <wp:inline>
                                    <wp:docPr id="1" name="Huge"/>
                                    <a:graphic><a:graphicData><a:blip r:embed="rIdBig"/></a:graphicData></a:graphic>
                                </wp:inline>
                            </w:drawing>
                        </w:r>
                    </w:p>
                </w:body>
            </w:document>
        """.trimIndent()

        val docxFile = buildDocxFile(
            "media_bomb.docx",
            mapOf(
                "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                "word/media/huge.png" to oversizedImage,
                "word/document.xml" to docXml.toByteArray(Charsets.UTF_8)
            )
        )

        val cacheDir = tempFolder.newFolder("media_cache")
        val session = parser.openSession(docxFile, mediaCacheDir = cacheDir)
        session.use {
            try {
                it.loadPage(0)
                fail("Expected ParserException for >10 MB image entry")
            } catch (e: ParserException) {
                assertTrue(e.message!!.contains("exceeds", ignoreCase = true))
            }
        }
    }

    @Test
    fun `openSession paginates, streams images to mediaCacheDir on demand, slices huge tables, and closes cleanly`() = runBlocking {
        val page1ImgBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        val page2ImgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 5, 6)

        val relsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rImg1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/p1.png"/>
                <Relationship Id="rImg2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/p2.jpg"/>
            </Relationships>
        """.trimIndent()

        val hugeTableRows = buildString {
            append("<w:tr><w:tc><w:p><w:r><w:t>ID</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Name</w:t></w:r></w:p></w:tc></w:tr>")
            for (i in 1..200) {
                append("<w:tr><w:tc><w:p><w:r><w:t>$i</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Row $i</w:t></w:r></w:p></w:tc></w:tr>")
            }
        }

        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                <w:body>
                    <w:p>
                        <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                        <w:r><w:t>Chapter One</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:r><w:t>Intro text</w:t></w:r>
                        <w:r>
                            <w:drawing>
                                <wp:inline>
                                    <wp:docPr id="1" descr="Page 1 chart"/>
                                    <a:graphic><a:graphicData><a:blip r:embed="rImg1"/></a:graphicData></a:graphic>
                                </wp:inline>
                            </w:drawing>
                        </w:r>
                    </w:p>
                    <w:p><w:r><w:br w:type="page"/></w:r></w:p>
                    <w:p>
                        <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                        <w:r><w:t>Chapter Two</w:t></w:r>
                    </w:p>
                    <w:p>
                        <w:r>
                            <w:drawing>
                                <wp:inline>
                                    <wp:docPr id="2" descr="Page 2 photo"/>
                                    <a:graphic><a:graphicData><a:blip r:embed="rImg2"/></a:graphicData></a:graphic>
                                </wp:inline>
                            </w:drawing>
                        </w:r>
                    </w:p>
                    <w:tbl>$hugeTableRows</w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val docxFile = buildDocxFile(
            "paged.docx",
            mapOf(
                "word/_rels/document.xml.rels" to relsXml.toByteArray(Charsets.UTF_8),
                "word/media/p1.png" to page1ImgBytes,
                "word/media/p2.jpg" to page2ImgBytes,
                "word/document.xml" to docXml.toByteArray(Charsets.UTF_8)
            )
        )
        val cacheDir = tempFolder.newFolder("paged_media_cache")

        val startMs = System.currentTimeMillis()
        val session = parser.openSession(docxFile, mediaCacheDir = cacheDir)
        val openElapsed = System.currentTimeMillis() - startMs

        assertTrue("openSession should be fast, took ${openElapsed}ms", openElapsed < 1_000)
        // Media must NOT be extracted eagerly during openSession
        assertEquals(0, cacheDir.listFiles()?.size ?: 0)
        assertEquals(4, session.totalPages) // Page 1, Page 2 (Heading + Image), Table slice 1 (150), Table slice 2
        assertEquals(2, session.tocOutline.size)
        assertEquals("Chapter One", session.tocOutline[0].title)
        assertEquals(1, session.tocOutline[0].pageNumber)
        assertEquals("Chapter Two", session.tocOutline[1].title)
        assertEquals(2, session.tocOutline[1].pageNumber)

        val page0 = session.loadPage(0)
        val pb0 = page0[0] as DocumentNode.PageBreak
        assertEquals(0, pb0.readingOrder)
        assertEquals(1, pb0.pageNumber)
        assertEquals(4, pb0.totalPages)
        assertEquals("Chapter One", (page0[1] as DocumentNode.Heading).text)
        assertEquals("Intro text", (page0[2] as DocumentNode.Paragraph).text)

        val img0 = page0[3] as DocumentNode.Image
        assertNotNull(img0.imageUri)
        assertNull(img0.imageBytes)
        assertTrue(File(URI.create(img0.imageUri!!)).readBytes().contentEquals(page1ImgBytes))
        // Only page 1 image was extracted so far
        assertEquals(1, cacheDir.listFiles()?.size ?: 0)

        // Check oversized table slices
        val slice1Page = session.loadPage(2)
        val slice1Table = slice1Page.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(150, slice1Table.rows.size)

        val slice2Page = session.loadPage(3)
        val slice2Table = slice2Page.filterIsInstance<DocumentNode.Table>().single()
        assertTrue(slice2Table.rows.size in 50..55)

        session.close()
        try {
            session.loadPage(0)
            fail("Expected IllegalStateException after session.close()")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun `lastRenderedPageBreak emits PageBreak and unpaginated runs over 18 nodes subdivide into virtual pages`() = runBlocking {
        val paragraphsXml = (1..25).joinToString("\n") { idx ->
            if (idx == 10) {
                "<w:p><w:r><w:lastRenderedPageBreak/><w:t>Para $idx</w:t></w:r></w:p>"
            } else {
                "<w:p><w:r><w:t>Para $idx</w:t></w:r></w:p>"
            }
        }
        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>$paragraphsXml</w:body>
            </w:document>
        """.trimIndent()

        val docxFile = buildDocxFile("virtual_pages.docx", mapOf("word/document.xml" to docXml.toByteArray(Charsets.UTF_8)))
        val flatNodes = parser.parse(docxFile.inputStream())
        val explicitBreaks = flatNodes.filterIsInstance<DocumentNode.PageBreak>()
        assertEquals(1, explicitBreaks.size)
        assertEquals(2, explicitBreaks[0].pageNumber)

        val session = parser.openSession(docxFile)
        session.use {
            // 9 nodes before explicit break (page 0), then 16 nodes after explicit break -> all fit in 18-node virtual page 1
            assertEquals(2, it.totalPages)
            assertEquals(9, it.loadPage(0).filterIsInstance<DocumentNode.Paragraph>().size)
            assertEquals(16, it.loadPage(1).filterIsInstance<DocumentNode.Paragraph>().size)
        }

        // Now verify >18 unpaginated nodes without explicit break subdivide into 2 virtual pages (18 + 7)
        val unpaginatedXml = (1..25).joinToString("\n") { idx ->
            "<w:p><w:r><w:t>Unpaginated $idx</w:t></w:r></w:p>"
        }
        val unpaginatedFile = buildDocxFile(
            "unpaginated.docx",
            mapOf(
                "word/document.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                        <w:body>$unpaginatedXml</w:body>
                    </w:document>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
        )
        parser.openSession(unpaginatedFile).use { s ->
            assertEquals(2, s.totalPages)
            assertEquals(18, s.loadPage(0).filterIsInstance<DocumentNode.Paragraph>().size)
            assertEquals(7, s.loadPage(1).filterIsInstance<DocumentNode.Paragraph>().size)
        }
    }
}
