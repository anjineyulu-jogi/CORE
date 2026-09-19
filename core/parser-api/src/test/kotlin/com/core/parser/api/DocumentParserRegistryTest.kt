package com.core.parser.api

import com.core.model.DocumentNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class DocumentParserRegistryTest {

    private class FakePdfParser : DocumentParser {
        override val engineName: String = "FAKE_PDF"
        override val supportedMimeTypes: Set<String> = setOf("application/pdf")
        override fun canParse(mimeType: String): Boolean = mimeType.equals("application/pdf", ignoreCase = true)
        override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
            DocumentNode.Heading(readingOrder = 1, text = "PDF Title", level = 1),
            DocumentNode.Paragraph(readingOrder = 2, text = "PDF Paragraph")
        )
    }

    private class FakeDocxParser : DocumentParser {
        override val engineName: String = "FAKE_DOCX"
        override val supportedMimeTypes: Set<String> = setOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
        override fun canParse(mimeType: String): Boolean =
            mimeType.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ignoreCase = true)

        override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
            DocumentNode.Heading(readingOrder = 1, text = "DOCX Heading", level = 2)
        )
    }

    @Test
    fun `resolves correct parser by mime type`() {
        val registry = DocumentParserRegistry(listOf(FakePdfParser(), FakeDocxParser()))

        val pdfParser = registry.getParser("application/pdf")
        assertEquals("FAKE_PDF", pdfParser.engineName)

        val docxParser = registry.getParser("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        assertEquals("FAKE_DOCX", docxParser.engineName)
    }

    @Test
    fun `throws ParserException for unknown mime type`() {
        val registry = DocumentParserRegistry(listOf(FakePdfParser()))
        assertThrows(ParserException::class.java) {
            registry.getParser("image/png")
        }
    }

    @Test
    fun `parses document via registry dispatcher`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakePdfParser()))
        val nodes = registry.parseDocument("application/pdf", ByteArrayInputStream(ByteArray(0)))
        assertEquals(2, nodes.size)
        assertEquals("PDF Title", (nodes[0] as DocumentNode.Heading).text)
    }
}
