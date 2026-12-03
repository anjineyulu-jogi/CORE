package com.core.parser.api

import com.core.model.DocumentNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentParserRegistryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
            mimeType.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ignoreCase = true) ||
                mimeType.equals(".docx", ignoreCase = true)

        override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
            DocumentNode.Heading(readingOrder = 1, text = "DOCX Heading", level = 2)
        )
    }

    private class FakeSpreadsheetParser : PagedDocumentParser {
        override val engineName: String = "FAKE_SPREADSHEET"
        override val supportedMimeTypes: Set<String> = setOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel",
            "text/csv"
        )

        override fun canParse(mimeType: String): Boolean {
            val lower = mimeType.lowercase()
            return supportedMimeTypes.any { lower.contains(it) } ||
                lower.endsWith(".xlsx") ||
                lower.endsWith(".xlsm") ||
                lower.endsWith(".xls") ||
                lower.endsWith(".csv")
        }

        override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
            DocumentNode.Paragraph(readingOrder = 1, text = "Spreadsheet Parsed")
        )

        override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession =
            object : DocumentSession {
                override val engineName: String = "FAKE_SPREADSHEET"
                override val totalPages: Int = 1
                override suspend fun loadPage(pageIndex: Int): List<DocumentNode> = listOf(
                    DocumentNode.PageBreak(readingOrder = 0, pageNumber = 1, totalPages = 1),
                    DocumentNode.Paragraph(readingOrder = 1, text = "Sheet Page 1")
                )
                override fun close() = Unit
            }
    }

    private class FakeTxtParser : DocumentParser {
        override val engineName: String = "FAKE_TXT"
        override val supportedMimeTypes: Set<String> = setOf("text/plain")
        override fun canParse(mimeType: String): Boolean =
            mimeType.equals("text/plain", ignoreCase = true) || mimeType.endsWith(".txt", ignoreCase = true)

        override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
            DocumentNode.Paragraph(readingOrder = 1, text = "TXT Parsed")
        )
    }

    private fun createZipBytes(entryName: String, content: String = "<root/>"): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("[Content_Types].xml"))
            zos.write("<Types/>".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry(entryName))
            zos.write(content.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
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

    @Test
    fun `sniffs PDF magic bytes when mime type is application octet-stream`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakePdfParser(), FakeDocxParser()))
        val pdfBytes = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x37) // %PDF-1.7
        val nodes = registry.parseDocument("application/octet-stream", ByteArrayInputStream(pdfBytes))
        assertEquals("PDF Title", (nodes[0] as DocumentNode.Heading).text)
    }

    @Test
    fun `sniffs PDF magic bytes even when mime type is text plain`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakeTxtParser(), FakePdfParser()))
        val pdfBytes = "%PDF-1.7\n...".toByteArray(StandardCharsets.US_ASCII)
        val nodes = registry.parseDocument("text/plain", ByteArrayInputStream(pdfBytes), fileName = "disguised.txt")
        assertEquals("PDF Title", (nodes[0] as DocumentNode.Heading).text)
    }

    @Test
    fun `sniffs DOCX magic bytes when mime type is application octet-stream`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakePdfParser(), FakeDocxParser()))
        val docxBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x06, 0x00) // PK..
        val nodes = registry.parseDocument("application/octet-stream", ByteArrayInputStream(docxBytes))
        assertEquals("DOCX Heading", (nodes[0] as DocumentNode.Heading).text)
    }

    @Test
    fun `inspects ZIP entries to distinguish XLSX vs DOCX under application zip or text plain`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakeTxtParser(), FakeDocxParser(), FakeSpreadsheetParser()))
        val xlsxBytes = createZipBytes("xl/workbook.xml")
        val docxBytes = createZipBytes("word/document.xml")

        val xlsxNodes = registry.parseDocument("application/zip", ByteArrayInputStream(xlsxBytes))
        assertEquals("Spreadsheet Parsed", (xlsxNodes[0] as DocumentNode.Paragraph).text)

        val docxNodes = registry.parseDocument("text/plain", ByteArrayInputStream(docxBytes), fileName = "unknown.bin")
        assertEquals("DOCX Heading", (docxNodes[0] as DocumentNode.Heading).text)
    }

    @Test
    fun `handles OLE2 magic bytes for xls vs unsupported legacy doc`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakeDocxParser(), FakeSpreadsheetParser()))
        val ole2Header = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(), 0, 0, 0, 0)

        val xlsNodes = registry.parseDocument(
            "application/octet-stream",
            ByteArrayInputStream(ole2Header),
            fileName = "legacy_budget.xls"
        )
        assertEquals("Spreadsheet Parsed", (xlsNodes[0] as DocumentNode.Paragraph).text)

        val ex = assertThrows(ParserException::class.java) {
            runBlocking {
                registry.parseDocument("application/msword", ByteArrayInputStream(ole2Header), fileName = "old.doc")
            }
        }
        assertTrue(ex.message!!.contains(".doc", ignoreCase = true))
    }

    @Test
    fun `uses fileName extension inference over weak mime types`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakeTxtParser(), FakeSpreadsheetParser()))

        val csvFromTextPlain = registry.parseDocument(
            mimeType = "text/plain",
            inputStream = ByteArrayInputStream("a,b\n1,2".toByteArray()),
            fileName = "dataset.csv"
        )
        assertEquals("Spreadsheet Parsed", (csvFromTextPlain[0] as DocumentNode.Paragraph).text)

        val csvFromCommaSeparated = registry.parseDocument(
            mimeType = "text/comma-separated-values",
            inputStream = ByteArrayInputStream("a,b\n1,2".toByteArray()),
            fileName = null
        )
        assertEquals("Spreadsheet Parsed", (csvFromCommaSeparated[0] as DocumentNode.Paragraph).text)
    }

    @Test
    fun `openSession returns DocumentSession for paged parser and null for non-paged parser`() = runBlocking {
        val registry = DocumentParserRegistry(listOf(FakeDocxParser(), FakeSpreadsheetParser()))

        val xlsxFile = tempFolder.newFile("book.xlsx").apply {
            writeBytes(createZipBytes("xl/workbook.xml"))
        }
        val session = registry.openSession(xlsxFile, "application/octet-stream")
        assertNotNull(session)
        session!!.use {
            assertEquals("FAKE_SPREADSHEET", it.engineName)
            assertEquals(1, it.totalPages)
            val page0 = it.loadPage(0)
            assertTrue(page0[0] is DocumentNode.PageBreak)
            assertEquals("Sheet Page 1", (page0[1] as DocumentNode.Paragraph).text)
        }

        val docxFile = tempFolder.newFile("doc.docx").apply {
            writeBytes(createZipBytes("word/document.xml"))
        }
        val nullSession = registry.openSession(docxFile, "application/zip")
        assertNull(nullSession)

        val parsedDocx = registry.parseFile(docxFile, "application/zip")
        assertEquals("DOCX Heading", (parsedDocx[0] as DocumentNode.Heading).text)
    }
}
