package com.core.viewer.ocr

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import kotlin.math.max

/**
 * Turns recognized scan lines into the same document nodes the reader already speaks.
 * Column structure is estimated from word positions, so tables are marked as estimated.
 * Words that share a column stay in one cell. A wide gap becomes a table only when
 * another row uses the same columns.
 */
object OcrLayout {
    data class Word(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    data class Line(val words: List<Word>) {
        val text: String get() = words.joinToString(" ") { it.text }.trim()
        val top: Int get() = words.minOfOrNull { it.top } ?: 0
        val bottom: Int get() = words.maxOfOrNull { it.bottom } ?: 0
        val height: Int get() = (bottom - top).coerceAtLeast(1)
    }

    data class Block(val lines: List<Line>)

    data class Page(
        val pageNumber: Int,
        val blocks: List<Block>,
        val imageJpeg: ByteArray? = null,
        val imageUri: String? = null
    )

    fun build(pages: List<Page>): List<DocumentNode> {
        if (pages.isEmpty()) return emptyList()
        val total = pages.size
        val nodes = mutableListOf<DocumentNode>()
        var order = 0
        pages.forEach { page ->
            nodes += DocumentNode.PageBreak(
                readingOrder = order++,
                pageNumber = page.pageNumber,
                totalPages = total
            )
            val hasUri = !page.imageUri.isNullOrBlank()
            val hasBytes = page.imageJpeg != null && page.imageJpeg.isNotEmpty()
            if (hasUri || hasBytes) {
                nodes += DocumentNode.Image(
                    readingOrder = order++,
                    contentDescription = "Scanned page ${page.pageNumber}",
                    imageUri = page.imageUri?.takeIf { it.isNotBlank() },
                    imageBytes = if (hasUri) null else page.imageJpeg
                )
            }
            val rows = rowsFrom(page)
            val median = rows.map { it.height }.sorted().let { heights ->
                if (heights.isEmpty()) 1 else heights[heights.size / 2]
            }
            var index = 0
            while (index < rows.size) {
                val table = tableSpan(rows, index)
                if (table != null) {
                    nodes += tableFrom(table, order)
                    order++
                    index += table.size
                } else {
                    val prose = mutableListOf<Line>()
                    while (index < rows.size && tableSpan(rows, index) == null) {
                        prose += rows[index]
                        index++
                    }
                    order = appendProse(prose, median, nodes, order)
                }
            }
        }
        return nodes
    }

    private fun appendProse(
        lines: List<Line>,
        medianHeight: Int,
        nodes: MutableList<DocumentNode>,
        startOrder: Int
    ): Int {
        var order = startOrder
        val buffer = mutableListOf<Line>()
        fun flush() {
            val text = buffer.joinToString(" ") { it.text }.trim()
            buffer.clear()
            if (text.isNotEmpty()) {
                nodes += DocumentNode.Paragraph(readingOrder = order++, text = text)
            }
        }
        lines.forEach { line ->
            val text = line.text
            when {
                text.isBlank() -> flush()
                isLink(text) -> {
                    flush()
                    nodes += DocumentNode.Link(
                        readingOrder = order++,
                        text = normalizeUrl(text),
                        url = normalizeUrl(text)
                    )
                }
                isListItem(text) -> {
                    flush()
                    val ordered = text.first().isDigit()
                    val body = text.replace(LIST_PREFIX, "").trim()
                    nodes += DocumentNode.ListItem(
                        readingOrder = order++,
                        text = body.ifBlank { text },
                        isOrdered = ordered,
                        itemIndex = if (ordered) text.takeWhile { it.isDigit() }.toIntOrNull() ?: 1 else 1
                    )
                }
                buffer.isEmpty() && isHeading(line, medianHeight) -> {
                    val level = if (line.height >= (medianHeight * 1.7f)) 1 else 2
                    nodes += DocumentNode.Heading(
                        readingOrder = order++,
                        text = text,
                        level = level
                    )
                }
                else -> buffer += line
            }
        }
        flush()
        return order
    }

    private fun rowsFrom(page: Page): List<Line> {
        val words = page.blocks
            .flatMap { it.lines }
            .flatMap { it.words }
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy({ (it.top + it.bottom) / 2 }, { it.left }))
        if (words.isEmpty()) return emptyList()
        val heights = words.map { (it.bottom - it.top).coerceAtLeast(1) }.sorted()
        val median = heights[heights.size / 2]
        val grouped = mutableListOf<MutableList<Word>>()
        words.forEach { word ->
            val center = (word.top + word.bottom) / 2
            val current = grouped.lastOrNull()
            val currentCenter = current?.let { row ->
                (row.minOf { it.top } + row.maxOf { it.bottom }) / 2
            }
            if (current != null && currentCenter != null &&
                kotlin.math.abs(center - currentCenter) <= (median * 0.65f).toInt().coerceAtLeast(4)
            ) {
                current += word
            } else {
                grouped += mutableListOf(word)
            }
        }
        return grouped.map { Line(it.sortedBy { word -> word.left }) }
    }

