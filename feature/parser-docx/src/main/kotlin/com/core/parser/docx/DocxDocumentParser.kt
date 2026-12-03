package com.core.parser.docx

import com.core.model.DocumentNode
import com.core.model.InlineLink
import com.core.model.InlineSpan
import com.core.model.SpanType
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.parser.api.DocumentSession
import com.core.parser.api.DocumentSessionTocEntry
import com.core.parser.api.PagedDocumentParser
import com.core.parser.api.ParserException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Streaming and paged OpenXML DOCX Parsing Engine.
 *
 * - Reads directly from [ZipFile] via `openSession(file, mediaCacheDir)` without preloading
 *   `word/media` into RAM; `parse(inputStream)` streams to a temporary file cleaned up on exit.
 * - Uses streaming [XmlPullParser] with DOCTYPE/XXE rejection and bounded ZIP-bomb caps.
 * - Preserves `vMerge` table row structure with accurate `rowSpan` / `colSpan`, inline hyperlinks
 *   (`DocumentNode.InlineLink`), combined text + drawing paragraphs, explicit `PageBreak`s, and
 *   `word/numbering.xml` ordered/unordered list resolution.
 * - Implements [PagedDocumentParser] for fast page-by-page loading.
 */
class DocxDocumentParser : PagedDocumentParser {

