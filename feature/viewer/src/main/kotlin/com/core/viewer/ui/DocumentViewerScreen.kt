package com.core.viewer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.core.viewer.ui.navigation.DocumentNavigationBar
import com.core.viewer.ui.navigation.FastScrollScrubber
import com.core.viewer.ui.navigation.GoToPageDialog
import com.core.viewer.ui.nodes.PageBreakItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Main Screen for CORE Document Viewer.
 * Features:
 * 1. Interactive Table of Contents Drawer with jump-to-section smooth scrolling.
 * 2. Accessibility Font Zoom / Size Scaling (0.8x to 1.8x).
 * 3. In-Document Keyword Search with match counters and navigation.
 * 4. Strictly enforces memory safety (LazyColumn) and TalkBack 1:1 semantic mapping.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentViewerScreen(
    viewModel: DocumentViewerViewModel,
    onSelectDocumentClick: () -> Unit,
    onLoadDemoDocxClick: () -> Unit = {},
    onNavigateUp: () -> Unit = {},
    scrollToIndex: Int? = null,
    onBookmarkAdded: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val fontScale by viewModel.fontScale.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchMatches by viewModel.searchMatches.collectAsStateWithLifecycle()
    val currentMatchIndex by viewModel.currentMatchIndex.collectAsStateWithLifecycle()

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    var isSearchActive by remember { mutableStateOf(false) }
    var showGoToPageDialog by remember { mutableStateOf(false) }

    // Intercept back gesture if Table of Contents drawer is open
    BackHandler(enabled = drawerState.isOpen) {
        coroutineScope.launch { drawerState.close() }
    }

    LaunchedEffect(scrollToIndex) {
        if (scrollToIndex != null && scrollToIndex >= 0) {
            listState.animateScrollToItem(scrollToIndex)
        }
    }

    val nodes = (uiState as? DocumentUiState.Success)?.nodes ?: emptyList()

    val headingIndices = remember(nodes) {
        nodes.mapIndexedNotNull { i, n -> if (n is DocumentNode.Heading) i else null }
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

    val totalPages = remember(nodes) {
        nodes.filterIsInstance<DocumentNode.PageBreak>().firstOrNull()?.totalPages
            ?: (nodes.filterIsInstance<DocumentNode.PageBreak>().maxOfOrNull { it.pageNumber } ?: 1)
    }

    val currentPage = remember(pageStartIndices, listState.firstVisibleItemIndex) {
        val visibleIdx = listState.firstVisibleItemIndex
        pageStartIndices.entries
            .filter { it.value <= visibleIdx }
            .maxByOrNull { it.value }
            ?.key ?: 1
    }

    val currentHeadingText = remember(nodes, listState.firstVisibleItemIndex) {
        val visibleIdx = listState.firstVisibleItemIndex
        nodes.take(visibleIdx + 1).filterIsInstance<DocumentNode.Heading>().lastOrNull()?.text
    }

    val hasPrevHeading = remember(headingIndices, listState.firstVisibleItemIndex) {
        headingIndices.any { it < listState.firstVisibleItemIndex }
    }
    val hasNextHeading = remember(headingIndices, listState.firstVisibleItemIndex) {
        headingIndices.any { it > listState.firstVisibleItemIndex }
    }

    // Extract headings for Table of Contents
    val tocItems = remember(uiState) {
        if (uiState is DocumentUiState.Success) {
            (uiState as DocumentUiState.Success).nodes.mapIndexedNotNull { index, node ->
                if (node is DocumentNode.Heading) TocItem(index, node) else null
            }
        } else emptyList()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = uiState is DocumentUiState.Success && tocItems.isNotEmpty(),
        drawerContent = {
            TableOfContentsDrawer(
                headings = tocItems,
                onHeadingClick = { targetIndex ->
                    coroutineScope.launch {
                        drawerState.close()
                        listState.animateScrollToItem(targetIndex)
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
                                coroutineScope.launch { listState.animateScrollToItem(nextNodeIdx) }
                            }
                        },
                        onPreviousMatch = {
                            val prevNodeIdx = viewModel.previousSearchMatch()
                            if (prevNodeIdx != null) {
                                coroutineScope.launch { listState.animateScrollToItem(prevNodeIdx) }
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
                                        .clickable { showGoToPageDialog = true }
                                        .clearAndSetSemantics {
                                            contentDescription = "Page $currentPage of $totalPages. Double tap to choose page"
                                        }
                                ) {
                                    Text(
                                        text = "$currentPage / $totalPages",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                    )
                                }
                                if (tocItems.isNotEmpty()) {
                                    IconButton(
                                        onClick = {
                                            coroutineScope.launch { drawerState.open() }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.MenuBook,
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
                                    val firstVisible = listState.firstVisibleItemIndex
                                    val snippet = nodes.getOrNull(firstVisible)?.let { node ->
                                        when (node) {
                                            is DocumentNode.Heading -> node.text
                                            is DocumentNode.Paragraph -> node.text.take(60)
                                            is DocumentNode.ListItem -> node.text.take(60)
                                            is DocumentNode.Link -> node.text
                                            is DocumentNode.Image -> node.contentDescription
                                            is DocumentNode.Table -> "Table (${node.rows.size} rows)"
                                            is DocumentNode.PageBreak -> "Page ${node.pageNumber} of ${node.totalPages}"
                                        }
                                    } ?: "Section #$firstVisible"
                                    viewModel.addBookmark(firstVisible, snippet)
                                    onBookmarkAdded?.invoke("Saved bookmark at Section #$firstVisible")
                                }) {
                                    Icon(
                                        imageVector = Icons.Default.BookmarkAdd,
                                        contentDescription = "Bookmark Current Section"
                                    )
                                }
                            }
                        }
                    )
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
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    is DocumentUiState.Success -> {
                        Box(modifier = Modifier.fillMaxSize()) {
                            DocumentNodesList(
                                nodes = state.nodes,
                                listState = listState,
                                fontScale = fontScale,
                                searchQuery = searchQuery,
                                headingIndices = headingIndices,
                                pageStartIndices = pageStartIndices,
                                currentPage = currentPage,
                                totalPages = totalPages,
                                coroutineScope = coroutineScope,
                                modifier = Modifier.fillMaxSize()
                            )

                            // High-performance vertical scrubber with live position pill
                            FastScrollScrubber(
                                totalItems = state.nodes.size,
                                firstVisibleIndex = listState.firstVisibleItemIndex,
                                currentPage = currentPage,
                                totalPages = totalPages,
                                currentHeading = currentHeadingText,
                                onScrollToFraction = { fraction ->
                                    coroutineScope.launch {
                                        val targetIndex = (fraction * (state.nodes.size - 1)).roundToInt().coerceIn(0, state.nodes.size - 1)
                                        listState.scrollToItem(targetIndex)
                                    }
                                },
                                modifier = Modifier.align(Alignment.CenterEnd)
                            )

                            // Accessible floating bottom navigation bar
                            DocumentNavigationBar(
                                currentPage = currentPage,
                                totalPages = totalPages,
                                hasPrevHeading = hasPrevHeading,
                                hasNextHeading = hasNextHeading,
                                onPrevHeadingClick = {
                                    val prevIdx = headingIndices.lastOrNull { it < listState.firstVisibleItemIndex }
                                    if (prevIdx != null) {
                                        coroutineScope.launch { listState.animateScrollToItem(prevIdx) }
                                    }
                                },
                                onNextHeadingClick = {
                                    val nextIdx = headingIndices.firstOrNull { it > listState.firstVisibleItemIndex }
                                    if (nextIdx != null) {
                                        coroutineScope.launch { listState.animateScrollToItem(nextIdx) }
                                    }
                                },
                                onPrevPageClick = {
                                    val targetPage = (currentPage - 1).coerceAtLeast(1)
                                    pageStartIndices[targetPage]?.let {
                                        coroutineScope.launch { listState.animateScrollToItem(it) }
                                    }
                                },
                                onNextPageClick = {
                                    val targetPage = (currentPage + 1).coerceAtMost(totalPages)
                                    pageStartIndices[targetPage]?.let {
                                        coroutineScope.launch { listState.animateScrollToItem(it) }
                                    }
                                },
                                onPageBadgeClick = {
                                    showGoToPageDialog = true
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 12.dp)
                            )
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
                val targetIndex = pageStartIndices[selectedPage] ?: 0
                coroutineScope.launch { listState.animateScrollToItem(targetIndex) }
            },
            onDismissRequest = { showGoToPageDialog = false }
        )
    }
}

/**
 * Renders document nodes exclusively via [LazyColumn] to enforce memory safety.
 */
@Composable
private fun DocumentNodesList(
    nodes: List<DocumentNode>,
    listState: LazyListState,
    fontScale: Float,
    searchQuery: String,
    headingIndices: List<Int>,
    pageStartIndices: Map<Int, Int>,
    currentPage: Int,
    totalPages: Int,
    coroutineScope: CoroutineScope,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        state = listState,
        modifier = modifier.semantics {
            customActions = listOf(
                CustomAccessibilityAction("Next Heading") {
                    val nextIdx = headingIndices.firstOrNull { it > listState.firstVisibleItemIndex }
                    if (nextIdx != null) {
                        coroutineScope.launch { listState.animateScrollToItem(nextIdx) }
                    }
                    true
                },
                CustomAccessibilityAction("Previous Heading") {
                    val prevIdx = headingIndices.lastOrNull { it < listState.firstVisibleItemIndex }
                    if (prevIdx != null) {
                        coroutineScope.launch { listState.animateScrollToItem(prevIdx) }
                    }
                    true
                },
                CustomAccessibilityAction("Next Page") {
                    val targetPage = (currentPage + 1).coerceAtMost(totalPages)
                    pageStartIndices[targetPage]?.let {
                        coroutineScope.launch { listState.animateScrollToItem(it) }
                    }
                    true
                },
                CustomAccessibilityAction("Previous Page") {
                    val targetPage = (currentPage - 1).coerceAtLeast(1)
                    pageStartIndices[targetPage]?.let {
                        coroutineScope.launch { listState.animateScrollToItem(it) }
                    }
                    true
                }
            )
        },
        contentPadding = PaddingValues(top = 12.dp, bottom = 84.dp)
    ) {
        items(
            items = nodes,
            key = { node -> node.readingOrder }
        ) { node ->
            when (node) {
                is DocumentNode.Heading -> {
                    HeadingNodeItem(
                        node = node,
                        fontScale = fontScale,
                        searchQuery = searchQuery
                    )
                }

                is DocumentNode.Paragraph -> {
                    ParagraphNodeItem(
                        node = node,
                        fontScale = fontScale,
                        searchQuery = searchQuery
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
            text = "Contextual Object Render Engine",
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Strict 1:1 semantic layout mapping to TalkBack audio streams.\nSelect a document or load a demo benchmark.",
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
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = onLoadDemoDocxClick,
            modifier = Modifier.fillMaxWidth(0.85f)
        ) {
            Text("Load Demo DOCX (with Table)")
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
            text = "Extracting semantic structure from:\n$documentName",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ErrorView(
    errorMessage: String,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier
) {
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
            text = "Extraction Error",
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
        Button(onClick = onRetryClick) {
            Text("Select Another Document")
        }
    }
}
