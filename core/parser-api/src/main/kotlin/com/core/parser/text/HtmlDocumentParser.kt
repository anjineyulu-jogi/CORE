package com.core.parser.text

import com.core.model.DocumentNode
import com.core.model.InlineLink
import com.core.model.TableCell
import com.core.model.TableRow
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
 * Linear O(N) streaming and paged HTML / XHTML document parser.
 * - Uses a zero-backtracking character pull-scanner over [BufferedReader] with cooperative
 *   coroutine cancellation (`ensureActive()`).
 * - Extracts headings (`h1`..`h6`), paragraphs (`p` and implicit blocks), ordered/unordered lists
 *   (`ol`/`ul`/`li`), inline & standalone links (`a`), image alt text (`img`), tables (`table`/`tr`/`th`/`td`
 *   with `colspan`/`rowspan` and nested-table safety), page breaks (`hr`), and named/numeric HTML entities.
 * - Implements [PagedDocumentParser] over [File] for sub-300ms Page 1 opening on multi-MB HTML files.
 */
class HtmlDocumentParser : PagedDocumentParser {
    override val engineName: String = "HTML_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "text/html",
        "application/xhtml+xml"
    )

    override fun canParse(mimeType: String): Boolean {
        val lower = mimeType.lowercase()
        return supportedMimeTypes.any { lower.contains(it) } ||
            lower.endsWith(".html") ||
            lower.endsWith(".htm") ||
            lower.endsWith(".xhtml")
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        val bis = if (inputStream.markSupported()) inputStream else BufferedInputStream(inputStream, STREAM_BUFFER_SIZE)
        val charset = detectBomAndConsume(bis)
        val reader = BufferedReader(InputStreamReader(bis, charset), STREAM_BUFFER_SIZE)

        val nodes = mutableListOf<DocumentNode>()
        val pageBreakIndices = mutableListOf<Int>()
        var readingOrder = 0
        var pageNumber = 1
        var nodesInCurrentPage = 0

        pageBreakIndices.add(nodes.size)
        nodes.add(DocumentNode.PageBreak(readingOrder = readingOrder++, pageNumber = 1, totalPages = 1))

        fun emitPageBreak() {
            pageNumber++
            pageBreakIndices.add(nodes.size)
            nodes.add(
                DocumentNode.PageBreak(
                    readingOrder = readingOrder++,
                    pageNumber = pageNumber,
                    totalPages = pageNumber
                )
            )
            nodesInCurrentPage = 0
        }

        parseReader(
            reader = reader,
            initialListStack = emptyList(),
            onExplicitPageBreak = {
                emitPageBreak()
            },
            onNode = { node ->
                if (nodesInCurrentPage >= NODES_PER_PAGE) {
                    emitPageBreak()
                }
                nodes.add(assignReadingOrder(node, readingOrder++))
                nodesInCurrentPage++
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

            if (charset == StandardCharsets.UTF_16LE || charset == StandardCharsets.UTF_16BE) {
                // Rare UTF-16 HTML: build paged session via streaming reader into virtual pages
                val allPages = buildUtf16Pages(file, charset, bomOffset)
                return@withContext InMemoryPagedHtmlSession(engineName, allPages)
            }

            val slices = buildUtf8PageIndex(file, bomOffset)
            FilePagedHtmlSession(
                engineName = engineName,
                file = file,
                charset = charset,
                slices = slices
            )
        }

    private suspend fun buildUtf16Pages(
        file: File,
        charset: Charset,
        bomOffset: Long
    ): List<List<DocumentNode>> {
        val pages = mutableListOf<MutableList<DocumentNode>>()
        var currentPage = mutableListOf<DocumentNode>()
        pages.add(currentPage)

        BufferedInputStream(FileInputStream(file), STREAM_BUFFER_SIZE).use { bis ->
            var skipped = 0L
            while (skipped < bomOffset) {
                val s = bis.skip(bomOffset - skipped)
                if (s <= 0) break
                skipped += s
            }
            val reader = BufferedReader(InputStreamReader(bis, charset), STREAM_BUFFER_SIZE)
            parseReader(
                reader = reader,
                initialListStack = emptyList(),
                onExplicitPageBreak = {
                    currentPage = mutableListOf()
                    pages.add(currentPage)
                },
                onNode = { node ->
                    if (currentPage.size >= NODES_PER_PAGE) {
                        currentPage = mutableListOf()
                        pages.add(currentPage)
                    }
                    currentPage.add(node)
                }
            )
        }

        val total = pages.size.coerceAtLeast(1)
        return pages.mapIndexed { pageIdx, list ->
            val out = ArrayList<DocumentNode>(list.size + 1)
            out.add(DocumentNode.PageBreak(readingOrder = 0, pageNumber = pageIdx + 1, totalPages = total))
            list.forEachIndexed { idx, node ->
                out.add(assignReadingOrder(node, idx + 1))
            }
            out
        }
    }

    /**
     * Fast O(N) byte-offset indexer for UTF-8/ASCII HTML files.
     * Scans 64 KB chunks without building DOM or allocating paragraph strings, recording exact
     * byte slice boundaries (~[NODES_PER_PAGE] nodes per page or `<hr>` breaks).
     */
    private suspend fun buildUtf8PageIndex(
        file: File,
        bomOffset: Long
    ): List<HtmlPageSlice> {
        val fileLength = file.length()
        if (fileLength <= bomOffset) {
            return listOf(HtmlPageSlice(bomOffset, bomOffset, emptyList()))
        }

        val slices = mutableListOf<HtmlPageSlice>()
        val listStack = ArrayDeque<ListState>()

        BufferedInputStream(FileInputStream(file), INDEX_READ_BUFFER).use { bis ->
            var skipped = 0L
            while (skipped < bomOffset) {
                val s = bis.skip(bomOffset - skipped)
                if (s <= 0) break
                skipped += s
            }

            val scanner = ByteChunkTagScanner(bis, bomOffset)
            var pageStartByte = bomOffset
            var pageStartListStack = emptyList<ListState>()
            var nodesInPage = 0
            var tableDepth = 0
            var openInlineBlockTag: String? = null
            var inAnchor = false
            var blockTextBytes = 0

            fun recordSlice(endByte: Long, nextStartByte: Long) {
                if (endByte > pageStartByte || slices.isEmpty()) {
                    slices.add(HtmlPageSlice(pageStartByte, endByte, pageStartListStack))
                }
                pageStartByte = nextStartByte
                pageStartListStack = listStack.toList()
                nodesInPage = 0
                blockTextBytes = 0
            }

            while (true) {
                currentCoroutineContext().ensureActive()
                val token = scanner.nextEvent() ?: break

                when (token) {
                    is IndexEvent.TextChunk -> {
                        if (tableDepth == 0) {
                            blockTextBytes += token.nonWsBytes
                            if (blockTextBytes >= MAX_PARAGRAPH_CHARS) {
                                nodesInPage++
                                blockTextBytes = 0
                                if (nodesInPage >= NODES_PER_PAGE && !inAnchor && openInlineBlockTag == null) {
                                    recordSlice(token.safeEndByte, token.safeEndByte)
                                }
                            }
                        }
                    }
                    is IndexEvent.Tag -> {
                        val name = token.name
                        if (!token.isClosing && !token.isSelfClosing && name in RAW_SKIP_TAGS) {
                            scanner.skipRawElement(name)
                            continue
                        }

                        if (name == "table") {
                            if (!token.isClosing) {
                                if (tableDepth == 0 && openInlineBlockTag != null) {
                                    nodesInPage++
                                    openInlineBlockTag = null
                                    blockTextBytes = 0
                                }
                                tableDepth++
                            } else if (tableDepth > 0) {
                                tableDepth--
                                if (tableDepth == 0) {
                                    nodesInPage++
                                    if (nodesInPage >= NODES_PER_PAGE) {
                                        recordSlice(token.endByte, token.endByte)
                                    }
                                }
                            }
                            continue
                        }

                        if (tableDepth > 0) continue

                        when (name) {
                            "hr" -> {
                                if (!token.isClosing) {
                                    if (blockTextBytes > 0 || openInlineBlockTag != null) {
                                        nodesInPage++
                                        openInlineBlockTag = null
                                        blockTextBytes = 0
                                    }
                                    recordSlice(token.startByte, token.endByte)
                                }
                            }
                            "ul" -> {
                                if (!token.isClosing) {
                                    if (blockTextBytes > 0 && openInlineBlockTag == null) {
                                        nodesInPage++
                                        blockTextBytes = 0
                                    }
                                    listStack.addLast(ListState(isOrdered = false, nextIndex = 1))
                                } else if (listStack.isNotEmpty()) {
                                    if (openInlineBlockTag == "li") {
                                        nodesInPage++
                                        openInlineBlockTag = null
                                        blockTextBytes = 0
                                    }
                                    listStack.removeLast()
                                    if (nodesInPage >= NODES_PER_PAGE && openInlineBlockTag == null) {
                                        recordSlice(token.endByte, token.endByte)
                                    }
                                }
                            }
                            "ol" -> {
                                if (!token.isClosing) {
                                    if (blockTextBytes > 0 && openInlineBlockTag == null) {
                                        nodesInPage++
                                        blockTextBytes = 0
                                    }
                                    val startVal = token.startAttr?.toIntOrNull() ?: 1
                                    listStack.addLast(ListState(isOrdered = true, nextIndex = startVal))
                                } else if (listStack.isNotEmpty()) {
                                    if (openInlineBlockTag == "li") {
                                        nodesInPage++
                                        openInlineBlockTag = null
                                        blockTextBytes = 0
                                    }
                                    listStack.removeLast()
                                    if (nodesInPage >= NODES_PER_PAGE && openInlineBlockTag == null) {
                                        recordSlice(token.endByte, token.endByte)
                                    }
                                }
                            }
                            "li" -> {
                                if (!token.isClosing) {
                                    if (openInlineBlockTag != null || blockTextBytes > 0) {
                                        nodesInPage++
                                        blockTextBytes = 0
                                    }
                                    if (nodesInPage >= NODES_PER_PAGE) {
                                        recordSlice(token.startByte, token.startByte)
                                    }
                                    if (listStack.isNotEmpty()) {
                                        val top = listStack.removeLast()
                                        listStack.addLast(top.copy(nextIndex = top.nextIndex + 1))
                                    }
                                    openInlineBlockTag = "li"
                                } else {
                                    if (openInlineBlockTag == "li") {
                                        nodesInPage++
                                        openInlineBlockTag = null
                                        blockTextBytes = 0
                                        if (nodesInPage >= NODES_PER_PAGE) {
                                            recordSlice(token.endByte, token.endByte)
                                        }
                                    }
                                }
                            }
                            "p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre" -> {
                                if (!token.isClosing) {
                                    if (openInlineBlockTag != null || blockTextBytes > 0) {
                                        nodesInPage++
                                        blockTextBytes = 0
                                    }
                                    if (nodesInPage >= NODES_PER_PAGE) {
                                        recordSlice(token.startByte, token.startByte)
                                    }
                                    openInlineBlockTag = name
                                } else {
                                    if (openInlineBlockTag == name || blockTextBytes > 0) {
                                        nodesInPage++
                                    }
                                    openInlineBlockTag = null
                                    blockTextBytes = 0
                                    if (nodesInPage >= NODES_PER_PAGE) {
                                        recordSlice(token.endByte, token.endByte)
                                    }
                                }
                            }
                            "div", "section", "article", "main", "header", "footer" -> {
                                if (openInlineBlockTag == null && blockTextBytes > 0) {
                                    nodesInPage++
                                    blockTextBytes = 0
                                    if (nodesInPage >= NODES_PER_PAGE) {
                                        recordSlice(token.startByte, token.startByte)
                                    }
                                }
                            }
                            "a" -> {
                                inAnchor = !token.isClosing && !token.isSelfClosing
                            }
                            "img" -> {
                                if (token.hasAltAttr && openInlineBlockTag == null && blockTextBytes == 0) {
                                    nodesInPage++
                                    if (nodesInPage >= NODES_PER_PAGE) {
                                        recordSlice(token.endByte, token.endByte)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (pageStartByte < fileLength || slices.isEmpty()) {
                slices.add(HtmlPageSlice(pageStartByte, fileLength, pageStartListStack))
            }
        }

        return slices
    }

    private data class ListState(
        val isOrdered: Boolean,
        val nextIndex: Int
    )

    private data class HtmlPageSlice(
        val startByte: Long,
        val endByte: Long,
        val initialListStack: List<ListState>
    )

    private class FilePagedHtmlSession(
        override val engineName: String,
        file: File,
        private val charset: Charset,
        private val slices: List<HtmlPageSlice>
    ) : DocumentSession {
        override val totalPages: Int = slices.size.coerceAtLeast(1)
        private val rafLock = Any()
        private val raf = RandomAccessFile(file, "r")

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
            parseReader(
                reader = reader,
                initialListStack = slice.initialListStack,
                onExplicitPageBreak = { /* page boundary already placed at slice start */ },
                onNode = { node ->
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

    private class InMemoryPagedHtmlSession(
        override val engineName: String,
        private val pages: List<List<DocumentNode>>
    ) : DocumentSession {
        override val totalPages: Int = pages.size.coerceAtLeast(1)

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> {
            if (pageIndex !in 0 until totalPages) {
                throw IndexOutOfBoundsException("pageIndex=$pageIndex out of bounds for totalPages=$totalPages")
            }
            return pages[pageIndex]
        }

        override fun close() = Unit
    }

    private sealed interface IndexEvent {
        data class TextChunk(val nonWsBytes: Int, val safeEndByte: Long) : IndexEvent
        data class Tag(
            val name: String,
            val isClosing: Boolean,
            val isSelfClosing: Boolean,
            val startByte: Long,
            val endByte: Long,
            val startAttr: String? = null,
            val hasAltAttr: Boolean = false
        ) : IndexEvent
    }

    /**
     * Lightweight UTF-8 byte scanner used by [buildUtf8PageIndex] to locate tag boundaries
     * and safe page break offsets without regex or string allocations per paragraph.
     */
    private class ByteChunkTagScanner(
        private val stream: InputStream,
        initialOffset: Long
    ) {
        private val buf = ByteArray(INDEX_READ_BUFFER)
        private var pos = 0
        private var len = 0
        private var baseOffset = initialOffset
        private val tagBuf = StringBuilder(128)

        private fun currentOffset(): Long = baseOffset + pos

        private fun nextByte(): Int {
            if (pos >= len) {
                baseOffset += len
                pos = 0
                len = stream.read(buf)
                if (len <= 0) {
                    len = 0
                    return -1
                }
            }
            return buf[pos++].toInt() and 0xFF
        }

        private fun peekByte(): Int {
            if (pos >= len) {
                baseOffset += len
                pos = 0
                len = stream.read(buf)
                if (len <= 0) {
                    len = 0
                    return -1
                }
            }
            return buf[pos].toInt() and 0xFF
        }

        suspend fun nextEvent(): IndexEvent? {
            while (true) {
                val b = peekByte()
                if (b < 0) return null

                if (b == '<'.code) {
                    val startByte = currentOffset()
                    nextByte() // consume '<'
                    val next = peekByte()
                    if (next < 0) return null

                    if (next == '!'.code) {
                        skipBangConstruct()
                        continue
                    }
                    if (next == '?'.code) {
                        skipUntilChar('>'.code)
                        continue
                    }

                    tagBuf.setLength(0)
                    var inQuote = 0
                    var prev = 0
                    var scanned = 0
                    while (scanned < MAX_TAG_LENGTH) {
                        val c = nextByte()
                        if (c < 0) break
                        scanned++
                        if (inQuote != 0) {
                            if (c == inQuote) inQuote = 0
                        } else {
                            if (c == '"'.code || c == '\''.code) {
                                inQuote = c
                            } else if (c == '>'.code) {
                                break
                            }
                        }
                        if (tagBuf.length < MAX_INDEX_TAG_CAPTURE) {
                            tagBuf.append(c.toChar())
                        }
                        prev = c
                    }
                    val endByte = currentOffset()
                    val raw = tagBuf.toString().trim()
                    if (raw.isEmpty()) continue
                    val isClosing = raw.startsWith("/")
                    val isSelfClosing = prev == '/'.code || raw.endsWith("/")
                    val nameStart = if (isClosing) 1 else 0
                    var nameEnd = nameStart
                    while (nameEnd < raw.length && !raw[nameEnd].isWhitespace() && raw[nameEnd] != '/') {
                        nameEnd++
                    }
                    val tagName = raw.substring(nameStart, nameEnd).lowercase()
                    if (tagName.isEmpty()) continue

                    val startAttr = if (!isClosing && tagName == "ol") {
                        extractSimpleAttr(raw, "start")
                    } else null
                    val hasAlt = !isClosing && tagName == "img" && extractSimpleAttr(raw, "alt")?.isNotBlank() == true

                    return IndexEvent.Tag(
                        name = tagName,
                        isClosing = isClosing,
                        isSelfClosing = isSelfClosing,
                        startByte = startByte,
                        endByte = endByte,
                        startAttr = startAttr,
                        hasAltAttr = hasAlt
                    )
                } else {
                    var nonWs = 0
                    var bytes = 0
                    var lastSafeWhitespaceByte = -1L
                    var inEntity = false
                    while (bytes < MAX_PARAGRAPH_CHARS) {
                        val p = peekByte()
                        if (p < 0 || p == '<'.code) break
                        nextByte()
                        bytes++
                        if (p == '&'.code) {
                            inEntity = true
                        } else if (p == ';'.code || p <= 0x20) {
                            inEntity = false
                        }
                        if (p > 0x20) {
                            nonWs++
                        } else if (!inEntity) {
                            lastSafeWhitespaceByte = currentOffset()
                        }
                    }
                    // Ensure we do not split mid-UTF-8 multibyte sequence or mid-entity
                    while (true) {
                        val p = peekByte()
                        if (p < 0 || p == '<'.code) break
                        val isContinuation = (p and 0xC0) == 0x80
                        if (isContinuation || inEntity) {
                            nextByte()
                            if (p == ';'.code || p <= 0x20) inEntity = false
                        } else {
                            break
                        }
                    }
                    val safeEnd = if (lastSafeWhitespaceByte > 0L && peekByte() != '<'.code && peekByte() >= 0) {
                        // Prefer ending at current UTF-8 char boundary when bytes == MAX_PARAGRAPH_CHARS
                        currentOffset()
                    } else {
                        currentOffset()
                    }
                    return IndexEvent.TextChunk(nonWsBytes = nonWs, safeEndByte = safeEnd)
                }
            }
        }

        suspend fun skipRawElement(tagName: String) {
            val target = tagName.lowercase()
            var checkCounter = 0
            while (true) {
                if ((checkCounter++ and 1023) == 0) {
                    currentCoroutineContext().ensureActive()
                }
                val c = nextByte()
                if (c < 0) return
                if (c == '<'.code && peekByte() == '/'.code) {
                    nextByte() // consume '/'
                    var matched = true
                    for (idx in target.indices) {
                        val nc = nextByte()
                        if (nc < 0) return
                        if (nc.toChar().lowercaseChar() != target[idx]) {
                            matched = false
                            break
                        }
                    }
                    if (matched) {
                        val after = peekByte()
                        if (after < 0 || after == '>'.code || after <= 0x20 || after == '/'.code) {
                            skipUntilChar('>'.code)
                            return
                        }
                    }
                }
            }
        }

        private suspend fun skipBangConstruct() {
            nextByte() // '!'
            val c1 = peekByte()
            if (c1 == '-'.code) {
                nextByte()
                if (peekByte() == '-'.code) {
                    nextByte()
                    var dashes = 0
                    var counter = 0
                    while (true) {
                        if ((counter++ and 1023) == 0) currentCoroutineContext().ensureActive()
                        val b = nextByte()
                        if (b < 0) return
                        if (b == '-'.code) {
                            dashes = (dashes + 1).coerceAtMost(2)
                        } else if (b == '>'.code && dashes >= 2) {
                            return
                        } else {
                            dashes = 0
                        }
                    }
                }
            }
            skipUntilChar('>'.code)
        }

        private suspend fun skipUntilChar(target: Int) {
            var counter = 0
            while (true) {
                if ((counter++ and 1023) == 0) currentCoroutineContext().ensureActive()
                val b = nextByte()
                if (b < 0 || b == target) return
            }
        }
    }

    private enum class BlockKind {
        HEADING,
        PARAGRAPH,
        LIST_ITEM,
        IMPLICIT
    }

    private data class TagToken(
        val name: String,
        val isClosing: Boolean,
        val isSelfClosing: Boolean,
        val attrs: Map<String, String>
    )

    private class StreamingCharReader(
        private val reader: BufferedReader
    ) {
        private val buf = CharArray(STREAM_BUFFER_SIZE)
        private var pos = 0
        private var len = 0

        suspend fun peekChar(): Int {
            if (pos >= len) {
                currentCoroutineContext().ensureActive()
                pos = 0
                len = reader.read(buf)
                if (len <= 0) {
                    len = 0
                    return -1
                }
            }
            return buf[pos].code
        }

        suspend fun nextChar(): Int {
            val c = peekChar()
            if (c >= 0) pos++
            return c
        }

        suspend fun readTextUntilTag(out: StringBuilder, maxChars: Int) {
            while (out.length < maxChars) {
                if (pos >= len) {
                    currentCoroutineContext().ensureActive()
                    pos = 0
                    len = reader.read(buf)
                    if (len <= 0) {
                        len = 0
                        return
                    }
                }
                val start = pos
                while (pos < len && buf[pos] != '<' && out.length + (pos - start) < maxChars) {
                    pos++
                }
                out.append(buf, start, pos - start)
                if (pos < len && buf[pos] == '<') return
            }
        }

        suspend fun skipRawElement(tagName: String) {
            val target = tagName.lowercase()
            while (true) {
                val c = nextChar()
                if (c < 0) return
                if (c == '<'.code && peekChar() == '/'.code) {
                    nextChar() // '/'
                    var matched = true
                    for (i in target.indices) {
                        val nc = nextChar()
                        if (nc < 0) return
                        if (nc.toChar().lowercaseChar() != target[i]) {
                            matched = false
                            break
                        }
                    }
                    if (matched) {
                        val after = peekChar()
                        if (after < 0 || after == '>'.code || after.toChar().isWhitespace() || after == '/'.code) {
                            skipUntil('>')
                            return
                        }
                    }
                }
            }
        }

        suspend fun skipCommentOrBang() {
            nextChar() // '!'
            if (peekChar() == '-'.code) {
                nextChar()
                if (peekChar() == '-'.code) {
                    nextChar()
                    var dashes = 0
                    while (true) {
                        val c = nextChar()
                        if (c < 0) return
                        if (c == '-'.code) {
                            dashes = (dashes + 1).coerceAtMost(2)
                        } else if (c == '>'.code && dashes >= 2) {
                            return
                        } else {
                            dashes = 0
                        }
                    }
                }
            }
            skipUntil('>')
        }

        suspend fun skipUntil(target: Char) {
            val code = target.code
            while (true) {
                val c = nextChar()
                if (c < 0 || c == code) return
            }
        }

        suspend fun readTag(): TagToken? {
            nextChar() // consume '<'
            val first = peekChar()
            if (first < 0) return null
            if (first == '!'.code) {
                skipCommentOrBang()
                return null
            }
            if (first == '?'.code) {
                skipUntil('>')
                return null
            }

            val raw = StringBuilder(64)
            var inQuote = 0
            var lastChar = 0
            var count = 0
            while (count < MAX_TAG_LENGTH) {
                val c = nextChar()
                if (c < 0) break
                count++
                if (inQuote != 0) {
                    if (c == inQuote) inQuote = 0
                    raw.append(c.toChar())
                } else {
                    if (c == '"'.code || c == '\''.code) {
                        inQuote = c
                        raw.append(c.toChar())
                    } else if (c == '>'.code) {
                        break
                    } else {
                        raw.append(c.toChar())
                    }
                }
                lastChar = c
            }

            val content = raw.toString().trim()
            if (content.isEmpty()) return null
            val isClosing = content.startsWith("/")
            val isSelfClosing = lastChar == '/'.code || content.endsWith("/")
            val body = if (isClosing) {
                content.substring(1).trimStart()
            } else if (isSelfClosing && content.endsWith("/")) {
                content.dropLast(1).trimEnd()
            } else {
                content
            }

            var i = 0
            while (i < body.length && !body[i].isWhitespace()) i++
            val name = body.substring(0, i).lowercase()
            if (name.isEmpty()) return null

            val attrs = if (!isClosing && i < body.length) {
                parseNeededAttributes(body, i)
            } else {
                emptyMap()
            }

            return TagToken(name = name, isClosing = isClosing, isSelfClosing = isSelfClosing, attrs = attrs)
        }
    }

    private class InlineBlockAccumulator {
        var kind: BlockKind? = null
        var headingLevel: Int = 1
        var listIsOrdered: Boolean = false
        var listLevel: Int = 0
        var listItemIndex: Int = 1
        var preserveWhitespace: Boolean = false
        var startedWithStandaloneLink: Boolean = false

        val text = StringBuilder()
        val links = mutableListOf<InlineLink>()
        private var activeLinkStart: Int = -1
        private var activeLinkUrl: String? = null
        private var pendingSpace = false

        fun start(
            kind: BlockKind,
            headingLevel: Int = 1,
            listIsOrdered: Boolean = false,
            listLevel: Int = 0,
            listItemIndex: Int = 1,
            preserveWhitespace: Boolean = false
        ) {
            clear()
            this.kind = kind
            this.headingLevel = headingLevel
            this.listIsOrdered = listIsOrdered
            this.listLevel = listLevel
            this.listItemIndex = listItemIndex
            this.preserveWhitespace = preserveWhitespace
        }

        fun appendDecodedText(raw: String) {
            if (raw.isEmpty()) return
            val decoded = decodeHtmlEntities(raw)
            if (preserveWhitespace) {
                text.append(decoded)
                return
            }
            for (ch in decoded) {
                if (ch.isWhitespace()) {
                    if (text.isNotEmpty()) {
                        pendingSpace = true
                    }
                } else {
                    if (pendingSpace) {
                        text.append(' ')
                        pendingSpace = false
                    }
                    text.append(ch)
                }
            }
        }

        fun appendLineBreak() {
            if (preserveWhitespace) {
                text.append('\n')
            } else if (text.isNotEmpty()) {
                pendingSpace = true
            }
        }

        fun openLink(url: String) {
            if (activeLinkUrl != null) closeLink()
            if (url.isBlank() || url.startsWith("javascript:", ignoreCase = true)) return
            if (text.isEmpty() && links.isEmpty()) {
                startedWithStandaloneLink = true
            }
            if (pendingSpace && text.isNotEmpty()) {
                text.append(' ')
                pendingSpace = false
            }
            activeLinkStart = text.length
            activeLinkUrl = url
        }

        fun closeLink() {
            val url = activeLinkUrl ?: return
            val end = text.length
            if (end > activeLinkStart) {
                links.add(InlineLink(start = activeLinkStart, end = end, url = url))
            } else {
                startedWithStandaloneLink = false
            }
            activeLinkStart = -1
            activeLinkUrl = null
        }

        fun hasText(): Boolean = text.isNotEmpty()

        fun hasActiveLink(): Boolean = activeLinkUrl != null

        fun buildNode(): DocumentNode? {
            if (activeLinkUrl != null) closeLink()
            val finalText = text.toString().trim()
            if (finalText.isEmpty()) {
                clear()
                return null
            }

            val validLinks = links.mapNotNull { link ->
                val s = link.start.coerceIn(0, finalText.length)
                val e = link.end.coerceIn(0, finalText.length)
                if (e > s) InlineLink(s, e, link.url) else null
            }

            val node = when (kind) {
                BlockKind.HEADING -> DocumentNode.Heading(
                    readingOrder = 0,
                    text = finalText,
                    level = headingLevel.coerceIn(1, 6),
                    links = validLinks
                )
                BlockKind.LIST_ITEM -> DocumentNode.ListItem(
                    readingOrder = 0,
                    text = finalText,
                    isOrdered = listIsOrdered,
                    level = listLevel,
                    itemIndex = listItemIndex,
                    links = validLinks
                )
                BlockKind.PARAGRAPH, BlockKind.IMPLICIT, null -> {
                    if (startedWithStandaloneLink &&
                        validLinks.size == 1 &&
                        validLinks[0].start == 0 &&
                        validLinks[0].end == finalText.length
                    ) {
                        DocumentNode.Link(
                            readingOrder = 0,
                            text = finalText,
                            url = validLinks[0].url
                        )
                    } else {
                        DocumentNode.Paragraph(
                            readingOrder = 0,
                            text = finalText,
                            links = validLinks
                        )
                    }
                }
            }
            clear()
            return node
        }

        fun clear() {
            kind = null
            headingLevel = 1
            listIsOrdered = false
            listLevel = 0
            listItemIndex = 1
            preserveWhitespace = false
            startedWithStandaloneLink = false
            text.setLength(0)
            links.clear()
            activeLinkStart = -1
            activeLinkUrl = null
            pendingSpace = false
        }
    }

    private class TableCollector {
        private data class CellBuilder(
            val isHeader: Boolean,
            val colSpan: Int,
            val rowSpan: Int,
            val text: StringBuilder = StringBuilder(),
            var pendingSpace: Boolean = false
        ) {
            fun appendDecodedText(raw: String) {
                val decoded = decodeHtmlEntities(raw)
                for (ch in decoded) {
                    if (ch.isWhitespace()) {
                        if (text.isNotEmpty()) pendingSpace = true
                    } else {
                        if (pendingSpace) {
                            text.append(' ')
                            pendingSpace = false
                        }
                        if (text.length < MAX_CELL_CHARS) {
                            text.append(ch)
                        }
                    }
                }
            }

            fun appendBreak() {
                if (text.isNotEmpty()) pendingSpace = true
            }

            fun build(): TableCell = TableCell(
                text = text.toString().trim(),
                isHeader = isHeader,
                colSpan = colSpan,
                rowSpan = rowSpan,
                isBold = isHeader
            )
        }

        private val rows = mutableListOf<TableRow>()
        private var currentRow: MutableList<TableCell>? = null
        private var currentCell: CellBuilder? = null

        fun startRow() {
            finishCell()
            finishRow()
            currentRow = mutableListOf()
        }

        fun startCell(isHeader: Boolean, colSpan: Int, rowSpan: Int) {
            finishCell()
            if (currentRow == null) {
                currentRow = mutableListOf()
            }
            currentCell = CellBuilder(
                isHeader = isHeader,
                colSpan = colSpan.coerceIn(1, 50),
                rowSpan = rowSpan.coerceIn(1, 50)
            )
        }

        fun appendText(raw: String) {
            currentCell?.appendDecodedText(raw)
        }

        fun appendBreak() {
            currentCell?.appendBreak()
        }

        fun finishCell() {
            val cell = currentCell ?: return
            currentRow?.add(cell.build())
            currentCell = null
        }

        fun finishRow() {
            finishCell()
            val row = currentRow ?: return
            if (row.isNotEmpty()) {
                rows.add(TableRow(cells = row))
            }
            currentRow = null
        }

        fun buildTable(): DocumentNode.Table? {
            finishRow()
            if (rows.isEmpty()) return null
            if (rows.none { row -> row.cells.any { it.isHeader } }) {
                rows[0] = TableRow(rows[0].cells.map { it.copy(isHeader = true, isBold = true) })
            }
            return DocumentNode.Table(readingOrder = 0, rows = rows)
        }
    }

    private companion object {
        const val STREAM_BUFFER_SIZE = 16_384
        const val INDEX_READ_BUFFER = 65_536
        const val MAX_PARAGRAPH_CHARS = 2_000
        const val MAX_CELL_CHARS = 4_000
        const val MAX_TAG_LENGTH = 16_384
        const val MAX_INDEX_TAG_CAPTURE = 512
        const val NODES_PER_PAGE = 25

        val RAW_SKIP_TAGS = setOf("script", "style", "head", "noscript")
        val NEEDED_ATTRS = setOf("href", "alt", "src", "colspan", "rowspan", "start")

        val NAMED_ENTITIES: Map<String, String> = mapOf(
            "nbsp" to " ",
            "amp" to "&",
            "lt" to "<",
            "gt" to ">",
            "quot" to "\"",
            "apos" to "'",
            "mdash" to "\u2014",
            "ndash" to "\u2013",
            "hellip" to "\u2026",
            "lsquo" to "\u2018",
            "rsquo" to "\u2019",
            "ldquo" to "\u201C",
            "rdquo" to "\u201D",
            "bull" to "\u2022",
            "middot" to "\u00B7",
            "copy" to "\u00A9",
            "reg" to "\u00AE",
            "trade" to "\u2122",
            "euro" to "\u20AC",
            "pound" to "\u00A3",
            "yen" to "\u00A5",
            "cent" to "\u00A2",
            "deg" to "\u00B0",
            "plusmn" to "\u00B1",
            "times" to "\u00D7",
            "divide" to "\u00F7",
            "frac12" to "\u00BD",
            "frac14" to "\u00BC",
            "frac34" to "\u00BE",
            "laquo" to "\u00AB",
            "raquo" to "\u00BB",
            "sect" to "\u00A7",
            "para" to "\u00B6",
            "rarr" to "\u2192",
            "larr" to "\u2190",
            "uarr" to "\u2191",
            "darr" to "\u2193",
            "harr" to "\u2194",
            "le" to "\u2264",
            "ge" to "\u2265",
            "ne" to "\u2260",
            "asymp" to "\u2248",
            "infin" to "\u221E",
            "ensp" to " ",
            "emsp" to " ",
            "thinsp" to " ",
            "shy" to "",
            "alpha" to "\u03B1",
            "beta" to "\u03B2",
            "gamma" to "\u03B3",
            "delta" to "\u03B4",
            "micro" to "\u00B5",
            "omega" to "\u03C9"
        )

        suspend fun parseReader(
            reader: BufferedReader,
            initialListStack: List<ListState>,
            onExplicitPageBreak: () -> Unit,
            onNode: (DocumentNode) -> Unit
        ) {
            val scanner = StreamingCharReader(reader)
            val block = InlineBlockAccumulator()
            val listStack = ArrayDeque<ListState>(initialListStack)
            var tableDepth = 0
            var tableCollector: TableCollector? = null
            val textChunk = StringBuilder(2048)

            fun flushInlineBlock() {
                val node = block.buildNode() ?: return
                onNode(node)
            }

            while (true) {
                currentCoroutineContext().ensureActive()
                val next = scanner.peekChar()
                if (next < 0) break

                if (next == '<'.code) {
                    val tag = scanner.readTag() ?: continue

                    if (!tag.isClosing && !tag.isSelfClosing && tag.name in RAW_SKIP_TAGS) {
                        scanner.skipRawElement(tag.name)
                        continue
                    }

                    if (tag.name == "table") {
                        if (!tag.isClosing) {
                            if (tableDepth == 0) {
                                flushInlineBlock()
                                tableCollector = TableCollector()
                            } else {
                                tableCollector?.appendBreak()
                            }
                            tableDepth++
                        } else if (tableDepth > 0) {
                            tableDepth--
                            if (tableDepth == 0) {
                                tableCollector?.buildTable()?.let(onNode)
                                tableCollector = null
                            } else {
                                tableCollector?.appendBreak()
                            }
                        }
                        continue
                    }

                    if (tableDepth > 0) {
                        val tc = tableCollector
                        if (tc != null) {
                            if (tableDepth == 1) {
                                when (tag.name) {
                                    "tr" -> if (!tag.isClosing) tc.startRow() else tc.finishRow()
                                    "th", "td" -> if (!tag.isClosing) {
                                        val colSpan = tag.attrs["colspan"]?.toIntOrNull() ?: 1
                                        val rowSpan = tag.attrs["rowspan"]?.toIntOrNull() ?: 1
                                        tc.startCell(tag.name == "th", colSpan, rowSpan)
                                    } else {
                                        tc.finishCell()
                                    }
                                    "br", "p", "div", "li" -> tc.appendBreak()
                                    "img" -> tag.attrs["alt"]?.takeIf { it.isNotBlank() }?.let { tc.appendText(it) }
                                }
                            } else {
                                if (tag.name in setOf("tr", "td", "th", "br", "p")) {
                                    tc.appendBreak()
                                }
                            }
                        }
                        continue
                    }

                    when (tag.name) {
                        "h1", "h2", "h3", "h4", "h5", "h6" -> {
                            val level = tag.name.substring(1).toIntOrNull() ?: 1
                            if (!tag.isClosing) {
                                flushInlineBlock()
                                block.start(BlockKind.HEADING, headingLevel = level)
                            } else {
                                flushInlineBlock()
                            }
                        }
                        "p", "blockquote" -> {
                            if (!tag.isClosing) {
                                flushInlineBlock()
                                block.start(BlockKind.PARAGRAPH)
                            } else {
                                flushInlineBlock()
                            }
                        }
                        "pre" -> {
                            if (!tag.isClosing) {
                                flushInlineBlock()
                                block.start(BlockKind.PARAGRAPH, preserveWhitespace = true)
                            } else {
                                flushInlineBlock()
                            }
                        }
                        "ul" -> {
                            if (!tag.isClosing) {
                                flushInlineBlock()
                                listStack.addLast(ListState(isOrdered = false, nextIndex = 1))
                            } else {
                                if (block.kind == BlockKind.LIST_ITEM) flushInlineBlock()
                                if (listStack.isNotEmpty()) listStack.removeLast()
                            }
                        }
                        "ol" -> {
                            if (!tag.isClosing) {
                                flushInlineBlock()
                                val start = tag.attrs["start"]?.toIntOrNull() ?: 1
                                listStack.addLast(ListState(isOrdered = true, nextIndex = start))
                            } else {
                                if (block.kind == BlockKind.LIST_ITEM) flushInlineBlock()
                                if (listStack.isNotEmpty()) listStack.removeLast()
                            }
                        }
                        "li" -> {
                            if (!tag.isClosing) {
                                flushInlineBlock()
                                val ctx = if (listStack.isNotEmpty()) {
                                    val top = listStack.removeLast()
                                    listStack.addLast(top.copy(nextIndex = top.nextIndex + 1))
                                    top to (listStack.size - 1)
                                } else {
                                    ListState(isOrdered = false, nextIndex = 1) to 0
                                }
                                block.start(
                                    kind = BlockKind.LIST_ITEM,
                                    listIsOrdered = ctx.first.isOrdered,
                                    listLevel = ctx.second,
                                    listItemIndex = ctx.first.nextIndex
                                )
                            } else {
                                flushInlineBlock()
                            }
                        }
                        "hr" -> {
                            if (!tag.isClosing) {
                                flushInlineBlock()
                                onExplicitPageBreak()
                            }
                        }
                        "br" -> {
                            if (!tag.isClosing) {
                                block.appendLineBreak()
                            }
                        }
                        "a" -> {
                            if (!tag.isClosing && !tag.isSelfClosing) {
                                if (block.kind == null) {
                                    block.start(BlockKind.IMPLICIT)
                                }
                                block.openLink(tag.attrs["href"].orEmpty())
                            } else if (tag.isClosing) {
                                block.closeLink()
                            }
                        }
                        "img" -> {
                            if (!tag.isClosing) {
                                if (block.kind == BlockKind.IMPLICIT &&
                                    block.startedWithStandaloneLink &&
                                    !block.hasActiveLink()
                                ) {
                                    flushInlineBlock()
                                }
                                val alt = tag.attrs["alt"]?.trim().orEmpty()
                                val src = tag.attrs["src"]?.trim()?.takeIf { it.isNotEmpty() }
                                if (alt.isNotEmpty()) {
                                    if (!block.hasText()) {
                                        onNode(
                                            DocumentNode.Image(
                                                readingOrder = 0,
                                                contentDescription = alt,
                                                imageUri = src
                                            )
                                        )
                                        if (block.kind == BlockKind.IMPLICIT) {
                                            block.clear()
                                        }
                                    } else {
                                        block.appendDecodedText(" $alt ")
                                    }
                                }
                            }
                        }
                        "div", "section", "article", "main", "header", "footer", "figure", "figcaption", "body" -> {
                            if (block.kind == BlockKind.IMPLICIT && block.hasText()) {
                                flushInlineBlock()
                            }
                        }
                    }
                } else {
                    textChunk.setLength(0)
                    scanner.readTextUntilTag(textChunk, MAX_PARAGRAPH_CHARS)
                    if (textChunk.isEmpty()) continue
                    val chunkStr = textChunk.toString()

                    if (tableDepth > 0) {
                        tableCollector?.appendText(chunkStr)
                    } else {
                        if (block.kind == null) {
                            block.start(BlockKind.IMPLICIT)
                        }
                        block.appendDecodedText(chunkStr)
                        if (block.text.length >= MAX_PARAGRAPH_CHARS &&
                            (block.kind == BlockKind.PARAGRAPH || block.kind == BlockKind.IMPLICIT)
                        ) {
                            val kindBeforeSplit = block.kind!!
                            val preserveWs = block.preserveWhitespace
                            flushInlineBlock()
                            block.start(kindBeforeSplit, preserveWhitespace = preserveWs)
                        }
                    }
                }
            }

            if (tableDepth > 0) {
                tableCollector?.buildTable()?.let(onNode)
            }
            flushInlineBlock()
        }

        fun parseNeededAttributes(tagBody: String, startIndex: Int): Map<String, String> {
            val map = HashMap<String, String>(4)
            var i = startIndex
            val len = tagBody.length

            while (i < len) {
                while (i < len && tagBody[i].isWhitespace()) i++
                if (i >= len) break

                val nameStart = i
                while (i < len && tagBody[i] != '=' && !tagBody[i].isWhitespace()) i++
                val attrName = tagBody.substring(nameStart, i).lowercase()

                while (i < len && tagBody[i].isWhitespace()) i++
                if (i < len && tagBody[i] == '=') {
                    i++ // '='
                    while (i < len && tagBody[i].isWhitespace()) i++
                    if (i >= len) break

                    val quote = tagBody[i]
                    val attrVal = if (quote == '"' || quote == '\'') {
                        i++
                        val valStart = i
                        while (i < len && tagBody[i] != quote) i++
                        val v = tagBody.substring(valStart, i)
                        if (i < len && tagBody[i] == quote) i++
                        v
                    } else {
                        val valStart = i
                        while (i < len && !tagBody[i].isWhitespace()) i++
                        tagBody.substring(valStart, i)
                    }
                    if (attrName in NEEDED_ATTRS) {
                        map[attrName] = decodeHtmlEntities(attrVal)
                    }
                }
            }
            return map
        }

        fun extractSimpleAttr(rawTag: String, targetAttr: String): String? {
            var i = 0
            while (i < rawTag.length && !rawTag[i].isWhitespace()) i++
            val attrs = parseNeededAttributes(rawTag, i)
            return attrs[targetAttr]
        }

        fun decodeHtmlEntities(input: String): String {
            val firstAmp = input.indexOf('&')
            if (firstAmp < 0) return input

            val sb = StringBuilder(input.length)
            sb.append(input, 0, firstAmp)
            var i = firstAmp
            val len = input.length

            while (i < len) {
                val ch = input[i]
                if (ch == '&') {
                    val semi = input.indexOf(';', i + 1)
                    if (semi > i + 1 && semi - i <= 12) {
                        val entity = input.substring(i + 1, semi)
                        val decoded = resolveEntity(entity)
                        if (decoded != null) {
                            sb.append(decoded)
                            i = semi + 1
                            continue
                        }
                    }
                }
                sb.append(ch)
                i++
            }
            return sb.toString()
        }

        private fun resolveEntity(entity: String): String? {
            if (entity.startsWith("#")) {
                val cp = if (entity.length > 1 && (entity[1] == 'x' || entity[1] == 'X')) {
                    entity.substring(2).toIntOrNull(16)
                } else {
                    entity.substring(1).toIntOrNull(10)
                }
                if (cp != null && cp in 1..0x10FFFF) {
                    return String(Character.toChars(cp))
                }
                return null
            }
            return NAMED_ENTITIES[entity] ?: NAMED_ENTITIES[entity.lowercase()]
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

        fun detectBomAndConsume(stream: InputStream): Charset {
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
            return charset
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
