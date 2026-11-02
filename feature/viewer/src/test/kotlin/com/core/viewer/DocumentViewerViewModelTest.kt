package com.core.viewer

import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.api.DocumentParser
import com.core.parser.api.DocumentParserRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentViewerViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val fakeParser = object : DocumentParser {
        override val engineName: String = "FAKE"
        override val supportedMimeTypes: Set<String> = setOf("test/mime")
        override fun canParse(mimeType: String): Boolean = true
        override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
            DocumentNode.Heading(1, "Introduction to CORE", 1),
            DocumentNode.Paragraph(2, "This is a body paragraph about rendering."),
            DocumentNode.ListItem(3, "Item in bullet list", isOrdered = false, level = 0),
            DocumentNode.Link(4, "Documentation Link", "https://core.engine"),
            DocumentNode.Image(5, "Architecture Flowchart"),
            DocumentNode.Table(
                readingOrder = 6,
                rows = listOf(
                    TableRow(listOf(TableCell("Header A", isHeader = true), TableCell("Header B", isHeader = true))),
                    TableRow(listOf(TableCell("Cell Data 1"), TableCell("Cell Data 2")))
                )
            )
        )
    }

    private lateinit var viewModel: DocumentViewerViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val registry = DocumentParserRegistry(listOf(fakeParser), testDispatcher)
        viewModel = DocumentViewerViewModel(registry, testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `font scale clamp limits between 0_8 and 1_8`() {
        viewModel.updateFontScale(0.5f)
        assertEquals(0.8f, viewModel.fontScale.value, 0.01f)

        viewModel.updateFontScale(2.5f)
        assertEquals(1.8f, viewModel.fontScale.value, 0.01f)

        viewModel.updateFontScale(1.25f)
        assertEquals(1.25f, viewModel.fontScale.value, 0.01f)
    }

    @Test
    fun `search matches find query across diverse document node types`() = runTest(testDispatcher) {
        viewModel.loadDocument(DocumentMeta("test.doc", "test/mime")) {
            "dummy".byteInputStream()
        }

        // Match in Heading
        viewModel.updateSearchQuery("Introduction")
        assertEquals(listOf(0), viewModel.searchMatches.value)

        // Match in Paragraph
        viewModel.updateSearchQuery("rendering")
        assertEquals(listOf(1), viewModel.searchMatches.value)

        // Match in ListItem
        viewModel.updateSearchQuery("bullet")
        assertEquals(listOf(2), viewModel.searchMatches.value)

        // Match in Link
        viewModel.updateSearchQuery("Documentation")
        assertEquals(listOf(3), viewModel.searchMatches.value)

        // Match in Image alt-text
        viewModel.updateSearchQuery("Flowchart")
        assertEquals(listOf(4), viewModel.searchMatches.value)

        // Match in Table Cell
        viewModel.updateSearchQuery("Cell Data")
        assertEquals(listOf(5), viewModel.searchMatches.value)
    }

    @Test
    fun `bookmark adding and removing updates state flow`() = runTest(testDispatcher) {
        viewModel.loadDocument(DocumentMeta("Report.docx", "test/mime")) {
            "dummy".byteInputStream()
        }

        viewModel.addBookmark(nodeIndex = 2, snippet = "Item in bullet list")
        assertEquals(1, viewModel.bookmarks.value.size)
        assertEquals("Report.docx", viewModel.bookmarks.value[0].documentName)
        assertEquals(2, viewModel.bookmarks.value[0].nodeIndex)

        val bookmarkId = viewModel.bookmarks.value[0].id
        viewModel.removeBookmark(bookmarkId)
        assertTrue(viewModel.bookmarks.value.isEmpty())
    }

    @Test
    fun `page breaks are synthesized for unpaginated documents with many nodes`() = runTest(testDispatcher) {
        val manyNodesParser = object : DocumentParser {
            override val engineName: String = "MANY"
            override val supportedMimeTypes: Set<String> = setOf("test/many")
            override fun canParse(mimeType: String): Boolean = true
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> =
                (1..35).map { DocumentNode.Paragraph(it, "Paragraph $it") }
        }
        val registry = DocumentParserRegistry(listOf(manyNodesParser), testDispatcher)
        val vm = DocumentViewerViewModel(registry, testDispatcher)

        vm.loadDocument(DocumentMeta("BigDoc.docx", "test/many")) {
            "dummy".byteInputStream()
        }

        val state = vm.uiState.value as DocumentUiState.Success
        val pageBreaks = state.nodes.filterIsInstance<DocumentNode.PageBreak>()
        assertTrue("Page breaks should be generated for multi-page documents", pageBreaks.isNotEmpty())
        assertEquals(2, pageBreaks[0].pageNumber)
        assertEquals(3, pageBreaks[0].totalPages)
    }

    @Test
    fun `search ignores PageBreak nodes seamlessly`() = runTest(testDispatcher) {
        val pagedParser = object : DocumentParser {
            override val engineName: String = "PAGED"
            override val supportedMimeTypes: Set<String> = setOf("test/paged")
            override fun canParse(mimeType: String): Boolean = true
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
                DocumentNode.Heading(1, "Chapter 1", 1),
                DocumentNode.PageBreak(2, pageNumber = 2, totalPages = 2),
                DocumentNode.Paragraph(3, "Page 2 content here")
            )
        }
        val registry = DocumentParserRegistry(listOf(pagedParser), testDispatcher)
        val vm = DocumentViewerViewModel(registry, testDispatcher)

        vm.loadDocument(DocumentMeta("Book.pdf", "test/paged")) {
            "dummy".byteInputStream()
        }

        vm.updateSearchQuery("Page 2")
        assertEquals(listOf(2), vm.searchMatches.value)
    }

    @Test
    fun `cycleTtsRate iterates through standard speeds and wraps around`() {
        viewModel.updateTtsRate(1.0f)
        viewModel.cycleTtsRate()
        assertEquals(1.25f, viewModel.ttsState.value.rate, 0.01f)

        viewModel.cycleTtsRate()
        assertEquals(1.5f, viewModel.ttsState.value.rate, 0.01f)

        viewModel.updateTtsRate(2.0f)
        viewModel.cycleTtsRate()
        assertEquals(0.75f, viewModel.ttsState.value.rate, 0.01f)
    }

    @Test
    fun `playTts and playFromNode automatically enable TTS state for sticky controls`() = runTest(testDispatcher) {
        viewModel.loadDocument(DocumentMeta("test.doc", "test/mime")) {
            "dummy".byteInputStream()
        }

        assertEquals(false, viewModel.ttsState.value.isEnabled)
        viewModel.playTts(startIndex = 0)
        assertEquals(true, viewModel.ttsState.value.isEnabled)

        viewModel.toggleTts(false)
        assertEquals(false, viewModel.ttsState.value.isEnabled)

        viewModel.playFromNode(nodeIndex = 1)
        assertEquals(true, viewModel.ttsState.value.isEnabled)
    }

    @Test
    fun `playFromNode safely clamps negative and out-of-bounds node indices`() = runTest(testDispatcher) {
        viewModel.loadDocument(DocumentMeta("test.doc", "test/mime")) {
            "dummy".byteInputStream()
        }

        // Test with negative index - should safely coerce to 0 without crashing
        viewModel.playFromNode(nodeIndex = -5)
        assertEquals(true, viewModel.ttsState.value.isEnabled)

        // Test with way out of bounds index - should safely coerce to nodes.size - 1 without crashing
        viewModel.playFromNode(nodeIndex = 999)
        assertEquals(true, viewModel.ttsState.value.isEnabled)
    }

    @Test
    fun `fastForwardTts and rewindTts execute safely without throwing exceptions`() = runTest(testDispatcher) {
        viewModel.loadDocument(DocumentMeta("test.doc", "test/mime")) {
            "dummy".byteInputStream()
        }

        viewModel.playTts(startIndex = 0)
        // Seek forward and backward
        viewModel.fastForwardTts(step = 3)
        viewModel.rewindTts(step = 2)
        viewModel.stopTts()
    }

    @Test
    fun `seekToNode executes safely and clamps out-of-bounds node indices`() = runTest(testDispatcher) {
        viewModel.loadDocument(DocumentMeta("test.doc", "test/mime")) {
            "dummy".byteInputStream()
        }

        // Test negative index, valid index, and out of bounds index
        viewModel.seekToNode(nodeIndex = -10)
        viewModel.seekToNode(nodeIndex = 2)
        viewModel.seekToNode(nodeIndex = 9999)
    }

    @Test
    fun `rapid consecutive loadDocument calls cancel prior job without race conditions`() = runTest(testDispatcher) {
        val slowParser = object : DocumentParser {
            override val engineName: String = "SLOW"
            override val supportedMimeTypes: Set<String> = setOf("test/slow")
            override fun canParse(mimeType: String): Boolean = mimeType == "test/slow"
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> {
                kotlinx.coroutines.delay(1000)
                return listOf(DocumentNode.Paragraph(1, "Slow content"))
            }
        }
        val fastParser = object : DocumentParser {
            override val engineName: String = "FAST"
            override val supportedMimeTypes: Set<String> = setOf("test/fast")
            override fun canParse(mimeType: String): Boolean = mimeType == "test/fast"
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> =
                listOf(DocumentNode.Paragraph(1, "Fast content"))
        }

        val registry = DocumentParserRegistry(listOf(slowParser, fastParser), testDispatcher)
        val vm = DocumentViewerViewModel(registry, testDispatcher)

        // Launch slow document load first
        vm.loadDocument(DocumentMeta("SlowDoc.pdf", "test/slow")) { "slow".byteInputStream() }
        // Rapidly launch fast document load which cancels slow load
        vm.loadDocument(DocumentMeta("FastDoc.txt", "test/fast")) { "fast".byteInputStream() }

        val finalState = vm.uiState.value
        assertTrue("Final state must be Success", finalState is DocumentUiState.Success)
        val success = finalState as DocumentUiState.Success
        assertEquals("FastDoc.txt", success.meta.name)
        assertEquals("Fast content", (success.nodes.firstOrNull { it is DocumentNode.Paragraph } as? DocumentNode.Paragraph)?.text)
    }

    @Test
    fun `opening a new document cannot speak the previous document`() = runTest(testDispatcher) {
        val speech = com.core.viewer.tts.OpenDocumentSpeech()
        val spoken = mutableListOf<String>()
        var documentChanges = 0
        val controller = object : com.core.viewer.tts.TtsController {
            private val ttsState = kotlinx.coroutines.flow.MutableStateFlow(com.core.viewer.tts.TtsUiState())
            override val state = ttsState.asStateFlow()

            override fun onOpenDocumentChanged() {
                documentChanges++
                speech.onDocumentChanged()
                spoken.clear()
            }

            override fun play(nodes: List<DocumentNode>, startIndex: Int) {
                spoken.clear()
                spoken.addAll(
                    speech.unitsFor(nodes) { com.core.viewer.tts.AndroidTtsController.buildReadableUnits(it) }
                        .map { it.second }
                )
            }

            override fun setEnabled(enabled: Boolean) {
                ttsState.value = ttsState.value.copy(isEnabled = enabled)
            }

            override fun pause() {}
            override fun resume() {}
            override fun stop() {}
            override fun nextUnit() {}
            override fun previousUnit() {}
            override fun rewind(step: Int) {}
            override fun fastForward(step: Int) {}
            override fun setRate(rate: Float) {}
            override fun setPitch(pitch: Float) {}
            override fun setVoice(voiceName: String) {}
            override fun speakSample(sampleText: String) {}
            override fun configureStructureAnnouncements(
                announceHeadings: Boolean,
                announcePageBreaks: Boolean,
                tableMode: String
            ) {}
            override fun release() {}
        }
        viewModel.attachTtsController(controller)

        viewModel.openPreparedDocument(
            DocumentMeta("DocumentX.docx", "test/mime"),
            listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Sentence from document X"))
        )
        viewModel.playTts()
        assertTrue(spoken.any { it.contains("document X") })

        val changesBeforeY = documentChanges
        viewModel.openPreparedDocument(
            DocumentMeta("DocumentY.docx", "test/mime"),
            listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Sentence from document Y"))
        )
        assertTrue(documentChanges > changesBeforeY)
        viewModel.playTts()
        assertTrue(spoken.any { it.contains("document Y") })
        assertTrue(spoken.none { it.contains("document X") })
    }
}
