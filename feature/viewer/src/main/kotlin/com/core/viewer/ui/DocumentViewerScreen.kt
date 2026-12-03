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
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.core.model.DocumentNode
import com.core.viewer.DocumentUiState
import com.core.viewer.DocumentViewerViewModel
import com.core.viewer.ui.nodes.HeadingNodeItem
import com.core.viewer.ui.nodes.ParagraphNodeItem
import com.core.viewer.ui.nodes.TableNodeItem
import com.core.viewer.ui.nodes.ListNodeItem
import com.core.viewer.ui.nodes.LinkNodeItem
import com.core.viewer.ui.nodes.ImageNodeItem
import com.core.viewer.ui.search.SearchTopBar
import com.core.viewer.ui.toc.TableOfContentsDrawer
import com.core.viewer.ui.toc.TocItem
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
import com.core.viewer.ui.nodes.TableInteractiveViewer
import com.core.viewer.ui.nodes.TableReaderBanner
import com.core.viewer.ui.nodes.TableReaderCell
import com.core.viewer.ui.nodes.lazyIndexForNode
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
    onScrollToHandled: (() -> Unit)? = null,
    initialNodeIndex: Int? = null,
    seekStep: Int = 1,
    onBookmarkAdded: ((String) -> Unit)? = null,
    onSpeechEnabledChange: ((Boolean) -> Unit)? = null,
    onSaveBookmark: ((nodeIndex: Int, snippet: String) -> Unit)? = null,
    onReadingPositionChanged: ((nodeIndex: Int, page: Int) -> Unit)? = null,
    onGrantStoragePermissionClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val fontScale by viewModel.fontScale.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchMatches by viewModel.searchMatches.collectAsStateWithLifecycle()
    val currentMatchIndex by viewModel.currentMatchIndex.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val listState = rememberLazyListState()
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

    var userInteractedWithScroll by remember { mutableStateOf(false) }

    // When user scrolls manually, pause auto-scroll so list does not fight user gestures
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            userInteractedWithScroll = true
        }
    }

    val nodes = (uiState as? DocumentUiState.Success)?.nodes ?: emptyList()
    val readerEntries = remember(nodes) { readerListEntries(nodes) }
    val isSpreadsheet = (uiState as? DocumentUiState.Success)?.meta?.isSpreadsheet == true

    // Auto-scroll reading canvas to the active TTS reading node only when needed (without fighting manual gestures)
    LaunchedEffect(ttsState.currentReadingIndex, readerEntries) {
        if (ttsState.isSpeaking && ttsState.currentReadingIndex >= 0 && !listState.isScrollInProgress && !userInteractedWithScroll) {
            val visibleNodeIndices = listState.layoutInfo.visibleItemsInfo.map { nodeIndexAtLazy(readerEntries, it.index) }
            if (ttsState.currentReadingIndex !in visibleNodeIndices) {
                listState.animateScrollToItem(lazyIndexForNode(readerEntries, ttsState.currentReadingIndex))
            }
        }
    }

    // Spreadsheets do not use speech/TTS player
    LaunchedEffect(isSpreadsheet) {
        if (isSpreadsheet && ttsState.isEnabled) {
            viewModel.toggleTts(false)
        }
    }

    val activeDocumentMeta = (uiState as? DocumentUiState.Success)?.meta
    var initialPositionRestored by remember(activeDocumentMeta) { mutableStateOf(false) }
    var lastHandledScrollIndex by remember { mutableStateOf<Int?>(null) }

    // One-time restoration when document is initially loaded
    LaunchedEffect(nodes, activeDocumentMeta) {
        if (nodes.isNotEmpty() && !initialPositionRestored) {
            initialPositionRestored = true
            if (scrollToIndex != null && scrollToIndex in nodes.indices) {
                lastHandledScrollIndex = scrollToIndex
                listState.scrollToItem(lazyIndexForNode(readerEntries, scrollToIndex))
                onScrollToHandled?.invoke()
            } else if (initialNodeIndex != null && initialNodeIndex in nodes.indices && initialNodeIndex > 0) {
                listState.scrollToItem(lazyIndexForNode(readerEntries, initialNodeIndex))
            }
        }
    }

    // Handle targeted scrolls (e.g. from bookmarks or library selection) exactly once
    LaunchedEffect(scrollToIndex) {
        if (scrollToIndex != null && scrollToIndex != lastHandledScrollIndex && nodes.isNotEmpty() && scrollToIndex in nodes.indices) {
            lastHandledScrollIndex = scrollToIndex
            listState.animateScrollToItem(lazyIndexForNode(readerEntries, scrollToIndex))
            onScrollToHandled?.invoke()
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
        val map = mutableMapOf<Int, Int>()
        map[1] = 0
        nodes.forEachIndexed { index, node ->
            if (node is DocumentNode.PageBreak) {
                map[node.pageNumber] = index
            }
        }
        map
    }

    val sortedPageEntries = remember(pageStartIndices) {
        pageStartIndices.entries.sortedBy { it.value }
    }

    val totalPages = remember(uiState) {
        (uiState as? DocumentUiState.Success)?.totalPages ?: 1
    }

    val currentPage by remember(sortedPageEntries) {
        derivedStateOf {
            val visibleIdx = nodeIndexAtLazy(readerEntries, listState.firstVisibleItemIndex)
            pageForNodeIndex(visibleIdx, sortedPageEntries)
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

    val currentHeadingText by remember(headingIndices) {
        derivedStateOf {
            val visibleIdx = nodeIndexAtLazy(readerEntries, listState.firstVisibleItemIndex)
            var result: String? = null
            for (i in headingIndices.indices.reversed()) {
                val item = headingIndices[i]
                if (item.first <= visibleIdx) {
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

    // Continuous reading position tracking
    LaunchedEffect(listState, nodes.size) {
        if (nodes.isNotEmpty()) {
            snapshotFlow {
                val idx = nodeIndexAtLazy(readerEntries, listState.firstVisibleItemIndex)
                val page = pageForNodeIndex(idx, sortedPageEntries)
                Pair(idx, page)
            }
            .distinctUntilChanged()
            .debounce(250L)
            .collect { (idx, page) ->
                onReadingPositionChanged?.invoke(idx, page)
            }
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
                    viewModel.ensurePageLoaded(targetPage)
                    coroutineScope.launch {
                        drawerState.close()
                        listState.animateScrollToItem(lazyIndexForNode(readerEntries, targetIndex))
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
                                coroutineScope.launch { listState.animateScrollToItem(lazyIndexForNode(readerEntries, nextNodeIdx)) }
                            }
                        },
                        onPreviousMatch = {
                            val prevNodeIdx = viewModel.previousSearchMatch()
                            if (prevNodeIdx != null) {
                                coroutineScope.launch { listState.animateScrollToItem(lazyIndexForNode(readerEntries, prevNodeIdx)) }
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
                                    val firstVisible = nodeIndexAtLazy(readerEntries, listState.firstVisibleItemIndex)
                                    val snippet = nodes.getOrNull(firstVisible)?.let { node ->
                                        when (node) {
                                             is DocumentNode.Heading -> node.text
                                             is DocumentNode.Paragraph -> node.text.take(60)
                                             is DocumentNode.ListItem -> node.text.take(60)
                                             is DocumentNode.Link -> node.text
                                             is DocumentNode.Image -> node.contentDescription
                                             is DocumentNode.Table -> "Table (${node.rows.size} rows)"
                                             is DocumentNode.PageBreak -> if (isSpreadsheet) "Sheet ${node.pageNumber} of ${node.totalPages}" else "Page ${node.pageNumber} of ${node.totalPages}"
                                        }
                                    } ?: "Section #$firstVisible"
                                    viewModel.addBookmark(firstVisible, snippet)
                                    onSaveBookmark?.invoke(firstVisible, snippet)
                                    onBookmarkAdded?.invoke("Saved bookmark at Section #$firstVisible")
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
                                userInteractedWithScroll = false
                                if (ttsState.isBuffering) {
                                    viewModel.pauseTts()
                                } else if (ttsState.isSpeaking) {
                                    viewModel.pauseTts()
                                } else if (ttsState.isPaused) {
                                    viewModel.resumeTts()
                                } else {
                                    viewModel.playTts(nodeIndexAtLazy(readerEntries, listState.firstVisibleItemIndex))
                                }
                            },
                            onStopClick = {
                                userInteractedWithScroll = false
                                viewModel.stopTts()
                            },
                            onRewindClick = {
                                userInteractedWithScroll = false
                                viewModel.rewindTts(seekStep)
                            },
                            onFastForwardClick = {
                                userInteractedWithScroll = false
                                viewModel.fastForwardTts(seekStep)
                            },
                            onPrevPageClick = {
                                userInteractedWithScroll = false
                                if (nodes.isNotEmpty()) {
                                    val targetPage = if (currentPage > 1) (currentPage - 1) else 1
                                    viewModel.ensurePageLoaded(targetPage)
                                    val targetNodeIndex = getPageStartNodeIndex(targetPage, totalPages, nodes, pageStartIndices)
                                    coroutineScope.launch {
                                        try {
                                            listState.animateScrollToItem(lazyIndexForNode(readerEntries, targetNodeIndex))
                                        } catch (_: Exception) {}
                                    }
                                    if (ttsState.isSpeaking) {
                                        viewModel.playFromNode(targetNodeIndex)
                                    } else if (ttsState.isEnabled) {
                                        viewModel.seekToNode(targetNodeIndex)
                                    }
                                }
                            },
                            onNextPageClick = {
                                userInteractedWithScroll = false
                                if (nodes.isNotEmpty()) {
                                    val targetPage = (currentPage + 1).coerceAtMost(totalPages)
                                    viewModel.ensurePageLoaded(targetPage)
                                    val targetNodeIndex = getPageStartNodeIndex(targetPage, totalPages, nodes, pageStartIndices)
                                    coroutineScope.launch {
                                        try {
                                            listState.animateScrollToItem(lazyIndexForNode(readerEntries, targetNodeIndex))
                                        } catch (_: Exception) {}
                                    }
                                    if (ttsState.isSpeaking) {
                                        viewModel.playFromNode(targetNodeIndex)
                                    } else if (ttsState.isEnabled) {
                                        viewModel.seekToNode(targetNodeIndex)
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
                                userInteractedWithScroll = false
                                if (nodes.isNotEmpty()) {
                                    val targetPage = if (currentPage > 1) (currentPage - 1) else 1
                                    viewModel.ensurePageLoaded(targetPage)
                                    val targetNodeIndex = getPageStartNodeIndex(targetPage, totalPages, nodes, pageStartIndices)
                                    coroutineScope.launch {
                                        try {
                                            listState.animateScrollToItem(lazyIndexForNode(readerEntries, targetNodeIndex))
                                        } catch (_: Exception) {}
                                    }
                                }
                            },
                            onNextPageClick = {
                                userInteractedWithScroll = false
                                if (nodes.isNotEmpty()) {
                                    val targetPage = (currentPage + 1).coerceAtMost(totalPages)
                                    viewModel.ensurePageLoaded(targetPage)
                                    val targetNodeIndex = getPageStartNodeIndex(targetPage, totalPages, nodes, pageStartIndices)
                                    coroutineScope.launch {
                                        try {
                                            listState.animateScrollToItem(lazyIndexForNode(readerEntries, targetNodeIndex))
                                        } catch (_: Exception) {}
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
                                    val firstVis = nodeIndexAtLazy(readerEntries, listState.firstVisibleItemIndex)
                                    val activeSheetIdx = remember(firstVis, sheetLandmarks) {
                                        val match = sheetLandmarks.indexOfLast { it.second <= firstVis }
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
                                                        userInteractedWithScroll = false
                                                        val targetPage = pageForNodeIndex(nodeIdx, sortedPageEntries)
                                                        viewModel.ensurePageLoaded(targetPage)
                                                        coroutineScope.launch {
                                                            listState.animateScrollToItem(lazyIndexForNode(readerEntries, nodeIdx))
                                                        }
                                                        if (ttsState.isEnabled) {
                                                            viewModel.seekToNode(nodeIdx)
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
                                    DocumentNodesList(
                                        nodes = state.nodes,
                                        readerEntries = readerEntries,
                                        listState = listState,
                                        fontScale = fontScale,
                                        searchQuery = searchQuery,
                                        onReadFromHere = { idx ->
                                            userInteractedWithScroll = false
                                            viewModel.playFromNode(idx)
                                        },
                                        onCopySection = handleCopySection,
                                        onShareSection = handleShareSection,
                                        modifier = Modifier.fillMaxSize()
                                    )

                                    // High-performance vertical scrubber with live position pill
                                    val firstVisibleIndex by remember { derivedStateOf { listState.firstVisibleItemIndex } }
                                    FastScrollScrubber(
                                        totalItems = readerEntries.size.coerceAtLeast(1),
                                        firstVisibleIndex = firstVisibleIndex,
                                        currentPage = currentPage,
                                        totalPages = totalPages,
                                        currentHeading = currentHeadingText,
                                        onScrollToFraction = { fraction ->
                                            coroutineScope.launch {
                                                val last = (readerEntries.size - 1).coerceAtLeast(0)
                                                val targetIndex = (fraction * last).roundToInt().coerceIn(0, last)
                                                listState.scrollToItem(targetIndex)
                                            }
                                        },
                                        modifier = Modifier.align(Alignment.CenterEnd)
                                    )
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
                userInteractedWithScroll = false
                if (nodes.isNotEmpty()) {
                    viewModel.ensurePageLoaded(selectedPage)
                    val targetIndex = getPageStartNodeIndex(selectedPage, totalPages, nodes, pageStartIndices)
                    coroutineScope.launch {
                        try {
                            listState.animateScrollToItem(lazyIndexForNode(readerEntries, targetIndex))
                        } catch (_: Exception) {}
                    }
                    if (ttsState.isSpeaking) {
                        viewModel.playFromNode(targetIndex)
                    } else if (ttsState.isEnabled) {
                        viewModel.seekToNode(targetIndex)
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
    onReadFromHere: (Int) -> Unit = {},
    onCopySection: (String) -> Unit = {},
    onShareSection: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (nodes.isEmpty()) return
    var inspecting by remember { mutableStateOf<Triple<DocumentNode.Table, Int, Int>?>(null) }
    // A one-line page cannot move to the top unless there is a screen of space after it.
    // Without that space, Go to Page 100 stops on an earlier page that still fills the screen.
    val density = LocalDensity.current
    val viewportHeight = listState.layoutInfo.viewportSize.height
    val bottomPadding = if (viewportHeight > 0) {
        with(density) { viewportHeight.toDp() }
    } else {
        24.dp
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 12.dp, bottom = bottomPadding),
        modifier = modifier
    ) {
        itemsIndexed(
            items = readerEntries,
            key = { index, entry ->
                when (entry) {
                    is ReaderListEntry.Block -> "${entry.node.javaClass.simpleName}_${entry.node.readingOrder}_${entry.nodeIndex}"
                    is ReaderListEntry.TableBanner -> "table_banner_${entry.nodeIndex}"
                    is ReaderListEntry.TableCellEntry -> "table_cell_${entry.nodeIndex}_${entry.rowIndex}_${entry.columnIndex}_$index"
                }
            }
        ) { _, entry ->
            when (entry) {
                is ReaderListEntry.TableBanner -> {
                    TableReaderBanner(
                        table = entry.table,
                        onInspect = { inspecting = Triple(entry.table, 0, 0) }
                    )
                }
                is ReaderListEntry.TableCellEntry -> {
                    TableReaderCell(
                        cell = entry.cell,
                        rowIndex = entry.rowIndex,
                        colIndex = entry.columnIndex,
                        totalCols = entry.columnCount,
                        headerDescription = entry.header,
                        fontScale = fontScale,
                        searchQuery = searchQuery,
                        onInspect = { row, column ->
                            inspecting = Triple(entry.table, row, column)
                        }
                    )
                }
                is ReaderListEntry.Block -> {
                    val index = entry.nodeIndex
                    val node = entry.node
                    when (node) {
                        is DocumentNode.Heading -> {
                            HeadingNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                onReadFromHere = { onReadFromHere(index) },
                                onCopyText = { onCopySection(node.text) },
                                onShareText = { onShareSection(node.text) }
                            )
                        }
                        is DocumentNode.Paragraph -> {
                            ParagraphNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                onReadFromHere = { onReadFromHere(index) },
                                onCopyText = { onCopySection(node.text) },
                                onShareText = { onShareSection(node.text) }
                            )
                        }
                        is DocumentNode.ListItem -> {
                            ListNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery
                            )
                        }
                        is DocumentNode.Link -> {
                            LinkNodeItem(
                                node = node,
                                fontScale = fontScale,
                                searchQuery = searchQuery
                            )
                        }
                        is DocumentNode.Image -> {
                            ImageNodeItem(
                                node = node,
                                fontScale = fontScale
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
                                fontScale = fontScale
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

