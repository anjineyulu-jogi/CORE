package com.core.viewer.ocr

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import kotlin.math.max

/**
 * Turns recognized scan lines into the same document nodes the reader already speaks.
 * Column structure is estimated from word positions, so tables are marked as estimated.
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
        val imageJpeg: ByteArray? = null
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
            if (page.imageJpeg != null && page.imageJpeg.isNotEmpty()) {
                nodes += DocumentNode.Image(
                    readingOrder = order++,
                    contentDescription = "Scanned page ${page.pageNumber}",
                    imageBytes = page.imageJpeg
                )
            }
            val rows = rowsFrom(page)
            val median = rows.map { it.height }.sorted().let { heights ->
                if (heights.isEmpty()) 1 else heights[heights.size / 2]
            }
            var index = 0
            while (index < rows.size) {
                val tableCount = tableLength(rows, index)
                if (tableCount >= 2) {
                    nodes += tableFrom(rows.subList(index, index + tableCount), order)
                    order++
                    index += tableCount
                } else {
                    val prose = mutableListOf<Line>()
                    while (index < rows.size && tableLength(rows, index) < 2) {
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

    private fun tableLength(rows: List<Line>, start: Int): Int {
        if (start >= rows.size || !isTabularRow(rows[start])) return 0
        var end = start + 1
        while (end < rows.size && isTabularRow(rows[end])) end++
        val count = end - start
        if (count < 2) return 0
        val tolerance = (rows[start].height * 3).coerceAtLeast(24)
        val baseLeft = rows[start].words.first().left
        val baseNext = rows[start].words.getOrNull(1)?.left ?: return 0
        val aligned = (start until end).count { index ->
            val words = rows[index].words
            kotlin.math.abs(words.first().left - baseLeft) <= tolerance &&
                kotlin.math.abs((words.getOrNull(1)?.left ?: Int.MAX_VALUE) - baseNext) <= tolerance
        }
        return if (aligned >= 2) count else 0
    }

    private fun isTabularRow(line: Line): Boolean {
        if (line.words.size < 2) return false
        if (isLink(line.text) || isListItem(line.text)) return false
        val gap = line.words.zipWithNext { left, right -> right.left - left.right }.maxOrNull() ?: 0
        val wordWidth = line.words.map { it.right - it.left }.average()
        return gap >= max(wordWidth * 1.5, 36.0)
    }

    private fun tableFrom(rows: List<Line>, order: Int): DocumentNode.Table {
        return DocumentNode.Table(
            readingOrder = order,
            rows = rows.mapIndexed { index, line ->
                TableRow(cells = line.words.map { TableCell(text = it.text, isHeader = index == 0) })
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
