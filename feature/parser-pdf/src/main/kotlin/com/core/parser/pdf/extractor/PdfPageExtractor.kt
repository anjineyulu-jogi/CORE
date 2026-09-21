package com.core.parser.pdf.extractor

import com.core.parser.pdf.model.PageSpatialData
import com.tom_roush.pdfbox.pdmodel.PDDocument

/**
 * Strategy contract for extracting spatial primitives from a PDF page.
 * Allows seamless plugging of vector engines (PDFBox) and future OCR engines (ML Kit)
 * without altering the downstream layout or node-generation algorithms.
 */
interface PdfPageExtractor {
    /**
     * Extracts spatial lines, words, and bounding coordinates for a given page index.
     *
     * @param document The loaded PDFBox [PDDocument].
     * @param pageIndex 0-based page index.
     * @return [PageSpatialData] containing extracted lines and geometry.
     */
    fun extractPage(document: PDDocument, pageIndex: Int): PageSpatialData
}
