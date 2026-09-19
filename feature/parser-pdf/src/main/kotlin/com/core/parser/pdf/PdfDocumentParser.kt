package com.core.parser.pdf

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.api.DocumentParser
import com.core.parser.api.ParserException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern
import java.util.zip.Inflater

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
        val extractedLines = extractCleanLinesFromPdf(rawBytes)
        buildSemanticDocumentNodes(extractedLines)
    }

    /**
     * Extracts readable lines from PDF streams (handling both uncompressed and FlateDecode streams).
     * Strictly filters out raw PDF syntax.
     */
    private fun extractCleanLinesFromPdf(pdfBytes: ByteArray): List<String> {
        val rawLines = mutableListOf<String>()

        // 1. Decompress and extract all streams
        val streamContents = extractAndDecompressStreams(pdfBytes)

        for (streamText in streamContents) {
            val linesFromStream = extractTextFromBtEtBlocks(streamText)
            rawLines.addAll(linesFromStream)
        }

        // 2. Also search entire uncompressed PDF text for BT...ET blocks if stream blocks were empty
        if (rawLines.isEmpty()) {
            val fullContent = try {
                String(pdfBytes, StandardCharsets.UTF_8)
            } catch (_: Exception) {
                String(pdfBytes, StandardCharsets.ISO_8859_1)
            }
            val linesFromFull = extractTextFromBtEtBlocks(fullContent)
            rawLines.addAll(linesFromFull)
        }

        // 3. Clean and filter raw lines to strictly eliminate PDF syntax
        val cleanLines = mutableListOf<String>()
        for (candidate in rawLines) {
            val split = candidate.split("\n")
            for (subLine in split) {
                val trimmed = subLine.trim()
                if (isCleanHumanReadableText(trimmed)) {
                    cleanLines.add(trimmed)
                }
            }
        }

        return cleanLines
    }

    /**
     * Locates stream...endstream blocks and inflates / decompresses FlateDecode streams.
     */
    private fun extractAndDecompressStreams(pdfBytes: ByteArray): List<String> {
        val results = mutableListOf<String>()
        val streamMarker = "stream".toByteArray(StandardCharsets.US_ASCII)
        val endStreamMarker = "endstream".toByteArray(StandardCharsets.US_ASCII)

        var searchIndex = 0
        while (searchIndex < pdfBytes.size) {
            val streamStart = indexOfBytes(pdfBytes, streamMarker, searchIndex)
            if (streamStart == -1) break

            var dataStart = streamStart + streamMarker.size
            if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\r'.code.toByte()) dataStart++
            if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\n'.code.toByte()) dataStart++

            val streamEnd = indexOfBytes(pdfBytes, endStreamMarker, dataStart)
            if (streamEnd == -1) break

            val headerLookbackStart = maxOf(0, streamStart - 600)
            val headerString = String(pdfBytes, headerLookbackStart, streamStart - headerLookbackStart, StandardCharsets.ISO_8859_1)
            val isFlate = headerString.contains("/FlateDecode") || headerString.contains("/Flate")

            val streamLength = streamEnd - dataStart
            if (streamLength > 0) {
                val streamSlice = pdfBytes.copyOfRange(dataStart, streamEnd)
                if (isFlate) {
                    val decompressed = decompressFlate(streamSlice)
                    if (decompressed != null && decompressed.isNotEmpty()) {
                        val text = try {
                            String(decompressed, StandardCharsets.UTF_8)
                        } catch (_: Exception) {
                            String(decompressed, StandardCharsets.ISO_8859_1)
                        }
                        results.add(text)
                    }
                } else {
                    val text = try {
                        String(streamSlice, StandardCharsets.UTF_8)
                    } catch (_: Exception) {
                        String(streamSlice, StandardCharsets.ISO_8859_1)
                    }
                    results.add(text)
                }
            }

            searchIndex = streamEnd + endStreamMarker.size
        }

        return results
    }

    /**
     * Decompresses raw zlib or raw deflate byte slice using standard java.util.zip.Inflater.
     */
    private fun decompressFlate(data: ByteArray): ByteArray? {
        try {
            val inflater = Inflater(false)
            inflater.setInput(data)
            val outStream = ByteArrayOutputStream(data.size * 2)
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count <= 0) break
                outStream.write(buf, 0, count)
            }
            inflater.end()
            val res = outStream.toByteArray()
            if (res.isNotEmpty()) return res
        } catch (_: Exception) {}

        try {
            val inflater = Inflater(true)
            inflater.setInput(data)
            val outStream = ByteArrayOutputStream(data.size * 2)
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count <= 0) break
                outStream.write(buf, 0, count)
            }
            inflater.end()
            val res = outStream.toByteArray()
            if (res.isNotEmpty()) return res
        } catch (_: Exception) {}

        return null
    }

    /**
     * Extracts text from BT ... ET blocks using Tj, TJ, single quote and double quote operators.
     */
    private fun extractTextFromBtEtBlocks(content: String): List<String> {
        val lines = mutableListOf<String>()
        val textBlockPattern = Pattern.compile("BT(.*?)ET", Pattern.DOTALL)
        val blockMatcher = textBlockPattern.matcher(content)

        val operatorPattern = Pattern.compile(
            "\\((.*?)\\)\\s*(?:Tj|'|\")|<([0-9a-fA-F]+)>\\s*(?:Tj|'|\")|\\[(.*?)\\]\\s*TJ|(T\\*|Td|TD)",
            Pattern.DOTALL
        )

        while (blockMatcher.find()) {
            val block = blockMatcher.group(1) ?: continue
            val matcher = operatorPattern.matcher(block)
            val currentLine = StringBuilder()

            while (matcher.find()) {
                val literalText = matcher.group(1)
                val hexText = matcher.group(2)
                val arrayText = matcher.group(3)
                val lineBreakOp = matcher.group(4)

                when {
                    literalText != null -> {
                        currentLine.append(cleanPdfString(literalText)).append(" ")
                    }
                    hexText != null -> {
                        currentLine.append(decodeHexString(hexText)).append(" ")
                    }
                    arrayText != null -> {
                        val subPattern = Pattern.compile("\\((.*?)\\)|<([0-9a-fA-F]+)>")
                        val subMatcher = subPattern.matcher(arrayText)
                        while (subMatcher.find()) {
                            val subLiteral = subMatcher.group(1)
                            val subHex = subMatcher.group(2)
                            if (subLiteral != null) {
                                currentLine.append(cleanPdfString(subLiteral))
                            } else if (subHex != null) {
                                currentLine.append(decodeHexString(subHex))
                            }
                        }
                        currentLine.append(" ")
                    }
                    lineBreakOp != null -> {
                        val flushed = currentLine.toString().trim()
                        if (flushed.isNotBlank()) {
                            lines.add(flushed)
                            currentLine.clear()
                        }
                    }
                }
            }

            val remaining = currentLine.toString().trim()
            if (remaining.isNotBlank()) {
                lines.add(remaining)
            }
        }

        return lines
    }

    private fun decodeHexString(hex: String): String {
        val cleanHex = hex.replace("\\s".toRegex(), "")
        val sb = StringBuilder()
        var i = 0
        while (i < cleanHex.length) {
            val end = minOf(i + 2, cleanHex.length)
            val byteStr = if (end - i == 1) cleanHex.substring(i, end) + "0" else cleanHex.substring(i, end)
            try {
                val code = byteStr.toInt(16)
                if (code in 32..126 || code in 160..255) {
                    sb.append(code.toChar())
                }
            } catch (_: Exception) {}
            i += 2
        }
        return sb.toString()
    }

    private fun cleanPdfString(raw: String): String {
        return raw.replace("\\(", "(")
            .replace("\\)", ")")
            .replace("\\\\", "\\")
            .replace("\\r", "\n")
            .replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("â€¢", "•")
            .replace("\u0095", "•")
            .trim()
    }

    /**
     * Strictly verifies whether a line is genuine human-readable text and NOT a raw PDF artifact.
     */
    private fun isCleanHumanReadableText(line: String): Boolean {
        if (line.length < 2) return false
        if (line.length > 500) return false

        // Filter out PDF dictionary keys and object syntax
        if (line.startsWith("/") || line.startsWith("<<") || line.endsWith(">>")) return false
        if (line.startsWith("%")) return false

        val lower = line.lowercase()
        // Reject structural markers
        if (lower.contains("/type") || lower.contains("/pages") || lower.contains("/catalog") ||
            lower.contains("/mediabox") || lower.contains("/filter") || lower.contains("/flatedecode") ||
            lower.contains("/font") || lower.contains("/length") || lower.contains("/resources") ||
            lower.contains("/procset") || lower.contains("/contents") || lower.contains("/parent")
        ) {
            return false
        }

        if (lower == "xref" || lower == "trailer" || lower == "startxref" || lower == "%%eof" ||
            lower == "stream" || lower == "endstream" || lower == "endobj"
        ) {
            return false
        }

        // Filter out lines that are purely object definitions like "1 0 obj" or cross-reference entries
        if (line.matches(Regex("^\\d+\\s+\\d+\\s+obj$")) ||
            line.matches(Regex("^\\d+\\s+\\d+\\s+R$")) ||
            line.matches(Regex("^\\d{10}\\s+\\d{5}\\s+[fn]$"))
        ) {
            return false
        }

        // Filter out lines that are purely numbers/spacing (e.g. [0 0 612 792])
        if (line.all { it.isDigit() || it.isWhitespace() || it in "[]-.," }) {
            return false
        }

        // Filter out graphics and transformation matrix commands (e.g. 1 0 0 1 50 700 cm)
        if (line.matches(Regex("^[0-9.\\s-]+(cm|Tm|Td|TD|TL|Tz|Tr|rg|RG|re|w|q|Q)$"))) {
            return false
        }

        // Must have at least one alphabetic letter to be considered real text
        val hasLetter = line.any { it.isLetter() }
        if (!hasLetter) return false

        return true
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

            // Check if line is a bulleted or numbered list item
            val listItem = parseListItem(line, readingOrder)
            if (listItem != null) {
                nodes.add(listItem)
                readingOrder++
                i++
                continue
            }

            // Check if line is a standalone URL
            if (line.startsWith("http://") || line.startsWith("https://")) {
                nodes.add(
                    DocumentNode.Link(
                        readingOrder = readingOrder++,
                        text = line,
                        url = line
                    )
                )
                i++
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

    private fun parseListItem(line: String, readingOrder: Int): DocumentNode.ListItem? {
        val bulletRegex = Regex("^[•\\-*\\u2022\\u25E6\\u2043]\\s+(.*)")
        val bulletMatch = bulletRegex.find(line)
        if (bulletMatch != null) {
            return DocumentNode.ListItem(
                readingOrder = readingOrder,
                text = bulletMatch.groupValues[1].trim(),
                isOrdered = false,
                level = 0
            )
        }

        val numberedRegex = Regex("^([0-9]+)[.)]\\s+(.*)")
        val numberedMatch = numberedRegex.find(line)
        if (numberedMatch != null) {
            return DocumentNode.ListItem(
                readingOrder = readingOrder,
                text = numberedMatch.groupValues[2].trim(),
                isOrdered = true,
                level = 0
            )
        }

        return null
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

    private fun indexOfBytes(source: ByteArray, target: ByteArray, fromIndex: Int = 0): Int {
        if (target.isEmpty() || fromIndex >= source.size) return -1
        val max = source.size - target.size
        for (i in fromIndex..max) {
            var found = true
            for (j in target.indices) {
                if (source[i + j] != target[j]) {
                    found = false
                    break
                }
            }
            if (found) return i
        }
        return -1
    }
}
