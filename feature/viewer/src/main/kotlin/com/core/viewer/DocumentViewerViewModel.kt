package com.core.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.parser.api.DocumentParserRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * ViewModel managing document ingestion, asynchronous parsing on [ioDispatcher],
 * dynamic font scaling, in-document search state, and emission of [DocumentUiState].
 */
class DocumentViewerViewModel(
    private val parserRegistry: DocumentParserRegistry,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private val _uiState = MutableStateFlow<DocumentUiState>(DocumentUiState.Idle)
    val uiState: StateFlow<DocumentUiState> = _uiState.asStateFlow()

    // Feature 2: Font Zoom / Size Scaling (0.8f to 1.6f)
    private val _fontScale = MutableStateFlow(1.0f)
    val fontScale: StateFlow<Float> = _fontScale.asStateFlow()

    // Feature 3: In-Document Search
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchMatches = MutableStateFlow<List<Int>>(emptyList())
    val searchMatches: StateFlow<List<Int>> = _searchMatches.asStateFlow()

    private val _currentMatchIndex = MutableStateFlow(-1)
    val currentMatchIndex: StateFlow<Int> = _currentMatchIndex.asStateFlow()

    fun updateFontScale(scale: Float) {
        _fontScale.value = scale.coerceIn(0.8f, 1.8f)
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        val currentState = _uiState.value
        if (query.isBlank() || currentState !is DocumentUiState.Success) {
            _searchMatches.value = emptyList()
            _currentMatchIndex.value = -1
            return
        }

        val trimmed = query.trim()
        val matches = mutableListOf<Int>()
        currentState.nodes.forEachIndexed { index, node ->
            val matchesNode = when (node) {
                is DocumentNode.Heading -> node.text.contains(trimmed, ignoreCase = true)
                is DocumentNode.Paragraph -> node.text.contains(trimmed, ignoreCase = true)
                is DocumentNode.ListItem -> node.text.contains(trimmed, ignoreCase = true)
                is DocumentNode.Link -> node.text.contains(trimmed, ignoreCase = true) || node.url.contains(trimmed, ignoreCase = true)
                is DocumentNode.Image -> node.contentDescription.contains(trimmed, ignoreCase = true) || (node.caption?.contains(trimmed, ignoreCase = true) == true)
                is DocumentNode.Table -> node.rows.any { row ->
                    row.cells.any { cell -> cell.text.contains(trimmed, ignoreCase = true) }
                }
                is DocumentNode.PageBreak -> false
            }
            if (matchesNode) {
                matches.add(index)
            }
        }

        _searchMatches.value = matches
        _currentMatchIndex.value = if (matches.isNotEmpty()) 0 else -1
    }

    // Feature 4: Bookmarks
    private val _bookmarks = MutableStateFlow<List<BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkItem>> = _bookmarks.asStateFlow()

    fun addBookmark(nodeIndex: Int, snippet: String) {
        val docName = (_uiState.value as? DocumentUiState.Success)?.meta?.name ?: "Document"
        val item = BookmarkItem(
            documentName = docName,
            nodeIndex = nodeIndex,
            snippet = snippet
        )
        _bookmarks.value = _bookmarks.value + item
    }

    fun removeBookmark(id: String) {
        _bookmarks.value = _bookmarks.value.filter { it.id != id }
    }

    /**
     * Advances to the next search match and returns the target node index for scrolling.
     */
    fun nextSearchMatch(): Int? {
        val matches = _searchMatches.value
        if (matches.isEmpty()) return null
        val nextIndex = (_currentMatchIndex.value + 1) % matches.size
        _currentMatchIndex.value = nextIndex
        return matches[nextIndex]
    }

    /**
     * Steps back to the previous search match and returns the target node index for scrolling.
     */
    fun previousSearchMatch(): Int? {
        val matches = _searchMatches.value
        if (matches.isEmpty()) return null
        val prevIndex = if (_currentMatchIndex.value <= 0) matches.size - 1 else _currentMatchIndex.value - 1
        _currentMatchIndex.value = prevIndex
        return matches[prevIndex]
    }

    fun clearSearch() {
        _searchQuery.value = ""
        _searchMatches.value = emptyList()
        _currentMatchIndex.value = -1
    }

    /**
     * Loads and parses a document from an input stream.
     * Enforces non-blocking execution by reading the stream and parsing on Dispatchers.IO.
     */
    fun loadDocument(
        meta: DocumentMeta,
        openInputStream: () -> InputStream?
    ) {
        viewModelScope.launch {
            _uiState.value = DocumentUiState.Loading(documentName = meta.name)
            clearSearch()
            try {
                val rawNodes = withContext(ioDispatcher) {
                    val stream = openInputStream()
                        ?: throw IllegalArgumentException("Could not open input stream for ${meta.name}")
                    stream.use { s ->
                        parserRegistry.parseDocument(meta.mimeType, s)
                    }
                }
                val processedNodes = ensurePageBreaks(rawNodes)
                _uiState.value = DocumentUiState.Success(
                    meta = meta,
                    nodes = processedNodes
                )
            } catch (e: Throwable) {
                _uiState.value = DocumentUiState.Error(
                    message = e.localizedMessage ?: "Failed to extract document contents",
                    cause = e
                )
            }
        }
    }

    private fun ensurePageBreaks(nodes: List<DocumentNode>): List<DocumentNode> {
        if (nodes.isEmpty()) return emptyList()
        val hasExplicitBreaks = nodes.any { it is DocumentNode.PageBreak }
        if (hasExplicitBreaks) {
            // Already has page breaks (PDF)
            val totalPages = (nodes.filterIsInstance<DocumentNode.PageBreak>().maxOfOrNull { it.pageNumber } ?: 1)
            var currentOrder = 0
            return nodes.map { node ->
                when (node) {
                    is DocumentNode.PageBreak -> node.copy(readingOrder = currentOrder++, totalPages = totalPages)
                    is DocumentNode.Heading -> node.copy(readingOrder = currentOrder++)
                    is DocumentNode.Paragraph -> node.copy(readingOrder = currentOrder++)
                    is DocumentNode.ListItem -> node.copy(readingOrder = currentOrder++)
                    is DocumentNode.Link -> node.copy(readingOrder = currentOrder++)
                    is DocumentNode.Image -> node.copy(readingOrder = currentOrder++)
                    is DocumentNode.Table -> node.copy(readingOrder = currentOrder++)
                }
            }
        }

        // For DOCX without explicit page breaks: calculate virtual pages (~16 nodes per page)
        val nodesPerPage = 16
        if (nodes.size <= nodesPerPage) return nodes

        val totalPages = (nodes.size + nodesPerPage - 1) / nodesPerPage
        val result = mutableListOf<DocumentNode>()
        var currentPage = 1
        var order = 0

        for ((index, node) in nodes.withIndex()) {
            if (index > 0 && index % nodesPerPage == 0) {
                currentPage++
                result.add(
                    DocumentNode.PageBreak(
                        readingOrder = order++,
                        pageNumber = currentPage,
                        totalPages = totalPages
                    )
                )
            }
            val reordered = when (node) {
                is DocumentNode.PageBreak -> node.copy(readingOrder = order++)
                is DocumentNode.Heading -> node.copy(readingOrder = order++)
                is DocumentNode.Paragraph -> node.copy(readingOrder = order++)
                is DocumentNode.ListItem -> node.copy(readingOrder = order++)
                is DocumentNode.Link -> node.copy(readingOrder = order++)
                is DocumentNode.Image -> node.copy(readingOrder = order++)
                is DocumentNode.Table -> node.copy(readingOrder = order++)
            }
            result.add(reordered)
        }
        return result
    }

    /**
     * Resets the viewer to the idle state.
     */
    fun reset() {
        clearSearch()
        _uiState.value = DocumentUiState.Idle
    }

    /**
     * Immediately transitions the viewer to loading state with document name.
     */
    fun setLoading(documentName: String) {
        clearSearch()
        _uiState.value = DocumentUiState.Loading(documentName = documentName)
    }

    /**
     * Explicitly sets an error state when document opening fails.
     */
    fun setError(message: String, cause: Throwable? = null) {
        clearSearch()
        _uiState.value = DocumentUiState.Error(message = message, cause = cause)
    }

    class Factory(
        private val parserRegistry: DocumentParserRegistry
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(DocumentViewerViewModel::class.java)) {
                return DocumentViewerViewModel(parserRegistry) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}

/**
 * Represents a saved document bookmark with target node index.
 */
data class BookmarkItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val documentName: String,
    val nodeIndex: Int,
    val snippet: String,
    val timestamp: Long = System.currentTimeMillis()
)
