package com.core.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.core.model.DocumentNode
import com.core.viewer.ocr.OcrLayout
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reads printed text from a photo or a scanned PDF with on-device OCR.
 * PDF, Word, and spreadsheet files opened from the library still use their own parsers.
 */
class ScanTextReader(context: Context) {
    private val appContext = context.applicationContext
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun read(uri: Uri, displayName: String): List<DocumentNode> = withContext(Dispatchers.IO) {
        val name = displayName.lowercase()
        if (name.endsWith(".pdf")) readPdf(uri) else readImage(uri)
    }

    suspend fun readBitmap(bitmap: Bitmap): List<DocumentNode> = withContext(Dispatchers.IO) {
        try {
            OcrLayout.build(listOf(recognize(bitmap, pageNumber = 1)))
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun readFile(file: java.io.File): List<DocumentNode> = withContext(Dispatchers.IO) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            ?: throw IllegalArgumentException("Could not open the picture.")
        try {
            OcrLayout.build(listOf(recognize(bitmap, pageNumber = 1)))
        } finally {
            bitmap.recycle()
        }
    }

    private fun readImage(uri: Uri): List<DocumentNode> {
        val bitmap = appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream)
        } ?: throw IllegalArgumentException("Could not open the picture.")
        return try {
            OcrLayout.build(listOf(recognize(bitmap, pageNumber = 1)))
        } finally {
            bitmap.recycle()
        }
    }

    private fun readPdf(uri: Uri): List<DocumentNode> {
        val descriptor = appContext.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("Could not open the scanned PDF.")
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount == 0) return emptyList()
                val pages = buildList {
                    for (index in 0 until renderer.pageCount) {
                        renderer.openPage(index).use { page ->
                            val bitmap = render(page)
                            try {
                                add(recognize(bitmap, pageNumber = index + 1))
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                }
                return OcrLayout.build(pages)
            }
        }
    }

    private fun render(page: PdfRenderer.Page): Bitmap {
        val longest = max(page.width, page.height).coerceAtLeast(1)
        val scale = (MAX_EDGE / longest.toFloat()).coerceAtMost(2f)
        val width = (page.width * scale).roundToInt().coerceAtLeast(1)
        val height = (page.height * scale).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
    }

    private fun recognize(bitmap: Bitmap, pageNumber: Int): OcrLayout.Page {
        val vision = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)))
        val blocks = vision.textBlocks.map { block ->
            OcrLayout.Block(
                lines = block.lines.map { line ->
                    val words = line.elements.mapNotNull { element ->
                        val box = element.boundingBox ?: return@mapNotNull null
                        OcrLayout.Word(element.text, box.left, box.top, box.right, box.bottom)
                    }
                    if (words.isNotEmpty()) {
                        OcrLayout.Line(words)
                    } else {
                        val box = line.boundingBox
                        OcrLayout.Line(
                            listOf(
                                OcrLayout.Word(
                                    text = line.text,
                                    left = box?.left ?: 0,
                                    top = box?.top ?: 0,
                                    right = box?.right ?: 0,
                                    bottom = box?.bottom ?: 0
                                )
                            )
                        )
                    }
                }
            )
        }
        return OcrLayout.Page(
            pageNumber = pageNumber,
            blocks = blocks,
            imageJpeg = jpeg(bitmap)
        )
    }

    private fun jpeg(bitmap: Bitmap): ByteArray {
        val longest = max(bitmap.width, bitmap.height).coerceAtLeast(1)
        val scale = PREVIEW_EDGE / longest.toFloat()
        val preview = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        return ByteArrayOutputStream().use { stream ->
            preview.compress(Bitmap.CompressFormat.JPEG, 55, stream)
            stream.toByteArray()
        }.also {
            if (preview !== bitmap) preview.recycle()
        }
    }

    fun close() {
        recognizer.close()
    }

    private companion object {
        const val MAX_EDGE = 1600f
        const val PREVIEW_EDGE = 900f
    }
}
