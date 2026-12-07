package com.core.model

/**
 * One coordinate system for table speech, 2D layout, and cell inspection.
 * Tracks both [TableCell.colSpan] and [TableCell.rowSpan] occupancy so merged cells
 * keep exact column alignment across rows and column headers stay accurate.
 */
object TableSpeech {

    data class GridCellPlacement(
        val cell: TableCell,
        val rowIndex: Int,
        val columnIndex: Int,
        val columnSpan: Int,
        val rowSpan: Int,
        val isRowSpanContinuation: Boolean = false,
        val originRowIndex: Int = rowIndex,
        val isPadding: Boolean = false
    )

    class TableGrid internal constructor(
        private val table: DocumentNode.Table,
        val rowCount: Int,
        val columnCount: Int,
        val headerLabels: List<String>,
        val headerRowIndices: Set<Int>,
        val bannerRowIndex: Int?,
        private val materializedRows: List<List<GridCellPlacement>>?
    ) {
        fun rowAt(rowIndex: Int): List<GridCellPlacement> {
            if (rowIndex !in 0 until rowCount) return emptyList()
            materializedRows?.let { return padRowToWidth(it[rowIndex], rowIndex, columnCount) }
            return padRowToWidth(sequentialRowPlacements(table.rows[rowIndex], rowIndex), rowIndex, columnCount)
        }

        fun rowPlacements(rowIndex: Int): List<GridCellPlacement> {
            if (rowIndex !in 0 until rowCount) return emptyList()
            materializedRows?.let { return it[rowIndex] }
            return sequentialRowPlacements(table.rows[rowIndex], rowIndex)
        }

        fun rowColumnCount(rowIndex: Int): Int {
            val placements = rowPlacements(rowIndex)
            return placements.maxOfOrNull { it.columnIndex + it.columnSpan } ?: 0
        }

        fun placementAt(rowIndex: Int, columnIndex: Int): GridCellPlacement? {
            if (rowIndex !in 0 until rowCount || columnIndex < 0) return null
            val placements = rowPlacements(rowIndex)
            return placements.firstOrNull {
                !it.isPadding && columnIndex in it.columnIndex until (it.columnIndex + it.columnSpan)
            }
        }

        fun cellCovering(rowIndex: Int, columnIndex: Int): TableCell? {
            return placementAt(rowIndex, columnIndex)?.cell
        }
    }

    private data class ActiveSpan(
        val originRow: Int,
        val originCol: Int,
        val colSpan: Int,
        var remainingRows: Int,
        val cell: TableCell
    )

    fun buildGrid(table: DocumentNode.Table): TableGrid {
        val rows = table.rows
        if (rows.isEmpty()) {
            return TableGrid(
                table = table,
                rowCount = 0,
                columnCount = 0,
                headerLabels = emptyList(),
                headerRowIndices = emptySet(),
                bannerRowIndex = null,
                materializedRows = emptyList()
            )
        }

        val hasAnyRowSpan = hasRowSpanGreaterThanOne(rows)
        val baseMaxCols = rows.maxOfOrNull { row ->
            row.cells.sumOf { it.colSpan.coerceAtLeast(1) }
        } ?: 0

        val materializedRows: List<List<GridCellPlacement>>?
        val totalCols: Int

        if (!hasAnyRowSpan) {
            materializedRows = null
            totalCols = baseMaxCols
        } else {
            val built = build2dOccupancyRows(rows, baseMaxCols)
            materializedRows = built.first
            totalCols = built.second
        }

        val (bannerRowIndex, headerRowIndices, effectiveHeaderRows) = detectHeaderStructure(
            rows = rows,
            materializedRows = materializedRows,
            totalCols = totalCols
        )

        val labels = computeHeaderLabels(
            rows = rows,
            materializedRows = materializedRows,
            effectiveHeaderRows = effectiveHeaderRows,
            totalCols = totalCols
        )

        return TableGrid(
            table = table,
            rowCount = rows.size,
            columnCount = totalCols,
            headerLabels = labels,
            headerRowIndices = headerRowIndices,
            bannerRowIndex = bannerRowIndex,
            materializedRows = materializedRows
        )
    }

