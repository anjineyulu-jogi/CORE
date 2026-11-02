package com.core.parser.spreadsheet

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * High-performance RFC 4180 compliant CSV and TSV streaming parser.
 * Supports:
 * - Comma (,), Tab (\t), Semicolon (;), and Pipe (|) delimiters.
 * - Quoted fields with embedded delimiters, escaped quotes (""), and multiline values.
 * - Rectangular rows sized to columns that contain text, keeping a blank field only when it sits between values.
 * - Content-aware numeric alignment (RIGHT for numbers/currency/percentage, LEFT for text).
 */
object CsvTsvParser {

    private val NUMERIC_REGEX = Regex("^[+-]?[\\$€£₹¥]?\\s*[0-9]+([.,][0-9]+)?\\s*[%]?$")

    fun parse(
        inputStream: InputStream,
        preferredDelimiter: Char? = null,
        startReadingOrder: Int = 0
    ): List<DocumentNode> {
        val reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8))
        val rawRows = mutableListOf<List<String>>()

        // Autodetect delimiter if not explicitly provided
        val effectiveDelimiter = preferredDelimiter ?: detectDelimiter(reader)

        val currentRow = mutableListOf<String>()
        val currentField = StringBuilder()
        var inQuotes = false

        var intChar: Int
        var prevChar = 0.toChar()

        while (reader.read().also { intChar = it } != -1) {
            val ch = intChar.toChar()

            if (ch == '"') {
                if (inQuotes) {
                    // Check if next char is another quote (escaped "")
                    reader.mark(1)
                    val nextCharInt = reader.read()
                    if (nextCharInt != -1 && nextCharInt.toChar() == '"') {
                        currentField.append('"')
                    } else {
                        reader.reset()
                        inQuotes = false
                    }
                } else {
                    inQuotes = true
                }
            } else if (!inQuotes && ch == effectiveDelimiter) {
                currentRow.add(currentField.toString().trim())
                currentField.setLength(0)
            } else if (!inQuotes && (ch == '\n' || ch == '\r')) {
                if (ch == '\r') {
                    reader.mark(1)
                    val nextCharInt = reader.read()
                    if (nextCharInt != -1 && nextCharInt.toChar() != '\n') {
                        reader.reset()
                    }
                }
                currentRow.add(currentField.toString().trim())
                currentField.setLength(0)

                // Only add non-empty rows
                if (currentRow.any { it.isNotBlank() }) {
                    rawRows.add(currentRow.toList())
                }
                currentRow.clear()
            } else {
                currentField.append(ch)
            }
            prevChar = ch
        }

        // Flush remaining field/row
        if (currentField.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(currentField.toString().trim())
            if (currentRow.any { it.isNotBlank() }) {
                rawRows.add(currentRow.toList())
            }
        }

        if (rawRows.isEmpty()) {
            return emptyList()
        }

        // Column bounds follow cells that actually contain text.
        // A trailing delimiter must not add an empty column, and a blank field
        // between two values stays so the gap is not closed.
        val firstCol = rawRows.minOf { row ->
            val index = row.indexOfFirst { it.isNotBlank() }
            if (index < 0) Int.MAX_VALUE else index
        }
        val lastCol = rawRows.maxOf { row -> row.indexOfLast { it.isNotBlank() } }
        if (firstCol == Int.MAX_VALUE || lastCol < firstCol) return emptyList()

        val tableRows = rawRows.mapIndexed { rowIndex, rowFields ->
            val cells = (firstCol..lastCol).map { colIndex ->
                val text = rowFields.getOrNull(colIndex) ?: ""
                val isHeader = (rowIndex == 0)
                val alignment = if (isHeader || !NUMERIC_REGEX.matches(text.trim())) {
                    TextAlignment.LEFT
                } else {
                    TextAlignment.RIGHT
                }
                TableCell(
                    text = text,
                    isHeader = isHeader,
                    colSpan = 1,
                    rowSpan = 1,
                    alignment = alignment,
                    isBold = isHeader
                )
            }
            TableRow(cells = cells)
        }

        return listOf(
            DocumentNode.Table(
                readingOrder = startReadingOrder,
                rows = tableRows
            )
        )
    }

    private fun detectDelimiter(reader: BufferedReader): Char {
        reader.mark(8192)
        val preview = CharArray(4096)
        val readCount = reader.read(preview)
        reader.reset()

        if (readCount <= 0) return ','

        val sampleText = String(preview, 0, readCount)
        val lines = sampleText.lines().filter { it.isNotBlank() }.take(5)
        if (lines.isEmpty()) return ','

        val commaCounts = lines.map { countUnquoted(it, ',') }
        val tabCounts = lines.map { countUnquoted(it, '\t') }
        val semicolonCounts = lines.map { countUnquoted(it, ';') }
        val pipeCounts = lines.map { countUnquoted(it, '|') }

        val avgTab = tabCounts.average()
        val avgComma = commaCounts.average()
        val avgSemicolon = semicolonCounts.average()
        val avgPipe = pipeCounts.average()

        return when {
            avgTab >= 1.0 && avgTab >= avgComma -> '\t'
            avgSemicolon >= 1.0 && avgSemicolon > avgComma -> ';'
            avgPipe >= 1.0 && avgPipe > avgComma -> '|'
            else -> ','
        }
    }

    private fun countUnquoted(line: String, target: Char): Int {
        var count = 0
        var inQuotes = false
        for (ch in line) {
            if (ch == '"') {
                inQuotes = !inQuotes
            } else if (ch == target && !inQuotes) {
                count++
            }
        }
        return count
    }
}
