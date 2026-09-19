package com.core.model

/**
 * Unified sealed class hierarchy representing semantic document structure.
 * Guarantees a strict 1:1 semantic mapping of visual document layouts to TalkBack audio streams.
 */
sealed class DocumentNode {
    abstract val readingOrder: Int

    data class Paragraph(
        override val readingOrder: Int,
        val text: String,
        val spans: List<InlineSpan> = emptyList()
    ) : DocumentNode()

    data class Heading(
        override val readingOrder: Int,
        val text: String,
        val level: Int,
        val spans: List<InlineSpan> = emptyList()
    ) : DocumentNode()

    data class ListItem(
        override val readingOrder: Int,
        val text: String,
        val isOrdered: Boolean = false,
        val level: Int = 0,
        val spans: List<InlineSpan> = emptyList()
    ) : DocumentNode()

    data class Link(
        override val readingOrder: Int,
        val text: String,
        val url: String
    ) : DocumentNode()

    data class Image(
        override val readingOrder: Int,
        val contentDescription: String,
        val caption: String? = null,
        val imageUri: String? = null
    ) : DocumentNode()

    data class Table(
        override val readingOrder: Int,
        val rows: List<TableRow>
    ) : DocumentNode()
}

/**
 * Inline text styling spans for rich text formatting.
 */
data class InlineSpan(
    val start: Int,
    val end: Int,
    val type: SpanType
)

enum class SpanType {
    BOLD,
    ITALIC,
    UNDERLINE,
    STRIKETHROUGH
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
 * [colSpan] number of columns spanned (default 1).
 * [rowSpan] number of rows spanned (default 1).
 */
data class TableCell(
    val text: String,
    val isHeader: Boolean = false,
    val colSpan: Int = 1,
    val rowSpan: Int = 1
)
