package com.core.app.ui.ocr

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.core.app.ocr.ScanTextReader
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Picks a scanned picture or PDF and opens the extracted text in the existing reader.
 */
@Composable
fun OcrScreen(
    onDocumentReady: (DocumentMeta, List<DocumentNode>) -> Unit,
    onSaveToLibrary: ((DocumentMeta, List<DocumentNode>) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Choose a scanned picture or a scanned PDF.") }
    var busy by remember { mutableStateOf(false) }
    val reader = remember { ScanTextReader(context) }

    DisposableEffect(reader) {
        onDispose {
            reader.close()
        }
    }

    fun start(uri: Uri, fallbackName: String, ensurePdfExtension: Boolean = false) {
        if (busy) return
        busy = true
        status = "Preparing scan..."
        scope.launch {
            try {
                val (queriedName, queriedSize) = withContext(Dispatchers.IO) {
                    queryFileDetails(context, uri)
                }
                val rawLabel = queriedName?.takeIf { it.isNotBlank() } ?: fallbackName
                val label = if (ensurePdfExtension && !rawLabel.endsWith(".pdf", ignoreCase = true)) {
                    "$rawLabel.pdf"
                } else {
                    rawLabel
                }
                status = "Reading $label"
                val nodes = reader.read(uri, label)
                if (nodes.none { it !is DocumentNode.PageBreak && it !is DocumentNode.Image }) {
                    status = "No printed text was found. Try a clearer scan."
                } else {
                    val safeName = label.substringBeforeLast('.').ifBlank { "Scan" }
                    val meta = DocumentMeta(
                        name = safeName,
                        mimeType = "application/x-core-ocr",
                        sizeBytes = queriedSize.coerceAtLeast(0L),
                        documentId = uri.toString()
                    )
                    onSaveToLibrary?.invoke(meta, nodes)
                    onDocumentReady(meta, nodes)
                    status = "Opened in the reader."
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Throwable) {
                status = scanErrorMessage(error)
            } finally {
                busy = false
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) start(uri, fallbackName = "scan.jpg")
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            start(uri, fallbackName = "scan.pdf", ensurePdfExtension = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Scan reader",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "Choose a picture or a scanned PDF and read the printed text on this phone.",
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = { imagePicker.launch("image/*") },
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Text("Choose a picture")
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Text("Choose a scanned PDF")
        }
        Spacer(Modifier.height(24.dp))
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.clearAndSetSemantics {})
            Spacer(Modifier.height(12.dp))
        }
        Text(
            text = status,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
            }
        )
    }
}

private fun scanErrorMessage(error: Throwable): String {
    val message = error.message?.trim().orEmpty()
    return if (message.startsWith("Could not open")) message else "The scan could not be read."
}

private fun queryFileDetails(context: android.content.Context, uri: Uri): Pair<String?, Long> {
    var name: String? = null
    var size = 0L
    val projection = arrayOf(
        android.provider.OpenableColumns.DISPLAY_NAME,
        android.provider.OpenableColumns.SIZE
    )
    runCatching {
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    name = cursor.getString(nameIndex)
                }
                val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    size = cursor.getLong(sizeIndex)
                }
            }
        }
    }
    return name to size
}
