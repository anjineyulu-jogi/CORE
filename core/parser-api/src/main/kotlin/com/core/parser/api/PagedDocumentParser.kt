package com.core.parser.api

import com.core.model.DocumentNode
import java.io.Closeable
import java.io.File

/**
 * Table-of-contents entry exposed by a paged [DocumentSession].
 * [pageNumber] is 1-based.
 */
data class DocumentSessionTocEntry(
    val title: String,
    val pageNumber: Int,
    val level: Int = 1
)

/**
 * Streaming/paged reading session backed by a local [File].
 * Page indices are 0-based (`0 until totalPages`).
 */
interface DocumentSession : Closeable {
    val engineName: String
    val totalPages: Int
    val pageTitles: List<String> get() = emptyList()
    val tocOutline: List<DocumentSessionTocEntry> get() = emptyList()

    /**
     * Loads the semantic [DocumentNode] list for the 0-based [pageIndex].
     * Returned nodes start with [DocumentNode.PageBreak] (`readingOrder = 0`,
     * `pageNumber = pageIndex + 1`, `totalPages = totalPages`).
     */
    suspend fun loadPage(pageIndex: Int): List<DocumentNode>
}

/**
 * Extension of [DocumentParser] supporting O(1) or indexed page-by-page loading
 * over a local [File] without materializing the entire document in memory.
 */
interface PagedDocumentParser : DocumentParser {
    suspend fun openSession(file: File, mediaCacheDir: File? = null): DocumentSession
}
