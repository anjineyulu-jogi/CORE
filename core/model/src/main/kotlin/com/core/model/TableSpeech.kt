package com.core.model

/**
 * One coordinate system for table speech and cell inspection.
 * Column indexes follow [TableCell.colSpan], so a merged header stays with the columns it covers.
 */
object TableSpeech {

    fun columnCount(table: DocumentNode.Table): Int {
        return table.rows.maxOfOrNull { row ->
            row.cells.sumOf { it.colSpan.coerceAtLeast(1) }
        } ?: 0
    }

    fun cellCovering(row: TableRow, columnIndex: Int): TableCell? {
        var cursor = 0
        for (cell in row.cells) {
            val span = cell.colSpan.coerceAtLeast(1)
            if (columnIndex in cursor until cursor + span) return cell
            cursor += span
        }
        return null
    }

    fun headerLabels(table: DocumentNode.Table): List<String> {
        val width = columnCount(table)
        val labels = MutableList(width) { "" }
        val headerRow = table.rows.firstOrNull()?.takeIf { row -> row.cells.any { it.isHeader } } ?: return labels
        var cursor = 0
        for (cell in headerRow.cells) {
            val span = cell.colSpan.coerceAtLeast(1)
            val text = cell.text.trim()
            if (cell.isHeader && text.isNotBlank()) {
                for (offset in 0 until span) {
                    val index = cursor + offset
                    if (index in labels.indices) labels[index] = text
                }
            }
            cursor += span
        }
        return labels
    }

    fun linearizeRowWise(table: DocumentNode.Table): String {
        if (table.rows.isEmpty()) return "Empty table."
        val rows = rowLines(table)
        return summaryPrefix(table) + rows.joinToString(". ")
    }

    fun linearizeColumnWise(table: DocumentNode.Table): String {
        val width = columnCount(table)
        if (width == 0) return "Empty table."
        val columns = columnLines(table)
        return "Table by column with $width columns. " + columns.joinToString(". ")
    }

    /**
     * Separate utterances so speech can move row by row or column by column.
     * "OFF" stays a single summary, matching the existing speech-mode contract.
     */
    fun speechParts(table: DocumentNode.Table, mode: String): List<String> {
        if (mode != "ROW_WISE" && mode != "COLUMN_WISE") {
            return listOf("Table with ${table.rows.size} rows")
        }
        if (table.rows.isEmpty()) return listOf("Empty table.")
        val detail = if (mode == "COLUMN_WISE") columnLines(table) else rowLines(table)
        return listOf(spokenSummary(table)) + detail
    }

    fun rowAnnouncement(table: DocumentNode.Table, rowIndex: Int): String {
        val row = table.rows.getOrNull(rowIndex) ?: return "No row."
        val headerRow = table.rows.firstOrNull()?.cells?.any { it.isHeader } == true
        if (headerRow && rowIndex == 0) {
            val labels = headerLabels(table).filter { it.isNotBlank() }
            val spoken = if (labels.isEmpty()) "blank" else labels.joinToString(", ")
            return "Header row: $spoken"
        }
        val spokenIndex = if (headerRow) rowIndex else rowIndex + 1
        val totalData = if (headerRow) table.rows.size - 1 else table.rows.size
        val line = rowLine(table, row, spokenIndex - 1)
        val values = line.substringAfter(": ").ifBlank { "blank" }
        return "Row $spokenIndex of $totalData. $values"
    }

    private fun summaryPrefix(table: DocumentNode.Table): String {
        val estimated = if (table.structureEstimated) " Structure estimated from layout." else ""
        val caption = table.caption?.takeIf { it.isNotBlank() }?.let { " Caption: $it." }.orEmpty()
        return "Table with ${table.rows.size} rows.$estimated$caption "
    }

    private fun spokenSummary(table: DocumentNode.Table): String {
        val width = columnCount(table)
        val headers = headerLabels(table).filter { it.isNotBlank() }.distinct()
        return buildString {
            append("Table with ${table.rows.size} rows")
            if (width > 0) append(" and $width columns")
            append(".")
            if (table.structureEstimated) append(" Structure estimated from layout.")
            table.caption?.takeIf { it.isNotBlank() }?.let { append(" Caption: $it.") }
            if (headers.isNotEmpty()) append(" Column headers: ${headers.joinToString(", ")}.")
        }
    }

    private fun rowLines(table: DocumentNode.Table): List<String> {
        val firstRow = table.rows.firstOrNull() ?: return emptyList()
        val hasHeaderRow = firstRow.cells.any { it.isHeader }
        val dataRows = if (hasHeaderRow) table.rows.drop(1) else table.rows
        return dataRows.mapIndexed { index, row -> rowLine(table, row, index) }
    }

    private fun rowLine(table: DocumentNode.Table, row: TableRow, dataIndex: Int): String {
        val headers = headerLabels(table)
        var cursor = 0
        val pieces = mutableListOf<String>()
        for (cell in row.cells) {
            val span = cell.colSpan.coerceAtLeast(1)
            val headerLabel = headers.getOrNull(cursor)?.takeIf { it.isNotBlank() }
            val text = cell.text.trim()
            val piece = if (headerLabel != null) "$headerLabel: $text" else text
            if (piece.isNotBlank()) pieces.add(piece)
            cursor += span
        }
        return "Row ${dataIndex + 1}: ${pieces.joinToString(", ")}"
    }

    private fun columnLines(table: DocumentNode.Table): List<String> {
        val width = columnCount(table)
        val headers = headerLabels(table)
        val headerRow = table.rows.firstOrNull()?.takeIf { row -> row.cells.any { it.isHeader } }
        val dataRows = if (headerRow != null) table.rows.drop(1) else table.rows
        return (0 until width).map { column ->
            val header = headers.getOrNull(column)?.takeIf { it.isNotBlank() } ?: "Column ${column + 1}"
            val values = dataRows.mapNotNull { row ->
                cellCovering(row, column)?.text?.trim()?.takeIf { it.isNotBlank() }
            }
            "Column $header with values: ${values.joinToString(", ")}"
        }
    }
}
