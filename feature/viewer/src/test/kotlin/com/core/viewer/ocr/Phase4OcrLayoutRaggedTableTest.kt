package com.core.viewer.ocr

import com.core.model.DocumentNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4OcrLayoutRaggedTableTest {

    @Test
    fun raggedRowMissingMiddleColumnEmitsEmptyCellAndKeepsColumnsAligned() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(
                    lines = listOf(
                        line(top = 100, height = 16, word("Name", 0), word("Role", 180), word("Score", 360)),
                        line(top = 140, height = 16, word("Ada", 0), word("10", 360)),
                        line(top = 180, height = 16, word("Bob", 0), word("Lead", 180), word("20", 360))
                    )
                )
            )
        )

        val nodes = OcrLayout.build(listOf(page))
        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(3, table.rows.size)
        assertEquals(listOf("Name", "Role", "Score"), table.rows[0].cells.map { it.text })
        assertEquals(listOf("Ada", "", "10"), table.rows[1].cells.map { it.text })
        assertEquals(listOf("Bob", "Lead", "20"), table.rows[2].cells.map { it.text })
    }

    @Test
    fun raggedRowMissingLastColumnPreservesAlignmentWithoutSwallowingFollowingProse() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(
                    lines = listOf(
                        line(top = 100, height = 16, word("Item", 0), word("Owner", 180), word("Count", 360)),
                        line(top = 140, height = 16, word("Guide", 0), word("Sam", 180)),
                        line(top = 180, height = 16, word("Notes", 0), word("Amy", 180), word("4", 360)),
                        line(
                            top = 240,
                            height = 16,
                            word("This", 0),
                            word("summary", 42),
                            word("explains", 112),
                            word("the", 186),
                            word("table", 220),
                            word("above.", 270)
                        )
                    )
                )
            )
        )

        val nodes = OcrLayout.build(listOf(page))
        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(3, table.rows.size)
        assertEquals(listOf("Item", "Owner", "Count"), table.rows[0].cells.map { it.text })
        assertEquals(listOf("Guide", "Sam", ""), table.rows[1].cells.map { it.text })
        assertEquals(listOf("Notes", "Amy", "4"), table.rows[2].cells.map { it.text })

        val paragraphs = nodes.filterIsInstance<DocumentNode.Paragraph>().map { it.text }
        assertEquals(listOf("This summary explains the table above."), paragraphs)
    }

    @Test
    fun pageWithPreviewUriEmitsImageUriWithoutRetainingInMemoryBytes() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(lines = listOf(line(top = 40, height = 16, word("Hello", 0))))
            ),
            imageJpeg = null,
            imageUri = "file:///cache/ocr_previews/scan_p1.jpg"
        )

        val nodes = OcrLayout.build(listOf(page))
        val image = nodes.filterIsInstance<DocumentNode.Image>().single()
        assertEquals("file:///cache/ocr_previews/scan_p1.jpg", image.imageUri)
        assertNull(image.imageBytes)
        assertTrue(image.contentDescription.contains("Scanned page 1"))
    }

    private fun line(top: Int, height: Int, vararg words: OcrLayout.Word): OcrLayout.Line =
        OcrLayout.Line(words.map { it.copy(top = top, bottom = top + height) })

    private fun word(text: String, left: Int, top: Int = 0, height: Int = 16): OcrLayout.Word =
        OcrLayout.Word(text, left, top, left + text.length * 8, top + height)
}
