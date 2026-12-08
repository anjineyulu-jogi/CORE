package com.core.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Metadata record of an opened document in the user's Library.
 */
data class DocumentRecord(
    val id: String, // Unique identifier: URI string, local file path, or asset path
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastOpenedTimestamp: Long,
    val isAsset: Boolean = false,
    val assetName: String? = null,
    val localFilePath: String? = null,
    val lastReadNodeIndex: Int = 0,
    val lastReadPage: Int = 1,
    val lastReadPageOffset: Int = -1
)

/**
 * Deterministic key generation, path ownership checks, and bounded LRU quota eviction
 * for cached document copies inside `files/library_docs/`.
 */
internal object LibraryCacheManager {
    const val LIBRARY_DOCS_DIR_NAME = "library_docs"
    const val DEFAULT_MAX_CACHE_BYTES = 250L * 1024L * 1024L

    fun deterministicFileName(
        uriOrSource: String,
        sizeBytes: Long,
        displayName: String
    ): String {
        val rawExt = displayName
            .substringAfterLast('.', missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]"), "")
            .take(10)
        val ext = if (rawExt.isNotEmpty()) ".$rawExt" else ""
        val keyMaterial = "$uriOrSource|$sizeBytes"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(keyMaterial.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "doc_${hex}$ext"
    }

    fun touchForLru(file: File, timestampMs: Long = System.currentTimeMillis()) {
        runCatching {
            if (file.exists()) {
                file.setLastModified(timestampMs)
            }
        }
    }

    fun enforceLruQuota(
        cacheDir: File,
        maxBytes: Long = DEFAULT_MAX_CACHE_BYTES,
        pinnedCanonicalPaths: Set<String> = emptySet(),
        protectedFile: File? = null
    ): List<File> {
        if (!cacheDir.exists() || !cacheDir.isDirectory) return emptyList()
        val cacheFiles = cacheDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?: return emptyList()

        var totalBytes = cacheFiles.sumOf { it.length() }
        if (totalBytes <= maxBytes) return emptyList()

        val protectedPath = protectedFile?.let { runCatching { it.canonicalPath }.getOrNull() }
        val sortedOldestFirst = cacheFiles.sortedWith(
            compareBy<File> { it.lastModified() }.thenBy { it.name }
        )

        val evicted = mutableListOf<File>()
        for (candidate in sortedOldestFirst) {
            if (totalBytes <= maxBytes) break
            val canonical = runCatching { candidate.canonicalPath }.getOrNull() ?: continue
            if (canonical == protectedPath || canonical in pinnedCanonicalPaths) {
                continue
            }
            val length = candidate.length()
            if (runCatching { candidate.delete() }.getOrDefault(false)) {
                totalBytes -= length
                evicted.add(candidate)
            }
        }
        return evicted
    }

    fun isOwnedCacheFile(storageDir: File, file: File): Boolean {
        val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return false
        val libraryDocsDir = runCatching { File(storageDir, LIBRARY_DOCS_DIR_NAME).canonicalFile }.getOrNull()
        if (libraryDocsDir != null &&
            canonicalFile.path.startsWith(libraryDocsDir.path + File.separator)
        ) {
            return true
        }
        val storageCanonical = runCatching { storageDir.canonicalFile }.getOrNull() ?: return false
        return canonicalFile.parentFile == storageCanonical &&
            !canonicalFile.name.endsWith(".json") &&
            !canonicalFile.name.endsWith(".tmp") &&
            canonicalFile.isFile
    }
}

/**
 * Persistent repository for the Library tab with strict de-duplication:
 * Re-opening an existing document updates its timestamp and promotes it to the top
 * without creating duplicate entries.
 */
class DocumentHistoryRepository(
    private val storageDir: File,
    private val bookmarkRepository: BookmarkRepository? = null,
    eagerLoad: Boolean = true
) {
    constructor(
        context: Context,
        bookmarkRepository: BookmarkRepository? = null
    ) : this(
        storageDir = context.filesDir,
        bookmarkRepository = bookmarkRepository,
        eagerLoad = false
    )

    private val historyFile = File(storageDir, "library_history.json")
    private val mutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var isLoaded = false

    private val _records = MutableStateFlow<List<DocumentRecord>>(emptyList())
    val records: StateFlow<List<DocumentRecord>> = _records.asStateFlow()

    init {
        if (eagerLoad) {
            loadRecordsLocked()
            isLoaded = true
        } else {
            ioScope.launch { ensureLoaded() }
        }
    }

    suspend fun ensureLoaded() = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
        }
    }

    private fun ensureLoadedLocked() {
        if (!isLoaded) {
            loadRecordsLocked()
            isLoaded = true
        }
    }

    private fun loadRecordsLocked() {
        if (!historyFile.exists()) {
            _records.value = emptyList()
            return
        }
        try {
            val jsonStr = historyFile.readText()
            val array = JSONArray(jsonStr)
            val list = mutableListOf<DocumentRecord>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    DocumentRecord(
                        id = obj.getString("id"),
                        displayName = obj.getString("displayName"),
                        mimeType = obj.optString(
                            "mimeType",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        ),
                        sizeBytes = obj.optLong("sizeBytes", 0L),
                        lastOpenedTimestamp = obj.getLong("lastOpenedTimestamp"),
                        isAsset = obj.optBoolean("isAsset", false),
                        assetName = obj.optString("assetName").takeIf { !it.isNullOrBlank() },
                        localFilePath = obj.optString("localFilePath").takeIf { !it.isNullOrBlank() },
                        lastReadNodeIndex = obj.optInt("lastReadNodeIndex", 0),
                        lastReadPage = obj.optInt("lastReadPage", 1),
                        lastReadPageOffset = obj.optInt("lastReadPageOffset", -1)
                    )
                )
            }
            _records.value = list.sortedByDescending { it.lastOpenedTimestamp }
        } catch (_: Exception) {
            _records.value = emptyList()
        }
    }

    suspend fun recordDocument(
        id: String,
        displayName: String,
        mimeType: String,
        sizeBytes: Long,
        isAsset: Boolean = false,
        assetName: String? = null,
        localFilePath: String? = null
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val now = System.currentTimeMillis()
            val current = _records.value.toMutableList()

            // Strict de-duplication: match by URI/asset id or local sandbox file
            val existingIndex = current.indexOfFirst {
                if (isAsset) {
                    it.isAsset && (it.assetName == assetName || it.displayName.equals(displayName, ignoreCase = true))
                } else {
                    !it.isAsset && (
                        it.id == id ||
                            (localFilePath != null && it.localFilePath == localFilePath) ||
                            (it.displayName.equals(displayName, ignoreCase = true) && (it.sizeBytes == sizeBytes || sizeBytes == 0L))
                        )
                }
            }

            val resolvedSizeBytes = if (sizeBytes > 0) {
                sizeBytes
            } else if (existingIndex != -1) {
                current[existingIndex].sizeBytes
            } else {
                0L
            }

            val resolvedLocalPath = localFilePath
                ?: (if (existingIndex != -1) current[existingIndex].localFilePath else null)

            val preservedNodeIndex = if (existingIndex != -1) current[existingIndex].lastReadNodeIndex else 0
            val preservedPage = if (existingIndex != -1) current[existingIndex].lastReadPage else 1
            val preservedPageOffset = if (existingIndex != -1) current[existingIndex].lastReadPageOffset else -1

            val updatedRecord = DocumentRecord(
                id = id,
                displayName = displayName,
                mimeType = mimeType,
                sizeBytes = resolvedSizeBytes,
                lastOpenedTimestamp = now,
                isAsset = isAsset,
                assetName = assetName,
                localFilePath = resolvedLocalPath,
                lastReadNodeIndex = preservedNodeIndex,
                lastReadPage = preservedPage,
                lastReadPageOffset = preservedPageOffset
            )

            if (existingIndex != -1) {
                current.removeAt(existingIndex)
            }
            current.add(0, updatedRecord)

            saveRecordsLocked(current)
        }
    }

    suspend fun updateReadingPosition(
        id: String,
        nodeIndex: Int,
        page: Int,
        pageOffset: Int = -1
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val current = _records.value.toMutableList()
            val index = current.indexOfFirst {
                it.id == id || it.displayName.equals(id, ignoreCase = true) || it.localFilePath == id
            }
            if (index != -1) {
                val old = current[index]
                if (old.lastReadNodeIndex != nodeIndex || old.lastReadPage != page || old.lastReadPageOffset != pageOffset) {
                    current[index] = old.copy(
                        lastReadNodeIndex = nodeIndex,
                        lastReadPage = page,
                        lastReadPageOffset = pageOffset
                    )
                    saveRecordsLocked(current)
                }
            }
        }
    }

    suspend fun removeRecord(id: String) = withContext(Dispatchers.IO) {
        val removedRecords: List<DocumentRecord>
        mutex.withLock {
            ensureLoadedLocked()
            val current = _records.value
            removedRecords = current.filter { it.id == id }
            if (removedRecords.isEmpty()) return@withContext
            val remaining = current.filterNot { it.id == id }
            saveRecordsLocked(remaining)

            val remainingCanonicalPaths = remaining.mapNotNull { rec ->
                rec.localFilePath?.let { path -> runCatching { File(path).canonicalPath }.getOrNull() }
            }.toSet()

            removedRecords.forEach { rec ->
                rec.localFilePath?.let { path ->
                    val file = File(path)
                    val canonical = runCatching { file.canonicalPath }.getOrNull()
                    if (canonical != null &&
                        canonical !in remainingCanonicalPaths &&
                        LibraryCacheManager.isOwnedCacheFile(storageDir, file) &&
                        file.exists()
                    ) {
                        runCatching { file.delete() }
                    }
                }
            }
        }

        removedRecords.forEach { rec ->
            bookmarkRepository?.removeBookmarksForDocument(
                documentId = rec.id,
                fallbackDocumentName = rec.displayName
            )
            val localPath = rec.localFilePath
            if (!localPath.isNullOrBlank() && localPath != rec.id) {
                bookmarkRepository?.removeBookmarksForDocument(
                    documentId = localPath,
                    fallbackDocumentName = null
                )
            }
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            _records.value.forEach { rec ->
                rec.localFilePath?.let { path ->
                    val file = File(path)
                    if (LibraryCacheManager.isOwnedCacheFile(storageDir, file) && file.exists()) {
                        runCatching { file.delete() }
                    }
                }
            }
            val libraryDocsDir = File(storageDir, LibraryCacheManager.LIBRARY_DOCS_DIR_NAME)
            if (libraryDocsDir.exists() && libraryDocsDir.isDirectory) {
                libraryDocsDir.listFiles()?.forEach { child ->
                    if (child.isFile) {
                        runCatching { child.delete() }
                    }
                }
            }
            saveRecordsLocked(emptyList())
        }
        bookmarkRepository?.clearAll()
    }

    private fun saveRecordsLocked(list: List<DocumentRecord>) {
        val sorted = list.sortedByDescending { it.lastOpenedTimestamp }
        _records.value = sorted
        try {
            historyFile.parentFile?.mkdirs()
            val array = JSONArray()
            sorted.forEach { rec ->
                val obj = JSONObject().apply {
                    put("id", rec.id)
                    put("displayName", rec.displayName)
                    put("mimeType", rec.mimeType)
                    put("sizeBytes", rec.sizeBytes)
                    put("lastOpenedTimestamp", rec.lastOpenedTimestamp)
                    put("isAsset", rec.isAsset)
                    rec.assetName?.let { put("assetName", it) }
                    rec.localFilePath?.let { put("localFilePath", it) }
                    put("lastReadNodeIndex", rec.lastReadNodeIndex)
                    put("lastReadPage", rec.lastReadPage)
                    put("lastReadPageOffset", rec.lastReadPageOffset)
                }
                array.put(obj)
            }
            val payload = array.toString(2)
            val tmpFile = File(storageDir, "library_history.json.tmp")
            tmpFile.writeText(payload)
            if (historyFile.exists() && !historyFile.delete()) {
                historyFile.writeText(payload)
                tmpFile.delete()
            } else if (!tmpFile.renameTo(historyFile)) {
                historyFile.writeText(payload)
                tmpFile.delete()
            }
        } catch (_: Exception) {}
    }
}
