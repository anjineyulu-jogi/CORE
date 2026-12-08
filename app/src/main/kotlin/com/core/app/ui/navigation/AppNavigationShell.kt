package com.core.app.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import com.core.app.crash.BugReportDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.platform.LocalContext
import com.core.app.update.InAppUpdateManager
import com.core.app.update.UpdateStatus
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.core.app.data.BookmarkRepository
import com.core.app.data.DocumentHistoryRepository
import com.core.app.data.DocumentRecord
import com.core.app.data.UserPreferences
import com.core.app.data.UserPreferencesRepository
import com.core.app.ui.about.AboutUsDialog
import com.core.app.ui.bookmarks.BookmarksScreen
import com.core.app.ui.ocr.OcrScreen
import com.core.app.ui.home.HomeScreen
import com.core.app.ui.library.LibraryScreen
import com.core.model.DocumentMeta
import com.core.viewer.BookmarkItem
import com.core.viewer.DocumentUiState
import com.core.app.ui.settings.SettingsScreen
import com.core.app.ui.settings.SettingsSubgroup
import com.core.viewer.DocumentViewerViewModel
import com.core.viewer.tts.TtsModelManager
import com.core.viewer.ui.DocumentViewerScreen
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch

/**
 * Bottom navigation tabs: 4 tabs share screen width evenly.
 * Settings has moved to the Navigation Drawer for a cleaner layout.
 */
enum class AppTab(val title: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    LIBRARY("Library", Icons.Default.FolderOpen),
    READER("Reader", Icons.AutoMirrored.Filled.MenuBook),
    OCR("Scan", Icons.Default.DocumentScanner),
    BOOKMARKS("Bookmarks", Icons.Default.Bookmark)
}

