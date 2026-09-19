package com.core.parser.api

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import com.core.model.DocumentNode

/**
 * Registry and dispatcher for resolving and executing document parsers based on MIME types.
 * Strictly guarantees that parsing execution occurs on [ioDispatcher].
 */
class DocumentParserRegistry(
    private val parsers: List<DocumentParser>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /**
     * Resolves the appropriate parser for the provided MIME type or throws [ParserException].
     */
    fun getParser(mimeType: String): DocumentParser {
        return parsers.firstOrNull { it.canParse(mimeType) }
            ?: throw ParserException("No registered parser found for MIME type: $mimeType. Available engines: ${parsers.map { it.engineName }}")
    }

    /**
     * Convenience method to dispatch document extraction with guaranteed [ioDispatcher] execution.
     */
    suspend fun parseDocument(mimeType: String, inputStream: InputStream): List<DocumentNode> {
        val parser = getParser(mimeType)
        return withContext(ioDispatcher) {
            parser.parse(inputStream)
        }
    }
}
