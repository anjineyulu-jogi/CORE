package com.core.parser.pdf

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.api.DocumentParser
import com.core.parser.api.ParserException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

/**
 * Native Android PDF Parsing Engine.
 * Conforms strictly to engineering guardrails:
 * - Uses native Android / Kotlin stream processing.
 * - ZERO third-party C++ or PDFium rendering engines.
 * - Extraction is strictly dispatched on Dispatchers.IO.
 */
class PdfDocumentParser : DocumentParser {

    override val engineName: String = "ANDROID_JETPACK_PDF"

    override val supportedMimeTypes: Set<String> = setOf(
        "application/pdf",
        "application/x-pdf"
    )

    override fun canParse(mimeType: String): Boolean {
        return supportedMimeTypes.any { it.equals(mimeType.trim(), ignoreCase = true) }
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        val rawBytes = inputStream.use { stream ->
            val buffer = ByteArrayOutputStream()
            val data = ByteArray(8192)
            var nRead: Int
            while (stream.read(data, 0, data.size).also { nRead = it } != -1) {
                buffer.write(data, 0, nRead)
            }
            buffer.toByteArray()
        }

        if (rawBytes.isEmpty()) {
            throw ParserException("Cannot parse empty PDF stream")
        }

        // Verify PDF Magic Bytes (%PDF-)
        val header = String(rawBytes.take(8).toByteArray(), StandardCharsets.US_ASCII)
        if (!header.startsWith("%PDF")) {
            throw ParserException("Invalid PDF format: header does not match %PDF")
        }

        // Extract text streams and structural tokens from PDF
        val extractedLines = extractLinesFromPdf(rawBytes)
        buildSemanticDocumentNodes(extractedLines)
    }

    /**
     * Extracts text lines from PDF content streams.
     * Decodes text operator strings (Tj, TJ) within BT ... ET blocks.
     */
    private fun extractLinesFromPdf(pdfBytes: ByteArray): List<String> {
        val lines = mutableListOf<String>()
        val content = String(pdfBytes, StandardCharsets.ISO_8859_1)

        // Regex to extract text within PDF text blocks BT ... ET
        val textBlockPattern = Pattern.compile("BT(.*?)ET", Pattern.DOTALL)
        val blockMatcher = textBlockPattern.matcher(content)

        val stringLiteralPattern = Pattern.compile("\\((.*?)\\)\\s*(?:Tj|'|\")|(?:\\[(.*?)\\]\\s*TJ)", Pattern.DOTALL)

        var foundTextInBlocks = false
        while (blockMatcher.find()) {
            val block = blockMatcher.group(1) ?: continue
            val strMatcher = stringLiteralPattern.matcher(block)
            val blockText = StringBuilder()

            while (strMatcher.find()) {
                val tjText = strMatcher.group(1)
                val tjArray = strMatcher.group(2)

                if (tjText != null) {
                    blockText.append(cleanPdfString(tjText)).append(" ")
                } else if (tjArray != null) {
                    val arrayItemPattern = Pattern.compile("\\((.*?)\\)")
                    val itemMatcher = arrayItemPattern.matcher(tjArray)
                    while (itemMatcher.find()) {
                        itemMatcher.group(1)?.let {
                            blockText.append(cleanPdfString(it))
                        }
                    }
                    blockText.append(" ")
                }
            }

            val result = blockText.toString().trim()
            if (result.isNotBlank()) {
                lines.add(result)
                foundTextInBlocks = true
            }
        }

        // Fallback: If no compressed streams were parsed directly via BT/ET,
        // extract visible text strings or lines from raw text
        if (!foundTextInBlocks) {
            val reader = BufferedReader(InputStreamReader(pdfBytes.inputStream(), StandardCharsets.UTF_8))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val trimmed = line?.trim().orEmpty()
                if (trimmed.length in 3..250 && !trimmed.startsWith("%") && !trimmed.endsWith("obj") && !trimmed.endsWith("endobj")) {
                    // Filter out binary and postscript tokens
                    if (trimmed.all { it in ' '..'~' || it in '\u00A0'..'\uFFFF' }) {
                        lines.add(trimmed)
                    }
                }
            }
        }

        return lines
    }

    private fun cleanPdfString(raw: String): String {
        return raw.replace("\\(", "(")
            .replace("\\)", ")")
            .replace("\\\\", "\\")
            .replace("\\r", "\n")
            .replace("\\n", "\n")
            .trim()
    }

    /**
     * Maps extracted text lines into standardized DocumentNodes with reading order.
     */
    private fun buildSemanticDocumentNodes(lines: List<String>): List<DocumentNode> {
        val nodes = mutableListOf<DocumentNode>()
        var readingOrder = 1
        var i = 0

        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.isBlank()) {
                i++
                continue
            }

            // Check if current and subsequent lines form a table (e.g. separated by '|' or multiple tabs/columns)
            if (isTableLine(line)) {
                val tableRows = mutableListOf<TableRow>()
                var isFirstRow = true

                while (i < lines.size && isTableLine(lines[i])) {
                    val rowLine = lines[i].trim()
                    val cells = parseTableCells(rowLine, isHeader = isFirstRow)
                    if (cells.isNotEmpty()) {
                        tableRows.add(TableRow(cells))
                        isFirstRow = false
                    }
                    i++
                }

                if (tableRows.isNotEmpty()) {
                    nodes.add(DocumentNode.Table(readingOrder = readingOrder++, rows = tableRows))
                }
                continue
            }

            // Detect Headings based on structure, numbered prefix, or title case conventions
            val headingLevel = detectHeadingLevel(line)
            if (headingLevel > 0) {
                nodes.add(
                    DocumentNode.Heading(
                        readingOrder = readingOrder++,
                        text = line,
                        level = headingLevel
                    )
                )
            } else {
                nodes.add(
                    DocumentNode.Paragraph(
                        readingOrder = readingOrder++,
                        text = line
                    )
                )
            }
            i++
        }

        // If no nodes extracted (e.g., blank document), provide at least a default paragraph
        if (nodes.isEmpty()) {
            nodes.add(
                DocumentNode.Paragraph(
                    readingOrder = 1,
                    text = "No readable text extracted from document."
                )
            )
        }

        return nodes
    }

    private fun isTableLine(line: String): Boolean {
        return line.contains("|") || (line.contains("\t") && line.split("\t").size >= 2)
    }

    private fun parseTableCells(line: String, isHeader: Boolean): List<TableCell> {
        val rawCells = if (line.contains("|")) {
            line.split("|").map { it.trim() }.filter { it.isNotEmpty() && it != "---" }
        } else {
            line.split("\t").map { it.trim() }.filter { it.isNotEmpty() }
        }

        return rawCells.map { cellText ->
            TableCell(text = cellText, isHeader = isHeader)
        }
    }

    private fun detectHeadingLevel(line: String): Int {
        // Markdown style
        if (line.startsWith("# ")) return 1
        if (line.startsWith("## ")) return 2
        if (line.startsWith("### ")) return 3

        // Numbered headings (e.g., "1. Introduction", "2.1 Background")
        val numberedRegex = Regex("^([0-9]+)(\\.[0-9]+)?\\s+[A-Z].*")
        val match = numberedRegex.find(line)
        if (match != null) {
            return if (match.groupValues[2].isNotEmpty()) 2 else 1
        }

        // Short capitalized title line (< 60 chars)
        if (line.length in 4..60 && line.all { it.isUpperCase() || it.isWhitespace() || it in ":-," }) {
            return 1
        }

        return 0
    }
}
