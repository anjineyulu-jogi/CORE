package com.core.app.data

import android.content.Context
import com.core.viewer.BookmarkItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persistent repository for Bookmarks.
 * Persists to library_bookmarks.json in the app's sandboxed storage directory
 * so saved reading positions survive app termination, device reboot, and process death.
 */
class BookmarkRepository(private val storageDir: File) {
    constructor(context: Context) : this(context.filesDir)

    private val bookmarksFile = File(storageDir, "library_bookmarks.json")
    private val _bookmarks = MutableStateFlow<List<BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkItem>> = _bookmarks.asStateFlow()

    init {
        loadBookmarks()
    }

    private fun loadBookmarks() {
        if (!bookmarksFile.exists()) {
            _bookmarks.value = emptyList()
            return
        }
        try {
            val jsonStr = bookmarksFile.readText()
            val array = JSONArray(jsonStr)
            val list = mutableListOf<BookmarkItem>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    BookmarkItem(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        documentId = obj.optString("documentId", ""),
                        documentName = obj.optString("documentName", "Document"),
                        nodeIndex = obj.getInt("nodeIndex"),
                        snippet = obj.optString("snippet", ""),
                        timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                        pageNumber = obj.optInt("pageNumber", 1),
                        pageNodeOffset = obj.optInt("pageNodeOffset", -1)
                    )
                )
            }
            _bookmarks.value = list.sortedByDescending { it.timestamp }
        } catch (_: Exception) {
            _bookmarks.value = emptyList()
        }
    }

    suspend fun addBookmark(
        documentId: String,
        documentName: String,
        nodeIndex: Int,
        snippet: String,
        pageNumber: Int = 1,
        pageNodeOffset: Int = -1
    ): BookmarkItem = withContext(Dispatchers.IO) {
        val current = _bookmarks.value.toMutableList()
        // Deduplicate: If an exact bookmark already exists for the same document and position, update it
        val existingIndex = current.indexOfFirst {
            (it.documentId == documentId || it.documentName.equals(documentName, ignoreCase = true)) &&
                (
                    (pageNodeOffset >= 0 && it.pageNodeOffset >= 0 && it.pageNumber == pageNumber && it.pageNodeOffset == pageNodeOffset) ||
                        it.nodeIndex == nodeIndex
                    )
        }

        val item = BookmarkItem(
            id = if (existingIndex != -1) current[existingIndex].id else UUID.randomUUID().toString(),
            documentId = documentId,
            documentName = documentName,
            nodeIndex = nodeIndex,
            snippet = snippet,
            timestamp = System.currentTimeMillis(),
            pageNumber = pageNumber.coerceAtLeast(1),
            pageNodeOffset = pageNodeOffset
        )

        if (existingIndex != -1) {
            current.removeAt(existingIndex)
        }
        current.add(0, item)
        saveBookmarks(current)
        item
    }

    suspend fun removeBookmark(id: String) = withContext(Dispatchers.IO) {
        val updated = _bookmarks.value.filterNot { it.id == id }
        saveBookmarks(updated)
    }

    suspend fun getBookmarksForDocument(documentId: String): List<BookmarkItem> = withContext(Dispatchers.IO) {
        _bookmarks.value.filter { it.documentId == documentId }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        saveBookmarks(emptyList())
    }

    private fun saveBookmarks(list: List<BookmarkItem>) {
        val sorted = list.sortedByDescending { it.timestamp }
        _bookmarks.value = sorted
        try {
            val array = JSONArray()
            sorted.forEach { item ->
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("documentId", item.documentId)
                    put("documentName", item.documentName)
                    put("nodeIndex", item.nodeIndex)
                    put("snippet", item.snippet)
                    put("timestamp", item.timestamp)
                    put("pageNumber", item.pageNumber)
                    put("pageNodeOffset", item.pageNodeOffset)
                }
                array.put(obj)
            }
            bookmarksFile.writeText(array.toString(2))
        } catch (_: Exception) {}
    }
}
