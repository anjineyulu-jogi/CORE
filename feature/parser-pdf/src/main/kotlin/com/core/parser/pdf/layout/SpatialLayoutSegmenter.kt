package com.core.parser.pdf.layout

import com.core.model.DocumentNode
import com.core.model.InlineLink
import com.core.model.InlineSpan
import com.core.model.SpanType
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextLine
import com.core.parser.pdf.model.TextWord
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * High-precision spatial layout segmenter for PDF documents.
 * Employs Recursive XY-Cut whitespace analysis:
 * 1. Clusters visual line fragments into baseline rows and decomposes into discrete CellItems.
 * 2. Unambiguously classifies sections:
 *    - 2-Column Academic Papers: Page-level voted central gutter preserving short ending lines
 *      and routing gutter-straddling spans by cell center.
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
        val isItalic: Boolean = false,
        val words: List<TextWord> = emptyList()
    ) {
        val right: Float get() = x + width
        val centerX: Float get() = x + (width / 2f)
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
                    val leftCells = mutableListOf<CellItem>()
                    val rightCells = mutableListOf<CellItem>()
                    for (row in section.rows) {
                        for (cell in row.cells) {
                            if (cell.centerX <= gutter) {
                                leftCells.add(cell)
                            } else {
                                rightCells.add(cell)
                            }
                        }
                    }

                    val leftLines = leftCells.map { cellToTextLine(it) }.sortedBy { it.y }
                    val rightLines = rightCells.map { cellToTextLine(it) }.sortedBy { it.y }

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
            words = cell.words,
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
     * Decomposes any line with internal gaps exceeding the column gap threshold into multiple CellItems.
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
                            isItalic = line.isItalic,
                            words = line.words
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
        return max(line.avgFontSize * 0.60f, 6.5f)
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
        var cellWords = mutableListOf<TextWord>()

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
                        isItalic = isItalic,
                        words = ArrayList(cellWords)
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
     * Uses page-level column gutter voting so short paragraph-ending lines and slight
     * gutter-straddling cells do not break a 2-column layout.
     */
    private fun partitionSections(
        rows: List<BaselineRow>,
        pageWidth: Float,
        dominantBodyFontSize: Float
    ): List<LayoutSection> {
        if (rows.isEmpty()) return emptyList()

        val pageGutter = votePageTwoColumnGutter(rows, pageWidth)

        val sections = mutableListOf<LayoutSection>()
        val currentSectionRows = mutableListOf<BaselineRow>()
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
            // Priority 1: Check if upcoming rows form a Table
            val tableRows = extractTableCandidateRows(
                rows = rows,
                startIndex = i,
                pageWidth = pageWidth,
                dominantBodyFontSize = dominantBodyFontSize,
                pageGutter = pageGutter,
                inTwoColumnSection = currentSectionKind == SectionKind.TWO_COLUMN
            )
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
                currentGutter = 0f
                continue
            }

            val row = rows[i]

            // Priority 2: Evaluate Two-Column continuity or entry using page-voted gutter
            if (currentSectionKind == SectionKind.TWO_COLUMN) {
                if (isRowCompatibleWithTwoColumnGutter(row, currentGutter, pageWidth)) {
                    currentSectionRows.add(row)
                } else {
                    flushSection()
                    currentSectionKind = SectionKind.SINGLE_COLUMN
                    currentGutter = 0f
                    currentSectionRows.add(row)
                }
            } else {
                val strongRowGutter = detectTwoColumnGutter(row, pageWidth)
                val targetGutter = pageGutter ?: strongRowGutter
                val entersTwoColumn = strongRowGutter != null || (
                    pageGutter != null &&
                        isTwoColumnEntryRow(row, rows, i, pageGutter, pageWidth)
                    )

                if (entersTwoColumn && targetGutter != null) {
                    flushSection()
                    currentSectionKind = SectionKind.TWO_COLUMN
                    currentGutter = targetGutter
                    currentSectionRows.add(row)
                } else {
                    currentSectionRows.add(row)
                }
            }
            i++
        }
        flushSection()

        return sections
    }

    /**
     * Votes for a page-wide central two-column gutter across all rows containing
     * two substantial prose-like columns. Returns the center of the physical whitespace
     * between the left column's right edge and the right column's left edge.
     */
    private fun votePageTwoColumnGutter(rows: List<BaselineRow>, pageWidth: Float): Float? {
        if (pageWidth <= 0f) return null
        data class GutterVote(val mid: Float, val leftRight: Float, val rightX: Float)

        val votes = mutableListOf<GutterVote>()
        for (row in rows) {
            val mid = detectTwoColumnGutter(row, pageWidth) ?: continue
            val left = row.cells[0]
            val right = row.cells[1]
            votes.add(GutterVote(mid = mid, leftRight = left.right, rightX = right.x))
        }
        if (votes.isEmpty()) return null

        val clusters = mutableListOf<MutableList<GutterVote>>()
        for (vote in votes) {
            val matchingCluster = clusters.firstOrNull { cluster ->
                val mean = cluster.map { it.mid }.average().toFloat()
                abs(mean - vote.mid) <= 24f
            }
            if (matchingCluster != null) {
                matchingCluster.add(vote)
            } else {
                clusters.add(mutableListOf(vote))
            }
        }

        val bestCluster = clusters.maxByOrNull { it.size } ?: return null
        val maxLeftRight = bestCluster.maxOf { it.leftRight }
        val minRightX = bestCluster.minOf { it.rightX }
        return if (minRightX > maxLeftRight) {
            (maxLeftRight + minRightX) / 2f
        } else {
            bestCluster.map { it.mid }.average().toFloat()
        }
    }

    private fun isTwoColumnEntryRow(
        row: BaselineRow,
        rows: List<BaselineRow>,
        index: Int,
        pageGutter: Float,
        pageWidth: Float
    ): Boolean {
        if (!isTwoColumnPairMatchingGutter(row, pageGutter, pageWidth)) return false
        val left = row.cells[0]
        val right = row.cells[1]
        val hasProseCell = left.text.length >= 25 ||
            left.width >= pageWidth * 0.28f ||
            right.text.length >= 25 ||
            right.width >= pageWidth * 0.28f
        if (hasProseCell) return true

        // Allow starting a 2-column section on a short header/opening line if the next row is strong 2-col
        val nextRow = rows.getOrNull(index + 1) ?: return false
        return detectTwoColumnGutter(nextRow, pageWidth) != null
    }

    private fun isTwoColumnPairMatchingGutter(
        row: BaselineRow,
        gutter: Float,
        pageWidth: Float
    ): Boolean {
        if (row.cells.size != 2) return false
        val left = row.cells[0]
        val right = row.cells[1]
        val gap = right.x - left.right
        // Allow small gutter straddling so long/hyphens or kerning never drop a line
        return left.centerX <= gutter &&
            right.centerX > gutter &&
            left.x < pageWidth * 0.45f &&
            right.x >= pageWidth * 0.44f &&
            gap >= 8f
    }

    private fun isRowCompatibleWithTwoColumnGutter(
        row: BaselineRow,
        gutter: Float,
        pageWidth: Float
    ): Boolean {
        if (row.cells.size == 2) {
            return isTwoColumnPairMatchingGutter(row, gutter, pageWidth)
        }
        if (row.cells.size == 1) {
            val cell = row.cells[0]
            // A wide banner, centered title/footer, or single-column prose line straddling the gutter ends TWO_COLUMN
            val straddlesGutterWidely = cell.x < (gutter - 16f) && cell.right > (gutter + 16f)
            if (straddlesGutterWidely || cell.width >= pageWidth * 0.55f) {
                return false
            }
            return true
        }
        return false
    }

    /**
     * Detects if a row is a strong 2-column academic paper line:
     * - Exactly 2 cell fragments separated by a central gutter >= 16pt.
     * - Both columns have substantial sentence/paragraph text (>= 25 chars or >= 28% page width).
     */
    private fun detectTwoColumnGutter(row: BaselineRow, pageWidth: Float): Float? {
        if (row.cells.size != 2) return null
        val leftCell = row.cells[0]
        val rightCell = row.cells[1]

        val leftMax = pageWidth * 0.52f
        val rightMin = pageWidth * 0.48f
        val isLeftValid = leftCell.right <= leftMax && leftCell.x < pageWidth * 0.45f
        val isRightValid = rightCell.x >= rightMin
        val gutterWidth = rightCell.x - leftCell.right

        if (isLeftValid && isRightValid && gutterWidth >= 16f) {
            val mid = (leftCell.right + rightCell.x) / 2f
            if (mid !in (pageWidth * 0.35f)..(pageWidth * 0.65f)) return null
            val isLeftColumn = (leftCell.text.length >= 25 || leftCell.width >= (pageWidth * 0.28f))
            val isRightColumn = (rightCell.text.length >= 25 || rightCell.width >= (pageWidth * 0.28f))
            if (isLeftColumn && isRightColumn) {
                return mid
            }
        }
        return null
    }

    private fun isTabularRow(
        row: BaselineRow,
        pageWidth: Float,
        pageGutter: Float? = null,
        inTwoColumnSection: Boolean = false
    ): Boolean {
        if (row.cells.size >= 3) return true
        if (row.cells.size == 2) {
            if (detectTwoColumnGutter(row, pageWidth) != null) return false
            if (pageGutter != null && isTwoColumnPairMatchingGutter(row, pageGutter, pageWidth)) {
                val left = row.cells[0]
                val right = row.cells[1]
                val looksLikeProseColumn = inTwoColumnSection ||
                    left.text.length >= 25 ||
                    right.text.length >= 25 ||
                    left.width >= pageWidth * 0.28f ||
                    right.width >= pageWidth * 0.28f
                if (looksLikeProseColumn) return false
            }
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
        dominantBodyFontSize: Float = 11f,
        pageGutter: Float? = null,
        inTwoColumnSection: Boolean = false
    ): List<BaselineRow> {
        if (startIndex >= rows.size) return emptyList()
        val firstRow = rows[startIndex]
        if (!isTabularRow(firstRow, pageWidth, pageGutter, inTwoColumnSection)) return emptyList()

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

            // 4. Tabular evaluation with strict paragraph exclusion & table bounds enforcement
            if (isTabularRow(row, pageWidth, pageGutter, inTwoColumnSection = false)) {
                candidates.add(row)
                idx++
            } else {
                val isCloseToPrevRow = candidates.isNotEmpty() &&
                    ((row.y - candidates.last().y) <= dominantBodyFontSize * 2.8f)
                val hasNextTabularRow = (idx + 1 < rows.size) &&
                    isTabularRow(rows[idx + 1], pageWidth, pageGutter, inTwoColumnSection = false) &&
                    ((rows[idx + 1].y - row.y) <= maxAllowedGap)

                val tableMinX = if (candidates.isNotEmpty()) candidates.minOf { it.minX } else 0f
                val tableMaxX = if (candidates.isNotEmpty()) candidates.maxOf { it.maxX } else pageWidth
                val isWithinTableBounds = row.cells.isNotEmpty() &&
                    row.minX >= tableMinX - 20f &&
                    row.maxX <= tableMaxX + 20f &&
                    row.cells[0].width < pageWidth * 0.70f

                val isInternalTableElement = isCloseToPrevRow &&
                    hasNextTabularRow &&
                    isWithinTableBounds

                if (isInternalTableElement) {
                    candidates.add(row)
                    idx++
                } else {
                    break
                }
            }
        }

        val multiCellCount = candidates.count { it.cells.size >= 2 }
        if (candidates.size >= 2 && multiCellCount >= 2) {
            return candidates
        }

        return emptyList()
    }

    /**
     * Builds a structured [DocumentNode.Table] from aligned baseline rows.
     * Uses start X column anchors and dynamically expands column count if any row
     * pushes trailing cells beyond the initial anchor count.
     */
    private fun buildTableNode(tableRows: List<BaselineRow>, readingOrder: Int): DocumentNode.Table {
        val maxCols = max(2, tableRows.maxOf { it.cells.size })

        val primaryRows = tableRows.filter { it.cells.size >= max(2, maxCols - 1) }
        val referenceRows = if (primaryRows.isNotEmpty()) primaryRows else tableRows.filter { it.cells.size >= 2 }

        val allStartX = referenceRows.flatMap { r -> r.cells.map { it.x } }.sorted()

        val bestRow = tableRows.maxByOrNull { it.cells.size }
        val baseAnchors = if (bestRow != null && bestRow.cells.size >= 2) {
            bestRow.cells.map { it.x }.sorted()
        } else emptyList()

        val columnClusters = mutableListOf<MutableList<Float>>()
        for (a in baseAnchors) {
            columnClusters.add(mutableListOf(a))
        }

        val clusterTolerance = max(12f, (300f / maxCols) * 0.20f)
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

        val anchors = columnClusters.map { it.average().toFloat() }.sorted()
        var effectiveNumCols = max(maxCols, anchors.size)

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

        fun determineCellAlignment(cell: CellItem, col: Int): TextAlignment {
            val colStart = anchors.getOrNull(col) ?: cell.x
            val colEnd = if (col + 1 < anchors.size) anchors[col + 1] else (colStart + max(cell.width + 25f, 80f))
            val colW = max(30f, colEnd - colStart)
            val rightMargin = colEnd - cell.right
            val leftMargin = cell.x - colStart
            return when {
                rightMargin < 12f && leftMargin > 16f -> TextAlignment.RIGHT
                abs((cell.x + cell.right) / 2f - (colStart + colEnd) / 2f) < 14f && cell.width < colW * 0.75f -> TextAlignment.CENTER
                else -> TextAlignment.LEFT
            }
        }

        val assembledRows = mutableListOf<MutableList<TableCell>>()
        var lastRowY = 0f
        var lastRowHeight = 12f

        for ((rowIndex, row) in tableRows.withIndex()) {
            val isHeaderRow = (rowIndex == 0 && row.cells.any { it.isBold })

            // Assign cells to monotonically increasing column slots, expanding column count if needed
            val cellColMapping = LinkedHashMap<Int, CellItem>(row.cells.size)
            var minCol = 0
            for (cell in row.cells) {
                var col = findColumnIndex(cell).coerceAtLeast(0)
                if (col < minCol) {
                    col = minCol
                }
                cellColMapping[col] = cell
                minCol = col + 1
                if (col + 1 > effectiveNumCols) {
                    effectiveNumCols = col + 1
                }
            }

            val isCloseToLast = assembledRows.isNotEmpty() && !isHeaderRow &&
                ((row.y - lastRowY) <= max(lastRowHeight, 14f) * 2.2f)

            val prevRow = assembledRows.lastOrNull()
            val hasMatchingColumns = prevRow != null && cellColMapping.any { (col, _) ->
                col < prevRow.size && prevRow[col].text.isNotBlank()
            }

            val firstCellText = row.cells.firstOrNull()?.text?.trim().orEmpty()
            val startsWithNewItemCode = Regex("^(\\d+|[A-Z])([.)]|-\\d+)\\s*.*").matches(firstCellText)
            val isWideSpanSubheader = row.cells.size == 1 &&
                (row.cells[0].isBold && (row.cells[0].width > 120f || row.y - lastRowY > max(lastRowHeight, 14f) * 1.5f))

            val isContinuation = isCloseToLast &&
                hasMatchingColumns &&
                !startsWithNewItemCode &&
                !isWideSpanSubheader &&
                run {
                    val startsWithContinuationChar = firstCellText.isNotEmpty() &&
                        (firstCellText.first().isLowerCase() || firstCellText.startsWith("(") || firstCellText.startsWith("-") || firstCellText.startsWith("/"))
                    startsWithContinuationChar && (cellColMapping.size < effectiveNumCols)
                }

            if (isContinuation) {
                val prevRowCells = assembledRows.last()
                while (prevRowCells.size < effectiveNumCols) {
                    prevRowCells.add(TableCell(text = "", isHeader = prevRowCells.any { it.isHeader }, alignment = TextAlignment.LEFT))
                }
                for ((col, cellItem) in cellColMapping) {
                    if (col < prevRowCells.size) {
                        val existing = prevRowCells[col]
                        val combined = if (existing.text.isEmpty()) cellItem.text.trim() else "${existing.text} ${cellItem.text.trim()}"
                        prevRowCells[col] = existing.copy(
                            text = combined.replace(WHITESPACE_RUN_REGEX, " ")
                        )
                    }
                }
            } else {
                val rowIsHeader = isHeaderRow || (row.cells.all { it.isBold } && rowIndex <= 1)
                val cellsList = MutableList(effectiveNumCols) {
                    TableCell(
                        text = "",
                        isHeader = rowIsHeader,
                        alignment = TextAlignment.LEFT
                    )
                }

                for ((col, cellItem) in cellColMapping) {
                    cellsList[col] = TableCell(
                        text = cellItem.text.trim().replace(WHITESPACE_RUN_REGEX, " "),
                        isHeader = rowIsHeader,
                        alignment = determineCellAlignment(cellItem, col),
                        fontSize = cellItem.fontSize,
                        isBold = cellItem.isBold,
                        isItalic = cellItem.isItalic
                    )
                }

                assembledRows.add(cellsList)
            }

            lastRowY = row.y
            lastRowHeight = row.height
        }

        // Normalize all rows to uniform column count if trailing cells expanded effectiveNumCols
        val normalizedRows = assembledRows.map { rowCells ->
            if (rowCells.size < effectiveNumCols) {
                val padded = ArrayList<TableCell>(effectiveNumCols).apply { addAll(rowCells) }
                val rowIsHeader = rowCells.any { it.isHeader }
                while (padded.size < effectiveNumCols) {
                    padded.add(
                        TableCell(
                            text = "",
                            isHeader = rowIsHeader,
                            alignment = TextAlignment.LEFT
                        )
                    )
                }
                TableRow(padded)
            } else {
                TableRow(rowCells)
            }
        }

        return DocumentNode.Table(
            readingOrder = readingOrder,
            rows = normalizedRows,
            structureEstimated = true
        )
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
                        !NUMBERED_SECTION_REGEX.matches(candidate.text.trim())
                    if (isSameHeadingStyle && (headingLines.sumOf { it.text.length } + candidate.text.length) <= 120) {
                        headingLines.add(candidate)
                        nextIdx++
                    } else {
                        break
                    }
                }
                val (headingText, headingLinks) = assembleTextAndLinks(headingLines)
                val level = determineHeadingLevel(currentLine, dominantBodySize)
                val alignment = determineLineAlignment(currentLine, sortedLines)
                nodes.add(
                    DocumentNode.Heading(
                        readingOrder = order,
                        text = headingText,
                        level = level,
                        spans = extractSpans(currentLine),
                        alignment = alignment,
                        fontSize = currentLine.avgFontSize,
                        isBold = currentLine.isBold,
                        isItalic = currentLine.isItalic,
                        links = headingLinks
                    )
                )
                order++
                lineIndex = nextIdx
            } else if (isListItem(currentLine)) {
                val cleaned = cleanBulletText(currentLine.text)
                val trimmed = currentLine.text.trim()
                val prefixOffset = trimmed.indexOf(cleaned).coerceAtLeast(0)
                val itemLinks = extractLineLinks(currentLine, trimmed).mapNotNull { link ->
                    val newStart = (link.start - prefixOffset).coerceIn(0, cleaned.length)
                    val newEnd = (link.end - prefixOffset).coerceIn(0, cleaned.length)
                    if (newEnd > newStart) InlineLink(newStart, newEnd, link.url) else null
                }
                nodes.add(
                    DocumentNode.ListItem(
                        readingOrder = order,
                        text = cleaned,
                        isOrdered = trimmed.firstOrNull()?.isDigit() == true,
                        level = 0,
                        spans = extractSpans(currentLine),
                        alignment = TextAlignment.LEFT,
                        fontSize = currentLine.avgFontSize,
                        links = itemLinks
                    )
                )
                order++
                lineIndex++
            } else {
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

                val (fullText, paragraphLinks) = assembleTextAndLinks(paragraphLines)
                val alignment = determineParagraphAlignment(paragraphLines, sortedLines)
                val avgFontSize = paragraphLines.map { it.avgFontSize }.average().toFloat()
                val isBold = paragraphLines.all { it.isBold }
                val isItalic = paragraphLines.all { it.isItalic }
                nodes.add(
                    DocumentNode.Paragraph(
                        readingOrder = order,
                        text = fullText,
                        spans = extractSpansForParagraph(paragraphLines),
                        alignment = alignment,
                        fontSize = avgFontSize,
                        isBold = isBold,
                        isItalic = isItalic,
                        links = paragraphLinks
                    )
                )
                order++
                lineIndex = nextIndex
            }
        }

        return nodes
    }

    private fun determineParagraphAlignment(pLines: List<TextLine>, allLines: List<TextLine>): TextAlignment {
        if (pLines.isEmpty()) return TextAlignment.LEFT
        val minX = allLines.minOfOrNull { it.x } ?: 50f
        val maxX = allLines.maxOfOrNull { it.x + it.width } ?: 550f
        val columnWidth = maxX - minX
        if (columnWidth <= 0f) return TextAlignment.LEFT

        val blockCenter = (minX + maxX) / 2f
        val areAllCentered = pLines.all { line ->
            val lineCenter = line.x + (line.width / 2f)
            abs(lineCenter - blockCenter) <= 18f && (line.width < columnWidth * 0.88f)
        }
        if (areAllCentered) return TextAlignment.CENTER

        val areAllRight = pLines.all { line ->
            abs((line.x + line.width) - maxX) <= 15f && (line.x > minX + 25f)
        }
        if (areAllRight) return TextAlignment.RIGHT

        if (pLines.size >= 2) {
            val nonLastLines = pLines.dropLast(1)
            val areNonLastFullWidth = nonLastLines.all { line ->
                abs(line.x - minX) <= 12f && abs((line.x + line.width) - maxX) <= 14f
            }
            if (areNonLastFullWidth) return TextAlignment.JUSTIFY
        }

        return TextAlignment.LEFT
    }

    private fun determineLineAlignment(line: TextLine, allLines: List<TextLine>): TextAlignment {
        val minX = allLines.minOfOrNull { it.x } ?: 50f
        val maxX = allLines.maxOfOrNull { it.x + it.width } ?: 550f
        val columnWidth = maxX - minX
        if (columnWidth <= 0f) return TextAlignment.LEFT

        val blockCenter = (minX + maxX) / 2f
        val lineCenter = line.x + (line.width / 2f)
        if (abs(lineCenter - blockCenter) <= 18f && line.width < columnWidth * 0.88f) {
            return TextAlignment.CENTER
        }
        if (abs((line.x + line.width) - maxX) <= 15f && line.x > minX + 25f) {
            return TextAlignment.RIGHT
        }
        return TextAlignment.LEFT
    }

    private fun extractSpansForParagraph(lines: List<TextLine>): List<InlineSpan> {
        val spans = mutableListOf<InlineSpan>()
        var offset = 0
        for (line in lines) {
            val textLen = line.text.trim().length
            if (line.isBold) {
                spans.add(InlineSpan(start = offset, end = offset + textLen, type = SpanType.BOLD))
            }
            if (line.isItalic) {
                spans.add(InlineSpan(start = offset, end = offset + textLen, type = SpanType.ITALIC))
            }
            offset += textLen + 1
        }
        return spans
    }

    private fun assembleTextAndLinks(lines: List<TextLine>): Pair<String, List<InlineLink>> {
        val sb = StringBuilder()
        val rawLinks = mutableListOf<InlineLink>()

        for (line in lines) {
            val trimmed = line.text.trim().replace(WHITESPACE_RUN_REGEX, " ")
            if (trimmed.isEmpty()) continue
            val lineStartOffset = if (sb.isEmpty()) {
                0
            } else if (sb.endsWith("-") && !sb.endsWith(" -") && trimmed.firstOrNull()?.isLowerCase() == true) {
                sb.deleteCharAt(sb.length - 1)
                sb.length
            } else {
                sb.append(' ')
                sb.length
            }
            sb.append(trimmed)

            for (link in extractLineLinks(line, trimmed)) {
                val absStart = (lineStartOffset + link.start).coerceIn(0, sb.length)
                val absEnd = (lineStartOffset + link.end).coerceIn(0, sb.length)
                if (absEnd > absStart) {
                    val last = rawLinks.lastOrNull()
                    if (last != null && last.url == link.url && absStart <= last.end + 1) {
                        rawLinks[rawLinks.lastIndex] = last.copy(end = absEnd)
                    } else {
                        rawLinks.add(InlineLink(absStart, absEnd, link.url))
                    }
                }
            }
        }

        val finalText = sb.toString().trim()
        return finalText to rawLinks
    }

    private fun extractLineLinks(line: TextLine, normalizedLineText: String): List<InlineLink> {
        if (line.words.isEmpty() || line.words.none { it.linkUrl != null }) return emptyList()

        val links = mutableListOf<InlineLink>()
        var searchCursor = 0
        for (word in line.words) {
            val wordText = word.text.trim()
            if (wordText.isEmpty()) continue
            val idx = normalizedLineText.indexOf(wordText, startIndex = searchCursor)
            if (idx < 0) continue
            val wordEnd = idx + wordText.length
            searchCursor = wordEnd

            val url = word.linkUrl ?: continue
            val prev = links.lastOrNull()
            if (prev != null && prev.url == url && idx <= prev.end + 1) {
                links[links.lastIndex] = prev.copy(end = wordEnd)
            } else {
                links.add(InlineLink(start = idx, end = wordEnd, url = url))
            }
        }
        return links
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
        val sentenceBreaks = text.split(SENTENCE_BREAK_REGEX)
        if (sentenceBreaks.size > 2) return false

        val isPrecededByBreak = prevLine == null || (line.y - prevLine.bottom) >= (line.height * 0.7f)
        val isFollowedByBreak = nextLine == null || (nextLine.y - line.bottom) >= (line.height * 0.7f)

        // Numbered academic section headings (e.g. "1. Executive Summary", "2.1 Benchmarks")
        // Plain body lines like "100 Main Street" or "2025 Revenue" are NOT matched here unless
        // they have elevated font size or bold styling.
        val isNumberedSection = NUMBERED_SECTION_REGEX.matches(text)
        if (isNumberedSection) {
            val isProminent = line.isBold || line.avgFontSize > (dominantBodySize * 1.08f)
            val isShortIsolatedTitle = text.length <= 60 &&
                !text.endsWith(".") &&
                !text.endsWith(",") &&
                isPrecededByBreak &&
                isFollowedByBreak
            if (isProminent || isShortIsolatedTitle) {
                return true
            }
        }

        // Un-dotted short 1..2 digit section headings (e.g. "1 Introduction") require prominence
        if (UN_DOTTED_SHORT_SECTION_REGEX.matches(text) &&
            (line.isBold || line.avgFontSize > (dominantBodySize * 1.08f))
        ) {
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
            if (text.endsWith(",") || text.endsWith(";") || text.endsWith("...") || text.endsWith("-")) {
                return false
            }

            if (isCommonSectionTitle(text)) return true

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
        return clean in COMMON_SECTION_TITLES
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
        if (ORDERED_LIST_ITEM_REGEX.matches(trimmed)) {
            val isCapitalizedSectionTitle = NUMBERED_SECTION_REGEX.matches(trimmed)
            if (isCapitalizedSectionTitle && (line.isBold || line.avgFontSize >= 13f)) {
                return false
            }
            return true
        }
        return false
    }

    private fun isBulletListItem(line: TextLine): Boolean {
        val trimmed = line.text.trim()
        if (!BULLET_PREFIX_WITH_SPACE_REGEX.matches(trimmed)) return false
        // Never treat negative numbers ("-12.5%", "-42", "-3.1B") or numeric ranges ("-5 to +5", "- 5 to +5") as bullets
        if (NEGATIVE_NUMBER_OR_RANGE_REGEX.containsMatchIn(trimmed)) return false
        return true
    }

    private fun cleanBulletText(text: String): String {
        val trimmed = text.trim()
        if (!NEGATIVE_NUMBER_OR_RANGE_REGEX.containsMatchIn(trimmed)) {
            val bulletMatch = BULLET_STRIP_REGEX.find(trimmed)
            if (bulletMatch != null) {
                return trimmed.substring(bulletMatch.range.last + 1).trim()
            }
        }
        val numberedMatch = ORDERED_NUMBER_STRIP_REGEX.find(trimmed)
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

    private companion object {
        private val WHITESPACE_RUN_REGEX = Regex("\\s+")
        private val SENTENCE_BREAK_REGEX = Regex("\\.\\s+")
        private val NUMBERED_SECTION_REGEX = Regex("^(\\d{1,2}(?:\\.\\d+)+|\\d{1,2}\\.)\\s+[A-Z].*")
        private val UN_DOTTED_SHORT_SECTION_REGEX = Regex("^\\d{1,2}\\s+[A-Z][a-zA-Z]{2,}.*")
        private val ORDERED_LIST_ITEM_REGEX = Regex("^\\d+[.)]\\s+.*")
        private val ORDERED_NUMBER_STRIP_REGEX = Regex("^\\d+[.)]\\s+")
        private val BULLET_PREFIX_WITH_SPACE_REGEX = Regex("^[•\\-*–—][\\s\\u00A0]+\\S.*")
        private val BULLET_STRIP_REGEX = Regex("^[•\\-*–—][\\s\\u00A0]+")
        private val NEGATIVE_NUMBER_OR_RANGE_REGEX = Regex("^[-–—]\\s*[\\d$€£¥(]")

        private val COMMON_SECTION_TITLES = setOf(
            "abstract", "introduction", "background", "methodology", "methods",
            "results", "discussion", "conclusion", "conclusions", "references",
            "acknowledgments", "executive summary", "overview", "financial statement",
            "balance sheet", "income statement", "cash flow", "notes to financial statements",
            "audit report", "key takeaways", "table of contents", "appendix"
        )
    }
}
