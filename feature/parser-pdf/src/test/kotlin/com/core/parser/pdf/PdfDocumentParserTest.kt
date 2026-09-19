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
}
