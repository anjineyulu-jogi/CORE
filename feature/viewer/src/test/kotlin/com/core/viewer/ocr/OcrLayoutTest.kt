package com.core.viewer.ocr

import com.core.model.DocumentNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrLayoutTest {
    @Test
    fun buildsHeadingParagraphLinkListAndEstimatedTable() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(
                    lines = listOf(
                        line(top = 0, height = 40, "Introduction")
                    )
                ),
                OcrLayout.Block(
                    lines = listOf(
                        line(top = 50, height = 16, "This is the body"),
                        line(top = 70, height = 16, "of the scanned page.")
                    )
                ),
                OcrLayout.Block(
                    lines = listOf(line(top = 100, height = 16, "https://example.com/guide"))
                ),
                OcrLayout.Block(
                    lines = listOf(line(top = 130, height = 16, "1. First step"))
                ),
                OcrLayout.Block(
                    lines = listOf(
                        line(top = 180, height = 16, word("Name", 0), word("Score", 120)),
                        line(top = 210, height = 16, word("Ada", 0), word("10", 120))
                    )
                )
            )
        )

        val nodes = OcrLayout.build(listOf(page))
        assertTrue(nodes[0] is DocumentNode.PageBreak)
        val heading = nodes.filterIsInstance<DocumentNode.Heading>().single()
        assertEquals("Introduction", heading.text)
        assertEquals(1, heading.level)
        val paragraph = nodes.filterIsInstance<DocumentNode.Paragraph>().single()
        assertEquals("This is the body of the scanned page.", paragraph.text)
        val link = nodes.filterIsInstance<DocumentNode.Link>().single()
        assertEquals("https://example.com/guide", link.url)
        val item = nodes.filterIsInstance<DocumentNode.ListItem>().single()
        assertEquals("First step", item.text)
        assertTrue(item.isOrdered)
        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        assertTrue(table.structureEstimated)
        assertEquals("Name", table.rows.first().cells.first().text)
        assertTrue(table.rows.first().cells.first().isHeader)
        assertEquals("10", table.rows[1].cells[1].text)
    }

    @Test
    fun groupsSeparateWordsIntoColumnsAndRepairsABrokenUrl() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(listOf(line(top = 100, height = 16, "htps://example.com/guide"))),
                OcrLayout.Block(listOf(line(top = 180, height = 16, "Name"))),
                OcrLayout.Block(listOf(line(top = 180, height = 16, word("Score", 120)))),
                OcrLayout.Block(listOf(line(top = 210, height = 16, "Ada"))),
                OcrLayout.Block(listOf(line(top = 210, height = 16, word("10", 120, top = 210))))
            )
        )
        val nodes = OcrLayout.build(listOf(page))
        assertEquals("https://example.com/guide", nodes.filterIsInstance<DocumentNode.Link>().single().url)
        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(listOf("Name", "Score"), table.rows[0].cells.map { it.text })
        assertEquals(listOf("Ada", "10"), table.rows[1].cells.map { it.text })
    }

    @Test
    fun keepsWordsInTheSameColumnTogether() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(
                    lines = listOf(
                        line(top = 180, height = 16, word("Name", 0), word("Score", 200)),
                        line(
                            top = 210,
                            height = 16,
                            word("Ada", 0),
                            word("Lovelace", 40),
                            word("10", 200)
                        )
                    )
                )
            )
        )
        val table = OcrLayout.build(listOf(page)).filterIsInstance<DocumentNode.Table>().single()
        assertTrue(table.structureEstimated)
        assertEquals(listOf("Name", "Score"), table.rows[0].cells.map { it.text })
        assertTrue(table.rows[0].cells.first().isHeader)
        assertEquals(listOf("Ada Lovelace", "10"), table.rows[1].cells.map { it.text })
    }

    @Test
    fun keepsMultiWordCellsTogetherWhenSeveralRowsAlign() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(
                    lines = listOf(
                        line(top = 40, height = 16, "Large print copies are ready for the reading room."),
                        line(
                            top = 180,
                            height = 16,
                            word("Item", 80),
                            word("Name", 120),
                            word("Status", 560),
                            word("Note", 620)
                        ),
                        line(
                            top = 270,
                            height = 16,
                            word("Audio", 80),
                            word("Guides", 130),
                            word("Fully", 560),
                            word("Ready", 620)
                        ),
                        line(
                            top = 360,
                            height = 16,
                            word("Large", 80),
                            word("Print", 130),
                            word("In", 560),
                            word("Review", 590)
                        )
                    )
                )
            )
        )
        val nodes = OcrLayout.build(listOf(page))
        assertEquals(
            "Large print copies are ready for the reading room.",
            nodes.filterIsInstance<DocumentNode.Paragraph>().single().text
        )
        val table = nodes.filterIsInstance<DocumentNode.Table>().single()
        assertEquals(listOf("Item Name", "Status Note"), table.rows[0].cells.map { it.text })
        assertEquals(listOf("Audio Guides", "Fully Ready"), table.rows[1].cells.map { it.text })
        assertEquals(listOf("Large Print", "In Review"), table.rows[2].cells.map { it.text })
    }

    @Test
    fun aNormalSentenceWithAWideGapStaysProse() {
        val page = OcrLayout.Page(
            pageNumber = 1,
            blocks = listOf(
                OcrLayout.Block(
                    lines = listOf(
                        line(
                            top = 40,
                            height = 16,
                            word("This", 0),
                            word("sentence", 48),
                            word("keeps", 240),
                            word("going", 300)
                        ),
                        line(
                            top = 70,
                            height = 16,
                            word("and", 0),
                            word("never", 48),
                            word("forms", 240),
                            word("a", 300),
                            word("table", 330)
                        )
                    )
                )
            )
        )
        val nodes = OcrLayout.build(listOf(page))
        assertTrue(nodes.none { it is DocumentNode.Table })
        assertEquals(
            "This sentence keeps going and never forms a table",
            nodes.filterIsInstance<DocumentNode.Paragraph>().single().text
        )
    }

    private fun line(top: Int, height: Int, text: String): OcrLayout.Line =
        OcrLayout.Line(listOf(word(text, left = 0, top = top, height = height)))

    private fun line(top: Int, height: Int, vararg words: OcrLayout.Word): OcrLayout.Line =
        OcrLayout.Line(words.map { it.copy(top = top, bottom = top + height) })

    private fun word(text: String, left: Int, top: Int = 0, height: Int = 16): OcrLayout.Word =
        OcrLayout.Word(text, left, top, left + text.length * 8, top + height)
}