    private data class Cell(val text: String, val left: Int)

    /**
     * Rows that share a column count and column x positions. Null when this
     * stretch is prose, including a sentence, list, or link with a wide gap.
     */
    private fun tableSpan(rows: List<Line>, start: Int): List<List<Cell>>? {
        if (start >= rows.size || isProseRow(rows[start])) return null
        val firstCells = splitCells(rows[start])
        if (firstCells.size < 2) return null
        val tolerance = (rows[start].height * 3).coerceAtLeast(24)
        val expectedAnchors = firstCells.map { it.left }.toMutableList()
        var end = start + 1
        while (end < rows.size && !isProseRow(rows[end])) {
            val row = rows[end]
            val cells = splitCells(row)
            if (!rowMatchesTableColumns(row, cells, expectedAnchors, tolerance)) break
            end++
        }
        if (end - start < 2) return null
        return sharedColumns(rows.subList(start, end), tolerance)
    }

    private fun rowMatchesTableColumns(
        row: Line,
        cells: List<Cell>,
        expectedAnchors: MutableList<Int>,
        tolerance: Int
    ): Boolean {
        if (cells.isEmpty()) return false
        if (cells.size == 1) {
            val cellLeft = cells[0].left
            val matchedCol = expectedAnchors.indexOfFirst { kotlin.math.abs(cellLeft - it) <= tolerance }
            if (matchedCol == -1) return false
            val nextColAnchor = expectedAnchors.getOrNull(matchedCol + 1)
            val rowRight = row.words.lastOrNull()?.right ?: cellLeft
            // Reject full-width prose sentences that start at col 0 and cross into col 1.
            return nextColAnchor == null || rowRight < nextColAnchor - (tolerance / 2)
        }
        var anchorCursor = 0
        var matchedCount = 0
        val unmatchedLefts = mutableListOf<Int>()
        for (cell in cells) {
            var matchedIndex = -1
            for (i in anchorCursor until expectedAnchors.size) {
                if (kotlin.math.abs(cell.left - expectedAnchors[i]) <= tolerance) {
                    matchedIndex = i
                    break
                }
            }
            if (matchedIndex != -1) {
                matchedCount++
                anchorCursor = matchedIndex + 1
            } else {
                unmatchedLefts.add(cell.left)
            }
        }
        if (matchedCount < 2) return false
        if (unmatchedLefts.isEmpty()) return true
        // Allow adding a newly discovered column anchor only when every existing anchor was matched.
        if (matchedCount == expectedAnchors.size) {
            expectedAnchors.addAll(unmatchedLefts)
            expectedAnchors.sort()
            return true
        }
        return false
    }

    private fun sharedColumns(rows: List<Line>, tolerance: Int): List<List<Cell>>? {
        val preliminary = rows.map { splitCells(it) }
        val hits = preliminary.flatMapIndexed { row, cells ->
            cells.map { cell -> row to cell.left }
        }
        val clusters = clusterHits(hits, tolerance)
        val multiRowAnchors = clusters
            .filter { cluster -> cluster.map { it.first }.distinct().size >= 2 }
            .map { cluster -> cluster.map { it.second }.average().toInt() }
        if (multiRowAnchors.size < 2) return null
        val singleRowExtraAnchors = clusters
            .filter { cluster -> cluster.map { it.first }.distinct().size == 1 }
            .map { cluster -> cluster.map { it.second }.average().toInt() }
            .filter { candidate -> multiRowAnchors.none { kotlin.math.abs(it - candidate) <= tolerance } }
        val stableAnchors = (multiRowAnchors + singleRowExtraAnchors).sorted()
        val joined = rows.map { line -> assignColumns(line.words, stableAnchors, tolerance) }
        val first = joined.first().map { it.left }
        if (first.size < 2) return null
        var count = 1
        while (count < joined.size && joined[count].map { it.left } == first) {
            val nonEmptyNext = joined[count].filter { it.text.isNotBlank() }
            val nextIsPhrase = nonEmptyNext.isNotEmpty() && nonEmptyNext.all { ' ' in it.text }
            val tableAlreadyHasAShortCell = joined.take(count).any { row ->
                row.any { it.text.isNotBlank() && ' ' !in it.text }
            }
            if (nextIsPhrase && tableAlreadyHasAShortCell) break
            count++
        }
        if (count < 2) return null
        val span = joined.take(count)
        val everyCellIsAPhrase = span.all { row ->
            val nonEmpty = row.filter { it.text.isNotBlank() }
            nonEmpty.isNotEmpty() && nonEmpty.all { ' ' in it.text }
        }
        // Two aligned phrase rows are often one sentence with a wide gap.
        // Three or more rows that share those columns are a table, even when
        // every cell contains more than one word.
        if (everyCellIsAPhrase && span.size < 3) return null
        return span
    }

