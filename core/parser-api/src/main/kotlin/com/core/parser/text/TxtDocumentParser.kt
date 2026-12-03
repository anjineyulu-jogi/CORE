package com.core.parser.text

import com.core.model.DocumentNode
import com.core.parser.api.DocumentSession
import com.core.parser.api.PagedDocumentParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Streaming and paged Plain Text (.txt, .log) document parser.
 * - Detects and strips UTF-8 and UTF-16LE/BE BOMs.
 * - Prevents punctuation/number lines from being misclassified as ALL-CAPS headings.
 * - Splits unbroken dense logs/paragraphs at <= 2,000 chars / <= 25 lines.
 * - Supports O(1) indexed virtual paging via [PagedDocumentParser].
 */
class TxtDocumentParser : PagedDocumentParser {
    override val engineName: String = "TXT_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "text/plain"
    )

    override fun canParse(mimeType: String): Boolean {
        val lower = mimeType.lowercase()
        return supportedMimeTypes.any { lower.contains(it) } ||
            lower.endsWith(".txt") ||
            lower.endsWith(".log")
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        val bis = if (inputStream.markSupported()) inputStream else BufferedInputStream(inputStream, 16_384)
        val (charset, _) = detectBomAndConsume(bis)
        val reader = BufferedReader(InputStreamReader(bis, charset), 16_384)

        val nodes = mutableListOf<DocumentNode>()
        val pageBreakIndices = mutableListOf<Int>()
        var readingOrder = 0
        var pageNumber = 1
        var nodesInPage = 0
        var charsInPage = 0

        pageBreakIndices.add(nodes.size)
        nodes.add(DocumentNode.PageBreak(readingOrder = readingOrder++, pageNumber = 1, totalPages = 1))

        fun maybeAddPageBreak() {
            if (nodesInPage >= NODES_PER_PAGE || charsInPage >= CHARS_PER_PAGE) {
                pageNumber++
                pageBreakIndices.add(nodes.size)
                nodes.add(
                    DocumentNode.PageBreak(
                        readingOrder = readingOrder++,
                        pageNumber = pageNumber,
                        totalPages = pageNumber
                    )
                )
                nodesInPage = 0
                charsInPage = 0
            }
        }

        parseReaderToNodes(
            reader = reader,
            stripLeadingBom = true,
            onNode = { node, charCost ->
                maybeAddPageBreak()
                val indexedNode = assignReadingOrder(node, readingOrder++)
                nodes.add(indexedNode)
                nodesInPage++
                charsInPage += charCost
            }
        )

        val totalPagesCalculated = pageNumber.coerceAtLeast(1)
        for (idx in pageBreakIndices) {
            val pb = nodes[idx] as DocumentNode.PageBreak
            nodes[idx] = pb.copy(totalPages = totalPagesCalculated)
        }
        nodes
    }

    override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession =
        withContext(Dispatchers.IO) {
            val (charset, bomOffset) = FileInputStream(file).use { fis ->
                val header = ByteArray(3)
                val read = fis.read(header)
                detectCharsetFromHeader(header, read)
            }

            val slices = buildPageIndex(file, charset, bomOffset)
            TxtDocumentSession(
                engineName = engineName,
                file = file,
                charset = charset,
                slices = slices
            )
        }

    private suspend fun buildPageIndex(
        file: File,
        charset: Charset,
        bomOffset: Long
    ): List<PageSlice> {
        val fileLength = file.length()
        if (fileLength <= bomOffset) {
            return listOf(PageSlice(bomOffset, bomOffset))
        }

        val isUtf16 = charset == StandardCharsets.UTF_16LE || charset == StandardCharsets.UTF_16BE
        val isUtf16Le = charset == StandardCharsets.UTF_16LE
        val slices = mutableListOf<PageSlice>()

        BufferedInputStream(FileInputStream(file), INDEX_READ_BUFFER).use { bis ->
            if (bomOffset > 0) {
                var skipped = 0L
                while (skipped < bomOffset) {
                    val s = bis.skip(bomOffset - skipped)
                    if (s <= 0) break
                    skipped += s
                }
            }

            var pageStartOffset = bomOffset
            var fileOffset = bomOffset
            var lineStartOffset = bomOffset
            var lineCharCount = 0
            var lineHasNonWs = false
            var firstChar = 0
            var secondChar = 0

            var paraLines = 0
            var paraChars = 0
            var pageNodes = 0
            var pageChars = 0

            fun finishParagraph() {
                if (paraChars > 0) {
                    pageNodes++
                    paraLines = 0
                    paraChars = 0
                }
            }

            fun maybeBreakPageBefore(boundaryOffset: Long) {
                if (boundaryOffset > pageStartOffset &&
                    (pageNodes >= NODES_PER_PAGE || pageChars >= CHARS_PER_PAGE)
                ) {
                    slices.add(PageSlice(pageStartOffset, boundaryOffset))
                    pageStartOffset = boundaryOffset
                    pageNodes = 0
                    pageChars = 0
                }
            }

            fun onLineComplete(lineEndOffset: Long) {
                if (!lineHasNonWs) {
                    finishParagraph()
                } else {
                    val isStandalone = isLikelyStandaloneStart(firstChar, secondChar) ||
                        lineCharCount in 3..60
                    if (isStandalone) {
                        finishParagraph()
                        maybeBreakPageBefore(lineStartOffset)
                        pageNodes++
                        pageChars += lineCharCount
                    } else {
                        if (paraLines >= MAX_PARAGRAPH_LINES ||
                            paraChars + 1 + lineCharCount > MAX_PARAGRAPH_CHARS
                        ) {
                            finishParagraph()
                            maybeBreakPageBefore(lineStartOffset)
                        }
                        paraLines++
                        paraChars += if (paraChars == 0) lineCharCount else 1 + lineCharCount
                        pageChars += lineCharCount
                    }
                }
                lineStartOffset = lineEndOffset
                lineCharCount = 0
                lineHasNonWs = false
                firstChar = 0
                secondChar = 0
            }

            val buf = ByteArray(INDEX_READ_BUFFER)
            var pendingCarry = -1 // For UTF-16 odd byte across buffer boundaries

            while (true) {
                currentCoroutineContext().ensureActive()
                val read = bis.read(buf)
                if (read <= 0) break

                if (!isUtf16) {
                    var i = 0
                    while (i < read) {
                        val b = buf[i].toInt() and 0xFF
                        if (b == 0x0A) { // '\n'
                            fileOffset++
                            i++
                            onLineComplete(fileOffset)
                            continue
                        }

                        // Count non-continuation UTF-8 bytes as characters
                        val isLeadingOrAscii = (b and 0xC0) != 0x80
                        if (isLeadingOrAscii) {
                            if (lineCharCount >= MAX_PARAGRAPH_CHARS) {
                                finishParagraph()
                                maybeBreakPageBefore(fileOffset)
                                pageNodes++
                                pageChars += lineCharCount
                                lineStartOffset = fileOffset
                                lineCharCount = 0
                                lineHasNonWs = false
                                firstChar = 0
                                secondChar = 0
                            }
                            if (b > 0x20) {
                                if (!lineHasNonWs) {
                                    firstChar = b
                                } else if (secondChar == 0) {
                                    secondChar = b
                                }
                                lineHasNonWs = true
                            }
                            lineCharCount++
                        }
                        fileOffset++
                        i++
                    }
                } else {
                    var i = 0
                    while (i < read) {
                        val b0: Int
                        val b1: Int
                        if (pendingCarry >= 0) {
                            b0 = pendingCarry
                            b1 = buf[i].toInt() and 0xFF
                            pendingCarry = -1
                            i++
                        } else if (i + 1 < read) {
                            b0 = buf[i].toInt() and 0xFF
                            b1 = buf[i + 1].toInt() and 0xFF
                            i += 2
                        } else {
                            pendingCarry = buf[i].toInt() and 0xFF
                            break
                        }

                        val codeUnit = if (isUtf16Le) (b1 shl 8) or b0 else (b0 shl 8) or b1
                        fileOffset += 2
                        if (codeUnit == 0x0A) {
                            onLineComplete(fileOffset)
                            continue
                        }
                        if (lineCharCount >= MAX_PARAGRAPH_CHARS) {
                            val splitAt = fileOffset - 2
                            finishParagraph()
                            maybeBreakPageBefore(splitAt)
                            pageNodes++
                            pageChars += lineCharCount
                            lineStartOffset = splitAt
                            lineCharCount = 0
                            lineHasNonWs = false
                            firstChar = 0
                            secondChar = 0
                        }
                        if (codeUnit > 0x20) {
                            if (!lineHasNonWs) {
                                firstChar = codeUnit
                            } else if (secondChar == 0) {
                                secondChar = codeUnit
                            }
                            lineHasNonWs = true
                        }
                        lineCharCount++
                    }
                }
            }

            if (lineCharCount > 0 && lineHasNonWs) {
                onLineComplete(fileLength)
            }
            finishParagraph()

            if (pageStartOffset < fileLength || slices.isEmpty()) {
                slices.add(PageSlice(pageStartOffset, fileLength))
            }
        }

        return slices
    }

    private fun isLikelyStandaloneStart(firstChar: Int, secondChar: Int): Boolean {
        return firstChar == '#'.code ||
            (firstChar == '-'.code && secondChar == ' '.code) ||
            (firstChar == '*'.code && secondChar == ' '.code) ||
            firstChar == '•'.code ||
            (firstChar in '0'.code..'9'.code)
    }

    private class TxtDocumentSession(
        override val engineName: String,
        private val file: File,
        private val charset: Charset,
        private val slices: List<PageSlice>
    ) : DocumentSession {
        override val totalPages: Int = slices.size.coerceAtLeast(1)

        private val rafLock = Any()
        private val raf: RandomAccessFile = RandomAccessFile(file, "r")

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> = withContext(Dispatchers.IO) {
            if (pageIndex !in 0 until totalPages) {
                throw IndexOutOfBoundsException("pageIndex=$pageIndex out of bounds for totalPages=$totalPages")
            }
            currentCoroutineContext().ensureActive()

            val slice = slices[pageIndex]
            val byteCount = (slice.endByte - slice.startByte).coerceAtLeast(0L).toInt()
            val nodes = mutableListOf<DocumentNode>()
            var readingOrder = 0
            nodes.add(
                DocumentNode.PageBreak(
                    readingOrder = readingOrder++,
                    pageNumber = pageIndex + 1,
                    totalPages = totalPages
                )
            )

            if (byteCount == 0) {
                return@withContext nodes
            }

            val bytes = ByteArray(byteCount)
            synchronized(rafLock) {
                raf.seek(slice.startByte)
                raf.readFully(bytes)
            }

            currentCoroutineContext().ensureActive()
            val reader = BufferedReader(
                InputStreamReader(ByteArrayInputStream(bytes), charset),
                8_192
            )
            parseReaderToNodes(
                reader = reader,
                stripLeadingBom = pageIndex == 0,
                onNode = { node, _ ->
                    nodes.add(assignReadingOrder(node, readingOrder++))
                }
            )
            nodes
        }

        override fun close() {
            synchronized(rafLock) {
                raf.close()
            }
        }
    }

    private data class PageSlice(
        val startByte: Long,
        val endByte: Long
    )

    private companion object {
        const val MAX_PARAGRAPH_CHARS = 2_000
        const val MAX_PARAGRAPH_LINES = 25
        const val NODES_PER_PAGE = 25
        const val CHARS_PER_PAGE = 4_096
        const val INDEX_READ_BUFFER = 65_536
        const val CANCEL_CHECK_INTERVAL = 64

        val ORDERED_LIST_REGEX = Regex("^\\d+\\.\\s+.*")

        fun isAllCapsHeading(text: String): Boolean {
            return text.length in 3..60 &&
                text.any { it.isLetter() } &&
                text.all { it.isUpperCase() || !it.isLetter() }
        }

        fun detectCharsetFromHeader(header: ByteArray, read: Int): Pair<Charset, Long> {
            if (read >= 3 &&
                header[0] == 0xEF.toByte() &&
                header[1] == 0xBB.toByte() &&
                header[2] == 0xBF.toByte()
            ) {
                return StandardCharsets.UTF_8 to 3L
            }
            if (read >= 2 &&
                header[0] == 0xFE.toByte() &&
                header[1] == 0xFF.toByte()
            ) {
                return StandardCharsets.UTF_16BE to 2L
            }
            if (read >= 2 &&
                header[0] == 0xFF.toByte() &&
                header[1] == 0xFE.toByte()
            ) {
                return StandardCharsets.UTF_16LE to 2L
            }
            return StandardCharsets.UTF_8 to 0L
        }

        fun detectBomAndConsume(stream: InputStream): Pair<Charset, Long> {
            stream.mark(4)
            val header = ByteArray(3)
            var read = 0
            while (read < 3) {
                val n = stream.read(header, read, 3 - read)
                if (n <= 0) break
                read += n
            }
            val (charset, bomLen) = detectCharsetFromHeader(header, read)
            stream.reset()
            var skipped = 0L
            while (skipped < bomLen) {
                val s = stream.skip(bomLen - skipped)
                if (s <= 0) break
                skipped += s
            }
            return charset to bomLen
        }

        suspend fun parseReaderToNodes(
            reader: BufferedReader,
            stripLeadingBom: Boolean,
            onNode: (DocumentNode, Int) -> Unit
        ) {
            val currentParagraphLines = mutableListOf<String>()
            var currentParagraphChars = 0

            fun emitLineOrChunkedParagraph(text: String) {
                if (text.length <= MAX_PARAGRAPH_CHARS) {
                    onNode(DocumentNode.Paragraph(readingOrder = 0, text = text), text.length)
                    return
                }
                var start = 0
                while (start < text.length) {
                    val maxEnd = (start + MAX_PARAGRAPH_CHARS).coerceAtMost(text.length)
                    var end = maxEnd
                    if (maxEnd < text.length) {
                        val spaceIdx = text.lastIndexOf(' ', startIndex = maxEnd - 1)
                        if (spaceIdx > start + (MAX_PARAGRAPH_CHARS / 2)) {
                            end = spaceIdx
                        }
                    }
                    val chunk = text.substring(start, end).trim()
                    if (chunk.isNotEmpty()) {
                        onNode(DocumentNode.Paragraph(readingOrder = 0, text = chunk), chunk.length)
                    }
                    start = if (end == maxEnd) end else end + 1
                }
            }

            fun flushParagraph() {
                if (currentParagraphLines.isEmpty()) return
                val fullText = currentParagraphLines.joinToString(" ").trim()
                currentParagraphLines.clear()
                currentParagraphChars = 0
                if (fullText.isBlank()) return

                val isMarkdownH1 = fullText.startsWith("# ")
                val isMarkdownH2 = fullText.startsWith("## ")
                val isMarkdownH3 = fullText.startsWith("### ")
                val isAllUpper = isAllCapsHeading(fullText)

                when {
                    isMarkdownH1 || isMarkdownH2 || isMarkdownH3 || isAllUpper -> {
                        val level = when {
                            isMarkdownH1 -> 1
                            isMarkdownH2 -> 2
                            isMarkdownH3 -> 3
                            else -> 1
                        }
                        val cleanText = fullText
                            .removePrefix("### ")
                            .removePrefix("## ")
                            .removePrefix("# ")
                            .trim()
                        if (cleanText.isNotEmpty()) {
                            onNode(
                                DocumentNode.Heading(readingOrder = 0, text = cleanText, level = level),
                                cleanText.length
                            )
                        }
                    }
                    fullText.startsWith("- ") || fullText.startsWith("* ") || fullText.startsWith("• ") -> {
                        val cleanText = fullText.substring(2).trim()
                        if (cleanText.isNotEmpty()) {
                            onNode(
                                DocumentNode.ListItem(
                                    readingOrder = 0,
                                    text = cleanText,
                                    isOrdered = false,
                                    level = 0,
                                    itemIndex = 1
                                ),
                                cleanText.length
                            )
                        }
                    }
                    ORDERED_LIST_REGEX.matches(fullText) -> {
                        val dotIdx = fullText.indexOf('.')
                        val itemIdx = fullText.substring(0, dotIdx).toIntOrNull() ?: 1
                        val cleanText = fullText.substring(dotIdx + 1).trim()
                        if (cleanText.isNotEmpty()) {
                            onNode(
                                DocumentNode.ListItem(
                                    readingOrder = 0,
                                    text = cleanText,
                                    isOrdered = true,
                                    level = 0,
                                    itemIndex = itemIdx
                                ),
                                cleanText.length
                            )
                        }
                    }
                    else -> emitLineOrChunkedParagraph(fullText)
                }
            }

            var line = reader.readLine()
            var isFirstLine = true
            var linesSeen = 0

            while (line != null) {
                if ((linesSeen++ and (CANCEL_CHECK_INTERVAL - 1)) == 0) {
                    currentCoroutineContext().ensureActive()
                }
                val cleaned = if (isFirstLine && stripLeadingBom && line.startsWith("\uFEFF")) {
                    line.substring(1)
                } else {
                    line
                }
                isFirstLine = false

                val trimmed = cleaned.trim()
                if (trimmed.isBlank()) {
                    flushParagraph()
                } else {
                    val isMarkdownH = trimmed.startsWith("# ") || trimmed.startsWith("## ") || trimmed.startsWith("### ")
                    val isAllUpper = isAllCapsHeading(trimmed)
                    val isList = trimmed.startsWith("- ") ||
                        trimmed.startsWith("* ") ||
                        trimmed.startsWith("• ") ||
                        ORDERED_LIST_REGEX.matches(trimmed)

                    if (isMarkdownH || isAllUpper || isList) {
                        flushParagraph()
                        currentParagraphLines.add(trimmed)
                        currentParagraphChars = trimmed.length
                        flushParagraph()
                    } else if (trimmed.length > MAX_PARAGRAPH_CHARS) {
                        flushParagraph()
                        emitLineOrChunkedParagraph(trimmed)
                    } else {
                        if (currentParagraphLines.size >= MAX_PARAGRAPH_LINES ||
                            currentParagraphChars + 1 + trimmed.length > MAX_PARAGRAPH_CHARS
                        ) {
                            flushParagraph()
                        }
                        currentParagraphLines.add(trimmed)
                        currentParagraphChars += if (currentParagraphLines.size == 1) trimmed.length else 1 + trimmed.length
                    }
                }
                line = reader.readLine()
            }
            flushParagraph()
        }

        fun assignReadingOrder(node: DocumentNode, readingOrder: Int): DocumentNode = when (node) {
            is DocumentNode.Paragraph -> node.copy(readingOrder = readingOrder)
            is DocumentNode.Heading -> node.copy(readingOrder = readingOrder)
            is DocumentNode.ListItem -> node.copy(readingOrder = readingOrder)
            is DocumentNode.Link -> node.copy(readingOrder = readingOrder)
            is DocumentNode.Image -> node.copy(readingOrder = readingOrder)
            is DocumentNode.Table -> node.copy(readingOrder = readingOrder)
            is DocumentNode.PageBreak -> node.copy(readingOrder = readingOrder)
        }
    }
}
