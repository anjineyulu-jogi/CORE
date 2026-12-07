package com.core.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.core.app.data.BookmarkRepository
import com.core.app.data.DocumentHistoryRepository
import com.core.app.data.DocumentRecord
import com.core.app.data.UserPreferencesRepository
import com.core.app.ocr.ScanTextReader
import com.core.app.ui.navigation.AppNavigationShell
import com.core.app.ui.theme.CORETheme
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.parser.api.DocumentParserRegistry
import com.core.parser.docx.DocxDocumentParser
import com.core.parser.pdf.PdfDocumentParser
import com.core.parser.text.TxtDocumentParser
import com.core.parser.text.HtmlDocumentParser
import com.core.parser.spreadsheet.SpreadsheetDocumentParser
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
import java.io.InputStream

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
                SpreadsheetDocumentParser(),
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

    private var lastAttemptedUri: Uri? = null
    private var pendingPermissionAction: (() -> Unit)? = null
    private var intentHandledInOnCreate: Boolean = false
    private var lastHandledIntentKey: String? = null
    private var activeIntentLoadToken: Long = 0L

    private companion object {
        private const val KEY_INTENT_HANDLED = "core_intent_handled"
        private const val KEY_LAST_HANDLED_INTENT = "core_last_handled_intent"
        private var lastResumeUpdateCheckElapsedMs: Long = 0L
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            Toast.makeText(this, "Storage access granted", Toast.LENGTH_SHORT).show()
            lastAttemptedUri?.let { uri ->
                loadDocumentFromUri(uri)
            }
            pendingPermissionAction?.invoke()
            pendingPermissionAction = null
        } else {
            Toast.makeText(this, "Storage access was not granted", Toast.LENGTH_LONG).show()
        }
    }

    fun hasStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return true
        }
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun requestStoragePermission(pendingUri: Uri? = null, onGranted: (() -> Unit)? = null) {
        if (pendingUri != null) {
            lastAttemptedUri = pendingUri
        }
        if (hasStoragePermission()) {
            pendingUri?.let { loadDocumentFromUri(it) }
            onGranted?.invoke()
            return
        }
        pendingPermissionAction = onGranted
        requestPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        viewModel.attachTtsController(ttsController)
        if (savedInstanceState == null) {
            inAppUpdateManager.checkForUpdates()
        }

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

        intentHandledInOnCreate = savedInstanceState?.getBoolean(KEY_INTENT_HANDLED, false) == true
        lastHandledIntentKey = savedInstanceState?.getString(KEY_LAST_HANDLED_INTENT)

        // Handle document only on fresh launch (never re-trigger on rotation recreation)
        if (IntentDispatchGuard.shouldHandleOnCreate(
                hasSavedInstanceState = savedInstanceState != null,
                alreadyHandledInSession = intentHandledInOnCreate
            )
        ) {
            if (handleIncomingIntent(intent)) {
                intentHandledInOnCreate = true
            }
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
                                "text/tab-separated-values",
                                "application/csv",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                "application/vnd.ms-excel"
                            )
                        )
                    },
                    onOpenLibraryRecord = { record, initialPageOverride ->
                        val targetInitialPage = (initialPageOverride ?: record.lastReadPage).coerceAtLeast(1)
                        viewModel.setLoading(record.displayName)
                        if (record.isAsset) {
                            val assetName = record.assetName ?: record.displayName
                            loadDocumentFromAsset(
                                assetName = assetName,
                                mimeType = record.mimeType,
                                initialPage = targetInitialPage
                            )
                        } else {
                            val localFile = resolveLocalFile(record)
                            if (localFile != null && localFile.exists()) {
                                loadDocumentFromFile(
                                    file = localFile,
                                    displayName = record.displayName,
                                    fallbackMimeType = record.mimeType,
                                    originalId = record.id,
                                    initialPage = targetInitialPage
                                )
                            } else {
                                try {
                                    val uri = Uri.parse(record.id)
                                    loadDocumentFromUri(
                                        uri = uri,
                                        originalId = record.id,
                                        initialPage = targetInitialPage
                                    )
                                } catch (e: SecurityException) {
                                    viewModel.setError("File permission expired for '${record.displayName}'. Please tap 'Open Document' to re-select it.", e)
                                } catch (e: Exception) {
                                    viewModel.setError("Could not open ${record.displayName}: ${e.localizedMessage}", e)
                                }
                            }
                        }
                    },
                    onLoadDemoDocxClick = {
                        loadDocumentFromAsset("sample_college_paper.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                    },
                    onLoadDemoPdfClick = {
                        loadDocumentFromAsset("sample_accessible_guide.pdf", "application/pdf")
                    },
                    onGrantStoragePermissionClick = {
                        requestStoragePermission(pendingUri = lastAttemptedUri)
                    }
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_INTENT_HANDLED, intentHandledInOnCreate)
        outState.putString(KEY_LAST_HANDLED_INTENT, lastHandledIntentKey)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleIncomingIntent(intent)) {
            intentHandledInOnCreate = true
        }
    }

    private fun handleIncomingIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val ocrPath = intent.getStringExtra("ocr_file")
        val assetName = intent.getStringExtra("asset") ?: intent.getStringExtra("EXTRA_LOAD_ASSET")
        val uri = extractUriFromIntent(intent)
        val intentKey = IntentDispatchGuard.intentKey(
            ocrPath = ocrPath,
            assetName = assetName,
            uriString = uri?.toString()
        )
        if (!ocrPath.isNullOrBlank()) {
            val file = java.io.File(ocrPath)
            if (file.exists() && isInsideAppStorage(file)) {
                lastHandledIntentKey = intentKey
                loadOcrPicture(file)
                return true
            }
        }
        if (!assetName.isNullOrBlank()) {
            lastHandledIntentKey = intentKey
            loadDocumentFromAsset(assetName, "")
            return true
        }
        if (uri != null) {
            lastHandledIntentKey = intentKey
            loadDocumentFromUri(uri)
            return true
        }
        return false
    }

    private fun extractUriFromIntent(intent: Intent?): Uri? {
        if (intent == null) return null

        // 1. Direct intent data
        intent.data?.let { return it }

        // 2. ClipData (common for file managers and Android shares)
        intent.clipData?.let { clipData ->
            if (clipData.itemCount > 0) {
                clipData.getItemAt(0)?.uri?.let { return it }
            }
        }

        // 3. EXTRA_STREAM (ACTION_SEND)
        @Suppress("DEPRECATION")
        val streamUri = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
        if (streamUri != null) return streamUri

        return null
    }

    private fun isInsideAppStorage(file: File): Boolean {
        val canonical = try {
            file.canonicalFile
        } catch (_: Exception) {
            return false
        }
        val roots = listOf(filesDir, cacheDir).mapNotNull { dir ->
            try {
                dir.canonicalFile
            } catch (_: Exception) {
                null
            }
        }
        return roots.any { root -> canonical.path == root.path || canonical.path.startsWith(root.path + File.separator) }
    }

    private fun openInputStreamForUri(uri: Uri): InputStream? {
        // Direct file reads are limited to this app's private storage.
        if (uri.scheme == "file" || uri.scheme == null) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (f.exists() && isInsideAppStorage(f)) {
                    try {
                        return FileInputStream(f)
                    } catch (_: Exception) {}
                }
            }
        }

        // 2. Open via ContentResolver
        try {
            val stream = contentResolver.openInputStream(uri)
            if (stream != null) return stream
        } catch (_: Exception) {}

        // 3. Fallback: try openFileDescriptor (works for some content providers where openInputStream fails)
        try {
            val pfd = contentResolver.openFileDescriptor(uri, "r")
            if (pfd != null) {
                return FileInputStream(pfd.fileDescriptor)
            }
        } catch (_: Exception) {}

        uri.path?.let { p ->
            val f = File(p)
            if (f.exists() && isInsideAppStorage(f)) {
                try {
                    return FileInputStream(f)
                } catch (_: Exception) {}
            }
        }

        return null
    }

    private fun loadOcrPicture(file: File) {
        lifecycleScope.launch {
            val reader = ScanTextReader(this@MainActivity)
            try {
                val nodes = reader.readFile(file)
                Log.i("CORE_OCR", summarizeOcr(nodes))
                viewModel.openPreparedDocument(
                    DocumentMeta(
                        name = file.nameWithoutExtension.ifBlank { "Scan" },
                        mimeType = "application/x-core-ocr",
                        sizeBytes = file.length(),
                        documentId = file.absolutePath
                    ),
                    nodes
                )
            } catch (error: Throwable) {
                Log.e("CORE_OCR", "scan failed", error)
                viewModel.setError(error.message ?: "The scan could not be read.", error)
            } finally {
                reader.close()
            }
        }
    }

    private fun summarizeOcr(nodes: List<DocumentNode>): String = nodes.joinToString(" | ") { node ->
        when (node) {
            is DocumentNode.Heading -> "H${node.level}:${node.text}"
            is DocumentNode.Paragraph -> "P:${node.text}"
            is DocumentNode.Link -> "L:${node.url}"
            is DocumentNode.ListItem -> "LI:${node.text}"
            is DocumentNode.Table -> "T:${node.rows.size}x${node.rows.maxOf { it.cells.size }}"
            is DocumentNode.Image -> "IMG:${node.contentDescription}"
            is DocumentNode.PageBreak -> "PAGE:${node.pageNumber}"
        }
    }

    private fun loadDocumentFromFile(
        file: File,
        displayName: String,
        fallbackMimeType: String,
        originalId: String? = null,
        initialPage: Int = 1
    ) {
        val loadToken = ++activeIntentLoadToken
        val docId = originalId ?: file.absolutePath
        viewModel.setLoading(displayName)
        lifecycleScope.launch {
            val resolvedMimeType = withContext(Dispatchers.IO) {
                sniffMimeType(file, displayName, fallbackMimeType)
            }
            if (loadToken != activeIntentLoadToken) return@launch
            val meta = DocumentMeta(
                name = displayName,
                mimeType = resolvedMimeType,
                sizeBytes = file.length(),
                documentId = docId
            )
            historyRepository.recordDocument(
                id = docId,
                displayName = displayName,
                mimeType = resolvedMimeType,
                sizeBytes = file.length(),
                isAsset = false,
                localFilePath = file.absolutePath
            )
            if (loadToken != activeIntentLoadToken) return@launch
            viewModel.loadDocumentFromFile(
                meta = meta,
                file = file,
                initialPage = initialPage,
                mediaCacheDir = File(cacheDir, "doc_media")
            )
        }
    }

    private fun loadDocumentFromAsset(
        assetName: String,
        mimeType: String,
        initialPage: Int = 1
    ) {
        val loadToken = ++activeIntentLoadToken
        val initialMime = resolveMimeType(assetName, mimeType)
        viewModel.setLoading(assetName)
        lifecycleScope.launch {
            try {
                // Verify asset exists before caching
                withContext(Dispatchers.IO) {
                    assets.open(assetName).close()
                }
            } catch (e: Exception) {
                if (loadToken == activeIntentLoadToken) {
                    viewModel.setError("Sample document '$assetName' is not found in app resources.", e)
                }
                return@launch
            }

            val cachedFile = withContext(Dispatchers.IO) {
                runCatching { copyAssetToCacheFile(assetName) }.getOrNull()
            }
            if (loadToken != activeIntentLoadToken) return@launch

            if (cachedFile != null && cachedFile.exists() && cachedFile.length() > 0L) {
                val finalMime = withContext(Dispatchers.IO) {
                    sniffMimeType(cachedFile, assetName, initialMime)
                }
                if (loadToken != activeIntentLoadToken) return@launch
                val meta = DocumentMeta(
                    name = assetName,
                    mimeType = finalMime,
                    sizeBytes = cachedFile.length(),
                    documentId = "asset://$assetName"
                )
                historyRepository.recordDocument(
                    id = "asset://$assetName",
                    displayName = assetName,
                    mimeType = finalMime,
                    sizeBytes = cachedFile.length(),
                    isAsset = true,
                    assetName = assetName
                )
                if (loadToken != activeIntentLoadToken) return@launch
                viewModel.loadDocumentFromFile(
                    meta = meta,
                    file = cachedFile,
                    initialPage = initialPage,
                    mediaCacheDir = File(cacheDir, "doc_media")
                )
            } else {
                val meta = DocumentMeta(
                    name = assetName,
                    mimeType = initialMime,
                    documentId = "asset://$assetName"
                )
                historyRepository.recordDocument(
                    id = "asset://$assetName",
                    displayName = assetName,
                    mimeType = initialMime,
                    sizeBytes = 0L,
                    isAsset = true,
                    assetName = assetName
                )
                if (loadToken != activeIntentLoadToken) return@launch
                viewModel.loadDocument(meta) {
                    assets.open(assetName)
                }
            }
        }
    }

    private fun copyAssetToCacheFile(assetName: String): File {
        val assetCacheDir = File(cacheDir, "asset_docs").apply { mkdirs() }
        val ext = if (assetName.contains('.')) ".${assetName.substringAfterLast('.')}" else ""
        val base = assetName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9_-]"), "_").take(40)
        val hash = Integer.toHexString(assetName.hashCode())
        val target = File(assetCacheDir, "asset_${base}_${hash}$ext")
        if (target.exists() && target.length() > 0L) {
            return target
        }
        val tmp = File(assetCacheDir, "asset_${base}_${hash}$ext.tmp")
        assets.open(assetName).use { input ->
            tmp.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        if (target.exists()) {
            target.delete()
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        return target
    }

    private fun loadDocumentFromUri(
        uri: Uri,
        originalId: String? = null,
        initialPage: Int = 1
    ) {
        val loadToken = ++activeIntentLoadToken
        lastAttemptedUri = uri
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}

        val (displayName, sizeBytes) = queryFileDetails(uri)
        val rawMime = try { contentResolver.getType(uri) } catch (_: Exception) { null }
        val initialMime = resolveMimeType(displayName, rawMime.orEmpty())

        viewModel.setLoading(displayName)

        lifecycleScope.launch {
            try {
                val localFile = withContext(Dispatchers.IO) {
                    copyUriToInternalStorage(uri, displayName)
                }
                if (loadToken != activeIntentLoadToken) return@launch
                val finalMime = withContext(Dispatchers.IO) {
                    sniffMimeType(localFile, displayName, initialMime)
                }
                if (loadToken != activeIntentLoadToken) return@launch
                val docId = originalId ?: uri.toString()
                val finalMeta = DocumentMeta(
                    name = displayName,
                    mimeType = finalMime,
                    sizeBytes = localFile.length(),
                    documentId = docId
                )
                historyRepository.recordDocument(
                    id = docId,
                    displayName = displayName,
                    mimeType = finalMime,
                    sizeBytes = localFile.length(),
                    isAsset = false,
                    localFilePath = localFile.absolutePath
                )
                if (loadToken != activeIntentLoadToken) return@launch
                viewModel.loadDocumentFromFile(
                    meta = finalMeta,
                    file = localFile,
                    initialPage = initialPage,
                    mediaCacheDir = File(cacheDir, "doc_media")
                )
            } catch (e: Exception) {
                if (loadToken != activeIntentLoadToken) return@launch
                // If local sandbox copying fails, attempt direct streaming as fallback
                try {
                    val canOpen = withContext(Dispatchers.IO) {
                        openInputStreamForUri(uri)?.use { true } ?: false
                    }
                    if (loadToken != activeIntentLoadToken) return@launch
                    if (canOpen) {
                        val fallbackMeta = DocumentMeta(
                            name = displayName,
                            mimeType = initialMime,
                            sizeBytes = sizeBytes,
                            documentId = originalId ?: uri.toString()
                        )
                        viewModel.loadDocument(fallbackMeta) {
                            openInputStreamForUri(uri)
                        }
                    } else {
                        val message = if (!hasStoragePermission()) {
                            "Could not access '$displayName'. Allow storage access, or open the document again so CORE can copy it into the app."
                        } else {
                            "Could not access '$displayName'. The file may have been moved, deleted, or requires permission."
                        }
                        viewModel.setError(message, e)
                    }
                } catch (err: Exception) {
                    if (loadToken == activeIntentLoadToken) {
                        viewModel.setError("Could not load $displayName: ${err.localizedMessage ?: err.javaClass.simpleName}", err)
                    }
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

        // 3. Direct file or file:// URI check
        if (record.id.startsWith("file://")) {
            val file = File(Uri.parse(record.id).path ?: "")
            if (file.exists() && file.length() > 0) return file
        } else if (File(record.id).exists() && File(record.id).length() > 0) {
            return File(record.id)
        }

        // 4. Scan library_docs directory for existing files matching safeBase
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

        val stream = openInputStreamForUri(uri)
            ?: throw IOException("Cannot open input stream for $uri")

        stream.use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        if (!targetFile.exists() || targetFile.length() == 0L) {
            targetFile.delete()
            throw IOException("Copied document is empty for $displayName")
        }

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
                            // Deep inspection of zip entries first before trusting metadata hints
                            try {
                                java.util.zip.ZipFile(file).use { zip ->
                                    if (zip.getEntry("xl/workbook.xml") != null) {
                                        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                                    }
                                    if (zip.getEntry("word/document.xml") != null) {
                                        return "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                    }
                                }
                            } catch (_: Exception) {}
                            if (name.endsWith(".xlsx", ignoreCase = true) ||
                                name.endsWith(".xlsm", ignoreCase = true) ||
                                fallback.contains("sheet", ignoreCase = true) ||
                                fallback.contains("excel", ignoreCase = true)
                            ) {
                                return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                            }
                            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        }
                        if (header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte() && header[2] == 0x11.toByte() && header[3] == 0xE0.toByte()) {
                            if (name.endsWith(".xls", ignoreCase = true) ||
                                fallback.contains("excel", ignoreCase = true) ||
                                fallback.contains("sheet", ignoreCase = true)
                            ) {
                                return "application/vnd.ms-excel"
                            }
                            return "application/msword"
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return resolveMimeType(name = name, fallback = fallback)
    }

    private fun resolveMimeType(name: String, fallback: String): String {
        val baseFallback = fallback.substringBefore(';').trim()
        val inferred = inferMimeTypeFromName(name)
        val isWeakFallback = baseFallback.isBlank() ||
            baseFallback.equals("application/octet-stream", ignoreCase = true) ||
            baseFallback.equals("binary/octet-stream", ignoreCase = true) ||
            baseFallback.equals("text/plain", ignoreCase = true) ||
            baseFallback.equals("application/zip", ignoreCase = true) ||
            baseFallback.equals("application/x-zip-compressed", ignoreCase = true) ||
            baseFallback.equals("text/comma-separated-values", ignoreCase = true)

        return if (isWeakFallback) {
            if (inferred != "application/octet-stream") {
                inferred
            } else {
                baseFallback.ifBlank { "application/octet-stream" }
            }
        } else {
            baseFallback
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

        if (name.contains("/")) {
            name = name.substringAfterLast("/")
        }
        if (name.isBlank()) {
            name = "Document"
        }

        return Pair(name, size)
    }

    private fun inferMimeTypeFromName(name: String): String {
        return when {
            name.endsWith(".xlsx", ignoreCase = true) || name.endsWith(".xlsm", ignoreCase = true) ->
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            name.endsWith(".xls", ignoreCase = true) -> "application/vnd.ms-excel"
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
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastResumeUpdateCheckElapsedMs > 30_000L) {
            lastResumeUpdateCheckElapsedMs = now
            inAppUpdateManager.onResume(this)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        ttsController.stop()
        ttsController.release()
        inAppUpdateManager.onDestroy()
    }
}

/**
 * Pure decision guard preventing external VIEW/SEND intents from being re-dispatched
 * when [MainActivity] is recreated on configuration changes (e.g. screen rotation).
 */
internal object IntentDispatchGuard {
    fun intentKey(
        ocrPath: String?,
        assetName: String?,
        uriString: String?
    ): String? = when {
        !ocrPath.isNullOrBlank() -> "ocr:$ocrPath"
        !assetName.isNullOrBlank() -> "asset:$assetName"
        !uriString.isNullOrBlank() -> "uri:$uriString"
        else -> null
    }

    fun shouldHandleOnCreate(
        hasSavedInstanceState: Boolean,
        alreadyHandledInSession: Boolean
    ): Boolean = !hasSavedInstanceState && !alreadyHandledInSession
}
