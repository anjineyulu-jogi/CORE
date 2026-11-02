package com.core.parser.spreadsheet

import com.core.model.DocumentNode
import com.core.model.TextAlignment
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SpreadsheetDocumentParserTest {

    private val parser = SpreadsheetDocumentParser()

    @Test
    fun testCsvParser_standardCommaDelimited() = runBlocking {
        val csv = """
            Product,Category,Price,Quantity
            Laptop,Electronics,999.99,15
            Desk Chair,Furniture,$149.50,42
            Headphones,Audio,89.00,120
        """.trimIndent()

        val nodes = parser.parse(ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)))
        assertEquals(1, nodes.size)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(4, table.rows.size)

        // Row 0 is header
        val headerCells = table.rows[0].cells
        assertEquals(4, headerCells.size)
        assertTrue(headerCells[0].isHeader)
        assertTrue(headerCells[0].isBold)
        assertEquals("Product", headerCells[0].text)
        assertEquals("Quantity", headerCells[3].text)

        // Data rows
        val row1 = table.rows[1].cells
        assertFalse(row1[0].isHeader)
        assertEquals("Laptop", row1[0].text)
        assertEquals(TextAlignment.LEFT, row1[0].alignment)
        assertEquals("999.99", row1[2].text)
        assertEquals(TextAlignment.RIGHT, row1[2].alignment)
        assertEquals("15", row1[3].text)
        assertEquals(TextAlignment.RIGHT, row1[3].alignment)
    }

    @Test
    fun testCsvParser_rfc4180QuotesAndEscapes() = runBlocking {
        val csv = "Name,Description,Notes\r\n" +
            "\"Acme, Inc.\",\"Contains a comma, inside\",\"Standard item\"\r\n" +
            "\"Gadget \"\"Pro\"\"\",\"Has \"\"escaped\"\" quotes\",\"Line 1\nLine 2\"\r\n"

        val nodes = parser.parse(ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)))
        assertEquals(1, nodes.size)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(3, table.rows.size)

        val row1 = table.rows[1].cells
        assertEquals("Acme, Inc.", row1[0].text)
        assertEquals("Contains a comma, inside", row1[1].text)

        val row2 = table.rows[2].cells
        assertEquals("Gadget \"Pro\"", row2[0].text)
        assertEquals("Has \"escaped\" quotes", row2[1].text)
        assertEquals("Line 1\nLine 2", row2[2].text)
    }

    @Test
    fun testTsvParser_tabDelimited() = runBlocking {
        val tsv = "ID\tFull Name\tDepartment\tSalary\n" +
            "101\tAlice Smith\tEngineering\t$125,000\n" +
            "102\tBob Jones\tDesign\t$98,500\n"

        val nodes = parser.parse(ByteArrayInputStream(tsv.toByteArray(StandardCharsets.UTF_8)))
        assertEquals(1, nodes.size)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(3, table.rows.size)
        assertEquals("ID", table.rows[0].cells[0].text)
        assertEquals("Full Name", table.rows[0].cells[1].text)
        assertEquals("Alice Smith", table.rows[1].cells[1].text)
        assertEquals("$125,000", table.rows[1].cells[3].text)
    }

    @Test
    fun testCsvParser_raggedRows() = runBlocking {
        val csv = """
            Col1,Col2,Col3
            A,B
            X,Y,Z,W
            1
        """.trimIndent()

        val nodes = parser.parse(ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)))
        assertEquals(1, nodes.size)

        val table = nodes[0] as DocumentNode.Table
        assertEquals(4, table.rows.size)

        // Max columns is 4 from row 3 (X,Y,Z,W)
        // All rows should be normalized to 4 cells
        for (row in table.rows) {
            assertEquals(4, row.cells.size)
        }
        assertEquals("A", table.rows[1].cells[0].text)
        assertEquals("B", table.rows[1].cells[1].text)
        assertEquals("", table.rows[1].cells[2].text)
        assertEquals("", table.rows[1].cells[3].text)
    }

    @Test
    fun testXlsxParser_singleSheetWithSharedStringsAndNumbers() = runBlocking {
        val xlsxBytes = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "Quarterly Sales",
                    sharedStrings = listOf("Region", "Quarter", "Revenue", "North", "Q1"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("B1", "s", "1"), CellSpec("C1", "s", "2")),
                        listOf(CellSpec("A2", "s", "3"), CellSpec("B2", "s", "4"), CellSpec("C2", null, "45000.0"))
                    )
                )
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(xlsxBytes))
        assertTrue("Nodes should not be empty", nodes.isNotEmpty())

        val heading = nodes.filterIsInstance<DocumentNode.Heading>().firstOrNull()
        assertNotNull("Should contain sheet heading", heading)
        assertEquals("Sheet: Quarterly Sales", heading?.text)

        val table = nodes.filterIsInstance<DocumentNode.Table>().firstOrNull()
        assertNotNull("Should contain table", table)
        assertEquals(2, table?.rows?.size)

        val headerRow = table!!.rows[0].cells
        assertEquals("Region", headerRow[0].text)
        assertEquals("Quarter", headerRow[1].text)
        assertEquals("Revenue", headerRow[2].text)

        val dataRow = table.rows[1].cells
        assertEquals("North", dataRow[0].text)
        assertEquals("Q1", dataRow[1].text)
        assertEquals("45000", dataRow[2].text) // .0 cleanly trimmed for integers

        val pageBreak = nodes.filterIsInstance<DocumentNode.PageBreak>().firstOrNull()
        assertNotNull(pageBreak)
        assertEquals(1, pageBreak?.pageNumber)
        assertEquals(1, pageBreak?.totalPages)
    }

    @Test
    fun testXlsxParser_multiSheetWithLandmarks() = runBlocking {
        val xlsxBytes = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "Summary",
                    sharedStrings = listOf("Metric", "Value", "Users", "10000"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("B1", "s", "1")),
                        listOf(CellSpec("A2", "s", "2"), CellSpec("B2", "s", "3"))
                    )
                ),
                SampleSheet(
                    name = "Details",
                    sharedStrings = listOf("DetailID", "Status", "D-101", "Completed"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("B1", "s", "1")),
                        listOf(CellSpec("A2", "s", "2"), CellSpec("B2", "s", "3"))
                    )
                )
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(xlsxBytes))
        val headings = nodes.filterIsInstance<DocumentNode.Heading>()
        assertEquals(2, headings.size)
        assertEquals("Sheet: Summary", headings[0].text)
        assertEquals("Sheet: Details", headings[1].text)

        val tables = nodes.filterIsInstance<DocumentNode.Table>()
        assertEquals(2, tables.size)

        val pageBreaks = nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertEquals(2, pageBreaks.size)
        assertEquals(1, pageBreaks[0].pageNumber)
        assertEquals(2, pageBreaks[0].totalPages)
        assertEquals(2, pageBreaks[1].pageNumber)
        assertEquals(2, pageBreaks[1].totalPages)
    }

    @Test
    fun testXlsxParser_mergedCells() = runBlocking {
        val xlsxBytes = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "Merged",
                    sharedStrings = listOf("Header Spanning 2 Cols", "Val1", "Val2"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0")),
                        listOf(CellSpec("A2", "s", "1"), CellSpec("B2", "s", "2"))
                    ),
                    merges = listOf("A1:B1")
                )
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(xlsxBytes))
        val table = nodes.filterIsInstance<DocumentNode.Table>().first()
        val row0 = table.rows[0].cells
        assertEquals("Header Spanning 2 Cols", row0[0].text)
        assertEquals(2, row0[0].colSpan)
    }

    @Test
    fun testXlsxParser_verticalMergeNoColumnShift() = runBlocking {
        // A1:A2 merged (Category). B1 = Sub1, B2 = Sub2.
        // In row 1 (0-based index 1), column A must contain continuation and B must remain at column 1.
        val xlsxBytes = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "VerticalMerge",
                    sharedStrings = listOf("Category", "Sub1", "Sub2"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("B1", "s", "1")),
                        listOf(CellSpec("B2", "s", "2"))
                    ),
                    merges = listOf("A1:A2")
                )
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(xlsxBytes))
        val table = nodes.filterIsInstance<DocumentNode.Table>().first()
        assertEquals(2, table.rows.size)

        // Row 0: Category, Sub1
        assertEquals("Category", table.rows[0].cells[0].text)
        assertEquals("Sub1", table.rows[0].cells[1].text)

        // Row 1: Category (continuation cell at col 0), Sub2 (at col 1)
        assertEquals("Category", table.rows[1].cells[0].text)
        assertEquals("Sub2", table.rows[1].cells[1].text)
    }

    @Test
    fun testSpreadsheet_doesNotInventTrailingEmptyRowsOrColumns() = runBlocking {
        val csv = "Name,Score,\r\nAda,10,\r\n"
        val csvNodes = parser.parse(ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)))
        val csvTable = csvNodes.filterIsInstance<DocumentNode.Table>().first()
        assertEquals(2, csvTable.rows.size)
        assertEquals(2, csvTable.rows[0].cells.size)
        assertEquals(listOf("Name", "Score"), csvTable.rows[0].cells.map { it.text })
        assertEquals(listOf("Ada", "10"), csvTable.rows[1].cells.map { it.text })
        assertFalse(csvTable.rows.any { row -> row.cells.all { it.text.isBlank() } })
        assertFalse(csvTable.rows[0].cells.last().text.isBlank())

        // J10 is a formula whose cached result is blank. Excel shows nothing there.
        // It must not grow the sheet out to column J or row 10.
        val xlsxBytes = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "Scores",
                    sharedStrings = listOf("Name", "Score", "Ada"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("B1", "s", "1")),
                        listOf(
                            CellSpec("A2", "s", "2"),
                            CellSpec("B2", null, "42", formula = "SUM(B2)")
                        ),
                        listOf(CellSpec("J10", null, "", formula = "SUM(A10)"))
                    )
                )
            )
        )
        val xlsxNodes = parser.parse(ByteArrayInputStream(xlsxBytes))
        val xlsxTable = xlsxNodes.filterIsInstance<DocumentNode.Table>().first()
        assertEquals(2, xlsxTable.rows.size)
        assertEquals(2, xlsxTable.rows[0].cells.size)
        assertEquals(listOf("Name", "Score"), xlsxTable.rows[0].cells.map { it.text })
        assertEquals(listOf("Ada", "42"), xlsxTable.rows[1].cells.map { it.text })
        assertFalse(xlsxTable.rows.any { row -> row.cells.all { it.text.isBlank() } })
        assertTrue(xlsxTable.rows.all { row -> row.cells.any { it.text.isNotBlank() } })
    }

    @Test
    fun testSpreadsheet_keepsGapOnlyWhenSourceHasOne() = runBlocking {
        val gapCsv = "Left,,Right\r\n1,,3\r\n"
        val gapNodes = parser.parse(ByteArrayInputStream(gapCsv.toByteArray(StandardCharsets.UTF_8)))
        val gapTable = gapNodes.filterIsInstance<DocumentNode.Table>().first()
        assertEquals(2, gapTable.rows.size)
        assertEquals(3, gapTable.rows[0].cells.size)
        assertEquals(listOf("Left", "", "Right"), gapTable.rows[0].cells.map { it.text })
        assertEquals(listOf("1", "", "3"), gapTable.rows[1].cells.map { it.text })

        val tightCsv = "Left,Right\r\n1,3\r\n"
        val tightNodes = parser.parse(ByteArrayInputStream(tightCsv.toByteArray(StandardCharsets.UTF_8)))
        val tightTable = tightNodes.filterIsInstance<DocumentNode.Table>().first()
        assertEquals(2, tightTable.rows.size)
        assertEquals(2, tightTable.rows[0].cells.size)
        assertEquals(listOf("Left", "Right"), tightTable.rows[0].cells.map { it.text })
        assertTrue(tightTable.rows.all { row -> row.cells.none { it.text.isBlank() } })

        val gapXlsx = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "Gap",
                    sharedStrings = listOf("Left", "Right"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("C1", "s", "1"))
                    )
                )
            )
        )
        val gapSheet = parser.parse(ByteArrayInputStream(gapXlsx))
            .filterIsInstance<DocumentNode.Table>().first()
        assertEquals(1, gapSheet.rows.size)
        assertEquals(listOf("Left", "", "Right"), gapSheet.rows[0].cells.map { it.text })

        val tightXlsx = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "Tight",
                    sharedStrings = listOf("Left", "Right"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("B1", "s", "1"))
                    )
                )
            )
        )
        val tightSheet = parser.parse(ByteArrayInputStream(tightXlsx))
            .filterIsInstance<DocumentNode.Table>().first()
        assertEquals(1, tightSheet.rows.size)
        assertEquals(listOf("Left", "Right"), tightSheet.rows[0].cells.map { it.text })
    }

    @Test
    fun testXlsxParser_preservesIntentionalBlankSpacerRow() = runBlocking {
        // Row 1: Header (A1, B1)
        // Row 2: <blank row>
        // Row 3: Data (A3, B3)
        val xlsxBytes = buildSampleXlsx(
            sheets = listOf(
                SampleSheet(
                    name = "SpacerRow",
                    sharedStrings = listOf("TitleA", "TitleB", "DataA", "DataB"),
                    rows = listOf(
                        listOf(CellSpec("A1", "s", "0"), CellSpec("B1", "s", "1")),
                        emptyList(),
                        listOf(CellSpec("A3", "s", "2"), CellSpec("B3", "s", "3"))
                    )
                )
            )
        )

        val nodes = parser.parse(ByteArrayInputStream(xlsxBytes))
        val table = nodes.filterIsInstance<DocumentNode.Table>().first()
        // Must preserve 3 rows: Header, Spacer Row, Data
        assertEquals(3, table.rows.size)
        assertEquals("TitleA", table.rows[0].cells[0].text)
        assertTrue(table.rows[1].cells.all { it.text.isBlank() })
        assertEquals("DataA", table.rows[2].cells[0].text)
    }

    @Test
    fun testSpreadsheetParser_stressTest() = runBlocking {
        // Build 100 rows x 10 cols = 1,000 cells CSV
        val sb = StringBuilder()
        sb.append((1..10).joinToString(",") { "Col$it" }).append("\n")
        for (r in 1..100) {
            sb.append((1..10).joinToString(",") { c -> "Cell_${r}_$c" }).append("\n")
        }

        val startTime = System.currentTimeMillis()
        val nodes = parser.parse(ByteArrayInputStream(sb.toString().toByteArray(StandardCharsets.UTF_8)))
        val elapsedMs = System.currentTimeMillis() - startTime

        assertEquals(1, nodes.size)
        val table = nodes[0] as DocumentNode.Table
        assertEquals(101, table.rows.size)
        assertEquals(10, table.rows[0].cells.size)
        assertTrue("Parsing 1,000 cells should complete under 200ms (took ${elapsedMs}ms)", elapsedMs < 200)
    }

    // --- Helper for in-memory XLSX ZIP generation ---
    private data class CellSpec(
        val ref: String,
        val type: String?,
        val value: String,
        val formula: String? = null
    )
    private data class SampleSheet(
        val name: String,
        val sharedStrings: List<String> = emptyList(),
        val rows: List<List<CellSpec>> = emptyList(),
        val merges: List<String> = emptyList()
    )

    private fun buildSampleXlsx(sheets: List<SampleSheet>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            // [Content_Types].xml
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="xml" ContentType="application/xml"/>
                    <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                    <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
                </Types>""".trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
            zip.closeEntry()

            // xl/_rels/workbook.xml.rels
            zip.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels"))
            val relsXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                append("""<Relationship Id="rIdShared" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>""")
                sheets.forEachIndexed { idx, _ ->
                    append("""<Relationship Id="rId${idx + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${idx + 1}.xml"/>""")
                }
                append("""</Relationships>""")
            }
            zip.write(relsXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()

            // xl/workbook.xml
            zip.putNextEntry(ZipEntry("xl/workbook.xml"))
            val workbookXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
                append("""<sheets>""")
                sheets.forEachIndexed { idx, s ->
                    append("""<sheet name="${s.name}" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>""")
                }
                append("""</sheets></workbook>""")
            }
            zip.write(workbookXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()

            // xl/sharedStrings.xml
            val allStrings = sheets.flatMap { it.sharedStrings }.distinct()
            zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            val sstXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${allStrings.size}" uniqueCount="${allStrings.size}">""")
                allStrings.forEach { s ->
                    append("""<si><t>$s</t></si>""")
                }
                append("""</sst>""")
            }
            zip.write(sstXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()

            // Worksheets
            sheets.forEachIndexed { idx, s ->
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet${idx + 1}.xml"))
                val sheetXml = buildString {
                    append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                    append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
                    append("""<sheetData>""")
                    s.rows.forEachIndexed { rIdx, row ->
                        append("""<row r="${rIdx + 1}">""")
                        row.forEach { cell ->
                            val tAttr = if (cell.type != null) """ t="${cell.type}"""" else ""
                            val formulaXml = cell.formula?.let { "<f>${it}</f>" }.orEmpty()
                            append("""<c r="${cell.ref}"$tAttr>$formulaXml<v>${cell.value}</v></c>""")
                        }
                        append("""</row>""")
                    }
                    append("""</sheetData>""")
                    if (s.merges.isNotEmpty()) {
                        append("""<mergeCells count="${s.merges.size}">""")
                        s.merges.forEach { m ->
                            append("""<mergeCell ref="$m"/>""")
                        }
                        append("""</mergeCells>""")
                    }
                    append("""</worksheet>""")
                }
                zip.write(sheetXml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
