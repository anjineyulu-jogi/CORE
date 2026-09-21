package com.core.parser.pdf

import com.core.parser.pdf.extractor.PdfBoxPageExtractor
import com.core.parser.pdf.model.TextGlyph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfBoxPageExtractorTest {

    private val extractor = PdfBoxPageExtractor()

    @Test
    fun testReconstructLinesWithExplicitSpaceGlyphs() {
        val glyphs = mutableListOf<TextGlyph>()
        var x = 50f
        val y = 100f
        val fontSize = 11f

        // "Universal"
        for (ch in "Universal") {
            glyphs.add(TextGlyph(unicode = ch.toString(), x = x, y = y, width = 6f, height = 12f, fontSize = fontSize))
            x += 6f
        }

        // Explicit space glyph
        glyphs.add(TextGlyph(unicode = " ", x = x, y = y, width = 3.5f, height = 12f, fontSize = fontSize))
        x += 3.5f

        // "Reader"
        for (ch in "Reader") {
            glyphs.add(TextGlyph(unicode = ch.toString(), x = x, y = y, width = 6f, height = 12f, fontSize = fontSize))
            x += 6f
        }

        val lines = extractor.reconstructLines(glyphs)
        assertEquals(1, lines.size)
        assertEquals("Universal Reader", lines[0].text)
        assertEquals(2, lines[0].words.size)
        assertEquals("Universal", lines[0].words[0].text)
        assertEquals("Reader", lines[0].words[1].text)
    }

    @Test
    fun testReconstructLinesWithDisplacementSpacingNoExplicitSpaceGlyph() {
        val glyphs = mutableListOf<TextGlyph>()
        val y = 100f
        val fontSize = 10f

        // "Digital" at x = 50..86
        var x = 50f
        for (ch in "Digital") {
            glyphs.add(TextGlyph(unicode = ch.toString(), x = x, y = y, width = 5f, height = 12f, fontSize = fontSize, spaceWidth = 2.5f))
            x += 5f
        }

        // Displacement gap in TJ: gap = 2.2pt (NO space glyph!)
        x += 2.2f

        // "Document" at x = 88.2..
        for (ch in "Document") {
            glyphs.add(TextGlyph(unicode = ch.toString(), x = x, y = y, width = 5f, height = 12f, fontSize = fontSize, spaceWidth = 2.5f))
            x += 5f
        }

        val lines = extractor.reconstructLines(glyphs)
        assertEquals(1, lines.size)
        assertEquals("Digital Document", lines[0].text)
        assertEquals(2, lines[0].words.size)
        assertEquals("Digital", lines[0].words[0].text)
        assertEquals("Document", lines[0].words[1].text)
    }

    @Test
    fun testReconstructLinesWithMultiTokenChunk() {
        val glyph = TextGlyph(
            unicode = "Dr. A. Vance",
            x = 50f,
            y = 100f,
            width = 70f,
            height = 12f,
            fontSize = 11f
        )

        val lines = extractor.reconstructLines(listOf(glyph))
        assertEquals(1, lines.size)
        assertEquals("Dr. A. Vance", lines[0].text)
        assertEquals(3, lines[0].words.size)
        assertEquals("Dr.", lines[0].words[0].text)
        assertEquals("A.", lines[0].words[1].text)
        assertEquals("Vance", lines[0].words[2].text)
    }

    @Test
    fun testReconstructLinesColumnGutterSplitting() {
        val glyphs = mutableListOf<TextGlyph>()
        val y = 200f
        val fontSize = 10f

        // Left column text: "Left column" at x = 50..110
        var x = 50f
        for (ch in "Left column") {
            glyphs.add(TextGlyph(unicode = ch.toString(), x = x, y = y, width = 5f, height = 12f, fontSize = fontSize))
            x += 5.5f
        }

        // Right column text: "Right column" on the same horizontal baseline at x = 350
        x = 350f
        for (ch in "Right column") {
            glyphs.add(TextGlyph(unicode = ch.toString(), x = x, y = y, width = 5f, height = 12f, fontSize = fontSize))
            x += 5.5f
        }

        val lines = extractor.reconstructLines(glyphs)
        // Must split at column gutter into 2 separate lines
        assertEquals(2, lines.size)
        assertEquals("Left column", lines[0].text)
        assertEquals("Right column", lines[1].text)
    }
}
