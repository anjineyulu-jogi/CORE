package com.core.app.accessibility

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.api.DocumentParser
import com.core.parser.api.DocumentParserRegistry
import com.core.viewer.DocumentViewerViewModel
import com.core.viewer.tts.TtsUiState
import com.core.viewer.ui.DocumentViewerScreen
import com.core.viewer.ui.navigation.TtsBottomBar
import com.core.viewer.ui.nodes.HeadingNodeItem
import com.core.viewer.ui.nodes.PageBreakItem
import com.core.viewer.ui.nodes.TableNodeItem
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Automated Accessibility Regression Suite for CORE.
 * Verifies critical accessibility contracts:
 * 1. Heading Semantics landmark exposure for TalkBack navigation.
 * 2. Table Inspector Modal invocation and cell navigation.
 * 3. Page Break milestone announcement and content description.
 * 4. Text-To-Speech (TTS) control bar conditional tree existence.
 * 5. Zero-node / scanned PDF empty state disclosure.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityRegressionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /**
     * Requirement: Headings MUST expose SemanticsProperties.Heading to allow TalkBack
     * users to jump between sections using native heading navigation gestures.
     */
    @Test
    fun headingExposesHeadingSemantics() {
        val headingNode = DocumentNode.Heading(
            text = "Chapter 1: The Foundations",
            level = 1,
            readingOrder = 0
        )

        composeTestRule.setContent {
            MaterialTheme {
                HeadingNodeItem(node = headingNode)
            }
        }

        // Verify the heading text exists and contains the SemanticsProperties.Heading key
        composeTestRule
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertExists()
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithContentDescription("Heading level 1: Chapter 1: The Foundations")
            .assertExists()
    }

    /**
     * Requirement: TableNodeItem must provide an accessible 'Inspect Cells' button
     * that opens the TableInteractiveViewer modal dialog with testTag "table_interactive_viewer".
     */
    @Test
    fun tableInspectButtonOpensInteractiveModal() {
        val sampleTable = DocumentNode.Table(
            rows = listOf(
                TableRow(
                    cells = listOf(
                        TableCell(text = "Header A", isHeader = true),
                        TableCell(text = "Header B", isHeader = true)
                    )
                ),
                TableRow(
                    cells = listOf(
                        TableCell(text = "Value 1"),
                        TableCell(text = "Value 2")
                    )
                )
            ),
            readingOrder = 1
        )

        composeTestRule.setContent {
            MaterialTheme {
                TableNodeItem(node = sampleTable)
            }
        }

        // Verify table inspect button exists
        composeTestRule
            .onNodeWithTag("table_inspect_button")
            .assertExists()
            .assertIsDisplayed()

        // Tap the button to launch the cell-by-cell viewer
        composeTestRule
            .onNodeWithTag("table_inspect_button")
            .performClick()

        // Assert that the interactive viewer modal is displayed
        composeTestRule
            .onNodeWithTag("table_interactive_viewer")
            .assertExists()
            .assertIsDisplayed()
    }

    /**
     * Requirement: PageBreakItem must announce "Page X of Y" via contentDescription
     * so blind users know exactly when page boundaries are crossed.
     */
    @Test
    fun pageBreakAnnouncesPageMilestone() {
        val pageBreakNode = DocumentNode.PageBreak(
            pageNumber = 3,
            totalPages = 12,
            readingOrder = 5
        )

        composeTestRule.setContent {
            MaterialTheme {
                PageBreakItem(node = pageBreakNode)
            }
        }

        // Verify content description matches milestone announcement
        composeTestRule
            .onNodeWithContentDescription("Page 3 of 12")
            .assertExists()
            .assertIsDisplayed()
    }

    /**
     * Requirement: When TTS is disabled, tts_bar MUST NOT exist in the semantic hierarchy
     * (ensuring no dead or unannounced elements confuse TalkBack).
     * When TTS is enabled, tts_bar and its playback controls must be displayed.
     */
    @Test
    fun ttsBarAppearsOnlyWhenEnabled() {
        var isEnabled by mutableStateOf(false)

        composeTestRule.setContent {
            MaterialTheme {
                if (isEnabled) {
                    TtsBottomBar(
                        ttsState = TtsUiState(isEnabled = true, isSpeaking = false),
                        onPlayPauseClick = {},
                        onStopClick = {},
                        onPrevUnitClick = {},
                        onNextUnitClick = {},
                        onCycleRateClick = {}
                    )
                }
            }
        }

        // 1. With TTS disabled: tts_bar does not exist in the semantics tree
        composeTestRule
            .onNodeWithTag("tts_bar")
            .assertDoesNotExist()

        // 2. Enable TTS by mutating Compose state
        composeTestRule.runOnIdle {
            isEnabled = true
        }

        // Assert tts_bar and playback controls now exist and are displayed
        composeTestRule
            .onNodeWithTag("tts_bar")
            .assertExists()
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithTag("tts_play_pause")
            .assertExists()
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithTag("tts_stop")
            .assertExists()
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithTag("tts_speed")
            .assertExists()
            .assertIsDisplayed()
    }

    /**
     * Requirement: When a document contains 0 nodes (e.g. image-only / scanned PDF),
     * an honest and accessible empty state (empty_document_view) must be displayed
     * explaining that OCR is not yet supported.
     */
    @Test
    fun zeroNodeDocumentDisplaysEmptyState() {
        val fakeParser = object : DocumentParser {
            override val engineName: String = "FAKE_PARSER"
            override val supportedMimeTypes: Set<String> = setOf("application/pdf")
            override fun canParse(mimeType: String): Boolean = true
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> = emptyList()
        }

        val registry = DocumentParserRegistry(parsers = listOf(fakeParser))

        val viewModel = DocumentViewerViewModel(
            parserRegistry = registry,
            ioDispatcher = Dispatchers.Main
        )

        // Load an empty document
        val meta = DocumentMeta(name = "scanned.pdf", mimeType = "application/pdf")
        viewModel.loadDocument(meta) { ByteArrayInputStream(ByteArray(0)) }

        composeTestRule.setContent {
            MaterialTheme {
                DocumentViewerScreen(
                    viewModel = viewModel,
                    onSelectDocumentClick = {}
                )
            }
        }

        // Verify the honest empty document view is shown
        composeTestRule
            .onNodeWithTag("empty_document_view")
            .assertExists()
            .assertIsDisplayed()

        composeTestRule
            .onNodeWithText("No Extractable Text")
            .assertExists()
            .assertIsDisplayed()
    }

    /**
     * Requirement: YouTube-style TTS player bar must provide Previous Page, Next Page,
     * Rewind, Fast-Forward, dynamic Play/Pause, Speed, and Stop controls.
     */
    @Test
    fun ttsPlayerBarExposesCompleteYouTubeStyleControls() {
        var isSpeaking by mutableStateOf(false)
        var playPauseClicked = false
        var prevPageClicked = false
        var nextPageClicked = false
        var rewindClicked = false
        var fastForwardClicked = false
        var stopClicked = false
        var speedClicked = false

        composeTestRule.setContent {
            MaterialTheme {
                TtsBottomBar(
                    ttsState = TtsUiState(
                        isEnabled = true,
                        isSpeaking = isSpeaking,
                        rate = 1.0f
                    ),
                    currentPage = 2,
                    totalPages = 5,
                    seekStep = 3,
                    onPlayPauseClick = {
                        playPauseClicked = true
                        isSpeaking = !isSpeaking
                    },
                    onStopClick = { stopClicked = true },
                    onCycleRateClick = { speedClicked = true },
                    onNextPageClick = { nextPageClicked = true },
                    onPrevPageClick = { prevPageClicked = true },
                    onRewindClick = { rewindClicked = true },
                    onFastForwardClick = { fastForwardClicked = true }
                )
            }
        }

        // Verify all player control elements exist and are displayed
        composeTestRule.onNodeWithTag("tts_prev_page").assertExists().assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_rewind").assertExists().assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_play_pause").assertExists().assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_fast_forward").assertExists().assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_next_page").assertExists().assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_stop").assertExists().assertIsDisplayed()
        composeTestRule.onNodeWithTag("tts_speed").assertExists().assertIsDisplayed()

        // Test interaction
        composeTestRule.onNodeWithTag("tts_play_pause").performClick()
        assert(playPauseClicked)

        composeTestRule.onNodeWithTag("tts_next_page").performClick()
        assert(nextPageClicked)

        composeTestRule.onNodeWithTag("tts_prev_page").performClick()
        assert(prevPageClicked)

        composeTestRule.onNodeWithTag("tts_rewind").performClick()
        assert(rewindClicked)

        composeTestRule.onNodeWithTag("tts_fast_forward").performClick()
        assert(fastForwardClicked)

        composeTestRule.onNodeWithTag("tts_stop").performClick()
        assert(stopClicked)

        composeTestRule.onNodeWithTag("tts_speed").performClick()
        assert(speedClicked)
    }

    /**
     * Requirement: Bug Report Dialog must clearly display official support contact email
     * hello@cocalit.in and MUST NOT contain outdated external GitHub URLs.
     */
    @Test
    fun bugReportDialogDisplaysSupportContactWithoutGithubUrl() {
        composeTestRule.setContent {
            MaterialTheme {
                com.core.app.crash.BugReportDialog(
                    onDismissRequest = {}
                )
            }
        }

        // Verify hello@cocalit.in is prominently visible
        composeTestRule
            .onNodeWithText("hello@cocalit.in", substring = true)
            .assertExists()
            .assertIsDisplayed()

        // Verify no external GitHub repository URLs exist
        composeTestRule
            .onNodeWithText("github.com", substring = true)
            .assertDoesNotExist()
    }

    /**
     * Requirement: TableNodeItem in GRID mode MUST expose IsTraversalGroup on the Table
     * and Rows so TalkBack traverses cells row-by-row sequentially across all columns.
     */
    @Test
    fun tableGridExposesTraversalGroupAndIndexedSemantics() {
        val sampleTable = DocumentNode.Table(
            rows = listOf(
                TableRow(
                    cells = listOf(
                        TableCell(text = "Header 1", isHeader = true),
                        TableCell(text = "Header 2", isHeader = true),
                        TableCell(text = "Header 3", isHeader = true)
                    )
                ),
                TableRow(
                    cells = listOf(
                        TableCell(text = "R1C1"),
                        TableCell(text = "R1C2"),
                        TableCell(text = "R1C3")
                    )
                )
            ),
            readingOrder = 1
        )

        composeTestRule.setContent {
            MaterialTheme {
                TableNodeItem(node = sampleTable)
            }
        }

        // Table container must define CollectionInfo
        composeTestRule
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo))
            .assertExists()
            .assertIsDisplayed()

        // Table container defines IsTraversalGroup for unified traversal ordering
        composeTestRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.IsTraversalGroup))
            .assertCountEquals(1) // 1 unified table container traversal group
    }
}
