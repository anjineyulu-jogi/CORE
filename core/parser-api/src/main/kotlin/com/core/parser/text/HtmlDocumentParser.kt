package com.core.parser.text

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.api.DocumentParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Robust HTML / XHTML document parser.
 * Extracts headings (h1..h6), paragraphs, list items (li), tables (table/tr/td/th),
 * horizontal page separators (hr), and handles basic HTML entity decoding.
 */
class HtmlDocumentParser : DocumentParser {
    override val engineName: String = "HTML_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "text/html",
        "application/xhtml+xml"
    )

    override fun canParse(mimeType: String): Boolean {
        val lower = mimeType.lowercase()
        return supportedMimeTypes.any { lower.contains(it) } ||
            lower.endsWith(".html") ||
            lower.endsWith(".htm") ||
            lower.endsWith(".xhtml")
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        val htmlContent = inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        val nodes = mutableListOf<DocumentNode>()
        var readingOrder = 0
        var pageNumber = 1

        nodes.add(DocumentNode.PageBreak(pageNumber = 1, totalPages = 1, readingOrder = readingOrder++))

        // Strip scripts, styles, head
        val cleanedHtml = htmlContent
            .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<head[\\s\\S]*?</head>", RegexOption.IGNORE_CASE), "")

        // Regex for block-level elements: h1..h6, p, li, table, hr
        val blockRegex = Regex("<(h[1-6]|p|li|table|hr)[^>]*>([\\s\\S]*?)</\\1>|<hr[^>]*>", RegexOption.IGNORE_CASE)

        blockRegex.findAll(cleanedHtml).forEach { match ->
            val tag = (match.groups[1]?.value ?: "hr").lowercase()
            val innerHtml = match.groups[2]?.value ?: ""
            val plainText = stripHtmlTags(innerHtml).trim()

            when {
                tag.matches(Regex("^h[1-6]$")) -> {
                    val level = tag.substring(1).toIntOrNull() ?: 1
                    if (plainText.isNotBlank()) {
                        nodes.add(DocumentNode.Heading(level = level, text = plainText, readingOrder = readingOrder++))
                    }
                }
                tag == "li" -> {
                    if (plainText.isNotBlank()) {
                        nodes.add(DocumentNode.ListItem(text = plainText, level = 0, isOrdered = false, itemIndex = 1, readingOrder = readingOrder++))
                    }
                }
                tag == "p" -> {
                    if (plainText.isNotBlank()) {
                        nodes.add(DocumentNode.Paragraph(text = plainText, readingOrder = readingOrder++))
                    }
                }
                tag == "table" -> {
                    val tableNode = parseHtmlTable(innerHtml, readingOrder++)
                    if (tableNode != null) {
                        nodes.add(tableNode)
                    }
                }
                tag == "hr" -> {
                    pageNumber++
                    nodes.add(DocumentNode.PageBreak(pageNumber = pageNumber, totalPages = pageNumber, readingOrder = readingOrder++))
                }
            }
        }

        if (nodes.none { it !is DocumentNode.PageBreak }) {
            // Fallback if no block tags found: treat entire body as plain text paragraphs
            val bodyText = stripHtmlTags(cleanedHtml).trim()
            if (bodyText.isNotBlank()) {
                bodyText.lines().map { it.trim() }.filter { it.isNotBlank() }.forEach { line ->
                    nodes.add(DocumentNode.Paragraph(text = line, readingOrder = readingOrder++))
                }
            }
        }

        val totalPagesCalculated = pageNumber.coerceAtLeast(1)
        nodes.map { node ->
            if (node is DocumentNode.PageBreak) {
                node.copy(totalPages = totalPagesCalculated)
            } else {
                node
            }
        }
    }

    private fun stripHtmlTags(html: String): String {
        return html
            .replace(Regex("<[^>]*>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
    }

    private fun parseHtmlTable(tableHtml: String, readingOrder: Int): DocumentNode.Table? {
        val rowRegex = Regex("<tr[^>]*>([\\s\\S]*?)</tr>", RegexOption.IGNORE_CASE)
        val cellRegex = Regex("<(td|th)[^>]*>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE)

        val rows = mutableListOf<TableRow>()
        var rowIdx = 0

        rowRegex.findAll(tableHtml).forEach { rMatch ->
            val rContent = rMatch.groups[1]?.value ?: ""
            val cells = mutableListOf<TableCell>()
            var colIdx = 0

            cellRegex.findAll(rContent).forEach { cMatch ->
                val tag = cMatch.groups[1]?.value?.lowercase() ?: "td"
                val cContent = stripHtmlTags(cMatch.groups[2]?.value ?: "").trim()
                cells.add(
                    TableCell(
                        text = cContent,
                        isHeader = tag == "th"
                    )
                )
            }
            if (cells.isNotEmpty()) {
                rows.add(TableRow(cells = cells))
                rowIdx++
            }
        }

        val marked = rows.toMutableList()
        if (marked.none { row -> row.cells.any { it.isHeader } } && marked.isNotEmpty()) {
            marked[0] = TableRow(marked[0].cells.map { it.copy(isHeader = true, isBold = true) })
        }

        return if (marked.isNotEmpty()) DocumentNode.Table(rows = marked, readingOrder = readingOrder) else null
    }
}
