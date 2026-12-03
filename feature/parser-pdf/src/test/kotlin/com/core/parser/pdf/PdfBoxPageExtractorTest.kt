package com.core.parser.pdf

import com.core.model.DocumentNode
import com.core.model.InlineLink
import com.core.parser.pdf.extractor.PdfBoxPageExtractor
import com.core.parser.pdf.layout.SpatialLayoutSegmenter
import com.core.parser.pdf.model.PageLinkAnnotation
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextGlyph
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import kotlinx.coroutines.CancellationException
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

    @Test
    fun testReconstructLinesLargePageSlidingBucketAndCancellation() {
        val glyphs = mutableListOf<TextGlyph>()
        val lineCount = 80
        val charsPerLine = 60
        for (row in 0 until lineCount) {
            val y = 50f + row * 14f
            for (col in 0 until charsPerLine) {
                glyphs.add(
                    TextGlyph(
                        unicode = if (col % 6 == 5) " " else "a",
                        x = 40f + col * 5f,
                        y = y,
                        width = 4.5f,
                        height = 10f,
                        fontSize = 10f
                    )
                )
            }
        }
        // Shuffle input order to ensure Y-sort + sliding bucket handles arbitrary drawing order
        glyphs.reverse()

        val lines = extractor.reconstructLines(glyphs)
        assertEquals(lineCount, lines.size)
        assertTrue(lines.all { it.words.size == 10 })

        // Verify cooperative cancellation aborts reconstruction immediately
        var checks = 0
        var cancelled = false
        try {
            extractor.reconstructLines(glyphs) {
                checks++
                if (checks >= 2) throw CancellationException("Test cancel")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("reconstructLines must propagate CancellationException", cancelled)
    }

    @Test
    fun testReconstructLinesAndSegmenterPreserveLinkAnnotations() {
        val glyphs = mutableListOf<TextGlyph>()
        var x = 50f
        val y = 100f
        for (ch in "Visit CORE today") {
            glyphs.add(
                TextGlyph(
                    unicode = ch.toString(),
                    x = x,
                    y = y,
                    width = 6f,
                    height = 12f,
                    fontSize = 11f
                )
            )
            x += 6f
        }

        // "CORE" starts at x = 50 + 6*6 = 86, ends at 86 + 4*6 = 110
        val linkBoxes = listOf(
            PageLinkAnnotation(
                url = "https://core-reader.org",
                left = 84f,
                top = 86f,
                right = 112f,
                bottom = 104f
            )
        )

        val lines = extractor.reconstructLines(glyphs, linkAnnotations = linkBoxes)
        assertEquals(1, lines.size)
        assertEquals("https://core-reader.org", lines[0].words[1].linkUrl)

        val nodes = SpatialLayoutSegmenter().segmentPage(
            PageSpatialData(0, 600f, 800f, lines, linkAnnotations = linkBoxes),
            startingReadingOrder = 0
        )
        val para = nodes.single() as DocumentNode.Paragraph
        assertEquals("Visit CORE today", para.text)
        assertEquals(listOf(InlineLink(6, 10, "https://core-reader.org")), para.links)
    }

    @Test
    fun testExtractLinkAnnotationsFromRealPdfPage() {
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val link = PDAnnotationLink().apply {
                rectangle = PDRectangle(100f, 680f, 120f, 20f)
                action = PDActionURI().apply { uri = "https://example.org/docs" }
            }
            page.annotations.add(link)

            val extracted = extractor.extractLinkAnnotations(page, page.mediaBox)
            assertEquals(1, extracted.size)
            assertEquals("https://example.org/docs", extracted[0].url)
            assertEquals(100f, extracted[0].left, 0.1f)
            assertEquals(220f, extracted[0].right, 0.1f)
            // LETTER height is 792f; PDF Y 700 -> top 92, PDF Y 680 -> bottom 112
            assertEquals(792f - 700f, extracted[0].top, 0.1f)
            assertEquals(792f - 680f, extracted[0].bottom, 0.1f)
        }
    }
}
