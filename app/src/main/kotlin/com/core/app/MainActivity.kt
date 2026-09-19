package com.core.app

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.core.app.ui.theme.CORETheme
import com.core.model.DocumentMeta
import com.core.parser.api.DocumentParserRegistry
import com.core.parser.docx.DocxDocumentParser
import com.core.viewer.DocumentViewerViewModel
import com.core.app.ui.navigation.AppNavigationShell

/**
 * Main Activity orchestrating the CORE engine.
 * Assembles parser engines into the registry and wires the document picker.
 */
class MainActivity : ComponentActivity() {

    private val parserRegistry by lazy {
        DocumentParserRegistry(
            listOf(
                DocxDocumentParser()
            )
        )
    }

    private val viewModel: DocumentViewerViewModel by viewModels {
        DocumentViewerViewModel.Factory(parserRegistry)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Handle document if opened via external intent (e.g. file manager)
        intent?.data?.let { uri ->
            loadDocumentFromUri(uri)
        }

        setContent {
            CORETheme {
                val documentPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri: Uri? ->
                    uri?.let { loadDocumentFromUri(it) }
                }

                AppNavigationShell(
                    viewModel = viewModel,
                    onSelectDocumentClick = {
                        documentPickerLauncher.launch(
                            arrayOf(
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                "application/msword"
                            )
                        )
                    },
                    onLoadDemoDocxClick = {
                        loadDocumentFromAsset(
                            assetName = "sample_document.docx",
                            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        )
                    }
                )
            }
        }
    }

    private fun loadDocumentFromAsset(assetName: String, mimeType: String) {
        val meta = DocumentMeta(
            name = assetName,
            mimeType = mimeType
        )
        viewModel.loadDocument(meta) {
            assets.open(assetName)
        }
    }

    private fun loadDocumentFromUri(uri: Uri) {
        val (displayName, sizeBytes) = queryFileDetails(uri)
        val mimeType = contentResolver.getType(uri)
            ?: inferMimeTypeFromName(displayName)

        val meta = DocumentMeta(
            name = displayName,
            mimeType = mimeType,
            sizeBytes = sizeBytes
        )

        viewModel.loadDocument(meta) {
            contentResolver.openInputStream(uri)
        }
    }

    private fun queryFileDetails(uri: Uri): Pair<String, Long> {
        var name = "Document"
        var size = 0L

        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIndex != -1 && !cursor.isNull(nameIndex)) {
                    name = cursor.getString(nameIndex)
                }
                if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                    size = cursor.getLong(sizeIndex)
                }
            }
        }
        return Pair(name, size)
    }

    private fun inferMimeTypeFromName(name: String): String {
        return when {
            name.endsWith(".docx", ignoreCase = true) ->
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            name.endsWith(".doc", ignoreCase = true) -> "application/msword"
            else -> "application/octet-stream"
        }
    }
}
