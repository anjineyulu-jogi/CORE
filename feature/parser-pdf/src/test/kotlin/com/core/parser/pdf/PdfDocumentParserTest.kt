package com.core.parser.pdf

import com.core.model.DocumentNode
import com.core.parser.api.DocumentSessionTocEntry
import com.core.parser.api.ParserException
import com.core.parser.pdf.extractor.PdfPageExtractor
import com.core.parser.pdf.layout.SpatialLayoutSegmenter
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextLine
import com.core.parser.pdf.model.TextWord
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PdfDocumentParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    fun testOpenSessionLazyPageLoadLruCacheAndClose() = runTest {
        val extractedPages = mutableListOf<Int>()
        val trackingExtractor = object : PdfPageExtractor {
            override fun extractPage(document: PDDocument, pageIndex: Int): PageSpatialData {
                extractedPages.add(pageIndex)
                val title = "Page ${pageIndex + 1} Title"
                val word = TextWord(title, 50f, 50f, 200f, 16f, 14f, isBold = true)
                val line = TextLine(listOf(word), title, 50f, 50f, 200f, 16f, 14f, isBold = true)
                return PageSpatialData(pageIndex, 600f, 800f, listOf(line))
            }
        }

        val pdfFile = tempFolder.newFile("paged_14.pdf")
        PDDocument().use { doc ->
            repeat(14) { doc.addPage(PDPage()) }
            doc.save(pdfFile)
        }

        val parser = PdfDocumentParser(pageExtractor = trackingExtractor)
        val session = parser.openSession(pdfFile)

        assertEquals("PDF_PARSER", session.engineName)
        assertEquals(14, session.totalPages)
        assertTrue("openSession must be lazy and not extract pages eagerly", extractedPages.isEmpty())

        // Load page 2 lazily
        val page2Nodes = session.loadPage(2)
        assertEquals(listOf(2), extractedPages)
        assertEquals(DocumentNode.PageBreak(0, 3, 14), page2Nodes[0])
        assertEquals("Page 3 Title", (page2Nodes[1] as DocumentNode.Heading).text)

        // Second load of page 2 hits LRU cache
        session.loadPage(2)
        assertEquals(listOf(2), extractedPages)

        // Load all 14 pages in order; LRU capacity (12) evicts pages 0 and 1
        for (idx in 0 until 14) {
            session.loadPage(idx)
        }
        val countAfterSweep = extractedPages.size
        session.loadPage(13) // still cached
        assertEquals(countAfterSweep, extractedPages.size)
        session.loadPage(0) // evicted earlier, must re-extract
        assertEquals(countAfterSweep + 1, extractedPages.size)

        // Close and verify subsequent loadPage throws IllegalStateException
        session.close()
        var threwAfterClose = false
        try {
            session.loadPage(0)
        } catch (_: IllegalStateException) {
            threwAfterClose = true
        }
        assertTrue("loadPage after close() must fail", threwAfterClose)
    }

    @Test
    fun testOpenSessionExtractsTocOutline() = runTest {
        val pdfFile = tempFolder.newFile("toc_outline.pdf")
        PDDocument().use { doc ->
            val p1 = PDPage()
            val p2 = PDPage()
            val p3 = PDPage()
            doc.addPage(p1)
            doc.addPage(p2)
            doc.addPage(p3)

            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline

            val ch1 = PDOutlineItem().apply {
                title = "Chapter 1"
                setDestination(PDPageFitDestination().apply { page = p1 })
            }
            val sec11 = PDOutlineItem().apply {
                title = "Section 1.1"
                setDestination(PDPageFitDestination().apply { page = p2 })
            }
            val ch2 = PDOutlineItem().apply {
                title = "Chapter 2"
                action = PDActionGoTo().apply {
                    destination = PDPageFitDestination().apply { page = p3 }
                }
            }
            ch1.addLast(sec11)
            outline.addLast(ch1)
            outline.addLast(ch2)

            doc.save(pdfFile)
        }

        val parser = PdfDocumentParser()
        parser.openSession(pdfFile).use { session ->
            assertEquals(3, session.totalPages)
            assertEquals(
                listOf(
                    DocumentSessionTocEntry("Chapter 1", pageNumber = 1, level = 1),
                    DocumentSessionTocEntry("Section 1.1", pageNumber = 2, level = 2),
                    DocumentSessionTocEntry("Chapter 2", pageNumber = 3, level = 1)
                ),
                session.tocOutline
            )
        }
    }

    @Test
    fun testOpenSessionRasterOnlyAndZeroGlyphPageEmitsAccessibleOcrPlaceholder() = runTest {
        val pdfFile = tempFolder.newFile("raster_and_blank.pdf")
        PDDocument().use { doc ->
            val imagePage = PDPage()
            doc.addPage(imagePage)
            val image = PDImageXObject(
                doc,
                ByteArrayInputStream(byteArrayOf(0x78.toByte(), 0x9C.toByte(), 0x63.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x02.toByte(), 0x00.toByte(), 0x01.toByte())),
                COSName.FLATE_DECODE,
                1,
                1,
                8,
                PDDeviceGray.INSTANCE
            )
            PDPageContentStream(doc, imagePage).use { cs ->
                cs.drawImage(image, 50f, 50f, 100f, 100f)
            }

            // Second page with zero text and no XObjects
            doc.addPage(PDPage())
            doc.save(pdfFile)
        }

        val zeroGlyphExtractor = object : PdfPageExtractor {
            override fun extractPage(document: PDDocument, pageIndex: Int): PageSpatialData {
                return PageSpatialData(pageIndex, 600f, 800f, emptyList())
            }
        }
        val parser = PdfDocumentParser(pageExtractor = zeroGlyphExtractor)
        parser.openSession(pdfFile).use { session ->
            val page0Nodes = session.loadPage(0)
            assertEquals(2, page0Nodes.size)
            assertEquals(DocumentNode.PageBreak(0, 1, 2), page0Nodes[0])
            val imgPlaceholder = page0Nodes[1] as DocumentNode.Paragraph
            assertTrue(imgPlaceholder.text.contains("scanned images", ignoreCase = true))
            assertTrue(imgPlaceholder.text.contains("OCR", ignoreCase = true))

            val page1Nodes = session.loadPage(1)
            assertEquals(2, page1Nodes.size)
            assertEquals(DocumentNode.PageBreak(0, 2, 2), page1Nodes[0])
            val emptyPlaceholder = page1Nodes[1] as DocumentNode.Paragraph
            assertTrue(emptyPlaceholder.text.contains("no embedded text", ignoreCase = true))
            assertTrue(emptyPlaceholder.text.contains("OCR", ignoreCase = true))
        }
    }

    @Test
    fun testOpenSessionCorruptPdfThrowsParserException() = runTest {
        val badFile = tempFolder.newFile("corrupt.pdf")
        badFile.writeText("not actually a pdf")

        val parser = PdfDocumentParser()
        var caught: ParserException? = null
        try {
            parser.openSession(badFile)
        } catch (e: ParserException) {
            caught = e
        }
        assertTrue(caught != null)
    }

    @Test
    fun testDefaultExtractorBlankPageEmitsAccessibleOcrPlaceholder() = runTest {
        val pdfFile = tempFolder.newFile("blank_default_extractor.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.save(pdfFile)
        }

        val parser = PdfDocumentParser()
        parser.openSession(pdfFile).use { session ->
            val nodes = session.loadPage(0)
            assertEquals(2, nodes.size)
            assertEquals(DocumentNode.PageBreak(0, 1, 1), nodes[0])
            val placeholder = nodes[1] as DocumentNode.Paragraph
            assertTrue(placeholder.text.contains("no embedded text", ignoreCase = true))
            assertTrue(placeholder.text.contains("OCR", ignoreCase = true))
        }
    }
}
