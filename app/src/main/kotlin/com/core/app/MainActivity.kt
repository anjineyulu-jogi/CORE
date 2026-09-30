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
import com.core.app.data.BookmarkRepository
import com.core.app.data.DocumentHistoryRepository
import com.core.app.data.DocumentRecord
import com.core.app.data.UserPreferencesRepository
import com.core.app.ui.navigation.AppNavigationShell
import com.core.app.ui.theme.CORETheme
import com.core.model.DocumentMeta
import com.core.parser.api.DocumentParserRegistry
import com.core.parser.docx.DocxDocumentParser
import com.core.parser.pdf.PdfDocumentParser
import com.core.parser.text.TxtDocumentParser
import com.core.parser.text.HtmlDocumentParser
import com.core.app.update.InAppUpdateManager
import com.core.viewer.DocumentViewerViewModel
import com.core.viewer.tts.AndroidTtsController
import com.core.viewer.tts.CompositeTtsController
import com.core.viewer.tts.SherpaNeuralTtsController
import com.core.viewer.tts.TtsModelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Main Activity orchestrating the CORE engine.
 * Assembles parser engines into the registry, initializes TTS and persistence, and wires the document picker.
 */
class MainActivity : ComponentActivity() {

    private val parserRegistry by lazy {
        DocumentParserRegistry(
            listOf(
                DocxDocumentParser(),
                PdfDocumentParser(applicationContext),
                TxtDocumentParser(),
                HtmlDocumentParser()
            )
        )
    }

    private val historyRepository by lazy {
        DocumentHistoryRepository(applicationContext)
    }

    private val bookmarkRepository by lazy {
        BookmarkRepository(applicationContext)
    }

    private val preferencesRepository by lazy {
        UserPreferencesRepository(applicationContext)
    }

    val modelManager by lazy {
        TtsModelManager(applicationContext, lifecycleScope)
    }

    private val ttsController by lazy {
        val system = AndroidTtsController(applicationContext, lifecycleScope)
        val neural = SherpaNeuralTtsController(applicationContext, lifecycleScope, modelManager)
        CompositeTtsController(applicationContext, lifecycleScope, modelManager, system, neural)
    }

    private val inAppUpdateManager by lazy {
        InAppUpdateManager(applicationContext)
    }

