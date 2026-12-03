package com.core.parser.pdf.model

/**
 * Fundamental spatial models representing text fragments, words, lines, and vector lines
 * extracted from a PDF page.
 */
data class TextGlyph(
    val unicode: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val fontSize: Float,
    val spaceWidth: Float = 0f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false
) {
    val right: Float get() = x + width
    val isWhitespace: Boolean get() = unicode.isBlank() || unicode == "\u00A0" || unicode == " "
}

data class TextWord(
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val fontSize: Float,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val linkUrl: String? = null
) {
    val right: Float get() = x + width
    val bottom: Float get() = y + height
}

data class TextLine(
    val words: List<TextWord>,
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val avgFontSize: Float,
    val isBold: Boolean = false,
    val isItalic: Boolean = false
) {
    val right: Float get() = x + width
    val bottom: Float get() = y + height
}

data class VectorLine(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val isHorizontal: Boolean,
    val isVertical: Boolean
)

data class PageLinkAnnotation(
    val url: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class PageSpatialData(
    val pageIndex: Int,
    val pageWidth: Float,
    val pageHeight: Float,
    val lines: List<TextLine>,
    val vectorLines: List<VectorLine> = emptyList(),
    val linkAnnotations: List<PageLinkAnnotation> = emptyList()
)
