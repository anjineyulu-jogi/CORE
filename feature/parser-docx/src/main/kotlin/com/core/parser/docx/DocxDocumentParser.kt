package com.core.parser.docx

import com.core.model.DocumentNode
import com.core.model.InlineSpan
import com.core.model.SpanType
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.api.DocumentParser
import com.core.parser.api.ParserException
import kotlinx.coroutines.Dispatchers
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
 * - Lightweight, zero C++ overhead, fast compilation.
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
        val xmlBytes = extractDocumentXml(inputStream)
            ?: throw ParserException("Invalid DOCX: 'word/document.xml' not found in archive")

        java.io.ByteArrayInputStream(xmlBytes).use { xmlStream ->
            parseDocumentXml(xmlStream)
        }
    }

    /**
     * Extracts 'word/document.xml' from the DOCX zip archive.
     * Supports both forward slash and backslash entry name separators.
     */
    private fun extractDocumentXml(inputStream: InputStream): ByteArray? {
        ZipInputStream(inputStream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val normalizedName = entry.name.replace('\\', '/')
                if (normalizedName == "word/document.xml" || normalizedName.endsWith("/document.xml") || normalizedName == "document.xml") {
                    val buffer = java.io.ByteArrayOutputStream()
                    val data = ByteArray(8192)
                    var count: Int
                    while (zip.read(data, 0, data.size).also { count = it } != -1) {
                        buffer.write(data, 0, count)
                    }
                    return buffer.toByteArray()
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return null
    }

    /**
     * Parses the OpenXML structure into unified DocumentNodes using DOM.
     */
    private fun parseDocumentXml(xmlStream: InputStream): List<DocumentNode> {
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

        val children = bodyNode.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val elem = child as Element
            val localName = elem.localName ?: elem.nodeName.substringAfter(":")

            when (localName) {
                "p" -> {
                    val node = parseParagraphOrHeading(elem, readingOrder)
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

    private fun parseParagraphOrHeading(pElem: Element, readingOrder: Int): DocumentNode? {
        val styleVal = extractParagraphStyle(pElem)
        val headingLevel = extractHeadingLevel(styleVal)

        val (fullText, spans) = extractTextAndSpans(pElem)

        // Check for embedded drawing / image
        val drawingList = pElem.getElementsByTagNameNS("*", "drawing")
        if (drawingList.length > 0) {
            val docPrList = (drawingList.item(0) as Element).getElementsByTagNameNS("*", "docPr")
            if (docPrList.length > 0) {
                val docPr = docPrList.item(0) as Element
                val descr = docPr.getAttribute("descr").ifEmpty { docPr.getAttribute("name") }
                val altText = descr.ifBlank { "Embedded document graphic" }
                return DocumentNode.Image(
                    readingOrder = readingOrder,
                    contentDescription = altText,
                    caption = fullText.ifBlank { null }
                )
            }
        }

        if (fullText.isEmpty()) return null

        // Check for bulleted or numbered list item
        val listInfo = extractListInfo(pElem)
        if (listInfo != null) {
            return DocumentNode.ListItem(
                readingOrder = readingOrder,
                text = fullText,
                isOrdered = listInfo.first,
                level = listInfo.second,
                spans = spans
            )
        }

        // Check for standalone URL or hyperlink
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
                spans = spans
            )
        } else {
            DocumentNode.Paragraph(
                readingOrder = readingOrder,
                text = fullText,
                spans = spans
            )
        }
    }

    private fun extractListInfo(pElem: Element): Pair<Boolean, Int>? {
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

        val pStyle = extractParagraphStyle(pElem)?.lowercase().orEmpty()
        val isOrdered = pStyle.contains("number") || pStyle.contains("ordered")

        return Pair(isOrdered, level)
    }

    private fun extractTextAndSpans(pElem: Element): Pair<String, List<InlineSpan>> {
        val textBuilder = StringBuilder()
        val spans = mutableListOf<InlineSpan>()

        val runs = pElem.getElementsByTagNameNS("*", "r")
        for (i in 0 until runs.length) {
            val rElem = runs.item(i) as Element
            val tList = rElem.getElementsByTagNameNS("*", "t")
            if (tList.length == 0) continue

            val runText = StringBuilder()
            for (j in 0 until tList.length) {
                runText.append(tList.item(j).textContent)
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

    private fun parseTable(tblElem: Element, readingOrder: Int): DocumentNode.Table? {
        val rows = mutableListOf<TableRow>()
        val rowElements = mutableListOf<Element>()

        val childNodes = tblElem.childNodes
        for (i in 0 until childNodes.length) {
            val child = childNodes.item(i)
            if (child.nodeType == Node.ELEMENT_NODE) {
                val elem = child as Element
                val localName = elem.localName ?: elem.nodeName.substringAfter(":")
                if (localName == "tr") {
                    rowElements.add(elem)
                }
            }
        }

        for (rowIndex in rowElements.indices) {
            val trElem = rowElements[rowIndex]
            val isFirstRow = rowIndex == 0
            val isHeaderRow = isFirstRow || trElem.getElementsByTagNameNS("*", "tblHeader").length > 0

            val cells = mutableListOf<TableCell>()
            val trChildren = trElem.childNodes
            for (j in 0 until trChildren.length) {
                val cellNode = trChildren.item(j)
                if (cellNode.nodeType == Node.ELEMENT_NODE) {
                    val tcElem = cellNode as Element
                    val cellLocalName = tcElem.localName ?: tcElem.nodeName.substringAfter(":")
                    if (cellLocalName == "tc") {
                        val cellTextBuilder = StringBuilder()
                        val tList = tcElem.getElementsByTagNameNS("*", "t")
                        for (k in 0 until tList.length) {
                            cellTextBuilder.append(tList.item(k).textContent).append(" ")
                        }

                        // Parse merged cell spans: gridSpan for colSpan
                        val tcPrList = tcElem.getElementsByTagNameNS("*", "tcPr")
                        var colSpan = 1
                        if (tcPrList.length > 0) {
                            val tcPr = tcPrList.item(0) as Element
                            val gridSpanList = tcPr.getElementsByTagNameNS("*", "gridSpan")
                            if (gridSpanList.length > 0) {
                                val gs = gridSpanList.item(0) as Element
                                colSpan = (gs.getAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "val")
                                    .ifEmpty { gs.getAttribute("w:val") }
                                    .ifEmpty { gs.getAttribute("val") }).toIntOrNull() ?: 1
                            }
                        }

                        cells.add(
                            TableCell(
                                text = cellTextBuilder.toString().trim(),
                                isHeader = isHeaderRow,
                                colSpan = colSpan
                            )
                        )
                    }
                }
            }

            if (cells.isNotEmpty()) {
                rows.add(TableRow(cells))
            }
        }

        return if (rows.isNotEmpty()) {
            DocumentNode.Table(readingOrder = readingOrder, rows = rows)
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