    private val viewModel: DocumentViewerViewModel by viewModels {
        DocumentViewerViewModel.Factory(parserRegistry)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        viewModel.attachTtsController(ttsController)
        inAppUpdateManager.checkForUpdates()

        lifecycleScope.launch {
            preferencesRepository.preferences.collect { prefs ->
                ttsController.setEngine(prefs.ttsEngine)
                ttsController.setRate(prefs.ttsRate)
                ttsController.setPitch(prefs.ttsPitch)
                if (prefs.ttsVoiceName.isNotBlank()) {
                    ttsController.setVoice(prefs.ttsVoiceName)
                }
                ttsController.configureStructureAnnouncements(
                    announceHeadings = prefs.ttsAnnounceHeadings,
                    announcePageBreaks = prefs.ttsAnnouncePageBreaks,
                    tableMode = prefs.tableLinearizationMode
                )
            }
        }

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
                    preferencesRepository = preferencesRepository,
                    bookmarkRepository = bookmarkRepository,
                    inAppUpdateManager = inAppUpdateManager,
                    modelManager = modelManager,
                    onSelectDocumentClick = {
                        documentPickerLauncher.launch(
                            arrayOf(
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                "application/msword",
                                "application/pdf",
                                "text/plain",
                                "text/html",
                                "text/csv",
                                "text/tab-separated-values"
                            )
                        )
                    },
                    onOpenLibraryRecord = { record ->
                        viewModel.setLoading(record.displayName)
                        if (record.isAsset) {
                            val assetName = record.assetName ?: record.displayName
                            loadDocumentFromAsset(
                                assetName = assetName,
                                mimeType = record.mimeType
                            )
                        } else {
                            val localFile = resolveLocalFile(record)
                            if (localFile != null && localFile.exists()) {
                                loadDocumentFromFile(localFile, record.displayName, record.mimeType, originalId = record.id)
                            } else {
                                try {
                                    val uri = Uri.parse(record.id)
                                    loadDocumentFromUri(uri, originalId = record.id)
                                } catch (e: SecurityException) {
                                    viewModel.setError("File permission expired for '${record.displayName}'. Please tap 'Open Document' to re-select it.", e)
                                } catch (e: Exception) {
                                    viewModel.setError("Could not open ${record.displayName}: ${e.localizedMessage}", e)
                                }
                            }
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

    private fun loadDocumentFromFile(file: File, displayName: String, fallbackMimeType: String, originalId: String? = null) {
        val resolvedMimeType = sniffMimeType(file, displayName, fallbackMimeType)
        val meta = DocumentMeta(
            name = displayName,
            mimeType = resolvedMimeType,
            sizeBytes = file.length()
        )
        lifecycleScope.launch {
            historyRepository.recordDocument(
                id = originalId ?: file.absolutePath,
                displayName = displayName,
                mimeType = resolvedMimeType,
                sizeBytes = file.length(),
                isAsset = false,
                localFilePath = file.absolutePath
            )
        }
        viewModel.loadDocument(meta) {
            FileInputStream(file)
        }
    }

    private fun loadDocumentFromAsset(assetName: String, mimeType: String) {
        val safeMime = if (mimeType.isNotBlank() && mimeType != "application/octet-stream") {
            mimeType
        } else if (assetName.endsWith(".pdf", ignoreCase = true)) {
            "application/pdf"
        } else {
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        }
        val meta = DocumentMeta(
            name = assetName,
            mimeType = safeMime
        )
        lifecycleScope.launch {
            historyRepository.recordDocument(
                id = "asset://$assetName",
                displayName = assetName,
                mimeType = safeMime,
                sizeBytes = 0L,
                isAsset = true,
                assetName = assetName
            )
        }
        viewModel.loadDocument(meta) {
            assets.open(assetName)
        }
    }

    private fun loadDocumentFromUri(uri: Uri, originalId: String? = null) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}

        val (displayName, sizeBytes) = queryFileDetails(uri)
        var initialMime = try { contentResolver.getType(uri) } catch (_: Exception) { null }
        if (initialMime.isNullOrBlank() || initialMime == "application/octet-stream") {
            initialMime = inferMimeTypeFromName(displayName)
        }

        viewModel.setLoading(displayName)

        lifecycleScope.launch {
            try {
                val localFile = withContext(Dispatchers.IO) {
                    copyUriToInternalStorage(uri, displayName)
                }
                val finalMime = sniffMimeType(localFile, displayName, initialMime)
                val finalMeta = DocumentMeta(
                    name = displayName,
                    mimeType = finalMime,
                    sizeBytes = localFile.length()
                )
                historyRepository.recordDocument(
                    id = originalId ?: uri.toString(),
                    displayName = displayName,
                    mimeType = finalMime,
                    sizeBytes = localFile.length(),
                    isAsset = false,
                    localFilePath = localFile.absolutePath
                )
                viewModel.loadDocument(finalMeta) {
                    FileInputStream(localFile)
                }
            } catch (e: SecurityException) {
                viewModel.setError("System file access permission has expired for '$displayName'. Please tap 'Open Document' to re-select it.", e)
            } catch (e: Exception) {
                // If local sandbox copying fails, attempt direct streaming as fallback
                try {
                    val fallbackMeta = DocumentMeta(
                        name = displayName,
                        mimeType = initialMime,
                        sizeBytes = sizeBytes
                    )
                    historyRepository.recordDocument(
                        id = originalId ?: uri.toString(),
                        displayName = displayName,
                        mimeType = initialMime,
                        sizeBytes = sizeBytes,
                        isAsset = false
                    )
                    viewModel.loadDocument(fallbackMeta) {
                        contentResolver.openInputStream(uri)
                    }
                } catch (err: SecurityException) {
                    viewModel.setError("System file access permission has expired for '$displayName'. Please tap 'Open Document' to re-select it.", err)
                } catch (err: Exception) {
                    viewModel.setError("Could not load $displayName: ${err.localizedMessage}", err)
                }
            }
        }
    }

    private fun getSandboxFileFor(displayName: String): File {
        val dir = File(filesDir, "library_docs").apply { mkdirs() }
        val ext = if (displayName.contains(".")) ".${displayName.substringAfterLast('.')}" else ""
        val safeBase = displayName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9_-]"), "_").take(30)
        val hash = Integer.toHexString(displayName.hashCode())
        return File(dir, "doc_${safeBase}_${hash}${ext}")
    }

