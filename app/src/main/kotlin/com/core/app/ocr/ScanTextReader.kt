package com.core.app.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import com.core.model.DocumentNode
import com.core.viewer.ocr.OcrLayout
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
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

    suspend fun readFile(file: File): List<DocumentNode> = withContext(Dispatchers.IO) {
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_IMAGE_DIMENSION)

        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
            ?: throw IllegalArgumentException("Could not open the picture.")
        val bitmap = rotateAndFlipBitmap(decoded, orientation)
        try {
            OcrLayout.build(listOf(recognize(bitmap, pageNumber = 1)))
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun readImage(uri: Uri): List<DocumentNode> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val opened = appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
            true
        } ?: false
        if (!opened) {
            throw IllegalArgumentException("Could not open the picture.")
        }

        val orientation = runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_IMAGE_DIMENSION)
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = appContext.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IllegalArgumentException("Could not open the picture.")

        val bitmap = rotateAndFlipBitmap(decoded, orientation)
        return try {
            OcrLayout.build(listOf(recognize(bitmap, pageNumber = 1)))
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun readPdf(uri: Uri): List<DocumentNode> {
        val descriptor = appContext.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("Could not open the scanned PDF.")
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount == 0) return emptyList()
                val pages = buildList {
                    for (index in 0 until renderer.pageCount) {
                        currentCoroutineContext().ensureActive()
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

    private suspend fun recognize(bitmap: Bitmap, pageNumber: Int): OcrLayout.Page {
        val vision = recognizer.process(InputImage.fromBitmap(bitmap, 0)).awaitResult()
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
            imageUri = savePreviewJpegUri(bitmap, pageNumber)
        )
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        val directExecutor = Executor { runnable -> runnable.run() }
        addOnSuccessListener(directExecutor) { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener(directExecutor) { error ->
            if (cont.isActive) cont.resumeWithException(error)
        }
        addOnCanceledListener(directExecutor) {
            cont.cancel()
        }
    }

    private fun savePreviewJpegUri(bitmap: Bitmap, pageNumber: Int): String? {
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
        return try {
            val previewDir = File(appContext.cacheDir, PREVIEW_DIR_NAME).apply { mkdirs() }
            prunePreviewCache(previewDir)
            val previewFile = File(previewDir, "scan_p${pageNumber}_${System.nanoTime()}.jpg")
            FileOutputStream(previewFile).use { stream ->
                preview.compress(Bitmap.CompressFormat.JPEG, 65, stream)
            }
            Uri.fromFile(previewFile).toString()
        } catch (_: Throwable) {
            null
        } finally {
            if (preview !== bitmap) preview.recycle()
        }
    }

    private fun prunePreviewCache(previewDir: File) {
        val files = previewDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var totalBytes = files.sumOf { it.length() }
        var remainingCount = files.size
        for (file in files) {
            if (remainingCount <= MAX_PREVIEW_FILES && totalBytes <= MAX_PREVIEW_CACHE_BYTES) break
            val len = file.length()
            if (file.delete()) {
                totalBytes = (totalBytes - len).coerceAtLeast(0L)
                remainingCount--
            }
        }
    }

    fun close() {
        recognizer.close()
    }

    companion object {
        const val MAX_EDGE = 1600f
        const val PREVIEW_EDGE = 900f
        const val MAX_IMAGE_DIMENSION = 2048
        private const val PREVIEW_DIR_NAME = "ocr_previews"
        private const val MAX_PREVIEW_FILES = 40
        private const val MAX_PREVIEW_CACHE_BYTES = 16L * 1024L * 1024L

        internal fun calculateInSampleSize(
            width: Int,
            height: Int,
            maxDimension: Int = MAX_IMAGE_DIMENSION
        ): Int {
            if (width <= 0 || height <= 0 || maxDimension <= 0) return 1
            var sampleSize = 1
            while ((width / sampleSize) > maxDimension || (height / sampleSize) > maxDimension) {
                sampleSize *= 2
            }
            return sampleSize
        }

        internal fun rotateAndFlipBitmap(bitmap: Bitmap, orientation: Int): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
                else -> return bitmap
            }
            if (matrix.isIdentity) return bitmap
            val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (transformed !== bitmap) {
                bitmap.recycle()
            }
            return transformed
        }
    }
}
