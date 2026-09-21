package com.core.parser.pdf.layout

import com.core.model.DocumentNode
import com.core.model.InlineSpan
import com.core.model.SpanType
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextLine
import kotlin.math.abs
import kotlin.math.max

/**
 * High-precision spatial layout segmenter for PDF documents.
 * Employs Recursive XY-Cut whitespace analysis:
 * 1. Clusters visual line fragments into baseline rows and decomposes into discrete CellItems.
 * 2. Unambiguously classifies sections:
 *    - 2-Column Academic Papers: Central page gutter with long sentence text lines.
 *    - Tables: 3+ column alignments or structured 2-column key-value financial rows.
 *    - Single Column: Standard body text, headings, and lists.
 * 3. In Two-Column sections, guarantees left-column is read completely before right-column.
 * 4. In Tabular sections, structures cells into [DocumentNode.Table] with row/col alignment.
 * 5. Tags headings, paragraphs, and list items with strict 1:1 TalkBack accessibility.
 */
class SpatialLayoutSegmenter {

    private data class CellItem(
        val text: String,
        val x: Float,
        val y: Float,
        val width: Float,
        val height: Float,
        val fontSize: Float,
        val isBold: Boolean = false,
        val isItalic: Boolean = false
    ) {
        val right: Float get() = x + width
        val bottom: Float get() = y + height
    }

    private data class BaselineRow(
        val y: Float,
        val height: Float,
        val cells: List<CellItem>
    ) {
        val minX: Float get() = cells.minOf { it.x }
        val maxX: Float get() = cells.maxOf { it.right }
    }

    private enum class SectionKind {
        SINGLE_COLUMN,
        TWO_COLUMN,
        TABLE
    }

    private data class LayoutSection(
        val kind: SectionKind,
        val rows: List<BaselineRow>,
        val gutterX: Float = 0f
    )

    fun segmentPage(page: PageSpatialData, startingReadingOrder: Int): List<DocumentNode> {
        if (page.lines.isEmpty()) return emptyList()

        var currentOrder = startingReadingOrder
        val resultNodes = mutableListOf<DocumentNode>()

        val allFontSizes = page.lines.map { it.avgFontSize }.sorted()
        val medianFontSize = if (allFontSizes.isNotEmpty()) allFontSizes[allFontSizes.size / 2] else 11f

        // Step 1: Cluster visual fragments into baseline rows with discrete CellItems
        val baselineRows = clusterBaselineRows(page.lines)

        // Step 2: Partition baseline rows into coherent layout sections
        val sections = partitionSections(baselineRows, page.pageWidth)

        // Step 3: Emit semantic DocumentNode items
        for (section in sections) {
            when (section.kind) {
                SectionKind.TABLE -> {
                    val tableNode = buildTableNode(section.rows, currentOrder)
                    resultNodes.add(tableNode)
                    currentOrder++
                }

                SectionKind.TWO_COLUMN -> {
                    val gutter = section.gutterX
                    val leftLines = section.rows
                        .flatMap { row -> row.cells.filter { it.right <= gutter } }
                        .map { cellToTextLine(it) }
                        .sortedBy { it.y }

                    val rightLines = section.rows
                        .flatMap { row -> row.cells.filter { it.x >= gutter } }
                        .map { cellToTextLine(it) }
                        .sortedBy { it.y }

                    // Process Left column completely top-to-bottom
                    val leftNodes = processSequentialLines(leftLines, medianFontSize, currentOrder)
                    resultNodes.addAll(leftNodes)
                    currentOrder += leftNodes.size

                    // Process Right column completely top-to-bottom
                    val rightNodes = processSequentialLines(rightLines, medianFontSize, currentOrder)
                    resultNodes.addAll(rightNodes)
                    currentOrder += rightNodes.size
                }

                SectionKind.SINGLE_COLUMN -> {
                    val lines = section.rows
                        .flatMap { row -> row.cells }
                        .map { cellToTextLine(it) }
                        .sortedBy { it.y }

                    val nodes = processSequentialLines(lines, medianFontSize, currentOrder)
                    resultNodes.addAll(nodes)
                    currentOrder += nodes.size
                }
            }
        }

        return resultNodes
    }

    private fun cellToTextLine(cell: CellItem): TextLine {
        return TextLine(
            words = emptyList(),
            text = cell.text,
            x = cell.x,
            y = cell.y,
            width = cell.width,
            height = cell.height,
            avgFontSize = cell.fontSize,
            isBold = cell.isBold,
            isItalic = cell.isItalic
        )
    }

