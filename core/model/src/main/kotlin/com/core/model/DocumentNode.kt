package com.core.model

/**
 * Unified sealed class hierarchy representing semantic document structure.
 * Guarantees a strict 1:1 semantic mapping of visual document layouts to TalkBack audio streams.
 */
sealed class DocumentNode {
    abstract val readingOrder: Int

    data class Paragraph(
        override val readingOrder: Int,
        val text: String
    ) : DocumentNode()

    data class Heading(
        override val readingOrder: Int,
        val text: String,
        val level: Int
    ) : DocumentNode()

    data class Table(
        override val readingOrder: Int,
        val rows: List<TableRow>
    ) : DocumentNode()
}

/**
 * Represents a row within a [DocumentNode.Table].
 */
data class TableRow(
    val cells: List<TableCell>
)

/**
 * Represents an individual cell within a [TableRow].
 * [isHeader] indicates if TalkBack should treat this cell as a column/row descriptor.
 */
data class TableCell(
    val text: String,
    val isHeader: Boolean = false
)
