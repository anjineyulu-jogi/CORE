package com.core.parser.api

import com.core.model.DocumentNode
import java.io.InputStream

/**
 * Standard contract for document parsing engines.
 * Implementations must execute extraction strictly on background threads (Dispatchers.IO).
 */
interface DocumentParser {
    /**
     * Unique identifier for the parser engine (e.g., "PDF_PARSER", "DOCX_PARSER").
     */
    val engineName: String

    /**
     * Set of MIME types supported by this parser.
     */
    val supportedMimeTypes: Set<String>

    /**
     * Evaluates whether this parser can process the given MIME type or file name.
     */
    fun canParse(mimeType: String): Boolean

    /**
     * Extracts semantic tags and constructs a sequential list of [DocumentNode] items.
     * Must be called in a coroutine context, ideally Dispatchers.IO.
     *
     * @param inputStream Stream containing the document binary data.
     * @return Ordered list of [DocumentNode] items representing the document structure.
     */
    suspend fun parse(inputStream: InputStream): List<DocumentNode>
}