    fun gridRowAt(table: DocumentNode.Table, rowIndex: Int): List<GridCellPlacement> {
        return buildGrid(table).rowAt(rowIndex)
    }

    fun columnCount(table: DocumentNode.Table): Int {
        if (table.rows.isEmpty()) return 0
        if (!hasRowSpanGreaterThanOne(table.rows)) {
            return table.rows.maxOfOrNull { row ->
                row.cells.sumOf { it.colSpan.coerceAtLeast(1) }
            } ?: 0
        }
        return buildGrid(table).columnCount
    }

    fun cellCovering(row: TableRow, columnIndex: Int): TableCell? {
        if (columnIndex < 0) return null
        var cursor = 0
        for (cell in row.cells) {
            val span = cell.colSpan.coerceAtLeast(1)
            if (columnIndex in cursor until cursor + span) return cell
            cursor += span
        }
        return null
    }

    fun cellCovering(table: DocumentNode.Table, rowIndex: Int, columnIndex: Int): TableCell? {
        if (rowIndex !in table.rows.indices || columnIndex < 0) return null
        if (!hasRowSpanGreaterThanOne(table.rows)) {
            return cellCovering(table.rows[rowIndex], columnIndex)
        }
        return buildGrid(table).cellCovering(rowIndex, columnIndex)
    }

    fun headerLabels(table: DocumentNode.Table): List<String> {
        if (table.rows.isEmpty()) return emptyList()
        return buildGrid(table).headerLabels
    }

    fun linearizeRowWise(table: DocumentNode.Table): String {
        if (table.rows.isEmpty()) return "Empty table."
        val grid = buildGrid(table)
        val rows = rowLines(table, grid)
        return summaryPrefix(table) + rows.joinToString(". ")
    }

    fun linearizeColumnWise(table: DocumentNode.Table): String {
        val grid = buildGrid(table)
        val width = grid.columnCount
        if (width == 0) return "Empty table."
        val columns = columnLines(table, grid)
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
        val grid = buildGrid(table)
        val detail = if (mode == "COLUMN_WISE") columnLines(table, grid) else rowLines(table, grid)
        return listOf(spokenSummary(table, grid)) + detail
    }

    fun rowAnnouncement(table: DocumentNode.Table, rowIndex: Int): String {
        val grid = buildGrid(table)
        return rowAnnouncement(table, rowIndex, grid)
    }

    fun rowAnnouncement(
        table: DocumentNode.Table,
        rowIndex: Int,
        grid: TableGrid,
        maxCols: Int = Int.MAX_VALUE,
        maxCellChars: Int = Int.MAX_VALUE
    ): String {
        if (rowIndex !in table.rows.indices) return "No row."
        val placements = grid.rowPlacements(rowIndex)

        if (grid.bannerRowIndex == rowIndex) {
            val title = placements
                .mapNotNull { it.cell.text.trim().takeIf { t -> t.isNotBlank() } }
                .distinct()
                .joinToString(" ")
                .take(maxCellChars)
            return "Banner: ${title.ifBlank { "blank" }}"
        }

        if (rowIndex in grid.headerRowIndices) {
            val labels = placements
                .filter { !it.isPadding }
                .take(maxCols)
                .mapNotNull { it.cell.text.trim().takeIf { t -> t.isNotBlank() } }
                .map { if (it.length > maxCellChars) it.take(maxCellChars - 1) + "…" else it }
            val extraCols = (placements.count { !it.isPadding } - maxCols).coerceAtLeast(0)
            val spoken = when {
                labels.isEmpty() -> "blank"
                extraCols > 0 -> "${labels.joinToString(", ")} (+$extraCols more cols)"
                else -> labels.joinToString(", ")
            }
            return "Header row: $spoken"
        }

        val prefixRows = prefixRowCount(grid)
        val spokenIndex = (rowIndex - prefixRows + 1).coerceAtLeast(1)
        val totalData = (table.rows.size - prefixRows).coerceAtLeast(1)
        val line = rowLine(
            placements = placements,
            headers = grid.headerLabels,
            dataIndex = spokenIndex - 1,
            maxCols = maxCols,
            maxCellChars = maxCellChars
        )
        val values = line.substringAfter(": ").ifBlank { "blank" }
        return "Row $spokenIndex of $totalData. $values"
    }

