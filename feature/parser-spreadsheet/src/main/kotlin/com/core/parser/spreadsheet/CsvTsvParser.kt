package com.core.parser.spreadsheet

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.parser.api.DocumentSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Streaming RFC 4180 compliant CSV and TSV parser with cooperative cancellation,
 * safe lookahead on arbitrarily long header lines, unclosed-quote recovery,
 * 200-row table chunking, and O(1)-seek [DocumentSession] pagination.
 */
object CsvTsvParser {

    private val NUMERIC_REGEX = Regex("^[+-]?[\\$€£₹¥]?\\s*[0-9]+([.,][0-9]+)?\\s*[%]?$")

    internal const val ROWS_PER_CHUNK = 200
    internal const val MAX_QUOTED_CELL_CHARS = 8_192
    internal const val MAX_QUOTED_CELL_NEWLINES = 10
    private const val MAX_UNQUOTED_CELL_CHARS = 65_536
    private const val DETECT_MARK_LIMIT = 65_536
    private const val DETECT_PREVIEW_CHARS = 16_384
    private const val STREAM_BUFFER_SIZE = 16_384

    internal data class BomDetection(
        val charset: Charset,
        val bomBytes: Int
    )

    internal fun detectBomFromHeader(header: ByteArray, length: Int): BomDetection {
        if (length >= 3 &&
            header[0] == 0xEF.toByte() &&
            header[1] == 0xBB.toByte() &&
            header[2] == 0xBF.toByte()
        ) {
            return BomDetection(StandardCharsets.UTF_8, 3)
        }
        if (length >= 2 &&
            header[0] == 0xFF.toByte() &&
            header[1] == 0xFE.toByte()
        ) {
            return BomDetection(StandardCharsets.UTF_16LE, 2)
        }
        if (length >= 2 &&
            header[0] == 0xFE.toByte() &&
            header[1] == 0xFF.toByte()
        ) {
            return BomDetection(StandardCharsets.UTF_16BE, 2)
        }
        return BomDetection(StandardCharsets.UTF_8, 0)
    }

    internal fun detectAndConsumeBom(bis: BufferedInputStream): Charset {
        bis.mark(8)
        val header = ByteArray(3)
        var read = 0
        while (read < header.size) {
            val n = bis.read(header, read, header.size - read)
            if (n <= 0) break
            read += n
        }
        bis.reset()

        val bom = detectBomFromHeader(header, read)
        if (bom.bomBytes > 0) {
            skipExact(bis, bom.bomBytes.toLong())
        }
        return bom.charset
    }

