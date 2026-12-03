package com.core.parser.spreadsheet

import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.model.TextAlignment
import com.core.parser.api.DocumentSession
import com.core.parser.api.DocumentSessionTocEntry
import com.core.parser.api.ParserException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import java.util.TreeMap
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.math.floor

/**
 * Streaming, memory-safe OpenXML Spreadsheet (.xlsx / .xlsm) parser using [XmlPullParser] over [ZipFile].
 *
 * Key guarantees:
 * - Zero full-ZIP ByteArray materialization and zero W3C DOM allocation.
 * - Direct [ZipFile] access for [File] sessions; temp-file fallback for [InputStream] cleaned up on close.
 * - Enforces per-entry and cumulative decompression byte caps against ZIP bombs and rejects DOCTYPE/XXE.
 * - Normalizes relative worksheet/styles/sharedStrings target paths from `.rels`.
 * - Formats Excel serial date/time cells from `xl/styles.xml` (`numFmts` + `cellXfs`).
 * - Emits [DocumentNode.PageBreak] BEFORE each sheet's `Sheet: <name>` heading and table(s).
 * - Compacts multi-column empty deserts, bounds-guards adversarial coordinates, and uses O(1) merge maps.
 */
object XlsxWorkbookParser {

    private val NUMERIC_REGEX = Regex("^[+-]?[\\$€£₹¥]?\\s*[0-9]+([.,][0-9]+)?\\s*[%]?$")
    private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    internal const val MAX_ZIP_ENTRY_BYTES = 32L * 1024L * 1024L
    internal const val MAX_TOTAL_DECOMPRESSED_BYTES = 96L * 1024L * 1024L
    internal const val MAX_STREAM_COPY_BYTES = 64L * 1024L * 1024L
    internal const val MAX_SHARED_STRINGS = 1_000_000
    internal const val ROWS_PER_TABLE_CHUNK = 200

    private const val MAX_VALID_COL = 16_383 // XFD
    private const val MAX_VALID_ROW = 1_048_575 // 1048576
    private const val MAX_MERGE_SPAN_COLS = 128
    private const val MAX_MERGE_SPAN_ROWS = 500
    private const val MAX_RENDERED_COLUMNS = 256

    data class SheetMeta(
        val name: String,
        val sheetId: String,
        val relId: String,
        val targetPath: String
    )

    private data class MergedRegion(
        val startCol: Int,
        val startRow: Int,
        val endCol: Int,
        val endRow: Int
    )

    private enum class DateKind {
        NONE,
        DATE,
        TIME,
        DATETIME
    }

    private class StylesInfo(
        private val cellXfDateKinds: List<DateKind>,
        val isDate1904: Boolean
    ) {
        fun dateKindForStyle(styleIndex: Int?): DateKind {
            if (styleIndex == null || styleIndex !in cellXfDateKinds.indices) return DateKind.NONE
            return cellXfDateKinds[styleIndex]
        }

        companion object {
            val EMPTY = StylesInfo(emptyList(), isDate1904 = false)
        }
    }

    private data class WorkbookMetadata(
        val sheets: List<SheetMeta>,
        val sharedStrings: List<String>,
        val styles: StylesInfo
    )

    private data class RawCell(
        val text: String,
        val isNumericLike: Boolean
    )

