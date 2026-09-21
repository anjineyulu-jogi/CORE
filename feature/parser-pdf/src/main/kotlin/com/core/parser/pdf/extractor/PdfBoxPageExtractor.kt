package com.core.parser.pdf.extractor

import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextGlyph
import com.core.parser.pdf.model.TextLine
import com.core.parser.pdf.model.TextWord
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * High-precision vector text and glyph extractor using PDFBox-Android.
 * Decodes subsetted font CMaps, resolves kerning space offsets, and captures
 * exact bounding box coordinates for each glyph.
 */
class PdfBoxPageExtractor : PdfPageExtractor {

    override fun extractPage(document: PDDocument, pageIndex: Int): PageSpatialData {
        val page = document.getPage(pageIndex)
        val box = page.cropBox ?: page.mediaBox
        val pageWidth = box.width
        val pageHeight = box.height

        val glyphCollector = GlyphCollectingStripper(pageIndex + 1)
        glyphCollector.stripPage(document)

        val rawGlyphs = glyphCollector.collectedGlyphs
        val lines = reconstructLines(rawGlyphs)

        return PageSpatialData(
            pageIndex = pageIndex,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = lines
        )
    }

    /**
     * Reconstructs glyphs into distinct visual lines and words with accurate spacing.
     */
    private fun reconstructLines(glyphs: List<TextGlyph>): List<TextLine> {
        if (glyphs.isEmpty()) return emptyList()

        // Cluster glyphs into horizontal bands (lines) by Y-coordinate
        val sortedGlyphs = glyphs.sortedWith(compareBy({ it.y }, { it.x }))
        val lineClusters = mutableListOf<MutableList<TextGlyph>>()

        for (glyph in sortedGlyphs) {
            val unicode = glyph.unicode.trim()
            if (unicode.isEmpty() && glyph.unicode.isNotEmpty()) {
                // Ignore raw space glyphs as spaces are reconstructed via spatial distance
                continue
            }

            var placed = false
            for (cluster in lineClusters) {
                val clusterY = cluster.first().y
                val clusterHeight = cluster.first().height
                val tolerance = max(clusterHeight, glyph.height) * 0.45f
                if (abs(clusterY - glyph.y) <= tolerance) {
                    cluster.add(glyph)
                    placed = true
                    break
                }
            }
            if (!placed) {
                lineClusters.add(mutableListOf(glyph))
            }
        }

        val resultLines = mutableListOf<TextLine>()

        for (cluster in lineClusters) {
            cluster.sortBy { it.x }
            val words = mutableListOf<TextWord>()

            var currentWordChars = StringBuilder()
            var wordStartX = 0f
            var wordStartY = 0f
            var wordHeight = 0f
            var wordFontSize = 0f
            var wordIsBold = false
            var wordIsItalic = false
            var lastCharRight = 0f

            fun flushWord() {
                if (currentWordChars.isNotEmpty()) {
                    val wordStr = currentWordChars.toString()
                    val wordWidth = max(0f, lastCharRight - wordStartX)
                    words.add(
                        TextWord(
                            text = wordStr,
                            x = wordStartX,
                            y = wordStartY,
                            width = wordWidth,
                            height = wordHeight,
                            fontSize = wordFontSize,
                            isBold = wordIsBold,
                            isItalic = wordIsItalic
                        )
                    )
                    currentWordChars = StringBuilder()
                }
            }

            fun flushLine() {
                flushWord()
                if (words.isNotEmpty()) {
                    val lineText = words.joinToString(" ") { it.text }
                    val lineX = words.first().x
                    val lineY = words.map { it.y }.minOrNull() ?: 0f
                    val lineRight = words.last().right
                    val lineWidth = max(0f, lineRight - lineX)
                    val lineHeight = words.map { it.height }.maxOrNull() ?: 0f
                    val avgFontSize = words.map { it.fontSize }.average().toFloat()
                    val isLineBold = words.count { it.isBold } >= (words.size / 2)
                    val isLineItalic = words.count { it.isItalic } >= (words.size / 2)

                    resultLines.add(
                        TextLine(
                            words = ArrayList(words),
                            text = lineText,
                            x = lineX,
                            y = lineY,
                            width = lineWidth,
                            height = lineHeight,
                            avgFontSize = avgFontSize,
                            isBold = isLineBold,
                            isItalic = isLineItalic
                        )
                    )
                    words.clear()
                }
            }

            for (glyph in cluster) {
                val spaceThreshold = max(glyph.fontSize * 0.22f, 2.0f)
                val gutterThreshold = max(glyph.fontSize * 1.8f, 20.0f) // Large gap indicates column boundary

                val gap = if (lastCharRight > 0f) glyph.x - lastCharRight else 0f
                val isColumnGutter = words.isNotEmpty() && gap > gutterThreshold
                val isNewWord = currentWordChars.isNotEmpty() && gap > spaceThreshold

                if (isColumnGutter) {
                    flushLine()
                } else if (isNewWord) {
                    flushWord()
                }

                if (currentWordChars.isEmpty()) {
                    wordStartX = glyph.x
                    wordStartY = glyph.y
                    wordHeight = glyph.height
                    wordFontSize = glyph.fontSize
                    wordIsBold = glyph.isBold
                    wordIsItalic = glyph.isItalic
                } else {
                    wordHeight = max(wordHeight, glyph.height)
                    wordFontSize = max(wordFontSize, glyph.fontSize)
                    if (glyph.isBold) wordIsBold = true
                    if (glyph.isItalic) wordIsItalic = true
                }

                currentWordChars.append(glyph.unicode)
                lastCharRight = glyph.x + glyph.width
            }
            flushLine()
        }

        return resultLines
    }

    private class GlyphCollectingStripper(private val targetPage: Int) : PDFTextStripper() {
        val collectedGlyphs = mutableListOf<TextGlyph>()

        init {
            startPage = targetPage
            endPage = targetPage
            sortByPosition = false // We perform multi-column aware spatial sorting downstream
        }

        fun stripPage(document: PDDocument) {
            val dummyOutput = ByteArrayOutputStream()
            output = OutputStreamWriter(dummyOutput)
            writeText(document, output)
        }

        override fun processTextPosition(text: TextPosition) {
            val unicode = text.unicode
            if (unicode.isNullOrEmpty()) return

            val fontName = text.font?.name?.lowercase(Locale.ROOT) ?: ""
            val isBold = fontName.contains("bold") || fontName.contains("black") || fontName.contains("heavy")
            val isItalic = fontName.contains("italic") || fontName.contains("oblique")

            collectedGlyphs.add(
                TextGlyph(
                    unicode = unicode,
                    x = text.xDirAdj,
                    y = text.yDirAdj,
                    width = text.widthDirAdj,
                    height = text.heightDir,
                    fontSize = text.fontSizeInPt,
                    isBold = isBold,
                    isItalic = isItalic
                )
            )
        }
    }
}