    private fun hasRowSpanGreaterThanOne(rows: List<TableRow>): Boolean {
        for (row in rows) {
            for (cell in row.cells) {
                if (cell.rowSpan > 1) return true
            }
        }
        return false
    }

    private fun sequentialRowPlacements(row: TableRow, rowIndex: Int): List<GridCellPlacement> {
        val placements = ArrayList<GridCellPlacement>(row.cells.size)
        var cursor = 0
        for (cell in row.cells) {
            val span = cell.colSpan.coerceAtLeast(1)
            placements.add(
                GridCellPlacement(
                    cell = cell,
                    rowIndex = rowIndex,
                    columnIndex = cursor,
                    columnSpan = span,
                    rowSpan = cell.rowSpan.coerceAtLeast(1),
                    isRowSpanContinuation = false,
                    originRowIndex = rowIndex,
                    isPadding = false
                )
            )
            cursor += span
        }
        return placements
    }

    private fun padRowToWidth(
        placements: List<GridCellPlacement>,
        rowIndex: Int,
        width: Int
    ): List<GridCellPlacement> {
        if (width <= 0) return placements
        val covered = BooleanArray(width)
        for (p in placements) {
            val end = minOf(width, p.columnIndex + p.columnSpan)
            for (c in p.columnIndex until end) {
                if (c >= 0) covered[c] = true
            }
        }
        var anyUncovered = false
        for (c in 0 until width) {
            if (!covered[c]) {
                anyUncovered = true
                break
            }
        }
        if (!anyUncovered) return placements

        val result = ArrayList<GridCellPlacement>(width)
        result.addAll(placements)
        var c = 0
        while (c < width) {
            if (!covered[c]) {
                result.add(
                    GridCellPlacement(
                        cell = TableCell(text = "", colSpan = 1, rowSpan = 1),
                        rowIndex = rowIndex,
                        columnIndex = c,
                        columnSpan = 1,
                        rowSpan = 1,
                        isRowSpanContinuation = false,
                        originRowIndex = rowIndex,
                        isPadding = true
                    )
                )
            }
            c++
        }
        result.sortBy { it.columnIndex }
        return result
    }

