package com.core.viewer

import androidx.lifecycle.ViewModelStore
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.model.TableCell
import com.core.model.TableRow
import com.core.parser.api.DocumentParser
import com.core.parser.api.DocumentParserRegistry
import com.core.parser.api.DocumentSession
import com.core.parser.api.DocumentSessionTocEntry
import com.core.parser.api.PagedDocumentParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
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

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    private class FakePagedSession(
        override val totalPages: Int,
        override val pageTitles: List<String> = emptyList(),
        override val tocOutline: List<DocumentSessionTocEntry> = emptyList(),
        private val loadDelayMs: Long = 0L,
        private val label: String = "Real content"
    ) : DocumentSession {
        override val engineName: String = "FAKE_PAGED"
        val loadedPageIndices = mutableListOf<Int>()
        var closed: Boolean = false
            private set

        override suspend fun loadPage(pageIndex: Int): List<DocumentNode> {
            if (loadDelayMs > 0) delay(loadDelayMs)
            check(!closed) { "Session was closed before loadPage($pageIndex)" }
            loadedPageIndices.add(pageIndex)
            val pageNumber = pageIndex + 1
            return listOf(
                DocumentNode.PageBreak(0, pageNumber = pageNumber, totalPages = totalPages),
                DocumentNode.Paragraph(1, "$label page $pageNumber")
            )
        }

        override fun close() {
            closed = true
        }
    }

    private fun createPagedRegistry(
        expectedMimeType: String,
        sessionFactory: (File) -> DocumentSession
    ): DocumentParserRegistry {
        val parser = object : PagedDocumentParser {
            override val engineName: String = "FAKE_PAGED"
            override val supportedMimeTypes: Set<String> = setOf(expectedMimeType)
            override fun canParse(mimeType: String): Boolean = mimeType == expectedMimeType
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> = emptyList()
            override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession =
                sessionFactory(file)
        }
        return DocumentParserRegistry(listOf(parser), testDispatcher)
    }

    @Test
    fun `loadDocumentFromFile loads only initial pages upfront on 200-page document`() = runTest(testDispatcher) {
        val session = FakePagedSession(
            totalPages = 200,
            tocOutline = listOf(DocumentSessionTocEntry("Chapter 50", pageNumber = 50, level = 1))
        )
        val registry = createPagedRegistry("test/paged-pdf") { session }
        val vm = DocumentViewerViewModel(registry, testDispatcher)
        val file = tempFolder.newFile("massive.dat")

        vm.loadDocumentFromFile(DocumentMeta("Massive.pdf", "test/paged-pdf"), file)

        val state = vm.uiState.value as DocumentUiState.Success
        assertEquals(200, state.totalPages)
        assertEquals(setOf(1, 2), state.loadedPages)
        assertEquals(listOf(0, 1), session.loadedPageIndices)
        assertTrue(vm.isPageLoaded(1))
        assertTrue(vm.isPageLoaded(2))
        assertFalse(vm.isPageLoaded(50))
        assertEquals(1, state.sessionTocOutline.size)
        assertEquals("Chapter 50", state.sessionTocOutline[0].title)
        assertTrue(state.nodes.any { it is DocumentNode.Paragraph && it.text == "Loading page 50..." })
        assertTrue(state.nodes.any { it is DocumentNode.PageBreak && it.pageNumber == 50 && it.totalPages == 200 })
    }

    @Test
    fun `ensurePageLoaded lazily loads requested page and prefetches next page`() = runTest(testDispatcher) {
        val session = FakePagedSession(totalPages = 200)
        val registry = createPagedRegistry("test/paged-pdf") { session }
        val vm = DocumentViewerViewModel(registry, testDispatcher)
        val file = tempFolder.newFile("book.dat")

        vm.loadDocumentFromFile(DocumentMeta("Book.pdf", "test/paged-pdf"), file)
        assertEquals(listOf(0, 1), session.loadedPageIndices)

        vm.ensurePageLoaded(50)

        assertTrue(vm.isPageLoaded(50))
        assertTrue(vm.isPageLoaded(51))
        assertFalse(vm.isPageLoaded(49))
        assertEquals(listOf(0, 1, 49, 50), session.loadedPageIndices)

        val state = vm.uiState.value as DocumentUiState.Success
        assertEquals(setOf(1, 2, 50, 51), state.loadedPages)
        assertTrue(state.nodes.any { it is DocumentNode.Paragraph && it.text == "Real content page 50" })
        assertFalse(state.nodes.any { it is DocumentNode.Paragraph && it.text == "Loading page 50..." })

        // Repeated call for already-loaded page should not re-query session
        vm.ensurePageLoaded(50)
        assertEquals(listOf(0, 1, 49, 50), session.loadedPageIndices)
    }

    @Test
    fun `loadDocumentFromFile emits sheet headings for unloaded spreadsheet tabs`() = runTest(testDispatcher) {
        val session = FakePagedSession(
            totalPages = 4,
            pageTitles = listOf("Summary", "Sales", "Expenses", "Notes")
        )
        val sheetMime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        val registry = createPagedRegistry(sheetMime) { session }
        val vm = DocumentViewerViewModel(registry, testDispatcher)
        val file = tempFolder.newFile("workbook.xlsx")

        vm.loadDocumentFromFile(DocumentMeta("Workbook.xlsx", sheetMime), file)

        val state = vm.uiState.value as DocumentUiState.Success
        assertEquals(setOf(1, 2), state.loadedPages)
        assertTrue(state.nodes.any { it is DocumentNode.Heading && it.text == "Sheet: Expenses" })
        assertTrue(state.nodes.any { it is DocumentNode.Heading && it.text == "Sheet: Notes" })
    }

    @Test
    fun `reset and ViewModelStore clear close active DocumentSession`() = runTest(testDispatcher) {
        val session1 = FakePagedSession(totalPages = 10)
        val session2 = FakePagedSession(totalPages = 10)
        var callCount = 0
        val registry = createPagedRegistry("test/paged-pdf") {
            callCount++
            if (callCount == 1) session1 else session2
        }

        val vm1 = DocumentViewerViewModel(registry, testDispatcher)
        val file = tempFolder.newFile("doc.dat")
        vm1.loadDocumentFromFile(DocumentMeta("Doc1.pdf", "test/paged-pdf"), file)
        assertFalse(session1.closed)

        vm1.reset()
        assertTrue(session1.closed)
        assertTrue(vm1.uiState.value is DocumentUiState.Idle)

        val vm2 = DocumentViewerViewModel(registry, testDispatcher)
        vm2.loadDocumentFromFile(DocumentMeta("Doc2.pdf", "test/paged-pdf"), file)
        assertFalse(session2.closed)

        val store = ViewModelStore()
        store.put("viewer", vm2)
        store.clear()
        assertTrue(session2.closed)
    }

    @Test
    fun `rapid consecutive loadDocumentFromFile cancels and closes prior session without leaks`() = runTest(testDispatcher) {
        val slowSession = FakePagedSession(totalPages = 50, loadDelayMs = 1000, label = "Slow")
        val fastSession = FakePagedSession(totalPages = 10, loadDelayMs = 0, label = "Fast")
        val slowParser = object : PagedDocumentParser {
            override val engineName: String = "SLOW_PAGED"
            override val supportedMimeTypes: Set<String> = setOf("test/slow-paged")
            override fun canParse(mimeType: String): Boolean = mimeType == "test/slow-paged"
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> = emptyList()
            override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession = slowSession
        }
        val fastParser = object : PagedDocumentParser {
            override val engineName: String = "FAST_PAGED"
            override val supportedMimeTypes: Set<String> = setOf("test/fast-paged")
            override fun canParse(mimeType: String): Boolean = mimeType == "test/fast-paged"
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> = emptyList()
            override suspend fun openSession(file: File, mediaCacheDir: File?): DocumentSession = fastSession
        }

        val registry = DocumentParserRegistry(listOf(slowParser, fastParser), testDispatcher)
        val vm = DocumentViewerViewModel(registry, testDispatcher)
        val slowFile = tempFolder.newFile("slow.dat")
        val fastFile = tempFolder.newFile("fast.dat")

        vm.loadDocumentFromFile(DocumentMeta("Slow.pdf", "test/slow-paged"), slowFile)
        vm.loadDocumentFromFile(DocumentMeta("Fast.pdf", "test/fast-paged"), fastFile)

        assertTrue("Prior session must be closed when superseded", slowSession.closed)
        assertFalse("Active session must remain open", fastSession.closed)
        val finalState = vm.uiState.value as DocumentUiState.Success
        assertEquals("Fast.pdf", finalState.meta.name)
        assertTrue(finalState.nodes.any { it is DocumentNode.Paragraph && it.text == "Fast page 1" })
    }

    @Test
    fun `loadDocumentFromFile falls back to parseFile for non-paged parsers`() = runTest(testDispatcher) {
        val file = tempFolder.newFile("plain.dat")
        file.writeText("dummy")

        viewModel.loadDocumentFromFile(DocumentMeta("Plain.docx", "test/mime"), file)

        val state = viewModel.uiState.value as DocumentUiState.Success
        assertEquals("Plain.docx", state.meta.name)
        assertTrue(state.nodes.any { it is DocumentNode.Heading && it.text == "Introduction to CORE" })
    }

    @Test
    fun `documentGeneration increments monotonically across loads and stays stable across lazy page loads`() = runTest(testDispatcher) {
        val session = FakePagedSession(totalPages = 10)
        val registry = createPagedRegistry("test/paged-pdf") { session }
        val vm = DocumentViewerViewModel(registry, testDispatcher)
        val file = tempFolder.newFile("paged.dat")

        vm.loadDocument(DocumentMeta("First.doc", "test/paged-pdf", documentId = "id-1")) {
            "dummy".byteInputStream()
        }
        val gen1 = (vm.uiState.value as DocumentUiState.Success).documentGeneration
        assertTrue(gen1 > 0L)

        vm.openPreparedDocument(
            DocumentMeta("Second.ocr", "application/x-core-ocr", documentId = "id-2"),
            listOf(DocumentNode.Paragraph(0, "Scan text"))
        )
        val gen2 = (vm.uiState.value as DocumentUiState.Success).documentGeneration
        assertTrue(gen2 > gen1)

        vm.loadDocumentFromFile(DocumentMeta("Third.pdf", "test/paged-pdf", documentId = "id-3"), file)
        val gen3 = (vm.uiState.value as DocumentUiState.Success).documentGeneration
        assertTrue(gen3 > gen2)

        vm.ensurePageLoaded(5)
        val gen3AfterLazyLoad = (vm.uiState.value as DocumentUiState.Success).documentGeneration
        assertEquals(gen3, gen3AfterLazyLoad)
    }

    @Test
    fun `readingCursor updates with clamping and resets on rapid file switches`() = runTest(testDispatcher) {
        viewModel.loadDocument(DocumentMeta("DocA.doc", "test/mime", documentId = "doc-a")) {
            "dummy".byteInputStream()
        }
        assertEquals(ReadingCursorState(0, 1, CursorSource.INITIAL), viewModel.readingCursor.value)

        viewModel.updateReadingCursor(nodeIndex = 3, pageNumber = 1, source = CursorSource.TALKBACK_FOCUS)
        assertEquals(ReadingCursorState(3, 1, CursorSource.TALKBACK_FOCUS), viewModel.readingCursor.value)

        // Out-of-bounds node index is clamped cleanly
        viewModel.updateReadingCursor(nodeIndex = 999, pageNumber = 99, source = CursorSource.JUMP)
        val stateA = viewModel.uiState.value as DocumentUiState.Success
        assertEquals(stateA.nodes.lastIndex, viewModel.readingCursor.value.nodeIndex)
        assertEquals(stateA.totalPages, viewModel.readingCursor.value.pageNumber)
        assertEquals(CursorSource.JUMP, viewModel.readingCursor.value.source)

        // Rapid switch to a new document must reset readingCursor back to (0, 1, INITIAL)
        viewModel.loadDocument(DocumentMeta("DocB.doc", "test/mime", documentId = "doc-b")) {
            "dummy".byteInputStream()
        }
        assertEquals(ReadingCursorState(0, 1, CursorSource.INITIAL), viewModel.readingCursor.value)
    }

    @Test
    fun `ensurePageBreaks preserves max totalPages across explicit PageBreak nodes`() = runTest(testDispatcher) {
        val parser = object : DocumentParser {
            override val engineName: String = "PARTIAL_BREAKS"
            override val supportedMimeTypes: Set<String> = setOf("test/partial")
            override fun canParse(mimeType: String): Boolean = mimeType == "test/partial"
            override suspend fun parse(inputStream: InputStream): List<DocumentNode> = listOf(
                DocumentNode.PageBreak(0, pageNumber = 1, totalPages = 4),
                DocumentNode.Paragraph(1, "Body on page 1")
            )
        }
        val registry = DocumentParserRegistry(listOf(parser), testDispatcher)
        val vm = DocumentViewerViewModel(registry, testDispatcher)

        vm.loadDocument(DocumentMeta("Partial.pdf", "test/partial")) { "dummy".byteInputStream() }
        val state = vm.uiState.value as DocumentUiState.Success
        assertEquals(4, state.totalPages)
        val firstBreak = state.nodes.first() as DocumentNode.PageBreak
        assertEquals(4, firstBreak.totalPages)
    }

    @Test
    fun `awaitPageLoaded and page-relative bookmark anchors prevent index drift when earlier pages load`() = runTest(testDispatcher) {
        val multiNodeSession = object : DocumentSession {
            override val engineName: String = "MULTI_NODE"
            override val totalPages: Int = 40
            override suspend fun loadPage(pageIndex: Int): List<DocumentNode> {
                val pageNumber = pageIndex + 1
                return listOf(
                    DocumentNode.PageBreak(0, pageNumber = pageNumber, totalPages = totalPages),
                    DocumentNode.Heading(1, "Section P$pageNumber", level = 1),
                    DocumentNode.Paragraph(2, "First body on page $pageNumber"),
                    DocumentNode.Paragraph(3, "Target anchor on page $pageNumber"),
                    DocumentNode.Paragraph(4, "Tail on page $pageNumber")
                )
            }
            override fun close() {}
        }
        val registry = createPagedRegistry("test/multi-paged") { multiNodeSession }
        val vm = DocumentViewerViewModel(registry, testDispatcher)
        val file = tempFolder.newFile("manual.txt")

        vm.loadDocumentFromFile(DocumentMeta("manual.txt", "test/multi-paged", documentId = "doc-manual"), file)
        vm.awaitPageLoaded(21)

        val stateBeforeShift = vm.uiState.value as DocumentUiState.Success
        assertTrue(21 in stateBeforeShift.loadedPages)
        val anchorIdxBefore = stateBeforeShift.nodes.indexOfFirst {
            it is DocumentNode.Paragraph && it.text == "Target anchor on page 21"
        }
        assertTrue(anchorIdxBefore > 0)

        vm.addBookmark(anchorIdxBefore, "Target anchor on page 21")
        val savedBookmark = vm.bookmarks.value.last()
        assertEquals(21, savedBookmark.pageNumber)
        assertEquals(3, savedBookmark.pageNodeOffset)

        // Now load earlier pages (10, 15) which expands placeholders before Page 21 and shifts global indices
        vm.awaitPageLoaded(10)
        vm.awaitPageLoaded(15)
        val stateAfterShift = vm.uiState.value as DocumentUiState.Success
        val resolvedIdxAfter = vm.resolveNodeIndexForAnchor(
            nodes = stateAfterShift.nodes,
            pageNumber = savedBookmark.pageNumber,
            pageNodeOffset = savedBookmark.pageNodeOffset,
            fallbackNodeIndex = savedBookmark.nodeIndex,
            snippet = savedBookmark.snippet
        )
        val resolvedNode = stateAfterShift.nodes[resolvedIdxAfter] as DocumentNode.Paragraph
        assertTrue(resolvedIdxAfter > anchorIdxBefore)
        assertEquals("Target anchor on page 21", resolvedNode.text)
    }
}
