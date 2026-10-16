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
     * Sniffs magic bytes from [inputStream] if [mimeType] is generic octet-stream or unknown.
     */
    suspend fun parseDocument(mimeType: String, inputStream: InputStream): List<DocumentNode> {
        return withContext(ioDispatcher) {
            val bis = if (inputStream.markSupported()) inputStream else java.io.BufferedInputStream(inputStream)
            val parser = resolveParser(mimeType, bis)
            parser.parse(bis)
        }
    }

    private fun resolveParser(mimeType: String, stream: InputStream): DocumentParser {
        // If known supported MIME type (and not octet-stream), use standard resolution
        if (mimeType.isNotBlank() && mimeType != "application/octet-stream" && parsers.any { it.canParse(mimeType) }) {
            return getParser(mimeType)
        }

        // Sniff magic bytes if stream supports marking
        if (stream.markSupported()) {
            stream.mark(16)
            val header = ByteArray(8)
            val read = stream.read(header)
            stream.reset()
            if (read >= 4) {
                // PDF: %PDF (0x25, 0x50, 0x44, 0x46)
                if (header[0] == 0x25.toByte() && header[1] == 0x50.toByte() && header[2] == 0x44.toByte() && header[3] == 0x46.toByte()) {
                    val pdfParser = parsers.firstOrNull { it.canParse("application/pdf") }
                    if (pdfParser != null) return pdfParser
                }
                // Zip/DOCX/XLSX: PK\x03\x04 (0x50, 0x4B, 0x03, 0x04)
                if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() && header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) {
                    if (mimeType.contains("sheet", ignoreCase = true) || mimeType.contains("excel", ignoreCase = true) || mimeType.endsWith(".xlsx", ignoreCase = true)) {
                        val xlsxParser = parsers.firstOrNull { it.canParse("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") }
                        if (xlsxParser != null) return xlsxParser
                    }
                    val docxParser = parsers.firstOrNull { it.canParse("application/vnd.openxmlformats-officedocument.wordprocessingml.document") }
                    if (docxParser != null) return docxParser
                }
                // OLE/DOC: 0xD0, 0xCF, 0x11, 0xE0
                if (header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte() && header[2] == 0x11.toByte() && header[3] == 0xE0.toByte()) {
                    val docParser = parsers.firstOrNull { it.canParse("application/msword") }
                    if (docParser != null) return docParser
                }
            }
        }

        return getParser(mimeType)
    }
}
