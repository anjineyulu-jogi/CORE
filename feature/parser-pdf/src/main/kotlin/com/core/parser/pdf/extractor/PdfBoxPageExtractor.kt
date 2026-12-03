package com.core.parser.pdf.extractor

import com.core.parser.pdf.model.PageLinkAnnotation
import com.core.parser.pdf.model.PageSpatialData
import com.core.parser.pdf.model.TextGlyph
import com.core.parser.pdf.model.TextLine
import com.core.parser.pdf.model.TextWord
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.Writer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * High-precision vector text and glyph extractor using PDFBox-Android.
 * Decodes subsetted font CMaps, resolves kerning space offsets, captures
 * exact bounding box coordinates for each glyph, and matches URI link annotations.
 */
class PdfBoxPageExtractor : PdfPageExtractor {

    override fun extractPage(document: PDDocument, pageIndex: Int): PageSpatialData {
        return extractPage(
            document = document,
            pageIndex = pageIndex,
            stripperHolder = null,
            checkCancelled = NO_OP_CANCEL_CHECK
        )
    }

    /**
     * Extracts spatial lines, words, and link annotations using an optional per-session
     * [stripperHolder] and cooperative [checkCancelled] callback.
     */
    internal fun extractPage(
        document: PDDocument,
        pageIndex: Int,
        stripperHolder: SessionStripperHolder? = null,
        checkCancelled: () -> Unit = NO_OP_CANCEL_CHECK
    ): PageSpatialData {
        checkCancelled()
        val page = document.getPage(pageIndex)
        val box = page.cropBox ?: page.mediaBox
        val pageWidth = box.width
        val pageHeight = box.height

        val linkAnnotations = extractLinkAnnotations(page, box)
        if (!page.hasContents()) {
            return PageSpatialData(
                pageIndex = pageIndex,
                pageWidth = pageWidth,
                pageHeight = pageHeight,
                lines = emptyList(),
                linkAnnotations = linkAnnotations
            )
        }

        val glyphCollector = stripperHolder?.getOrCreate() ?: GlyphCollectingStripper()
        val rawGlyphs = glyphCollector.collectPageGlyphs(document, pageIndex + 1, checkCancelled)
        checkCancelled()

        val lines = reconstructLines(rawGlyphs, linkAnnotations, checkCancelled)

        return PageSpatialData(
            pageIndex = pageIndex,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            lines = lines,
            linkAnnotations = linkAnnotations
        )
    }

    internal fun extractLinkAnnotations(page: PDPage, box: PDRectangle): List<PageLinkAnnotation> {
        // Only apply direct box coordinate mapping on unrotated pages where PDF and display axes align.
        val normalizedRotation = ((page.rotation % 360) + 360) % 360
        if (normalizedRotation != 0) return emptyList()

        val annotations = try {
            page.annotations
        } catch (_: Exception) {
            return emptyList()
        }
        if (annotations.isEmpty()) return emptyList()

        val links = mutableListOf<PageLinkAnnotation>()
        for (annotation in annotations) {
            if (annotation !is PDAnnotationLink) continue
            val action = annotation.action as? PDActionURI ?: continue
            val uri = action.uri?.trim() ?: continue
            if (uri.isEmpty()) continue
            val rect = annotation.rectangle ?: continue

            val left = rect.lowerLeftX - box.lowerLeftX
            val right = rect.upperRightX - box.lowerLeftX
            val top = box.upperRightY - rect.upperRightY
            val bottom = box.upperRightY - rect.lowerLeftY
            if (right <= left || bottom <= top) continue

            links.add(
                PageLinkAnnotation(
                    url = uri,
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom
                )
            )
        }
        return links
    }

