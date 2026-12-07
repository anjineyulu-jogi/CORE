package com.core.app.ui.ocr

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.core.app.ocr.ScanTextReader
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import kotlinx.coroutines.launch

/**
 * Picks a scanned picture or PDF and opens the extracted text in the existing reader.
 */
@Composable
fun OcrScreen(
    onDocumentReady: (DocumentMeta, List<DocumentNode>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("Choose a scanned picture or a scanned PDF.") }
    var busy by remember { mutableStateOf(false) }
    val reader = remember { ScanTextReader(context) }

    fun start(uri: Uri, label: String) {
        if (busy) return
        busy = true
        status = "Reading $label"
        scope.launch {
            try {
                val nodes = reader.read(uri, label)
                if (nodes.none { it !is DocumentNode.PageBreak && it !is DocumentNode.Image }) {
                    status = "No printed text was found. Try a clearer scan."
                } else {
                    val safeName = label.substringBeforeLast('.').ifBlank { "Scan" }
                    onDocumentReady(
                        DocumentMeta(
                            name = safeName,
                            mimeType = "application/x-core-ocr",
                            sizeBytes = 0L,
                            documentId = uri.toString()
                        ),
                        nodes
                    )
                    status = "Opened in the reader."
                }
            } catch (error: Throwable) {
                status = scanErrorMessage(error)
            } finally {
                busy = false
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) start(uri, queryName(context, uri) ?: "scan.jpg")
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
            val pickedName = queryName(context, uri) ?: "scan.pdf"
            val label = if (pickedName.endsWith(".pdf", ignoreCase = true)) pickedName else "$pickedName.pdf"
            start(uri, label)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Scan reader",
            style = MaterialTheme.typography.headlineSmall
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
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Choose a picture")
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Choose a scanned PDF")
        }
        Spacer(Modifier.height(24.dp))
        if (busy) {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
        }
        Text(text = status, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun scanErrorMessage(error: Throwable): String {
    val message = error.message?.trim().orEmpty()
    return if (message.startsWith("Could not open")) message else "The scan could not be read."
}

private fun queryName(context: android.content.Context, uri: Uri): String? {
    val cursor = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
    cursor?.use {
        if (it.moveToFirst()) {
            val index = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (index >= 0) return it.getString(index)
        }
    }
    return null
}