/**
 * Top-Level Application Shell orchestrating Navigation Drawer, Bottom Tabs,
 * Home, Library, Fullscreen Document Reader, Bookmarks, and Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigationShell(
    viewModel: DocumentViewerViewModel,
    historyRepository: DocumentHistoryRepository,
    preferencesRepository: UserPreferencesRepository,
    bookmarkRepository: BookmarkRepository,
    onSelectDocumentClick: () -> Unit,
    onOpenLibraryRecord: (DocumentRecord, Int?) -> Unit,
    onLoadDemoDocxClick: () -> Unit = {},
    onLoadDemoPdfClick: () -> Unit = {},
    onGrantStoragePermissionClick: () -> Unit = {},
    inAppUpdateManager: InAppUpdateManager? = null,
    modelManager: TtsModelManager? = null,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val ttsUiState by viewModel.ttsState.collectAsStateWithLifecycle()
    val userPrefs by preferencesRepository.preferences.collectAsStateWithLifecycle(initialValue = UserPreferences())
    val bookmarks by bookmarkRepository.bookmarks.collectAsStateWithLifecycle()
    val libraryRecords by historyRepository.records.collectAsStateWithLifecycle()
    val updateStatus by (inAppUpdateManager?.status?.collectAsStateWithLifecycle(initialValue = UpdateStatus.Idle))
        ?: remember { mutableStateOf(UpdateStatus.Idle) }
    val context = LocalContext.current
    val appVersion = remember(context) { installedVersionName(context) }

    var currentTab by rememberSaveable { mutableStateOf(AppTab.HOME) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var activeSettingsSubgroup by rememberSaveable { mutableStateOf<SettingsSubgroup?>(null) }
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }
    var showBugReportDialog by rememberSaveable { mutableStateOf(false) }

    var targetScrollNodeIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var targetScrollPage by rememberSaveable { mutableStateOf<Int?>(null) }
    var targetScrollPageOffset by rememberSaveable { mutableStateOf(-1) }
    var targetScrollSnippet by rememberSaveable { mutableStateOf<String?>(null) }
    var targetScrollToken by rememberSaveable { mutableLongStateOf(0L) }
    var lastAutoSwitchedGeneration by rememberSaveable { mutableLongStateOf(0L) }

    fun requestScrollTo(
        nodeIndex: Int,
        pageNumber: Int? = null,
        pageOffset: Int = -1,
        snippet: String? = null
    ) {
        targetScrollNodeIndex = nodeIndex
        targetScrollPage = pageNumber
        targetScrollPageOffset = pageOffset
        targetScrollSnippet = snippet
        targetScrollToken++
    }

    fun clearScrollRequest() {
        targetScrollNodeIndex = null
        targetScrollPage = null
        targetScrollPageOffset = -1
        targetScrollSnippet = null
    }

    val activeDocumentGeneration = when (val state = uiState) {
        is DocumentUiState.Success -> state.documentGeneration
        is DocumentUiState.Loading -> state.documentGeneration
        else -> 0L
    }
    val readerListState = rememberSaveable(activeDocumentGeneration, saver = LazyListState.Saver) {
        LazyListState()
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Sync persisted preferences to DocumentViewerViewModel and engine
    LaunchedEffect(userPrefs) {
        viewModel.updateFontScale(userPrefs.fontScale)
        viewModel.updateTtsRate(userPrefs.ttsRate)
        viewModel.updateTtsPitch(userPrefs.ttsPitch)
        viewModel.toggleTts(userPrefs.ttsEnabled)
        if (userPrefs.ttsVoiceName.isNotBlank()) {
            viewModel.setTtsVoice(userPrefs.ttsVoiceName)
        }
    }

    // Sync persisted bookmarks to DocumentViewerViewModel
    LaunchedEffect(bookmarks) {
        viewModel.setBookmarks(bookmarks)
    }

    // Stop TTS when navigating away from the reader tab
    LaunchedEffect(currentTab) {
        if (currentTab != AppTab.READER) {
            viewModel.stopTts()
        }
    }

    // Stop TTS when entering Settings screen
    LaunchedEffect(showSettings) {
        if (showSettings) {
            viewModel.stopTts()
        }
    }

    // Automatically switch to Reader whenever a new document generation starts loading or opens,
    // clearing Settings / off-Reader tabs without re-triggering on rotation or Error.
    LaunchedEffect(uiState) {
        val stateGeneration = when (val state = uiState) {
            is DocumentUiState.Loading -> state.documentGeneration
            is DocumentUiState.Success -> state.documentGeneration
            else -> 0L
        }
        if (shouldAutoSwitchToReader(uiState, lastAutoSwitchedGeneration)) {
            lastAutoSwitchedGeneration = stateGeneration
            showSettings = false
            activeSettingsSubgroup = null
            currentTab = AppTab.READER
        } else if (stateGeneration > lastAutoSwitchedGeneration) {
            lastAutoSwitchedGeneration = stateGeneration
        }
    }

    // Single prioritized back gesture handler to avoid nested BackHandler conflicts
    BackHandler(enabled = drawerState.isOpen || showSettings || currentTab != AppTab.HOME) {
        when {
            drawerState.isOpen -> coroutineScope.launch { drawerState.close() }
            showSettings && activeSettingsSubgroup != null -> activeSettingsSubgroup = null
            showSettings -> showSettings = false
            currentTab != AppTab.HOME -> currentTab = AppTab.HOME
        }
    }

    // About Us Dialog
    if (showAboutDialog) {
        AboutUsDialog(onDismissRequest = { showAboutDialog = false })
    }

    // Bug Report & Feedback Dialog
    if (showBugReportDialog) {
        BugReportDialog(onDismissRequest = { showBugReportDialog = false })
    }

    // Synchronize TTS structure announcements and table linearization with ViewModel
    LaunchedEffect(userPrefs.ttsAnnounceHeadings, userPrefs.ttsAnnouncePageBreaks, userPrefs.tableLinearizationMode) {
        viewModel.configureTtsStructure(
            announceHeadings = userPrefs.ttsAnnounceHeadings,
            announcePageBreaks = userPrefs.ttsAnnouncePageBreaks,
            tableMode = userPrefs.tableLinearizationMode
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = showSettings || currentTab != AppTab.READER,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(310.dp)) {
                Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(id = com.core.app.R.drawable.core_logo),
                            contentDescription = "CORE Logo",
                            modifier = Modifier.size(40.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "CORE",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (appVersion.isNullOrBlank()) "Document Reader" else "Document Reader $appVersion",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                // Dedicated action buttons in Navigation Drawer
                DrawerActionButton(
                    icon = Icons.Default.Settings,
                    title = "Settings & Preferences",
                    subtitle = "Speech, visual, haptics & updates",
                    selected = showSettings,
                    onClick = {
                        showSettings = true
                        activeSettingsSubgroup = null
                        coroutineScope.launch { drawerState.close() }
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                DrawerActionButton(
                    icon = Icons.Default.Info,
                    title = "About Us",
                    subtitle = "App info, accessibility mission & team",
                    selected = false,
                    onClick = {
                        coroutineScope.launch { drawerState.close() }
                        showAboutDialog = true
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                DrawerActionButton(
                    icon = Icons.Default.BugReport,
                    title = "Report a Bug / Feedback",
                    subtitle = "Send crash reports & suggestions",
                    selected = false,
                    onClick = {
                        coroutineScope.launch { drawerState.close() }
                        showBugReportDialog = true
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                DrawerActionButton(
                    icon = Icons.Default.SystemUpdate,
                    title = "Check for Updates",
                    subtitle = "Open App Tester",
                    selected = false,
                    onClick = {
                        coroutineScope.launch { drawerState.close() }
                        inAppUpdateManager?.openFirebaseAppTesterOrDownloadPage(context)
                    }
                )
            }
        }
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                // In READER mode, DocumentViewerScreen provides its own fullscreen TopAppBar with navigate up button
                if (currentTab != AppTab.READER || showSettings) {
                    TopAppBar(
                        navigationIcon = {
                            if (showSettings) {
                                IconButton(onClick = {
                                    if (activeSettingsSubgroup != null) {
                                        activeSettingsSubgroup = null
                                    } else {
                                        showSettings = false
                                    }
                                }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = if (activeSettingsSubgroup != null) "Navigate Up to Settings" else "Back to previous screen"
                                    )
                                }
                            } else if (currentTab == AppTab.HOME) {
                                IconButton(onClick = { coroutineScope.launch { drawerState.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Open Navigation Menu")
                                }
                            } else {
                                IconButton(onClick = { currentTab = AppTab.HOME }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Navigate Up to Home"
                                    )
                                }
                            }
                        },
                        title = {
                            Text(
                                text = if (showSettings) {
                                    activeSettingsSubgroup?.title ?: "Preferences & Settings"
                                } else {
                                    when (currentTab) {
                                        AppTab.HOME -> "CORE"
                                        AppTab.LIBRARY -> "Document Library"
                                        AppTab.BOOKMARKS -> "Saved Bookmarks"
                                        AppTab.OCR -> "Scan Reader"
                                        AppTab.READER -> "Document Reader"
                                    }
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                }
            },
            bottomBar = {
                // Bottom navigation bar completely disappears when reading a document (READER) or viewing settings
                if (currentTab != AppTab.READER && !showSettings) {
                    NavigationBar {
                        AppTab.entries.forEach { tab ->
                            NavigationBarItem(
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(tab.title) },
                                selected = currentTab == tab,
                                onClick = { currentTab = tab }
                            )
                        }
                    }
                }
            },
            modifier = modifier
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showSettings) {
                    SettingsScreen(
                        fontScale = userPrefs.fontScale,
                        onFontScaleChange = {
                            viewModel.updateFontScale(it)
                            coroutineScope.launch { preferencesRepository.setFontScale(it) }
                        },
                        hapticsEnabled = userPrefs.hapticsEnabled,
                        onHapticsToggle = {
                            coroutineScope.launch { preferencesRepository.setHapticsEnabled(it) }
                        },
                        ttsSpeed = userPrefs.ttsRate,
                        onTtsSpeedChange = {
                            viewModel.updateTtsRate(it)
                            coroutineScope.launch { preferencesRepository.setTtsRate(it) }
                        },
                        ttsPitch = userPrefs.ttsPitch,
                        onTtsPitchChange = {
                            viewModel.updateTtsPitch(it)
                            coroutineScope.launch { preferencesRepository.setTtsPitch(it) }
                        },
                        selectedVoiceName = userPrefs.ttsVoiceName,
                        availableVoices = ttsUiState.availableVoices,
                        onVoiceChange = { voiceName ->
                            viewModel.setTtsVoice(voiceName)
                            coroutineScope.launch { preferencesRepository.setTtsVoiceName(voiceName) }
                        },
                        onTestVoiceClick = {
                            viewModel.speakTtsSample("This is a preview of the selected voice for CORE document reader.")
                        },
                        seekStep = userPrefs.ttsSeekStep,
                        onSeekStepChange = { step ->
                            coroutineScope.launch { preferencesRepository.setTtsSeekStep(step) }
                        },
                        ttsAnnounceHeadings = userPrefs.ttsAnnounceHeadings,
                        onTtsAnnounceHeadingsChange = {
                            coroutineScope.launch { preferencesRepository.setTtsAnnounceHeadings(it) }
                        },
                        ttsAnnouncePageBreaks = userPrefs.ttsAnnouncePageBreaks,
                        onTtsAnnouncePageBreaksChange = {
                            coroutineScope.launch { preferencesRepository.setTtsAnnouncePageBreaks(it) }
                        },
                        tableLinearizationMode = userPrefs.tableLinearizationMode,
                        onTableLinearizationModeChange = {
                            coroutineScope.launch { preferencesRepository.setTableLinearizationMode(it) }
                        },
                        ttsEngine = userPrefs.ttsEngine,
                        onTtsEngineChange = { engine ->
                            coroutineScope.launch { preferencesRepository.setTtsEngine(engine) }
                        },
                        modelManager = modelManager,
                        updateStatus = updateStatus,
                        onCheckForUpdates = { inAppUpdateManager?.checkForUpdates() },
                        onStartUpdate = { (context as? Activity)?.let { inAppUpdateManager?.startUpdate(it) } },
                        onCompleteUpdate = { inAppUpdateManager?.completeUpdate() },
                        onOpenFirebaseAppTester = { inAppUpdateManager?.openFirebaseAppTesterOrDownloadPage(context) },
                        onReportBugClick = { showBugReportDialog = true },
                        activeSubgroup = activeSettingsSubgroup,
                        onActiveSubgroupChange = { activeSettingsSubgroup = it },
                        onNavigateUp = {
                            if (activeSettingsSubgroup != null) {
                                activeSettingsSubgroup = null
                            } else {
                                showSettings = false
                            }
                        }
                    )
                } else {
                    when (currentTab) {
                        AppTab.HOME -> {
                            HomeScreen(
                                uiState = uiState,
                                onSelectDocumentClick = onSelectDocumentClick,
                                onResumeReadingClick = {
                                    val activeMeta = (uiState as? DocumentUiState.Success)?.meta
                                    val record = findActiveRecord(libraryRecords, activeMeta)
                                    if (readerListState.firstVisibleItemIndex == 0 &&
                                        readerListState.firstVisibleItemScrollOffset == 0 &&
                                        record != null &&
                                        (record.lastReadNodeIndex > 0 || record.lastReadPage > 1)
                                    ) {
                                        requestScrollTo(
                                            nodeIndex = record.lastReadNodeIndex,
                                            pageNumber = record.lastReadPage,
                                            pageOffset = record.lastReadPageOffset
                                        )
                                    }
                                    currentTab = AppTab.READER
                                },
                                onOpenLibraryClick = {
                                    currentTab = AppTab.LIBRARY
                                }
                            )
                        }

                        AppTab.LIBRARY -> {
                            LibraryScreen(
                                records = libraryRecords,
                                onOpenRecord = { record ->
                                    onOpenLibraryRecord(record, null)
                                    if (record.lastReadNodeIndex > 0 || record.lastReadPage > 1) {
                                        requestScrollTo(
                                            nodeIndex = record.lastReadNodeIndex,
                                            pageNumber = record.lastReadPage,
                                            pageOffset = record.lastReadPageOffset
                                        )
                                    } else {
                                        clearScrollRequest()
                                    }
                                    currentTab = AppTab.READER
                                },
                                onDeleteRecord = { id ->
                                    coroutineScope.launch { historyRepository.removeRecord(id) }
                                },
                                onSelectDocumentClick = onSelectDocumentClick
                            )
                        }

                        AppTab.READER -> {
                            val activeSuccess = uiState as? DocumentUiState.Success
                            val activeMeta = activeSuccess?.meta
                            val activeRecord = findActiveRecord(libraryRecords, activeMeta)
                            DocumentViewerScreen(
                                viewModel = viewModel,
                                listState = readerListState,
                                seekStep = userPrefs.ttsSeekStep,
                                onSelectDocumentClick = onSelectDocumentClick,
                                onNavigateUp = { currentTab = AppTab.HOME },
                                scrollToIndex = targetScrollNodeIndex,
                                scrollTargetPage = targetScrollPage,
                                scrollTargetPageOffset = targetScrollPageOffset,
                                scrollTargetSnippet = targetScrollSnippet,
                                scrollRequestToken = targetScrollToken,
                                onScrollToHandled = { clearScrollRequest() },
                                initialNodeIndex = activeRecord?.lastReadNodeIndex,
                                initialPageNumber = activeRecord?.lastReadPage,
                                initialPageOffset = activeRecord?.lastReadPageOffset ?: -1,
                                onReadingPositionChanged = { nodeIndex, page ->
                                    val targetId = activeRecord?.id ?: activeMeta?.documentId ?: activeMeta?.name
                                    if (!targetId.isNullOrBlank()) {
                                        val latestNodes = (viewModel.uiState.value as? DocumentUiState.Success)?.nodes
                                        val pageOffset = if (latestNodes != null) {
                                            viewModel.pageAnchorForNode(latestNodes, nodeIndex).second
                                        } else {
                                            -1
                                        }
                                        coroutineScope.launch(NonCancellable) {
                                            historyRepository.updateReadingPosition(targetId, nodeIndex, page, pageOffset)
                                        }
                                    }
                                },
                                onBookmarkAdded = { msg ->
                                    coroutineScope.launch {
                                        snackbarHostState.showSnackbar(msg)
                                    }
                                },
                                onSpeechEnabledChange = { enabled ->
                                    coroutineScope.launch {
                                        preferencesRepository.setTtsEnabled(enabled)
                                    }
                                },
                                onSaveBookmark = { nodeIndex, snippet ->
                                    val docName = activeMeta?.name ?: "Document"
                                    val docId = activeRecord?.id ?: activeMeta?.documentId ?: docName
                                    val latestNodes = (viewModel.uiState.value as? DocumentUiState.Success)?.nodes
                                    val (pageNum, pageOffset) = if (latestNodes != null) {
                                        viewModel.pageAnchorForNode(latestNodes, nodeIndex)
                                    } else {
                                        1 to -1
                                    }
                                    coroutineScope.launch {
                                        bookmarkRepository.addBookmark(
                                            documentId = docId,
                                            documentName = docName,
                                            nodeIndex = nodeIndex,
                                            snippet = snippet,
                                            pageNumber = pageNum,
                                            pageNodeOffset = pageOffset
                                        )
                                    }
                                },
                                onGrantStoragePermissionClick = onGrantStoragePermissionClick
                            )
                        }

                        AppTab.OCR -> {
                            OcrScreen(
                                onDocumentReady = { meta, nodes ->
                                    viewModel.openPreparedDocument(meta, nodes)
                                    currentTab = AppTab.READER
                                }
                            )
                        }

                        AppTab.BOOKMARKS -> {
                            BookmarksScreen(
                                bookmarks = bookmarks,
                                onBookmarkClick = { bookmark ->
                                    val activeMeta = (uiState as? DocumentUiState.Success)?.meta
                                    if (isBookmarkForOpenDocument(bookmark, activeMeta)) {
                                        requestScrollTo(
                                            nodeIndex = bookmark.nodeIndex,
                                            pageNumber = bookmark.pageNumber,
                                            pageOffset = bookmark.pageNodeOffset,
                                            snippet = bookmark.snippet
                                        )
                                        currentTab = AppTab.READER
                                    } else {
                                        val targetRecord = resolveBookmarkTargetRecord(bookmark, libraryRecords)
                                        if (targetRecord != null) {
                                            requestScrollTo(
                                                nodeIndex = bookmark.nodeIndex,
                                                pageNumber = bookmark.pageNumber,
                                                pageOffset = bookmark.pageNodeOffset,
                                                snippet = bookmark.snippet
                                            )
                                            onOpenLibraryRecord(targetRecord, bookmark.pageNumber.coerceAtLeast(1))
                                            currentTab = AppTab.READER
                                        } else {
                                            coroutineScope.launch {
                                                snackbarHostState.showSnackbar("Could not find '${bookmark.documentName}' in your library.")
                                            }
                                        }
                                    }
                                },
                                onDeleteBookmark = { bookmarkId ->
                                    coroutineScope.launch {
                                        bookmarkRepository.removeBookmark(bookmarkId)
                                    }
                                },
                                onOpenReaderClick = {
                                    currentTab = AppTab.READER
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dedicated styled Action Button for Navigation Drawer.
 * Replaces tab-like NavigationDrawerItem with an accessible action card.
 */
