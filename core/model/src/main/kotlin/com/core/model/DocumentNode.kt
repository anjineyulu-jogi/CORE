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
        val itemIndex: Int = 1,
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
        val imageUri: String? = null,
        val imageBytes: ByteArray? = null
    ) : DocumentNode() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as Image
            if (readingOrder != other.readingOrder) return false
            if (contentDescription != other.contentDescription) return false
            if (caption != other.caption) return false
            if (imageUri != other.imageUri) return false
            if (imageBytes != null) {
                if (other.imageBytes == null) return false
                if (!imageBytes.contentEquals(other.imageBytes)) return false
            } else if (other.imageBytes != null) return false
            return true
        }

        override fun hashCode(): Int {
            var result = readingOrder
            result = 31 * result + contentDescription.hashCode()
            result = 31 * result + (caption?.hashCode() ?: 0)
            result = 31 * result + (imageUri?.hashCode() ?: 0)
            result = 31 * result + (imageBytes?.contentHashCode() ?: 0)
            return result
        }
    }

    data class Table(
        override val readingOrder: Int,
        val rows: List<TableRow>
    ) : DocumentNode()

    data class PageBreak(
        override val readingOrder: Int,
        val pageNumber: Int,
        val totalPages: Int = 1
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
