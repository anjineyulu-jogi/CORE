package com.core.parser.pdf

import com.core.model.DocumentNode
import com.core.parser.pdf.extractor.PdfPageExtractor
import com.core.parser.pdf.layout.SpatialLayoutSegmenter
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextLine
import com.core.parser.pdf.model.TextWord
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PdfDocumentParserTest {

    @Test
    fun testSupportedMimeTypes() {
        val parser = PdfDocumentParser()
        assertEquals("PDF_PARSER", parser.engineName)
        assertTrue(parser.supportedMimeTypes.contains("application/pdf"))
        assertTrue(parser.canParse("application/pdf"))
        assertTrue(parser.canParse("APPLICATION/PDF"))
        assertFalse(parser.canParse("application/msword"))
        assertFalse(parser.canParse("text/plain"))
    }

    @Test
    fun testParseValidEmptyPdfDocument() = runTest {
        val parser = PdfDocumentParser()

        // Create in-memory minimal valid PDF using PDFBox
        val doc = PDDocument()
        val out = ByteArrayOutputStream()
        doc.save(out)
        doc.close()

        val inputStream = ByteArrayInputStream(out.toByteArray())
        val nodes = parser.parse(inputStream)
        assertTrue(nodes.isEmpty())
    }

    @Test
    fun testParseWithCustomExtractor() = runTest {
        val mockExtractor = object : PdfPageExtractor {
            override fun extractPage(document: PDDocument, pageIndex: Int): PageSpatialData {
                val word = TextWord(
                    text = "Welcome to Accessible PDF Reading",
                    x = 50f,
                    y = 50f,
                    width = 300f,
                    height = 16f,
                    fontSize = 14f,
                    isBold = true
                )
                val line = TextLine(
                    words = listOf(word),
                    text = word.text,
                    x = 50f,
                    y = 50f,
                    width = 300f,
                    height = 16f,
                    avgFontSize = 14f,
                    isBold = true
                )
                return PageSpatialData(
                    pageIndex = pageIndex,
                    pageWidth = 600f,
                    pageHeight = 800f,
                    lines = listOf(line)
                )
            }
        }

        val parser = PdfDocumentParser(
            context = null,
            pageExtractor = mockExtractor,
            layoutSegmenter = SpatialLayoutSegmenter()
        )

        // Create a 1-page PDF
        val doc = PDDocument()
        doc.addPage(com.tom_roush.pdfbox.pdmodel.PDPage())
        val out = ByteArrayOutputStream()
        doc.save(out)
        doc.close()

        val inputStream = ByteArrayInputStream(out.toByteArray())
        val nodes = parser.parse(inputStream)

        assertEquals(1, nodes.size)
        assertTrue(nodes[0] is DocumentNode.Heading)
        assertEquals("Welcome to Accessible PDF Reading", (nodes[0] as DocumentNode.Heading).text)
    }
}