    private fun splitCells(line: Line): List<Cell> {
        val words = line.words
        if (words.isEmpty()) return emptyList()
        val charWidth = words.map { word ->
            (word.right - word.left).toDouble() / word.text.length.coerceAtLeast(1)
        }.average().let { if (it.isFinite()) it else 8.0 }
        val gaps = (1 until words.size).map { index -> words[index].left - words[index - 1].right }
        // Large print often leaves a column gutter under three character widths.
        // Split only on a gap that is clearly wider than this line's usual word spacing.
        val columnGap = columnBreakThreshold(gaps, charWidth)
        val groups = mutableListOf<MutableList<Word>>()
        var current = mutableListOf(words.first())
        for (index in 1 until words.size) {
            val gap = words[index].left - words[index - 1].right
            if (gap >= columnGap) {
                groups += current
                current = mutableListOf(words[index])
            } else {
                current += words[index]
            }
        }
        groups += current
        return groups.map { group ->
            Cell(text = group.joinToString(" ") { it.text }, left = group.first().left)
        }
    }

    private fun columnBreakThreshold(gaps: List<Int>, charWidth: Double): Double {
        if (gaps.isEmpty()) return Double.POSITIVE_INFINITY
        val minGutter = max(charWidth * 2.5, 24.0)
        if (gaps.size == 1) {
            val threshold = max(charWidth * 1.5, 24.0)
            return if (gaps.first().toDouble() >= threshold) threshold else Double.POSITIVE_INFINITY
        }
        val sorted = gaps.sorted()
        val lower = sorted.take((sorted.size + 1) / 2)
        val typical = lower[lower.size / 2].toDouble().coerceAtLeast(1.0)
        if (typical >= minGutter) {
            return minGutter
        }
        val threshold = max(typical * 1.75, typical + charWidth * 0.5)
        if (sorted.last().toDouble() < threshold) return Double.POSITIVE_INFINITY
        return threshold
    }

    private fun clusterHits(hits: List<Pair<Int, Int>>, tolerance: Int): List<List<Pair<Int, Int>>> {
        val clusters = mutableListOf<MutableList<Pair<Int, Int>>>()
        hits.sortedBy { it.second }.forEach { hit ->
            val cluster = clusters.lastOrNull()
            val mean = cluster?.map { it.second }?.average()
            if (cluster != null && mean != null && kotlin.math.abs(hit.second - mean) <= tolerance) {
                cluster += hit
            } else {
                clusters += mutableListOf(hit)
            }
        }
        return clusters
    }

    private fun assignColumns(words: List<Word>, anchors: List<Int>, tolerance: Int): List<Cell> {
        val slack = (tolerance / 3).coerceAtLeast(8)
        val buckets = anchors.associateWith { mutableListOf<Word>() }
        words.forEach { word ->
            val anchor = anchors.lastOrNull { it <= word.left + slack } ?: anchors.first()
            buckets.getValue(anchor) += word
        }
        return anchors.map { anchor ->
            val group = buckets.getValue(anchor)
            Cell(
                text = if (group.isEmpty()) "" else group.joinToString(" ") { it.text },
                left = anchor
            )
        }
    }

    private fun isProseRow(line: Line): Boolean =
        line.text.isBlank() || isLink(line.text) || isListItem(line.text)

    private fun tableFrom(rows: List<List<Cell>>, order: Int): DocumentNode.Table {
        return DocumentNode.Table(
            readingOrder = order,
            rows = rows.mapIndexed { index, cells ->
                TableRow(cells = cells.map { TableCell(text = it.text, isHeader = index == 0) })
            },
            caption = "Estimated from the scan",
            structureEstimated = true
        )
    }

    private fun isHeading(line: Line, medianHeight: Int): Boolean {
        val text = line.text
        if (text.length !in 2..80) return false
        if (line.words.size > 8) return false
        if (isLink(text) || isListItem(text)) return false
        return line.height >= max(medianHeight * 1.35f, medianHeight + 6f)
    }

    private fun isLink(text: String): Boolean = URL.containsMatchIn(text)

    private fun isListItem(text: String): Boolean = LIST_PREFIX.containsMatchIn(text)

    private fun normalizeUrl(text: String): String {
        val match = URL.find(text)?.value?.trimEnd('.', ',', ';') ?: text
        val repaired = when {
            match.startsWith("htps://", ignoreCase = true) -> "https://" + match.substring(7)
            match.startsWith("ttps://", ignoreCase = true) -> "https://" + match.substring(7)
            match.startsWith("www.", ignoreCase = true) -> "https://$match"
            else -> match
        }
        return repaired.replace(Regex("(?i)^(https?:)/([^/])"), "$1/$2")
    }

    private val URL = Regex("""(?i)\b(?:htps://|ttps://|https?://|www\.)\S+""")
    private val LIST_PREFIX = Regex("""^(?:\d{1,3}[.)]|[-•*])\s+""")
}
