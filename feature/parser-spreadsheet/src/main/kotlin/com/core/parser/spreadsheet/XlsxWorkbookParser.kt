package com.core.parser.spreadsheet

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.parser.api.ParserException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * High-performance, memory-safe OpenXML Spreadsheet (.xlsx) parser.
 * Extracts:
 * - Multi-sheet workbooks with sheet landmarks (Headings & PageBreaks).
 * - Shared strings table (xl/sharedStrings.xml) including rich text runs.
 * - Cell values (numeric, shared string, inline string, boolean, formula results).
 * - Cell coordinates and rectangular grid reconstruction for sparse rows.
 * - Merged cell ranges (colSpan and rowSpan).
 */
object XlsxWorkbookParser {

    private val NUMERIC_REGEX = Regex("^[+-]?[\\$€£₹¥]?\\s*[0-9]+([.,][0-9]+)?\\s*[%]?$")

    private val dbFactory by lazy {
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            try {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            } catch (_: Exception) {}
        }
    }

    data class SheetMeta(
        val name: String,
        val sheetId: String,
        val relId: String,
        val targetPath: String
    )

    private data class MergedRegion(
        val startCol: Int,
        val startRow: Int,
        val endCol: Int,
        val endRow: Int
    )

    suspend fun parse(inputStream: InputStream, startReadingOrder: Int = 0): List<DocumentNode> {
        val zipEntries = extractZipEntries(inputStream)
        if (zipEntries.isEmpty()) {
            throw ParserException("This spreadsheet could not be opened.")
        }

        // 1. Parse shared strings table (xl/sharedStrings.xml)
        val sharedStringsBytes = findEntryBytes(zipEntries, "xl/sharedStrings.xml")
        val sharedStrings = if (sharedStringsBytes != null) {
            parseSharedStrings(sharedStringsBytes)
        } else {
            emptyList()
        }

        // 2. Parse workbook relationships (xl/_rels/workbook.xml.rels)
        val relsBytes = findEntryBytes(zipEntries, "xl/_rels/workbook.xml.rels")
        val relsMap = if (relsBytes != null) {
            parseRelationships(relsBytes)
        } else {
            emptyMap()
        }

        // 3. Parse workbook sheets metadata (xl/workbook.xml)
        val workbookBytes = findEntryBytes(zipEntries, "xl/workbook.xml")
            ?: throw ParserException("This spreadsheet could not be opened.")

        val sheets = parseWorkbookSheets(workbookBytes, relsMap)
        if (sheets.isEmpty()) {
            return emptyList()
        }

        val totalSheets = sheets.size
        val nodes = mutableListOf<DocumentNode>()
        var readingOrder = startReadingOrder

        for ((sheetIndex, sheetMeta) in sheets.withIndex()) {
            currentCoroutineContext().ensureActive()
            val sheetBytes = findEntryBytes(zipEntries, sheetMeta.targetPath)
            if (sheetBytes != null) {
                // Section landmark: Sheet Heading
                nodes.add(
                    DocumentNode.Heading(
                        readingOrder = readingOrder++,
                        text = "Sheet: ${sheetMeta.name}",
                        level = 1,
                        isBold = true
                    )
                )

                // Parse sheet table
                val tableRows = parseWorksheet(sheetBytes, sharedStrings)
                if (tableRows.isNotEmpty()) {
                    nodes.add(
                        DocumentNode.Table(
                            readingOrder = readingOrder++,
                            rows = tableRows
                        )
                    )
                }

                // Landmark Page Break separating sheets
                nodes.add(
                    DocumentNode.PageBreak(
                        readingOrder = readingOrder++,
                        pageNumber = sheetIndex + 1,
                        totalPages = totalSheets
                    )
                )
            }
        }

        return nodes
    }

    private suspend fun extractZipEntries(inputStream: InputStream): Map<String, ByteArray> {
        val result = mutableMapOf<String, ByteArray>()
        ZipInputStream(inputStream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                currentCoroutineContext().ensureActive()
                val normalizedName = entry.name.replace('\\', '/').trimStart('/')
                if (!entry.isDirectory) {
                    result[normalizedName.lowercase()] = readAllBytes(zip)
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return result
    }

    private fun findEntryBytes(entries: Map<String, ByteArray>, path: String): ByteArray? {
        val normalized = path.replace('\\', '/').trimStart('/').lowercase()
        return entries[normalized] ?: entries.entries.firstOrNull { it.key.endsWith(normalized) }?.value
    }

    private fun readAllBytes(inputStream: InputStream): ByteArray {
        val buffer = ByteArrayOutputStream()
        val temp = ByteArray(8192)
        var read: Int
        while (inputStream.read(temp).also { read = it } != -1) {
            buffer.write(temp, 0, read)
        }
        return buffer.toByteArray()
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val result = mutableListOf<String>()
        val doc = dbFactory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        val siNodes = doc.getElementsByTagName("si")

        for (i in 0 until siNodes.length) {
            val siElement = siNodes.item(i) as? Element ?: continue
            val sb = StringBuilder()

            // Look for <t> directly under <si>
            val childNodes = siElement.childNodes
            for (j in 0 until childNodes.length) {
                val child = childNodes.item(j)
                if (child.nodeType == Node.ELEMENT_NODE) {
                    val el = child as Element
                    if (el.tagName == "t" || el.localName == "t") {
                        sb.append(el.textContent)
                    } else if (el.tagName == "r" || el.localName == "r") {
                        // Formatted rich text run
                        val rChildren = el.childNodes
                        for (k in 0 until rChildren.length) {
                            val rChild = rChildren.item(k)
                            if (rChild.nodeType == Node.ELEMENT_NODE) {
                                val rEl = rChild as Element
                                if (rEl.tagName == "t" || rEl.localName == "t") {
                                    sb.append(rEl.textContent)
                                }
                            }
                        }
                    }
                }
            }
            result.add(sb.toString())
        }
        return result
    }

    private fun parseRelationships(bytes: ByteArray): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val doc = dbFactory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        val relNodes = doc.getElementsByTagName("Relationship")

        for (i in 0 until relNodes.length) {
            val el = relNodes.item(i) as? Element ?: continue
            val id = el.getAttribute("Id").ifBlank { el.getAttribute("id") }
            val target = el.getAttribute("Target").ifBlank { el.getAttribute("target") }
            if (id.isNotBlank() && target.isNotBlank()) {
                val resolvedTarget = if (target.startsWith("/")) {
                    target.trimStart('/')
                } else if (target.startsWith("worksheets/")) {
                    "xl/$target"
                } else if (!target.startsWith("xl/")) {
                    "xl/$target"
                } else {
                    target
                }
                map[id] = resolvedTarget
            }
        }
        return map
    }

    private fun parseWorkbookSheets(bytes: ByteArray, relsMap: Map<String, String>): List<SheetMeta> {
        val sheets = mutableListOf<SheetMeta>()
        val doc = dbFactory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        val sheetNodes = doc.getElementsByTagName("sheet")

        for (i in 0 until sheetNodes.length) {
            val el = sheetNodes.item(i) as? Element ?: continue
            val name = el.getAttribute("name").ifBlank { "Sheet${i + 1}" }
            val sheetId = el.getAttribute("sheetId")
            var relId = el.getAttribute("r:id")
            if (relId.isBlank()) {
                relId = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
            }
            if (relId.isBlank()) {
                relId = el.getAttribute("id")
            }

            val targetPath = relsMap[relId] ?: "xl/worksheets/sheet${i + 1}.xml"
            sheets.add(
                SheetMeta(
                    name = name,
                    sheetId = sheetId,
                    relId = relId,
                    targetPath = targetPath
                )
            )
        }
        return sheets
    }

    private suspend fun parseWorksheet(bytes: ByteArray, sharedStrings: List<String>): List<TableRow> {
        val doc = dbFactory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))

        // Parse merged cell regions
        val mergedRegions = mutableListOf<MergedRegion>()
        val mergeNodes = doc.getElementsByTagName("mergeCell")
        for (i in 0 until mergeNodes.length) {
            val el = mergeNodes.item(i) as? Element ?: continue
            val ref = el.getAttribute("ref")
            val region = parseMergeRef(ref)
            if (region != null) {
                mergedRegions.add(region)
            }
        }

        // Map cells by (row, col) coordinates
        val cellMap = mutableMapOf<Pair<Int, Int>, TableCell>()
        val rowNodes = doc.getElementsByTagName("row")
        for (r in 0 until rowNodes.length) {
            currentCoroutineContext().ensureActive()
            val rowEl = rowNodes.item(r) as? Element ?: continue
            val rowNumAttr = rowEl.getAttribute("r")
            val explicitRowIndex = rowNumAttr.toIntOrNull()?.minus(1) ?: r

            var lastColIndex = 0
            val cNodes = rowEl.getElementsByTagName("c")
            for (c in 0 until cNodes.length) {
                val cEl = cNodes.item(c) as? Element ?: continue
                val coordAttr = cEl.getAttribute("r")
                val (cellCol, cellRow) = if (coordAttr.isNotBlank()) {
                    parseCellCoordinate(coordAttr)
                } else {
                    Pair(lastColIndex, explicitRowIndex)
                }
                lastColIndex = cellCol + 1

                val cellType = cEl.getAttribute("t")
                val text = extractCellValue(cEl, cellType, sharedStrings)

                // Check merged span
                val merge = mergedRegions.firstOrNull { it.startCol == cellCol && it.startRow == cellRow }
                val colSpan = if (merge != null) (merge.endCol - merge.startCol + 1).coerceAtLeast(1) else 1
                val rowSpan = if (merge != null) (merge.endRow - merge.startRow + 1).coerceAtLeast(1) else 1

                val isHeader = (cellRow == 0)
                val alignment = if (isHeader || !NUMERIC_REGEX.matches(text.trim())) {
                    TextAlignment.LEFT
                } else {
                    TextAlignment.RIGHT
                }

                cellMap[Pair(cellRow, cellCol)] = TableCell(
                    text = text,
                    isHeader = isHeader,
                    colSpan = colSpan,
                    rowSpan = rowSpan,
                    alignment = alignment,
                    isBold = isHeader
                )
            }
        }

        val populatedCells = cellMap.filter { it.value.text.isNotBlank() }
        if (populatedCells.isEmpty() && mergedRegions.isEmpty()) {
            return emptyList()
        }

        var minRow = populatedCells.keys.minOfOrNull { it.first } ?: 0
        var maxRow = populatedCells.keys.maxOfOrNull { it.first } ?: 0
        val minCol = populatedCells.keys.minOfOrNull { it.second } ?: 0
        var maxCol = populatedCells.keys.maxOfOrNull { it.second } ?: 0

        for (m in mergedRegions) {
            minRow = minOf(minRow, m.startRow)
            maxRow = maxOf(maxRow, m.endRow)
            maxCol = maxOf(maxCol, m.endCol)
        }

        // Reconstruct table rows with accurate grid coordinates
        val tableRows = mutableListOf<TableRow>()
        var consecutiveEmptyRows = 0

        for (r in minRow..maxRow) {
            val rowCells = mutableListOf<TableCell>()
            var c = minCol
            while (c <= maxCol) {
                // Check if this coordinate is covered by a vertical merge starting at an earlier row
                val verticalParent = mergedRegions.firstOrNull { m ->
                    r in (m.startRow + 1)..m.endRow && c == m.startCol
                }

                if (verticalParent != null) {
                    val parentCell = cellMap[Pair(verticalParent.startRow, verticalParent.startCol)]
                    val span = (verticalParent.endCol - verticalParent.startCol + 1).coerceAtLeast(1)
                    rowCells.add(
                        TableCell(
                            text = parentCell?.text ?: "",
                            isHeader = (r == minRow),
                            colSpan = span,
                            rowSpan = 1,
                            alignment = parentCell?.alignment ?: TextAlignment.LEFT,
                            isBold = (r == minRow)
                        )
                    )
                    c += span
                    continue
                }

                // Check if this coordinate is covered horizontally (interior cell of a merge)
                val isCoveredHorizontally = mergedRegions.any { m ->
                    r in m.startRow..m.endRow && c in (m.startCol + 1)..m.endCol
                }
                if (isCoveredHorizontally) {
                    c++
                    continue
                }

                val existingCell = cellMap[Pair(r, c)]
                if (existingCell != null) {
                    rowCells.add(existingCell)
                    c += existingCell.colSpan
                } else {
                    // Empty spacer cell in this grid position
                    rowCells.add(
                        TableCell(
                            text = "",
                            isHeader = (r == minRow),
                            colSpan = 1,
                            rowSpan = 1,
                            alignment = TextAlignment.LEFT,
                            isBold = (r == minRow)
                        )
                    )
                    c++
                }
            }

            val hasContent = rowCells.any { it.text.isNotBlank() }
            if (hasContent) {
                consecutiveEmptyRows = 0
                tableRows.add(TableRow(cells = rowCells))
            } else {
                // Preserve up to 1 intentional spacer row between data blocks
                if (consecutiveEmptyRows < 1 && tableRows.isNotEmpty() && r < maxRow) {
                    consecutiveEmptyRows++
                    tableRows.add(TableRow(cells = rowCells))
                }
            }
        }

        return tableRows
    }

    private fun extractCellValue(cEl: Element, cellType: String, sharedStrings: List<String>): String {
        return when (cellType) {
            "s" -> {
                // Shared string lookup
                val vText = getTagText(cEl, "v")
                val sIndex = vText.toIntOrNull()
                if (sIndex != null && sIndex in sharedStrings.indices) {
                    sharedStrings[sIndex]
                } else {
                    vText
                }
            }
            "inlineStr" -> {
                // Inline string <is><t>...</t></is>
                val isNodes = cEl.getElementsByTagName("is")
                if (isNodes.length > 0) {
                    val isEl = isNodes.item(0) as Element
                    getTagText(isEl, "t").ifBlank { isEl.textContent }
                } else {
                    getTagText(cEl, "t")
                }
            }
            "b" -> {
                // Boolean
                val v = getTagText(cEl, "v")
                if (v == "1") "TRUE" else if (v == "0") "FALSE" else v
            }
            "e" -> {
                // Error formula result
                getTagText(cEl, "v").ifBlank { "#ERROR" }
            }
            "str" -> {
                // String formula result
                getTagText(cEl, "v")
            }
            else -> {
                // Number, or a formula's cached result. A blank cache means Excel
                // shows an empty cell. Substituting the formula text would mark
                // that cell as content and pull in empty template rows and columns.
                val v = getTagText(cEl, "v")
                if (v.isBlank()) {
                    ""
                } else if (v.endsWith(".0") && v.substringBefore(".0").toLongOrNull() != null) {
                    v.substringBefore(".0")
                } else {
                    v
                }
            }
        }
    }

    private fun getTagText(parent: Element, tagName: String): String {
        val nodes = parent.getElementsByTagName(tagName)
        return if (nodes.length > 0) nodes.item(0).textContent ?: "" else ""
    }

    /**
     * Parses cell coordinate like "B5" or "AA12" into Pair(colIndex, rowIndex) 0-indexed.
     */
    fun parseCellCoordinate(coord: String): Pair<Int, Int> {
        val trimmed = coord.trim()
        val letters = trimmed.takeWhile { it.isLetter() }
        val digits = trimmed.dropWhile { it.isLetter() }

        val colIndex = columnNameToIndex(letters)
        val rowIndex = (digits.toIntOrNull()?.minus(1))?.coerceAtLeast(0) ?: 0
        return Pair(colIndex, rowIndex)
    }

    fun columnNameToIndex(colName: String): Int {
        var result = 0
        for (ch in colName.uppercase()) {
            if (ch in 'A'..'Z') {
                result = result * 26 + (ch - 'A' + 1)
            }
        }
        return (result - 1).coerceAtLeast(0)
    }

    private fun parseMergeRef(ref: String): MergedRegion? {
        val parts = ref.split(":")
        if (parts.size != 2) return null
        val (startCol, startRow) = parseCellCoordinate(parts[0])
        val (endCol, endRow) = parseCellCoordinate(parts[1])
        return MergedRegion(
            startCol = minOf(startCol, endCol),
            startRow = minOf(startRow, endRow),
            endCol = maxOf(startCol, endCol),
            endRow = maxOf(startRow, endRow)
        )
    }
}