    private fun build2dOccupancyRows(
        rows: List<TableRow>,
        baseMaxCols: Int
    ): Pair<List<List<GridCellPlacement>>, Int> {
        val resultRows = ArrayList<List<GridCellPlacement>>(rows.size)
        val activeSpans = HashMap<Int, ActiveSpan>()
        var maxGridWidth = baseMaxCols

        for (r in rows.indices) {
            val row = rows[r]
            val occupiedCount = activeSpans.size
            val rowDeclaredWidth = row.cells.sumOf { it.colSpan.coerceAtLeast(1) }

            val isPrePadded = if (occupiedCount == 0) {
                false
            } else if (rowDeclaredWidth + occupiedCount <= baseMaxCols) {
                false
            } else {
                looksLikePrePaddedRow(row, activeSpans)
            }

            val rowPlacements = ArrayList<GridCellPlacement>(row.cells.size + occupiedCount)
            val newSpans = ArrayList<ActiveSpan>()

            if (isPrePadded) {
                var cursor = 0
                for (cell in row.cells) {
                    val span = cell.colSpan.coerceAtLeast(1)
                    val rSpan = cell.rowSpan.coerceAtLeast(1)
                    val active = activeSpans[cursor]
                    if (active != null && active.originCol == cursor && rSpan <= 1) {
                        val contSpan = active.colSpan.coerceAtLeast(span)
                        rowPlacements.add(
                            GridCellPlacement(
                                cell = active.cell,
                                rowIndex = r,
                                columnIndex = cursor,
                                columnSpan = contSpan,
                                rowSpan = active.cell.rowSpan.coerceAtLeast(1),
                                isRowSpanContinuation = true,
                                originRowIndex = active.originRow,
                                isPadding = false
                            )
                        )
                        cursor += contSpan
                    } else {
                        rowPlacements.add(
                            GridCellPlacement(
                                cell = cell,
                                rowIndex = r,
                                columnIndex = cursor,
                                columnSpan = span,
                                rowSpan = rSpan,
                                isRowSpanContinuation = false,
                                originRowIndex = r,
                                isPadding = false
                            )
                        )
                        if (rSpan > 1) {
                            newSpans.add(
                                ActiveSpan(
                                    originRow = r,
                                    originCol = cursor,
                                    colSpan = span,
                                    remainingRows = rSpan,
                                    cell = cell
                                )
                            )
                        }
                        cursor += span
                    }
                }
                // Emit any remaining active spans past cursor (in case row ended early)
                val emittedCols = HashSet<Int>(rowPlacements.size * 2)
                for (p in rowPlacements) {
                    for (c in p.columnIndex until p.columnIndex + p.columnSpan) emittedCols.add(c)
                }
                val sortedOccupied = activeSpans.keys.sorted()
                for (occCol in sortedOccupied) {
                    if (occCol in emittedCols) continue
                    val active = activeSpans[occCol] ?: continue
                    if (active.originCol == occCol) {
                        rowPlacements.add(
                            GridCellPlacement(
                                cell = active.cell,
                                rowIndex = r,
                                columnIndex = occCol,
                                columnSpan = active.colSpan,
                                rowSpan = active.cell.rowSpan.coerceAtLeast(1),
                                isRowSpanContinuation = true,
                                originRowIndex = active.originRow,
                                isPadding = false
                            )
                        )
                        for (c in occCol until occCol + active.colSpan) emittedCols.add(c)
                    }
                }
            } else {
                var cursor = 0
                val emittedContinuations = HashSet<Int>()
                fun emitActiveAt(col: Int): Int {
                    val active = activeSpans[col] ?: return 0
                    if (emittedContinuations.add(active.originCol)) {
                        rowPlacements.add(
                            GridCellPlacement(
                                cell = active.cell,
                                rowIndex = r,
                                columnIndex = active.originCol,
                                columnSpan = active.colSpan,
                                rowSpan = active.cell.rowSpan.coerceAtLeast(1),
                                isRowSpanContinuation = true,
                                originRowIndex = active.originRow,
                                isPadding = false
                            )
                        )
                    }
                    return (active.originCol + active.colSpan) - col
                }

                for (cell in row.cells) {
                    while (activeSpans.containsKey(cursor)) {
                        val advance = emitActiveAt(cursor).coerceAtLeast(1)
                        cursor += advance
                    }
                    val span = cell.colSpan.coerceAtLeast(1)
                    val rSpan = cell.rowSpan.coerceAtLeast(1)
                    rowPlacements.add(
                        GridCellPlacement(
                            cell = cell,
                            rowIndex = r,
                            columnIndex = cursor,
                            columnSpan = span,
                            rowSpan = rSpan,
                            isRowSpanContinuation = false,
                            originRowIndex = r,
                            isPadding = false
                        )
                    )
                    if (rSpan > 1) {
                        newSpans.add(
                            ActiveSpan(
                                originRow = r,
                                originCol = cursor,
                                colSpan = span,
                                remainingRows = rSpan,
                                cell = cell
                            )
                        )
                    }
                    cursor += span
                }

                // Emit any remaining active rowSpan continuations after the last explicit cell
                val trailingCols = activeSpans.keys.sorted()
                for (occCol in trailingCols) {
                    val active = activeSpans[occCol] ?: continue
                    if (active.originCol >= cursor && emittedContinuations.add(active.originCol)) {
                        rowPlacements.add(
                            GridCellPlacement(
                                cell = active.cell,
                                rowIndex = r,
                                columnIndex = active.originCol,
                                columnSpan = active.colSpan,
                                rowSpan = active.cell.rowSpan.coerceAtLeast(1),
                                isRowSpanContinuation = true,
                                originRowIndex = active.originRow,
                                isPadding = false
                            )
                        )
                    }
                }
            }

            rowPlacements.sortBy { it.columnIndex }
            val rowEnd = rowPlacements.maxOfOrNull { it.columnIndex + it.columnSpan } ?: 0
            if (rowEnd > maxGridWidth) maxGridWidth = rowEnd
            resultRows.add(rowPlacements)

            // Decrement existing active spans and remove expired ones
            val iter = activeSpans.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                entry.value.remainingRows -= 1
                if (entry.value.remainingRows <= 0) {
                    iter.remove()
                }
            }
            // Register new spans starting on this row
            for (span in newSpans) {
                span.remainingRows -= 1
                if (span.remainingRows > 0) {
                    for (c in span.originCol until span.originCol + span.colSpan) {
                        activeSpans[c] = span
                    }
                }
            }
        }

