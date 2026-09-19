package com.core.parser.pdf

import com.core.model.DocumentNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class PdfDocumentParserTest {

    private val parser = PdfDocumentParser()

    @Test
    fun `supports pdf mime type`() {
        assertTrue(parser.canParse("application/pdf"))
        assertTrue(parser.canParse("application/x-pdf"))
    }

    @Test
    fun `parses sample text into headings and paragraphs`() = runBlocking {
        val samplePdfContent = """
            %PDF-1.7
            1 0 obj
            << /Length 200 >>
            stream
            BT
            /F1 12 Tf
            (ANNUAL FINANCIAL REPORT) Tj
            ET
            BT
            /F1 10 Tf
            (This report summarizes the operational performance for the fiscal year.) Tj
            ET
            endstream
            endobj
            %%EOF
        """.trimIndent()

        val inputStream = ByteArrayInputStream(samplePdfContent.toByteArray(StandardCharsets.ISO_8859_1))
        val nodes = parser.parse(inputStream)

        assertTrue(nodes.isNotEmpty())
        val heading = nodes.filterIsInstance<DocumentNode.Heading>().firstOrNull()
        assertTrue(heading != null)
        assertEquals("ANNUAL FINANCIAL REPORT", heading?.text)
    }

    @Test
    fun `strictly eliminates raw pdf dictionary keys and syntax from output nodes`() = runBlocking {
        val pdfWithMetadataAndText = """
            %PDF-1.4
            1 0 obj
            <<
              /Type /Catalog
              /Pages 2 0 R
            >>
            endobj
            2 0 obj
            <<
              /Type /Pages
              /Kids [3 0 R]
              /Count 1
            >>
            endobj
            3 0 obj
            <<
              /Type /Page
              /Parent 2 0 R
              /MediaBox [0 0 612 792]
              /Contents 4 0 R
            >>
            endobj
            4 0 obj
            <<
              /Length 120
            >>
            stream
            BT
            /F1 14 Tf
            (Accessible Document Title) Tj
            ET
            BT
            /F1 12 Tf
            (Real document body paragraph.) Tj
            ET
            endstream
            endobj
            xref
            0 5
            0000000000 65535 f 
            0000000009 00000 n 
            trailer
            <<
              /Size 5
              /Root 1 0 R
            >>
            startxref
            500
            %%EOF
        """.trimIndent()

        val inputStream = ByteArrayInputStream(pdfWithMetadataAndText.toByteArray(StandardCharsets.ISO_8859_1))
        val nodes = parser.parse(inputStream)

        assertTrue(nodes.isNotEmpty())
        // None of the nodes should contain raw PDF syntax
        for (node in nodes) {
            when (node) {
                is DocumentNode.Heading -> {
                    org.junit.Assert.assertFalse(node.text.contains("/Type"))
                    org.junit.Assert.assertFalse(node.text.contains("/Catalog"))
                    org.junit.Assert.assertFalse(node.text.contains("/Pages"))
                    org.junit.Assert.assertFalse(node.text.contains("/MediaBox"))
                    org.junit.Assert.assertFalse(node.text.contains("xref"))
                    org.junit.Assert.assertFalse(node.text.contains("trailer"))
                    org.junit.Assert.assertFalse(node.text.contains("startxref"))
                    org.junit.Assert.assertFalse(node.text.contains("obj"))
                }
                is DocumentNode.Paragraph -> {
                    org.junit.Assert.assertFalse(node.text.contains("/Type"))
                    org.junit.Assert.assertFalse(node.text.contains("/Catalog"))
                    org.junit.Assert.assertFalse(node.text.contains("/Pages"))
                    org.junit.Assert.assertFalse(node.text.contains("/MediaBox"))
                    org.junit.Assert.assertFalse(node.text.contains("xref"))
                    org.junit.Assert.assertFalse(node.text.contains("trailer"))
                    org.junit.Assert.assertFalse(node.text.contains("startxref"))
                    org.junit.Assert.assertFalse(node.text.contains("obj"))
                }
                else -> {}
            }
        }

        // Verify only clean content was extracted
        val texts = nodes.map { when (it) {
            is DocumentNode.Heading -> it.text
            is DocumentNode.Paragraph -> it.text
            else -> ""
        }}
        assertTrue(texts.contains("Accessible Document Title"))
        assertTrue(texts.contains("Real document body paragraph."))
    }

    @Test
    fun `parses FlateDecode compressed stream`() = runBlocking {
        val streamContent = "BT\n/F1 12 Tf\n(Decompressed Stream Text) Tj\nET"
        val baos = java.io.ByteArrayOutputStream()
        val deflater = java.util.zip.DeflaterOutputStream(baos)
        deflater.write(streamContent.toByteArray(StandardCharsets.ISO_8859_1))
        deflater.close()
        val compressedBytes = baos.toByteArray()

        val header = "%PDF-1.4\n1 0 obj\n<< /Length ${compressedBytes.size} /Filter /FlateDecode >>\nstream\n".toByteArray(StandardCharsets.ISO_8859_1)
        val footer = "\nendstream\nendobj\n%%EOF".toByteArray(StandardCharsets.ISO_8859_1)

        val fullPdf = ByteArray(header.size + compressedBytes.size + footer.size)
        System.arraycopy(header, 0, fullPdf, 0, header.size)
        System.arraycopy(compressedBytes, 0, fullPdf, header.size, compressedBytes.size)
        System.arraycopy(footer, 0, fullPdf, header.size + compressedBytes.size, footer.size)

        val nodes = parser.parse(ByteArrayInputStream(fullPdf))
        assertTrue(nodes.isNotEmpty())
        val matchingNode = nodes.find {
            (it is DocumentNode.Paragraph && it.text.contains("Decompressed Stream Text")) ||
            (it is DocumentNode.Heading && it.text.contains("Decompressed Stream Text"))
        }
        assertTrue("Expected decompressed text to be found in nodes", matchingNode != null)
    }

    @Test
    fun `parses bulleted and numbered lists from pdf`() = runBlocking {
        val pdfWithList = """
            %PDF-1.4
            1 0 obj
            << /Length 200 >>
            stream
            BT
            /F1 12 Tf
            (• First bullet item) Tj
            ET
            BT
            /F1 12 Tf
            (1. Second numbered item) Tj
            ET
            endstream
            endobj
            %%EOF
        """.trimIndent()

        val nodes = parser.parse(ByteArrayInputStream(pdfWithList.toByteArray(StandardCharsets.UTF_8)))
        val listItems = nodes.filterIsInstance<DocumentNode.ListItem>()
        assertEquals(2, listItems.size)
        assertEquals("First bullet item", listItems[0].text)
        org.junit.Assert.assertFalse(listItems[0].isOrdered)
        assertEquals("Second numbered item", listItems[1].text)
        assertTrue(listItems[1].isOrdered)
    }
}
