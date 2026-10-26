package com.core.app.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.core.model.DocumentNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScanTextReaderTest {
    @Test
    fun readsPrintedLinesFromAPicture() = runBlocking {
        val bitmap = Bitmap.createBitmap(1000, 900, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 84f
            isFakeBoldText = true
        }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 40f
        }
        canvas.drawText("Introduction", 48f, 140f, heading)
        canvas.drawText("This is the body of the scanned page.", 48f, 260f, body)
        canvas.drawText("https://example.com/guide", 48f, 360f, body)
        canvas.drawText("1. First step", 48f, 460f, body)
        canvas.drawText("Name", 48f, 620f, body)
        canvas.drawText("Score", 520f, 620f, body)
        canvas.drawText("Ada", 48f, 700f, body)
        canvas.drawText("10", 520f, 700f, body)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val reader = ScanTextReader(context)
        val nodes = try {
            reader.readBitmap(bitmap)
        } finally {
            reader.close()
        }
        val text = nodes.joinToString("\n") { node ->
            when (node) {
                is DocumentNode.Heading -> node.text
                is DocumentNode.Paragraph -> node.text
                is DocumentNode.Link -> node.url
                is DocumentNode.ListItem -> node.text
                is DocumentNode.Table -> node.rows.joinToString(" | ") { row ->
                    row.cells.joinToString(",") { it.text }
                }
                else -> ""
            }
        }
        assertTrue(text, text.contains("Introduction"))
        assertTrue(text, text.contains("body of the scanned page"))
        assertTrue(text, text.contains("example.com/guide"))
        assertTrue(text, text.contains("First step"))
    }
}