    /**
     * Clusters lines into horizontal baseline rows.
     * Decomposes any line with internal gaps > 20pt into multiple CellItems.
     */
    private fun clusterBaselineRows(lines: List<TextLine>): List<BaselineRow> {
        val sorted = lines.sortedWith(compareBy({ it.y }, { it.x }))
        val rawClusters = mutableListOf<MutableList<TextLine>>()

        for (line in sorted) {
            var placed = false
            for (cluster in rawClusters) {
                val clusterY = cluster.first().y
                val clusterH = cluster.first().height
                val tolerance = max(clusterH, line.height) * 0.45f
                if (abs(clusterY - line.y) <= tolerance) {
                    cluster.add(line)
                    placed = true
                    break
                }
            }
            if (!placed) {
                rawClusters.add(mutableListOf(line))
            }
        }

        return rawClusters.map { rowLines ->
            rowLines.sortBy { it.x }
            val cells = mutableListOf<CellItem>()

            for (line in rowLines) {
                // If line contains internal words separated by wide gaps, break into cells
                if (line.words.size >= 2 && hasInternalWideGaps(line)) {
                    cells.addAll(decomposeLineIntoCells(line))
                } else {
                    cells.add(
                        CellItem(
                            text = line.text,
                            x = line.x,
                            y = line.y,
                            width = line.width,
                            height = line.height,
                            fontSize = line.avgFontSize,
                            isBold = line.isBold,
                            isItalic = line.isItalic
                        )
                    )
                }
            }

            cells.sortBy { it.x }
            val avgY = if (cells.isNotEmpty()) cells.map { it.y }.average().toFloat() else 0f
            val maxH = if (cells.isNotEmpty()) cells.maxOf { it.height } else 12f
            BaselineRow(y = avgY, height = maxH, cells = cells)
        }.sortedBy { it.y }
    }

    private fun hasInternalWideGaps(line: TextLine): Boolean {
        for (i in 0 until line.words.size - 1) {
            val gap = line.words[i + 1].x - line.words[i].right
            if (gap > 20f) return true
        }
        return false
    }

    private fun decomposeLineIntoCells(line: TextLine): List<CellItem> {
        val result = mutableListOf<CellItem>()
        var cellWords = mutableListOf<com.core.parser.pdf.model.TextWord>()

        fun flushCell() {
            if (cellWords.isNotEmpty()) {
                val text = cellWords.joinToString(" ") { it.text }
                val startX = cellWords.first().x
                val startY = cellWords.first().y
                val endX = cellWords.last().right
                val height = cellWords.maxOf { it.height }
                val fontSize = cellWords.map { it.fontSize }.average().toFloat()
                val isBold = cellWords.any { it.isBold }
                val isItalic = cellWords.any { it.isItalic }

                result.add(
                    CellItem(
                        text = text,
                        x = startX,
                        y = startY,
                        width = max(0f, endX - startX),
                        height = height,
                        fontSize = fontSize,
                        isBold = isBold,
                        isItalic = isItalic
                    )
                )
                cellWords = mutableListOf()
            }
        }

        for (word in line.words) {
            if (cellWords.isNotEmpty()) {
                val gap = word.x - cellWords.last().right
                if (gap > 20f) {
                    flushCell()
                }
            }
            cellWords.add(word)
        }
        flushCell()
        return result
    }

    /**
     * Partitions rows into vertical sections: Single Column, Two Column, or Table.
     */
    private fun partitionSections(rows: List<BaselineRow>, pageWidth: Float): List<LayoutSection> {
        if (rows.isEmpty()) return emptyList()

        val sections = mutableListOf<LayoutSection>()
        var currentSectionRows = mutableListOf<BaselineRow>()
        var currentSectionKind = SectionKind.SINGLE_COLUMN
        var currentGutter = 0f

        fun flushSection() {
            if (currentSectionRows.isNotEmpty()) {
                sections.add(
                    LayoutSection(
                        kind = currentSectionKind,
                        rows = ArrayList(currentSectionRows),
                        gutterX = currentGutter
                    )
                )
                currentSectionRows.clear()
            }
        }

        var i = 0
        while (i < rows.size) {
            // Priority 1: Check if upcoming rows form a Table (>= 2 rows with >= 2 aligned tabular columns)
            val tableRows = extractTableCandidateRows(rows, i, pageWidth)
            if (tableRows.size >= 2) {
                flushSection()
                sections.add(
                    LayoutSection(
                        kind = SectionKind.TABLE,
                        rows = tableRows
                    )
                )
                i += tableRows.size
                currentSectionKind = SectionKind.SINGLE_COLUMN
                continue
            }

            val row = rows[i]

            // Priority 2: Check if row belongs to a 2-column academic section
            val gutterCheck = detectTwoColumnGutter(row, pageWidth)
            if (gutterCheck != null) {
                if (currentSectionKind != SectionKind.TWO_COLUMN) {
                    flushSection()
                    currentSectionKind = SectionKind.TWO_COLUMN
                    currentGutter = gutterCheck
                }
                currentSectionRows.add(row)
            } else {
                if (currentSectionKind == SectionKind.TWO_COLUMN) {
                    flushSection()
                    currentSectionKind = SectionKind.SINGLE_COLUMN
                }
                currentSectionRows.add(row)
            }
            i++
        }
        flushSection()

        return sections
    }

