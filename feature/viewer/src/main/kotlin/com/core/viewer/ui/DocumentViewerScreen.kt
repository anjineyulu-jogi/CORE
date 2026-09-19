package com.core.viewer.ui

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
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Menu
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
import com.core.viewer.ui.font.FontScaleBottomSheet
import com.core.viewer.ui.nodes.HeadingNodeItem
import com.core.viewer.ui.nodes.ParagraphNodeItem
import com.core.viewer.ui.nodes.TableNodeItem
import com.core.viewer.ui.nodes.ListNodeItem
import com.core.viewer.ui.nodes.LinkNodeItem
import com.core.viewer.ui.nodes.ImageNodeItem
import com.core.viewer.ui.search.SearchTopBar
import com.core.viewer.ui.toc.TableOfContentsDrawer
import com.core.viewer.ui.toc.TocItem
import kotlinx.coroutines.launch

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
    onLoadDemoPdfClick: () -> Unit = {},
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
    var showFontScaleSheet by remember { mutableStateOf(false) }

    LaunchedEffect(scrollToIndex) {
        if (scrollToIndex != null && scrollToIndex >= 0) {
            listState.animateScrollToItem(scrollToIndex)
        }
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
                            if (uiState is DocumentUiState.Success && tocItems.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        coroutineScope.launch { drawerState.open() }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Menu,
                                        contentDescription = "Table of Contents"
                                    )
                                }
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
                                IconButton(onClick = { isSearchActive = true }) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = "Search In Document"
                                    )
                                }
                                IconButton(onClick = { showFontScaleSheet = true }) {
                                    Icon(
                                        imageVector = Icons.Default.FormatSize,
                                        contentDescription = "Adjust Text Size and Zoom"
                                    )
                                }
                                IconButton(onClick = {
                                    val firstVisible = listState.firstVisibleItemIndex
                                    val nodes = (uiState as? DocumentUiState.Success)?.nodes
                                    val snippet = nodes?.getOrNull(firstVisible)?.let { node ->
                                        when (node) {
                                            is DocumentNode.Heading -> node.text
                                            is DocumentNode.Paragraph -> node.text.take(60)
                                            is DocumentNode.ListItem -> node.text.take(60)
                                            is DocumentNode.Link -> node.text
                                            is DocumentNode.Image -> node.contentDescription
                                            is DocumentNode.Table -> "Table (${node.rows.size} rows)"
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
                            IconButton(onClick = onSelectDocumentClick) {
                                Icon(
                                    imageVector = Icons.Default.FileOpen,
                                    contentDescription = "Open Document (PDF or DOCX)"
                                )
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
                            onLoadDemoPdfClick = onLoadDemoPdfClick,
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
                        DocumentNodesList(
                            nodes = state.nodes,
                            listState = listState,
                            fontScale = fontScale,
                            searchQuery = searchQuery,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        if (showFontScaleSheet) {
            FontScaleBottomSheet(
                currentScale = fontScale,
                onScaleChange = { viewModel.updateFontScale(it) },
                onDismissRequest = { showFontScaleSheet = false }
            )
        }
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
    modifier: Modifier = Modifier
) {
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 12.dp)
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
            }
        }
    }
}

@Composable
private fun IdleView(
    onSelectDocumentClick: () -> Unit,
    onLoadDemoDocxClick: () -> Unit,
    onLoadDemoPdfClick: () -> Unit,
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
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onLoadDemoPdfClick,
            modifier = Modifier.fillMaxWidth(0.85f)
        ) {
            Text("Load Demo PDF (Native Stream)")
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
