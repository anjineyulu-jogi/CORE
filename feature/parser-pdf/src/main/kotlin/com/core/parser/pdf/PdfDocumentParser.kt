package com.core.parser.pdf

import android.content.Context
import com.core.model.DocumentNode
import com.core.parser.api.DocumentParser
import com.core.parser.api.ParserException
import com.core.parser.pdf.extractor.PdfBoxPageExtractor
import com.core.parser.pdf.extractor.PdfPageExtractor
import com.core.parser.pdf.layout.SpatialLayoutSegmenter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * High-fidelity PDF Document Parser implementation for CORE.
 * Decodes font CMaps, resolves kerning displacements, segments multi-column academic
 * papers via XY-Cut gutter projection, and reconstructs structured tables for TalkBack.
 *
 * @param context Optional Android [Context] to initialize PDFBox font & resource loaders.
 * @param pageExtractor Strategy for extracting spatial glyphs (defaults to [PdfBoxPageExtractor]).
 *                      Provides a direct hook for OCR fallback in the future.
 */
class PdfDocumentParser(
    private val context: Context? = null,
    private val pageExtractor: PdfPageExtractor = PdfBoxPageExtractor(),
    private val layoutSegmenter: SpatialLayoutSegmenter = SpatialLayoutSegmenter()
) : DocumentParser {

    override val engineName: String = "PDF_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "application/pdf"
    )

    companion object {
        private val isResourceLoaderInitialized = AtomicBoolean(false)
    }

    init {
        initResourceLoader()
    }

    private fun initResourceLoader() {
        if (context != null && !isResourceLoaderInitialized.get()) {
            try {
                PDFBoxResourceLoader.init(context.applicationContext)
                isResourceLoaderInitialized.set(true)
            } catch (_: Throwable) {
                // PDFBox may already be initialized or running in unit test environment
            }
        }
    }

    override fun canParse(mimeType: String): Boolean {
        return mimeType.equals("application/pdf", ignoreCase = true)
    }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        initResourceLoader()

        var document: PDDocument? = null
        try {
            document = PDDocument.load(inputStream)
            if (document.numberOfPages == 0) {
                return@withContext emptyList<DocumentNode>()
            }

            val allNodes = mutableListOf<DocumentNode>()
            var currentReadingOrder = 0

            for (pageIndex in 0 until document.numberOfPages) {
                currentCoroutineContext().ensureActive()
                if (pageIndex > 0) {
                    allNodes.add(
                        DocumentNode.PageBreak(
                            readingOrder = currentReadingOrder++,
                            pageNumber = pageIndex + 1,
                            totalPages = document.numberOfPages
                        )
                    )
                }
                val pageData = pageExtractor.extractPage(document, pageIndex)
                val pageNodes = layoutSegmenter.segmentPage(pageData, currentReadingOrder)
                allNodes.addAll(pageNodes)
                currentReadingOrder += pageNodes.size
            }

            allNodes
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ParserException("Failed to parse PDF document: ${e.message}", e)
        } finally {
            try {
                document?.close()
            } catch (_: Exception) {}
        }
    }
}