    /**
     * Reconstructs glyphs into distinct visual lines and words with accurate spacing
     * using a Y-sorted sliding-bucket algorithm in O(N log N) time.
     */
    internal fun reconstructLines(
        glyphs: List<TextGlyph>,
        linkAnnotations: List<PageLinkAnnotation> = emptyList(),
        checkCancelled: () -> Unit = NO_OP_CANCEL_CHECK
    ): List<TextLine> {
        if (glyphs.isEmpty()) return emptyList()

        val sortedGlyphs = glyphs.sortedWith(compareBy({ it.y }, { it.x }))
        var maxGlyphHeight = 0f
        for (i in sortedGlyphs.indices) {
            if ((i and 63) == 0) checkCancelled()
            val h = sortedGlyphs[i].height
            if (h > maxGlyphHeight) maxGlyphHeight = h
        }

        // Sliding window of active Y-bands: once glyph.y exceeds bucket.anchorY + maxTolerance,
        // no subsequent glyph in Y-sorted order can ever match that bucket.
        val allBuckets = ArrayList<LineClusterBucket>()
        val activeBuckets = ArrayList<LineClusterBucket>()

        for (i in sortedGlyphs.indices) {
            if ((i and 63) == 0) checkCancelled()
            val glyph = sortedGlyphs[i]
            var matchedBucket: LineClusterBucket? = null

            var writeIdx = 0
            for (readIdx in activeBuckets.indices) {
                val bucket = activeBuckets[readIdx]
                val maxPossibleTolerance = max(bucket.anchorHeight, maxGlyphHeight) * 0.45f
                if (glyph.y - bucket.anchorY > maxPossibleTolerance) {
                    continue
                }
                activeBuckets[writeIdx++] = bucket
                if (matchedBucket == null) {
                    val tolerance = max(bucket.anchorHeight, glyph.height) * 0.45f
                    if (abs(bucket.anchorY - glyph.y) <= tolerance) {
                        matchedBucket = bucket
                    }
                }
            }
            if (writeIdx < activeBuckets.size) {
                activeBuckets.subList(writeIdx, activeBuckets.size).clear()
            }

            if (matchedBucket != null) {
                matchedBucket.glyphs.add(glyph)
            } else {
                val newBucket = LineClusterBucket(
                    anchorY = glyph.y,
                    anchorHeight = glyph.height,
                    glyphs = ArrayList<TextGlyph>().apply { add(glyph) }
                )
                allBuckets.add(newBucket)
                activeBuckets.add(newBucket)
            }
        }

        val resultLines = ArrayList<TextLine>(allBuckets.size)
        val currentWordChars = StringBuilder()
        val words = ArrayList<TextWord>()

        for (bucketIdx in allBuckets.indices) {
            if ((bucketIdx and 15) == 0) checkCancelled()
            val cluster = allBuckets[bucketIdx].glyphs
            cluster.sortBy { it.x }

            words.clear()
            currentWordChars.setLength(0)
            var wordStartX = 0f
            var wordStartY = 0f
            var wordHeight = 0f
            var wordFontSize = 0f
            var wordIsBold = false
            var wordIsItalic = false
            var lastCharRight = 0f

            fun flushWord() {
                if (currentWordChars.isNotEmpty()) {
                    val wordStr = currentWordChars.toString().trim()
                    if (wordStr.isNotEmpty()) {
                        val wordWidth = max(0f, lastCharRight - wordStartX)
                        val matchedUrl = findMatchingLinkUrl(
                            x = wordStartX,
                            y = wordStartY,
                            width = wordWidth,
                            height = wordHeight,
                            linkAnnotations = linkAnnotations
                        )
                        words.add(
                            TextWord(
                                text = wordStr,
                                x = wordStartX,
                                y = wordStartY,
                                width = wordWidth,
                                height = wordHeight,
                                fontSize = wordFontSize,
                                isBold = wordIsBold,
                                isItalic = wordIsItalic,
                                linkUrl = matchedUrl
                            )
                        )
                    }
                    currentWordChars.setLength(0)
                }
            }

            fun flushLine() {
                flushWord()
                if (words.isNotEmpty()) {
                    val lineText = words.joinToString(" ") { it.text }
                        .replace(WHITESPACE_RUN_REGEX, " ")
                        .trim()
                    val lineX = words.first().x
                    var minY = Float.POSITIVE_INFINITY
                    var maxH = 0f
                    var fontSizeSum = 0.0
                    var boldCount = 0
                    var italicCount = 0
                    for (w in words) {
                        if (w.y < minY) minY = w.y
                        if (w.height > maxH) maxH = w.height
                        fontSizeSum += w.fontSize
                        if (w.isBold) boldCount++
                        if (w.isItalic) italicCount++
                    }
                    val lineY = if (minY.isFinite()) minY else 0f
                    val lineRight = words.last().right
                    val lineWidth = max(0f, lineRight - lineX)
                    val avgFontSize = (fontSizeSum / words.size).toFloat()
                    val isLineBold = boldCount >= (words.size / 2)
                    val isLineItalic = italicCount >= (words.size / 2)

                    resultLines.add(
                        TextLine(
                            words = ArrayList(words),
                            text = lineText,
                            x = lineX,
                            y = lineY,
                            width = lineWidth,
                            height = maxH,
                            avgFontSize = avgFontSize,
                            isBold = isLineBold,
                            isItalic = isLineItalic
                        )
                    )
                    words.clear()
                }
            }

            for (glyph in cluster) {
                // 1. Explicit whitespace glyph from PDF (e.g. space, non-breaking space, tab)
                if (glyph.isWhitespace) {
                    flushWord()
                    lastCharRight = max(lastCharRight, glyph.right)
                    continue
                }

                // 2. Multi-character chunk that contains internal whitespace
                if (glyph.unicode.contains(' ') || glyph.unicode.contains('\u00A0')) {
                    val tokens = glyph.unicode.split(NBSP_OR_SPACE_REGEX)
                    for ((index, token) in tokens.withIndex()) {
                        if (token.isEmpty()) continue
                        if (index > 0) {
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
                        currentWordChars.append(token)
                    }
                    lastCharRight = glyph.right
                    continue
                }

                // 3. Single glyph / ligature: Check distance from previous character
                val gap = if (lastCharRight > 0f) glyph.x - lastCharRight else 0f
                val gutterThreshold = max(glyph.fontSize * 1.6f, 18.0f)

                val spaceThreshold = if (glyph.spaceWidth > 0f) {
                    max(glyph.spaceWidth * 0.35f, 0.9f)
                } else {
                    max(glyph.fontSize * 0.12f, 0.9f)
                }

                val isColumnGutter = words.isNotEmpty() && gap > gutterThreshold
                val isNewWord = currentWordChars.isNotEmpty() && gap >= spaceThreshold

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
                lastCharRight = glyph.right
            }
            flushLine()
        }

        return resultLines
    }

    private fun findMatchingLinkUrl(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        linkAnnotations: List<PageLinkAnnotation>
    ): String? {
        if (linkAnnotations.isEmpty()) return null
        val centerX = x + (width / 2f)
        val midY = y - (height * 0.35f)
        for (link in linkAnnotations) {
            val matchesX = centerX >= (link.left - 2f) && centerX <= (link.right + 2f)
            if (!matchesX) continue
            val matchesMidY = midY >= (link.top - 4f) && midY <= (link.bottom + 4f)
            val matchesBaselineY = y >= (link.top - 4f) && y <= (link.bottom + 4f)
            if (matchesMidY || matchesBaselineY) {
                return link.url
            }
        }
        return null
    }

    private class LineClusterBucket(
        val anchorY: Float,
        val anchorHeight: Float,
        val glyphs: MutableList<TextGlyph>
    )

    internal class GlyphCollectingStripper : PDFTextStripper() {
        private val collectedGlyphs = ArrayList<TextGlyph>(512)
        private var checkCancelled: () -> Unit = NO_OP_CANCEL_CHECK
        private var glyphCounter = 0

        init {
            sortByPosition = false // Multi-column aware spatial sorting is performed downstream
        }

        fun collectPageGlyphs(
            document: PDDocument,
            oneBasedPage: Int,
            cancellationCheck: () -> Unit
        ): List<TextGlyph> {
            startPage = oneBasedPage
            endPage = oneBasedPage
            collectedGlyphs.clear()
            glyphCounter = 0
            checkCancelled = cancellationCheck
            return try {
                writeText(document, NULL_WRITER)
                ArrayList(collectedGlyphs)
            } finally {
                collectedGlyphs.clear()
                checkCancelled = NO_OP_CANCEL_CHECK
            }
        }

        override fun processTextPosition(text: TextPosition) {
            if ((glyphCounter++ and 63) == 0) {
                checkCancelled()
            }
            val unicode = text.unicode
            if (unicode.isNullOrEmpty()) return

            val fontName = text.font?.name?.lowercase(Locale.ROOT) ?: ""
            val isBold = fontName.contains("bold") ||
                fontName.contains("black") ||
                fontName.contains("heavy") ||
                fontName.contains("semibold")
            val isItalic = fontName.contains("italic") || fontName.contains("oblique")
            val spaceWidth = text.widthOfSpace

            collectedGlyphs.add(
                TextGlyph(
                    unicode = unicode,
                    x = text.xDirAdj,
                    y = text.yDirAdj,
                    width = text.widthDirAdj,
                    height = text.heightDir,
                    fontSize = text.fontSizeInPt,
                    spaceWidth = spaceWidth,
                    isBold = isBold,
                    isItalic = isItalic
                )
            )
        }
    }

    internal class SessionStripperHolder {
        private var stripper: GlyphCollectingStripper? = null

        fun getOrCreate(): GlyphCollectingStripper {
            return stripper ?: GlyphCollectingStripper().also { stripper = it }
        }
    }

    internal companion object {
        private val NO_OP_CANCEL_CHECK: () -> Unit = {}
        private val WHITESPACE_RUN_REGEX = Regex("\\s+")
        private val NBSP_OR_SPACE_REGEX = Regex("[\\s\\u00A0]+")

        private val NULL_WRITER: Writer = object : Writer() {
            override fun write(cbuf: CharArray, off: Int, len: Int) = Unit
            override fun flush() = Unit
            override fun close() = Unit
        }

        internal fun createSessionStripperHolder(): SessionStripperHolder = SessionStripperHolder()
    }
}