    override val engineName: String = "OPENXML_DOCX_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/msword"
    )

    override fun canParse(mimeType: String): Boolean {
        val trimmed = mimeType.trim()
        return supportedMimeTypes.any { it.equals(trimmed, ignoreCase = true) } ||
            trimmed.lowercase().endsWith(".docx")
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        val tempFile = File.createTempFile("core_docx_", ".docx")
        try {
            copyStreamToTempFile(inputStream, tempFile)
            val parsed = parseFromZipFile(
                file = tempFile,
                mediaCacheDir = null,
                paginate = false
            )
            try {
                val mediaLoader = parsed.mediaLoader
                val flatNodes = mutableListOf<DocumentNode>()
                var readingOrder = 1
                for (item in parsed.flatItems) {
                    currentCoroutineContext().ensureActive()
                    when (item) {
                        is ParsedItem.ExplicitPageBreak -> {
                            flatNodes.add(
                                DocumentNode.PageBreak(
                                    readingOrder = readingOrder++,
                                    pageNumber = item.pageNumber,
                                    totalPages = parsed.totalExplicitPages
                                )
                            )
                        }
                        is ParsedItem.ReadyNode -> {
                            flatNodes.add(assignReadingOrder(item.node, readingOrder++))
                        }
                        is ParsedItem.PendingImage -> {
                            flatNodes.add(mediaLoader.materialize(item, readingOrder++))
                        }
                    }
                }
                if (flatNodes.isEmpty()) {
                    flatNodes.add(
                        DocumentNode.Paragraph(
                            readingOrder = 1,
                            text = "No readable content found in DOCX."
                        )
                    )
                }
                flatNodes
            } finally {
                runCatching { parsed.zipFile.close() }
            }
        } finally {
            tempFile.delete()
        }
    }

    override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession =
        withContext(Dispatchers.IO) {
            if (!file.exists() || !file.isFile) {
                throw ParserException("This Word file could not be opened.")
            }
            val parsed = parseFromZipFile(
                file = file,
                mediaCacheDir = mediaCacheDir,
                paginate = true
            )
            DocxDocumentSession(
                engineName = engineName,
                zipFile = parsed.zipFile,
                pages = parsed.virtualPages,
                pageTitles = parsed.pageTitles,
                tocOutline = parsed.tocOutline,
                mediaLoader = parsed.mediaLoader
            )
        }

    private suspend fun copyStreamToTempFile(inputStream: InputStream, tempFile: File) {
        val buffer = ByteArray(IO_BUFFER_SIZE)
        var totalBytes = 0L
        FileOutputStream(tempFile).use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = inputStream.read(buffer)
                if (read < 0) break
                totalBytes += read
                if (totalBytes > MAX_COMPRESSED_STREAM_BYTES) {
                    throw ParserException("DOCX input exceeds maximum supported size.")
                }
                out.write(buffer, 0, read)
            }
        }
    }

    private suspend fun parseFromZipFile(
        file: File,
        mediaCacheDir: File?,
        paginate: Boolean
    ): ParsedDocxArchive {
        val zipFile = try {
            ZipFile(file)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ParserException("This Word file could not be opened.", e)
        }

        return try {
            val cumulativeBytes = AtomicLong(0L)
            val entryLookup = indexZipEntries(zipFile)

            val relsEntry = findEntry(entryLookup, "word/_rels/document.xml.rels", "/document.xml.rels")
            val relsMap = if (relsEntry != null) {
                openBoundedEntryStream(zipFile, relsEntry, MAX_XML_ENTRY_BYTES, cumulativeBytes).use { stream ->
                    parseRelationships(stream)
                }
            } else {
                emptyMap()
            }

            val numberingEntry = findEntry(entryLookup, "word/numbering.xml", "/numbering.xml")
            val numbering = if (numberingEntry != null) {
                openBoundedEntryStream(zipFile, numberingEntry, MAX_XML_ENTRY_BYTES, cumulativeBytes).use { stream ->
                    parseNumbering(stream)
                }
            } else {
                NumberingDefinitions.EMPTY
            }

            val documentEntry = findEntry(entryLookup, "word/document.xml", "/document.xml")
                ?: entryLookup.entries.firstOrNull { it.key == "document.xml" }?.value
                ?: throw ParserException("This Word file could not be opened.")

            val mediaLoader = DocxMediaLoader(
                zipFile = zipFile,
                entryLookup = entryLookup,
                relsMap = relsMap,
                mediaCacheDir = mediaCacheDir,
                cumulativeBytes = cumulativeBytes
            )

            val streamItems = openBoundedEntryStream(
                zipFile = zipFile,
                entry = documentEntry,
                maxEntryBytes = MAX_XML_ENTRY_BYTES,
                cumulativeBytes = cumulativeBytes
            ).use { docStream ->
                parseDocumentXml(docStream, relsMap, numbering, mediaLoader)
            }

            if (!paginate) {
                var explicitPageNum = 1
                val indexedFlat = ArrayList<ParsedItem>(streamItems.size)
                for (item in streamItems) {
                    when (item) {
                        is ParsedItem.ExplicitPageBreak -> {
                            explicitPageNum++
                            indexedFlat.add(ParsedItem.ExplicitPageBreak(explicitPageNum))
                        }
                        else -> indexedFlat.add(item)
                    }
                }
                ParsedDocxArchive(
                    zipFile = zipFile,
                    mediaLoader = mediaLoader,
                    flatItems = indexedFlat,
                    totalExplicitPages = explicitPageNum,
                    virtualPages = emptyList(),
                    pageTitles = emptyList(),
                    tocOutline = emptyList()
                )
            } else {
                val (virtualPages, pageTitles, tocOutline) = paginateItems(streamItems)
                ParsedDocxArchive(
                    zipFile = zipFile,
                    mediaLoader = mediaLoader,
                    flatItems = emptyList(),
                    totalExplicitPages = 1,
                    virtualPages = virtualPages,
                    pageTitles = pageTitles,
                    tocOutline = tocOutline
                )
            }
        } catch (e: CancellationException) {
            runCatching { zipFile.close() }
            throw e
        } catch (e: ParserException) {
            runCatching { zipFile.close() }
            throw e
        } catch (e: Exception) {
            runCatching { zipFile.close() }
            throw ParserException("This Word file could not be opened.", e)
        }
    }

    private fun indexZipEntries(zipFile: ZipFile): Map<String, ZipEntry> {
        val map = LinkedHashMap<String, ZipEntry>()
        val entries = zipFile.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory) continue
            val normalized = entry.name.replace('\\', '/').trimStart('/')
            map[normalized.lowercase()] = entry
        }
        return map
    }

    private fun findEntry(
        entryLookup: Map<String, ZipEntry>,
        exactPath: String,
        suffix: String
    ): ZipEntry? {
        return entryLookup[exactPath.lowercase()]
            ?: entryLookup.entries.firstOrNull { it.key.endsWith(suffix.lowercase()) }?.value
    }

    private fun openBoundedEntryStream(
        zipFile: ZipFile,
        entry: ZipEntry,
        maxEntryBytes: Long,
        cumulativeBytes: AtomicLong
    ): InputStream {
        if (entry.size > maxEntryBytes) {
            throw ParserException("DOCX entry '${entry.name}' exceeds maximum allowed uncompressed size.")
        }
        if (entry.size > 0 && cumulativeBytes.get() + entry.size > MAX_CUMULATIVE_UNCOMPRESSED_BYTES) {
            throw ParserException("DOCX archive exceeds maximum cumulative uncompressed size.")
        }
        val raw = zipFile.getInputStream(entry)
        return BoundedZipEntryInputStream(
            delegate = BufferedInputStream(raw, IO_BUFFER_SIZE),
            entryName = entry.name,
            maxEntryBytes = maxEntryBytes,
            cumulativeCounter = cumulativeBytes,
            maxCumulativeBytes = MAX_CUMULATIVE_UNCOMPRESSED_BYTES
        )
    }

    // -------------------------------------------------------------------------
    // Relationships & Numbering (XmlPullParser)
    // -------------------------------------------------------------------------

    private suspend fun parseRelationships(xmlStream: InputStream): Map<String, RelationshipInfo> {
        val map = HashMap<String, RelationshipInfo>()
        val parser = newXmlPullParser()
        parser.setInput(xmlStream, null)
        val counter = IntArray(1)

        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.localName() == "Relationship") {
                val id = parser.attr("Id").orEmpty()
                val target = parser.attr("Target").orEmpty()
                val type = parser.attr("Type").orEmpty()
                val targetMode = parser.attr("TargetMode").orEmpty()
                if (id.isNotBlank() && target.isNotBlank()) {
                    map[id] = RelationshipInfo(id = id, target = target, type = type, targetMode = targetMode)
                }
            }
            event = nextXmlToken(parser, counter)
        }
        return map
    }

    private suspend fun parseNumbering(xmlStream: InputStream): NumberingDefinitions {
        val abstractNums = HashMap<String, MutableMap<Int, LevelSpec>>()
        val numToAbstract = HashMap<String, String>()
        val numOverrides = HashMap<String, MutableMap<Int, LevelSpec>>()

        val parser = newXmlPullParser()
        parser.setInput(xmlStream, null)
        val counter = IntArray(1)

        var currentAbstractId: String? = null
        var currentNumId: String? = null
        var currentLvl: Int? = null
        var inLvlOverride = false
        var currentFmt: String? = null
        var currentStart: Int? = null

        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "abstractNum" -> {
                            currentAbstractId = parser.attr("abstractNumId")
                        }
                        "num" -> {
                            currentNumId = parser.attr("numId")
                        }
                        "abstractNumId" -> {
                            val absId = parser.attr("val")
                            if (currentNumId != null && !absId.isNullOrBlank()) {
                                numToAbstract[currentNumId] = absId
                            }
                        }
                        "lvlOverride" -> {
                            inLvlOverride = true
                            currentLvl = parser.attr("ilvl")?.toIntOrNull()
                            currentFmt = null
                            currentStart = null
                        }
                        "lvl" -> {
                            val ilvl = parser.attr("ilvl")?.toIntOrNull()
                            if (ilvl != null) {
                                currentLvl = ilvl
                            }
                            currentFmt = null
                            currentStart = null
                        }
                        "numFmt" -> {
                            currentFmt = parser.attr("val")
                        }
                        "start" -> {
                            currentStart = parser.attr("val")?.toIntOrNull()
                        }
                        "startOverride" -> {
                            if (inLvlOverride && currentStart == null) {
                                currentStart = parser.attr("val")?.toIntOrNull()
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.localName()) {
                        "lvl" -> {
                            val lvl = currentLvl
                            if (lvl != null && (currentFmt != null || currentStart != null)) {
                                val spec = LevelSpec(
                                    numFmt = currentFmt,
                                    start = currentStart ?: 1
                                )
                                if (currentAbstractId != null) {
                                    abstractNums
                                        .getOrPut(currentAbstractId) { HashMap() }[lvl] = spec
                                } else if (currentNumId != null && inLvlOverride) {
                                    numOverrides
                                        .getOrPut(currentNumId) { HashMap() }[lvl] = spec
                                }
                            }
                            if (!inLvlOverride) {
                                currentLvl = null
                                currentFmt = null
                                currentStart = null
                            }
                        }
                        "lvlOverride" -> {
                            val lvl = currentLvl
                            if (currentNumId != null && lvl != null && (currentFmt != null || currentStart != null)) {
                                val existing = numOverrides
                                    .getOrPut(currentNumId) { HashMap() }[lvl]
                                numOverrides[currentNumId]!![lvl] = LevelSpec(
                                    numFmt = currentFmt ?: existing?.numFmt,
                                    start = currentStart ?: existing?.start ?: 1
                                )
                            }
                            inLvlOverride = false
                            currentLvl = null
                            currentFmt = null
                            currentStart = null
                        }
                        "abstractNum" -> currentAbstractId = null
                        "num" -> currentNumId = null
                    }
                }
            }
            event = nextXmlToken(parser, counter)
        }

        return NumberingDefinitions(
            abstractNums = abstractNums,
            numToAbstract = numToAbstract,
            numOverrides = numOverrides
        )
    }

    // -------------------------------------------------------------------------
    // Document Body Streaming Parser (XmlPullParser)
    // -------------------------------------------------------------------------

    private suspend fun parseDocumentXml(
        xmlStream: InputStream,
        relsMap: Map<String, RelationshipInfo>,
        numbering: NumberingDefinitions,
        mediaLoader: DocxMediaLoader
    ): List<ParsedItem> {
        val parser = newXmlPullParser()
        parser.setInput(xmlStream, null)
        val counter = IntArray(1)

        val items = mutableListOf<ParsedItem>()
        val listCounters = HashMap<String, Int>()
        val breakState = PageBreakEmitState()

        var foundBody = false
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.localName() == "body") {
                foundBody = true
                parseBodyContainer(
                    parser = parser,
                    endTagName = "body",
                    relsMap = relsMap,
                    numbering = numbering,
                    mediaLoader = mediaLoader,
                    listCounters = listCounters,
                    breakState = breakState,
                    items = items,
                    counter = counter
                )
                break
            }
            event = nextXmlToken(parser, counter)
        }

        if (!foundBody) return emptyList()
        return items
    }

    private suspend fun parseBodyContainer(
        parser: XmlPullParser,
        endTagName: String,
        relsMap: Map<String, RelationshipInfo>,
        numbering: NumberingDefinitions,
        mediaLoader: DocxMediaLoader,
        listCounters: MutableMap<String, Int>,
        breakState: PageBreakEmitState,
        items: MutableList<ParsedItem>,
        counter: IntArray
    ) {
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "p" -> {
                            parseParagraphElement(
                                parser = parser,
                                relsMap = relsMap,
                                numbering = numbering,
                                mediaLoader = mediaLoader,
                                listCounters = listCounters,
                                breakState = breakState,
                                items = items,
                                counter = counter
                            )
                        }
                        "tbl" -> {
                            val table = parseTableElement(parser, counter)
                            if (table != null) {
                                items.add(ParsedItem.ReadyNode(table))
                                breakState.onContentEmitted()
                            }
                        }
                        "sdt", "sdtContent", "customXml", "ins" -> {
                            val wrapperName = parser.localName()
                            parseBodyContainer(
                                parser = parser,
                                endTagName = wrapperName,
                                relsMap = relsMap,
                                numbering = numbering,
                                mediaLoader = mediaLoader,
                                listCounters = listCounters,
                                breakState = breakState,
                                items = items,
                                counter = counter
                            )
                        }
                        "sectPr" -> {
                            // Trailing <w:sectPr> directly under <w:body> defines document page geometry, not a break.
                            skipCurrentElement(parser, counter)
                        }
                        else -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == endTagName) return
                }
            }
            event = nextXmlToken(parser, counter)
        }
    }

    // -------------------------------------------------------------------------
    // Paragraph, Runs, Hyperlinks, Drawings & PageBreaks
    // -------------------------------------------------------------------------

    private suspend fun parseParagraphElement(
        parser: XmlPullParser,
        relsMap: Map<String, RelationshipInfo>,
        numbering: NumberingDefinitions,
        mediaLoader: DocxMediaLoader,
        listCounters: MutableMap<String, Int>,
        breakState: PageBreakEmitState,
        items: MutableList<ParsedItem>,
        counter: IntArray
    ) {
        val props = ParagraphProps()
        val acc = ParagraphAccumulator()

        fun emitPageBreak(fromLastRendered: Boolean) {
            if (fromLastRendered && breakState.justEmittedExplicitBreakWithoutContent) {
                return
            }
            items.add(ParsedItem.ExplicitPageBreak(0))
            breakState.onBreakEmitted(isExplicitNonRendered = !fromLastRendered)
        }

        fun flushSegment() {
            val rawText = acc.text.toString()
            val (trimmed, adjSpans, adjLinks) = trimWithOffsets(rawText, acc.spans, acc.links)

            val textNode: DocumentNode? = if (trimmed.isNotEmpty()) {
                val headingLevel = extractHeadingLevel(props.styleVal)
                val numId = props.numId
                val isList = !numId.isNullOrBlank() && numId != "0"
                val isBold = adjSpans.any { it.type == SpanType.BOLD } || props.pBold || acc.anyRunBold
                val isItalic = adjSpans.any { it.type == SpanType.ITALIC } || props.pItalic || acc.anyRunItalic
                val fontSize = props.pFontSize ?: acc.firstRunFontSize

                when {
                    isList -> {
                        val isOrdered = numbering.isOrdered(numId, props.ilvl)
                            ?: props.styleVal?.lowercase()?.let {
                                it.contains("number") || it.contains("ordered")
                            }
                            ?: false
                        val counterKey = "${numId}_${props.ilvl}"
                        val itemIndex = if (isOrdered) {
                            val current = listCounters[counterKey]
                            val nextVal = if (current == null) {
                                numbering.startValue(numId, props.ilvl)
                            } else {
                                current + 1
                            }
                            listCounters[counterKey] = nextVal
                            nextVal
                        } else {
                            1
                        }
                        DocumentNode.ListItem(
                            readingOrder = 0,
                            text = trimmed,
                            isOrdered = isOrdered,
                            level = props.ilvl,
                            itemIndex = itemIndex,
                            spans = adjSpans,
                            alignment = props.alignment,
                            fontSize = fontSize,
                            isBold = isBold,
                            isItalic = isItalic,
                            links = adjLinks
                        )
                    }
                    headingLevel != null && headingLevel > 0 -> {
                        DocumentNode.Heading(
                            readingOrder = 0,
                            text = trimmed,
                            level = headingLevel,
                            spans = adjSpans,
                            alignment = props.alignment,
                            fontSize = fontSize,
                            isBold = isBold,
                            isItalic = isItalic,
                            links = adjLinks
                        )
                    }
                    adjLinks.size == 1 && adjLinks[0].start == 0 && adjLinks[0].end == trimmed.length -> {
                        DocumentNode.Link(
                            readingOrder = 0,
                            text = trimmed,
                            url = adjLinks[0].url
                        )
                    }
                    adjLinks.isEmpty() &&
                        (trimmed.startsWith("http://") || trimmed.startsWith("https://")) &&
                        !trimmed.contains(' ') -> {
                        DocumentNode.Link(
                            readingOrder = 0,
                            text = trimmed,
                            url = trimmed
                        )
                    }
                    else -> {
                        DocumentNode.Paragraph(
                            readingOrder = 0,
                            text = trimmed,
                            spans = adjSpans,
                            alignment = props.alignment,
                            fontSize = fontSize,
                            isBold = isBold,
                            isItalic = isItalic,
                            links = adjLinks
                        )
                    }
                }
            } else {
                null
            }

            val pendingImages = acc.images.map { img ->
                val resolvedAlt = img.altText?.takeIf { it.isNotBlank() }
                    ?: trimmed.takeIf { it.isNotBlank() }
                    ?: "Document embedded image"
                val resolvedCaption = trimmed.takeIf { it.isNotBlank() }
                ParsedItem.PendingImage(
                    contentDescription = resolvedAlt,
                    caption = resolvedCaption,
                    mediaZipEntryName = img.rId?.let { mediaLoader.resolveMediaEntryName(it) }
                )
            }

            if (acc.imageBeforeText) {
                for (img in pendingImages) {
                    items.add(img)
                    breakState.onContentEmitted()
                }
                if (textNode != null) {
                    items.add(ParsedItem.ReadyNode(textNode))
                    breakState.onContentEmitted()
                }
            } else {
                if (textNode != null) {
                    items.add(ParsedItem.ReadyNode(textNode))
                    breakState.onContentEmitted()
                }
                for (img in pendingImages) {
                    items.add(img)
                    breakState.onContentEmitted()
                }
            }

            acc.reset()
        }

        parseParagraphChildren(
            parser = parser,
            endTagName = "p",
            props = props,
            acc = acc,
            relsMap = relsMap,
            onFlushAndPageBreak = { fromLastRendered ->
                flushSegment()
                emitPageBreak(fromLastRendered)
            },
            onPageBreakBefore = {
                emitPageBreak(fromLastRendered = false)
            },
            counter = counter
        )

        flushSegment()
        if (props.sectBreakAfter) {
            emitPageBreak(fromLastRendered = false)
        }
    }

    private suspend fun parseParagraphChildren(
        parser: XmlPullParser,
        endTagName: String,
        props: ParagraphProps,
        acc: ParagraphAccumulator,
        relsMap: Map<String, RelationshipInfo>,
        onFlushAndPageBreak: (fromLastRendered: Boolean) -> Unit,
        onPageBreakBefore: () -> Unit,
        counter: IntArray
    ) {
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "pPr" -> {
                            parseParagraphProperties(parser, props, counter)
                            if (props.pageBreakBefore) {
                                onPageBreakBefore()
                                props.pageBreakBefore = false
                            }
                        }
                        "r" -> {
                            parseRunElement(
                                parser = parser,
                                acc = acc,
                                onFlushAndPageBreak = onFlushAndPageBreak,
                                counter = counter
                            )
                        }
                        "hyperlink" -> {
                            val rId = parser.relAttr("id")
                            val anchor = parser.attr("anchor")
                            val targetUrl = rId?.let { relsMap[it]?.target }?.takeIf { it.isNotBlank() }
                                ?: anchor?.takeIf { it.isNotBlank() }?.let { "#$it" }
                            val linkStart = acc.text.length
                            parseParagraphChildren(
                                parser = parser,
                                endTagName = "hyperlink",
                                props = props,
                                acc = acc,
                                relsMap = relsMap,
                                onFlushAndPageBreak = onFlushAndPageBreak,
                                onPageBreakBefore = onPageBreakBefore,
                                counter = counter
                            )
                            val linkEnd = acc.text.length
                            if (!targetUrl.isNullOrBlank() && linkEnd > linkStart) {
                                acc.links.add(InlineLink(start = linkStart, end = linkEnd, url = targetUrl))
                            }
                        }
                        "sdt", "sdtContent", "fldSimple", "ins", "smartTag", "Choice" -> {
                            val wrapper = parser.localName()
                            parseParagraphChildren(
                                parser = parser,
                                endTagName = wrapper,
                                props = props,
                                acc = acc,
                                relsMap = relsMap,
                                onFlushAndPageBreak = onFlushAndPageBreak,
                                onPageBreakBefore = onPageBreakBefore,
                                counter = counter
                            )
                        }
                        "AlternateContent" -> {
                            parseAlternateContentInParagraph(
                                parser = parser,
                                props = props,
                                acc = acc,
                                relsMap = relsMap,
                                onFlushAndPageBreak = onFlushAndPageBreak,
                                onPageBreakBefore = onPageBreakBefore,
                                counter = counter
                            )
                        }
                        "del", "Fallback", "pPrChange", "rPrChange", "bookmarkStart", "bookmarkEnd" -> {
                            skipCurrentElement(parser, counter)
                        }
                        else -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == endTagName) return
                }
            }
            event = nextXmlToken(parser, counter)
        }
    }

    private suspend fun parseAlternateContentInParagraph(
        parser: XmlPullParser,
        props: ParagraphProps,
        acc: ParagraphAccumulator,
        relsMap: Map<String, RelationshipInfo>,
        onFlushAndPageBreak: (fromLastRendered: Boolean) -> Unit,
        onPageBreakBefore: () -> Unit,
        counter: IntArray
    ) {
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "Choice" -> {
                            parseParagraphChildren(
                                parser = parser,
                                endTagName = "Choice",
                                props = props,
                                acc = acc,
                                relsMap = relsMap,
                                onFlushAndPageBreak = onFlushAndPageBreak,
                                onPageBreakBefore = onPageBreakBefore,
                                counter = counter
                            )
                        }
                        else -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "AlternateContent") return
                }
            }
            event = nextXmlToken(parser, counter)
        }
    }

    private suspend fun parseParagraphProperties(
        parser: XmlPullParser,
        props: ParagraphProps,
        counter: IntArray
    ) {
        var inNumPr = false
        var inRPr = false
        var inSectPr = false
        var sectType: String? = null

        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "pStyle" -> props.styleVal = parser.attr("val")
                        "jc" -> props.alignment = parseAlignment(parser.attr("val"))
                        "pageBreakBefore" -> {
                            if (isToggleEnabled(parser.attr("val"))) {
                                props.pageBreakBefore = true
                            }
                        }
                        "numPr" -> inNumPr = true
                        "ilvl" -> if (inNumPr) {
                            props.ilvl = parser.attr("val")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                        }
                        "numId" -> if (inNumPr) {
                            props.numId = parser.attr("val")
                        }
                        "rPr" -> inRPr = true
                        "sz" -> if (inRPr && props.pFontSize == null) {
                            val halfPts = parser.attr("val")?.toIntOrNull()
                            if (halfPts != null && halfPts > 0) {
                                props.pFontSize = halfPts / 2f
                            }
                        }
                        "b" -> if (inRPr && isToggleEnabled(parser.attr("val"))) {
                            props.pBold = true
                        }
                        "i" -> if (inRPr && isToggleEnabled(parser.attr("val"))) {
                            props.pItalic = true
                        }
                        "sectPr" -> {
                            inSectPr = true
                            sectType = null
                        }
                        "type" -> if (inSectPr) {
                            sectType = parser.attr("val")
                        }
                        "pPrChange" -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.localName()) {
                        "numPr" -> inNumPr = false
                        "rPr" -> inRPr = false
                        "sectPr" -> {
                            if (inSectPr && !sectType.equals("continuous", ignoreCase = true)) {
                                props.sectBreakAfter = true
                            }
                            inSectPr = false
                        }
                        "pPr" -> return
                    }
                }
            }
            event = nextXmlToken(parser, counter)
        }
    }

    private suspend fun parseRunElement(
        parser: XmlPullParser,
        acc: ParagraphAccumulator,
        onFlushAndPageBreak: (fromLastRendered: Boolean) -> Unit,
        counter: IntArray
    ) {
        val runStyle = RunStyle()
        val runText = StringBuilder()

        fun commitRunText() {
            if (runText.isEmpty()) return
            val str = runText.toString()
            runText.setLength(0)

            val start = acc.text.length
            acc.text.append(str)
            val end = acc.text.length

            if (runStyle.bold) {
                acc.spans.add(InlineSpan(start, end, SpanType.BOLD))
                acc.anyRunBold = true
            }
            if (runStyle.italic) {
                acc.spans.add(InlineSpan(start, end, SpanType.ITALIC))
                acc.anyRunItalic = true
            }
            if (runStyle.underline) {
                acc.spans.add(InlineSpan(start, end, SpanType.UNDERLINE))
            }
            if (runStyle.strike) {
                acc.spans.add(InlineSpan(start, end, SpanType.STRIKETHROUGH))
            }
            if (acc.firstRunFontSize == null && runStyle.fontSize != null) {
                acc.firstRunFontSize = runStyle.fontSize
            }
        }

        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "rPr" -> parseRunProperties(parser, runStyle, counter)
                        "t" -> collectTextContent(parser, "t", runText, counter)
                        "tab", "cr" -> runText.append(' ')
                        "br" -> {
                            val brType = parser.attr("type")
                            if (brType.equals("page", ignoreCase = true)) {
                                commitRunText()
                                onFlushAndPageBreak(false)
                            } else {
                                runText.append(' ')
                            }
                            skipCurrentElement(parser, counter)
                        }
                        "lastRenderedPageBreak" -> {
                            commitRunText()
                            onFlushAndPageBreak(true)
                            skipCurrentElement(parser, counter)
                        }
                        "drawing", "pict" -> {
                            val tag = parser.localName()
                            val img = parseDrawingOrPict(parser, tag, counter)
                            if (img != null) {
                                // Determine reading order relative to any text already collected
                                if (runText.isBlank() && acc.text.isBlank() && acc.images.isEmpty()) {
                                    acc.imageBeforeText = true
                                }
                                acc.images.add(img)
                            }
                        }
                        "AlternateContent" -> {
                            parseAlternateContentInRun(parser, acc, runText, ::commitRunText, counter)
                        }
                        "delText", "instrText", "fldChar" -> skipCurrentElement(parser, counter)
                        else -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "r") {
                        commitRunText()
                        return
                    }
                }
            }
            event = nextXmlToken(parser, counter)
        }
        commitRunText()
    }

    private suspend fun parseAlternateContentInRun(
        parser: XmlPullParser,
        acc: ParagraphAccumulator,
        runText: StringBuilder,
        commitRunText: () -> Unit,
        counter: IntArray
    ) {
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "Choice" -> {
                            var choiceEvent = nextXmlToken(parser, counter)
                            while (choiceEvent != XmlPullParser.END_DOCUMENT) {
                                when (choiceEvent) {
                                    XmlPullParser.START_TAG -> {
                                        when (parser.localName()) {
                                            "drawing", "pict" -> {
                                                val tag = parser.localName()
                                                val img = parseDrawingOrPict(parser, tag, counter)
                                                if (img != null) {
                                                    if (runText.isBlank() && acc.text.isBlank() && acc.images.isEmpty()) {
                                                        acc.imageBeforeText = true
                                                    }
                                                    acc.images.add(img)
                                                }
                                            }
                                            "t" -> collectTextContent(parser, "t", runText, counter)
                                            else -> skipCurrentElement(parser, counter)
                                        }
                                    }
                                    XmlPullParser.END_TAG -> {
                                        if (parser.localName() == "Choice") break
                                    }
                                }
                                choiceEvent = nextXmlToken(parser, counter)
                            }
                        }
                        else -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "AlternateContent") {
                        commitRunText()
                        return
                    }
                }
            }
            event = nextXmlToken(parser, counter)
        }
    }

    private suspend fun parseRunProperties(
        parser: XmlPullParser,
        style: RunStyle,
        counter: IntArray
    ) {
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "b" -> style.bold = isToggleEnabled(parser.attr("val"))
                        "i" -> style.italic = isToggleEnabled(parser.attr("val"))
                        "u" -> {
                            val uVal = parser.attr("val")
                            style.underline = !uVal.equals("none", ignoreCase = true) &&
                                !uVal.equals("false", ignoreCase = true) &&
                                uVal != "0"
                        }
                        "strike" -> style.strike = isToggleEnabled(parser.attr("val"))
                        "sz" -> {
                            val halfPts = parser.attr("val")?.toIntOrNull()
                            if (halfPts != null && halfPts > 0) {
                                style.fontSize = halfPts / 2f
                            }
                        }
                        "rPrChange" -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "rPr") return
                }
            }
            event = nextXmlToken(parser, counter)
        }
    }

    private suspend fun parseDrawingOrPict(
        parser: XmlPullParser,
        endTagName: String,
        counter: IntArray
    ): RawImageRef? {
        var altText: String? = null
        var rId: String? = null

        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "docPr" -> {
                            if (altText.isNullOrBlank()) {
                                altText = parser.attr("descr")?.takeIf { it.isNotBlank() }
                                    ?: parser.attr("title")?.takeIf { it.isNotBlank() }
                                    ?: parser.attr("name")?.takeIf { it.isNotBlank() }
                            }
                        }
                        "cNvPr" -> {
                            if (altText.isNullOrBlank()) {
                                altText = parser.attr("descr")?.takeIf { it.isNotBlank() }
                                    ?: parser.attr("title")?.takeIf { it.isNotBlank() }
                                    ?: parser.attr("name")?.takeIf { it.isNotBlank() }
                            }
                        }
                        "blip" -> {
                            if (rId.isNullOrBlank()) {
                                rId = parser.relAttr("embed")?.takeIf { it.isNotBlank() }
                                    ?: parser.relAttr("link")?.takeIf { it.isNotBlank() }
                            }
                        }
                        "imagedata" -> {
                            if (rId.isNullOrBlank()) {
                                rId = parser.relAttr("id")?.takeIf { it.isNotBlank() }
                                    ?: parser.attr("id")?.takeIf { it.isNotBlank() }
                            }
                        }
                        "txbxContent", "Fallback" -> {
                            skipCurrentElement(parser, counter)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == endTagName) {
                        return RawImageRef(altText = altText, rId = rId)
                    }
                }
            }
            event = nextXmlToken(parser, counter)
        }
        return RawImageRef(altText = altText, rId = rId)
    }

    // -------------------------------------------------------------------------
    // Table Parser with vMerge + gridSpan + Nested Table Isolation
    // -------------------------------------------------------------------------

    private suspend fun parseTableElement(
        parser: XmlPullParser,
        counter: IntArray
    ): DocumentNode.Table? {
        var caption: String? = null
        val rows = mutableListOf<MutableList<MutableParsedCell>>()
        val explicitHeaderFlags = mutableListOf<Boolean>()

        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "tblPr" -> {
                            caption = parseTablePropertiesCaption(parser, counter) ?: caption
                        }
                        "tr" -> {
                            val parsedRow = parseTableRowElement(parser, counter)
                            if (parsedRow.cells.isNotEmpty()) {
                                rows.add(parsedRow.cells)
                                explicitHeaderFlags.add(parsedRow.isExplicitHeader)
                            }
                        }
                        "sdt", "sdtContent" -> {
                            // Unwrap SDT wrappers around rows
                            val wrapperName = parser.localName()
                            parseTableRowsWrapper(parser, wrapperName, rows, explicitHeaderFlags, counter)
                        }
                        else -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "tbl") break
                }
            }
            event = nextXmlToken(parser, counter)
        }

        if (rows.isEmpty()) return null

        val anyExplicitHeader = explicitHeaderFlags.any { it }

        // Compute rowSpan across grid columns for <w:vMerge w:val="restart"/> -> <w:vMerge/>
        val activeOrigins = HashMap<Int, Pair<Int, Int>>() // gridCol -> (rowIdx, cellIdx)
        for (rowIdx in rows.indices) {
            val row = rows[rowIdx]
            val incrementedThisRow = HashSet<Pair<Int, Int>>()
            var gridCol = 0
            for (cellIdx in row.indices) {
                val cellData = row[cellIdx]
                val span = cellData.colSpan.coerceAtLeast(1)
                when (cellData.vMerge) {
                    VMergeState.RESTART -> {
                        for (c in gridCol until gridCol + span) {
                            activeOrigins[c] = rowIdx to cellIdx
                        }
                    }
                    VMergeState.CONTINUE -> {
                        val origin = activeOrigins[gridCol]
                        if (origin != null && incrementedThisRow.add(origin)) {
                            rows[origin.first][origin.second].rowSpan += 1
                        }
                    }
                    VMergeState.NONE -> {
                        for (c in gridCol until gridCol + span) {
                            activeOrigins.remove(c)
                        }
                    }
                }
                gridCol += span
            }
        }

        val finalRows = rows.mapIndexed { rowIdx, cellList ->
            val isHeaderRow = if (anyExplicitHeader) explicitHeaderFlags[rowIdx] else rowIdx == 0
            TableRow(
                cells = cellList.map { c ->
                    TableCell(
                        text = c.text,
                        isHeader = isHeaderRow,
                        colSpan = c.colSpan,
                        rowSpan = c.rowSpan,
                        alignment = c.alignment,
                        fontSize = c.fontSize,
                        isBold = isHeaderRow || c.isBold,
                        isItalic = c.isItalic
                    )
                }
            )
        }

        return DocumentNode.Table(
            readingOrder = 0,
            rows = finalRows,
            caption = caption
        )
    }

    private suspend fun parseTableRowsWrapper(
        parser: XmlPullParser,
        endTagName: String,
        rows: MutableList<MutableList<MutableParsedCell>>,
        explicitHeaderFlags: MutableList<Boolean>,
        counter: IntArray
    ) {
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "tr" -> {
                            val parsedRow = parseTableRowElement(parser, counter)
                            if (parsedRow.cells.isNotEmpty()) {
                                rows.add(parsedRow.cells)
                                explicitHeaderFlags.add(parsedRow.isExplicitHeader)
                            }
                        }
                        "sdt", "sdtContent" -> {
                            parseTableRowsWrapper(parser, parser.localName(), rows, explicitHeaderFlags, counter)
                        }
                        else -> skipCurrentElement(parser, counter)
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == endTagName) return
                }
            }
            event = nextXmlToken(parser, counter)
        }
    }

    private suspend fun parseTablePropertiesCaption(
        parser: XmlPullParser,
        counter: IntArray
    ): String? {
        var caption: String? = null
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (parser.localName() == "tblCaption") {
                        caption = parser.attr("val")?.takeIf { it.isNotBlank() }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "tblPr") return caption
                }
            }
            event = nextXmlToken(parser, counter)
        }
        return caption
    }

    private suspend fun parseTableRowElement(
        parser: XmlPullParser,
        counter: IntArray
    ): ParsedRowResult {
        var isExplicitHeader = false
        val cells = mutableListOf<MutableParsedCell>()

        suspend fun handleRowChildren(endTag: String) {
            var event = nextXmlToken(parser, counter)
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.localName()) {
                            "trPr" -> {
                                isExplicitHeader = parseRowPropertiesHeader(parser, counter) || isExplicitHeader
                            }
                            "tc" -> {
                                cells.add(parseTableCellElement(parser, counter))
                            }
                            "sdt", "sdtContent" -> {
                                handleRowChildren(parser.localName())
                            }
                            else -> skipCurrentElement(parser, counter)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.localName() == endTag) return
                    }
                }
                event = nextXmlToken(parser, counter)
            }
        }

        handleRowChildren("tr")
        return ParsedRowResult(cells = cells, isExplicitHeader = isExplicitHeader)
    }

    private suspend fun parseRowPropertiesHeader(
        parser: XmlPullParser,
        counter: IntArray
    ): Boolean {
        var isHeader = false
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (parser.localName() == "tblHeader" && isToggleEnabled(parser.attr("val"))) {
                        isHeader = true
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "trPr") return isHeader
                }
            }
            event = nextXmlToken(parser, counter)
        }
        return isHeader
    }

    private suspend fun parseTableCellElement(
        parser: XmlPullParser,
        counter: IntArray
    ): MutableParsedCell {
        var colSpan = 1
        var vMerge = VMergeState.NONE
        val paragraphTexts = mutableListOf<String>()
        var firstParaAlignment: TextAlignment? = null
        var firstParaFontSize: Float? = null
        var firstParaBold: Boolean? = null
        var firstParaItalic: Boolean? = null

        suspend fun handleCellChildren(endTag: String) {
            var event = nextXmlToken(parser, counter)
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.localName()) {
                            "tcPr" -> {
                                val (gs, vm) = parseCellProperties(parser, counter)
                                colSpan = gs
                                vMerge = vm
                            }
                            "p" -> {
                                val cp = parseCellParagraph(parser, counter)
                                if (firstParaAlignment == null) {
                                    firstParaAlignment = cp.alignment
                                    firstParaFontSize = cp.fontSize
                                    firstParaBold = cp.isBold
                                    firstParaItalic = cp.isItalic
                                }
                                if (cp.text.isNotBlank()) {
                                    paragraphTexts.add(cp.text)
                                }
                            }
                            "sdt", "sdtContent", "ins" -> {
                                handleCellChildren(parser.localName())
                            }
                            "tbl" -> {
                                // Strictly isolate nested tables so they never bleed into parent cell text
                                skipCurrentElement(parser, counter)
                            }
                            else -> skipCurrentElement(parser, counter)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.localName() == endTag) return
                    }
                }
                event = nextXmlToken(parser, counter)
            }
        }

        handleCellChildren("tc")

        return MutableParsedCell(
            text = paragraphTexts.joinToString(" ").trim(),
            colSpan = colSpan,
            rowSpan = 1,
            vMerge = vMerge,
            alignment = firstParaAlignment ?: TextAlignment.LEFT,
            fontSize = firstParaFontSize,
            isBold = firstParaBold ?: false,
            isItalic = firstParaItalic ?: false
        )
    }

    private suspend fun parseCellProperties(
        parser: XmlPullParser,
        counter: IntArray
    ): Pair<Int, VMergeState> {
        var colSpan = 1
        var vMerge = VMergeState.NONE

        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.localName()) {
                        "gridSpan" -> {
                            colSpan = parser.attr("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        }
                        "vMerge" -> {
                            val vmVal = parser.attr("val").orEmpty()
                            vMerge = if (vmVal.equals("restart", ignoreCase = true)) {
                                VMergeState.RESTART
                            } else {
                                VMergeState.CONTINUE
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localName() == "tcPr") return colSpan to vMerge
                }
            }
            event = nextXmlToken(parser, counter)
        }
        return colSpan to vMerge
    }

    private suspend fun parseCellParagraph(
        parser: XmlPullParser,
        counter: IntArray
    ): CellParagraphInfo {
        val props = ParagraphProps()
        val text = StringBuilder()
        var anyBold = false
        var anyItalic = false
        var firstRunFontSize: Float? = null

        suspend fun handleChildren(endTag: String) {
            var event = nextXmlToken(parser, counter)
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.localName()) {
                            "pPr" -> parseParagraphProperties(parser, props, counter)
                            "r" -> {
                                val style = RunStyle()
                                var rEvent = nextXmlToken(parser, counter)
                                while (rEvent != XmlPullParser.END_DOCUMENT) {
                                    when (rEvent) {
                                        XmlPullParser.START_TAG -> {
                                            when (parser.localName()) {
                                                "rPr" -> parseRunProperties(parser, style, counter)
                                                "t" -> collectTextContent(parser, "t", text, counter)
                                                "br", "cr", "tab" -> {
                                                    text.append(' ')
                                                    skipCurrentElement(parser, counter)
                                                }
                                                "delText", "instrText" -> skipCurrentElement(parser, counter)
                                                else -> skipCurrentElement(parser, counter)
                                            }
                                        }
                                        XmlPullParser.END_TAG -> {
                                            if (parser.localName() == "r") break
                                        }
                                    }
                                    rEvent = nextXmlToken(parser, counter)
                                }
                                if (style.bold) anyBold = true
                                if (style.italic) anyItalic = true
                                if (firstRunFontSize == null && style.fontSize != null) {
                                    firstRunFontSize = style.fontSize
                                }
                            }
                            "hyperlink", "sdt", "sdtContent", "fldSimple", "ins", "smartTag" -> {
                                handleChildren(parser.localName())
                            }
                            else -> skipCurrentElement(parser, counter)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.localName() == endTag) return
                    }
                }
                event = nextXmlToken(parser, counter)
            }
        }

        handleChildren("p")
        return CellParagraphInfo(
            text = text.toString().trim(),
            alignment = props.alignment,
            fontSize = props.pFontSize ?: firstRunFontSize,
            isBold = props.pBold || anyBold,
            isItalic = props.pItalic || anyItalic
        )
    }

    // -------------------------------------------------------------------------
    // Pagination (Explicit Breaks + <=18 Nodes/Page + <=150-Row Table Slices)
    // -------------------------------------------------------------------------

    private fun paginateItems(
        items: List<ParsedItem>
    ): Triple<List<List<ParsedItem>>, List<String>, List<DocumentSessionTocEntry>> {
        if (items.isEmpty()) {
            val emptyPage = listOf(
                ParsedItem.ReadyNode(
                    DocumentNode.Paragraph(
                        readingOrder = 0,
                        text = "No readable content found in DOCX."
                    )
                )
            )
            return Triple(
                listOf(emptyPage),
                listOf("Page 1"),
                emptyList()
            )
        }

        val pages = mutableListOf<MutableList<ParsedItem>>()
        var currentPage = mutableListOf<ParsedItem>()

        fun flushPageIfNonEmpty() {
            if (currentPage.isNotEmpty()) {
                pages.add(currentPage)
                currentPage = mutableListOf()
            }
        }

        for (item in items) {
            when (item) {
                is ParsedItem.ExplicitPageBreak -> {
                    flushPageIfNonEmpty()
                }
                is ParsedItem.PendingImage -> {
                    if (currentPage.size >= MAX_NODES_PER_VIRTUAL_PAGE) {
                        flushPageIfNonEmpty()
                    }
                    currentPage.add(item)
                }
                is ParsedItem.ReadyNode -> {
                    val node = item.node
                    if (node is DocumentNode.Table && node.rows.size > MAX_TABLE_ROWS_PER_SLICE) {
                        val slices = sliceOversizedTable(node)
                        for (slice in slices) {
                            if (currentPage.isNotEmpty()) {
                                flushPageIfNonEmpty()
                            }
                            currentPage.add(ParsedItem.ReadyNode(slice))
                            flushPageIfNonEmpty()
                        }
                    } else {
                        if (currentPage.size >= MAX_NODES_PER_VIRTUAL_PAGE) {
                            flushPageIfNonEmpty()
                        }
                        currentPage.add(item)
                    }
                }
            }
        }
        flushPageIfNonEmpty()

        if (pages.isEmpty()) {
            pages.add(
                mutableListOf(
                    ParsedItem.ReadyNode(
                        DocumentNode.Paragraph(
                            readingOrder = 0,
                            text = "No readable content found in DOCX."
                        )
                    )
                )
            )
        }

        val pageTitles = ArrayList<String>(pages.size)
        val tocOutline = mutableListOf<DocumentSessionTocEntry>()
        for (pageIdx in pages.indices) {
            var pageTitle: String? = null
            for (item in pages[pageIdx]) {
                val heading = (item as? ParsedItem.ReadyNode)?.node as? DocumentNode.Heading
                if (heading != null) {
                    if (pageTitle == null) pageTitle = heading.text
                    tocOutline.add(
                        DocumentSessionTocEntry(
                            title = heading.text,
                            pageNumber = pageIdx + 1,
                            level = heading.level
                        )
                    )
                }
            }
            pageTitles.add(pageTitle ?: "Page ${pageIdx + 1}")
        }

        return Triple(pages, pageTitles, tocOutline)
    }

    private fun sliceOversizedTable(table: DocumentNode.Table): List<DocumentNode.Table> {
        val allRows = table.rows
        if (allRows.size <= MAX_TABLE_ROWS_PER_SLICE) return listOf(table)

        val headerRowCount = allRows.takeWhile { row -> row.cells.any { it.isHeader } }.size
        val repeatHeaders = headerRowCount in 1 until (MAX_TABLE_ROWS_PER_SLICE / 2)
        val headerRows = if (repeatHeaders) allRows.subList(0, headerRowCount) else emptyList()
        val dataStartIdx = if (repeatHeaders) headerRowCount else 0
        val dataRowsPerSlice = (MAX_TABLE_ROWS_PER_SLICE - headerRows.size).coerceAtLeast(1)

        val slices = mutableListOf<DocumentNode.Table>()
        var cursor = dataStartIdx
        while (cursor < allRows.size) {
            val end = (cursor + dataRowsPerSlice).coerceAtMost(allRows.size)
            val sliceRows = ArrayList<TableRow>(headerRows.size + (end - cursor))
            sliceRows.addAll(headerRows)
            sliceRows.addAll(allRows.subList(cursor, end))

            // Clamp rowSpan so no cell claims to span past its slice boundary
            val totalSliceRows = sliceRows.size
            val clamped = sliceRows.mapIndexed { rIdx, row ->
                val remainingRows = totalSliceRows - rIdx
                val needsClamp = row.cells.any { it.rowSpan > remainingRows }
                if (!needsClamp) {
                    row
                } else {
                    TableRow(
                        row.cells.map { c ->
                            if (c.rowSpan > remainingRows) c.copy(rowSpan = remainingRows) else c
                        }
                    )
                }
            }

            slices.add(
                table.copy(
                    rows = clamped,
                    caption = if (slices.isEmpty()) table.caption else table.caption?.let { "$it (continued)" }
                )
            )
            cursor = end
        }
        return slices
    }

    // -------------------------------------------------------------------------
    // XML Pull Helpers & Security Guards
    // -------------------------------------------------------------------------

    private fun newXmlPullParser(): XmlPullParser {
        val parser = try {
            val factory = XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature(FEATURE_PROCESS_DOCDECL, false) }
            }
            factory.newPullParser()
        } catch (t: Throwable) {
            // In local JVM unit tests, Android's mockable android.jar stubs XmlPullParserFactory.
            try {
                val kxmlClass = Class.forName("org.kxml2.io.KXmlParser")
                kxmlClass.getDeclaredConstructor().newInstance() as XmlPullParser
            } catch (fallbackErr: Throwable) {
                throw ParserException("XML pull parser unavailable.", t)
            }
        }
        runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true) }
        runCatching { parser.setFeature(FEATURE_PROCESS_DOCDECL, false) }
        return parser
    }

    private suspend fun nextXmlToken(parser: XmlPullParser, counter: IntArray): Int {
        if ((counter[0]++ and 255) == 0) {
            currentCoroutineContext().ensureActive()
        }
        while (true) {
            val event = try {
                parser.nextToken()
            } catch (e: XmlPullParserException) {
                throw ParserException("Malformed DOCX XML.", e)
            }
            when (event) {
                XmlPullParser.DOCDECL -> {
                    throw ParserException("DOCTYPE declarations are not allowed in DOCX XML.")
                }
                XmlPullParser.ENTITY_REF -> {
                    if (parser.text == null) {
                        throw ParserException("Custom XML entity references are not allowed in DOCX XML.")
                    }
                    return XmlPullParser.TEXT
                }
                XmlPullParser.CDSECT -> return XmlPullParser.TEXT
                XmlPullParser.COMMENT,
                XmlPullParser.IGNORABLE_WHITESPACE,
                XmlPullParser.PROCESSING_INSTRUCTION -> continue
                else -> return event
            }
        }
    }

    private suspend fun collectTextContent(
        parser: XmlPullParser,
        endTagName: String,
        out: StringBuilder,
        counter: IntArray
    ) {
        var event = nextXmlToken(parser, counter)
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.TEXT -> out.append(parser.text.orEmpty())
                XmlPullParser.START_TAG -> skipCurrentElement(parser, counter)
                XmlPullParser.END_TAG -> if (parser.localName() == endTagName) return
            }
            event = nextXmlToken(parser, counter)
        }
    }

    private suspend fun skipCurrentElement(parser: XmlPullParser, counter: IntArray) {
        var depth = 1
        while (depth > 0) {
            when (nextXmlToken(parser, counter)) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
            }
        }
    }

    private fun XmlPullParser.localName(): String {
        val raw = name ?: return ""
        val colon = raw.indexOf(':')
        return if (colon >= 0) raw.substring(colon + 1) else raw
    }

    private fun XmlPullParser.attr(localName: String): String? {
        for (i in 0 until attributeCount) {
            val attrName = getAttributeName(i) ?: continue
            val shortName = attrName.substringAfter(':')
            if (shortName == localName) {
                return getAttributeValue(i)
            }
        }
        return null
    }

    private fun XmlPullParser.relAttr(localName: String): String? {
        var fallback: String? = null
        for (i in 0 until attributeCount) {
            val attrName = getAttributeName(i) ?: continue
            val shortName = attrName.substringAfter(':')
            if (shortName == localName) {
                val ns = getAttributeNamespace(i).orEmpty()
                val prefix = getAttributePrefix(i).orEmpty()
                if (ns.contains("relationships") || prefix == "r") {
                    return getAttributeValue(i)
                }
                if (fallback == null) {
                    fallback = getAttributeValue(i)
                }
            }
        }
        return fallback
    }

    private fun isToggleEnabled(valAttr: String?): Boolean {
        if (valAttr.isNullOrEmpty()) return true
        return valAttr.equals("true", ignoreCase = true) ||
            valAttr == "1" ||
            valAttr.equals("on", ignoreCase = true)
    }

    private fun parseAlignment(valAttr: String?): TextAlignment {
        return when (valAttr?.lowercase()) {
            "center" -> TextAlignment.CENTER
            "right", "end" -> TextAlignment.RIGHT
            "both", "distribute" -> TextAlignment.JUSTIFY
            else -> TextAlignment.LEFT
        }
    }

    private fun extractHeadingLevel(styleVal: String?): Int? {
        if (styleVal.isNullOrBlank()) return null
        val lower = styleVal.lowercase()
        return when {
            lower.contains("heading1") || lower == "heading 1" -> 1
            lower.contains("heading2") || lower == "heading 2" -> 2
            lower.contains("heading3") || lower == "heading 3" -> 3
            lower.contains("heading4") || lower == "heading 4" -> 4
            lower.contains("heading5") || lower == "heading 5" -> 5
            lower.contains("heading6") || lower == "heading 6" -> 6
            lower.contains("title") -> 1
            lower.contains("subtitle") -> 2
            else -> null
        }
    }

    private fun trimWithOffsets(
        raw: String,
        spans: List<InlineSpan>,
        links: List<InlineLink>
    ): Triple<String, List<InlineSpan>, List<InlineLink>> {
        if (raw.isEmpty()) return Triple("", emptyList(), emptyList())
        var lead = 0
        while (lead < raw.length && raw[lead].isWhitespace()) lead++
        var trail = raw.length
        while (trail > lead && raw[trail - 1].isWhitespace()) trail--
        val trimmed = raw.substring(lead, trail)
        if (trimmed.isEmpty()) return Triple("", emptyList(), emptyList())

        val adjSpans = spans.mapNotNull { span ->
            val ns = (span.start - lead).coerceIn(0, trimmed.length)
            val ne = (span.end - lead).coerceIn(0, trimmed.length)
            if (ne > ns) span.copy(start = ns, end = ne) else null
        }
        val adjLinks = links.mapNotNull { link ->
            val ns = (link.start - lead).coerceIn(0, trimmed.length)
            val ne = (link.end - lead).coerceIn(0, trimmed.length)
            if (ne > ns) link.copy(start = ns, end = ne) else null
        }
        return Triple(trimmed, adjSpans, adjLinks)
    }

    private fun assignReadingOrder(node: DocumentNode, readingOrder: Int): DocumentNode = when (node) {
        is DocumentNode.Paragraph -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Heading -> node.copy(readingOrder = readingOrder)
        is DocumentNode.ListItem -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Link -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Image -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Table -> node.copy(readingOrder = readingOrder)
        is DocumentNode.PageBreak -> node.copy(readingOrder = readingOrder)
    }

    // -------------------------------------------------------------------------
    // On-Demand Media Streaming & Session Management
    // -------------------------------------------------------------------------

    private inner class DocxMediaLoader(
        private val zipFile: ZipFile,
        private val entryLookup: Map<String, ZipEntry>,
        private val relsMap: Map<String, RelationshipInfo>,
        private val mediaCacheDir: File?,
        private val cumulativeBytes: AtomicLong
    ) {
        private val sessionToken = UUID.randomUUID().toString().replace("-", "").take(10)
        private val cacheLock = Any()
        private val cachedUris = HashMap<String, String>()
        private val cachedInMemoryBytes = HashMap<String, ByteArray?>()
        private var inMemoryBytesUsed = 0L

        fun resolveMediaEntryName(rId: String): String? {
            val rel = relsMap[rId] ?: return null
            if (rel.targetMode.equals("External", ignoreCase = true)) return null
            val rawTarget = rel.target.replace('\\', '/').trim()
            if (rawTarget.startsWith("http://", ignoreCase = true) ||
                rawTarget.startsWith("https://", ignoreCase = true)
            ) {
                return null
            }

            val stripped = rawTarget
                .removePrefix("/")
                .removePrefix("../")
                .removePrefix("./")

            val candidates = listOf(
                if (stripped.startsWith("word/", ignoreCase = true)) stripped else "word/$stripped",
                stripped,
                "word/media/${stripped.substringAfterLast('/')}"
            )
            for (candidate in candidates) {
                val entry = entryLookup[candidate.lowercase()]
                if (entry != null) return entry.name
            }

            val fileName = stripped.substringAfterLast('/').lowercase()
            return entryLookup.entries.firstOrNull { (k, _) ->
                (k.contains("/media/") || k.startsWith("media/")) && k.substringAfterLast('/') == fileName
            }?.value?.name
        }

        suspend fun materialize(pending: ParsedItem.PendingImage, readingOrder: Int): DocumentNode.Image {
            val entryName = pending.mediaZipEntryName
                ?: return DocumentNode.Image(
                    readingOrder = readingOrder,
                    contentDescription = pending.contentDescription,
                    caption = pending.caption
                )

            val entry = entryLookup[entryName.replace('\\', '/').trimStart('/').lowercase()]
                ?: return DocumentNode.Image(
                    readingOrder = readingOrder,
                    contentDescription = pending.contentDescription,
                    caption = pending.caption
                )

            if (mediaCacheDir != null) {
                val existingUri = synchronized(cacheLock) { cachedUris[entry.name] }
                if (existingUri != null) {
                    return DocumentNode.Image(
                        readingOrder = readingOrder,
                        contentDescription = pending.contentDescription,
                        caption = pending.caption,
                        imageUri = existingUri,
                        imageBytes = null
                    )
                }

                if (!mediaCacheDir.exists()) {
                    mediaCacheDir.mkdirs()
                }
                val safeFileName = entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                val destFile = File(mediaCacheDir, "docx_${sessionToken}_${cachedUris.size}_$safeFileName")

                try {
                    streamEntryToFile(entry, destFile)
                } catch (t: Throwable) {
                    destFile.delete()
                    throw t
                }

                val uriString = destFile.toURI().toString()
                synchronized(cacheLock) {
                    cachedUris[entry.name] = uriString
                }
                return DocumentNode.Image(
                    readingOrder = readingOrder,
                    contentDescription = pending.contentDescription,
                    caption = pending.caption,
                    imageUri = uriString,
                    imageBytes = null
                )
            } else {
                val cachedBytes = synchronized(cacheLock) {
                    if (cachedInMemoryBytes.containsKey(entry.name)) {
                        return@synchronized cachedInMemoryBytes[entry.name] to true
                    }
                    null to false
                }
                if (cachedBytes.second) {
                    return DocumentNode.Image(
                        readingOrder = readingOrder,
                        contentDescription = pending.contentDescription,
                        caption = pending.caption,
                        imageUri = null,
                        imageBytes = cachedBytes.first
                    )
                }

                val bytes = readBoundedMediaBytes(entry)
                return DocumentNode.Image(
                    readingOrder = readingOrder,
                    contentDescription = pending.contentDescription,
                    caption = pending.caption,
                    imageUri = null,
                    imageBytes = bytes
                )
            }
        }

        private suspend fun streamEntryToFile(entry: ZipEntry, destFile: File) {
            val buffer = ByteArray(IO_BUFFER_SIZE)
            synchronized(cacheLock) {
                openBoundedEntryStream(zipFile, entry, MAX_MEDIA_ENTRY_BYTES, cumulativeBytes).use { input ->
                    FileOutputStream(destFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
        }

        private suspend fun readBoundedMediaBytes(entry: ZipEntry): ByteArray? {
            val buffer = ByteArray(IO_BUFFER_SIZE)
            val result = synchronized(cacheLock) {
                val remainingRamBudget = MAX_IN_MEMORY_MEDIA_BYTES - inMemoryBytesUsed
                val baos = if (remainingRamBudget > 0) ByteArrayOutputStream() else null
                var overRamBudget = baos == null
                var totalRead = 0L

                openBoundedEntryStream(zipFile, entry, MAX_MEDIA_ENTRY_BYTES, cumulativeBytes).use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        totalRead += read
                        if (!overRamBudget && baos != null) {
                            if (inMemoryBytesUsed + totalRead <= MAX_IN_MEMORY_MEDIA_BYTES) {
                                baos.write(buffer, 0, read)
                            } else {
                                overRamBudget = true
                            }
                        }
                    }
                }

                val finalBytes = if (!overRamBudget && baos != null) {
                    inMemoryBytesUsed += totalRead
                    baos.toByteArray()
                } else {
                    null
                }
                cachedInMemoryBytes[entry.name] = finalBytes
                finalBytes
            }
            currentCoroutineContext().ensureActive()
            return result
        }
    }

    private inner class DocxDocumentSession(
        override val engineName: String,
        private val zipFile: ZipFile,
        private val pages: List<List<ParsedItem>>,
        override val pageTitles: List<String>,
        override val tocOutline: List<DocumentSessionTocEntry>,
        private val mediaLoader: DocxMediaLoader
    ) : DocumentSession {

        override val totalPages: Int = pages.size.coerceAtLeast(1)

        @Volatile
        private var closed: Boolean = false
        private val sessionLock = Any()

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> = withContext(Dispatchers.IO) {
            if (closed) {
                throw IllegalStateException("DocumentSession is closed.")
            }
            if (pageIndex !in 0 until totalPages) {
                throw IndexOutOfBoundsException("pageIndex=$pageIndex out of bounds for totalPages=$totalPages")
            }
            currentCoroutineContext().ensureActive()

            val rawItems = pages[pageIndex]
            val result = ArrayList<DocumentNode>(rawItems.size + 1)
            var readingOrder = 0
            result.add(
                DocumentNode.PageBreak(
                    readingOrder = readingOrder++,
                    pageNumber = pageIndex + 1,
                    totalPages = totalPages
                )
            )
            for (item in rawItems) {
                currentCoroutineContext().ensureActive()
                when (item) {
                    is ParsedItem.ReadyNode -> result.add(assignReadingOrder(item.node, readingOrder++))
                    is ParsedItem.PendingImage -> result.add(mediaLoader.materialize(item, readingOrder++))
                    is ParsedItem.ExplicitPageBreak -> Unit
                }
            }
            result
        }

        override fun close() {
            synchronized(sessionLock) {
                if (closed) return
                closed = true
                runCatching { zipFile.close() }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal Data Structures
    // -------------------------------------------------------------------------

    private class BoundedZipEntryInputStream(
        delegate: InputStream,
        private val entryName: String,
        private val maxEntryBytes: Long,
        private val cumulativeCounter: AtomicLong,
        private val maxCumulativeBytes: Long
    ) : FilterInputStream(delegate) {
        private var entryBytesRead: Long = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) {
                recordBytes(1L)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                recordBytes(count.toLong())
            }
            return count
        }

        private fun recordBytes(count: Long) {
            entryBytesRead += count
            if (entryBytesRead > maxEntryBytes) {
                throw ParserException("DOCX entry '$entryName' exceeds maximum allowed uncompressed size.")
            }
            if (cumulativeCounter.addAndGet(count) > maxCumulativeBytes) {
                throw ParserException("DOCX archive exceeds maximum cumulative uncompressed size.")
            }
        }
    }

    private data class RelationshipInfo(
        val id: String,
        val target: String,
        val type: String,
        val targetMode: String
    )

    private data class LevelSpec(
        val numFmt: String?,
        val start: Int = 1
    )

    private class NumberingDefinitions(
        private val abstractNums: Map<String, Map<Int, LevelSpec>>,
        private val numToAbstract: Map<String, String>,
        private val numOverrides: Map<String, Map<Int, LevelSpec>>
    ) {
        fun isOrdered(numId: String, level: Int): Boolean? {
            val fmt = resolveSpec(numId, level)?.numFmt?.lowercase() ?: return null
            return when (fmt) {
                in ORDERED_NUM_FORMATS -> true
                "bullet", "none" -> false
                else -> null
            }
        }

        fun startValue(numId: String, level: Int): Int {
            return resolveSpec(numId, level)?.start ?: 1
        }

        private fun resolveSpec(numId: String, level: Int): LevelSpec? {
            val override = numOverrides[numId]?.get(level)
            val abstractId = numToAbstract[numId]
            val abstractSpec = abstractId?.let { abstractNums[it]?.get(level) }
            if (override == null) return abstractSpec
            return LevelSpec(
                numFmt = override.numFmt ?: abstractSpec?.numFmt,
                start = override.start
            )
        }

        companion object {
            val EMPTY = NumberingDefinitions(emptyMap(), emptyMap(), emptyMap())
        }
    }

    private class PageBreakEmitState {
        var justEmittedExplicitBreakWithoutContent: Boolean = false

        fun onBreakEmitted(isExplicitNonRendered: Boolean) {
            justEmittedExplicitBreakWithoutContent = isExplicitNonRendered
        }

        fun onContentEmitted() {
            justEmittedExplicitBreakWithoutContent = false
        }
    }

    private data class ParagraphProps(
        var styleVal: String? = null,
        var alignment: TextAlignment = TextAlignment.LEFT,
        var pFontSize: Float? = null,
        var pBold: Boolean = false,
        var pItalic: Boolean = false,
        var numId: String? = null,
        var ilvl: Int = 0,
        var pageBreakBefore: Boolean = false,
        var sectBreakAfter: Boolean = false
    )

    private data class RunStyle(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var strike: Boolean = false,
        var fontSize: Float? = null
    )

    private data class RawImageRef(
        val altText: String?,
        val rId: String?
    )

    private class ParagraphAccumulator {
        val text = StringBuilder()
        val spans = mutableListOf<InlineSpan>()
        val links = mutableListOf<InlineLink>()
        val images = mutableListOf<RawImageRef>()
        var imageBeforeText: Boolean = false
        var anyRunBold: Boolean = false
        var anyRunItalic: Boolean = false
        var firstRunFontSize: Float? = null

        fun reset() {
            text.setLength(0)
            spans.clear()
            links.clear()
            images.clear()
            imageBeforeText = false
            anyRunBold = false
            anyRunItalic = false
            firstRunFontSize = null
        }
    }

    private enum class VMergeState {
        NONE,
        RESTART,
        CONTINUE
    }

    private data class MutableParsedCell(
        val text: String,
        val colSpan: Int,
        var rowSpan: Int,
        val vMerge: VMergeState,
        val alignment: TextAlignment,
        val fontSize: Float?,
        val isBold: Boolean,
        val isItalic: Boolean
    )

    private data class ParsedRowResult(
        val cells: MutableList<MutableParsedCell>,
        val isExplicitHeader: Boolean
    )

    private data class CellParagraphInfo(
        val text: String,
        val alignment: TextAlignment,
        val fontSize: Float?,
        val isBold: Boolean,
        val isItalic: Boolean
    )

    private sealed interface ParsedItem {
        data class ExplicitPageBreak(val pageNumber: Int) : ParsedItem
        data class ReadyNode(val node: DocumentNode) : ParsedItem
        data class PendingImage(
            val contentDescription: String,
            val caption: String?,
            val mediaZipEntryName: String?
        ) : ParsedItem
    }

    private data class ParsedDocxArchive(
        val zipFile: ZipFile,
        val mediaLoader: DocxMediaLoader,
        val flatItems: List<ParsedItem>,
        val totalExplicitPages: Int,
        val virtualPages: List<List<ParsedItem>>,
        val pageTitles: List<String>,
        val tocOutline: List<DocumentSessionTocEntry>
    )

    private companion object {
        const val IO_BUFFER_SIZE = 8_192
        const val FEATURE_PROCESS_DOCDECL = "http://xmlpull.org/v1/doc/features.html#process-docdecl"

        const val MAX_XML_ENTRY_BYTES = 32L * 1024 * 1024
        const val MAX_MEDIA_ENTRY_BYTES = 10L * 1024 * 1024
        const val MAX_CUMULATIVE_UNCOMPRESSED_BYTES = 100L * 1024 * 1024
        const val MAX_IN_MEMORY_MEDIA_BYTES = 24L * 1024 * 1024
        const val MAX_COMPRESSED_STREAM_BYTES = 128L * 1024 * 1024

        const val MAX_NODES_PER_VIRTUAL_PAGE = 18
        const val MAX_TABLE_ROWS_PER_SLICE = 150

        val ORDERED_NUM_FORMATS = setOf(
            "decimal",
            "decimalzero",
            "lowerletter",
            "upperletter",
            "lowerroman",
            "upperroman",
            "ordinal",
            "cardinaltext",
            "ordinaltext"
        )
    }
}
