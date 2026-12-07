package com.core.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
 * Persistent repository for the Library tab with strict de-duplication:
 * Re-opening an existing document updates its timestamp and promotes it to the top
 * without creating duplicate entries.
 */
class DocumentHistoryRepository(private val storageDir: File) {
    constructor(context: Context) : this(context.filesDir)

    private val historyFile = File(storageDir, "library_history.json")
    private val _records = MutableStateFlow<List<DocumentRecord>>(emptyList())
    val records: StateFlow<List<DocumentRecord>> = _records.asStateFlow()

    init {
        loadRecords()
    }

    private fun loadRecords() {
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

        saveRecords(current)
    }

    suspend fun updateReadingPosition(
        id: String,
        nodeIndex: Int,
        page: Int,
        pageOffset: Int = -1
    ) = withContext(Dispatchers.IO) {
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
                saveRecords(current)
            }
        }
    }

    suspend fun removeRecord(id: String) = withContext(Dispatchers.IO) {
        val toRemove = _records.value.firstOrNull { it.id == id }
        toRemove?.localFilePath?.let { path ->
            try {
                val f = File(path)
                if (f.exists()) f.delete()
            } catch (_: Exception) {}
        }
        val updated = _records.value.filterNot { it.id == id }
        saveRecords(updated)
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        saveRecords(emptyList())
    }

    private fun saveRecords(list: List<DocumentRecord>) {
        val sorted = list.sortedByDescending { it.lastOpenedTimestamp }
        _records.value = sorted
        try {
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
            historyFile.writeText(array.toString(2))
        } catch (_: Exception) {}
    }
}