    private fun resolveLocalFile(record: DocumentRecord): File? {
        // 1. Direct local file path
        record.localFilePath?.let { path ->
            val file = File(path)
            if (file.exists() && file.length() > 0) return file
        }

        // 2. Deterministic sandbox path based on displayName
        val sandbox = getSandboxFileFor(record.displayName)
        if (sandbox.exists() && sandbox.length() > 0) return sandbox

        // 3. Scan library_docs directory for existing files matching safeBase
        val dir = File(filesDir, "library_docs")
        if (dir.exists() && dir.isDirectory) {
            val safeBase = record.displayName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9_-]"), "_").take(30)
            val matches = dir.listFiles()?.filter { it.isFile && it.length() > 0 }
            val matched = matches?.firstOrNull { it.name.contains(safeBase) }
            if (matched != null) return matched
        }
        return null
    }

    private fun copyUriToInternalStorage(uri: Uri, displayName: String): File {
        val targetFile = getSandboxFileFor(displayName)

        contentResolver.openInputStream(uri)?.use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: throw IOException("Cannot open input stream for $uri")

        return targetFile
    }

    private fun sniffMimeType(file: File, name: String, fallback: String): String {
        if (file.exists() && file.length() >= 4) {
            try {
                file.inputStream().use { stream ->
                    val header = ByteArray(8)
                    val read = stream.read(header)
                    if (read >= 4) {
                        if (header[0] == 0x25.toByte() && header[1] == 0x50.toByte() && header[2] == 0x44.toByte() && header[3] == 0x46.toByte()) {
                            return "application/pdf"
                        }
                        if (header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() && header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) {
                            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        }
                        if (header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte() && header[2] == 0x11.toByte() && header[3] == 0xE0.toByte()) {
                            return "application/msword"
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        val inferred = inferMimeTypeFromName(name)
        return if (inferred != "application/octet-stream") {
            inferred
        } else if (fallback.isNotBlank() && fallback != "application/octet-stream") {
            fallback
        } else {
            "application/octet-stream"
        }
    }

    private fun queryFileDetails(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "Document"
        var size = 0L

        try {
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
        } catch (_: Exception) {}

        return Pair(name, size)
    }

    private fun inferMimeTypeFromName(name: String): String {
        return when {
            name.endsWith(".docx", ignoreCase = true) ->
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            name.endsWith(".doc", ignoreCase = true) -> "application/msword"
            name.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
            name.endsWith(".txt", ignoreCase = true) || name.endsWith(".log", ignoreCase = true) -> "text/plain"
            name.endsWith(".html", ignoreCase = true) || name.endsWith(".htm", ignoreCase = true) || name.endsWith(".xhtml", ignoreCase = true) -> "text/html"
            name.endsWith(".csv", ignoreCase = true) -> "text/csv"
            name.endsWith(".tsv", ignoreCase = true) -> "text/tab-separated-values"
            else -> "application/octet-stream"
        }
    }

    override fun onResume() {
        super.onResume()
        inAppUpdateManager.onResume(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        inAppUpdateManager.onDestroy()
    }
}