    suspend fun parse(inputStream: InputStream, startReadingOrder: Int = 0): List<DocumentNode> =
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val tempFile = copyStreamToTempFile(inputStream)
            try {
                openSessionInternal(
                    file = tempFile,
                    engineName = "SPREADSHEET_PARSER",
                    deleteFileOnClose = true
                ).use { session ->
                    if (session.totalPages == 0) {
                        return@withContext emptyList()
                    }
                    val allNodes = mutableListOf<DocumentNode>()
                    var readingOrder = startReadingOrder
                    for (pageIdx in 0 until session.totalPages) {
                        currentCoroutineContext().ensureActive()
                        val pageNodes = session.loadPage(pageIdx)
                        for (node in pageNodes) {
                            allNodes.add(assignReadingOrder(node, readingOrder++))
                        }
                    }
                    allNodes
                }
            } finally {
                tempFile.delete()
            }
        }

    suspend fun openSession(
        file: File,
        engineName: String = "SPREADSHEET_PARSER",
        mediaCacheDir: File? = null
    ): DocumentSession = withContext(Dispatchers.IO) {
        openSessionInternal(
            file = file,
            engineName = engineName,
            deleteFileOnClose = false
        )
    }

    private suspend fun openSessionInternal(
        file: File,
        engineName: String,
        deleteFileOnClose: Boolean
    ): XlsxDocumentSession {
        currentCoroutineContext().ensureActive()
        val zipFile = try {
            ZipFile(file)
        } catch (e: ZipException) {
            if (deleteFileOnClose) file.delete()
            throw ParserException("This spreadsheet could not be opened.", e)
        } catch (e: Exception) {
            if (deleteFileOnClose) file.delete()
            throw ParserException("This spreadsheet could not be opened.", e)
        }

        val cumulativeBytes = AtomicLong(0L)
        try {
            val entryIndex = buildEntryIndex(zipFile)
            if (entryIndex.isEmpty()) {
                throw ParserException("This spreadsheet could not be opened.")
            }

            val relsEntry = findEntry(entryIndex, "xl/_rels/workbook.xml.rels")
            val relsResult = if (relsEntry != null) {
                openProtectedEntryStream(zipFile, relsEntry, cumulativeBytes).use { stream ->
                    parseRelationships(stream)
                }
            } else {
                RelationshipsResult(emptyMap(), null, null)
            }

            val workbookEntry = findEntry(entryIndex, "xl/workbook.xml")
                ?: throw ParserException("This spreadsheet could not be opened.")
            val workbookParsed = openProtectedEntryStream(zipFile, workbookEntry, cumulativeBytes).use { stream ->
                parseWorkbookXml(stream, relsResult.sheetTargets)
            }

            val sharedStringsPath = relsResult.sharedStringsTarget ?: "xl/sharedStrings.xml"
            val sharedStringsEntry = findEntry(entryIndex, sharedStringsPath)
            val sharedStrings = if (sharedStringsEntry != null) {
                openProtectedEntryStream(zipFile, sharedStringsEntry, cumulativeBytes).use { stream ->
                    parseSharedStrings(stream)
                }
            } else {
                emptyList()
            }

            val stylesPath = relsResult.stylesTarget ?: "xl/styles.xml"
            val stylesEntry = findEntry(entryIndex, stylesPath)
            val styles = if (stylesEntry != null) {
                openProtectedEntryStream(zipFile, stylesEntry, cumulativeBytes).use { stream ->
                    parseStylesXml(stream, workbookParsed.isDate1904)
                }
            } else {
                StylesInfo(emptyList(), isDate1904 = workbookParsed.isDate1904)
            }

            val metadata = WorkbookMetadata(
                sheets = workbookParsed.sheets,
                sharedStrings = sharedStrings,
                styles = styles
            )

            return XlsxDocumentSession(
                engineName = engineName,
                zipFile = zipFile,
                entryIndex = entryIndex,
                metadata = metadata,
                cumulativeBytes = cumulativeBytes,
                tempFileToDelete = if (deleteFileOnClose) file else null
            )
        } catch (t: Throwable) {
            try {
                zipFile.close()
            } catch (_: Exception) {
            }
            if (deleteFileOnClose) {
                file.delete()
            }
            if (t is ParserException) throw t
            throw t
        }
    }

    private class XlsxDocumentSession(
        override val engineName: String,
        private val zipFile: ZipFile,
        private val entryIndex: Map<String, ZipEntry>,
        private val metadata: WorkbookMetadata,
        private val cumulativeBytes: AtomicLong,
        private val tempFileToDelete: File?
    ) : DocumentSession {

        override val totalPages: Int = metadata.sheets.size

        override val pageTitles: List<String> = metadata.sheets.map { it.name }

        override val tocOutline: List<DocumentSessionTocEntry> = metadata.sheets.mapIndexed { idx, sheet ->
            DocumentSessionTocEntry(
                title = sheet.name,
                pageNumber = idx + 1,
                level = 1
            )
        }

        @Volatile
        private var closed = false

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> = withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            check(!closed) { "DocumentSession is closed" }
            if (pageIndex !in metadata.sheets.indices) {
                throw IndexOutOfBoundsException("Invalid sheet page index $pageIndex (totalPages=$totalPages)")
            }

            val sheetMeta = metadata.sheets[pageIndex]
            val nodes = mutableListOf<DocumentNode>()
            var readingOrder = 0

            // CRITICAL: PageBreak MUST precede the sheet Heading so page indicator tracks active sheet accurately.
            nodes.add(
                DocumentNode.PageBreak(
                    readingOrder = readingOrder++,
                    pageNumber = pageIndex + 1,
                    totalPages = totalPages
                )
            )
            nodes.add(
                DocumentNode.Heading(
                    readingOrder = readingOrder++,
                    text = "Sheet: ${sheetMeta.name}",
                    level = 1,
                    isBold = true
                )
            )

            val sheetEntry = findEntry(entryIndex, sheetMeta.targetPath)
            if (sheetEntry != null) {
                val tableRows = openProtectedEntryStream(zipFile, sheetEntry, cumulativeBytes).use { stream ->
                    parseWorksheet(stream, metadata.sharedStrings, metadata.styles)
                }
                if (tableRows.isNotEmpty()) {
                    for (chunk in tableRows.chunked(ROWS_PER_TABLE_CHUNK)) {
                        currentCoroutineContext().ensureActive()
                        nodes.add(
                            DocumentNode.Table(
                                readingOrder = readingOrder++,
                                rows = chunk
                            )
                        )
                    }
                }
            }

            nodes
        }

        override fun close() {
            if (!closed) {
                closed = true
                try {
                    zipFile.close()
                } catch (_: Exception) {
                }
                tempFileToDelete?.delete()
            }
        }
    }

    private suspend fun copyStreamToTempFile(inputStream: InputStream): File {
        val tempFile = File.createTempFile("core_xlsx_", ".zip")
        var copied = 0L
        try {
            FileOutputStream(tempFile).use { out ->
                val buf = ByteArray(16_384)
                var read: Int
                while (inputStream.read(buf).also { read = it } != -1) {
                    currentCoroutineContext().ensureActive()
                    copied += read
                    if (copied > MAX_STREAM_COPY_BYTES) {
                        throw ParserException("Spreadsheet file exceeds maximum supported size.")
                    }
                    out.write(buf, 0, read)
                }
            }
            return tempFile
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    private fun buildEntryIndex(zipFile: ZipFile): Map<String, ZipEntry> {
        val map = LinkedHashMap<String, ZipEntry>()
        val entries = zipFile.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory) {
                val normalized = entry.name.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
                map[normalized] = entry
            }
        }
        return map
    }

    private fun findEntry(entryIndex: Map<String, ZipEntry>, path: String): ZipEntry? {
        val normalized = path.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
        return entryIndex[normalized]
            ?: (if (normalized.startsWith("xl/xl/")) entryIndex[normalized.removePrefix("xl/")] else null)
            ?: entryIndex.entries.firstOrNull { it.key.endsWith("/$normalized") }?.value
    }

    private fun openProtectedEntryStream(
        zipFile: ZipFile,
        entry: ZipEntry,
        cumulativeBytes: AtomicLong
    ): InputStream {
        if (entry.size > MAX_ZIP_ENTRY_BYTES) {
            throw ParserException("Spreadsheet entry exceeds safe decompression limit.")
        }
        val raw = zipFile.getInputStream(entry)
        val bounded = BoundedZipInputStream(
            delegate = raw,
            maxEntryBytes = MAX_ZIP_ENTRY_BYTES,
            cumulativeBytes = cumulativeBytes,
            maxTotalBytes = MAX_TOTAL_DECOMPRESSED_BYTES
        )
        val bis = BufferedInputStream(bounded, 16_384)
        rejectDoctypeHeader(bis)
        return bis
    }

    private fun rejectDoctypeHeader(bis: BufferedInputStream) {
        bis.mark(2048)
        val header = ByteArray(2048)
        var total = 0
        while (total < header.size) {
            val n = bis.read(header, total, header.size - total)
            if (n <= 0) break
            total += n
        }
        bis.reset()
        if (total > 0) {
            val snippet = String(header, 0, total, StandardCharsets.UTF_8)
            if (snippet.contains("<!DOCTYPE", ignoreCase = true) ||
                snippet.contains("<!ENTITY", ignoreCase = true)
            ) {
                throw ParserException("DOCTYPE declarations are not allowed in spreadsheet XML.")
            }
        }
    }

    private class BoundedZipInputStream(
        delegate: InputStream,
        private val maxEntryBytes: Long,
        private val cumulativeBytes: AtomicLong,
        private val maxTotalBytes: Long
    ) : FilterInputStream(delegate) {
        private var entryBytesRead = 0L

        override fun read(): Int {
            val b = super.read()
            if (b != -1) {
                accountBytes(1L)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                accountBytes(count.toLong())
            }
            return count
        }

        private fun accountBytes(delta: Long) {
            entryBytesRead += delta
            if (entryBytesRead > maxEntryBytes) {
                throw ParserException("Spreadsheet entry exceeds safe decompression limit.")
            }
            val total = cumulativeBytes.addAndGet(delta)
            if (total > maxTotalBytes) {
                throw ParserException("Spreadsheet archive exceeds safe cumulative decompression limit.")
            }
        }
    }

    private fun createPullParser(inputStream: InputStream): XmlPullParser {
        val parser = try {
            XmlPullParserFactory.newInstance().apply {
                isNamespaceAware = true
            }.newPullParser()
        } catch (e: RuntimeException) {
            // In Android local JVM unit tests, mockable android.jar stubs XmlPullParserFactory;
            // fall back to testImplementation kxml2 if available on the classpath.
            try {
                Class.forName("org.kxml2.io.KXmlParser")
                    .getDeclaredConstructor()
                    .newInstance() as XmlPullParser
            } catch (_: Throwable) {
                throw e
            }
        }
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        } catch (_: Exception) {
        }
        try {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        } catch (_: Exception) {
        }
        parser.setInput(inputStream, StandardCharsets.UTF_8.name())
        return parser
    }

    private data class RelationshipsResult(
        val sheetTargets: Map<String, String>,
        val sharedStringsTarget: String?,
        val stylesTarget: String?
    )

    private fun parseRelationships(inputStream: InputStream): RelationshipsResult {
        val targets = mutableMapOf<String, String>()
        var sharedStringsTarget: String? = null
        var stylesTarget: String? = null

        val parser = createPullParser(inputStream)
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG && parser.name == "Relationship") {
                val id = getAttrIgnoreCase(parser, "Id")
                val target = getAttrIgnoreCase(parser, "Target")
                val type = getAttrIgnoreCase(parser, "Type")
                if (id.isNotBlank() && target.isNotBlank()) {
                    val resolved = resolveZipTargetPath("xl", target)
                    targets[id] = resolved
                    if (type.endsWith("/sharedStrings", ignoreCase = true)) {
                        sharedStringsTarget = resolved
                    } else if (type.endsWith("/styles", ignoreCase = true)) {
                        stylesTarget = resolved
                    }
                }
            }
            eventType = parser.next()
        }
        return RelationshipsResult(targets, sharedStringsTarget, stylesTarget)
    }

    /**
     * Resolves a relative or root-anchored OpenXML relationship target path against [baseDir]
     * (e.g. `resolveZipTargetPath("xl", "../worksheets/sheet1.xml")` -> `"worksheets/sheet1.xml"`).
     */
    internal fun resolveZipTargetPath(baseDir: String, target: String): String {
        val cleanTarget = target.replace('\\', '/').trim()
        if (cleanTarget.isEmpty()) return ""
        val stack = ArrayDeque<String>()
        if (!cleanTarget.startsWith("/")) {
            for (seg in baseDir.replace('\\', '/').split('/')) {
                if (seg.isNotEmpty() && seg != ".") {
                    stack.addLast(seg)
                }
            }
        }
        for (seg in cleanTarget.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(seg)
            }
        }
        return stack.joinToString("/")
    }

    private data class WorkbookParseResult(
        val sheets: List<SheetMeta>,
        val isDate1904: Boolean
    )

    private fun parseWorkbookXml(
        inputStream: InputStream,
        relsMap: Map<String, String>
    ): WorkbookParseResult {
        val sheets = mutableListOf<SheetMeta>()
        var isDate1904 = false

        val parser = createPullParser(inputStream)
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "workbookPr" -> {
                        val date1904Attr = getAttrIgnoreCase(parser, "date1904")
                        if (date1904Attr == "1" || date1904Attr.equals("true", ignoreCase = true)) {
                            isDate1904 = true
                        }
                    }
                    "sheet" -> {
                        val idx = sheets.size
                        val name = getAttrIgnoreCase(parser, "name").ifBlank { "Sheet${idx + 1}" }
                        val sheetId = getAttrIgnoreCase(parser, "sheetId")
                        val relId = getRelationshipIdAttr(parser)
                        val targetPath = relsMap[relId] ?: "xl/worksheets/sheet${idx + 1}.xml"
                        sheets.add(
                            SheetMeta(
                                name = name,
                                sheetId = sheetId,
                                relId = relId,
                                targetPath = targetPath
                            )
                        )
                    }
                }
            }
            eventType = parser.next()
        }
        return WorkbookParseResult(sheets, isDate1904)
    }

    private suspend fun parseSharedStrings(inputStream: InputStream): List<String> {
        val result = mutableListOf<String>()
        val parser = createPullParser(inputStream)

        var inSi = false
        var inPhonetic = false
        var inText = false
        val currentText = StringBuilder()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "si" -> {
                            inSi = true
                            inPhonetic = false
                            currentText.setLength(0)
                        }
                        "rPh" -> if (inSi) inPhonetic = true
                        "t" -> if (inSi && !inPhonetic) inText = true
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (inSi && inText && !inPhonetic) {
                        currentText.append(parser.text ?: "")
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "t" -> inText = false
                        "rPh" -> inPhonetic = false
                        "si" -> {
                            if (result.size < MAX_SHARED_STRINGS) {
                                result.add(currentText.toString())
                            }
                            inSi = false
                            inPhonetic = false
                            inText = false
                            if (result.size % 500 == 0) {
                                currentCoroutineContext().ensureActive()
                            }
                        }
                    }
                }
            }
            eventType = parser.next()
        }
        return result
    }

    private fun parseStylesXml(inputStream: InputStream, isDate1904: Boolean): StylesInfo {
        val customNumFmts = mutableMapOf<Int, String>()
        val cellXfNumFmtIds = mutableListOf<Int>()

        val parser = createPullParser(inputStream)
        var inCellXfs = false
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "numFmt" -> {
                            val id = getAttrIgnoreCase(parser, "numFmtId").toIntOrNull()
                            val code = getAttrIgnoreCase(parser, "formatCode")
                            if (id != null && code.isNotEmpty()) {
                                customNumFmts[id] = code
                            }
                        }
                        "cellXfs" -> inCellXfs = true
                        "xf" -> if (inCellXfs) {
                            val numFmtId = getAttrIgnoreCase(parser, "numFmtId").toIntOrNull() ?: 0
                            cellXfNumFmtIds.add(numFmtId)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "cellXfs") {
                        inCellXfs = false
                    }
                }
            }
            eventType = parser.next()
        }

        val xfKinds = cellXfNumFmtIds.map { numFmtId ->
            classifyNumFmt(numFmtId, customNumFmts[numFmtId])
        }
        return StylesInfo(xfKinds, isDate1904)
    }

    private fun classifyNumFmt(numFmtId: Int, customFormatCode: String?): DateKind {
        when (numFmtId) {
            in 14..17 -> return DateKind.DATE
            in 18..21, in 45..47 -> return DateKind.TIME
            22 -> return DateKind.DATETIME
        }
        val rawCode = customFormatCode ?: return DateKind.NONE
        val firstSection = rawCode.substringBefore(';')
        val cleaned = stripFormatLiterals(firstSection).lowercase(Locale.ROOT)
        if (cleaned.isEmpty() || cleaned == "general" || cleaned.contains('@')) {
            return DateKind.NONE
        }

        val hasAmPm = cleaned.contains("am/pm") || cleaned.contains("a/p")
        val normalized = cleaned.replace("am/pm", "").replace("a/p", "")

        val hasYearOrDay = normalized.any { it == 'y' || it == 'd' }
        val hasMonthToken = normalized.contains("mmm") ||
            Regex("(^|[/\\-])m+($|[/\\-])").containsMatchIn(normalized)
        val hasHourOrSec = normalized.any { it == 'h' || it == 's' } || hasAmPm

        val isDate = hasYearOrDay || hasMonthToken
        return when {
            isDate && hasHourOrSec -> DateKind.DATETIME
            isDate -> DateKind.DATE
            hasHourOrSec -> DateKind.TIME
            else -> DateKind.NONE
        }
    }

    private fun stripFormatLiterals(code: String): String {
        val sb = StringBuilder(code.length)
        var i = 0
        var inQuotes = false
        while (i < code.length) {
            val ch = code[i]
            if (inQuotes) {
                if (ch == '"') inQuotes = false
                i++
                continue
            }
            when (ch) {
                '"' -> {
                    inQuotes = true
                    i++
                }
                '\\' -> {
                    i += 2
                }
                '_' -> {
                    i += 2
                }
                '*' -> {
                    i += 2
                }
                '[' -> {
                    val closeIdx = code.indexOf(']', i + 1)
                    if (closeIdx == -1) {
                        i++
                    } else {
                        val bracketBody = code.substring(i + 1, closeIdx).lowercase(Locale.ROOT)
                        if (bracketBody == "h" || bracketBody == "hh" ||
                            bracketBody == "m" || bracketBody == "mm" ||
                            bracketBody == "s" || bracketBody == "ss"
                        ) {
                            sb.append(bracketBody)
                        }
                        i = closeIdx + 1
                    }
                }
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun formatExcelSerialDate(
        serial: Double,
        kind: DateKind,
        isDate1904: Boolean
    ): String? {
        if (!serial.isFinite() || serial < 0.0 || serial > 2_958_465.99999) {
            return null
        }
        var wholeDays = floor(serial).toLong()
        val fraction = serial - wholeDays
        var totalSeconds = Math.round(fraction * 86_400.0).toInt()
        if (totalSeconds >= 86_400) {
            totalSeconds -= 86_400
            wholeDays += 1L
        }

        val timeText = if (totalSeconds > 0 || kind == DateKind.TIME) {
            val t = LocalTime.ofSecondOfDay(totalSeconds.coerceIn(0, 86_399).toLong())
            if (t.second == 0) {
                String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
            } else {
                String.format(Locale.US, "%02d:%02d:%02d", t.hour, t.minute, t.second)
            }
        } else {
            ""
        }

        if (kind == DateKind.TIME) {
            return timeText
        }

        val dateText = if (isDate1904) {
            LocalDate.of(1904, 1, 1).plusDays(wholeDays).toString()
        } else {
            when {
                wholeDays == 0L -> "1899-12-31"
                wholeDays in 1L..59L -> LocalDate.of(1899, 12, 31).plusDays(wholeDays).toString()
                wholeDays == 60L -> "1900-02-29"
                else -> LocalDate.of(1899, 12, 30).plusDays(wholeDays).toString()
            }
        }

        return when (kind) {
            DateKind.DATETIME -> "$dateText $timeText"
            DateKind.DATE -> if (totalSeconds > 0) "$dateText $timeText" else dateText
            DateKind.TIME -> timeText
            DateKind.NONE -> null
        }
    }

    private suspend fun parseWorksheet(
        inputStream: InputStream,
        sharedStrings: List<String>,
        styles: StylesInfo
    ): List<TableRow> {
        val rowCellsMap = TreeMap<Int, MutableMap<Int, RawCell>>()
        val mergedRegions = mutableListOf<MergedRegion>()

        val parser = try {
            createPullParser(inputStream)
        } catch (e: XmlPullParserException) {
            throw ParserException("Worksheet XML is malformed.", e)
        }

        var autoRowIndex = 0
        var currentRowIndex = 0
        var lastColIndex = 0

        var inCell = false
        var cellCol = 0
        var cellRow = 0
        var cellType = ""
        var cellStyleIndex: Int? = null
        var inValue = false
        var inInlineStr = false
        var inInlineText = false
        var inPhonetic = false
        val valueBuilder = StringBuilder()
        val inlineBuilder = StringBuilder()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> {
                            val rowAttr = getAttrIgnoreCase(parser, "r").toIntOrNull()
                            currentRowIndex = if (rowAttr != null && rowAttr >= 1) {
                                (rowAttr - 1).coerceAtMost(MAX_VALID_ROW)
                            } else {
                                autoRowIndex
                            }
                            autoRowIndex = currentRowIndex + 1
                            lastColIndex = 0
                            if (autoRowIndex % 250 == 0) {
                                currentCoroutineContext().ensureActive()
                            }
                        }
                        "c" -> {
                            inCell = true
                            val coordAttr = getAttrIgnoreCase(parser, "r")
                            if (coordAttr.isNotBlank()) {
                                val (parsedCol, parsedRow) = parseCellCoordinate(coordAttr)
                                cellCol = parsedCol.coerceIn(0, MAX_VALID_COL)
                                cellRow = parsedRow.coerceIn(0, MAX_VALID_ROW)
                            } else {
                                cellCol = lastColIndex.coerceIn(0, MAX_VALID_COL)
                                cellRow = currentRowIndex.coerceIn(0, MAX_VALID_ROW)
                            }
                            lastColIndex = cellCol + 1
                            cellType = getAttrIgnoreCase(parser, "t")
                            cellStyleIndex = getAttrIgnoreCase(parser, "s").toIntOrNull()
                            valueBuilder.setLength(0)
                            inlineBuilder.setLength(0)
                        }
                        "v" -> if (inCell) {
                            inValue = true
                        }
                        "is" -> if (inCell) {
                            inInlineStr = true
                            inPhonetic = false
                        }
                        "rPh" -> if (inInlineStr) {
                            inPhonetic = true
                        }
                        "t" -> if (inInlineStr && !inPhonetic) {
                            inInlineText = true
                        }
                        "mergeCell" -> {
                            val ref = getAttrIgnoreCase(parser, "ref")
                            parseMergeRef(ref)?.let { region ->
                                val colSpan = region.endCol - region.startCol + 1
                                val rowSpan = region.endRow - region.startRow + 1
                                if (colSpan <= MAX_MERGE_SPAN_COLS && rowSpan <= MAX_MERGE_SPAN_ROWS) {
                                    mergedRegions.add(region)
                                }
                            }
                        }
                    }
                }
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    if (inValue) {
                        valueBuilder.append(parser.text ?: "")
                    } else if (inInlineStr && inInlineText && !inPhonetic) {
                        inlineBuilder.append(parser.text ?: "")
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "v" -> inValue = false
                        "t" -> inInlineText = false
                        "rPh" -> inPhonetic = false
                        "is" -> {
                            inInlineStr = false
                            inInlineText = false
                            inPhonetic = false
                        }
                        "c" -> {
                            if (inCell) {
                                val resolved = resolveCellText(
                                    cellType = cellType,
                                    vText = valueBuilder.toString(),
                                    inlineText = inlineBuilder.toString(),
                                    styleIndex = cellStyleIndex,
                                    sharedStrings = sharedStrings,
                                    styles = styles
                                )
                                if (resolved.isNotBlank()) {
                                    val numericLike = NUMERIC_REGEX.matches(resolved.trim())
                                    rowCellsMap.getOrPut(cellRow) { HashMap() }[cellCol] =
                                        RawCell(text = resolved, isNumericLike = numericLike)
                                }
                                inCell = false
                            }
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        if (rowCellsMap.isEmpty() && mergedRegions.isEmpty()) {
            return emptyList()
        }

        return reconstructTableRows(rowCellsMap, mergedRegions)
    }

    private fun resolveCellText(
        cellType: String,
        vText: String,
        inlineText: String,
        styleIndex: Int?,
        sharedStrings: List<String>,
        styles: StylesInfo
    ): String {
        return when (cellType) {
            "s" -> {
                val sIndex = vText.trim().toIntOrNull()
                if (sIndex != null && sIndex in sharedStrings.indices) {
                    sharedStrings[sIndex]
                } else {
                    vText
                }
            }
            "inlineStr" -> inlineText
            "b" -> {
                when (vText.trim()) {
                    "1" -> "TRUE"
                    "0" -> "FALSE"
                    else -> vText
                }
            }
            "e" -> vText.ifBlank { "#ERROR" }
            "str" -> vText
            else -> {
                val trimmed = vText.trim()
                if (trimmed.isEmpty()) {
                    ""
                } else {
                    val dateKind = styles.dateKindForStyle(styleIndex)
                    if (dateKind != DateKind.NONE) {
                        val serial = trimmed.toDoubleOrNull()
                        val formatted = if (serial != null) {
                            formatExcelSerialDate(serial, dateKind, styles.isDate1904)
                        } else {
                            null
                        }
                        if (formatted != null) return formatted
                    }
                    if (trimmed.endsWith(".0") && trimmed.substringBefore(".0").toLongOrNull() != null) {
                        trimmed.substringBefore(".0")
                    } else {
                        trimmed
                    }
                }
            }
        }
    }

    private suspend fun reconstructTableRows(
        rowCellsMap: TreeMap<Int, MutableMap<Int, RawCell>>,
        mergedRegions: List<MergedRegion>
    ): List<TableRow> {
        val activeRowSet = TreeSet<Int>()
        activeRowSet.addAll(rowCellsMap.keys)

        val populatedCols = HashSet<Int>()
        for (cols in rowCellsMap.values) {
            populatedCols.addAll(cols.keys)
        }

        val mergeOriginMap = HashMap<Long, MergedRegion>(mergedRegions.size * 2 + 1)
        val verticalContMap = HashMap<Long, MergedRegion>()
        val horizontalCoveredSet = HashSet<Long>()

        for (m in mergedRegions) {
            val originHasContent = rowCellsMap[m.startRow]?.containsKey(m.startCol) == true
            if (originHasContent || rowCellsMap.isEmpty()) {
                populatedCols.add(m.startCol)
                for (r in m.startRow..m.endRow) {
                    activeRowSet.add(r)
                }
            }
            mergeOriginMap[cellKey(m.startRow, m.startCol)] = m
            for (r in (m.startRow + 1)..m.endRow) {
                verticalContMap[cellKey(r, m.startCol)] = m
            }
            for (r in m.startRow..m.endRow) {
                for (c in (m.startCol + 1)..m.endCol) {
                    horizontalCoveredSet.add(cellKey(r, c))
                }
            }
        }

        if (populatedCols.isEmpty() || activeRowSet.isEmpty()) {
            return emptyList()
        }

        // Compact runs of >= 2 consecutive 100%-empty columns (e.g., stray far-right cell in col Z)
        // while keeping single-column interior gaps (e.g., A1 + C1 preserves col B).
        val sortedPopCols = populatedCols.toIntArray().apply { sort() }
        val activeColsList = ArrayList<Int>(sortedPopCols.size * 2)
        var prevCol = -1
        for (col in sortedPopCols) {
            if (prevCol >= 0 && col - prevCol == 2) {
                activeColsList.add(prevCol + 1)
            }
            activeColsList.add(col)
            prevCol = col
            if (activeColsList.size >= MAX_RENDERED_COLUMNS) break
        }
        val activeCols = activeColsList.toIntArray()

        val activeRows = activeRowSet.toIntArray()
        val firstActiveRow = activeRows[0]
        val firstRowCells = rowCellsMap[firstActiveRow]
        val isBannerRow0 = if (firstRowCells != null && firstRowCells.size == 1) {
            val onlyCol = firstRowCells.keys.first()
            val merge = mergeOriginMap[cellKey(firstActiveRow, onlyCol)]
            merge != null && merge.endCol > merge.startCol
        } else {
            false
        }

        val headerRowIndex = if (isBannerRow0 && activeRows.size >= 2) {
            val secondActiveRow = activeRows[1]
            val secondRowCells = rowCellsMap[secondActiveRow]
            if (secondRowCells != null && secondRowCells.size >= 2) {
                secondActiveRow
            } else {
                firstActiveRow
            }
        } else {
            firstActiveRow
        }

        val tableRows = mutableListOf<TableRow>()
        var prevEmittedRow = -1

        for ((rowCounter, r) in activeRows.withIndex()) {
            if (rowCounter % 250 == 0) {
                currentCoroutineContext().ensureActive()
            }

            if (prevEmittedRow >= 0 && r - prevEmittedRow > 1) {
                // Preserve 1 intentional blank spacer row between separated active row blocks
                val spacerCells = List(activeCols.size) {
                    TableCell(
                        text = "",
                        isHeader = false,
                        colSpan = 1,
                        rowSpan = 1,
                        alignment = TextAlignment.LEFT,
                        isBold = false
                    )
                }
                tableRows.add(TableRow(cells = spacerCells))
            }

            val isHeader = (r == headerRowIndex)
            val isRowBold = isHeader || (isBannerRow0 && r == firstActiveRow)
            val rowCells = ArrayList<TableCell>(activeCols.size)
            val rowMap = rowCellsMap[r]

            var idx = 0
            while (idx < activeCols.size) {
                val c = activeCols[idx]
                val key = cellKey(r, c)

                val verticalParent = verticalContMap[key]
                if (verticalParent != null) {
                    val parentCell = rowCellsMap[verticalParent.startRow]?.get(verticalParent.startCol)
                    val compactedSpan = countCompactedSpan(activeCols, idx, verticalParent.endCol)
                    val parentText = parentCell?.text ?: ""
                    val alignment = if (isHeader || parentCell == null || !parentCell.isNumericLike) {
                        TextAlignment.LEFT
                    } else {
                        TextAlignment.RIGHT
                    }
                    rowCells.add(
                        TableCell(
                            text = parentText,
                            isHeader = isHeader,
                            colSpan = compactedSpan,
                            rowSpan = 1,
                            alignment = alignment,
                            isBold = isRowBold
                        )
                    )
                    idx += compactedSpan
                    continue
                }

                if (key in horizontalCoveredSet) {
                    idx++
                    continue
                }

                val existingCell = rowMap?.get(c)
                val merge = mergeOriginMap[key]
                val compactedColSpan = if (merge != null) {
                    countCompactedSpan(activeCols, idx, merge.endCol)
                } else {
                    1
                }
                val rowSpan = if (merge != null) {
                    (merge.endRow - merge.startRow + 1).coerceAtLeast(1)
                } else {
                    1
                }

                val cellText = existingCell?.text ?: ""
                val alignment = if (isHeader || existingCell == null || !existingCell.isNumericLike) {
                    TextAlignment.LEFT
                } else {
                    TextAlignment.RIGHT
                }
                rowCells.add(
                    TableCell(
                        text = cellText,
                        isHeader = isHeader,
                        colSpan = compactedColSpan,
                        rowSpan = rowSpan,
                        alignment = alignment,
                        isBold = isRowBold
                    )
                )
                idx += compactedColSpan
            }

            if (rowCells.any { it.text.isNotBlank() }) {
                tableRows.add(TableRow(cells = rowCells))
                prevEmittedRow = r
            }
        }

        return tableRows
    }

    private fun countCompactedSpan(activeCols: IntArray, startIdx: Int, mergeEndCol: Int): Int {
        var span = 1
        var nextIdx = startIdx + 1
        while (nextIdx < activeCols.size && activeCols[nextIdx] <= mergeEndCol) {
            span++
            nextIdx++
        }
        return span
    }

    private fun cellKey(row: Int, col: Int): Long {
        return (row.toLong() shl 20) or (col.toLong() and 0xFFFFFL)
    }

    private fun getAttrIgnoreCase(parser: XmlPullParser, attrName: String): String {
        val direct = parser.getAttributeValue(null, attrName)
        if (direct != null) return direct
        for (i in 0 until parser.attributeCount) {
            if (parser.getAttributeName(i).equals(attrName, ignoreCase = true)) {
                return parser.getAttributeValue(i) ?: ""
            }
        }
        return ""
    }

    private fun getRelationshipIdAttr(parser: XmlPullParser): String {
        val nsVal = parser.getAttributeValue(REL_NS, "id")
        if (!nsVal.isNullOrBlank()) return nsVal
        val prefixed = parser.getAttributeValue(null, "r:id")
        if (!prefixed.isNullOrBlank()) return prefixed
        for (i in 0 until parser.attributeCount) {
            val name = parser.getAttributeName(i)
            val prefix = parser.getAttributePrefix(i)
            if (name == "r:id" || (name.equals("id", ignoreCase = true) && prefix == "r")) {
                return parser.getAttributeValue(i) ?: ""
            }
        }
        return parser.getAttributeValue(null, "id") ?: ""
    }

    /**
     * Parses cell coordinate like "B5" or "AA12" into Pair(colIndex, rowIndex) 0-indexed.
     */
    fun parseCellCoordinate(coord: String): Pair<Int, Int> {
        val trimmed = coord.trim()
        val letters = trimmed.takeWhile { it.isLetter() }
        val digits = trimmed.dropWhile { it.isLetter() }

        val colIndex = columnNameToIndex(letters).coerceIn(0, MAX_VALID_COL)
        val rowIndex = (digits.toIntOrNull()?.minus(1))?.coerceIn(0, MAX_VALID_ROW) ?: 0
        return Pair(colIndex, rowIndex)
    }

    fun columnNameToIndex(colName: String): Int {
        var result = 0L
        for (ch in colName.uppercase(Locale.ROOT)) {
            if (ch in 'A'..'Z') {
                result = result * 26L + (ch - 'A' + 1)
                if (result > MAX_VALID_COL + 1L) {
                    return MAX_VALID_COL
                }
            }
        }
        return (result - 1L).toInt().coerceAtLeast(0)
    }

    private fun parseMergeRef(ref: String): MergedRegion? {
        val parts = ref.split(":")
        if (parts.size != 2) return null
        val (startCol, startRow) = parseCellCoordinate(parts[0])
        val (endCol, endRow) = parseCellCoordinate(parts[1])
        return MergedRegion(
            startCol = minOf(startCol, endCol),
            startRow = minOf(startRow, endRow),
            endCol = maxOf(startCol, endCol),
            endRow = maxOf(startRow, endRow)
        )
    }

    private fun assignReadingOrder(node: DocumentNode, readingOrder: Int): DocumentNode = when (node) {
        is DocumentNode.Paragraph -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Heading -> node.copy(readingOrder = readingOrder)
        is DocumentNode.ListItem -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Link -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Image -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Table -> node.copy(readingOrder = readingOrder)
        is DocumentNode.PageBreak -> node.copy(readingOrder = readingOrder)
    }
}
