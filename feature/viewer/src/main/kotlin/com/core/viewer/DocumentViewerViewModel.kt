package com.core.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.parser.api.DocumentParserRegistry
import com.core.parser.api.DocumentSession
import com.core.parser.api.DocumentSessionTocEntry
import com.core.viewer.tts.TtsController
import com.core.viewer.tts.TtsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * ViewModel managing document ingestion, asynchronous parsing on [ioDispatcher],
 * dynamic font scaling, in-document search state, Text-To-Speech playback, and emission of [DocumentUiState].
 */
class DocumentViewerViewModel(
    private val parserRegistry: DocumentParserRegistry,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = if (ioDispatcher == Dispatchers.IO) Dispatchers.Default else ioDispatcher,
    private val searchDebounceMs: Long = if (ioDispatcher == Dispatchers.IO) 150L else 0L
) : ViewModel() {

    private val _uiState = MutableStateFlow<DocumentUiState>(DocumentUiState.Idle)
    val uiState: StateFlow<DocumentUiState> = _uiState.asStateFlow()

    private val _readingCursor = MutableStateFlow(ReadingCursorState())
    val readingCursor: StateFlow<ReadingCursorState> = _readingCursor.asStateFlow()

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

    fun updateReadingCursor(
        nodeIndex: Int,
        pageNumber: Int,
        source: CursorSource
    ) {
        val success = _uiState.value as? DocumentUiState.Success
        val safeNodeIndex = if (success != null && success.nodes.isNotEmpty()) {
            nodeIndex.coerceIn(0, success.nodes.lastIndex)
        } else {
            nodeIndex.coerceAtLeast(0)
        }
        val maxPages = success?.totalPages?.coerceAtLeast(1) ?: Int.MAX_VALUE
        val safePage = pageNumber.coerceIn(1, maxPages)
        val next = ReadingCursorState(
            nodeIndex = safeNodeIndex,
            pageNumber = safePage,
            source = source
        )
        if (_readingCursor.value != next) {
            _readingCursor.value = next
        }
    }

    fun markGenerationRestored(generation: Long): Boolean {
        if (generation < 0L || restoredGeneration == generation) return false
        restoredGeneration = generation
        return true
    }

    private fun pageNumberForNode(nodes: List<DocumentNode>, nodeIndex: Int): Int {
        var page = 1
        val limit = nodeIndex.coerceIn(0, (nodes.size - 1).coerceAtLeast(0))
        for (i in 0..limit) {
            val node = nodes.getOrNull(i) ?: break
            if (node is DocumentNode.PageBreak) {
                page = node.pageNumber.coerceAtLeast(1)
            }
        }
        return page
    }

    fun toggleTts(enabled: Boolean) {
        _ttsController?.setEnabled(enabled)
            ?: run { _fallbackTtsState.value = _fallbackTtsState.value.copy(isEnabled = enabled) }
    }

    fun playTts(startIndex: Int = 0) {
        val nodes = (_uiState.value as? DocumentUiState.Success)?.nodes ?: return
        if (nodes.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, nodes.lastIndex)
        updateReadingCursor(safeIndex, pageNumberForNode(nodes, safeIndex), CursorSource.TTS)
        if (!ttsState.value.isEnabled) {
            toggleTts(true)
        }
        _ttsController?.play(nodes, safeIndex)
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
        updateReadingCursor(safeIndex, pageNumberForNode(nodes, safeIndex), CursorSource.TTS)
        if (!_fallbackTtsState.value.isEnabled && _ttsController?.state?.value?.isEnabled != true) {
            toggleTts(true)
        }
        _ttsController?.play(nodes, startIndex = safeIndex)
    }

    fun seekToNode(nodeIndex: Int) {
        val nodes = (_uiState.value as? DocumentUiState.Success)?.nodes ?: return
        if (nodes.isEmpty()) return
        val safeIndex = nodeIndex.coerceIn(0, nodes.size - 1)
        updateReadingCursor(safeIndex, pageNumberForNode(nodes, safeIndex), CursorSource.TTS)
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

    private var searchJob: Job? = null

    fun updateSearchQuery(query: String) {
        searchJob?.cancel()
        _searchQuery.value = query
        val currentState = _uiState.value
        if (query.isBlank() || currentState !is DocumentUiState.Success) {
            _searchMatches.value = emptyList()
            _currentMatchIndex.value = -1
            return
        }

        val trimmed = query.trim()
        searchJob = viewModelScope.launch(computeDispatcher) {
            if (searchDebounceMs > 0L) {
                delay(searchDebounceMs)
            }
            val matches = computeSearchMatches(currentState.nodes, trimmed)
            if (isActive && _searchQuery.value == query && _uiState.value === currentState) {
                _searchMatches.value = matches
                _currentMatchIndex.value = if (matches.isNotEmpty()) 0 else -1
            }
        }
    }

    private suspend fun computeSearchMatches(
        nodes: List<DocumentNode>,
        trimmedQuery: String
    ): List<Int> {
        val matches = mutableListOf<Int>()
        for (index in nodes.indices) {
            if (index % 200 == 0) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
            }
            val node = nodes[index]
            val matchesNode = when (node) {
                is DocumentNode.Heading -> node.text.contains(trimmedQuery, ignoreCase = true)
                is DocumentNode.Paragraph -> node.text.contains(trimmedQuery, ignoreCase = true)
                is DocumentNode.ListItem -> node.text.contains(trimmedQuery, ignoreCase = true)
                is DocumentNode.Link -> node.text.contains(trimmedQuery, ignoreCase = true) ||
                    node.url.contains(trimmedQuery, ignoreCase = true)
                is DocumentNode.Image -> node.contentDescription.contains(trimmedQuery, ignoreCase = true) ||
                    (node.caption?.contains(trimmedQuery, ignoreCase = true) == true)
                is DocumentNode.Table -> node.rows.any { row ->
                    row.cells.any { cell -> cell.text.contains(trimmedQuery, ignoreCase = true) }
                }
                is DocumentNode.PageBreak -> false
            }
            if (matchesNode) {
                matches.add(index)
            }
        }
        return matches
    }

    // Feature 4: Bookmarks
    private val _bookmarks = MutableStateFlow<List<BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkItem>> = _bookmarks.asStateFlow()

    fun addBookmark(nodeIndex: Int, snippet: String) {
        val success = _uiState.value as? DocumentUiState.Success
        val meta = success?.meta
        val docName = meta?.name ?: "Document"
        val docId = meta?.documentId.orEmpty()
        val (pageNum, pageOffset) = if (success != null) {
            pageAnchorForNode(success.nodes, nodeIndex)
        } else {
            1 to -1
        }
        val item = BookmarkItem(
            documentId = docId,
            documentName = docName,
            nodeIndex = nodeIndex,
            snippet = snippet,
            pageNumber = pageNum,
            pageNodeOffset = pageOffset
        )
        _bookmarks.value = _bookmarks.value + item
    }

    fun pageAnchorForNode(nodes: List<DocumentNode>, nodeIndex: Int): Pair<Int, Int> {
        if (nodes.isEmpty()) return 1 to 0
        val safeIdx = nodeIndex.coerceIn(0, nodes.lastIndex)
        var pageNum = 1
        var pageStartIdx = 0
        for (i in 0..safeIdx) {
            val node = nodes[i]
            if (node is DocumentNode.PageBreak) {
                pageNum = node.pageNumber.coerceAtLeast(1)
                pageStartIdx = i
            }
        }
        return pageNum to (safeIdx - pageStartIdx).coerceAtLeast(0)
    }

    fun resolveNodeIndexForAnchor(
        nodes: List<DocumentNode>,
        pageNumber: Int,
        pageNodeOffset: Int,
        fallbackNodeIndex: Int,
        snippet: String? = null
    ): Int {
        if (nodes.isEmpty()) return 0
        val pageStart = nodes.indexOfFirst { it is DocumentNode.PageBreak && it.pageNumber == pageNumber }
        if (pageStart >= 0) {
            var pageEnd = nodes.lastIndex
            for (i in (pageStart + 1)..nodes.lastIndex) {
                if (nodes[i] is DocumentNode.PageBreak) {
                    pageEnd = i - 1
                    break
                }
            }
            if (pageNodeOffset >= 0) {
                val candidate = pageStart + pageNodeOffset
                if (candidate in pageStart..pageEnd) {
                    val candidateNode = nodes[candidate]
                    val isPlaceholder = candidateNode is DocumentNode.Paragraph &&
                        candidateNode.text.startsWith("Loading page ")
                    if (!isPlaceholder) {
                        return candidate
                    }
                }
            }
            val cleanSnippet = snippet?.trim().orEmpty()
            if (cleanSnippet.isNotBlank()) {
                val matchIdx = (pageStart..pageEnd).firstOrNull { idx ->
                    val nodeText = when (val n = nodes[idx]) {
                        is DocumentNode.Heading -> n.text
                        is DocumentNode.Paragraph -> n.text
                        is DocumentNode.ListItem -> n.text
                        is DocumentNode.Link -> n.text
                        is DocumentNode.Image -> n.contentDescription
                        is DocumentNode.Table -> "Table"
                        is DocumentNode.PageBreak -> ""
                    }
                    nodeText.isNotBlank() && (
                        nodeText.startsWith(cleanSnippet, ignoreCase = true) ||
                            cleanSnippet.startsWith(nodeText.take(24), ignoreCase = true)
                        )
                }
                if (matchIdx != null) return matchIdx
            }
            return pageStart
        }
        return fallbackNodeIndex.coerceIn(0, nodes.lastIndex)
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
        searchJob?.cancel()
        _searchQuery.value = ""
        _searchMatches.value = emptyList()
        _currentMatchIndex.value = -1
    }

    private var documentLoadJob: Job? = null
    private val sessionMutex = Mutex()
    private val publishMutex = Mutex()
    private val sessionGeneration = AtomicLong(0L)
    private var restoredGeneration: Long = -1L

    @Volatile
    private var activeSession: DocumentSession? = null

    @Volatile
    private var activeSessionMeta: DocumentMeta? = null

    @Volatile
    private var activeSessionTotalPages: Int = 1

    @Volatile
    private var activeSessionPageTitles: List<String> = emptyList()

    @Volatile
    private var activeSessionTocOutline: List<DocumentSessionTocEntry> = emptyList()

    private val loadedPageNodes = ConcurrentHashMap<Int, List<DocumentNode>>()
    private val inFlightPages = ConcurrentHashMap.newKeySet<Int>()
    private val pageLoadJobs = ConcurrentHashMap<Int, Job>()
    private val activePageJobs = mutableSetOf<Job>()

    /**
     * Shows nodes that were already extracted, such as an OCR scan.
     * Does not call the PDF, Word, or spreadsheet parsers.
     */
    fun openPreparedDocument(meta: DocumentMeta, nodes: List<DocumentNode>) {
        cancelSpeechForDocumentChange()
        val closeJob = detachAndScheduleCloseSession()
        val generation = sessionGeneration.get()
        _readingCursor.value = ReadingCursorState()
        documentLoadJob = viewModelScope.launch {
            _uiState.value = DocumentUiState.Loading(
                documentName = meta.name,
                documentGeneration = generation
            )
            clearSearch()
            closeJob?.join()
            val processed = withContext(computeDispatcher) {
                ensurePageBreaks(nodes, meta)
            }
            if (!isActive || sessionGeneration.get() != generation) return@launch
            _uiState.value = if (processed.isEmpty()) {
                DocumentUiState.Error(message = "No text was found in the scan.")
            } else {
                DocumentUiState.Success(
                    meta = meta,
                    nodes = processed,
                    documentGeneration = generation
                )
            }
        }
    }

    /**
     * Loads and parses a document from an input stream.
     * Enforces non-blocking execution by reading the stream and parsing on [ioDispatcher].
     */
    fun loadDocument(
        meta: DocumentMeta,
        openInputStream: () -> InputStream?
    ) {
        cancelSpeechForDocumentChange()
        val closeJob = detachAndScheduleCloseSession()
        val generation = sessionGeneration.get()
        _readingCursor.value = ReadingCursorState()
        documentLoadJob = viewModelScope.launch {
            _uiState.value = DocumentUiState.Loading(
                documentName = meta.name,
                documentGeneration = generation
            )
            clearSearch()
            try {
                closeJob?.join()
                val rawNodes = withContext(ioDispatcher) {
                    val stream = openInputStream()
                        ?: throw IllegalArgumentException("Could not open ${meta.name}.")
                    stream.use { s ->
                        parserRegistry.parseDocument(meta.mimeType, s, meta.name)
                    }
                }
                val processedNodes = withContext(computeDispatcher) {
                    ensurePageBreaks(rawNodes, meta)
                }
                if (!isActive || sessionGeneration.get() != generation) return@launch
                _uiState.value = DocumentUiState.Success(
                    meta = meta,
                    nodes = processedNodes,
                    documentGeneration = generation
                )
            } catch (e: CancellationException) {
                // Ignore cancellation so cancelled jobs do not set DocumentUiState.Error
            } catch (e: Throwable) {
                if (sessionGeneration.get() == generation) {
                    _uiState.value = DocumentUiState.Error(
                        message = e.localizedMessage ?: "Failed to extract document contents",
                        cause = e
                    )
                }
            }
        }
    }

    /**
     * Opens a local [File] using a streaming [DocumentSession] when supported by the parser,
     * eagerly loading only the initial page window and fetching remaining pages on demand.
     */
    fun loadDocumentFromFile(
        meta: DocumentMeta,
        file: File,
        initialPage: Int = 1,
        mediaCacheDir: File? = null
    ) {
        cancelSpeechForDocumentChange()
        val closeJob = detachAndScheduleCloseSession()
        val generation = sessionGeneration.get()
        _readingCursor.value = ReadingCursorState()
        documentLoadJob = viewModelScope.launch {
            _uiState.value = DocumentUiState.Loading(
                documentName = meta.name,
                documentGeneration = generation
            )
            clearSearch()
            var openedSession: DocumentSession? = null
            try {
                closeJob?.join()
                val session = withContext(ioDispatcher) {
                    parserRegistry.openSession(file, meta.mimeType, meta.name, mediaCacheDir)
                }
                if (!isActive || sessionGeneration.get() != generation) {
                    closeSessionUnattached(session)
                    return@launch
                }

                if (session == null) {
                    val rawNodes = withContext(ioDispatcher) {
                        parserRegistry.parseFile(file, meta.mimeType, meta.name)
                    }
                    val processedNodes = withContext(computeDispatcher) {
                        ensurePageBreaks(rawNodes, meta)
                    }
                    if (!isActive || sessionGeneration.get() != generation) return@launch
                    _uiState.value = DocumentUiState.Success(
                        meta = meta,
                        nodes = processedNodes,
                        documentGeneration = generation
                    )
                    return@launch
                }

                openedSession = session
                val totalPages = session.totalPages.coerceAtLeast(1)
                val pageTitles = withContext(ioDispatcher) { session.pageTitles }
                val tocOutline = withContext(ioDispatcher) { session.tocOutline }

                if (!isActive || sessionGeneration.get() != generation) {
                    closeSessionUnattached(session)
                    return@launch
                }

                activeSession = session
                activeSessionMeta = meta
                activeSessionTotalPages = totalPages
                activeSessionPageTitles = pageTitles
                activeSessionTocOutline = tocOutline
                loadedPageNodes.clear()
                inFlightPages.clear()
                pageLoadJobs.clear()

                val initialPages = buildInitialPageTargets(initialPage, totalPages)
                inFlightPages.addAll(initialPages)
                try {
                    for (pageNum in initialPages) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (sessionGeneration.get() != generation || activeSession !== session) {
                            return@launch
                        }
                        val pageNodes = withContext(ioDispatcher) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            session.loadPage(pageNum - 1)
                        }
                        if (sessionGeneration.get() != generation || activeSession !== session) {
                            return@launch
                        }
                        loadedPageNodes[pageNum] = pageNodes
                    }
                } finally {
                    inFlightPages.removeAll(initialPages.toSet())
                }

                publishSessionSuccess(generation = generation, session = session, meta = meta)
            } catch (e: CancellationException) {
                if (openedSession != null && activeSession === openedSession) {
                    activeSession = null
                    closeSessionUnattached(openedSession)
                }
            } catch (e: Throwable) {
                if (openedSession != null && activeSession === openedSession) {
                    activeSession = null
                    closeSessionUnattached(openedSession)
                } else if (openedSession != null && sessionGeneration.get() == generation) {
                    closeSessionUnattached(openedSession)
                }
                if (sessionGeneration.get() == generation) {
                    _uiState.value = DocumentUiState.Error(
                        message = e.localizedMessage ?: "Failed to extract document contents",
                        cause = e
                    )
                }
            }
        }
    }

    /**
     * Lazily loads [pageNumber] (1-based) and prefetches `pageNumber + 1` from the active
     * [DocumentSession], updating [DocumentUiState.Success] monotonically.
     */
    fun ensurePageLoaded(pageNumber: Int) {
        val session = activeSession ?: return
        val meta = activeSessionMeta ?: return
        val generation = sessionGeneration.get()
        val totalPages = activeSessionTotalPages
        if (pageNumber !in 1..totalPages) return

        val candidates = listOfNotNull(
            pageNumber,
            (pageNumber + 1).takeIf { it <= totalPages }
        )
        val toLoad = candidates.filter { !loadedPageNodes.containsKey(it) && inFlightPages.add(it) }
        if (toLoad.isEmpty()) return

        val pageJob = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val selfJob = kotlinx.coroutines.currentCoroutineContext()[Job]
            try {
                var loadedAny = false
                for (targetPage in toLoad) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (sessionGeneration.get() != generation || activeSession !== session) {
                        return@launch
                    }
                    val pageNodes = withContext(ioDispatcher) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        session.loadPage(targetPage - 1)
                    }
                    if (sessionGeneration.get() != generation || activeSession !== session) {
                        return@launch
                    }
                    loadedPageNodes[targetPage] = pageNodes
                    loadedAny = true
                }
                if (loadedAny && sessionGeneration.get() == generation && activeSession === session) {
                    publishSessionSuccess(generation = generation, session = session, meta = meta)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep existing DocumentUiState.Success intact; finally releases inFlightPages for retry.
            } finally {
                if (selfJob != null) {
                    toLoad.forEach { p -> pageLoadJobs.remove(p, selfJob) }
                }
                inFlightPages.removeAll(toLoad.toSet())
            }
        }
        toLoad.forEach { p -> pageLoadJobs[p] = pageJob }
        synchronized(activePageJobs) {
            if (!pageJob.isCompleted) {
                activePageJobs.add(pageJob)
            }
        }
        pageJob.invokeOnCompletion {
            toLoad.forEach { p -> pageLoadJobs.remove(p, pageJob) }
            synchronized(activePageJobs) {
                activePageJobs.remove(pageJob)
            }
        }
        pageJob.start()
    }

    /**
     * Ensures [pageNumber] (1-based) is loaded and published into [uiState] before returning,
     * so page/bookmark jumps locate the exact node offsets without lazy-load index drift.
     */
    suspend fun awaitPageLoaded(pageNumber: Int) {
        val session = activeSession ?: return
        val totalPages = activeSessionTotalPages
        if (pageNumber !in 1..totalPages) return
        if (loadedPageNodes.containsKey(pageNumber)) return
        ensurePageLoaded(pageNumber)
        pageLoadJobs[pageNumber]?.join()
        while (!loadedPageNodes.containsKey(pageNumber) && activeSession === session && inFlightPages.contains(pageNumber)) {
            val existing = pageLoadJobs[pageNumber]
            if (existing != null && existing.isActive) {
                existing.join()
            } else {
                delay(10L)
            }
        }
    }

    fun isPageLoaded(pageNumber: Int): Boolean = loadedPageNodes.containsKey(pageNumber)

    private fun buildInitialPageTargets(initialPage: Int, totalPages: Int): List<Int> {
        val targets = ArrayList<Int>(4)
        targets.add(1)
        if (totalPages >= 2) {
            targets.add(2)
        }
        val clampedInitial = initialPage.coerceIn(1, totalPages)
        if (clampedInitial !in targets) {
            targets.add(clampedInitial)
        }
        val nextInitial = clampedInitial + 1
        if (nextInitial <= totalPages && nextInitial !in targets) {
            targets.add(nextInitial)
        }
        return targets
    }

    private suspend fun publishSessionSuccess(
        generation: Long,
        session: DocumentSession,
        meta: DocumentMeta
    ) {
        publishMutex.withLock {
            if (sessionGeneration.get() != generation || activeSession !== session) return
            val totalPages = activeSessionTotalPages
            val pageTitles = activeSessionPageTitles
            val tocOutline = activeSessionTocOutline
            val snapshot = HashMap<Int, List<DocumentNode>>(loadedPageNodes)
            val mergedNodes = withContext(computeDispatcher) {
                buildMergedSessionNodes(
                    meta = meta,
                    totalPages = totalPages,
                    pageTitles = pageTitles,
                    loadedSnapshot = snapshot
                )
            }
            if (sessionGeneration.get() != generation || activeSession !== session) return
            val successState = DocumentUiState.Success(
                meta = meta,
                nodes = mergedNodes,
                totalPages = totalPages,
                loadedPages = snapshot.keys.toSet(),
                sessionTocOutline = tocOutline,
                documentGeneration = generation
            )
            _uiState.value = successState
            if (_searchQuery.value.isNotBlank()) {
                updateSearchQuery(_searchQuery.value)
            }
        }
    }

    private fun buildMergedSessionNodes(
        meta: DocumentMeta,
        totalPages: Int,
        pageTitles: List<String>,
        loadedSnapshot: Map<Int, List<DocumentNode>>
    ): List<DocumentNode> {
        val emitSheetPlaceholderHeading = meta.isSpreadsheet &&
            !meta.mimeType.contains("csv", ignoreCase = true) &&
            !meta.mimeType.contains("tab-separated", ignoreCase = true) &&
            !meta.name.endsWith(".csv", ignoreCase = true) &&
            !meta.name.endsWith(".tsv", ignoreCase = true)

        val merged = ArrayList<DocumentNode>(totalPages * 3)
        var order = 0
        for (pageNum in 1..totalPages) {
            val pageNodes = loadedSnapshot[pageNum]
            if (pageNodes != null) {
                val firstNode = pageNodes.firstOrNull()
                if (firstNode !is DocumentNode.PageBreak) {
                    merged.add(
                        DocumentNode.PageBreak(
                            readingOrder = order++,
                            pageNumber = pageNum,
                            totalPages = totalPages
                        )
                    )
                }
                for (idx in pageNodes.indices) {
                    val node = pageNodes[idx]
                    val pageOverride = if (idx == 0 && node is DocumentNode.PageBreak) pageNum else null
                    val totalOverride = if (node is DocumentNode.PageBreak) totalPages else null
                    merged.add(copyNodeWithOrder(node, order++, pageOverride, totalOverride))
                }
            } else {
                merged.add(
                    DocumentNode.PageBreak(
                        readingOrder = order++,
                        pageNumber = pageNum,
                        totalPages = totalPages
                    )
                )
                if (emitSheetPlaceholderHeading) {
                    val title = pageTitles.getOrNull(pageNum - 1)?.trim()
                    if (!title.isNullOrBlank()) {
                        val headingText = if (title.startsWith("Sheet:", ignoreCase = true)) {
                            title
                        } else {
                            "Sheet: $title"
                        }
                        merged.add(
                            DocumentNode.Heading(
                                readingOrder = order++,
                                text = headingText,
                                level = 1,
                                isBold = true
                            )
                        )
                    }
                }
                merged.add(
                    DocumentNode.Paragraph(
                        readingOrder = order++,
                        text = "Loading page $pageNum..."
                    )
                )
            }
        }
        return merged
    }

    private fun detachAndScheduleCloseSession(useAppScope: Boolean = false): Job? {
        sessionGeneration.incrementAndGet()
        val prevLoadJob = documentLoadJob
        documentLoadJob = null
        prevLoadJob?.cancel()

        val prevPageJobs = synchronized(activePageJobs) {
            val copy = activePageJobs.toList()
            activePageJobs.clear()
            copy
        }
        prevPageJobs.forEach { it.cancel() }

        val sessionToClose = activeSession
        activeSession = null
        activeSessionMeta = null
        activeSessionTotalPages = 1
        activeSessionPageTitles = emptyList()
        activeSessionTocOutline = emptyList()
        loadedPageNodes.clear()
        inFlightPages.clear()
        pageLoadJobs.clear()

        if (sessionToClose == null && prevLoadJob == null && prevPageJobs.isEmpty()) {
            return null
        }

        val scope = if (useAppScope) {
            CoroutineScope(SupervisorJob() + ioDispatcher)
        } else {
            viewModelScope
        }
        return scope.launch {
            withContext(NonCancellable + ioDispatcher) {
                prevLoadJob?.let { runCatching { it.join() } }
                prevPageJobs.forEach { job -> runCatching { job.join() } }
                if (sessionToClose != null) {
                    sessionMutex.withLock {
                        runCatching { sessionToClose.close() }
                    }
                }
            }
        }
    }

    private suspend fun closeSessionUnattached(session: DocumentSession?) {
        if (session == null) return
        withContext(NonCancellable + ioDispatcher) {
            sessionMutex.withLock {
                runCatching { session.close() }
            }
        }
    }

    private fun copyNodeWithOrder(
        node: DocumentNode,
        readingOrder: Int,
        pageNumberOverride: Int? = null,
        totalPagesOverride: Int? = null
    ): DocumentNode = when (node) {
        is DocumentNode.PageBreak -> node.copy(
            readingOrder = readingOrder,
            pageNumber = pageNumberOverride ?: node.pageNumber,
            totalPages = totalPagesOverride ?: node.totalPages
        )
        is DocumentNode.Heading -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Paragraph -> node.copy(readingOrder = readingOrder)
        is DocumentNode.ListItem -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Link -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Image -> node.copy(readingOrder = readingOrder)
        is DocumentNode.Table -> node.copy(readingOrder = readingOrder)
    }

    private fun ensurePageBreaks(nodes: List<DocumentNode>, meta: DocumentMeta): List<DocumentNode> {
        if (nodes.isEmpty()) return emptyList()
        val hasExplicitBreaks = nodes.any { it is DocumentNode.PageBreak }
        if (hasExplicitBreaks) {
            // Already has page breaks (PDF / paged streams)
            val totalPages = nodes.filterIsInstance<DocumentNode.PageBreak>()
                .maxOfOrNull { it.totalPages.coerceAtLeast(it.pageNumber) } ?: 1
            var currentOrder = 0
            return nodes.map { node ->
                copyNodeWithOrder(
                    node = node,
                    readingOrder = currentOrder++,
                    totalPagesOverride = if (node is DocumentNode.PageBreak) totalPages else null
                )
            }
        }

        if (meta.mimeType.contains("pdf", ignoreCase = true)) {
            // 1-page PDF without explicit break emitted
            var currentOrder = 0
            val result = mutableListOf<DocumentNode>()
            result.add(DocumentNode.PageBreak(readingOrder = currentOrder++, pageNumber = 1, totalPages = 1))
            nodes.forEach { node ->
                result.add(
                    copyNodeWithOrder(
                        node = node,
                        readingOrder = currentOrder++,
                        totalPagesOverride = if (node is DocumentNode.PageBreak) 1 else null
                    )
                )
            }
            return result
        }

        // For DOCX without explicit page breaks: calculate virtual pages (~16 nodes per page)
        val nodesPerPage = 16
        if (nodes.size <= nodesPerPage) {
            var order = 0
            return nodes.map { copyNodeWithOrder(it, order++) }
        }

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
            result.add(copyNodeWithOrder(node, order++))
        }
        return result
    }

    /**
     * Resets the viewer to the idle state.
     */
    fun reset() {
        cancelSpeechForDocumentChange()
        detachAndScheduleCloseSession()
        clearSearch()
        _readingCursor.value = ReadingCursorState()
        _uiState.value = DocumentUiState.Idle
    }

    /**
     * Immediately transitions the viewer to loading state with document name.
     */
    fun setLoading(documentName: String) {
        cancelSpeechForDocumentChange()
        detachAndScheduleCloseSession()
        clearSearch()
        _readingCursor.value = ReadingCursorState()
        _uiState.value = DocumentUiState.Loading(
            documentName = documentName,
            documentGeneration = sessionGeneration.get()
        )
    }

    /**
     * Explicitly sets an error state when document opening fails.
     */
    fun setError(message: String, cause: Throwable? = null) {
        cancelSpeechForDocumentChange()
        detachAndScheduleCloseSession()
        clearSearch()
        _readingCursor.value = ReadingCursorState()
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
        searchJob?.cancel()
        detachAndScheduleCloseSession(useAppScope = true)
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
    val timestamp: Long = System.currentTimeMillis(),
    val pageNumber: Int = 1,
    val pageNodeOffset: Int = -1
)
