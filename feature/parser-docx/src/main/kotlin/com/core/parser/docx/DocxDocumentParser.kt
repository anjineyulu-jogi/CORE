package com.core.parser.docx

import com.core.model.DocumentNode
import com.core.model.InlineSpan
import com.core.model.SpanType
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.parser.api.DocumentParser
import com.core.parser.api.ParserException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * DOCX Parsing Engine.
 * Extracts document structure directly from OpenXML WordprocessingML (word/document.xml).
 * Strictly guarantees:
 * - 1:1 mapping of paragraphs, headings, and tables.
 * - Non-blocking execution wrapped in Dispatchers.IO.
 * - Lightweight, memory-safe, fast compilation.
 */
class DocxDocumentParser : DocumentParser {

    override val engineName: String = "OPENXML_DOCX_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/msword"
    )

    override fun canParse(mimeType: String): Boolean {
        return supportedMimeTypes.any { it.equals(mimeType.trim(), ignoreCase = true) }
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        val archive = extractArchiveContents(inputStream)
            ?: throw ParserException("Invalid DOCX: 'word/document.xml' not found in archive")

        val relsMap = archive.relsXml?.let { parseRelationships(it) } ?: emptyMap()

        java.io.ByteArrayInputStream(archive.documentXml).use { xmlStream ->
            parseDocumentXml(xmlStream, relsMap, archive.mediaMap)
        }
    }

    private data class DocxArchiveContents(
        val documentXml: ByteArray,
        val relsXml: ByteArray?,
        val mediaMap: Map<String, ByteArray>
    )

    /**
     * Extracts 'word/document.xml', 'word/_rels/document.xml.rels', and media files from the DOCX zip archive.
     */
    private suspend fun extractArchiveContents(inputStream: InputStream): DocxArchiveContents? {
        var docXmlBytes: ByteArray? = null
        var relsXmlBytes: ByteArray? = null
        val mediaMap = mutableMapOf<String, ByteArray>()

        ZipInputStream(inputStream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                currentCoroutineContext().ensureActive()
                val normalizedName = entry.name.replace('\\', '/')
                if (normalizedName == "word/document.xml" || normalizedName.endsWith("/document.xml") || normalizedName == "document.xml") {
                    docXmlBytes = readZipEntryBytes(zip)
                } else if (normalizedName == "word/_rels/document.xml.rels" || normalizedName.endsWith("/document.xml.rels")) {
                    relsXmlBytes = readZipEntryBytes(zip)
                } else if (normalizedName.contains("/media/") || normalizedName.startsWith("media/")) {
                    val mediaBytes = readZipEntryBytes(zip)
                    val fullKey = normalizedName.substringAfter("word/")
                    val filenameKey = normalizedName.substringAfterLast("/")
                    mediaMap[fullKey] = mediaBytes
                    mediaMap[filenameKey] = mediaBytes
                    mediaMap[normalizedName] = mediaBytes
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }

        return docXmlBytes?.let {
            DocxArchiveContents(
                documentXml = it,
                relsXml = relsXmlBytes,
                mediaMap = mediaMap
            )
        }
    }

    private fun readZipEntryBytes(zip: ZipInputStream): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        val data = ByteArray(8192)
        var count: Int
        while (zip.read(data, 0, data.size).also { count = it } != -1) {
            buffer.write(data, 0, count)
        }
        return buffer.toByteArray()
    }

    private data class RelationshipInfo(
        val id: String,
        val target: String,
        val type: String
    )

    private fun parseRelationships(relsBytes: ByteArray): Map<String, RelationshipInfo> {
        val map = mutableMapOf<String, RelationshipInfo>()
        try {
            val dbFactory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
            val dBuilder = dbFactory.newDocumentBuilder()
            val doc = dBuilder.parse(java.io.ByteArrayInputStream(relsBytes))
            val relNodes = doc.getElementsByTagNameNS("*", "Relationship")
            for (i in 0 until relNodes.length) {
                val elem = relNodes.item(i) as Element
                val id = elem.getAttribute("Id")
                val target = elem.getAttribute("Target")
                val type = elem.getAttribute("Type")
                if (id.isNotBlank() && target.isNotBlank()) {
                    map[id] = RelationshipInfo(id, target, type)
                }
            }
        } catch (_: Exception) {}
        return map
    }

    /**
     * Parses the OpenXML structure into unified DocumentNodes using DOM.
     */
    private suspend fun parseDocumentXml(
        xmlStream: InputStream,
        relsMap: Map<String, RelationshipInfo>,
        mediaMap: Map<String, ByteArray>
    ): List<DocumentNode> {
        val dbFactory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val dBuilder = dbFactory.newDocumentBuilder()
        val doc = dBuilder.parse(xmlStream)
        doc.documentElement.normalize()

        val bodyNode = doc.getElementsByTagNameNS("*", "body").item(0)
            ?: doc.getElementsByTagName("w:body").item(0)
            ?: return emptyList()

        val nodes = mutableListOf<DocumentNode>()
        var readingOrder = 1
        val listCounters = mutableMapOf<String, Int>()

        val topElements = collectTopElements(bodyNode)
        for (elem in topElements) {
            currentCoroutineContext().ensureActive()
            val localName = elem.localName ?: elem.nodeName.substringAfter(":")

            when (localName) {
                "p" -> {
                    val node = parseParagraphOrHeading(elem, readingOrder, relsMap, mediaMap, listCounters)
                    if (node != null) {
                        nodes.add(node)
                        readingOrder++
                    }
                }
                "tbl" -> {
                    val table = parseTable(elem, readingOrder)
                    if (table != null) {
                        nodes.add(table)
                        readingOrder++
                    }
                }
            }
        }

        if (nodes.isEmpty()) {
            nodes.add(
                DocumentNode.Paragraph(
                    readingOrder = 1,
                    text = "No readable content found in DOCX."
                )
            )
        }

        return nodes
    }

    private fun parseParagraphOrHeading(
        pElem: Element,
        readingOrder: Int,
        relsMap: Map<String, RelationshipInfo>,
        mediaMap: Map<String, ByteArray>,
        listCounters: MutableMap<String, Int>
    ): DocumentNode? {
        val styleVal = extractParagraphStyle(pElem)
        val headingLevel = extractHeadingLevel(styleVal)

        val (fullText, spans) = extractTextAndSpans(pElem)

        // 1. Check for embedded drawing / image
        val drawingNode = extractImageNode(pElem, readingOrder, fullText, relsMap, mediaMap)
        if (drawingNode != null) {
            return drawingNode
        }

        // 2. Check for explicit <w:hyperlink> element
        val hyperlinkList = pElem.getElementsByTagNameNS("*", "hyperlink")
        if (hyperlinkList.length > 0) {
            val hlElem = hyperlinkList.item(0) as Element
            val rId = hlElem.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                .ifEmpty { hlElem.getAttribute("r:id") }
                .ifEmpty { hlElem.getAttribute("id") }
            val targetUrl = relsMap[rId]?.target
            if (!targetUrl.isNullOrBlank()) {
                val hlText = extractElementText(hlElem).ifBlank { fullText }
                return DocumentNode.Link(
                    readingOrder = readingOrder,
                    text = hlText,
                    url = targetUrl
                )
            }
        }

        if (fullText.isEmpty()) return null

        val alignment = extractParagraphAlignment(pElem)
        val fontSize = extractParagraphFontSize(pElem)
        val isBold = spans.any { it.type == SpanType.BOLD } || isElementBold(pElem)
        val isItalic = spans.any { it.type == SpanType.ITALIC } || isElementItalic(pElem)

        // 3. Check for bulleted or numbered list item
        val listInfo = extractListInfo(pElem)
        if (listInfo != null) {
            val (isOrdered, level, numId) = listInfo
            val counterKey = "${numId}_$level"
            val itemIdx = if (isOrdered) {
                val nextVal = (listCounters[counterKey] ?: 0) + 1
                listCounters[counterKey] = nextVal
                nextVal
            } else 1

            return DocumentNode.ListItem(
                readingOrder = readingOrder,
                text = fullText,
                isOrdered = isOrdered,
                level = level,
                itemIndex = itemIdx,
                spans = spans,
                alignment = alignment,
                fontSize = fontSize,
                isBold = isBold,
                isItalic = isItalic
            )
        }

        // 4. Check for standalone URL in text
        if (fullText.startsWith("http://") || fullText.startsWith("https://")) {
            return DocumentNode.Link(
                readingOrder = readingOrder,
                text = fullText,
                url = fullText
            )
        }

        return if (headingLevel != null && headingLevel > 0) {
            DocumentNode.Heading(
                readingOrder = readingOrder,
                text = fullText,
                level = headingLevel,
                spans = spans,
                alignment = alignment,
                fontSize = fontSize,
                isBold = isBold,
                isItalic = isItalic
            )
        } else {
            DocumentNode.Paragraph(
                readingOrder = readingOrder,
                text = fullText,
                spans = spans,
                alignment = alignment,
                fontSize = fontSize,
                isBold = isBold,
                isItalic = isItalic
            )
        }
    }

    private fun extractListInfo(pElem: Element): Triple<Boolean, Int, String>? {
        val pPrList = pElem.getElementsByTagNameNS("*", "pPr")
        if (pPrList.length == 0) return null
        val pPr = pPrList.item(0) as Element
        val numPrList = pPr.getElementsByTagNameNS("*", "numPr")
        if (numPrList.length == 0) return null
        val numPr = numPrList.item(0) as Element

        val ilvlList = numPr.getElementsByTagNameNS("*", "ilvl")
        val level = if (ilvlList.length > 0) {
            val ilvlElem = ilvlList.item(0) as Element
            (ilvlElem.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
                .ifEmpty { ilvlElem.getAttribute("w:val") }
                .ifEmpty { ilvlElem.getAttribute("val") }).toIntOrNull() ?: 0
        } else 0

        val numIdList = numPr.getElementsByTagNameNS("*", "numId")
        val numId = if (numIdList.length > 0) {
            val numIdElem = numIdList.item(0) as Element
            val nVal = numIdElem.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
                .ifEmpty { numIdElem.getAttribute("w:val") }
                .ifEmpty { numIdElem.getAttribute("val") }
            nVal.ifEmpty { "1" }
        } else "1"

        val pStyle = extractParagraphStyle(pElem)?.lowercase().orEmpty()
        val isOrdered = pStyle.contains("number") || pStyle.contains("ordered")

        return Triple(isOrdered, level, numId)
    }

    private fun extractElementText(elem: Element): String {
        val sb = StringBuilder()
        val tNodes = elem.getElementsByTagNameNS("*", "t")
        for (i in 0 until tNodes.length) {
            sb.append(tNodes.item(i).textContent)
        }
        if (sb.isEmpty()) {
            val tNodesLocal = elem.getElementsByTagName("w:t")
            for (i in 0 until tNodesLocal.length) {
                sb.append(tNodesLocal.item(i).textContent)
            }
        }
        return sb.toString().trim()
    }

    private fun extractImageNode(
        pElem: Element,
        readingOrder: Int,
        captionText: String,
        relsMap: Map<String, RelationshipInfo>,
        mediaMap: Map<String, ByteArray>
    ): DocumentNode.Image? {
        val drawings = pElem.getElementsByTagNameNS("*", "drawing")
        val picts = pElem.getElementsByTagNameNS("*", "pict")
        if (drawings.length == 0 && picts.length == 0) return null

        var rId: String? = null
        var altText: String? = null

        // Check <wp:docPr> for descriptive name / title / descr
        val docPrList = pElem.getElementsByTagNameNS("*", "docPr")
        if (docPrList.length > 0) {
            val docPr = docPrList.item(0) as Element
            altText = docPr.getAttribute("descr")
                .ifEmpty { docPr.getAttribute("title") }
                .ifEmpty { docPr.getAttribute("name") }
        }

        // Check <a:blip>
        val blipList = pElem.getElementsByTagNameNS("*", "blip")
        if (blipList.length > 0) {
            val blip = blipList.item(0) as Element
            rId = blip.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed")
                .ifEmpty { blip.getAttribute("r:embed") }
                .ifEmpty { blip.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "link") }
                .ifEmpty { blip.getAttribute("r:link") }
        }

        // Check <v:imagedata> if blip not found
        if (rId.isNullOrEmpty()) {
            val imgDataList = pElem.getElementsByTagNameNS("*", "imagedata")
            if (imgDataList.length > 0) {
                val imgData = imgDataList.item(0) as Element
                rId = imgData.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
                    .ifEmpty { imgData.getAttribute("r:id") }
                    .ifEmpty { imgData.getAttribute("id") }
            }
        }

        var imageBytes: ByteArray? = null
        if (!rId.isNullOrEmpty()) {
            val target = relsMap[rId]?.target
            if (!target.isNullOrEmpty()) {
                val cleanTarget = target.replace('\\', '/')
                val filename = cleanTarget.substringAfterLast("/")
                imageBytes = mediaMap[cleanTarget]
                    ?: mediaMap[cleanTarget.removePrefix("media/")]
                    ?: mediaMap["media/$filename"]
                    ?: mediaMap[filename]
                    ?: mediaMap["word/media/$filename"]
            }
        }

        val finalAltText = altText?.takeIf { it.isNotBlank() }
            ?: captionText.takeIf { it.isNotBlank() }
            ?: "Document embedded image"

        return DocumentNode.Image(
            readingOrder = readingOrder,
            contentDescription = finalAltText,
            caption = captionText.takeIf { it.isNotBlank() },
            imageBytes = imageBytes
        )
    }

    private fun extractTextAndSpans(pElem: Element): Pair<String, List<InlineSpan>> {
        val textBuilder = StringBuilder()
        val spans = mutableListOf<InlineSpan>()

        val runs = pElem.getElementsByTagNameNS("*", "r")
        for (i in 0 until runs.length) {
            val rElem = runs.item(i) as Element
            val runText = StringBuilder()
            val childNodes = rElem.childNodes
            for (j in 0 until childNodes.length) {
                val child = childNodes.item(j)
                if (child.nodeType == Node.ELEMENT_NODE) {
                    val elem = child as Element
                    val local = elem.localName ?: elem.nodeName.substringAfter(":")
                    when (local) {
                        "t" -> runText.append(elem.textContent)
                        "br", "cr" -> runText.append(" ")
                        "tab" -> runText.append(" ")
                    }
                }
            }
            if (runText.isEmpty()) {
                val tList = rElem.getElementsByTagNameNS("*", "t")
                for (j in 0 until tList.length) {
                    runText.append(tList.item(j).textContent)
                }
            }
            val runStr = runText.toString()
            if (runStr.isEmpty()) continue

            val start = textBuilder.length
            textBuilder.append(runStr)
            val end = textBuilder.length

            val rPrList = rElem.getElementsByTagNameNS("*", "rPr")
            if (rPrList.length > 0) {
                val rPr = rPrList.item(0) as Element
                if (hasStyleTag(rPr, "b")) {
                    spans.add(InlineSpan(start, end, SpanType.BOLD))
                }
                if (hasStyleTag(rPr, "i")) {
                    spans.add(InlineSpan(start, end, SpanType.ITALIC))
                }
                if (hasStyleTag(rPr, "u")) {
                    spans.add(InlineSpan(start, end, SpanType.UNDERLINE))
                }
                if (hasStyleTag(rPr, "strike")) {
                    spans.add(InlineSpan(start, end, SpanType.STRIKETHROUGH))
                }
            }
        }

        if (textBuilder.isEmpty()) {
            val textNodes = pElem.getElementsByTagNameNS("*", "t")
            for (i in 0 until textNodes.length) {
                textBuilder.append(textNodes.item(i).textContent)
            }
        }

        return Pair(textBuilder.toString().trim(), spans)
    }

    private fun extractParagraphAlignment(pElem: Element): TextAlignment {
        val pPrList = pElem.getElementsByTagNameNS("*", "pPr")
        if (pPrList.length == 0) return TextAlignment.LEFT
        val pPr = pPrList.item(0) as Element
        val jcList = pPr.getElementsByTagNameNS("*", "jc")
        if (jcList.length == 0) return TextAlignment.LEFT
        val jcElem = jcList.item(0) as Element
        val valAttr = (jcElem.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
            .ifEmpty { jcElem.getAttribute("w:val") }
            .ifEmpty { jcElem.getAttribute("val") }).lowercase()
        return when (valAttr) {
            "center" -> TextAlignment.CENTER
            "right", "end" -> TextAlignment.RIGHT
            "both" -> TextAlignment.JUSTIFY
            else -> TextAlignment.LEFT
        }
    }

    private fun extractParagraphFontSize(pElem: Element): Float? {
        val pPrList = pElem.getElementsByTagNameNS("*", "pPr")
        if (pPrList.length > 0) {
            val pPr = pPrList.item(0) as Element
            val rPrList = pPr.getElementsByTagNameNS("*", "rPr")
            if (rPrList.length > 0) {
                val sz = extractSzVal(rPrList.item(0) as Element)
                if (sz != null) return sz
            }
        }
        val runs = pElem.getElementsByTagNameNS("*", "r")
        for (i in 0 until runs.length) {
            val r = runs.item(i) as Element
            val rPrList = r.getElementsByTagNameNS("*", "rPr")
            if (rPrList.length > 0) {
                val sz = extractSzVal(rPrList.item(0) as Element)
                if (sz != null) return sz
            }
        }
        return null
    }

    private fun extractSzVal(rPr: Element): Float? {
        val szList = rPr.getElementsByTagNameNS("*", "sz")
        if (szList.length > 0) {
            val szElem = szList.item(0) as Element
            val valAttr = szElem.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
                .ifEmpty { szElem.getAttribute("w:val") }
                .ifEmpty { szElem.getAttribute("val") }
            val halfPoints = valAttr.toIntOrNull()
            if (halfPoints != null && halfPoints > 0) {
                return halfPoints / 2f
            }
        }
        return null
    }

    private fun isElementBold(pElem: Element): Boolean {
        val runs = pElem.getElementsByTagNameNS("*", "r")
        for (i in 0 until runs.length) {
            val rPrList = (runs.item(i) as Element).getElementsByTagNameNS("*", "rPr")
            if (rPrList.length > 0 && hasStyleTag(rPrList.item(0) as Element, "b")) {
                return true
            }
        }
        return false
    }

    private fun isElementItalic(pElem: Element): Boolean {
        val runs = pElem.getElementsByTagNameNS("*", "r")
        for (i in 0 until runs.length) {
            val rPrList = (runs.item(i) as Element).getElementsByTagNameNS("*", "rPr")
            if (rPrList.length > 0 && hasStyleTag(rPrList.item(0) as Element, "i")) {
                return true
            }
        }
        return false
    }

    private fun findFirstParagraphInCell(tcElem: Element): Element? {
        val children = tcElem.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                val elem = child as Element
                val local = elem.localName ?: elem.nodeName.substringAfter(":")
                if (local == "p") return elem
                if (local == "sdt") {
                    val pList = elem.getElementsByTagNameNS("*", "p")
                    if (pList.length > 0) return pList.item(0) as Element
                }
            }
        }
        return null
    }

    private fun hasStyleTag(rPr: Element, tagName: String): Boolean {
        val list = rPr.getElementsByTagNameNS("*", tagName)
        if (list.length == 0) return false
        val elem = list.item(0) as Element
        val valAttr = elem.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
            .ifEmpty { elem.getAttribute("w:val") }
            .ifEmpty { elem.getAttribute("val") }
        return valAttr.isEmpty() || valAttr == "true" || valAttr == "1" || valAttr == "on"
    }

    private fun extractParagraphStyle(pElem: Element): String? {
        val pPrList = pElem.getElementsByTagNameNS("*", "pPr")
        if (pPrList.length == 0) return null
        val pPr = pPrList.item(0) as Element
        val pStyleList = pPr.getElementsByTagNameNS("*", "pStyle")
        if (pStyleList.length == 0) return null
        val pStyle = pStyleList.item(0) as Element

        return pStyle.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
            .ifEmpty { pStyle.getAttribute("w:val") }
            .ifEmpty { pStyle.getAttribute("val") }
    }

    private fun collectTopElements(container: Node): List<Element> {
        val result = mutableListOf<Element>()
        val children = container.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val elem = child as Element
            val localName = elem.localName ?: elem.nodeName.substringAfter(":")
            when (localName) {
                "p", "tbl" -> result.add(elem)
                "sdt" -> {
                    val sdtContentList = elem.getElementsByTagNameNS("*", "sdtContent")
                    if (sdtContentList.length > 0) {
                        result.addAll(collectTopElements(sdtContentList.item(0)))
                    }
                }
            }
        }
        return result
    }

    private fun collectRowElements(parent: Node): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                val elem = child as Element
                val localName = elem.localName ?: elem.nodeName.substringAfter(":")
                when (localName) {
                    "tr" -> result.add(elem)
                    "sdt" -> {
                        val sdtContentList = elem.getElementsByTagNameNS("*", "sdtContent")
                        if (sdtContentList.length > 0) {
                            result.addAll(collectRowElements(sdtContentList.item(0)))
                        }
                    }
                }
            }
        }
        return result
    }

    private fun collectCellElements(parent: Node): List<Element> {
        val result = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                val elem = child as Element
                val localName = elem.localName ?: elem.nodeName.substringAfter(":")
                when (localName) {
                    "tc" -> result.add(elem)
                    "sdt" -> {
                        val sdtContentList = elem.getElementsByTagNameNS("*", "sdtContent")
                        if (sdtContentList.length > 0) {
                            result.addAll(collectCellElements(sdtContentList.item(0)))
                        }
                    }
                }
            }
        }
        return result
    }

    private data class ParsedCellData(
        val cell: TableCell,
        val isVMergeContinue: Boolean = false
    )

    private fun parseTable(tblElem: Element, readingOrder: Int): DocumentNode.Table? {
        val rows = mutableListOf<MutableList<TableCell>>()
        val rowElements = collectRowElements(tblElem)
        val explicitHeader = rowElements.map { trElem ->
            trElem.getElementsByTagNameNS("*", "tblHeader").length > 0
        }
        val anyExplicitHeader = explicitHeader.any { it }

        for (rowIndex in rowElements.indices) {
            val trElem = rowElements[rowIndex]
            val isHeaderRow = if (anyExplicitHeader) explicitHeader[rowIndex] else rowIndex == 0

            val parsedRowCells = mutableListOf<ParsedCellData>()
            val tcElements = collectCellElements(trElem)

            for (tcElem in tcElements) {
                // Extract paragraph text strictly without bleeding nested <w:tbl> into cell text
                val paragraphTexts = mutableListOf<String>()
                val tcChildren = tcElem.childNodes
                for (k in 0 until tcChildren.length) {
                    val child = tcChildren.item(k)
                    if (child.nodeType == Node.ELEMENT_NODE) {
                        val elem = child as Element
                        val local = elem.localName ?: elem.nodeName.substringAfter(":")
                        if (local == "p") {
                            val (pText, _) = extractTextAndSpans(elem)
                            if (pText.isNotBlank()) {
                                paragraphTexts.add(pText)
                            }
                        } else if (local == "sdt") {
                            val sdtContentList = elem.getElementsByTagNameNS("*", "sdtContent")
                            if (sdtContentList.length > 0) {
                                val sdtChildren = (sdtContentList.item(0) as Element).childNodes
                                for (m in 0 until sdtChildren.length) {
                                    val sc = sdtChildren.item(m)
                                    if (sc.nodeType == Node.ELEMENT_NODE) {
                                        val sElem = sc as Element
                                        val sLocal = sElem.localName ?: sElem.nodeName.substringAfter(":")
                                        if (sLocal == "p") {
                                            val (pText, _) = extractTextAndSpans(sElem)
                                            if (pText.isNotBlank()) {
                                                paragraphTexts.add(pText)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val cellText = if (paragraphTexts.isNotEmpty()) {
                    paragraphTexts.joinToString(" ").trim()
                } else {
                    val textBuilder = StringBuilder()
                    val tcChildrenNodes = tcElem.childNodes
                    for (k in 0 until tcChildrenNodes.length) {
                        val child = tcChildrenNodes.item(k)
                        if (child.nodeType == Node.ELEMENT_NODE) {
                            val elem = child as Element
                            val local = elem.localName ?: elem.nodeName.substringAfter(":")
                            if (local != "tbl") {
                                val tNodes = elem.getElementsByTagNameNS("*", "t")
                                for (t in 0 until tNodes.length) {
                                    textBuilder.append(tNodes.item(t).textContent)
                                }
                            }
                        }
                    }
                    textBuilder.toString().trim()
                }

                // Parse merged cell spans: gridSpan for colSpan and vMerge
                val tcPrList = tcElem.getElementsByTagNameNS("*", "tcPr")
                var colSpan = 1
                var isVMergeContinue = false
                if (tcPrList.length > 0) {
                    val tcPr = tcPrList.item(0) as Element
                    val gridSpanList = tcPr.getElementsByTagNameNS("*", "gridSpan")
                    if (gridSpanList.length > 0) {
                        val gs = gridSpanList.item(0) as Element
                        colSpan = (gs.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
                            .ifEmpty { gs.getAttribute("w:val") }
                            .ifEmpty { gs.getAttribute("val") }).toIntOrNull() ?: 1
                    }
                    val vMergeList = tcPr.getElementsByTagNameNS("*", "vMerge")
                    if (vMergeList.length > 0) {
                        val vm = vMergeList.item(0) as Element
                        val vmVal = vm.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
                            .ifEmpty { vm.getAttribute("w:val") }
                            .ifEmpty { vm.getAttribute("val") }
                        if (!vmVal.equals("restart", ignoreCase = true)) {
                            isVMergeContinue = true
                        }
                    }
                }

                val firstP = findFirstParagraphInCell(tcElem)
                val cellAlignment = firstP?.let { extractParagraphAlignment(it) } ?: TextAlignment.LEFT
                val cellFontSize = firstP?.let { extractParagraphFontSize(it) }
                val cellIsBold = isHeaderRow || (firstP?.let { isElementBold(it) } ?: false)
                val cellIsItalic = firstP?.let { isElementItalic(it) } ?: false

                parsedRowCells.add(
                    ParsedCellData(
                        cell = TableCell(
                            text = cellText,
                            isHeader = isHeaderRow,
                            colSpan = colSpan,
                            rowSpan = 1,
                            alignment = cellAlignment,
                            fontSize = cellFontSize,
                            isBold = cellIsBold,
                            isItalic = cellIsItalic
                        ),
                        isVMergeContinue = isVMergeContinue
                    )
                )
            }

            if (parsedRowCells.isEmpty()) continue

            // Map cells to their respective grid column indices taking gridSpan into account
            var currentGridCol = 0
            val gridColMappedCells = mutableListOf<Pair<Int, ParsedCellData>>()
            for (tcData in parsedRowCells) {
                gridColMappedCells.add(Pair(currentGridCol, tcData))
                currentGridCol += tcData.cell.colSpan
            }

            // Check if this row is a continuation / wrap of previous row
            val isWrappedContinuation = rows.isNotEmpty() && !isHeaderRow && run {
                val hasVMergeContinue = parsedRowCells.any { it.isVMergeContinue }
                if (hasVMergeContinue) return@run true

                // In Word DOCX, each <w:tr> represents an authentic table row.
                // It must NEVER be merged into the previous row if it contains multiple data columns,
                // or if its text represents a new entity/item (starting with uppercase/digit/symbol).
                val prevRowCells = rows.last()
                val nonBlankCells = gridColMappedCells.filter { it.second.cell.text.isNotBlank() }

                // Only merge if exactly ONE cell has text, all other cells are empty,
                // and that single text starts with lowercase (e.g. "and TalkBack Accessibility Testing")
                // explicitly continuing a sentence from the corresponding column above.
                if (nonBlankCells.size == 1) {
                    val (colIdx, cellData) = nonBlankCells.first()
                    val text = cellData.cell.text.trim()
                    val isSentenceContinuation = text.isNotEmpty() && text.first().isLowerCase()
                    if (isSentenceContinuation && colIdx < prevRowCells.size && prevRowCells[colIdx].text.isNotBlank()) {
                        return@run true
                    }
                }

                false
            }

            if (isWrappedContinuation) {
                val prevRowCells = rows.last()
                for ((gridCol, parsed) in gridColMappedCells) {
                    if (gridCol < prevRowCells.size) {
                        val extraText = parsed.cell.text.trim()
                        val existing = prevRowCells[gridCol]
                        if (extraText.isNotEmpty()) {
                            val combined = if (existing.text.isEmpty()) extraText else "${existing.text} $extraText"
                            prevRowCells[gridCol] = existing.copy(text = combined)
                        }
                        if (parsed.isVMergeContinue) {
                            prevRowCells[gridCol] = prevRowCells[gridCol].copy(rowSpan = prevRowCells[gridCol].rowSpan + 1)
                        }
                    }
                }
            } else {
                rows.add(parsedRowCells.map { it.cell }.toMutableList())
            }
        }

        return if (rows.isNotEmpty()) {
            DocumentNode.Table(readingOrder = readingOrder, rows = rows.map { TableRow(it) })
        } else null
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
}
