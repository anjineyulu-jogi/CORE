package com.core.parser.text

import com.core.model.DocumentNode
import com.core.parser.api.DocumentParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Robust Plain Text (.txt, .log, .csv, .tsv) document parser.
 * Extracts paragraphs, headings (markdown or ALL-CAPS convention), bulleted/numbered lists,
 * and inserts periodic page breaks for seamless accessibility navigation.
 */
class TxtDocumentParser : DocumentParser {
    override val engineName: String = "TXT_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "text/plain"
    )

    override fun canParse(mimeType: String): Boolean {
        val lower = mimeType.lowercase()
        return supportedMimeTypes.any { lower.contains(it) } ||
            lower.endsWith(".txt") ||
            lower.endsWith(".log")
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        val reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8))
        val nodes = mutableListOf<DocumentNode>()
        var readingOrder = 0
        var pageNumber = 1
        var linesInCurrentPage = 0
        val linesPerPage = 45

        // Initial page break for page 1
        nodes.add(DocumentNode.PageBreak(pageNumber = 1, totalPages = 1, readingOrder = readingOrder++))

        val currentParagraphLines = mutableListOf<String>()

        fun flushParagraph() {
            if (currentParagraphLines.isNotEmpty()) {
                val fullText = currentParagraphLines.joinToString(" ").trim()
                if (fullText.isNotBlank()) {
                    val isMarkdownH1 = fullText.startsWith("# ")
                    val isMarkdownH2 = fullText.startsWith("## ")
                    val isMarkdownH3 = fullText.startsWith("### ")
                    val isAllUpper = fullText.length in 3..60 && fullText.all { it.isUpperCase() || !it.isLetter() }

                    if (isMarkdownH1 || isMarkdownH2 || isMarkdownH3 || isAllUpper) {
                        val level = when {
                            isMarkdownH1 -> 1
                            isMarkdownH2 -> 2
                            isMarkdownH3 -> 3
                            else -> 1
                        }
                        val cleanText = fullText.removePrefix("### ").removePrefix("## ").removePrefix("# ").trim()
                        nodes.add(DocumentNode.Heading(level = level, text = cleanText, readingOrder = readingOrder++))
                    } else if (fullText.startsWith("- ") || fullText.startsWith("* ") || fullText.startsWith("• ")) {
                        val cleanText = fullText.substring(2).trim()
                        nodes.add(DocumentNode.ListItem(text = cleanText, level = 0, isOrdered = false, itemIndex = 1, readingOrder = readingOrder++))
                    } else if (Regex("^\\d+\\.\\s+.*").matches(fullText)) {
                        val dotIdx = fullText.indexOf('.')
                        val itemIdx = fullText.substring(0, dotIdx).toIntOrNull() ?: 1
                        val cleanText = fullText.substring(dotIdx + 1).trim()
                        nodes.add(DocumentNode.ListItem(text = cleanText, level = 0, isOrdered = true, itemIndex = itemIdx, readingOrder = readingOrder++))
                    } else {
                        nodes.add(DocumentNode.Paragraph(text = fullText, readingOrder = readingOrder++))
                    }
                    linesInCurrentPage += currentParagraphLines.size
                    if (linesInCurrentPage >= linesPerPage) {
                        pageNumber++
                        nodes.add(DocumentNode.PageBreak(pageNumber = pageNumber, totalPages = pageNumber, readingOrder = readingOrder++))
                        linesInCurrentPage = 0
                    }
                }
                currentParagraphLines.clear()
            }
        }

        var line = reader.readLine()
        while (line != null) {
            currentCoroutineContext().ensureActive()
            val trimmed = line.trim()
            if (trimmed.isBlank()) {
                flushParagraph()
            } else {
                val isMarkdownH = trimmed.startsWith("# ") || trimmed.startsWith("## ") || trimmed.startsWith("### ")
                val isAllUpper = trimmed.length in 3..60 && trimmed.all { it.isUpperCase() || !it.isLetter() }
                val isList = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") || Regex("^\\d+\\.\\s+.*").matches(trimmed)

                if (isMarkdownH || isAllUpper || isList) {
                    flushParagraph()
                    currentParagraphLines.add(trimmed)
                    flushParagraph()
                } else {
                    currentParagraphLines.add(trimmed)
                }
            }
            line = reader.readLine()
        }
        flushParagraph()

        val totalPagesCalculated = pageNumber.coerceAtLeast(1)
        nodes.map { node ->
            if (node is DocumentNode.PageBreak) {
                node.copy(totalPages = totalPagesCalculated)
            } else {
                node
            }
        }
    }
}
