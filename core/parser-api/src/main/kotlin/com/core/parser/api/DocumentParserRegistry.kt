package com.core.parser.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import com.core.model.DocumentNode

/**
 * Registry and dispatcher for resolving and executing document parsers based on MIME types.
 * Strictly guarantees that parsing execution occurs on [Dispatchers.IO].
 */
class DocumentParserRegistry(
    private val parsers: List<DocumentParser>
) {
    /**
     * Resolves the appropriate parser for the provided MIME type or throws [ParserException].
     */
    fun getParser(mimeType: String): DocumentParser {
        return parsers.firstOrNull { it.canParse(mimeType) }
            ?: throw ParserException("No registered parser found for MIME type: $mimeType. Available engines: ${parsers.map { it.engineName }}")
    }

    /**
     * Convenience method to dispatch document extraction with guaranteed [Dispatchers.IO] execution.
     */
    suspend fun parseDocument(mimeType: String, inputStream: InputStream): List<DocumentNode> {
        val parser = getParser(mimeType)
        return withContext(Dispatchers.IO) {
            parser.parse(inputStream)
        }
    }
}
