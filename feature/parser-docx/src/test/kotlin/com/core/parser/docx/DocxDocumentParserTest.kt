package com.core.parser.docx

import com.core.model.DocumentNode
import com.core.model.TextAlignment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocxDocumentParserTest {

    private val parser = DocxDocumentParser()

    @Test
    fun `supports docx mime type`() {
        assertTrue(parser.canParse("application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertTrue(parser.canParse("application/msword"))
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

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write(sampleXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(3, nodes.size)

        // Verify Heading
        assertTrue(nodes[0] is DocumentNode.Heading)
        val heading = nodes[0] as DocumentNode.Heading
        assertEquals("Executive Summary", heading.text)
        assertEquals(1, heading.level)

        // Verify Paragraph
        assertTrue(nodes[1] is DocumentNode.Paragraph)
        val paragraph = nodes[1] as DocumentNode.Paragraph
        assertEquals("This is the first paragraph describing CORE architecture.", paragraph.text)

        // Verify Table
        assertTrue(nodes[2] is DocumentNode.Table)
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

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write(sampleXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(3, nodes.size)

        // Verify List item
        assertTrue(nodes[0] is DocumentNode.ListItem)
        val listItem = nodes[0] as DocumentNode.ListItem
        assertEquals("First bullet point", listItem.text)

        // Verify Paragraph with spans
        assertTrue(nodes[1] is DocumentNode.Paragraph)
        val paragraph = nodes[1] as DocumentNode.Paragraph
        assertEquals("Bold Text Italic Text", paragraph.text)
        assertEquals(2, paragraph.spans.size)
        assertEquals(com.core.model.SpanType.BOLD, paragraph.spans[0].type)
        assertEquals(com.core.model.SpanType.ITALIC, paragraph.spans[1].type)

        // Verify Merged Table Cell
        assertTrue(nodes[2] is DocumentNode.Table)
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

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write(sampleXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Table)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(1, table.rows.size)
        assertEquals(2, table.rows[0].cells.size)

        // Strict assertion: Parent cell text must NOT contain nested table text
        val cell1 = table.rows[0].cells[0]
        assertEquals("Parent Cell Text", cell1.text)
        assertTrue("Nested table text must not bleed into parent cell", !cell1.text.contains("Nested Table Should Not Bleed"))

        // Strict assertion: Cell inside sdt content control must be unpacked
        val cell2 = table.rows[0].cells[1]
        assertEquals("Sdt Enclosed Cell Text", cell2.text)
    }

    @Test
    fun `parses table alignment, font styling, and consolidates multi-line wrapped continuation rows`() = runBlocking {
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
                                <w:p>
                                    <w:r><w:t>Product A line 1</w:t></w:r>
                                </w:p>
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
                                <w:p>
                                    <w:r><w:t>Product A line 2 wrapped</w:t></w:r>
                                </w:p>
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

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write(sampleXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(2, nodes.size)

        // Paragraph alignment check
        assertTrue(nodes[0] is DocumentNode.Paragraph)
        val p = nodes[0] as DocumentNode.Paragraph
        assertEquals(TextAlignment.CENTER, p.alignment)
        assertEquals(16f, p.fontSize ?: 0f, 0.1f)
        assertEquals(true, p.isBold)

        // Table consolidation and cell alignment check
        assertTrue(nodes[1] is DocumentNode.Table)
        val table = nodes[1] as DocumentNode.Table
        assertEquals(2, table.rows.size)
        val dataRow = table.rows[1]
        assertEquals("Product A line 1 Product A line 2 wrapped", dataRow.cells[0].text)
        assertEquals("${'$'}100.00", dataRow.cells[1].text)
        assertEquals(TextAlignment.RIGHT, dataRow.cells[1].alignment)
    }

    @Test
    fun `consolidates wrapped continuation row where Col 0 has wrapped text without vMerge`() = runBlocking {
        val sampleXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:tbl>
                        <w:tr>
                            <w:tc><w:p><w:r><w:t>Service</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Hours</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Rate</w:t></w:r></w:p></w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc><w:p><w:r><w:t>Full Stack System Architecture</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>40</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>${'$'}150</w:t></w:r></w:p></w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc><w:p><w:r><w:t>and TalkBack Accessibility Testing</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t></w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t></w:t></w:r></w:p></w:tc>
                        </w:tr>
                        <w:tr>
                            <w:tc><w:p><w:r><w:t>Code Review Retainer</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>10</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>${'$'}100</w:t></w:r></w:p></w:tc>
                        </w:tr>
                    </w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write(sampleXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Table)

        val table = nodes[0] as DocumentNode.Table
        assertEquals("Expected exactly 3 rows (Header + 2 data rows)", 3, table.rows.size)

        val r1 = table.rows[1]
        assertEquals("Full Stack System Architecture and TalkBack Accessibility Testing", r1.cells[0].text)
        assertEquals("40", r1.cells[1].text)
        assertEquals("${'$'}150", r1.cells[2].text)

        val r2 = table.rows[2]
        assertEquals("Code Review Retainer", r2.cells[0].text)
        assertEquals("10", r2.cells[1].text)
        assertEquals("${'$'}100", r2.cells[2].text)
    }

    @Test
    fun `nine row three column table preserves all rows and columns without mixing`() = runBlocking {
        val rowsBuilder = StringBuilder()
        // Header
        rowsBuilder.append("""
            <w:tr>
                <w:tc><w:p><w:r><w:t>Header 1</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>Header 2</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>Header 3</w:t></w:r></w:p></w:tc>
            </w:tr>
        """.trimIndent())

        // 8 Data Rows (total 9 rows), some with missing fields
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
                    <w:tbl>
                        $rowsBuilder
                    </w:tbl>
                </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write(sampleXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val nodes = parser.parse(ByteArrayInputStream(zipBytes))
        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Table)

        val table = nodes[0] as DocumentNode.Table
        assertEquals("Table must have strictly 9 rows", 9, table.rows.size)
        for (r in 0 until 9) {
            assertEquals("Row $r must have strictly 3 columns", 3, table.rows[r].cells.size)
        }
        assertEquals("Header 1", table.rows[0].cells[0].text)
        assertEquals("Row 1 Col 1", table.rows[1].cells[0].text)
        assertEquals("", table.rows[2].cells[2].text) // Col 3 missing in Row 2
        assertEquals("", table.rows[3].cells[0].text) // Col 1 missing in Row 3
        assertEquals("Row 3 Col 2", table.rows[3].cells[1].text)
        assertEquals("Row 8 Col 3", table.rows[8].cells[2].text)
    }
}
