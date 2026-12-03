package com.core.parser.spreadsheet

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.parser.api.DocumentSession
import com.core.parser.api.PagedDocumentParser
import com.core.parser.api.ParserException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

/**
 * Universal Streaming & Paged Spreadsheet Document Parser for CORE.
 * Dispatches parsing of:
 * - OpenXML Spreadsheet (.xlsx, .xlsm) via [XlsxWorkbookParser]
 * - Comma-Separated Values (.csv) & Tab-Separated Values (.tsv) via [CsvTsvParser]
 * - HTML-exported Excel tables (.xls with `<table>` markup) via streaming HTML table extraction
 *
 * Legacy binary BIFF/OLE2 `.xls` files fail cleanly with an explicit [ParserException].
 */
class SpreadsheetDocumentParser : PagedDocumentParser {

    override val engineName: String = "SPREADSHEET_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-excel",
        "text/csv",
        "text/tab-separated-values",
        "application/csv"
    )

    override fun canParse(mimeType: String): Boolean {
        val lower = mimeType.trim().lowercase(Locale.ROOT)
        return supportedMimeTypes.any { lower.contains(it) } ||
            lower.endsWith(".xlsx") ||
            lower.endsWith(".xlsm") ||
            lower.endsWith(".xls") ||
            lower.endsWith(".csv") ||
            lower.endsWith(".tsv")
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val bufferedStream = if (inputStream is BufferedInputStream) {
            inputStream
        } else {
            BufferedInputStream(inputStream, STREAM_BUFFER_SIZE)
        }

        val (peek, bytesRead) = peekHeader(bufferedStream, PEEK_BUFFER_BYTES)
        currentCoroutineContext().ensureActive()

        if (bytesRead >= 4 && isZipHeader(peek)) {
            return@withContext XlsxWorkbookParser.parse(bufferedStream)
        }

        if (bytesRead >= 4 && isOle2Header(peek)) {
            throw ParserException(UNSUPPORTED_BINARY_XLS_MESSAGE)
        }

        parseDelimitedOrHtmlTable(bufferedStream, peek, bytesRead)
    }

    override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val peek = ByteArray(PEEK_BUFFER_BYTES)
            val bytesRead = FileInputStream(file).use { fis ->
                readUpTo(fis, peek, peek.size)
            }
            currentCoroutineContext().ensureActive()

            if (bytesRead >= 4 && isZipHeader(peek)) {
                return@withContext XlsxWorkbookParser.openSession(file, engineName, mediaCacheDir)
            }

            if (bytesRead >= 4 && isOle2Header(peek)) {
                throw ParserException(UNSUPPORTED_BINARY_XLS_MESSAGE)
            }

            val bom = CsvTsvParser.detectBomFromHeader(peek, bytesRead)
            val peekText = decodePeekText(peek, bytesRead, bom)
            if (looksLikeHtmlTable(peekText)) {
                val rows = BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE).use { bis ->
                    val charset = CsvTsvParser.detectAndConsumeBom(bis)
                    val reader = BufferedReader(InputStreamReader(bis, charset), STREAM_BUFFER_SIZE)
                    parseHtmlTableStreaming(reader)
                }
                return@withContext HtmlTableDocumentSession(engineName, rows)
            }

            CsvTsvParser.openSession(file, engineName)
        }

    private suspend fun parseDelimitedOrHtmlTable(
        bufferedStream: BufferedInputStream,
        peek: ByteArray,
        bytesRead: Int
    ): List<DocumentNode> {
        currentCoroutineContext().ensureActive()
        val bom = CsvTsvParser.detectBomFromHeader(peek, bytesRead)
        val peekText = decodePeekText(peek, bytesRead, bom)

        if (looksLikeHtmlTable(peekText)) {
            val charset = CsvTsvParser.detectAndConsumeBom(bufferedStream)
            val reader = BufferedReader(InputStreamReader(bufferedStream, charset), STREAM_BUFFER_SIZE)
            val rows = parseHtmlTableStreaming(reader)
            return chunkTableRows(rows, includeSinglePageBreak = false)
        }

        return CsvTsvParser.parse(bufferedStream)
    }

    private fun peekHeader(stream: BufferedInputStream, maxBytes: Int): Pair<ByteArray, Int> {
        stream.mark(maxBytes + 64)
        val buf = ByteArray(maxBytes)
        val total = readUpTo(stream, buf, maxBytes)
        stream.reset()
        return buf to total
    }

    private fun readUpTo(stream: InputStream, buf: ByteArray, maxLen: Int): Int {
        var total = 0
        while (total < maxLen) {
            val n = stream.read(buf, total, maxLen - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun decodePeekText(
        peek: ByteArray,
        bytesRead: Int,
        bom: CsvTsvParser.BomDetection
    ): String {
        if (bytesRead <= bom.bomBytes) return ""
        return String(peek, bom.bomBytes, bytesRead - bom.bomBytes, bom.charset)
    }

    private fun looksLikeHtmlTable(peekText: String): Boolean {
        if (!peekText.contains("<table", ignoreCase = true)) return false
        val trimmed = peekText.trimStart()
        return peekText.contains("<tr", ignoreCase = true) ||
            peekText.contains("<td", ignoreCase = true) ||
            peekText.contains("<th", ignoreCase = true) ||
            trimmed.startsWith("<")
    }

    private fun isZipHeader(header: ByteArray): Boolean {
        return header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }

    private fun isOle2Header(header: ByteArray): Boolean {
        return header[0] == 0xD0.toByte() &&
            header[1] == 0xCF.toByte() &&
            header[2] == 0x11.toByte() &&
            header[3] == 0xE0.toByte()
    }

    private class HtmlTableDocumentSession(
        override val engineName: String,
        rows: List<TableRow>
    ) : DocumentSession {
        private val chunks: List<List<TableRow>> = if (rows.isEmpty()) {
            emptyList()
        } else {
            rows.chunked(CsvTsvParser.ROWS_PER_CHUNK)
        }

        override val totalPages: Int = chunks.size.coerceAtLeast(1)

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> {
            currentCoroutineContext().ensureActive()
            if (pageIndex !in 0 until totalPages) {
                throw IndexOutOfBoundsException("Invalid page index $pageIndex (totalPages=$totalPages)")
            }
            val nodes = mutableListOf<DocumentNode>()
            nodes.add(
                DocumentNode.PageBreak(
                    readingOrder = 0,
                    pageNumber = pageIndex + 1,
                    totalPages = totalPages
                )
            )
            if (chunks.isNotEmpty()) {
                nodes.add(
                    DocumentNode.Table(
                        readingOrder = 1,
                        rows = chunks[pageIndex]
                    )
                )
            }
            return nodes
        }

        override fun close() = Unit
    }

    private fun chunkTableRows(
        rows: List<TableRow>,
        includeSinglePageBreak: Boolean
    ): List<DocumentNode> {
        if (rows.isEmpty()) return emptyList()
        val chunks = rows.chunked(CsvTsvParser.ROWS_PER_CHUNK)
        if (chunks.size == 1 && !includeSinglePageBreak) {
            return listOf(DocumentNode.Table(readingOrder = 0, rows = chunks[0]))
        }
        val nodes = mutableListOf<DocumentNode>()
        var readingOrder = 0
        for ((idx, chunk) in chunks.withIndex()) {
            nodes.add(
                DocumentNode.PageBreak(
                    readingOrder = readingOrder++,
                    pageNumber = idx + 1,
                    totalPages = chunks.size
                )
            )
            nodes.add(
                DocumentNode.Table(
                    readingOrder = readingOrder++,
                    rows = chunk
                )
            )
        }
        return nodes
    }

    /**
     * Streaming O(N) HTML table extractor over [BufferedReader] with zero full-file string allocation.
     */
    private suspend fun parseHtmlTableStreaming(reader: BufferedReader): List<TableRow> {
        val rows = mutableListOf<TableRow>()
        var currentRow: MutableList<TableCell>? = null
        var inCell = false
        var cellIsHeader = false
        var cellColSpan = 1
        var cellRowSpan = 1
        val cellText = StringBuilder()
        var ignoredTagDepth = 0
        var charCount = 0

        fun finishCell() {
            if (!inCell) return
            val decoded = decodeHtmlEntities(cellText.toString()).trim()
            currentRow?.add(
                TableCell(
                    text = decoded,
                    isHeader = cellIsHeader,
                    colSpan = cellColSpan,
                    rowSpan = cellRowSpan,
                    alignment = TextAlignment.LEFT,
                    isBold = cellIsHeader
                )
            )
            cellText.setLength(0)
            inCell = false
        }

        fun finishRow() {
            finishCell()
            val row = currentRow
            if (row != null && row.isNotEmpty()) {
                rows.add(TableRow(cells = row))
            }
            currentRow = null
        }

        while (true) {
            val chInt = reader.read()
            if (chInt == -1) break
            charCount++
            if (charCount % 8192 == 0) {
                currentCoroutineContext().ensureActive()
            }
            val ch = chInt.toChar()

            if (ch == '<') {
                val tagContent = readUntilChar(reader, '>')
                val trimmedTag = tagContent.trim()
                if (trimmedTag.startsWith("!--")) {
                    continue
                }
                val isClosing = trimmedTag.startsWith("/")
                val tagName = trimmedTag
                    .removePrefix("/")
                    .takeWhile { !it.isWhitespace() && it != '/' }
                    .lowercase(Locale.ROOT)

                if (tagName == "script" || tagName == "style") {
                    if (isClosing) {
                        if (ignoredTagDepth > 0) ignoredTagDepth--
                    } else if (!trimmedTag.endsWith("/")) {
                        ignoredTagDepth++
                    }
                    continue
                }
                if (ignoredTagDepth > 0) continue

                when (tagName) {
                    "tr" -> {
                        if (isClosing) {
                            finishRow()
                        } else {
                            finishRow()
                            currentRow = mutableListOf()
                        }
                    }
                    "td", "th" -> {
                        if (isClosing) {
                            finishCell()
                        } else {
                            finishCell()
                            if (currentRow == null) currentRow = mutableListOf()
                            inCell = true
                            cellIsHeader = (tagName == "th")
                            cellColSpan = extractHtmlIntAttr(trimmedTag, "colspan").coerceAtLeast(1)
                            cellRowSpan = extractHtmlIntAttr(trimmedTag, "rowspan").coerceAtLeast(1)
                            cellText.setLength(0)
                        }
                    }
                    "br", "p", "div" -> {
                        if (inCell && cellText.isNotEmpty() && !cellText.last().isWhitespace()) {
                            cellText.append(' ')
                        }
                    }
                }
            } else if (inCell && ignoredTagDepth == 0) {
                if (cellText.length < 16_384) {
                    cellText.append(ch)
                }
            }
        }

        finishRow()

        if (rows.isNotEmpty() && rows.none { row -> row.cells.any { it.isHeader } }) {
            rows[0] = TableRow(rows[0].cells.map { it.copy(isHeader = true, isBold = true) })
        }

        return rows
    }

    private fun readUntilChar(reader: BufferedReader, terminator: Char): String {
        val sb = StringBuilder()
        while (sb.length < 4096) {
            val c = reader.read()
            if (c == -1 || c.toChar() == terminator) break
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    private fun extractHtmlIntAttr(tagContent: String, attrName: String): Int {
        val lower = tagContent.lowercase(Locale.ROOT)
        val idx = lower.indexOf(attrName)
        if (idx < 0) return 1
        var i = idx + attrName.length
        while (i < tagContent.length && (tagContent[i].isWhitespace() || tagContent[i] == '=')) {
            i++
        }
        if (i < tagContent.length && (tagContent[i] == '"' || tagContent[i] == '\'')) {
            i++
        }
        val start = i
        while (i < tagContent.length && tagContent[i].isDigit()) {
            i++
        }
        return if (i > start) tagContent.substring(start, i).toIntOrNull() ?: 1 else 1
    }

    private fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        return input
            .replace("&nbsp;", " ", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true)
            .replace("&lt;", "<", ignoreCase = true)
            .replace("&gt;", ">", ignoreCase = true)
            .replace("&quot;", "\"", ignoreCase = true)
            .replace("&#39;", "'")
            .replace("&apos;", "'", ignoreCase = true)
    }

    private companion object {
        const val PEEK_BUFFER_BYTES = 8_192
        const val STREAM_BUFFER_SIZE = 16_384
        const val UNSUPPORTED_BINARY_XLS_MESSAGE =
            "Legacy binary .xls spreadsheets are not supported. Please convert to .xlsx or .csv."
    }
}
