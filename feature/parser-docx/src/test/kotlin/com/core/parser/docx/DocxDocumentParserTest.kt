package com.core.parser.docx

import com.core.model.DocumentNode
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
}