    private fun skipExact(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (stream.read() == -1) break
                remaining--
            }
        }
    }

    suspend fun parse(
        inputStream: InputStream,
        preferredDelimiter: Char? = null,
        startReadingOrder: Int = 0
    ): List<DocumentNode> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val bis = if (inputStream is BufferedInputStream) {
            inputStream
        } else {
            BufferedInputStream(inputStream, STREAM_BUFFER_SIZE)
        }
        val charset = detectAndConsumeBom(bis)
        val reader = BufferedReader(InputStreamReader(bis, charset), STREAM_BUFFER_SIZE)

        val effectiveDelimiter = preferredDelimiter ?: detectDelimiter(reader)

        val nodes = mutableListOf<DocumentNode>()
        val pageBreakIndices = mutableListOf<Int>()
        var readingOrder = startReadingOrder
        var chunkIndex = 0
        var totalRowsSeen = 0
        val chunkBuffer = ArrayList<List<String>>(ROWS_PER_CHUNK)
        var pendingChunkToEmit: List<List<String>>? = null

        fun emitChunk(rows: List<List<String>>, includePageBreak: Boolean) {
            val tableRows = buildTableRows(rows, hasHeaderInFirstRow = (chunkIndex == 0))
            if (tableRows.isEmpty()) return
            if (includePageBreak) {
                pageBreakIndices.add(nodes.size)
                nodes.add(
                    DocumentNode.PageBreak(
                        readingOrder = readingOrder++,
                        pageNumber = chunkIndex + 1,
                        totalPages = chunkIndex + 1
                    )
                )
            }
            nodes.add(
                DocumentNode.Table(
                    readingOrder = readingOrder++,
                    rows = tableRows
                )
            )
            chunkIndex++
        }

        parseReaderRows(
            reader = reader,
            delimiter = effectiveDelimiter,
            stripLeadingBomChar = true
        ) { row ->
            totalRowsSeen++
            if (totalRowsSeen % 250 == 0) {
                currentCoroutineContext().ensureActive()
            }
            if (pendingChunkToEmit != null) {
                // We now know there is at least a second chunk, so PageBreaks are emitted before each chunk.
                emitChunk(pendingChunkToEmit!!, includePageBreak = true)
                pendingChunkToEmit = null
            }
            chunkBuffer.add(row)
            if (chunkBuffer.size >= ROWS_PER_CHUNK) {
                pendingChunkToEmit = chunkBuffer.toList()
                chunkBuffer.clear()
            }
        }

        if (pendingChunkToEmit != null) {
            // If chunkBuffer is empty and chunkIndex == 0, there is only 1 chunk (<= 200 rows)
            val hasMultipleChunks = chunkIndex > 0 || chunkBuffer.isNotEmpty()
            emitChunk(pendingChunkToEmit!!, includePageBreak = hasMultipleChunks)
            pendingChunkToEmit = null
        }

        if (chunkBuffer.isNotEmpty()) {
            val hasMultipleChunks = chunkIndex > 0
            emitChunk(chunkBuffer.toList(), includePageBreak = hasMultipleChunks)
            chunkBuffer.clear()
        }

        if (nodes.isEmpty()) {
            return@withContext emptyList()
        }

        if (pageBreakIndices.isNotEmpty()) {
            val totalPages = chunkIndex.coerceAtLeast(1)
            for (idx in pageBreakIndices) {
                val pb = nodes[idx] as DocumentNode.PageBreak
                nodes[idx] = pb.copy(totalPages = totalPages)
            }
        }

        nodes
    }

    suspend fun openSession(
        file: File,
        engineName: String = "SPREADSHEET_PARSER"
    ): DocumentSession = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val (charset, bomBytes) = FileInputStream(file).use { fis ->
            val header = ByteArray(3)
            val read = fis.read(header)
            detectBomFromHeader(header, read)
        }

        val bomOffset = bomBytes.toLong()
        val effectiveDelimiter = BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE).use { bis ->
            skipExact(bis, bomOffset)
            val reader = BufferedReader(InputStreamReader(bis, charset), STREAM_BUFFER_SIZE)
            detectDelimiter(reader)
        }

        val pageRanges = indexPageRanges(
            file = file,
            charset = charset,
            bomOffset = bomOffset,
            delimiter = effectiveDelimiter
        )

        CsvDocumentSession(
            engineName = engineName,
            file = file,
            charset = charset,
            delimiter = effectiveDelimiter,
            pageRanges = pageRanges
        )
    }

    private data class CsvPageRange(
        val startOffset: Long,
        val endOffset: Long
    )

    private class CsvDocumentSession(
        override val engineName: String,
        private val file: File,
        private val charset: Charset,
        private val delimiter: Char,
        private val pageRanges: List<CsvPageRange>
    ) : DocumentSession {

        override val totalPages: Int = pageRanges.size.coerceAtLeast(1)

        override val pageTitles: List<String> = if (pageRanges.isEmpty()) {
            listOf("Rows 1-1")
        } else {
            List(pageRanges.size) { idx ->
                val startRow = idx * ROWS_PER_CHUNK + 1
                val endRow = (idx + 1) * ROWS_PER_CHUNK
                "Rows $startRow-$endRow"
            }
        }

        @Volatile
        private var closed = false

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            check(!closed) { "DocumentSession is closed" }
            if (pageIndex !in 0 until totalPages) {
                throw IndexOutOfBoundsException("Invalid CSV page index $pageIndex (totalPages=$totalPages)")
            }

            val nodes = mutableListOf<DocumentNode>()
            nodes.add(
                DocumentNode.PageBreak(
                    readingOrder = 0,
                    pageNumber = pageIndex + 1,
                    totalPages = totalPages
                )
            )

            if (pageRanges.isEmpty()) {
                return@withContext nodes
            }

            val range = pageRanges[pageIndex]
            val byteLength = (range.endOffset - range.startOffset).coerceAtLeast(0L)
            if (byteLength == 0L) {
                return@withContext nodes
            }

            val rows = mutableListOf<List<String>>()
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(range.startOffset)
                val boundedStream = BoundedRafInputStream(raf, byteLength)
                val reader = BufferedReader(InputStreamReader(boundedStream, charset), STREAM_BUFFER_SIZE)
                parseReaderRows(
                    reader = reader,
                    delimiter = delimiter,
                    stripLeadingBomChar = (pageIndex == 0)
                ) { row ->
                    rows.add(row)
                }
            }

            val tableRows = buildTableRows(rows, hasHeaderInFirstRow = (pageIndex == 0))
            if (tableRows.isNotEmpty()) {
                nodes.add(
                    DocumentNode.Table(
                        readingOrder = 1,
                        rows = tableRows
                    )
                )
            }
            nodes
        }

        override fun close() {
            closed = true
        }
    }

    private class BoundedRafInputStream(
        private val raf: RandomAccessFile,
        private var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = raf.read()
            if (b != -1) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = raf.read(b, off, toRead)
            if (n > 0) remaining -= n
            return n
        }
    }

    private suspend fun indexPageRanges(
        file: File,
        charset: Charset,
        bomOffset: Long,
        delimiter: Char
    ): List<CsvPageRange> {
        val fileLength = file.length()
        if (fileLength <= bomOffset) {
            return emptyList()
        }

        val isUtf16Le = charset == StandardCharsets.UTF_16LE
        val isUtf16Be = charset == StandardCharsets.UTF_16BE
        val isUtf16 = isUtf16Le || isUtf16Be

        val ranges = mutableListOf<CsvPageRange>()
        BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE).use { bis ->
            skipExact(bis, bomOffset)

            var currentOffset = bomOffset
            var pageStartOffset = bomOffset
            var pushedCodeUnit = -1
            var pushedUnitBytes = 0

            fun nextUnit(): Int {
                if (pushedCodeUnit != -1) {
                    val c = pushedCodeUnit
                    currentOffset += pushedUnitBytes
                    pushedCodeUnit = -1
                    pushedUnitBytes = 0
                    return c
                }
                return if (!isUtf16) {
                    val b = bis.read()
                    if (b != -1) currentOffset += 1L
                    b
                } else {
                    val b0 = bis.read()
                    if (b0 == -1) return -1
                    val b1 = bis.read()
                    if (b1 == -1) {
                        currentOffset += 1L
                        return -1
                    }
                    currentOffset += 2L
                    if (isUtf16Le) (b1 shl 8) or b0 else (b0 shl 8) or b1
                }
            }

            fun pushBackUnit(unit: Int) {
                val unitSize = if (isUtf16) 2 else 1
                pushedCodeUnit = unit
                pushedUnitBytes = unitSize
                currentOffset -= unitSize.toLong()
            }

            var inQuotes = false
            var rowHasNonBlank = false
            var cellCharCount = 0
            var newlinesInQuote = 0
            var rowsInCurrentPage = 0
            var totalRows = 0
            var firstUnit = true

            while (true) {
                val unit = nextUnit()
                if (unit == -1) break

                if (firstUnit) {
                    firstUnit = false
                    if (isUtf16 && unit == 0xFEFF) {
                        pageStartOffset = currentOffset
                        continue
                    }
                }

                // For single-byte/UTF-8, any byte >= 0x80 is part of a non-whitespace UTF-8 character.
                val ch = if (!isUtf16 && unit >= 0x80) '\u0080' else unit.toChar()

                if (inQuotes) {
                    if (ch == '"') {
                        val next = nextUnit()
                        if (next != -1 && next.toChar() == '"') {
                            rowHasNonBlank = true
                            cellCharCount++
                        } else {
                            if (next != -1) pushBackUnit(next)
                            inQuotes = false
                            newlinesInQuote = 0
                            continue
                        }
                    } else if (ch == '\n' || ch == '\r') {
                        if (ch == '\r') {
                            val next = nextUnit()
                            if (next != -1 && next.toChar() != '\n') {
                                pushBackUnit(next)
                            }
                        }
                        newlinesInQuote++
                        if (newlinesInQuote > MAX_QUOTED_CELL_NEWLINES) {
                            inQuotes = false
                            newlinesInQuote = 0
                            cellCharCount = 0
                            if (rowHasNonBlank) {
                                rowsInCurrentPage++
                                totalRows++
                                if (totalRows % 250 == 0) currentCoroutineContext().ensureActive()
                                if (rowsInCurrentPage >= ROWS_PER_CHUNK) {
                                    ranges.add(CsvPageRange(pageStartOffset, currentOffset))
                                    pageStartOffset = currentOffset
                                    rowsInCurrentPage = 0
                                }
                                rowHasNonBlank = false
                            }
                            continue
                        }
                        cellCharCount++
                    } else {
                        if (!ch.isWhitespace()) rowHasNonBlank = true
                        cellCharCount++
                        if (cellCharCount >= MAX_QUOTED_CELL_CHARS) {
                            inQuotes = false
                            newlinesInQuote = 0
                        }
                    }
                } else {
                    if (ch == '"') {
                        inQuotes = true
                        newlinesInQuote = 0
                    } else if (ch == delimiter) {
                        cellCharCount = 0
                    } else if (ch == '\n' || ch == '\r') {
                        if (ch == '\r') {
                            val next = nextUnit()
                            if (next != -1 && next.toChar() != '\n') {
                                pushBackUnit(next)
                            }
                        }
                        cellCharCount = 0
                        if (rowHasNonBlank) {
                            rowsInCurrentPage++
                            totalRows++
                            if (totalRows % 250 == 0) currentCoroutineContext().ensureActive()
                            if (rowsInCurrentPage >= ROWS_PER_CHUNK) {
                                ranges.add(CsvPageRange(pageStartOffset, currentOffset))
                                pageStartOffset = currentOffset
                                rowsInCurrentPage = 0
                            }
                            rowHasNonBlank = false
                        }
                    } else {
                        if (!ch.isWhitespace()) rowHasNonBlank = true
                        cellCharCount++
                    }
                }
            }

            if (rowHasNonBlank || (rowsInCurrentPage > 0 && currentOffset > pageStartOffset)) {
                if (currentOffset > pageStartOffset) {
                    ranges.add(CsvPageRange(pageStartOffset, currentOffset))
                }
            }
        }
        return ranges
    }

    private suspend fun parseReaderRows(
        reader: BufferedReader,
        delimiter: Char,
        stripLeadingBomChar: Boolean,
        onRow: suspend (List<String>) -> Unit
    ) {
        val currentRow = mutableListOf<String>()
        val currentField = StringBuilder()
        var inQuotes = false
        var newlinesInQuote = 0
        var pushedBack = -1
        var isFirstChar = stripLeadingBomChar

        fun nextCharInt(): Int {
            if (pushedBack != -1) {
                val c = pushedBack
                pushedBack = -1
                return c
            }
            return reader.read()
        }

        suspend fun flushRowIfNonBlank() {
            currentRow.add(currentField.toString().trim())
            currentField.setLength(0)
            if (currentRow.any { it.isNotBlank() }) {
                onRow(currentRow.toList())
            }
            currentRow.clear()
        }

        while (true) {
            val intChar = nextCharInt()
            if (intChar == -1) break
            val ch = intChar.toChar()

            if (isFirstChar) {
                isFirstChar = false
                if (ch == '\uFEFF') {
                    continue
                }
            }

            if (inQuotes) {
                if (ch == '"') {
                    val next = nextCharInt()
                    if (next != -1 && next.toChar() == '"') {
                        if (currentField.length < MAX_QUOTED_CELL_CHARS) {
                            currentField.append('"')
                        }
                    } else {
                        if (next != -1) pushedBack = next
                        inQuotes = false
                        newlinesInQuote = 0
                    }
                } else if (ch == '\n' || ch == '\r') {
                    if (ch == '\r') {
                        val next = nextCharInt()
                        if (next != -1 && next.toChar() != '\n') {
                            pushedBack = next
                        }
                    }
                    newlinesInQuote++
                    if (newlinesInQuote > MAX_QUOTED_CELL_NEWLINES) {
                        // Recover from unclosed quote by closing the stuck row cleanly
                        inQuotes = false
                        newlinesInQuote = 0
                        flushRowIfNonBlank()
                    } else if (currentField.length < MAX_QUOTED_CELL_CHARS) {
                        currentField.append('\n')
                    }
                } else {
                    if (currentField.length < MAX_QUOTED_CELL_CHARS) {
                        currentField.append(ch)
                    }
                    if (currentField.length >= MAX_QUOTED_CELL_CHARS) {
                        // Unclosed quote length guard: drop back to unquoted parsing so subsequent
                        // delimiters/newlines split normally instead of consuming the rest of the file.
                        inQuotes = false
                        newlinesInQuote = 0
                    }
                }
            } else {
                if (ch == '"') {
                    inQuotes = true
                    newlinesInQuote = 0
                } else if (ch == delimiter) {
                    currentRow.add(currentField.toString().trim())
                    currentField.setLength(0)
                } else if (ch == '\n' || ch == '\r') {
                    if (ch == '\r') {
                        val next = nextCharInt()
                        if (next != -1 && next.toChar() != '\n') {
                            pushedBack = next
                        }
                    }
                    flushRowIfNonBlank()
                } else {
                    if (currentField.length < MAX_UNQUOTED_CELL_CHARS) {
                        currentField.append(ch)
                    }
                }
            }
        }

        if (currentField.isNotEmpty() || currentRow.isNotEmpty()) {
            flushRowIfNonBlank()
        }
    }

    private fun buildTableRows(
        rawRows: List<List<String>>,
        hasHeaderInFirstRow: Boolean
    ): List<TableRow> {
        if (rawRows.isEmpty()) return emptyList()

        val firstCol = rawRows.minOf { row ->
            val index = row.indexOfFirst { it.isNotBlank() }
            if (index < 0) Int.MAX_VALUE else index
        }
        val lastCol = rawRows.maxOf { row -> row.indexOfLast { it.isNotBlank() } }
        if (firstCol == Int.MAX_VALUE || lastCol < firstCol) return emptyList()

        return rawRows.mapIndexed { rowIndex, rowFields ->
            val isHeader = hasHeaderInFirstRow && (rowIndex == 0)
            val cells = (firstCol..lastCol).map { colIndex ->
                val text = rowFields.getOrNull(colIndex) ?: ""
                val alignment = if (isHeader || !NUMERIC_REGEX.matches(text.trim())) {
                    TextAlignment.LEFT
                } else {
                    TextAlignment.RIGHT
                }
                TableCell(
                    text = text,
                    isHeader = isHeader,
                    colSpan = 1,
                    rowSpan = 1,
                    alignment = alignment,
                    isBold = isHeader
                )
            }
            TableRow(cells = cells)
        }
    }

    /**
     * Safely peeks at most [DETECT_PREVIEW_CHARS] (< [DETECT_MARK_LIMIT]) so `BufferedReader.reset()`
     * never throws `IOException: Mark invalid`, even when the first line exceeds 64 KB.
     */
    internal fun detectDelimiter(reader: BufferedReader): Char {
        if (!reader.markSupported()) return ','
        reader.mark(DETECT_MARK_LIMIT)
        val preview = CharArray(DETECT_PREVIEW_CHARS)
        var readCount = 0
        try {
            while (readCount < preview.size) {
                val n = reader.read(preview, readCount, preview.size - readCount)
                if (n <= 0) break
                readCount += n
            }
        } finally {
            try {
                reader.reset()
            } catch (_: IOException) {
            }
        }

        if (readCount <= 0) return ','

        val sampleText = String(preview, 0, readCount)
        val lines = sampleText.lines().filter { it.isNotBlank() }.take(5)
        if (lines.isEmpty()) return ','

        val commaCounts = lines.map { countUnquoted(it, ',') }
        val tabCounts = lines.map { countUnquoted(it, '\t') }
        val semicolonCounts = lines.map { countUnquoted(it, ';') }
        val pipeCounts = lines.map { countUnquoted(it, '|') }

        val avgTab = tabCounts.average()
        val avgComma = commaCounts.average()
        val avgSemicolon = semicolonCounts.average()
        val avgPipe = pipeCounts.average()

        return when {
            avgTab >= 1.0 && avgTab >= avgComma -> '\t'
            avgSemicolon >= 1.0 && avgSemicolon > avgComma -> ';'
            avgPipe >= 1.0 && avgPipe > avgComma -> '|'
            else -> ','
        }
    }

    private fun countUnquoted(line: String, target: Char): Int {
        var count = 0
        var inQuotes = false
        for (ch in line) {
            if (ch == '"') {
                inQuotes = !inQuotes
            } else if (ch == target && !inQuotes) {
                count++
            }
        }
        return count
    }
}
