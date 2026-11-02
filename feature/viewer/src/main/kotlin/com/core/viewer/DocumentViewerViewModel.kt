package com.core.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.parser.api.DocumentParserRegistry
import com.core.viewer.tts.TtsController
import com.core.viewer.tts.TtsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * ViewModel managing document ingestion, asynchronous parsing on [ioDispatcher],
 * dynamic font scaling, in-document search state, Text-To-Speech playback, and emission of [DocumentUiState].
 */
class DocumentViewerViewModel(
    private val parserRegistry: DocumentParserRegistry,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    private val _uiState = MutableStateFlow<DocumentUiState>(DocumentUiState.Idle)
    val uiState: StateFlow<DocumentUiState> = _uiState.asStateFlow()

    // Feature 2: Font Zoom / Size Scaling (0.8f to 1.8f)
    private val _fontScale = MutableStateFlow(1.0f)
    val fontScale: StateFlow<Float> = _fontScale.asStateFlow()

    // Feature 3: In-Document Search
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchMatches = MutableStateFlow<List<Int>>(emptyList())
    val searchMatches: StateFlow<List<Int>> = _searchMatches.asStateFlow()

    private val _currentMatchIndex = MutableStateFlow(-1)
    val currentMatchIndex: StateFlow<Int> = _currentMatchIndex.asStateFlow()

    // Feature 4: Text-To-Speech (TTS)
    private var _ttsController: TtsController? = null
    private val _fallbackTtsState = MutableStateFlow(TtsUiState())
    val ttsState: StateFlow<TtsUiState>
        get() = _ttsController?.state ?: _fallbackTtsState.asStateFlow()

    fun attachTtsController(controller: TtsController) {
        _ttsController = controller
    }

    fun toggleTts(enabled: Boolean) {
        _ttsController?.setEnabled(enabled)
            ?: run { _fallbackTtsState.value = _fallbackTtsState.value.copy(isEnabled = enabled) }
    }

    fun playTts(startIndex: Int = 0) {
        val nodes = (_uiState.value as? DocumentUiState.Success)?.nodes ?: return
        if (!ttsState.value.isEnabled) {
            toggleTts(true)
        }
        _ttsController?.play(nodes, startIndex)
    }

    fun pauseTts() {
        _ttsController?.pause()
    }

    fun resumeTts() {
        _ttsController?.resume()
    }

    fun stopTts() {
        _ttsController?.stop()
    }

    fun nextTtsUnit() {
        _ttsController?.nextUnit()
    }

    fun prevTtsUnit() {
        _ttsController?.previousUnit()
    }

    fun rewindTts(step: Int = 1) {
        val nodes = (_uiState.value as? DocumentUiState.Success)?.nodes
        if (nodes != null) {
            _ttsController?.prepare(nodes)
        }
        _ttsController?.rewind(step)
    }

    fun fastForwardTts(step: Int = 1) {
        val nodes = (_uiState.value as? DocumentUiState.Success)?.nodes
        if (nodes != null) {
            _ttsController?.prepare(nodes)
        }
        _ttsController?.fastForward(step)
    }

    fun setTtsVoice(voiceName: String) {
        _ttsController?.setVoice(voiceName)
            ?: run { _fallbackTtsState.value = _fallbackTtsState.value.copy(selectedVoiceName = voiceName) }
    }

    fun speakTtsSample(sampleText: String = "This is a test of the selected English voice.") {
        _ttsController?.speakSample(sampleText)
    }

    fun configureTtsStructure(announceHeadings: Boolean, announcePageBreaks: Boolean, tableMode: String = "ROW_WISE") {
        _ttsController?.configureStructureAnnouncements(announceHeadings, announcePageBreaks, tableMode)
    }

    fun playFromNode(nodeIndex: Int) {
        val nodes = (_uiState.value as? DocumentUiState.Success)?.nodes ?: return
        if (nodes.isEmpty()) return
        val safeIndex = nodeIndex.coerceIn(0, nodes.size - 1)
        if (!_fallbackTtsState.value.isEnabled && _ttsController?.state?.value?.isEnabled != true) {
            toggleTts(true)
        }
        _ttsController?.play(nodes, startIndex = safeIndex)
    }

    fun seekToNode(nodeIndex: Int) {
        val nodes = (_uiState.value as? DocumentUiState.Success)?.nodes ?: return
        if (nodes.isEmpty()) return
        val safeIndex = nodeIndex.coerceIn(0, nodes.size - 1)
        _ttsController?.prepare(nodes)
        _ttsController?.seekToNode(safeIndex)
    }

    fun updateTtsRate(rate: Float) {
        _ttsController?.setRate(rate)
            ?: run { _fallbackTtsState.value = _fallbackTtsState.value.copy(rate = rate) }
    }

    fun updateTtsPitch(pitch: Float) {
        _ttsController?.setPitch(pitch)
            ?: run { _fallbackTtsState.value = _fallbackTtsState.value.copy(pitch = pitch) }
    }

    fun cycleTtsRate() {
        val currentRate = ttsState.value.rate
        val rates = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val currentIndex = rates.indexOfFirst { kotlin.math.abs(it - currentRate) < 0.05f }
        val nextRate = if (currentIndex != -1 && currentIndex < rates.size - 1) {
            rates[currentIndex + 1]
        } else {
            rates[0]
        }
        updateTtsRate(nextRate)
    }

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

    private var documentLoadJob: Job? = null

    /**
     * Loads and parses a document from an input stream.
     * Enforces non-blocking execution by reading the stream and parsing on Dispatchers.IO.
     */
    /**
     * Shows nodes that were already extracted, such as an OCR scan.
     * Does not call the PDF, Word, or spreadsheet parsers.
     */
    fun openPreparedDocument(meta: DocumentMeta, nodes: List<DocumentNode>) {
        cancelSpeechForDocumentChange()
        documentLoadJob?.cancel()
        documentLoadJob = viewModelScope.launch {
            _uiState.value = DocumentUiState.Loading(documentName = meta.name)
            clearSearch()
            val processed = ensurePageBreaks(nodes, meta)
            _uiState.value = if (processed.isEmpty()) {
                DocumentUiState.Error(message = "No text was found in the scan.")
            } else {
                DocumentUiState.Success(meta = meta, nodes = processed)
            }
        }
    }

    fun loadDocument(
        meta: DocumentMeta,
        openInputStream: () -> InputStream?
    ) {
        cancelSpeechForDocumentChange()
        documentLoadJob?.cancel()
        documentLoadJob = viewModelScope.launch {
            _uiState.value = DocumentUiState.Loading(documentName = meta.name)
            clearSearch()
            try {
                val rawNodes = withContext(ioDispatcher) {
                    val stream = openInputStream()
                        ?: throw IllegalArgumentException("Could not open ${meta.name}.")
                    stream.use { s ->
                        parserRegistry.parseDocument(meta.mimeType, s)
                    }
                }
                val processedNodes = ensurePageBreaks(rawNodes, meta)
                _uiState.value = DocumentUiState.Success(
                    meta = meta,
                    nodes = processedNodes
                )
            } catch (e: CancellationException) {
                // Ignore cancellation so cancelled jobs do not set DocumentUiState.Error
            } catch (e: Throwable) {
                _uiState.value = DocumentUiState.Error(
                    message = e.localizedMessage ?: "Failed to extract document contents",
                    cause = e
                )
            }
        }
    }

    private fun ensurePageBreaks(nodes: List<DocumentNode>, meta: DocumentMeta): List<DocumentNode> {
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

        if (meta.mimeType.contains("pdf", ignoreCase = true)) {
            // 1-page PDF without explicit break emitted
            var currentOrder = 0
            val result = mutableListOf<DocumentNode>()
            result.add(DocumentNode.PageBreak(readingOrder = currentOrder++, pageNumber = 1, totalPages = 1))
            nodes.forEach { node ->
                result.add(
                    when (node) {
                        is DocumentNode.PageBreak -> node.copy(readingOrder = currentOrder++, totalPages = 1)
                        is DocumentNode.Heading -> node.copy(readingOrder = currentOrder++)
                        is DocumentNode.Paragraph -> node.copy(readingOrder = currentOrder++)
                        is DocumentNode.ListItem -> node.copy(readingOrder = currentOrder++)
                        is DocumentNode.Link -> node.copy(readingOrder = currentOrder++)
                        is DocumentNode.Image -> node.copy(readingOrder = currentOrder++)
                        is DocumentNode.Table -> node.copy(readingOrder = currentOrder++)
                    }
                )
            }
            return result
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
        cancelSpeechForDocumentChange()
        clearSearch()
        _uiState.value = DocumentUiState.Idle
    }

    /**
     * Immediately transitions the viewer to loading state with document name.
     */
    fun setLoading(documentName: String) {
        cancelSpeechForDocumentChange()
        clearSearch()
        _uiState.value = DocumentUiState.Loading(documentName = documentName)
    }

    /**
     * Explicitly sets an error state when document opening fails.
     */
    fun setError(message: String, cause: Throwable? = null) {
        cancelSpeechForDocumentChange()
        clearSearch()
        _uiState.value = DocumentUiState.Error(message = message, cause = cause)
    }

    private fun cancelSpeechForDocumentChange() {
        _ttsController?.onOpenDocumentChanged()
    }

    fun setBookmarks(list: List<BookmarkItem>) {
        _bookmarks.value = list
    }

    override fun onCleared() {
        super.onCleared()
        documentLoadJob?.cancel()
        _ttsController?.release()
        _ttsController = null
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
    val documentId: String = "",
    val documentName: String,
    val nodeIndex: Int,
    val snippet: String,
    val timestamp: Long = System.currentTimeMillis()
)
