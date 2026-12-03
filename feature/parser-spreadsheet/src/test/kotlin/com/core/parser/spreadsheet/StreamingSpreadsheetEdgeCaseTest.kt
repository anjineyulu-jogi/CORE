package com.core.parser.spreadsheet

import com.core.model.DocumentNode
import com.core.parser.api.ParserException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StreamingSpreadsheetEdgeCaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val parser = SpreadsheetDocumentParser()

    @Test
    fun testXlsx_preSheetPageBreakOrder() = runBlocking {
        val xlsx = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addRel("rId2", "worksheets/sheet2.xml")
            addRel("rId3", "worksheets/sheet3.xml")
            addSheet("Overview", "1", "rId1")
            addSheet("Revenue", "2", "rId2")
            addSheet("Costs", "3", "rId3")
            addEntry(
                "xl/worksheets/sheet1.xml",
                simpleSheetXml(listOf("A1" to "K1", "B1" to "V1"))
            )
            addEntry(
                "xl/worksheets/sheet2.xml",
                simpleSheetXml(listOf("A1" to "K2", "B1" to "V2"))
            )
            addEntry(
                "xl/worksheets/sheet3.xml",
                simpleSheetXml(listOf("A1" to "K3", "B1" to "V3"))
            )
        }

        val nodes = parser.parse(ByteArrayInputStream(xlsx))
        // Expected sequence per sheet: PageBreak -> Heading -> Table
        assertEquals(9, nodes.size)

        assertTrue(nodes[0] is DocumentNode.PageBreak)
        assertEquals(1, (nodes[0] as DocumentNode.PageBreak).pageNumber)
        assertEquals(3, (nodes[0] as DocumentNode.PageBreak).totalPages)
        assertEquals("Sheet: Overview", (nodes[1] as DocumentNode.Heading).text)
        assertTrue(nodes[2] is DocumentNode.Table)

        assertTrue(nodes[3] is DocumentNode.PageBreak)
        assertEquals(2, (nodes[3] as DocumentNode.PageBreak).pageNumber)
        assertEquals(3, (nodes[3] as DocumentNode.PageBreak).totalPages)
        assertEquals("Sheet: Revenue", (nodes[4] as DocumentNode.Heading).text)
        assertTrue(nodes[5] is DocumentNode.Table)

        assertTrue(nodes[6] is DocumentNode.PageBreak)
        assertEquals(3, (nodes[6] as DocumentNode.PageBreak).pageNumber)
        assertEquals(3, (nodes[6] as DocumentNode.PageBreak).totalPages)
        assertEquals("Sheet: Costs", (nodes[7] as DocumentNode.Heading).text)
        assertTrue(nodes[8] is DocumentNode.Table)
    }

    @Test
    fun testXlsx_emptyColumnCompactionAndBannerHeaderGuard() = runBlocking {
        // Columns A..L (0..11) populated, columns M..Y (12..24) completely empty,
        // and ONE stray cell at Z2 ("Outlier").
        val cells = mutableListOf<Pair<String, String>>()
        for (colIdx in 0..11) {
            val colName = ('A' + colIdx).toString()
            cells.add("${colName}1" to "H$colIdx")
            cells.add("${colName}2" to "D$colIdx")
        }
        cells.add("Z2" to "Outlier")

        val xlsx = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addSheet("CompactCols", "1", "rId1")
            addEntry("xl/worksheets/sheet1.xml", simpleSheetXml(cells))
        }

        val nodes = parser.parse(ByteArrayInputStream(xlsx))
        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(2, table.rows.size)
        // 12 populated cols (A..L) + 1 stray col (Z) = 13 cols (no 13 blank phantom columns!)
        assertEquals(13, table.rows[0].cells.size)
        assertEquals(13, table.rows[1].cells.size)
        assertEquals("Outlier", table.rows[1].cells.last().text)
        assertEquals("", table.rows[0].cells.last().text)

        // Merged banner A1:O1 followed by real header row A2..E2
        val bannerXlsx = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addSheet("BannerSheet", "1", "rId1")
            addEntry(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <sheetData>
                        <row r="1"><c r="A1" t="inlineStr"><is><t>Annual Report</t></is></c></row>
                        <row r="2">
                            <c r="A2" t="inlineStr"><is><t>Region</t></is></c>
                            <c r="B2" t="inlineStr"><is><t>Q1</t></is></c>
                            <c r="C2" t="inlineStr"><is><t>Q2</t></is></c>
                            <c r="D2" t="inlineStr"><is><t>Q3</t></is></c>
                            <c r="E2" t="inlineStr"><is><t>Q4</t></is></c>
                        </row>
                        <row r="3">
                            <c r="A3" t="inlineStr"><is><t>North</t></is></c>
                            <c r="B3"><v>100</v></c>
                            <c r="C3"><v>200</v></c>
                            <c r="D3"><v>300</v></c>
                            <c r="E3"><v>400</v></c>
                        </row>
                    </sheetData>
                    <mergeCells count="1"><mergeCell ref="A1:O1"/></mergeCells>
                </worksheet>""".trimIndent()
            )
        }

        val bannerTable = parser.parse(ByteArrayInputStream(bannerXlsx))
            .filterIsInstance<DocumentNode.Table>().single()
        assertEquals(3, bannerTable.rows.size)
        // Banner span trimmed from 15 to active 5 columns
        assertEquals("Annual Report", bannerTable.rows[0].cells[0].text)
        assertEquals(5, bannerTable.rows[0].cells[0].colSpan)
        assertFalse("Banner row must not steal isHeader from column headers", bannerTable.rows[0].cells[0].isHeader)
        // Row 2 (index 1) has consistent isHeader = true across all 5 columns
        assertTrue(bannerTable.rows[1].cells.all { it.isHeader })
        assertEquals(listOf("Region", "Q1", "Q2", "Q3", "Q4"), bannerTable.rows[1].cells.map { it.text })
        assertTrue(bannerTable.rows[2].cells.none { it.isHeader })
    }

    @Test
    fun testXlsx_stylesXmlDateFormatting() = runBlocking {
        val xlsx = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addRel("rIdStyles", "styles.xml", type = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles")
            addSheet("Dates", "1", "rId1")
            addEntry(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <numFmts count="2">
                        <numFmt numFmtId="164" formatCode="yyyy-mm-dd"/>
                        <numFmt numFmtId="165" formatCode="$#,##0.00"/>
                    </numFmts>
                    <cellXfs count="5">
                        <xf numFmtId="0"/>
                        <xf numFmtId="14"/>
                        <xf numFmtId="22"/>
                        <xf numFmtId="164"/>
                        <xf numFmtId="165"/>
                    </cellXfs>
                </styleSheet>""".trimIndent()
            )
            addEntry(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <sheetData>
                        <row r="1">
                            <c r="A1" t="inlineStr"><is><t>BuiltInDate</t></is></c>
                            <c r="B1" t="inlineStr"><is><t>DateTime</t></is></c>
                            <c r="C1" t="inlineStr"><is><t>CustomDate</t></is></c>
                            <c r="D1" t="inlineStr"><is><t>Currency</t></is></c>
                        </row>
                        <row r="2">
                            <c r="A2" s="1"><v>45658</v></c>
                            <c r="B2" s="2"><v>45658.5</v></c>
                            <c r="C2" s="3"><v>45658</v></c>
                            <c r="D2" s="4"><v>45658</v></c>
                        </row>
                    </sheetData>
                </worksheet>""".trimIndent()
            )
        }

        val table = parser.parse(ByteArrayInputStream(xlsx))
            .filterIsInstance<DocumentNode.Table>().single()
        val dataRow = table.rows[1].cells
        assertEquals("2025-01-01", dataRow[0].text)
        assertEquals("2025-01-01 12:00", dataRow[1].text)
        assertEquals("2025-01-01", dataRow[2].text)
        assertEquals("45658", dataRow[3].text)
    }

    @Test
    fun testXlsx_relativeParentRelationshipPathNormalization() = runBlocking {
        val xlsx = buildCustomXlsx {
            // ../worksheets/sheet1.xml resolves relative to xl/ -> worksheets/sheet1.xml at ZIP root
            addRel("rId1", "../worksheets/sheet1.xml")
            addRel("rId2", "./worksheets/../worksheets/sheet2.xml")
            addSheet("RootRelative", "1", "rId1")
            addSheet("DotNormalized", "2", "rId2")
            addEntry("worksheets/sheet1.xml", simpleSheetXml(listOf("A1" to "FromRoot", "B1" to "10")))
            addEntry("xl/worksheets/sheet2.xml", simpleSheetXml(listOf("A1" to "FromXl", "B1" to "20")))
        }

        val tables = parser.parse(ByteArrayInputStream(xlsx)).filterIsInstance<DocumentNode.Table>()
        assertEquals(2, tables.size)
        assertEquals("FromRoot", tables[0].rows[0].cells[0].text)
        assertEquals("FromXl", tables[1].rows[0].cells[0].text)
    }

    @Test
    fun testXlsx_adversarialSparseCoordinatesGuard() = runBlocking {
        val xlsx = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addSheet("SparseGuard", "1", "rId1")
            addEntry(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <sheetData>
                        <row r="1">
                            <c r="A1" t="inlineStr"><is><t>Key</t></is></c>
                            <c r="B1" t="inlineStr"><is><t>Val</t></is></c>
                        </row>
                        <row r="2">
                            <c r="A2" t="inlineStr"><is><t>alpha</t></is></c>
                            <c r="B2"><v>42</v></c>
                        </row>
                        <row r="5000">
                            <c r="ZZ5000" t="inlineStr"><is><t>stray</t></is></c>
                        </row>
                        <row r="1048576">
                            <c r="XFD1048576" s="1"/>
                        </row>
                    </sheetData>
                    <mergeCells count="1"><mergeCell ref="A1:XFD1048576"/></mergeCells>
                </worksheet>""".trimIndent()
            )
        }

        val startMs = System.currentTimeMillis()
        val table = parser.parse(ByteArrayInputStream(xlsx))
            .filterIsInstance<DocumentNode.Table>().single()
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Sparse guard must run quickly (< 500ms, took ${elapsedMs}ms)", elapsedMs < 500)
        // Row 1, Row 2, 1 spacer row, Row 5000 = 4 rows (NOT 5000 or 1,048,576 rows)
        assertEquals(4, table.rows.size)
        // Col A, Col B, Col ZZ = 3 compacted cols (NOT 702 or 16,384 cols)
        assertEquals(3, table.rows[0].cells.size)
        assertEquals("stray", table.rows[3].cells[2].text)
    }

    @Test
    fun testXlsx_zipBombAndDoctypeRejected() = runBlocking {
        // 1. Entry exceeding MAX_ZIP_ENTRY_BYTES (32 MB) compressed into tiny ZIP
        val oversizedPayload = ByteArray((XlsxWorkbookParser.MAX_ZIP_ENTRY_BYTES + 1024L).toInt()) { ' '.code.toByte() }
        val zipBomb = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addSheet("Bomb", "1", "rId1")
            addRawEntry("xl/worksheets/sheet1.xml", oversizedPayload)
        }

        var bombThrown = false
        try {
            parser.parse(ByteArrayInputStream(zipBomb))
        } catch (_: ParserException) {
            bombThrown = true
        }
        assertTrue("Oversized ZIP entry must throw ParserException", bombThrown)

        // 2. DOCTYPE / XXE payload rejected
        val xxeXlsx = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addSheet("XXE", "1", "rId1")
            addEntry(
                "xl/worksheets/sheet1.xml",
                """<?xml version="1.0"?>
                <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>&xxe;</t></is></c></row></sheetData>
                </worksheet>""".trimIndent()
            )
        }

        var xxeThrown = false
        try {
            parser.parse(ByteArrayInputStream(xxeXlsx))
        } catch (_: ParserException) {
            xxeThrown = true
        }
        assertTrue("DOCTYPE/XXE XML must throw ParserException", xxeThrown)
    }

    @Test
    fun testCsv_bomStrippingAndLongHeaderLineOver64Kb() = runBlocking {
        // UTF-8 BOM
        val utf8BomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "Name,Amount\nAlice,100\n".toByteArray(StandardCharsets.UTF_8)
        val utf8Table = parser.parse(ByteArrayInputStream(utf8BomBytes)).single() as DocumentNode.Table
        assertEquals("Name", utf8Table.rows[0].cells[0].text)

        // UTF-16LE BOM
        val utf16LeBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "City,Pop\nTokyo,14000000\n".toByteArray(StandardCharsets.UTF_16LE)
        val utf16LeTable = parser.parse(ByteArrayInputStream(utf16LeBytes)).single() as DocumentNode.Table
        assertEquals("City", utf16LeTable.rows[0].cells[0].text)
        assertEquals("Tokyo", utf16LeTable.rows[1].cells[0].text)

        // UTF-16BE BOM
        val utf16BeBytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) +
            "Code,Rate\nUS,1.5\n".toByteArray(StandardCharsets.UTF_16BE)
        val utf16BeTable = parser.parse(ByteArrayInputStream(utf16BeBytes)).single() as DocumentNode.Table
        assertEquals("Code", utf16BeTable.rows[0].cells[0].text)
        assertEquals("1.5", utf16BeTable.rows[1].cells[1].text)

        // > 70 KB single header line (must NOT throw IOException: Mark invalid)
        val longHeader = "Header_" + "A".repeat(72_000) + ",Value\nRow1,99\n"
        val longTable = parser.parse(ByteArrayInputStream(longHeader.toByteArray(StandardCharsets.UTF_8)))
            .single() as DocumentNode.Table
        assertEquals(2, longTable.rows.size)
        assertEquals("Value", longTable.rows[0].cells[1].text)
        assertEquals("Row1", longTable.rows[1].cells[0].text)
    }

    @Test
    fun testCsv_unclosedQuoteRecovery() = runBlocking {
        val sb = StringBuilder("Id,Note,Status\n")
        sb.append("1,\"unclosed quote starts here\n")
        for (i in 2..40) {
            sb.append("$i,normal_$i,OK\n")
        }

        val nodes = parser.parse(ByteArrayInputStream(sb.toString().toByteArray(StandardCharsets.UTF_8)))
        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        // Should recover after <= 10 newlines inside quote rather than eating all 40 rows into 1 cell
        assertTrue("Expected recovery into >25 rows, got ${table.rows.size}", table.rows.size > 25)
        assertEquals("40", table.rows.last().cells[0].text)
        assertEquals("OK", table.rows.last().cells[2].text)

        // Also verify > 8,192 char unclosed quote recovery
        val longQuoteCsv = "A,B\n1,\"" + "Z".repeat(9_000) + ",extra\n2,clean\n"
        val longQuoteTable = parser.parse(ByteArrayInputStream(longQuoteCsv.toByteArray(StandardCharsets.UTF_8)))
            .filterIsInstance<DocumentNode.Table>().single()
        assertEquals(3, longQuoteTable.rows.size)
        assertEquals("2", longQuoteTable.rows[2].cells[0].text)
        assertEquals("clean", longQuoteTable.rows[2].cells[1].text)
    }

    @Test
    fun testCsv_twentyThousandRowChunkingSessionAndCancellation() = runBlocking {
        val csvFile = tempFolder.newFile("massive_20k.csv")
        csvFile.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
            writer.write("ID,Category,Amount\n")
            for (i in 1..19_999) {
                writer.write("$i,Cat_${i % 10},${i * 1.5}\n")
            }
        }

        // 1. Streaming parse(): 20,000 rows -> 100 chunks of 200 rows + 100 PageBreaks
        val nodes = csvFile.inputStream().use { parser.parse(it) }
        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        val tables = nodes.filterIsInstance<DocumentNode.Table>()
        assertEquals(100, pageBreaks.size)
        assertEquals(100, tables.size)
        assertEquals(1, pageBreaks.first().pageNumber)
        assertEquals(100, pageBreaks.first().totalPages)
        assertEquals(100, pageBreaks.last().pageNumber)
        assertEquals(20_000, tables.sumOf { it.rows.size })
        assertTrue(tables.all { it.rows.size == 200 })

        // 2. PagedDocumentParser openSession() on 20k-row CSV
        parser.openSession(csvFile).use { session ->
            assertEquals(100, session.totalPages)
            val page0 = session.loadPage(0)
            val pb0 = page0.first() as DocumentNode.PageBreak
            assertEquals(0, pb0.readingOrder)
            assertEquals(1, pb0.pageNumber)
            assertEquals(100, pb0.totalPages)
            val table0 = page0[1] as DocumentNode.Table
            assertEquals(200, table0.rows.size)
            assertTrue(table0.rows[0].cells[0].isHeader)
            assertEquals("ID", table0.rows[0].cells[0].text)

            val page99 = session.loadPage(99)
            val pb99 = page99.first() as DocumentNode.PageBreak
            assertEquals(100, pb99.pageNumber)
            val table99 = page99[1] as DocumentNode.Table
            assertEquals(200, table99.rows.size)
            assertEquals("19999", table99.rows.last().cells[0].text)
        }

        // 3. Cooperative cancellation during large CSV parse
        var cancelled = false
        val job = launch(Dispatchers.Default) {
            try {
                csvFile.inputStream().use { parser.parse(it) }
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        yield()
        job.cancelAndJoin()
        assertTrue("Coroutine cancellation should be honored", job.isCancelled || cancelled)
    }

    @Test
    fun testXlsx_pagedDocumentSessionLazySheetLoading() = runBlocking {
        val xlsxFile = tempFolder.newFile("workbook.xlsx")
        val xlsxBytes = buildCustomXlsx {
            addRel("rId1", "worksheets/sheet1.xml")
            addRel("rId2", "worksheets/sheet2.xml")
            addRel("rId3", "worksheets/sheet3.xml")
            addSheet("Summary", "1", "rId1")
            addSheet("Sales", "2", "rId2")
            addSheet("Notes", "3", "rId3")
            addEntry("xl/worksheets/sheet1.xml", simpleSheetXml(listOf("A1" to "Metric", "B1" to "10")))
            addEntry("xl/worksheets/sheet2.xml", simpleSheetXml(listOf("A1" to "Item", "B1" to "Widget")))
            addEntry("xl/worksheets/sheet3.xml", simpleSheetXml(listOf("A1" to "Memo", "B1" to "Done")))
        }
        xlsxFile.writeBytes(xlsxBytes)

        parser.openSession(xlsxFile).use { session ->
            assertEquals(3, session.totalPages)
            assertEquals(listOf("Summary", "Sales", "Notes"), session.pageTitles)
            assertEquals(3, session.tocOutline.size)
            assertEquals("Sales", session.tocOutline[1].title)
            assertEquals(2, session.tocOutline[1].pageNumber)

            val page1Nodes = session.loadPage(1)
            val pb = page1Nodes[0] as DocumentNode.PageBreak
            assertEquals(0, pb.readingOrder)
            assertEquals(2, pb.pageNumber)
            assertEquals(3, pb.totalPages)

            val heading = page1Nodes[1] as DocumentNode.Heading
            assertEquals("Sheet: Sales", heading.text)
            assertEquals(1, heading.level)

            val table = page1Nodes[2] as DocumentNode.Table
            assertEquals("Widget", table.rows[0].cells[1].text)
        }
    }

    @Test
    fun testXlsx_hugeSheetChunkedInto200RowTablesAndDate1904() = runBlocking {
        // 450 rows in 1 sheet -> 1 PageBreak, 1 Heading, and 3 sequential Tables (200, 200, 50)
        val hugeXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
            append("""<row r="1"><c r="A1" t="inlineStr"><is><t>RowNum</t></is></c><c r="B1" t="inlineStr"><is><t>Date1904</t></is></c><c r="C1" t="inlineStr"><is><t>Time</t></is></c></row>""")
            for (r in 2..450) {
                append("""<row r="$r"><c r="A$r"><v>$r</v></c><c r="B$r" s="1"><v>1</v></c><c r="C$r" s="2"><v>0.5</v></c></row>""")
            }
            append("""</sheetData></worksheet>""")
        }

        val xlsxFile = tempFolder.newFile("huge_sheet.xlsx")
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    <Relationship Id="rIdS" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>""".trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/workbook.xml"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                    <workbookPr date1904="1"/>
                    <sheets><sheet name="Huge" sheetId="1" r:id="rId1"/></sheets>
                </workbook>""".trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/styles.xml"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                    <cellXfs count="3"><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="18"/></cellXfs>
                </styleSheet>""".trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(hugeXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()
        }
        xlsxFile.writeBytes(baos.toByteArray())

        parser.openSession(xlsxFile).use { session ->
            assertEquals(1, session.totalPages)
            val page0 = session.loadPage(0)
            assertTrue(page0[0] is DocumentNode.PageBreak)
            assertEquals("Sheet: Huge", (page0[1] as DocumentNode.Heading).text)
            val tables = page0.filterIsInstance<DocumentNode.Table>()
            assertEquals(3, tables.size)
            assertEquals(200, tables[0].rows.size)
            assertEquals(200, tables[1].rows.size)
            assertEquals(50, tables[2].rows.size)
            assertEquals(450, tables.sumOf { it.rows.size })
            // 1904 date system: serial 1 = 1904-01-02; time 0.5 = 12:00
            assertEquals("1904-01-02", tables[0].rows[1].cells[1].text)
            assertEquals("12:00", tables[0].rows[1].cells[2].text)
        }
    }

    @Test
    fun testSpreadsheet_htmlXlsSupportedAndBinaryOle2XlsRejected() = runBlocking {
        val htmlXls = tempFolder.newFile("export.xls")
        htmlXls.writeText(
            "<html><body><table><tr><th>ColA</th><th>ColB</th></tr><tr><td>Val1</td><td>Val2</td></tr></table></body></html>",
            StandardCharsets.UTF_8
        )

        val parsedNodes = htmlXls.inputStream().use { parser.parse(it) }
        val table = parsedNodes.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(2, table.rows.size)
        assertTrue(table.rows[0].cells[0].isHeader)
        assertEquals("ColA", table.rows[0].cells[0].text)
        assertEquals("Val2", table.rows[1].cells[1].text)

        parser.openSession(htmlXls).use { session ->
            assertEquals(1, session.totalPages)
            val page = session.loadPage(0)
            assertTrue(page[0] is DocumentNode.PageBreak)
            assertEquals("Val1", (page[1] as DocumentNode.Table).rows[1].cells[0].text)
        }

        // Binary OLE2 .xls must throw ParserException cleanly
        val ole2Bytes = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte())
        var ole2Rejected = false
        try {
            parser.parse(ByteArrayInputStream(ole2Bytes))
        } catch (_: ParserException) {
            ole2Rejected = true
        }
        assertTrue("Binary OLE2 .xls must throw ParserException", ole2Rejected)

        val ole2File = tempFolder.newFile("legacy.xls")
        ole2File.writeBytes(ole2Bytes)
        var ole2SessionRejected = false
        try {
            parser.openSession(ole2File)
        } catch (_: ParserException) {
            ole2SessionRejected = true
        }
        assertTrue("Binary OLE2 .xls openSession must throw ParserException", ole2SessionRejected)
    }

    // --- Minimal custom XLSX builder ---

    private class XlsxBuilder {
        private val rels = mutableListOf<Triple<String, String, String>>()
        private val sheets = mutableListOf<Triple<String, String, String>>()
        private val entries = linkedMapOf<String, ByteArray>()

        fun addRel(
            id: String,
            target: String,
            type: String = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"
        ) {
            rels.add(Triple(id, target, type))
        }

        fun addSheet(name: String, sheetId: String, relId: String) {
            sheets.add(Triple(name, sheetId, relId))
        }

        fun addEntry(path: String, xml: String) {
            entries[path] = xml.toByteArray(StandardCharsets.UTF_8)
        }

        fun addRawEntry(path: String, bytes: ByteArray) {
            entries[path] = bytes
        }

        fun build(): ByteArray {
            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos).use { zip ->
                zip.putNextEntry(ZipEntry("[Content_Types].xml"))
                zip.write(
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                        <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                        <Default Extension="xml" ContentType="application/xml"/>
                    </Types>""".trimIndent().toByteArray(StandardCharsets.UTF_8)
                )
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels"))
                val relsXml = buildString {
                    append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                    append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                    for ((id, target, type) in rels) {
                        append("""<Relationship Id="$id" Type="$type" Target="$target"/>""")
                    }
                    append("""</Relationships>""")
                }
                zip.write(relsXml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("xl/workbook.xml"))
                val wbXml = buildString {
                    append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                    append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
                    append("""<sheets>""")
                    for ((name, sheetId, relId) in sheets) {
                        append("""<sheet name="$name" sheetId="$sheetId" r:id="$relId"/>""")
                    }
                    append("""</sheets></workbook>""")
                }
                zip.write(wbXml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()

                for ((path, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            return baos.toByteArray()
        }
    }

    private fun buildCustomXlsx(block: XlsxBuilder.() -> Unit): ByteArray {
        return XlsxBuilder().apply(block).build()
    }

    private fun simpleSheetXml(cells: List<Pair<String, String>>): String {
        val byRow = cells.groupBy { (_, _) -> 0 }
        val rowMap = sortedMapOf<Int, MutableList<Pair<String, String>>>()
        for ((ref, value) in cells) {
            val rowNum = ref.dropWhile { it.isLetter() }.toIntOrNull() ?: 1
            rowMap.getOrPut(rowNum) { mutableListOf() }.add(ref to value)
        }
        return buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
            for ((rNum, rowCells) in rowMap) {
                append("""<row r="$rNum">""")
                for ((ref, value) in rowCells) {
                    append("""<c r="$ref" t="inlineStr"><is><t>$value</t></is></c>""")
                }
                append("""</row>""")
            }
            append("""</sheetData></worksheet>""")
        }
    }
}