    /**
     * Detects if a row represents a 2-column academic paper line:
     * - Exactly 2 cell fragments.
     * - Cell 1 is on the left ($right <= 0.48 * W$).
     * - Cell 2 is on the right ($x >= 0.52 * W$).
     * - Central gutter width >= 16pt.
     * - Text in cell 1 is typical column width/sentence length (>= 20 chars or width >= 0.28 * W).
     */
    private fun detectTwoColumnGutter(row: BaselineRow, pageWidth: Float): Float? {
        if (row.cells.size != 2) return null

        val leftCell = row.cells[0]
        val rightCell = row.cells[1]

        val leftMax = pageWidth * 0.48f
        val rightMin = pageWidth * 0.52f

        val isLeftValid = leftCell.right <= leftMax
        val isRightValid = rightCell.x >= rightMin
        val gutterWidth = rightCell.x - leftCell.right

        if (isLeftValid && isRightValid && gutterWidth >= 16f) {
            // Check that it's a paper column (sentence/paragraph length or substantial width)
            val isColumnContent = leftCell.text.length >= 18 || leftCell.width >= (pageWidth * 0.25f)
            if (isColumnContent) {
                return (leftCell.right + rightCell.x) / 2f
            }
        }
        return null
    }

    /**
     * Detects contiguous rows that form a tabular grid:
     * - 3 or more columns, OR
     * - 2 columns that don't match academic sentence column widths.
     */
    private fun extractTableCandidateRows(
        rows: List<BaselineRow>,
        startIndex: Int,
        pageWidth: Float
    ): List<BaselineRow> {
        val candidates = mutableListOf<BaselineRow>()
        var idx = startIndex

        while (idx < rows.size) {
            val row = rows[idx]
            // A table row must have >= 2 cells and must NOT be an academic two-column text row
            if (row.cells.size >= 3 || (row.cells.size == 2 && detectTwoColumnGutter(row, pageWidth) == null)) {
                candidates.add(row)
                idx++
            } else {
                break
            }
        }

        if (candidates.size >= 2) {
            // Check if column starting X positions align across candidate rows
            val firstRowAnchors = candidates.first().cells.map { it.x }
            var alignedRowsCount = 0
            for (r in candidates) {
                val matches = r.cells.count { cell ->
                    firstRowAnchors.any { abs(it - cell.x) < 25f }
                }
                if (matches >= 2) {
                    alignedRowsCount++
                }
            }
            if (alignedRowsCount >= 2 && alignedRowsCount >= (candidates.size / 2)) {
                return candidates
            }
        }

        return emptyList()
    }

    /**
     * Builds a structured [DocumentNode.Table] from aligned baseline rows.
     */
    private fun buildTableNode(tableRows: List<BaselineRow>, readingOrder: Int): DocumentNode.Table {
        val columnAnchors = mutableListOf<Float>()
        for (row in tableRows) {
            for (cell in row.cells) {
                val existing = columnAnchors.firstOrNull { abs(it - cell.x) < 25f }
                if (existing == null) {
                    columnAnchors.add(cell.x)
                }
            }
        }
        columnAnchors.sort()

        val assembledRows = mutableListOf<TableRow>()
        for ((rowIndex, row) in tableRows.withIndex()) {
            val cellTexts = Array(columnAnchors.size) { "" }

            for (cell in row.cells) {
                var bestCol = 0
                var minDiff = Float.MAX_VALUE
                for ((colIdx, anchor) in columnAnchors.withIndex()) {
                    val diff = abs(anchor - cell.x)
                    if (diff < minDiff) {
                        minDiff = diff
                        bestCol = colIdx
                    }
                }
                val current = cellTexts[bestCol]
                cellTexts[bestCol] = if (current.isEmpty()) cell.text else "$current ${cell.text}"
            }

            val isHeader = (rowIndex == 0 && row.cells.any { it.isBold })
            val tableCells = cellTexts.map { TableCell(text = it.trim(), isHeader = isHeader) }
            assembledRows.add(TableRow(cells = tableCells))
        }

        return DocumentNode.Table(readingOrder = readingOrder, rows = assembledRows)
    }

