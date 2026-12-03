package com.core.parser.pdf

import android.content.Context
import com.core.model.DocumentNode
import com.core.parser.api.DocumentSession
import com.core.parser.api.DocumentSessionTocEntry
import com.core.parser.api.PagedDocumentParser
import com.core.parser.api.ParserException
import com.core.parser.pdf.extractor.PdfBoxPageExtractor
import com.core.parser.pdf.extractor.PdfPageExtractor
import com.core.parser.pdf.layout.SpatialLayoutSegmenter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * High-fidelity PDF Document Parser implementation for CORE.
 * Decodes font CMaps, resolves kerning displacements, segments multi-column academic
 * papers via XY-Cut gutter projection, and reconstructs structured tables for TalkBack.
 * Implements [PagedDocumentParser] for temp-file-backed O(1) page-by-page streaming.
 *
 * @param context Optional Android [Context] to initialize PDFBox font & resource loaders.
 * @param pageExtractor Strategy for extracting spatial glyphs (defaults to [PdfBoxPageExtractor]).
 *                      Provides a direct hook for OCR fallback in the future.
 */
class PdfDocumentParser(
    private val context: Context? = null,
    private val pageExtractor: PdfPageExtractor = PdfBoxPageExtractor(),
    private val layoutSegmenter: SpatialLayoutSegmenter = SpatialLayoutSegmenter()
) : PagedDocumentParser {

    override val engineName: String = "PDF_PARSER"

    override val supportedMimeTypes: Set<String> = setOf(
        "application/pdf"
    )

    companion object {
        private val isResourceLoaderInitialized = AtomicBoolean(false)
        private const val STREAM_MIXED_MEMORY_LIMIT_BYTES = 8L * 1024L * 1024L
        private const val MAX_CACHED_PAGES = 12
        private const val MAX_TOC_DEPTH = 16
        private const val MAX_TOC_ENTRIES = 2000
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

    override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            initResourceLoader()

            var document: PDDocument? = null
            try {
                document = PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly())
                PdfDocumentSession(
                    document = document,
                    fileName = file.name
                )
            } catch (e: CancellationException) {
                try {
                    document?.close()
                } catch (_: Exception) {
                }
                throw e
            } catch (e: Exception) {
                try {
                    document?.close()
                } catch (_: Exception) {
                }
                throw ParserException("This PDF could not be opened.", e)
            }
        }

    override suspend fun parse(inputStream: InputStream): List<DocumentNode> = withContext(Dispatchers.IO) {
        initResourceLoader()

        var document: PDDocument? = null
        try {
            document = PDDocument.load(
                inputStream,
                MemoryUsageSetting.setupMixed(STREAM_MIXED_MEMORY_LIMIT_BYTES)
            )
            if (document.numberOfPages == 0) {
                return@withContext emptyList<DocumentNode>()
            }

            PdfDocumentSession(document = document, fileName = null).use { session ->
                val allNodes = mutableListOf<DocumentNode>()
                var currentReadingOrder = 0

                for (pageIndex in 0 until session.totalPages) {
                    currentCoroutineContext().ensureActive()
                    val pageNodes = session.loadPage(pageIndex)
                    val startIdx = if (pageIndex == 0 && pageNodes.firstOrNull() is DocumentNode.PageBreak) {
                        1
                    } else {
                        0
                    }
                    for (i in startIdx until pageNodes.size) {
                        allNodes.add(assignReadingOrder(pageNodes[i], currentReadingOrder++))
                    }
                }

                allNodes
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw ParserException("This PDF could not be opened.", e)
        } finally {
            try {
                document?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun assignReadingOrder(node: DocumentNode, order: Int): DocumentNode {
        return when (node) {
            is DocumentNode.Paragraph -> node.copy(readingOrder = order)
            is DocumentNode.Heading -> node.copy(readingOrder = order)
            is DocumentNode.ListItem -> node.copy(readingOrder = order)
            is DocumentNode.Link -> node.copy(readingOrder = order)
            is DocumentNode.Image -> node.copy(readingOrder = order)
            is DocumentNode.Table -> node.copy(readingOrder = order)
            is DocumentNode.PageBreak -> node.copy(readingOrder = order)
        }
    }

    /**
     * Thread-safe, temp-file-backed paged reading session over a single [PDDocument].
     * Reuses PDFBox stripper buffers across pages and maintains a bounded LRU cache.
     */
    private inner class PdfDocumentSession(
        private val document: PDDocument,
        @Suppress("unused") private val fileName: String?
    ) : DocumentSession {

        override val engineName: String = this@PdfDocumentParser.engineName
        override val totalPages: Int = maxOf(1, document.numberOfPages)

        private val sessionLock = Any()
        private var isClosed = false
        private val stripperHolder = PdfBoxPageExtractor.createSessionStripperHolder()

        private val pageCache = object : LinkedHashMap<Int, List<DocumentNode>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<DocumentNode>>?): Boolean {
                return size > MAX_CACHED_PAGES
            }
        }

        override val tocOutline: List<DocumentSessionTocEntry> by lazy {
            synchronized(sessionLock) {
                if (isClosed) return@synchronized emptyList()
                extractTocOutline()
            }
        }

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> = withContext(Dispatchers.IO) {
            if (pageIndex !in 0 until totalPages) {
                throw IndexOutOfBoundsException("pageIndex=$pageIndex out of bounds for totalPages=$totalPages")
            }
            val ctx = currentCoroutineContext()
            ctx.ensureActive()

            synchronized(sessionLock) {
                check(!isClosed) { "DocumentSession is already closed." }
                pageCache[pageIndex]?.let { return@withContext it }

                ctx.ensureActive()
                val nodes = mutableListOf<DocumentNode>()
                nodes.add(
                    DocumentNode.PageBreak(
                        readingOrder = 0,
                        pageNumber = pageIndex + 1,
                        totalPages = totalPages
                    )
                )

                if (pageIndex < document.numberOfPages) {
                    val pageData = if (pageExtractor is PdfBoxPageExtractor) {
                        pageExtractor.extractPage(
                            document = document,
                            pageIndex = pageIndex,
                            stripperHolder = stripperHolder,
                            checkCancelled = { ctx.ensureActive() }
                        )
                    } else {
                        pageExtractor.extractPage(document, pageIndex)
                    }

                    ctx.ensureActive()
                    val pageNodes = layoutSegmenter.segmentPage(pageData, startingReadingOrder = 1)
                    if (pageNodes.isEmpty()) {
                        val page = document.getPage(pageIndex)
                        val placeholderText = if (hasImageXObjects(page)) {
                            "Page ${pageIndex + 1} appears to contain scanned images with no embedded text. Open Scan tab to run OCR."
                        } else {
                            "Page ${pageIndex + 1} appears to contain no embedded text. Open Scan tab to run OCR."
                        }
                        nodes.add(
                            DocumentNode.Paragraph(
                                readingOrder = 1,
                                text = placeholderText
                            )
                        )
                    } else {
                        nodes.addAll(pageNodes)
                    }
                }

                val immutableResult = nodes.toList()
                pageCache[pageIndex] = immutableResult
                immutableResult
            }
        }

        override fun close() {
            synchronized(sessionLock) {
                if (isClosed) return
                isClosed = true
                pageCache.clear()
                try {
                    document.close()
                } catch (_: Exception) {
                }
            }
        }

        private fun hasImageXObjects(page: PDPage): Boolean {
            return try {
                val resources = page.resources ?: return false
                val xObjectNames = resources.xObjectNames ?: return false
                xObjectNames.any { name ->
                    try {
                        resources.isImageXObject(name)
                    } catch (_: Exception) {
                        false
                    }
                }
            } catch (_: Exception) {
                false
            }
        }

        private fun extractTocOutline(): List<DocumentSessionTocEntry> {
            val outline = try {
                document.documentCatalog?.documentOutline
            } catch (_: Exception) {
                null
            } ?: return emptyList()

            if (document.numberOfPages <= 0) return emptyList()

            val pageIndexByCos = HashMap<COSDictionary, Int>(document.numberOfPages)
            var idx = 0
            for (page in document.pages) {
                pageIndexByCos[page.cosObject] = idx++
            }

            val entries = mutableListOf<DocumentSessionTocEntry>()
            val visited = HashSet<COSDictionary>()

            fun traverse(items: Iterable<PDOutlineItem>, level: Int) {
                if (level > MAX_TOC_DEPTH || entries.size >= MAX_TOC_ENTRIES) return
                for (item in items) {
                    if (entries.size >= MAX_TOC_ENTRIES) break
                    val cos = item.cosObject
                    if (!visited.add(cos)) continue

                    val title = try {
                        item.title?.trim()
                    } catch (_: Exception) {
                        null
                    }
                    if (!title.isNullOrEmpty()) {
                        val pageIdx = resolveOutlinePageIndex(item, pageIndexByCos)
                        if (pageIdx != null && pageIdx in 0 until totalPages) {
                            entries.add(
                                DocumentSessionTocEntry(
                                    title = title,
                                    pageNumber = pageIdx + 1,
                                    level = level
                                )
                            )
                        }
                    }

                    val children = try {
                        item.children()
                    } catch (_: Exception) {
                        null
                    }
                    if (children != null) {
                        traverse(children, level + 1)
                    }
                }
            }

            try {
                traverse(outline.children(), level = 1)
            } catch (_: Exception) {
                // Ignore malformed outline trees and return entries collected safely so far
            }
            return entries
        }

        private fun resolveOutlinePageIndex(
            item: PDOutlineItem,
            pageIndexByCos: Map<COSDictionary, Int>
        ): Int? {
            try {
                val destPage = item.findDestinationPage(document)
                if (destPage != null) {
                    pageIndexByCos[destPage.cosObject]?.let { return it }
                }
            } catch (_: Exception) {
            }

            try {
                val rawDest = item.destination ?: (item.action as? PDActionGoTo)?.destination
                if (rawDest is PDPageDestination) {
                    rawDest.page?.cosObject?.let { cos ->
                        pageIndexByCos[cos]?.let { return it }
                    }
                    val retrieved = rawDest.retrievePageNumber()
                    if (retrieved in 0 until document.numberOfPages) {
                        return retrieved
                    }
                }
            } catch (_: Exception) {
            }

            return null
        }
    }
}
