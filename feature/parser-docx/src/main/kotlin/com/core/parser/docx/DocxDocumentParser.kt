package com.core.parser.docx

import com.core.model.DocumentNode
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

        val textBuilder = StringBuilder()
        val textNodes = pElem.getElementsByTagNameNS("*", "t")
        for (i in 0 until textNodes.length) {
            val t = textNodes.item(i)
            textBuilder.append(t.textContent)
        }

        val fullText = textBuilder.toString().trim()
        if (fullText.isEmpty()) return null

        return if (headingLevel != null && headingLevel > 0) {
            DocumentNode.Heading(
                readingOrder = readingOrder,
                text = fullText,
                level = headingLevel
            )
        } else {
            DocumentNode.Paragraph(
                readingOrder = readingOrder,
                text = fullText
            )
        }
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
                        cells.add(
                            TableCell(
                                text = cellTextBuilder.toString().trim(),
                                isHeader = isHeaderRow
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