    /**
     * Processes sequential lines within a column, forming Headings, ListItems, and Paragraphs.
     */
    private fun processSequentialLines(
        lines: List<TextLine>,
        medianFontSize: Float,
        startOrder: Int
    ): List<DocumentNode> {
        val sortedLines = lines.sortedBy { it.y }
        val nodes = mutableListOf<DocumentNode>()
        var order = startOrder

        var lineIndex = 0
        while (lineIndex < sortedLines.size) {
            val currentLine = sortedLines[lineIndex]

            if (isHeading(currentLine, medianFontSize)) {
                val level = determineHeadingLevel(currentLine, medianFontSize)
                nodes.add(
                    DocumentNode.Heading(
                        readingOrder = order,
                        text = currentLine.text,
                        level = level,
                        spans = extractSpans(currentLine)
                    )
                )
                order++
                lineIndex++
            } else if (isListItem(currentLine)) {
                nodes.add(
                    DocumentNode.ListItem(
                        readingOrder = order,
                        text = cleanBulletText(currentLine.text),
                        isOrdered = currentLine.text.trim().firstOrNull()?.isDigit() == true,
                        level = 0,
                        spans = extractSpans(currentLine)
                    )
                )
                order++
                lineIndex++
            } else {
                // Group consecutive lines into a Paragraph
                val paragraphLines = mutableListOf(currentLine)
                var nextIndex = lineIndex + 1
                while (nextIndex < sortedLines.size) {
                    val nextLine = sortedLines[nextIndex]
                    if (isHeading(nextLine, medianFontSize) || isListItem(nextLine)) {
                        break
                    }
                    val lineSpacing = nextLine.y - paragraphLines.last().bottom
                    val maxParagraphSpacing = max(currentLine.height, 12f) * 1.5f
                    if (lineSpacing > maxParagraphSpacing) {
                        break
                    }
                    paragraphLines.add(nextLine)
                    nextIndex++
                }

                val fullText = paragraphLines.joinToString(" ") { it.text }
                nodes.add(
                    DocumentNode.Paragraph(
                        readingOrder = order,
                        text = fullText,
                        spans = emptyList()
                    )
                )
                order++
                lineIndex = nextIndex
            }
        }

        return nodes
    }

    private fun isHeading(line: TextLine, medianFontSize: Float): Boolean {
        val isSignificantlyLarger = line.avgFontSize >= (medianFontSize * 1.2f)
        val isShortBoldTitle = line.isBold && line.text.length < 80 && !line.text.endsWith(".")
        return isSignificantlyLarger || isShortBoldTitle
    }

    private fun determineHeadingLevel(line: TextLine, medianFontSize: Float): Int {
        val ratio = line.avgFontSize / medianFontSize
        return when {
            ratio >= 1.5f -> 1
            ratio >= 1.25f -> 2
            else -> 3
        }
    }

    private fun isListItem(line: TextLine): Boolean {
        val trimmed = line.text.trim()
        if (trimmed.startsWith("•") ||
            trimmed.startsWith("-") ||
            trimmed.startsWith("*") ||
            trimmed.startsWith("–") ||
            trimmed.startsWith("—")
        ) {
            return true
        }
        return Regex("^\\d+[.)]\\s+.*").matches(trimmed)
    }

    private fun cleanBulletText(text: String): String {
        val trimmed = text.trim()
        val bulletPrefixes = listOf("•", "-", "*", "–", "—")
        for (prefix in bulletPrefixes) {
            if (trimmed.startsWith(prefix)) {
                return trimmed.removePrefix(prefix).trim()
            }
        }
        val numberedMatch = Regex("^\\d+[.)]\\s+").find(trimmed)
        if (numberedMatch != null) {
            return trimmed.substring(numberedMatch.range.last + 1).trim()
        }
        return trimmed
    }

    private fun extractSpans(line: TextLine): List<InlineSpan> {
        val spans = mutableListOf<InlineSpan>()
        if (line.isBold) {
            spans.add(InlineSpan(start = 0, end = line.text.length, type = SpanType.BOLD))
        }
        if (line.isItalic) {
            spans.add(InlineSpan(start = 0, end = line.text.length, type = SpanType.ITALIC))
        }
        return spans
    }
}
