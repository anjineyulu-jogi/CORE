package com.core.parser.api

import com.core.model.DocumentNode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Registry and dispatcher for resolving and executing document parsers based on magic bytes,
 * file extensions, and MIME types.
 * Strictly guarantees that parsing and session opening occur on [ioDispatcher].
 */
class DocumentParserRegistry(
    private val parsers: List<DocumentParser>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /**
     * Resolves the appropriate parser for the provided MIME type or throws [ParserException].
     */
    fun getParser(mimeType: String): DocumentParser {
        return findParserByMimeType(mimeType)
            ?: throw ParserException("This file type cannot be opened.")
    }

    /**
     * Convenience method to dispatch document extraction with guaranteed [ioDispatcher] execution.
     * Sniffs magic bytes from [inputStream] before trusting weak/generic MIME types,
     * falling back to [fileName] extension inference and then [mimeType].
     */
    suspend fun parseDocument(
        mimeType: String,
        inputStream: InputStream,
        fileName: String? = null
    ): List<DocumentNode> {
        return withContext(ioDispatcher) {
            val bis = if (inputStream.markSupported()) {
                inputStream
            } else {
                BufferedInputStream(inputStream, SNIFF_BUFFER_BYTES)
            }
            val parser = resolveParser(mimeType, bis, fileName)
            parser.parse(bis)
        }
    }

    /**
     * Opens a [DocumentSession] for [file] if the resolved parser implements [PagedDocumentParser];
     * otherwise returns `null` so callers can fall back to [parseFile].
     */
    suspend fun openSession(
        file: File,
        mimeType: String,
        fileName: String? = file.name,
        mediaCacheDir: File? = null
    ): DocumentSession? {
        return withContext(ioDispatcher) {
            val parser = BufferedInputStream(FileInputStream(file), SNIFF_BUFFER_BYTES).use { bis ->
                resolveParser(mimeType, bis, fileName)
            }
            if (parser is PagedDocumentParser) {
                parser.openSession(file, mediaCacheDir)
            } else {
                null
            }
        }
    }

    /**
     * Parses [file] completely on [ioDispatcher] using magic-byte + [fileName] + [mimeType] resolution.
     */
    suspend fun parseFile(
        file: File,
        mimeType: String,
        fileName: String? = file.name
    ): List<DocumentNode> {
        return withContext(ioDispatcher) {
            BufferedInputStream(FileInputStream(file), SNIFF_BUFFER_BYTES).use { bis ->
                val parser = resolveParser(mimeType, bis, fileName)
                parser.parse(bis)
            }
        }
    }

    private fun resolveParser(
        mimeType: String,
        stream: InputStream,
        fileName: String? = null
    ): DocumentParser {
        // 1. ALWAYS sniff magic bytes first before trusting weak/generic (or mislabeled) MIME types.
        if (stream.markSupported()) {
            sniffMagicBytes(stream, mimeType, fileName)?.let { return it }
        }

        // 2. For weak/generic MIME types, prefer fileName extension inference before MIME type.
        if (isWeakOrGenericMimeType(mimeType)) {
            findParserByFileName(fileName)?.let { return it }
            findParserByMimeType(mimeType)?.let { return it }
        } else {
            findParserByMimeType(mimeType)?.let { return it }
            findParserByFileName(fileName)?.let { return it }
        }

        throw ParserException("This file type cannot be opened.")
    }

    private fun sniffMagicBytes(
        stream: InputStream,
        mimeType: String,
        fileName: String?
    ): DocumentParser? {
        stream.mark(SNIFF_BUFFER_BYTES)
        var resetDone = false
        try {
            val header = ByteArray(8)
            val headerRead = readUpTo(stream, header, 0, header.size)
            if (headerRead < 4) {
                return null
            }

            // PDF: %PDF (0x25, 0x50, 0x44, 0x46)
            if (header[0] == 0x25.toByte() &&
                header[1] == 0x50.toByte() &&
                header[2] == 0x44.toByte() &&
                header[3] == 0x46.toByte()
            ) {
                stream.reset()
                resetDone = true
                return parsers.firstOrNull { it.canParse(PDF_MIME) }
            }

            // ZIP container (DOCX / XLSX / XLSM): PK\x03\x04 (0x50, 0x4B, 0x03, 0x04)
            if (header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
            ) {
                val peekBuf = ByteArray(SNIFF_BUFFER_BYTES)
                System.arraycopy(header, 0, peekBuf, 0, headerRead)
                val extraRead = readUpTo(stream, peekBuf, headerRead, SNIFF_BUFFER_BYTES - headerRead)
                val totalPeeked = headerRead + extraRead
                stream.reset()
                resetDone = true

                return resolveZipContainerParser(peekBuf, totalPeeked, mimeType, fileName)
            }

            // OLE2 Compound Document (.xls or legacy .doc): 0xD0, 0xCF, 0x11, 0xE0
            if (header[0] == 0xD0.toByte() &&
                header[1] == 0xCF.toByte() &&
                header[2] == 0x11.toByte() &&
                header[3] == 0xE0.toByte()
            ) {
                stream.reset()
                resetDone = true
                val lowerName = fileName?.lowercase().orEmpty()
                val lowerMime = mimeType.lowercase()
                val looksLikeXls = lowerName.endsWith(".xls") ||
                    lowerMime.contains("excel") ||
                    lowerMime.contains("sheet")
                if (looksLikeXls) {
                    val xlsParser = parsers.firstOrNull {
                        it.canParse(XLS_MIME) || it.canParse(".xls")
                    }
                    if (xlsParser != null) return xlsParser
                }
                throw ParserException(
                    "Legacy binary .doc format is not supported. Please convert to .docx or .pdf."
                )
            }

            return null
        } finally {
            if (!resetDone) {
                stream.reset()
            }
        }
    }

    private fun resolveZipContainerParser(
        peekBytes: ByteArray,
        length: Int,
        mimeType: String,
        fileName: String?
    ): DocumentParser? {
        var foundWorkbook = false
        var foundWordDoc = false

        try {
            ZipInputStream(ByteArrayInputStream(peekBytes, 0, length)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.lowercase()
                    if (name == "xl/workbook.xml" || name.startsWith("xl/")) {
                        foundWorkbook = true
                        break
                    }
                    if (name == "word/document.xml" || name.startsWith("word/")) {
                        foundWordDoc = true
                        break
                    }
                    entry = zis.nextEntry
                }
            }
        } catch (_: Exception) {
            // Buffer may end mid-entry at 64 KB; fall back to metadata hints below.
        }

        if (foundWorkbook) {
            parsers.firstOrNull { it.canParse(XLSX_MIME) || it.canParse(".xlsx") }?.let { return it }
        }
        if (foundWordDoc) {
            parsers.firstOrNull { it.canParse(DOCX_MIME) || it.canParse(".docx") }?.let { return it }
        }

        val lowerName = fileName?.lowercase().orEmpty()
        val lowerMime = mimeType.lowercase()
        val hintsSpreadsheet = lowerName.endsWith(".xlsx") ||
            lowerName.endsWith(".xlsm") ||
            lowerMime.contains("sheet") ||
            lowerMime.contains("excel") ||
            lowerMime.endsWith(".xlsx") ||
            lowerMime.endsWith(".xlsm")

        if (hintsSpreadsheet) {
            parsers.firstOrNull { it.canParse(XLSX_MIME) || it.canParse(".xlsx") }?.let { return it }
        }

        return parsers.firstOrNull { it.canParse(DOCX_MIME) || it.canParse(".docx") }
            ?: parsers.firstOrNull { it.canParse(XLSX_MIME) || it.canParse(".xlsx") }
    }

    private fun findParserByFileName(fileName: String?): DocumentParser? {
        val ext = fileName
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        val inferredMime = EXTENSION_MIME_MAP[ext] ?: return null
        return parsers.firstOrNull { it.canParse(inferredMime) || it.canParse(".$ext") }
    }

    private fun findParserByMimeType(mimeType: String): DocumentParser? {
        val direct = parsers.firstOrNull { it.canParse(mimeType) }
        if (direct != null) return direct

        val baseMime = mimeType.substringBefore(';').trim().lowercase()
        if (baseMime == "text/comma-separated-values") {
            return parsers.firstOrNull { it.canParse("text/csv") || it.canParse(".csv") }
        }
        return null
    }

    private fun isWeakOrGenericMimeType(mimeType: String): Boolean {
        val base = mimeType.substringBefore(';').trim().lowercase()
        return base.isEmpty() || base in WEAK_MIME_TYPES
    }

    private fun readUpTo(stream: InputStream, buffer: ByteArray, offset: Int, maxLen: Int): Int {
        var total = 0
        while (total < maxLen) {
            val n = stream.read(buffer, offset + total, maxLen - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private companion object {
        const val SNIFF_BUFFER_BYTES = 65_536
        const val PDF_MIME = "application/pdf"
        const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val XLS_MIME = "application/vnd.ms-excel"

        val WEAK_MIME_TYPES = setOf(
            "text/plain",
            "application/octet-stream",
            "binary/octet-stream",
            "application/zip",
            "application/x-zip-compressed",
            "text/comma-separated-values"
        )

        val EXTENSION_MIME_MAP = mapOf(
            "pdf" to PDF_MIME,
            "docx" to DOCX_MIME,
            "xlsx" to XLSX_MIME,
            "xlsm" to XLSX_MIME,
            "xls" to XLS_MIME,
            "csv" to "text/csv",
            "tsv" to "text/tab-separated-values",
            "html" to "text/html",
            "htm" to "text/html",
            "xhtml" to "application/xhtml+xml",
            "txt" to "text/plain",
            "log" to "text/plain"
        )
    }
}
