package com.core.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.core.app.data.DocumentHistoryRepository
import com.core.app.data.DocumentRecord
import com.core.app.ui.navigation.AppNavigationShell
import com.core.app.ui.theme.CORETheme
import com.core.model.DocumentMeta
import com.core.parser.api.DocumentParserRegistry
import com.core.parser.docx.DocxDocumentParser
import com.core.parser.pdf.PdfDocumentParser
import com.core.viewer.DocumentViewerViewModel
import kotlinx.coroutines.launch

/**
 * Main Activity orchestrating the CORE engine.
 * Assembles parser engines into the registry and wires the document picker.
 */
class MainActivity : ComponentActivity() {

    private val parserRegistry by lazy {
        DocumentParserRegistry(
            listOf(
                DocxDocumentParser(),
                PdfDocumentParser(applicationContext)
            )
        )
    }

    private val historyRepository by lazy {
        DocumentHistoryRepository(applicationContext)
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
                    uri?.let {
                        try {
                            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                            contentResolver.takePersistableUriPermission(it, takeFlags)
                        } catch (_: SecurityException) {}
                        loadDocumentFromUri(it)
                    }
                }

                AppNavigationShell(
                    viewModel = viewModel,
                    historyRepository = historyRepository,
                    onSelectDocumentClick = {
                        documentPickerLauncher.launch(
                            arrayOf(
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                "application/msword",
                                "application/pdf"
                            )
                        )
                    },
                    onLoadDemoDocxClick = {
                        loadDocumentFromAsset(
                            assetName = "sample_document.docx",
                            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        )
                    },
                    onLoadDemoPdfClick = {
                        loadDocumentFromAsset(
                            assetName = "sample_document.pdf",
                            mimeType = "application/pdf"
                        )
                    },
                    onOpenLibraryRecord = { record ->
                        if (record.isAsset) {
                            loadDocumentFromAsset(
                                assetName = record.assetName ?: "sample_document.docx",
                                mimeType = record.mimeType
                            )
                        } else {
                            try {
                                val uri = Uri.parse(record.id)
                                loadDocumentFromUri(uri)
                            } catch (_: Exception) {}
                        }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.let { uri ->
            loadDocumentFromUri(uri)
        }
    }

    private fun loadDocumentFromAsset(assetName: String, mimeType: String) {
        val meta = DocumentMeta(
            name = assetName,
            mimeType = mimeType
        )
        lifecycleScope.launch {
            historyRepository.recordDocument(
                id = "asset://$assetName",
                displayName = assetName,
                mimeType = mimeType,
                sizeBytes = 0L,
                isAsset = true,
                assetName = assetName
            )
        }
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

        lifecycleScope.launch {
            historyRepository.recordDocument(
                id = uri.toString(),
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                isAsset = false
            )
        }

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
            name.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
            else -> "application/octet-stream"
        }
    }
}