        return resultRows to maxGridWidth
    }

    private fun looksLikePrePaddedRow(
        row: TableRow,
        activeSpans: Map<Int, ActiveSpan>
    ): Boolean {
        var cursor = 0
        var matchedOccupied = false
        for (cell in row.cells) {
            val span = cell.colSpan.coerceAtLeast(1)
            val active = activeSpans[cursor]
            if (active != null) {
                val text = cell.text.trim()
                val originText = active.cell.text.trim()
                val isPlaceholder = cell.rowSpan <= 1 && (text.isEmpty() || text == originText)
                if (!isPlaceholder) {
                    return false
                }
                matchedOccupied = true
            }
            cursor += span
        }
        return matchedOccupied
    }

    private fun detectHeaderStructure(
        rows: List<TableRow>,
        materializedRows: List<List<GridCellPlacement>>?,
        totalCols: Int
    ): Triple<Int?, Set<Int>, List<Int>> {
        if (rows.isEmpty()) return Triple(null, emptySet(), emptyList())

        fun placementsFor(r: Int): List<GridCellPlacement> {
            return materializedRows?.get(r) ?: sequentialRowPlacements(rows[r], r)
        }

        fun isSingleCellBanner(r: Int): Boolean {
            if (totalCols <= 1 || r !in rows.indices) return false
            val placements = placementsFor(r).filter { !it.isPadding }
            val nonBlank = placements.filter { it.cell.text.isNotBlank() }
            return nonBlank.size == 1 && nonBlank[0].columnSpan >= totalCols
        }

        val row0HasHeader = rows[0].cells.any { it.isHeader }
        var bannerRowIndex: Int? = null
        val startHeaderRow: Int? = when {
            row0HasHeader -> 0
            rows.size >= 2 && isSingleCellBanner(0) && rows[1].cells.any { it.isHeader } -> {
                bannerRowIndex = 0
                1
            }
            else -> null
        }

        if (startHeaderRow == null) {
            return Triple(bannerRowIndex, emptySet(), emptyList())
        }

        val headerIndices = LinkedHashSet<Int>()
        for (r in startHeaderRow until rows.size) {
            if (rows[r].cells.any { it.isHeader }) {
                headerIndices.add(r)
            } else {
                break
            }
        }

        val effectiveHeaders = headerIndices.toMutableList()
        if (effectiveHeaders.size >= 2 && isSingleCellBanner(effectiveHeaders.first())) {
            bannerRowIndex = effectiveHeaders.removeAt(0)
        } else if (effectiveHeaders.size == 1 && rows.size > 1 && isSingleCellBanner(effectiveHeaders.first())) {
            // A single-cell full-width banner above non-header rows should not repeat across all columns
            bannerRowIndex = effectiveHeaders.removeAt(0)
        }

        return Triple(bannerRowIndex, headerIndices, effectiveHeaders)
    }

    private fun computeHeaderLabels(
        rows: List<TableRow>,
        materializedRows: List<List<GridCellPlacement>>?,
        effectiveHeaderRows: List<Int>,
        totalCols: Int
    ): List<String> {
        val labels = MutableList(totalCols) { "" }
        if (effectiveHeaderRows.isEmpty() || totalCols <= 0) return labels

        fun placementsFor(r: Int): List<GridCellPlacement> {
            return materializedRows?.get(r) ?: sequentialRowPlacements(rows[r], r)
        }

        val perColumnParts = Array(totalCols) { ArrayList<String>(effectiveHeaderRows.size) }
        for (r in effectiveHeaderRows) {
            for (p in placementsFor(r)) {
                if (p.isPadding) continue
                val text = p.cell.text.trim()
                if (text.isBlank()) continue
                val endCol = minOf(totalCols, p.columnIndex + p.columnSpan)
                for (c in p.columnIndex until endCol) {
                    val parts = perColumnParts[c]
                    if (parts.lastOrNull() != text) {
                        parts.add(text)
                    }
                }
            }
        }

        for (c in 0 until totalCols) {
            val parts = perColumnParts[c]
            labels[c] = when (parts.size) {
                0 -> ""
                1 -> parts[0]
                else -> parts.joinToString(" - ")
            }
        }
        return labels
    }

    private fun prefixRowCount(grid: TableGrid): Int {
        var count = 0
        if (grid.bannerRowIndex == 0) count = 1
        val maxHeader = grid.headerRowIndices.maxOrNull()
        if (maxHeader != null) {
            count = maxOf(count, maxHeader + 1)
        }
        return count
    }

    private fun summaryPrefix(table: DocumentNode.Table): String {
        val caption = table.caption?.takeIf { it.isNotBlank() }?.let { " Caption: $it." }.orEmpty()
        return "Table with ${table.rows.size} rows.$caption "
    }

    private fun spokenSummary(table: DocumentNode.Table, grid: TableGrid): String {
        val width = grid.columnCount
        val headers = grid.headerLabels.filter { it.isNotBlank() }.distinct()
        return buildString {
            append("Table with ${table.rows.size} rows")
            if (width > 0) append(" and $width columns")
            append(".")
            table.caption?.takeIf { it.isNotBlank() }?.let { append(" Caption: $it.") }
            if (headers.isNotEmpty()) append(" Column headers: ${headers.joinToString(", ")}.")
        }
    }

    private fun rowLines(table: DocumentNode.Table, grid: TableGrid): List<String> {
        val prefixCount = prefixRowCount(grid)
        if (prefixCount >= table.rows.size) return emptyList()
        val result = ArrayList<String>(table.rows.size - prefixCount)
        for (r in prefixCount until table.rows.size) {
            result.add(
                rowLine(
                    placements = grid.rowPlacements(r),
                    headers = grid.headerLabels,
                    dataIndex = r - prefixCount
                )
            )
        }
        return result
    }

    private fun rowLine(
        placements: List<GridCellPlacement>,
        headers: List<String>,
        dataIndex: Int,
        maxCols: Int = Int.MAX_VALUE,
        maxCellChars: Int = Int.MAX_VALUE
    ): String {
        val pieces = mutableListOf<String>()
        var shown = 0
        var totalNonPadding = 0
        for (p in placements) {
            if (p.isPadding) continue
            totalNonPadding++
            if (shown >= maxCols) continue
            val headerLabel = headers.getOrNull(p.columnIndex)?.takeIf { it.isNotBlank() }
            val rawText = p.cell.text.trim()
            val text = if (rawText.length > maxCellChars) rawText.take(maxCellChars - 1) + "…" else rawText
            val piece = if (headerLabel != null) "$headerLabel: $text" else text
            if (piece.isNotBlank()) {
                pieces.add(piece)
                shown++
            }
        }
        val extra = (totalNonPadding - maxCols).coerceAtLeast(0)
        val suffix = if (extra > 0) " (+$extra more cols)" else ""
        return "Row ${dataIndex + 1}: ${pieces.joinToString(", ")}$suffix"
    }

    private fun columnLines(table: DocumentNode.Table, grid: TableGrid): List<String> {
        val width = grid.columnCount
        val headers = grid.headerLabels
        val prefixCount = prefixRowCount(grid)
        return (0 until width).map { column ->
            val header = headers.getOrNull(column)?.takeIf { it.isNotBlank() } ?: "Column ${column + 1}"
            val values = (prefixCount until table.rows.size).mapNotNull { rowIndex ->
                grid.cellCovering(rowIndex, column)?.text?.trim()?.takeIf { it.isNotBlank() }
            }
            "Column $header with values: ${values.joinToString(", ")}"
        }
    }
}
