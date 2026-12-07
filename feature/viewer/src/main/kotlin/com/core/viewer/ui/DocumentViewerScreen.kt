package com.core.viewer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import com.core.viewer.ui.navigation.TtsBottomBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.core.model.DocumentNode
import com.core.viewer.CursorSource
import com.core.viewer.DocumentUiState
import com.core.viewer.DocumentViewerViewModel
import com.core.viewer.ui.nodes.HeadingNodeItem
import com.core.viewer.ui.nodes.ParagraphNodeItem
import com.core.viewer.ui.nodes.TableNodeItem
import com.core.viewer.ui.nodes.ListNodeItem
import com.core.viewer.ui.nodes.LinkNodeItem
import com.core.viewer.ui.nodes.ImageNodeItem
import com.core.viewer.ui.nodes.readingCursorHighlight
import com.core.viewer.ui.search.SearchTopBar
import com.core.viewer.ui.toc.TableOfContentsDrawer
import com.core.viewer.ui.toc.TocItem
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.core.viewer.ui.navigation.DocumentNavigationBar
import com.core.viewer.ui.navigation.FastScrollScrubber
import com.core.viewer.ui.navigation.GoToPageDialog
import com.core.viewer.ui.nodes.PageBreakItem
import com.core.viewer.ui.nodes.ReaderListEntry
import com.core.viewer.ui.nodes.TableDisplayMode
import com.core.viewer.ui.nodes.TableInteractiveViewer
import com.core.viewer.ui.nodes.TableReaderBanner
import com.core.viewer.ui.nodes.TableReaderColumnCard
import com.core.viewer.ui.nodes.TableReaderGridRow
import com.core.viewer.ui.nodes.TableReaderLinearRowCard
import com.core.viewer.ui.nodes.lazyIndexForNode
import com.core.viewer.ui.nodes.nextMode
import com.core.viewer.ui.nodes.nodeIndexAtLazy
import com.core.viewer.ui.nodes.readerListEntries
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import android.content.Intent
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Main Screen for CORE Document Viewer.
 * Features:
 * 1. Interactive Table of Contents Drawer with jump-to-section smooth scrolling.
 * 2. Accessibility Font Zoom / Size Scaling (0.8x to 1.8x).
 * 3. In-Document Keyword Search with match counters and navigation.
 * 4. Strictly enforces memory safety (LazyColumn) and TalkBack 1:1 semantic mapping.
 * 5. Reading position continuous restore & tracking.
 * 6. Custom accessibility actions: Read from here, Copy section, Share section.
 */
