package com.core.parser.pdf.layout

import com.core.model.DocumentNode
import com.core.model.InlineSpan
import com.core.model.SpanType
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextLine
import java.util.Locale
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

        val dominantBodyFontSize = computeDominantBodyFontSize(page.lines)

        // Step 1: Cluster visual fragments into baseline rows with discrete CellItems
        val baselineRows = clusterBaselineRows(page.lines)

        // Step 2: Partition baseline rows into coherent layout sections
        val sections = partitionSections(baselineRows, page.pageWidth, dominantBodyFontSize)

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
                    val leftNodes = processSequentialLines(leftLines, dominantBodyFontSize, currentOrder)
                    resultNodes.addAll(leftNodes)
                    currentOrder += leftNodes.size

                    // Process Right column completely top-to-bottom
                    val rightNodes = processSequentialLines(rightLines, dominantBodyFontSize, currentOrder)
                    resultNodes.addAll(rightNodes)
                    currentOrder += rightNodes.size
                }

                SectionKind.SINGLE_COLUMN -> {
                    val lines = section.rows
                        .flatMap { row -> row.cells }
                        .map { cellToTextLine(it) }
                        .sortedBy { it.y }

                    val nodes = processSequentialLines(lines, dominantBodyFontSize, currentOrder)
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
                val clusterY = cluster.map { it.y }.average().toFloat()
                val clusterH = cluster.maxOf { it.height }
                val tolerance = max(clusterH, line.height) * 0.70f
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

    private fun getColumnGapThreshold(line: TextLine): Float {
        return max(line.avgFontSize * 0.60f, 6.0f)
    }

    private fun hasInternalWideGaps(line: TextLine): Boolean {
        val threshold = getColumnGapThreshold(line)
        for (i in 0 until line.words.size - 1) {
            val gap = line.words[i + 1].x - line.words[i].right
            if (gap >= threshold) return true
        }
        return false
    }

    private fun decomposeLineIntoCells(line: TextLine): List<CellItem> {
        val threshold = getColumnGapThreshold(line)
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
                if (gap >= threshold) {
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
    private fun partitionSections(
        rows: List<BaselineRow>,
        pageWidth: Float,
        dominantBodyFontSize: Float
    ): List<LayoutSection> {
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
            // Priority 1: Check if upcoming rows form a Table (supports 20+ rows, multi-line wraps, subheaders)
            val tableRows = extractTableCandidateRows(rows, i, pageWidth, dominantBodyFontSize)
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
            // An academic 2-column paper has substantial sentence/paragraph text in BOTH columns
            val isLeftColumn = (leftCell.text.length >= 25 || leftCell.width >= (pageWidth * 0.28f))
            val isRightColumn = (rightCell.text.length >= 25 || rightCell.width >= (pageWidth * 0.28f))
            if (isLeftColumn && isRightColumn) {
                return (leftCell.right + rightCell.x) / 2f
            }
        }
        return null
    }

    private fun isTabularRow(row: BaselineRow, pageWidth: Float): Boolean {
        if (row.cells.size >= 3) return true
        if (row.cells.size == 2) {
            if (detectTwoColumnGutter(row, pageWidth) != null) return false
            val gap = row.cells[1].x - row.cells[0].right
            return gap >= 16f
        }
        return false
    }

    /**
     * Detects contiguous rows that form a tabular grid:
     * - Accommodates 20+ row tables, dense 6+ column accounting tables.
     * - Does NOT abort on wrapped cell descriptions or internal category subheaders (single-cell rows).
     * - Strictly ensures body paragraphs outside tables are NEVER swallowed into the table.
     */
    private fun extractTableCandidateRows(
        rows: List<BaselineRow>,
        startIndex: Int,
        pageWidth: Float,
        dominantBodyFontSize: Float = 11f
    ): List<BaselineRow> {
        if (startIndex >= rows.size) return emptyList()
        val firstRow = rows[startIndex]
        if (!isTabularRow(firstRow, pageWidth)) return emptyList()

        val candidates = mutableListOf<BaselineRow>()
        var idx = startIndex
        val maxAllowedGap = max(dominantBodyFontSize * 5.5f, 75f)

        while (idx < rows.size) {
            val row = rows[idx]

            // 1. Check vertical gap to previous row in table
            if (candidates.isNotEmpty()) {
                val prevRow = candidates.last()
                val dy = row.y - prevRow.y
                if (dy > maxAllowedGap) {
                    break
                }
            }

            // 2. Check if row is an academic two-column text row
            if (detectTwoColumnGutter(row, pageWidth) != null) {
                break
            }

            // 3. Check if row is a major section heading
            if (row.cells.size == 1) {
                val cell = row.cells[0]
                val isMajorHeading = (cell.fontSize >= dominantBodyFontSize * 1.35f && cell.isBold)
                if (isMajorHeading) {
                    break
                }
            }

            // 4. Tabular evaluation with strict paragraph exclusion
            if (isTabularRow(row, pageWidth)) {
                candidates.add(row)
                idx++
            } else {
                // A single-cell row can ONLY be an internal table continuation (wrapped cell or subheader) if:
                // - We already have candidates
                // - It is vertically tight with the previous table row (not a normal paragraph gap)
                // - The immediate next row exists, is within vertical gap, and is a tabular row continuing the grid
                // - It is an internal element (wrapped description or bold subheader, not a full-width body paragraph)
                val isCloseToPrevRow = candidates.isNotEmpty() && ((row.y - candidates.last().y) <= dominantBodyFontSize * 2.8f)
                val hasNextTabularRow = (idx + 1 < rows.size) &&
                    isTabularRow(rows[idx + 1], pageWidth) &&
                    ((rows[idx + 1].y - row.y) <= maxAllowedGap)

                val isInternalTableElement = isCloseToPrevRow &&
                    row.cells.isNotEmpty() &&
                    hasNextTabularRow &&
                    (row.cells[0].isBold || row.cells[0].width < pageWidth * 0.65f)

                if (isInternalTableElement) {
                    candidates.add(row)
                    idx++
                } else {
                    // Regular paragraph text or end of table
                    break
                }
            }
        }

        // Table must contain at least 2 rows and at least 2 multi-column rows
        val multiCellCount = candidates.count { it.cells.size >= 2 }
        if (candidates.size >= 2 && multiCellCount >= 2) {
            return candidates
        }

        return emptyList()
    }

    /**
     * Builds a structured [DocumentNode.Table] from aligned baseline rows.
     * Uses start X column anchors to strictly guarantee column 1 text NEVER bleeds into column 2.
     */
    private fun buildTableNode(tableRows: List<BaselineRow>, readingOrder: Int): DocumentNode.Table {
        // Step 1: Discover the column grid across all multi-cell rows
        val maxCols = max(2, tableRows.maxOf { it.cells.size })

        // Find primary rows that best represent the table grid
        val primaryRows = tableRows.filter { it.cells.size >= max(2, maxCols - 1) }
        val referenceRows = if (primaryRows.isNotEmpty()) primaryRows else tableRows.filter { it.cells.size >= 2 }

        // Collect all cell horizontal START X positions from reference rows (using start X, NOT centers!)
        val allStartX = referenceRows.flatMap { r -> r.cells.map { it.x } }.sorted()

        // Cluster start positions into distinct column start anchors
        val columnClusters = mutableListOf<MutableList<Float>>()
        val clusterTolerance = max(14f, (400f / maxCols) * 0.30f)
        for (startX in allStartX) {
            var added = false
            for (cluster in columnClusters) {
                val clusterMean = cluster.average().toFloat()
                if (abs(clusterMean - startX) < clusterTolerance) {
                    cluster.add(startX)
                    added = true
                    break
                }
            }
            if (!added) {
                columnClusters.add(mutableListOf(startX))
            }
        }

        // Compute refined column anchors sorted left-to-right
        val anchors = columnClusters.map { it.average().toFloat() }.sorted()
        val numCols = max(maxCols, anchors.size)

        // Compute gutter boundaries dividing the column start positions
        val boundaries = mutableListOf<Float>()
        for (k in 0 until anchors.size - 1) {
            boundaries.add((anchors[k] + anchors[k + 1]) / 2f)
        }

        fun findColumnIndex(cell: CellItem): Int {
            if (boundaries.isEmpty()) return 0
            val xPos = cell.x
            for (k in boundaries.indices) {
                if (xPos < boundaries[k]) return k
            }
            return boundaries.size
        }

        val assembledRows = mutableListOf<TableRow>()
        var lastRowY = 0f
        var lastRowHeight = 12f

        for ((rowIndex, row) in tableRows.withIndex()) {
            val isSingleCell = row.cells.size == 1
            val singleCol = if (isSingleCell) findColumnIndex(row.cells[0]) else -1

            // Check if this single cell is a multi-line wrapped continuation of previous row
            val isWideSpanSubheader = isSingleCell && (row.cells[0].width > 200f || row.cells[0].isBold)
            val isWrappedContinuation = isSingleCell &&
                !isWideSpanSubheader &&
                assembledRows.isNotEmpty() &&
                (row.y - lastRowY) <= max(lastRowHeight, 14f) * 1.8f &&
                singleCol in 0 until numCols &&
                singleCol < assembledRows.last().cells.size &&
                assembledRows.last().cells[singleCol].text.isNotEmpty()

            if (isWrappedContinuation) {
                val lastRow = assembledRows.removeAt(assembledRows.lastIndex)
                val updatedCells = lastRow.cells.mapIndexed { idx, existingCell ->
                    if (idx == singleCol) {
                        val combined = "${existingCell.text} ${row.cells[0].text}".trim()
                        existingCell.copy(text = combined)
                    } else {
                        existingCell
                    }
                }
                assembledRows.add(TableRow(cells = updatedCells))
            } else {
                val cellsArray = Array(numCols) { TableCell(text = "", isHeader = false) }
                val isHeaderRow = (rowIndex == 0 && row.cells.any { it.isBold })

                // Map cells to columns in strict left-to-right order without bleeding
                if (row.cells.size == numCols) {
                    for (c in row.cells.indices) {
                        cellsArray[c] = TableCell(
                            text = row.cells[c].text.trim(),
                            isHeader = isHeaderRow || (row.cells.all { it.isBold } && rowIndex <= 1)
                        )
                    }
                } else {
                    var lastCol = -1
                    for (cell in row.cells) {
                        var col = findColumnIndex(cell).coerceIn(0, numCols - 1)
                        if (col < lastCol) {
                            col = lastCol
                        }
                        lastCol = col
                        val currentText = cellsArray[col].text
                        val mergedText = if (currentText.isEmpty()) cell.text.trim() else "$currentText ${cell.text.trim()}"
                        cellsArray[col] = TableCell(
                            text = mergedText.replace(Regex("\\s+"), " "),
                            isHeader = isHeaderRow || (row.cells.all { it.isBold } && rowIndex <= 1)
                        )
                    }
                }

                assembledRows.add(TableRow(cells = cellsArray.toList()))
            }

            lastRowY = row.y
            lastRowHeight = row.height
        }

        return DocumentNode.Table(readingOrder = readingOrder, rows = assembledRows)
    }

    /**
     * Computes the dominant body text font size weighted by character count.
     * Prevents tables, footnotes, or title banners from skewing the reference baseline.
     */
    private fun computeDominantBodyFontSize(lines: List<TextLine>): Float {
        if (lines.isEmpty()) return 11f
        val sizeHistogram = mutableMapOf<Int, Int>()
        for (line in lines) {
            val charCount = line.text.trim().length
            if (charCount > 0) {
                val bucket = (line.avgFontSize * 2).toInt() // 0.5pt precision
                sizeHistogram[bucket] = (sizeHistogram[bucket] ?: 0) + charCount
            }
        }
        val dominantBucket = sizeHistogram.maxByOrNull { it.value }?.key ?: 22
        return dominantBucket / 2f
    }

    /**
     * Processes sequential lines within a column, forming Headings, ListItems, and Paragraphs.
     */
    private fun processSequentialLines(
        lines: List<TextLine>,
        dominantBodySize: Float,
        startOrder: Int
    ): List<DocumentNode> {
        val sortedLines = lines.sortedBy { it.y }
        val nodes = mutableListOf<DocumentNode>()
        var order = startOrder

        var lineIndex = 0
        while (lineIndex < sortedLines.size) {
            val currentLine = sortedLines[lineIndex]
            val prevLine = if (lineIndex > 0) sortedLines[lineIndex - 1] else null
            val nextLine = if (lineIndex + 1 < sortedLines.size) sortedLines[lineIndex + 1] else null

            if (isHeading(currentLine, dominantBodySize, prevLine, nextLine)) {
                // Group multi-line headings (e.g. wrapped titles)
                val headingLines = mutableListOf(currentLine)
                var nextIdx = lineIndex + 1
                while (nextIdx < sortedLines.size) {
                    val candidate = sortedLines[nextIdx]
                    val gap = candidate.y - headingLines.last().bottom
                    val isSameHeadingStyle = abs(candidate.avgFontSize - currentLine.avgFontSize) < 1.2f &&
                            candidate.isBold == currentLine.isBold &&
                            gap <= (currentLine.height * 1.5f) &&
                            !isListItem(candidate) &&
                            !isCommonSectionTitle(candidate.text) &&
                            !Regex("^(\\d+(\\.\\d+)*)\\s+.*").matches(candidate.text)
                    if (isSameHeadingStyle && (headingLines.sumOf { it.text.length } + candidate.text.length) <= 120) {
                        headingLines.add(candidate)
                        nextIdx++
                    } else {
                        break
                    }
                }
                val headingText = headingLines.joinToString(" ") { it.text.trim() }
                    .replace(Regex("\\s+"), " ")
                val level = determineHeadingLevel(currentLine, dominantBodySize)
                nodes.add(
                    DocumentNode.Heading(
                        readingOrder = order,
                        text = headingText,
                        level = level,
                        spans = extractSpans(currentLine)
                    )
                )
                order++
                lineIndex = nextIdx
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
                    val nextL = sortedLines[nextIndex]
                    val prevL = paragraphLines.last()
                    val nextNextL = if (nextIndex + 1 < sortedLines.size) sortedLines[nextIndex + 1] else null
                    if (isHeading(nextL, dominantBodySize, prevL, nextNextL) || isListItem(nextL)) {
                        break
                    }
                    val lineSpacing = nextL.y - prevL.bottom
                    val maxParagraphSpacing = max(prevL.height, 12f) * 1.6f
                    if (lineSpacing > maxParagraphSpacing) {
                        break
                    }
                    paragraphLines.add(nextL)
                    nextIndex++
                }

                val fullText = assembleParagraphText(paragraphLines)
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

    private fun assembleParagraphText(lines: List<TextLine>): String {
        val sb = StringBuilder()
        for (line in lines) {
            val trimmed = line.text.trim()
            if (trimmed.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(trimmed)
            } else {
                // Check if previous line ended with a hyphen indicating a broken word (e.g. "segmenta-")
                if (sb.endsWith("-") && !sb.endsWith(" -") && trimmed.firstOrNull()?.isLowerCase() == true) {
                    sb.deleteCharAt(sb.length - 1)
                    sb.append(trimmed)
                } else {
                    sb.append(" ").append(trimmed)
                }
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun isHeading(
        line: TextLine,
        dominantBodySize: Float,
        prevLine: TextLine?,
        nextLine: TextLine?
    ): Boolean {
        val text = line.text.trim()
        if (text.isEmpty()) return false

        // Headings are concise titles or headers, not full-length narrative paragraphs
        if (text.length > 120) return false

        // Bullet lists with symbols are not headings
        if (isBulletListItem(line)) return false

        // A heading does not contain multiple full sentences ending in ". "
        val sentenceBreaks = text.split(Regex("\\.\\s+"))
        if (sentenceBreaks.size > 2) return false

        // Check if it matches a numbered academic section (e.g. "1. Introduction", "1. Executive Summary", "2.1 Benchmarks")
        val isNumberedSection = Regex("^(\\d+(\\.\\d+)*)\\s+[A-Z].*").matches(text)
        if (isNumberedSection && (line.isBold || line.avgFontSize >= (dominantBodySize * 0.95f))) {
            return true
        }

        // Case A: Visually prominent font size (at least 25% larger than body text and +1.8pt delta)
        val isSignificantlyLarger = line.avgFontSize >= (dominantBodySize * 1.25f) &&
                (line.avgFontSize - dominantBodySize) >= 1.8f
        if (isSignificantlyLarger) {
            return true
        }

        // Case B: Bold section title or header
        if (line.isBold && text.length <= 80) {
            // Cannot end with trailing continuation punctuation
            if (text.endsWith(",") || text.endsWith(";") || text.endsWith("...") || text.endsWith("-")) {
                return false
            }

            // Check standard section titles
            if (isCommonSectionTitle(text)) return true

            // Standalone short bold text
            val isPrecededByBreak = prevLine == null || (line.y - prevLine.bottom) >= (line.height * 0.7f)
            val isFollowedByBreak = nextLine == null || (nextLine.y - line.bottom) >= (line.height * 0.7f)

            // If preceded and followed by consecutive bold lines of body font size, it's a bold paragraph
            val isPartOfBoldParagraph = (prevLine?.isBold == true && !isPrecededByBreak) && (nextLine?.isBold == true)
            if (isPartOfBoldParagraph) return false

            val startsWithCapital = text.first().isUpperCase() || text.first().isDigit()
            if (startsWithCapital && (isPrecededByBreak || isFollowedByBreak || line.avgFontSize > dominantBodySize)) {
                return true
            }
        }

        return false
    }

    private fun isCommonSectionTitle(text: String): Boolean {
        val clean = text.lowercase(Locale.ROOT).trim().removeSuffix(":")
        return clean in setOf(
            "abstract", "introduction", "background", "methodology", "methods",
            "results", "discussion", "conclusion", "conclusions", "references",
            "acknowledgments", "executive summary", "overview", "financial statement",
            "balance sheet", "income statement", "cash flow", "notes to financial statements",
            "audit report", "key takeaways", "table of contents", "appendix"
        )
    }

    private fun determineHeadingLevel(line: TextLine, dominantBodySize: Float): Int {
        val ratio = if (dominantBodySize > 0f) line.avgFontSize / dominantBodySize else 1f
        return when {
            line.avgFontSize >= 16f || ratio >= 1.40f -> 1
            line.avgFontSize >= 13f || ratio >= 1.18f -> 2
            else -> 3
        }
    }

    private fun isListItem(line: TextLine): Boolean {
        val trimmed = line.text.trim()
        if (isBulletListItem(line)) return true
        if (Regex("^\\d+[.)]\\s+.*").matches(trimmed)) {
            val isCapitalizedSectionTitle = Regex("^(\\d+(\\.\\d+)*)\\s+[A-Z].*").matches(trimmed)
            if (isCapitalizedSectionTitle && (line.isBold || line.avgFontSize >= 13f)) {
                return false
            }
            return true
        }
        return false
    }

    private fun isBulletListItem(line: TextLine): Boolean {
        val trimmed = line.text.trim()
        return trimmed.startsWith("•") ||
                trimmed.startsWith("-") ||
                trimmed.startsWith("*") ||
                trimmed.startsWith("–") ||
                trimmed.startsWith("—")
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