@Composable
private fun DrawerActionButton(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            }
        ),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.12f)
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                },
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                if (subtitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}

private fun installedVersionName(context: android.content.Context): String? {
    return try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        info.versionName
    } catch (_: Exception) {
        null
    }
}

internal fun findActiveRecord(
    records: List<DocumentRecord>,
    meta: DocumentMeta?
): DocumentRecord? {
    if (meta == null) return null
    val docId = meta.documentId
    if (!docId.isNullOrBlank()) {
        records.firstOrNull { it.id == docId }?.let { return it }
    }
    return records.firstOrNull { it.displayName == meta.name }
}

internal fun shouldAutoSwitchToReader(
    uiState: DocumentUiState,
    lastAutoSwitchedGeneration: Long
): Boolean {
    val stateGeneration = when (uiState) {
        is DocumentUiState.Loading -> uiState.documentGeneration
        is DocumentUiState.Success -> uiState.documentGeneration
        else -> 0L
    }
    return stateGeneration > 0L && stateGeneration != lastAutoSwitchedGeneration
}

internal fun isBookmarkForOpenDocument(
    bookmark: BookmarkItem,
    activeMeta: DocumentMeta?
): Boolean {
    if (activeMeta == null) return false
    val activeDocId = activeMeta.documentId
    if (!activeDocId.isNullOrBlank() && bookmark.documentId.isNotBlank()) {
        return bookmark.documentId == activeDocId
    }
    return activeMeta.name.equals(bookmark.documentName, ignoreCase = true)
}

internal fun resolveBookmarkTargetRecord(
    bookmark: BookmarkItem,
    records: List<DocumentRecord>
): DocumentRecord? {
    if (bookmark.documentId.isNotBlank()) {
        records.firstOrNull { it.id == bookmark.documentId }?.let { return it }
    }
    return records.firstOrNull { it.displayName.equals(bookmark.documentName, ignoreCase = true) }
}