@OptIn(ExperimentalMaterial3Api::class, kotlinx.coroutines.FlowPreview::class)
@Composable
fun DocumentViewerScreen(
    viewModel: DocumentViewerViewModel,
    onSelectDocumentClick: () -> Unit,
    onLoadDemoDocxClick: () -> Unit = {},
    onNavigateUp: () -> Unit = {},
    scrollToIndex: Int? = null,
    scrollTargetPage: Int? = null,
    scrollTargetPageOffset: Int = -1,
    scrollTargetSnippet: String? = null,
    scrollRequestToken: Long = 0L,
    onScrollToHandled: (() -> Unit)? = null,
    initialNodeIndex: Int? = null,
    initialPageNumber: Int? = null,
    initialPageOffset: Int = -1,
    seekStep: Int = 1,
    onBookmarkAdded: ((String) -> Unit)? = null,
    onSpeechEnabledChange: ((Boolean) -> Unit)? = null,
    onSaveBookmark: ((nodeIndex: Int, snippet: String) -> Unit)? = null,
    onReadingPositionChanged: ((nodeIndex: Int, page: Int) -> Unit)? = null,
    onGrantStoragePermissionClick: () -> Unit = {},
    listState: LazyListState? = null,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val readingCursor by viewModel.readingCursor.collectAsStateWithLifecycle()
    val fontScale by viewModel.fontScale.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchMatches by viewModel.searchMatches.collectAsStateWithLifecycle()
    val currentMatchIndex by viewModel.currentMatchIndex.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()

    val activeGeneration = when (val state = uiState) {
        is DocumentUiState.Success -> state.documentGeneration
        is DocumentUiState.Loading -> state.documentGeneration
        else -> 0L
    }
    val internalListState = rememberSaveable(activeGeneration, saver = LazyListState.Saver) {
        LazyListState()
    }
    val activeListState = listState ?: internalListState

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    var isSearchActive by remember { mutableStateOf(false) }
    var showGoToPageDialog by remember { mutableStateOf(false) }

    // Intercept back gesture if Table of Contents drawer is open
    BackHandler(enabled = drawerState.isOpen) {
        coroutineScope.launch { drawerState.close() }
    }

    // Stop TTS when leaving the reader screen
    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopTts()
        }
    }

    val playPauseFocusRequester = remember { FocusRequester() }

    // Automatically focus on Play/Pause control when TTS player controls are activated
    LaunchedEffect(ttsState.isEnabled) {
        if (ttsState.isEnabled) {
            delay(150)
            try {
                playPauseFocusRequester.requestFocus()
            } catch (_: Exception) {
                delay(150)
                try {
                    playPauseFocusRequester.requestFocus()
                } catch (_: Exception) {}
            }
        }
    }

    var isFollowingSpeech by remember(activeGeneration) { mutableStateOf(true) }
    var manualScrollVersion by remember(activeGeneration) { mutableLongStateOf(0L) }
    val latestTtsState by rememberUpdatedState(ttsState)

    // Track ONLY manual UserInput drags so programmatic animateScrollToItem and TalkBack never break auto-scroll
    val userScrollConnection = remember(activeGeneration) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    manualScrollVersion++
                    val tts = latestTtsState
                    if (tts.isSpeaking || tts.isPaused || tts.isBuffering) {
                        isFollowingSpeech = false
                    }
                }
                return Offset.Zero
            }
        }
    }

    val nodes = (uiState as? DocumentUiState.Success)?.nodes ?: emptyList()
    var tableDisplayModes by remember(activeGeneration) {
        mutableStateOf<Map<Int, TableDisplayMode>>(emptyMap())
    }
    val readerEntries = remember(nodes, tableDisplayModes) {
        readerListEntries(nodes, tableDisplayModes)
    }
    val isSpreadsheet = (uiState as? DocumentUiState.Success)?.meta?.isSpreadsheet == true

    // Auto-scroll reading canvas whenever the active spoken item is not comfortably inside the safe viewport
    LaunchedEffect(ttsState.currentReadingIndex, ttsState.isSpeaking, isFollowingSpeech, readerEntries) {
        if (ttsState.isSpeaking && ttsState.currentReadingIndex >= 0 && isFollowingSpeech && readerEntries.isNotEmpty()) {
            val targetLazyIndex = lazyIndexForNode(readerEntries, ttsState.currentReadingIndex)
            if (!isLazyItemComfortablyVisible(activeListState.layoutInfo, targetLazyIndex)) {
                try {
                    activeListState.animateScrollToItem(targetLazyIndex)
                } catch (_: Exception) {}
            }
        }
    }

    // Spreadsheets do not use speech/TTS player
    LaunchedEffect(isSpreadsheet) {
        if (isSpreadsheet && ttsState.isEnabled) {
            viewModel.toggleTts(false)
        }
    }

    val handleCopySection: (String) -> Unit = { text ->
        clipboardManager.setText(AnnotatedString(text))
        onBookmarkAdded?.invoke("Copied section to clipboard")
    }

    val handleShareSection: (String) -> Unit = { text ->
        try {
            val sendIntent = Intent().apply {
                action = Intent.ACTION_SEND
                putExtra(Intent.EXTRA_TEXT, text)
                type = "text/plain"
            }
            val shareIntent = Intent.createChooser(sendIntent, "Share Section")
            context.startActivity(shareIntent)
        } catch (_: Exception) {}
    }

    val pageStartIndices = remember(nodes) {
        buildPageStartIndices(nodes)
    }

    val sortedPageEntries = remember(pageStartIndices) {
        pageStartIndices.entries.sortedBy { it.value }
    }

    val totalPages = remember(uiState) {
        (uiState as? DocumentUiState.Success)?.totalPages ?: 1
    }

    val activeDocumentMeta = (uiState as? DocumentUiState.Success)?.meta
    val activeDocKey = activeDocumentMeta?.documentId ?: activeDocumentMeta?.name
    var initialRestoreCompleted by remember(activeGeneration) { mutableStateOf(false) }
    var lastHandledScrollIndex by remember { mutableStateOf<Int?>(null) }
    var lastHandledScrollToken by remember { mutableLongStateOf(-1L) }

    suspend fun jumpToResolvedTarget(
        targetPage: Int?,
        pageOffset: Int = -1,
        snippet: String? = null,
        fallbackNodeIndex: Int = 0,
        smoothIfClose: Boolean = true
    ): Int {
        manualScrollVersion = 0L
        isFollowingSpeech = true
        if (targetPage != null && targetPage > 0) {
            viewModel.awaitPageLoaded(targetPage)
        }
        val latestSuccess = viewModel.uiState.value as? DocumentUiState.Success ?: return fallbackNodeIndex
        val latestNodes = latestSuccess.nodes
        if (latestNodes.isEmpty()) return 0
        val latestEntries = readerListEntries(latestNodes, tableDisplayModes)
        val latestPageStarts = buildPageStartIndices(latestNodes)
        val latestSortedPages = latestPageStarts.entries.sortedBy { it.value }
        val resolvedIdx = when {
            targetPage != null && targetPage > 0 && (pageOffset >= 0 || !snippet.isNullOrBlank()) -> {
                viewModel.resolveNodeIndexForAnchor(
                    nodes = latestNodes,
                    pageNumber = targetPage,
                    pageNodeOffset = pageOffset,
                    fallbackNodeIndex = fallbackNodeIndex,
                    snippet = snippet
                )
            }
            targetPage != null && targetPage > 0 && fallbackNodeIndex <= 0 -> {
                getPageStartNodeIndex(targetPage, latestSuccess.totalPages, latestNodes, latestPageStarts)
            }
            targetPage != null && targetPage > 0 -> {
                viewModel.resolveNodeIndexForAnchor(
                    nodes = latestNodes,
                    pageNumber = targetPage,
                    pageNodeOffset = pageOffset,
                    fallbackNodeIndex = fallbackNodeIndex,
                    snippet = snippet
                )
            }
            else -> fallbackNodeIndex.coerceIn(0, latestNodes.lastIndex)
        }
        val resolvedPage = targetPage?.coerceIn(1, latestSuccess.totalPages.coerceAtLeast(1))
            ?: pageForNodeIndex(resolvedIdx, latestSortedPages)
        val targetLazy = lazyIndexForNode(latestEntries, resolvedIdx)
        viewModel.updateReadingCursor(resolvedIdx, resolvedPage, CursorSource.JUMP)
        if (smoothIfClose && kotlin.math.abs(targetLazy - activeListState.firstVisibleItemIndex) <= 15) {
            try {
                activeListState.animateScrollToItem(targetLazy)
            } catch (_: Exception) {
                activeListState.scrollToItem(targetLazy)
            }
        } else {
            activeListState.scrollToItem(targetLazy)
        }
        return resolvedIdx
    }

    // One-time restoration when a document generation is initially loaded
    LaunchedEffect(activeGeneration, nodes.isNotEmpty()) {
        if (nodes.isNotEmpty()) {
            if (viewModel.markGenerationRestored(activeGeneration)) {
                if (scrollToIndex != null || (scrollTargetPage != null && scrollTargetPage > 0)) {
                    jumpToResolvedTarget(
                        targetPage = scrollTargetPage,
                        pageOffset = scrollTargetPageOffset,
                        snippet = scrollTargetSnippet,
                        fallbackNodeIndex = scrollToIndex ?: 0,
                        smoothIfClose = false
                    )
                    lastHandledScrollToken = scrollRequestToken
                    lastHandledScrollIndex = null
                    onScrollToHandled?.invoke()
                } else if (
                    (initialNodeIndex != null && initialNodeIndex > 0) ||
                    (initialPageNumber != null && initialPageNumber > 1)
                ) {
                    jumpToResolvedTarget(
                        targetPage = initialPageNumber,
                        pageOffset = initialPageOffset,
                        fallbackNodeIndex = initialNodeIndex ?: 0,
                        smoothIfClose = false
                    )
                }
            }
            initialRestoreCompleted = true
        }
    }

    // Handle targeted scrolls (e.g. from bookmarks or library selection), including repeat jumps to same index
    LaunchedEffect(scrollToIndex, scrollTargetPage, scrollRequestToken, activeGeneration, nodes.isNotEmpty()) {
        if (
            (scrollToIndex != null || (scrollTargetPage != null && scrollTargetPage > 0)) &&
            nodes.isNotEmpty() &&
            (scrollToIndex != lastHandledScrollIndex || scrollRequestToken != lastHandledScrollToken)
        ) {
            lastHandledScrollIndex = scrollToIndex
            lastHandledScrollToken = scrollRequestToken
            jumpToResolvedTarget(
                targetPage = scrollTargetPage,
                pageOffset = scrollTargetPageOffset,
                snippet = scrollTargetSnippet,
                fallbackNodeIndex = scrollToIndex ?: 0,
                smoothIfClose = true
            )
            lastHandledScrollIndex = null
            onScrollToHandled?.invoke()
        }
    }

    // Keep unified cursor synced with active TTS reading index
    LaunchedEffect(ttsState.currentReadingIndex, ttsState.isSpeaking, ttsState.isPaused, sortedPageEntries) {
        if ((ttsState.isSpeaking || ttsState.isPaused) && ttsState.currentReadingIndex >= 0 && nodes.isNotEmpty()) {
            val idx = ttsState.currentReadingIndex.coerceIn(0, nodes.lastIndex)
            val page = pageForNodeIndex(idx, sortedPageEntries)
            viewModel.updateReadingCursor(idx, page, CursorSource.TTS)
        }
    }

    val dominantLazyIndex by remember(activeListState) {
        derivedStateOf {
            dominantViewportLazyIndex(activeListState.layoutInfo, activeListState.firstVisibleItemIndex)
        }
    }
    val dominantNodeIndex by remember(readerEntries, activeListState) {
        derivedStateOf {
            nodeIndexAtLazy(readerEntries, dominantLazyIndex)
        }
    }

    // Sync readingCursor on manual drags or when the focused item scrolls out of view
    LaunchedEffect(activeGeneration, manualScrollVersion, dominantNodeIndex, readerEntries) {
        if (nodes.isEmpty()) return@LaunchedEffect
        if (ttsState.isSpeaking || ttsState.isPaused) return@LaunchedEffect
        if (manualScrollVersion > 0L) {
            val page = pageForNodeIndex(dominantNodeIndex, sortedPageEntries)
            viewModel.updateReadingCursor(dominantNodeIndex, page, CursorSource.SCROLL)
            return@LaunchedEffect
        }
        val cursor = readingCursor
        if (cursor.source == CursorSource.SCROLL) {
            val page = pageForNodeIndex(dominantNodeIndex, sortedPageEntries)
            viewModel.updateReadingCursor(dominantNodeIndex, page, CursorSource.SCROLL)
        } else {
            val cursorLazy = lazyIndexForNode(readerEntries, cursor.nodeIndex)
            val visible = activeListState.layoutInfo.visibleItemsInfo.any { it.index == cursorLazy }
            if (!visible && (activeListState.isScrollInProgress || activeListState.firstVisibleItemIndex > 0)) {
                val page = pageForNodeIndex(dominantNodeIndex, sortedPageEntries)
                viewModel.updateReadingCursor(dominantNodeIndex, page, CursorSource.SCROLL)
            }
        }
    }

    val activeCursorNodeIndex: Int? = when {
        nodes.isEmpty() -> null
        (ttsState.isSpeaking || ttsState.isPaused) && ttsState.currentReadingIndex >= 0 ->
            ttsState.currentReadingIndex.coerceIn(0, nodes.lastIndex)
        else -> readingCursor.nodeIndex.coerceIn(0, nodes.lastIndex)
    }

    val effectiveCursorNodeIndex by remember(
        activeCursorNodeIndex,
        dominantNodeIndex,
        ttsState.isSpeaking,
        ttsState.isPaused,
        isFollowingSpeech
    ) {
        derivedStateOf {
            if ((ttsState.isSpeaking || ttsState.isPaused) && !isFollowingSpeech) {
                dominantNodeIndex
            } else {
                activeCursorNodeIndex ?: dominantNodeIndex
            }
        }
    }

    val currentPage by remember(sortedPageEntries, effectiveCursorNodeIndex) {
        derivedStateOf {
            pageForNodeIndex(effectiveCursorNodeIndex, sortedPageEntries)
        }
    }

    // Lazily load current visible page and prefetch the next page during paged sessions
    LaunchedEffect(currentPage, uiState) {
        if (uiState is DocumentUiState.Success) {
            viewModel.ensurePageLoaded(currentPage)
        }
    }

    val headingIndices = remember(nodes) {
        val list = mutableListOf<Pair<Int, String>>()
        nodes.forEachIndexed { index, node ->
            if (node is DocumentNode.Heading) {
                list.add(Pair(index, node.text))
            }
        }
        list
    }

    val currentHeadingText by remember(headingIndices, effectiveCursorNodeIndex) {
        derivedStateOf {
            var result: String? = null
            for (i in headingIndices.indices.reversed()) {
                val item = headingIndices[i]
                if (item.first <= effectiveCursorNodeIndex) {
                    result = item.second
                    break
                }
            }
            result
        }
    }

    // Extract headings for Table of Contents (preferring sessionTocOutline when available)
    val tocItems = remember(uiState, pageStartIndices, totalPages) {
        val success = uiState as? DocumentUiState.Success ?: return@remember emptyList()
        if (success.sessionTocOutline.isNotEmpty()) {
            success.sessionTocOutline.mapIndexed { idx, entry ->
                val clampedPage = entry.pageNumber.coerceIn(1, totalPages.coerceAtLeast(1))
                val pageStartIdx = getPageStartNodeIndex(clampedPage, totalPages, success.nodes, pageStartIndices)
                val targetIdx = findMatchingHeadingOnPage(success.nodes, pageStartIdx, entry.title) ?: pageStartIdx
                TocItem(
                    nodeIndex = targetIdx,
                    heading = DocumentNode.Heading(
                        readingOrder = idx,
                        text = entry.title,
                        level = entry.level.coerceIn(1, 6)
                    )
                )
            }
        } else {
            success.nodes.mapIndexedNotNull { index, node ->
                if (node is DocumentNode.Heading) TocItem(index, node) else null
            }
        }
    }

    // Continuous reading position tracking with lifecycle flush so last position is never lost on exit/pause
    val latestOnReadingPositionChanged by rememberUpdatedState(onReadingPositionChanged)
    var latestObservedPosition by remember(activeDocKey, activeGeneration) { mutableStateOf<Pair<Int, Int>?>(null) }
    var lastFlushedPosition by remember(activeDocKey, activeGeneration) { mutableStateOf<Pair<Int, Int>?>(null) }

    LaunchedEffect(activeDocKey, activeGeneration, readerEntries) {
        if (nodes.isNotEmpty()) {
            snapshotFlow {
                if (!initialRestoreCompleted) {
                    null
                } else {
                    val idx = effectiveCursorNodeIndex.coerceIn(0, nodes.lastIndex)
                    val page = pageForNodeIndex(idx, sortedPageEntries)
                    Pair(idx, page)
                }
            }
                .distinctUntilChanged()
                .collect { pos ->
                    if (pos != null) {
                        latestObservedPosition = pos
                    }
                }
        }
    }

    LaunchedEffect(activeDocKey, activeGeneration, readerEntries) {
        if (nodes.isNotEmpty()) {
            snapshotFlow { latestObservedPosition }
                .distinctUntilChanged()
                .debounce(250L)
                .collect { pos ->
                    if (pos != null && pos != lastFlushedPosition) {
                        lastFlushedPosition = pos
                        latestOnReadingPositionChanged?.invoke(pos.first, pos.second)
                    }
                }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, activeDocKey, activeGeneration) {
        fun flushLatestPosition() {
            val pos = latestObservedPosition ?: return
            if (pos != lastFlushedPosition) {
                lastFlushedPosition = pos
                latestOnReadingPositionChanged?.invoke(pos.first, pos.second)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                flushLatestPosition()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flushLatestPosition()
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !isSpreadsheet && uiState is DocumentUiState.Success && tocItems.isNotEmpty(),
        drawerContent = {
            TableOfContentsDrawer(
                headings = tocItems,
                onHeadingClick = { targetIndex ->
                    val targetPage = pageForNodeIndex(targetIndex, sortedPageEntries)
                    val (_, pageOffset) = viewModel.pageAnchorForNode(nodes, targetIndex)
                    val headingTitle = tocItems.firstOrNull { it.nodeIndex == targetIndex }?.heading?.text
                    coroutineScope.launch {
                        drawerState.close()
                        jumpToResolvedTarget(
                            targetPage = targetPage,
                            pageOffset = if (pageOffset > 0) pageOffset else -1,
                            snippet = headingTitle,
                            fallbackNodeIndex = targetIndex,
                            smoothIfClose = true
                        )
                    }
                },
                onCloseClick = {
                    coroutineScope.launch { drawerState.close() }
                }
            )
        }
    ) {
        Scaffold(
            topBar = {
                if (isSearchActive && uiState is DocumentUiState.Success) {
                    SearchTopBar(
                        query = searchQuery,
                        matchCount = searchMatches.size,
                        currentMatchIndex = currentMatchIndex,
                        onQueryChange = { viewModel.updateSearchQuery(it) },
                        onNextMatch = {
                            val nextNodeIdx = viewModel.nextSearchMatch()
                            if (nextNodeIdx != null) {
                                manualScrollVersion = 0L
                                isFollowingSpeech = true
                                val targetPage = pageForNodeIndex(nextNodeIdx, sortedPageEntries)
                                viewModel.ensurePageLoaded(targetPage)
                                viewModel.updateReadingCursor(nextNodeIdx, targetPage, CursorSource.JUMP)
                                coroutineScope.launch { activeListState.animateScrollToItem(lazyIndexForNode(readerEntries, nextNodeIdx)) }
                            }
                        },
                        onPreviousMatch = {
                            val prevNodeIdx = viewModel.previousSearchMatch()
                            if (prevNodeIdx != null) {
                                manualScrollVersion = 0L
                                isFollowingSpeech = true
                                val targetPage = pageForNodeIndex(prevNodeIdx, sortedPageEntries)
                                viewModel.ensurePageLoaded(targetPage)
                                viewModel.updateReadingCursor(prevNodeIdx, targetPage, CursorSource.JUMP)
                                coroutineScope.launch { activeListState.animateScrollToItem(lazyIndexForNode(readerEntries, prevNodeIdx)) }
                            }
                        },
                        onCloseSearch = {
                            isSearchActive = false
                            viewModel.clearSearch()
                        }
                    )
                } else {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onNavigateUp) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Navigate Up to Home"
                                )
                            }
                        },
                        title = {
                            Text(
                                text = when (val state = uiState) {
                                    is DocumentUiState.Success -> state.meta.name
                                    is DocumentUiState.Loading -> "Opening ${state.documentName}..."
                                    else -> "CORE Document Viewer"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        actions = {
                            if (uiState is DocumentUiState.Success) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                    modifier = Modifier
                                        .padding(end = 4.dp)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clickable { showGoToPageDialog = true }
                                        .clearAndSetSemantics {
                                            contentDescription = if (isSpreadsheet) {
                                                "Sheet $currentPage of $totalPages. Double tap to choose sheet"
                                            } else {
                                                "Page $currentPage of $totalPages. Double tap to choose page"
                                            }
                                        }
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    ) {
                                        Text(
                                            text = if (isSpreadsheet) "Sheet $currentPage / $totalPages" else "$currentPage / $totalPages",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                                if (!isSpreadsheet && tocItems.isNotEmpty()) {
                                    IconButton(
                                        onClick = {
                                            coroutineScope.launch { drawerState.open() }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.MenuBook,
                                            contentDescription = "Table of Contents"
                                        )
                                    }
                                }
                                IconButton(onClick = { isSearchActive = true }) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "Search In Document"
                                    )
                                }
                                IconButton(onClick = {
                                    val targetBookmarkNode = effectiveCursorNodeIndex.coerceIn(0, (nodes.size - 1).coerceAtLeast(0))
                                    val snippet = nodes.getOrNull(targetBookmarkNode)?.let { node ->
                                        when (node) {
                                             is DocumentNode.Heading -> node.text
                                             is DocumentNode.Paragraph -> node.text.take(60)
                                             is DocumentNode.ListItem -> node.text.take(60)
                                             is DocumentNode.Link -> node.text
                                             is DocumentNode.Image -> node.contentDescription
                                             is DocumentNode.Table -> "Table (${node.rows.size} rows)"
                                             is DocumentNode.PageBreak -> if (isSpreadsheet) "Sheet ${node.pageNumber} of ${node.totalPages}" else "Page ${node.pageNumber} of ${node.totalPages}"
                                        }
                                    } ?: "Section #$targetBookmarkNode"
                                    viewModel.addBookmark(targetBookmarkNode, snippet)
                                    onSaveBookmark?.invoke(targetBookmarkNode, snippet)
                                    onBookmarkAdded?.invoke("Saved bookmark at Section #$targetBookmarkNode")
                                }) {
                                    Icon(
                                        imageVector = Icons.Default.BookmarkAdd,
                                        contentDescription = "Bookmark Current Section"
                                    )
                                }
                                if (!isSpreadsheet) {
                                    IconButton(
                                        onClick = {
                                            val newEnabled = !ttsState.isEnabled
                                            viewModel.toggleTts(newEnabled)
                                            onSpeechEnabledChange?.invoke(newEnabled)
                                            if (newEnabled) {
                                                onBookmarkAdded?.invoke("Speech enabled")
                                            } else {
                                                onBookmarkAdded?.invoke("Speech disabled")
                                            }
                                        },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .size(48.dp)
                                            .testTag("tts_toggle")
                                    ) {
                                        Icon(
                                            imageVector = if (ttsState.isEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                            contentDescription = if (ttsState.isEnabled) "Turn speech off" else "Turn speech on",
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            }
                        }
                    )
                }
            },
            bottomBar = {
                if (uiState is DocumentUiState.Success && (uiState as DocumentUiState.Success).nodes.isNotEmpty()) {
                    if (!isSpreadsheet && ttsState.isEnabled) {
                        TtsBottomBar(
                            ttsState = ttsState,
                            currentPage = currentPage,
                            totalPages = totalPages,
                            seekStep = seekStep,
                            playPauseFocusRequester = playPauseFocusRequester,
                            onPlayPauseClick = {
                                isFollowingSpeech = true
                                if (ttsState.isBuffering) {
                                    viewModel.pauseTts()
                                } else if (ttsState.isSpeaking) {
                                    viewModel.pauseTts()
                                } else if (ttsState.isPaused) {
                                    viewModel.resumeTts()
                                } else {
                                    viewModel.playTts(effectiveCursorNodeIndex.coerceIn(0, (nodes.size - 1).coerceAtLeast(0)))
                                }
                            },
                            onStopClick = {
                                isFollowingSpeech = true
                                viewModel.stopTts()
                            },
                            onRewindClick = {
                                isFollowingSpeech = true
                                viewModel.rewindTts(seekStep)
                            },
                            onFastForwardClick = {
                                isFollowingSpeech = true
                                viewModel.fastForwardTts(seekStep)
                            },
                            onPrevPageClick = {
                                isFollowingSpeech = true
                                manualScrollVersion = 0L
                                if (nodes.isNotEmpty()) {
                                    val targetPage = if (currentPage > 1) (currentPage - 1) else 1
                                    coroutineScope.launch {
                                        val resolvedIdx = jumpToResolvedTarget(
                                            targetPage = targetPage,
                                            fallbackNodeIndex = 0,
                                            smoothIfClose = true
                                        )
                                        if (ttsState.isSpeaking) {
                                            viewModel.playFromNode(resolvedIdx)
                                        } else if (ttsState.isEnabled) {
                                            viewModel.seekToNode(resolvedIdx)
                                        }
                                    }
                                }
                            },
                            onNextPageClick = {
                                isFollowingSpeech = true
                                manualScrollVersion = 0L
                                if (nodes.isNotEmpty()) {
                                    val targetPage = (currentPage + 1).coerceAtMost(totalPages)
                                    coroutineScope.launch {
                                        val resolvedIdx = jumpToResolvedTarget(
                                            targetPage = targetPage,
                                            fallbackNodeIndex = 0,
                                            smoothIfClose = true
                                        )
                                        if (ttsState.isSpeaking) {
                                            viewModel.playFromNode(resolvedIdx)
                                        } else if (ttsState.isEnabled) {
                                            viewModel.seekToNode(resolvedIdx)
                                        }
                                    }
                                }
                            },
                            onPageBadgeClick = { showGoToPageDialog = true },
                            onCycleRateClick = { viewModel.cycleTtsRate() },
                            onCloseTtsClick = {
                                viewModel.toggleTts(false)
                                onSpeechEnabledChange?.invoke(false)
                                onBookmarkAdded?.invoke("Speech turned off")
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (!isSpreadsheet) {
                        DocumentNavigationBar(
                            currentPage = currentPage,
                            totalPages = totalPages,
                            onPrevPageClick = {
                                isFollowingSpeech = true
                                manualScrollVersion = 0L
                                if (nodes.isNotEmpty()) {
                                    val targetPage = if (currentPage > 1) (currentPage - 1) else 1
                                    coroutineScope.launch {
                                        jumpToResolvedTarget(
                                            targetPage = targetPage,
                                            fallbackNodeIndex = 0,
                                            smoothIfClose = true
                                        )
                                    }
                                }
                            },
                            onNextPageClick = {
                                isFollowingSpeech = true
                                manualScrollVersion = 0L
                                if (nodes.isNotEmpty()) {
                                    val targetPage = (currentPage + 1).coerceAtMost(totalPages)
                                    coroutineScope.launch {
                                        jumpToResolvedTarget(
                                            targetPage = targetPage,
                                            fallbackNodeIndex = 0,
                                            smoothIfClose = true
                                        )
                                    }
                                }
                            },
                            onPageBadgeClick = {
                                showGoToPageDialog = true
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                        )
                    }
                }
            },
            modifier = modifier
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(MaterialTheme.colorScheme.background)
            ) {
                when (val state = uiState) {
                    is DocumentUiState.Idle -> {
                        IdleView(
                            onSelectDocumentClick = onSelectDocumentClick,
                            onLoadDemoDocxClick = onLoadDemoDocxClick,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    is DocumentUiState.Loading -> {
                        LoadingView(
                            documentName = state.documentName,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    is DocumentUiState.Error -> {
                        ErrorView(
                            errorMessage = state.message,
                            onRetryClick = onSelectDocumentClick,
                            onGrantPermissionClick = onGrantStoragePermissionClick,
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    is DocumentUiState.Success -> {
                        if (state.nodes.isEmpty()) {
                            EmptyDocumentView(
                                onSelectDocumentClick = onSelectDocumentClick,
                                modifier = Modifier.align(Alignment.Center)
                            )
                        } else {
                            val sheetLandmarks = remember(state.nodes) {
                                val list = mutableListOf<Pair<String, Int>>()
                                state.nodes.forEachIndexed { index, node ->
                                    if (node is DocumentNode.Heading && node.level == 1 && node.text.startsWith("Sheet: ", ignoreCase = true)) {
                                        val name = node.text.substringAfter(": ").trim()
                                        list.add(name to index)
                                    }
                                }
                                list
                            }

                            Column(modifier = Modifier.fillMaxSize()) {
                                if (sheetLandmarks.size > 1) {
                                    val activeSheetIdx = remember(effectiveCursorNodeIndex, sheetLandmarks) {
                                        val match = sheetLandmarks.indexOfLast { it.second <= effectiveCursorNodeIndex }
                                        if (match >= 0) match else 0
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        tonalElevation = 2.dp,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        ScrollableTabRow(
                                            selectedTabIndex = activeSheetIdx,
                                            edgePadding = 12.dp,
                                            divider = {},
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("sheet_switcher_tabs")
                                        ) {
                                            sheetLandmarks.forEachIndexed { sIdx, (sheetName, nodeIdx) ->
                                                val isSelected = sIdx == activeSheetIdx
                                                Tab(
                                                    selected = isSelected,
                                                    onClick = {
                                                        val targetPage = pageForNodeIndex(nodeIdx, sortedPageEntries)
                                                        val (_, pageOffset) = viewModel.pageAnchorForNode(nodes, nodeIdx)
                                                        coroutineScope.launch {
                                                            val resolvedIdx = jumpToResolvedTarget(
                                                                targetPage = targetPage,
                                                                pageOffset = pageOffset,
                                                                snippet = "Sheet: $sheetName",
                                                                fallbackNodeIndex = nodeIdx,
                                                                smoothIfClose = true
                                                            )
                                                            if (ttsState.isEnabled) {
                                                                viewModel.seekToNode(resolvedIdx)
                                                            }
                                                        }
                                                    },
                                                    text = {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Default.GridOn,
                                                                contentDescription = null,
                                                                modifier = Modifier.size(16.dp)
                                                            )
                                                            Text(
                                                                text = sheetName,
                                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    },
                                                    modifier = Modifier
                                                        .defaultMinSize(minHeight = 48.dp)
                                                        .semantics {
                                                            contentDescription = "Sheet ${sIdx + 1} of ${sheetLandmarks.size}: $sheetName" + (if (isSelected) ", selected" else "")
                                                        }
                                                )
                                            }
                                        }
                                    }
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    val showScrubber = readerEntries.size > 5
                                    DocumentNodesList(
                                        nodes = state.nodes,
                                        readerEntries = readerEntries,
                                        listState = activeListState,
                                        fontScale = fontScale,
                                        searchQuery = searchQuery,
                                        activeCursorNodeIndex = activeCursorNodeIndex,
                                        onNodeFocused = { focusedIdx ->
                                            manualScrollVersion = 0L
                                            val page = pageForNodeIndex(focusedIdx, sortedPageEntries)
                                            viewModel.updateReadingCursor(focusedIdx, page, CursorSource.TALKBACK_FOCUS)
                                        },
                                        reserveScrubberPadding = showScrubber,
                                        userScrollConnection = userScrollConnection,
                                        onToggleTableDisplayMode = { tableNodeIndex ->
                                            val currentMode = tableDisplayModes[tableNodeIndex] ?: TableDisplayMode.GRID
                                            tableDisplayModes = tableDisplayModes + (tableNodeIndex to currentMode.nextMode())
                                        },
                                        onReadFromHere = { idx ->
                                            isFollowingSpeech = true
                                            manualScrollVersion = 0L
                                            viewModel.playFromNode(idx)
                                        },
                                        onCopySection = handleCopySection,
                                        onShareSection = handleShareSection,
                                        modifier = Modifier.fillMaxSize()
                                    )

                                    // High-performance vertical scrubber with live position pill
                                    FastScrollScrubber(
                                        totalItems = readerEntries.size.coerceAtLeast(1),
                                        firstVisibleIndex = dominantLazyIndex,
                                        currentPage = currentPage,
                                        totalPages = totalPages,
                                        currentHeading = currentHeadingText,
                                        onScrollToFraction = { fraction ->
                                            val last = (readerEntries.size - 1).coerceAtLeast(0)
                                            val targetLazyIndex = (fraction * last).roundToInt().coerceIn(0, last)
                                            val targetNodeIndex = nodeIndexAtLazy(readerEntries, targetLazyIndex)
                                            val targetPage = pageForNodeIndex(targetNodeIndex, sortedPageEntries)
                                            manualScrollVersion++
                                            if (ttsState.isSpeaking || ttsState.isPaused || ttsState.isBuffering) {
                                                isFollowingSpeech = false
                                            }
                                            viewModel.updateReadingCursor(targetNodeIndex, targetPage, CursorSource.SCROLL)
                                            coroutineScope.launch {
                                                activeListState.scrollToItem(targetLazyIndex)
                                            }
                                        },
                                        modifier = Modifier.align(Alignment.CenterEnd)
                                    )

                                    if ((ttsState.isSpeaking || ttsState.isPaused) && !isFollowingSpeech && ttsState.currentReadingIndex >= 0) {
                                        Surface(
                                            onClick = {
                                                isFollowingSpeech = true
                                                val targetLazy = lazyIndexForNode(readerEntries, ttsState.currentReadingIndex)
                                                coroutineScope.launch {
                                                    try {
                                                        activeListState.animateScrollToItem(targetLazy)
                                                    } catch (_: Exception) {}
                                                }
                                            },
                                            shape = RoundedCornerShape(24.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shadowElevation = 6.dp,
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .padding(bottom = 16.dp)
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("follow_speech_chip")
                                                .semantics {
                                                    contentDescription = "Follow speech. Double tap to return to active spoken section"
                                                }
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    text = "Follow speech",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showGoToPageDialog && uiState is DocumentUiState.Success) {
        GoToPageDialog(
            currentPage = currentPage,
            totalPages = totalPages,
            onPageSelected = { selectedPage ->
                isFollowingSpeech = true
                manualScrollVersion = 0L
                if (nodes.isNotEmpty()) {
                    coroutineScope.launch {
                        val resolvedIdx = jumpToResolvedTarget(
                            targetPage = selectedPage,
                            fallbackNodeIndex = 0,
                            smoothIfClose = false
                        )
                        if (ttsState.isSpeaking) {
                            viewModel.playFromNode(resolvedIdx)
                        } else if (ttsState.isEnabled) {
                            viewModel.seekToNode(resolvedIdx)
                        }
                    }
                }
            },
            onDismissRequest = { showGoToPageDialog = false },
            isSpreadsheet = isSpreadsheet
        )
    }
}

/**
 * Renders document nodes exclusively via [LazyColumn] to enforce memory safety.
 */
@Composable
private fun DocumentNodesList(
    nodes: List<DocumentNode>,
    readerEntries: List<ReaderListEntry>,
    listState: LazyListState,
    fontScale: Float,
    searchQuery: String,
    activeCursorNodeIndex: Int? = null,
    onNodeFocused: (Int) -> Unit = {},
    reserveScrubberPadding: Boolean = false,
    userScrollConnection: NestedScrollConnection? = null,
    onToggleTableDisplayMode: (Int) -> Unit = {},
    onReadFromHere: (Int) -> Unit = {},
    onCopySection: (String) -> Unit = {},
    onShareSection: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (nodes.isEmpty()) return
    var inspecting by remember { mutableStateOf<Triple<DocumentNode.Table, Int, Int>?>(null) }
    val tableScrollStates = remember(nodes) { HashMap<Int, ScrollState>() }
    // A one-line page cannot move to the top unless there is a screen of space after it.
    // Without that space, Go to Page 100 stops on an earlier page that still fills the screen.
    val density = LocalDensity.current
    val viewportHeight = listState.layoutInfo.viewportSize.height
    val bottomPadding = if (viewportHeight > 0) {
        with(density) { viewportHeight.toDp() }
    } else {
        24.dp
    }
    val listModifier = if (userScrollConnection != null) {
        modifier.nestedScroll(userScrollConnection)
    } else {
        modifier
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(
            top = 12.dp,
            bottom = bottomPadding,
            end = if (reserveScrubberPadding) 44.dp else 0.dp
        ),
        modifier = listModifier
    ) {
        itemsIndexed(
            items = readerEntries,
            key = { _, entry ->
                when (entry) {
                    is ReaderListEntry.Block -> "${entry.node.javaClass.simpleName}_${entry.node.readingOrder}_${entry.nodeIndex}"
                    is ReaderListEntry.TableBanner -> "table_banner_${entry.nodeIndex}"
                    is ReaderListEntry.TableRowEntry -> "table_row_${entry.nodeIndex}_${entry.rowIndex}"
                    is ReaderListEntry.TableColumnEntry -> "table_col_${entry.nodeIndex}_${entry.columnIndex}"
                }
            }
        ) { _, entry ->
            when (entry) {
                is ReaderListEntry.TableBanner -> {
                    TableReaderBanner(
                        table = entry.table,
                        rowCount = entry.rowCount,
                        columnCount = entry.columnCount,
                        displayMode = entry.displayMode,
                        onCycleDisplayMode = { onToggleTableDisplayMode(entry.nodeIndex) },
                        onInspect = { inspecting = Triple(entry.table, 0, 0) },
                        isActiveCursor = activeCursorNodeIndex == entry.nodeIndex,
                        onFocused = { onNodeFocused(entry.nodeIndex) }
                    )
                }
                is ReaderListEntry.TableRowEntry -> {
                    when (entry.displayMode) {
                        TableDisplayMode.GRID -> {
                            val sharedScrollState = tableScrollStates.getOrPut(entry.nodeIndex) { ScrollState(0) }
                            TableReaderGridRow(
                                entry = entry,
                                sharedScrollState = sharedScrollState,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                onInspectCell = { row, column ->
                                    inspecting = Triple(entry.table, row, column)
                                },
                                onFocused = { onNodeFocused(entry.nodeIndex) }
                            )
                        }
                        TableDisplayMode.ROW_WISE -> {
                            TableReaderLinearRowCard(
                                entry = entry,
                                fontScale = fontScale,
                                onInspectRow = { row ->
                                    inspecting = Triple(entry.table, row, 0)
                                },
                                onFocused = { onNodeFocused(entry.nodeIndex) }
                            )
                        }
                        TableDisplayMode.COLUMN_WISE -> Unit
                    }
                }
                is ReaderListEntry.TableColumnEntry -> {
                    TableReaderColumnCard(
                        header = entry.header,
                        valuesSummary = entry.valuesSummary,
                        columnIndex = entry.columnIndex,
                        columnCount = entry.columnCount,
                        fontScale = fontScale,
                        onInspectColumn = { col ->
                            inspecting = Triple(entry.table, 0, col)
                        },
                        onFocused = { onNodeFocused(entry.nodeIndex) }
                    )
                }
                is ReaderListEntry.Block -> {
                    val index = entry.nodeIndex
                    val node = entry.node
                    val isActiveCursor = activeCursorNodeIndex == index
                    val notifyFocused = { onNodeFocused(index) }
                    when (node) {
                        is DocumentNode.Heading -> {
                            HeadingNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                onReadFromHere = { onReadFromHere(index) },
                                onCopyText = { onCopySection(node.text) },
                                onShareText = { onShareSection(node.text) },
                                isActiveCursor = isActiveCursor,
                                onFocused = notifyFocused
                            )
                        }
                        is DocumentNode.Paragraph -> {
                            ParagraphNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                onReadFromHere = { onReadFromHere(index) },
                                onCopyText = { onCopySection(node.text) },
                                onShareText = { onShareSection(node.text) },
                                isActiveCursor = isActiveCursor,
                                onFocused = notifyFocused
                            )
                        }
                        is DocumentNode.ListItem -> {
                            ListNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                isActiveCursor = isActiveCursor,
                                onFocused = notifyFocused
                            )
                        }
                        is DocumentNode.Link -> {
                            LinkNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                isActiveCursor = isActiveCursor,
                                onFocused = notifyFocused
                            )
                        }
                        is DocumentNode.Image -> {
                            ImageNodeItem(
                                node = node,
                                fontScale = fontScale,
                                isActiveCursor = isActiveCursor,
                                onFocused = notifyFocused
                            )
                        }
                        is DocumentNode.Table -> {
                            TableNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery
                            )
                        }
                        is DocumentNode.PageBreak -> {
                            PageBreakItem(
                                node = node,
                                fontScale = fontScale,
                                modifier = Modifier.readingCursorHighlight(
                                    isActiveCursor = isActiveCursor,
                                    onFocused = notifyFocused
                                )
                            )
                        }
                    }
                }
            }
        }
    }
    val request = inspecting
    if (request != null) {
        TableInteractiveViewer(
            table = request.first,
            initialRow = request.second,
            initialCol = request.third,
            fontScale = fontScale,
            onDismissRequest = { inspecting = null }
        )
    }
}

@Composable
private fun IdleView(
    onSelectDocumentClick: () -> Unit,
    onLoadDemoDocxClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Description,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Document reader",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Open a document to start reading. Headings, tables, and lists stay in order for TalkBack.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onSelectDocumentClick,
            modifier = Modifier.fillMaxWidth(0.85f)
        ) {
            Icon(Icons.Default.FileOpen, contentDescription = null)
            Spacer(modifier = Modifier.size(8.dp))
            Text("Select Document File")
        }
    }
}

@Composable
private fun LoadingView(
    documentName: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator()
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Opening:\n$documentName",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ErrorView(
    errorMessage: String,
    onRetryClick: () -> Unit,
    onGrantPermissionClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isPermissionIssue = errorMessage.contains("permission", ignoreCase = true) ||
        errorMessage.contains("SecurityException", ignoreCase = true) ||
        errorMessage.contains("requires permission", ignoreCase = true) ||
        errorMessage.contains("access", ignoreCase = true)

    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Default.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(56.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Could not open this document",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(20.dp))
        if (isPermissionIssue) {
            Button(
                onClick = onGrantPermissionClick,
                modifier = Modifier.fillMaxWidth(0.85f)
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text("Grant Storage Permission")
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onRetryClick,
                modifier = Modifier.fillMaxWidth(0.85f)
            ) {
                Text("Select Another Document")
            }
        } else {
            Button(
                onClick = onRetryClick,
                modifier = Modifier.fillMaxWidth(0.85f)
            ) {
                Text("Select Another Document")
            }
        }
    }
}

@Composable
private fun EmptyDocumentView(
    onSelectDocumentClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .testTag("empty_document_view")
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Description,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(64.dp)
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "No text to read",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "This file has no text to read. If it is a picture or a scanned PDF, open Scan and choose the file.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onSelectDocumentClick,
            modifier = Modifier.fillMaxWidth(0.85f)
        ) {
            Icon(Icons.Default.FileOpen, contentDescription = null)
            Spacer(modifier = Modifier.size(8.dp))
            Text("Select Another Document")
        }
    }
}

/**
 * Resolves the starting node index for a given page gracefully, avoiding crashes
 * or jumping to the end of the document if a page break node is missing.
 */
private fun getPageStartNodeIndex(
    page: Int,
    totalPages: Int,
    nodes: List<DocumentNode>,
    pageStartIndices: Map<Int, Int>
): Int {
    if (nodes.isEmpty()) return 0
    val safePage = page.coerceIn(1, totalPages.coerceAtLeast(1))
    // 1. Direct hit in precomputed map
    pageStartIndices[safePage]?.let { return it.coerceIn(0, nodes.size - 1) }

    // 2. Search for the PageBreak node with matching or closest preceding pageNumber
    var bestMatchIndex: Int? = null
    var bestPageDiff = Int.MAX_VALUE
    for (i in nodes.indices) {
        val node = nodes[i]
        if (node is DocumentNode.PageBreak) {
            if (node.pageNumber == safePage) {
                return i
            }
            if (node.pageNumber < safePage) {
                val diff = safePage - node.pageNumber
                if (diff < bestPageDiff) {
                    bestPageDiff = diff
                    bestMatchIndex = i
                }
            }
        }
    }
    if (bestMatchIndex != null) {
        return bestMatchIndex.coerceIn(0, nodes.size - 1)
    }

    // 3. Fallback: linear fractional interpolation across nodes based on page fraction
    if (totalPages > 1) {
        val fraction = (safePage - 1).toFloat() / (totalPages - 1).toFloat()
        return ((nodes.size - 1) * fraction).toInt().coerceIn(0, nodes.size - 1)
    }

    return 0
}

private fun buildPageStartIndices(nodes: List<DocumentNode>): Map<Int, Int> {
    val map = mutableMapOf<Int, Int>()
    map[1] = 0
    nodes.forEachIndexed { index, node ->
        if (node is DocumentNode.PageBreak) {
            map[node.pageNumber] = index
        }
    }
    return map
}

private fun pageForNodeIndex(
    nodeIndex: Int,
    sortedPageEntries: List<Map.Entry<Int, Int>>
): Int {
    var page = 1
    for (i in sortedPageEntries.indices.reversed()) {
        val entry = sortedPageEntries[i]
        if (entry.value <= nodeIndex) {
            page = entry.key
            break
        }
    }
    return page
}

private fun findMatchingHeadingOnPage(
    nodes: List<DocumentNode>,
    pageStartIdx: Int,
    title: String
): Int? {
    val trimmedTitle = title.trim()
    if (trimmedTitle.isEmpty()) return null
    val start = (pageStartIdx + 1).coerceAtLeast(0)
    for (i in start until nodes.size) {
        val node = nodes[i]
        if (node is DocumentNode.PageBreak) break
        if (node is DocumentNode.Heading && node.text.trim().equals(trimmedTitle, ignoreCase = true)) {
            return i
        }
    }
    return null
}

internal fun dominantViewportLazyIndex(
    layoutInfo: LazyListLayoutInfo,
    fallbackIndex: Int = 0
): Int {
    val visibleItems = layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty()) return fallbackIndex

    val viewportStart = layoutInfo.viewportStartOffset
    val viewportEnd = layoutInfo.viewportEndOffset
    val viewportHeight = (viewportEnd - viewportStart).coerceAtLeast(1)

    val focalY = viewportStart + (viewportHeight * 0.33f).toInt()
    val focalItem = visibleItems.firstOrNull { item ->
        focalY >= item.offset && focalY < (item.offset + item.size)
    }
    if (focalItem != null) {
        return focalItem.index
    }

    return visibleItems.maxByOrNull { item ->
        val visibleTop = maxOf(item.offset, viewportStart)
        val visibleBottom = minOf(item.offset + item.size, viewportEnd)
        (visibleBottom - visibleTop).coerceAtLeast(0)
    }?.index ?: fallbackIndex
}

internal fun isLazyItemComfortablyVisible(
    layoutInfo: LazyListLayoutInfo,
    targetLazyIndex: Int
): Boolean {
    val visibleItems = layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty()) return false
    val viewportStart = layoutInfo.viewportStartOffset
    val viewportEnd = layoutInfo.viewportEndOffset
    val viewportHeight = (viewportEnd - viewportStart).coerceAtLeast(1)
    val safeTop = viewportStart
    val safeBottom = viewportEnd - (viewportHeight * 0.18f).toInt()
    val item = visibleItems.firstOrNull { it.index == targetLazyIndex } ?: return false
    val itemTop = item.offset
    val itemBottom = item.offset + item.size
    if (itemTop < safeTop) return false
    return itemBottom <= safeBottom || (itemTop <= safeBottom && item.size > (safeBottom - safeTop))
}

