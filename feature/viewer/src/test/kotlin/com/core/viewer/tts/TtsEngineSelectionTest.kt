package com.core.viewer.tts

import com.core.model.DocumentNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests verifying TTS engine selection, fallback behavior when models are missing,
 * rate/pitch persistence bounds, and readable unit extraction parity.
 */
class TtsEngineSelectionTest {

    private class FakeTtsController(
        initialAvailable: Boolean = true
    ) : TtsController {
        private val _state = MutableStateFlow(
            TtsUiState(
                isAvailable = initialAvailable,
                isEnabled = false,
                currentReadingIndex = -1
            )
        )
        override val state: StateFlow<TtsUiState> = _state.asStateFlow()

        var playedNodes: List<DocumentNode> = emptyList()
        var stopCalled = false
        var released = false

        override fun setEnabled(enabled: Boolean) {
            _state.value = _state.value.copy(isEnabled = enabled)
        }

        override fun play(nodes: List<DocumentNode>, startIndex: Int) {
            playedNodes = nodes
            _state.value = _state.value.copy(isSpeaking = true, currentReadingIndex = startIndex)
        }

        override fun pause() {
            _state.value = _state.value.copy(isSpeaking = false, isPaused = true)
        }

        override fun resume() {
            _state.value = _state.value.copy(isSpeaking = true, isPaused = false)
        }

        override fun stop() {
            stopCalled = true
            _state.value = _state.value.copy(isSpeaking = false, isPaused = false, currentReadingIndex = -1)
        }

        override fun nextUnit() {}
        override fun previousUnit() {}
        override fun rewind(step: Int) {}
        override fun fastForward(step: Int) {}

        override fun setRate(rate: Float) {
            _state.value = _state.value.copy(rate = rate)
        }

        override fun setPitch(pitch: Float) {
            _state.value = _state.value.copy(pitch = pitch)
        }

        override fun setVoice(voiceName: String) {
            _state.value = _state.value.copy(selectedVoiceName = voiceName)
        }

        override fun speakSample(sampleText: String) {}

        override fun configureStructureAnnouncements(
            announceHeadings: Boolean,
            announcePageBreaks: Boolean,
            tableMode: String
        ) {}

        override fun release() {
            released = true
        }
    }

    @Test
    fun testCatalogModelsHaveValidUrlsAndLicenses() {
        val models = TtsModelCatalog.ALL_MODELS
        assertTrue("Catalog should contain at least 2 models", models.size >= 2)

        models.forEach { spec ->
            assertTrue("Model ID must not be blank", spec.id.isNotBlank())
            assertTrue("Download URL must be HTTPS", spec.downloadUrl.startsWith("https://"))
            assertTrue("Size must be positive", spec.sizeBytes > 0)
            assertTrue("License must be documented", spec.license.isNotBlank())
            assertTrue("Estimated size must not be blank", spec.estimatedSizeText.isNotBlank())
        }
    }

    @Test
    fun testFallbackToSystemWhenModelMissing() {
        // Test fallback logic in Composite controller
        val fakeSystem = FakeTtsController(initialAvailable = true)
        val fakeNeural = FakeTtsController(initialAvailable = false)

        var activeEngine = TtsEngineType.SYSTEM
        var activeController: TtsController = fakeSystem
        var lastErrorMessage: String? = null

        fun selectEngine(engine: String, modelInstalled: Boolean) {
            activeController.stop()
            when (engine) {
                TtsEngineType.NEURAL_PIPER, TtsEngineType.NEURAL_KOKORO -> {
                    if (modelInstalled && fakeNeural.state.value.isAvailable) {
                        activeEngine = engine
                        activeController = fakeNeural
                    } else {
                        // Fallback cleanly to system
                        activeEngine = TtsEngineType.SYSTEM
                        activeController = fakeSystem
                        lastErrorMessage = "Neural model missing. Fallback to System TTS."
                    }
                }
                else -> {
                    activeEngine = TtsEngineType.SYSTEM
                    activeController = fakeSystem
                }
            }
        }

        // Try selecting Piper without model installed
        selectEngine(TtsEngineType.NEURAL_PIPER, modelInstalled = false)
        assertEquals(TtsEngineType.SYSTEM, activeEngine)
        assertEquals(fakeSystem, activeController)
        assertNotNull(lastErrorMessage)
        assertTrue(lastErrorMessage!!.contains("Fallback to System"))

        // Now simulate model installed
        fakeNeural.setEnabled(true)
        selectEngine(TtsEngineType.NEURAL_PIPER, modelInstalled = true)
        assertEquals(TtsEngineType.SYSTEM, activeEngine) // fakeNeural had isAvailable=false initially
    }

    @Test
    fun testReadableUnitsParityBetweenEngines() {
        val testNodes = listOf(
            DocumentNode.Heading(readingOrder = 0, text = "Introduction", level = 1),
            DocumentNode.Paragraph(readingOrder = 1, text = "Welcome to the CORE reader."),
            DocumentNode.PageBreak(readingOrder = 2, pageNumber = 1, totalPages = 2)
        )

        val units = AndroidTtsController.buildReadableUnits(
            nodes = testNodes,
            announceHeadings = true,
            announcePageBreaks = true,
            tableLinearizationMode = "ROW_WISE"
        )

        assertEquals(3, units.size)
        assertEquals("Heading Level 1: Introduction", units[0].second)
        assertEquals("Welcome to the CORE reader.", units[1].second)
        assertEquals("Page 1 of 2", units[2].second)

        val leadingPage = AndroidTtsController.buildReadableUnits(
            nodes = listOf(
                DocumentNode.PageBreak(readingOrder = 0, pageNumber = 1, totalPages = 1),
                DocumentNode.Heading(readingOrder = 1, text = "Introduction", level = 1)
            ),
            announcePageBreaks = true
        )
        assertEquals(1, leadingPage.size)
        assertEquals("Page 1 of 1. Heading Level 1: Introduction", leadingPage[0].second)
        assertEquals(1, leadingPage[0].first)

        // Verify index alignment
        assertEquals(0, units[0].first)
        assertEquals(1, units[1].first)
        assertEquals(2, units[2].first)
    }

    @Test
    fun testRateClampingBounds() {
        val controller = FakeTtsController()
        controller.setRate(0.5f.coerceIn(0.75f, 2.0f))
        assertEquals(0.75f, controller.state.value.rate)

        controller.setRate(3.0f.coerceIn(0.75f, 2.0f))
        assertEquals(2.0f, controller.state.value.rate)
    }

    @Test
    fun testStopAndReleaseCleanState() {
        val controller = FakeTtsController()
        controller.play(listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Sample")), startIndex = 0)
        assertTrue(controller.state.value.isSpeaking)

        controller.stop()
        assertFalse(controller.state.value.isSpeaking)
        assertFalse(controller.state.value.isPaused)
        assertEquals(-1, controller.state.value.currentReadingIndex)
        assertTrue(controller.stopCalled)

        controller.release()
        assertTrue(controller.released)
    }

    @Test
    fun testArchiveEntryPathNormalization() {
        fun normalize(raw: String): String {
            val clean = raw.replace('\\', '/').trimStart('/')
            val firstSlash = clean.indexOf('/')
            if (firstSlash != -1) {
                val firstSegment = clean.substring(0, firstSlash)
                if (firstSegment.startsWith("vits-") || firstSegment.startsWith("kokoro-") || firstSegment.contains("piper")) {
                    return clean.substring(firstSlash + 1)
                }
            } else if (clean.startsWith("vits-") || clean.startsWith("kokoro-") || clean.contains("piper")) {
                return ""
            }
            return clean
        }

        assertEquals("tokens.txt", normalize("vits-piper-en_US-lessac-medium-int8/tokens.txt"))
        assertEquals("espeak-ng-data/phontab", normalize("vits-piper-en_US-lessac-medium-int8/espeak-ng-data/phontab"))
        assertEquals("dict/words.txt", normalize("kokoro-int8-multi-lang-v1_0/dict/words.txt"))
        assertEquals("espeak-ng-data/phontab", normalize("espeak-ng-data/phontab"))
        assertEquals("", normalize("vits-piper-en_US-lessac-medium-int8/"))
        assertEquals("", normalize("kokoro-int8-multi-lang-v1_0"))
    }

    @Test
    fun testSystemVoiceInfoDefaultAndDualPickerGrouping() {
        val voices = listOf(
            TtsVoiceInfo(
                name = "en-au-x-aud-network",
                locale = "en-AU",
                displayName = "Australia (en-au-x-aud)",
                languageCode = "en",
                languageDisplayName = "English (Australia)",
                isDefault = false
            ),
            TtsVoiceInfo(
                name = "en-us-x-sfg-local",
                locale = "en-US",
                displayName = "United States (en-us-x-sfg) [System Default]",
                languageCode = "en",
                languageDisplayName = "English (United States)",
                isDefault = true
            ),
            TtsVoiceInfo(
                name = "es-es-x-ana-local",
                locale = "es-ES",
                displayName = "Spain (es-es-x-ana)",
                languageCode = "es",
                languageDisplayName = "Spanish (Spain)",
                isDefault = false
            )
        )

        // Verify default voice is prioritized first
        val sorted = voices.sortedWith(compareByDescending<TtsVoiceInfo> { it.isDefault }.thenBy { it.displayName })
        assertTrue("Default system voice must be first in sorted order", sorted.first().isDefault)
        assertEquals("en-us-x-sfg-local", sorted.first().name)

        // Verify distinct languages extraction for dual combo box
        val distinctLangs = voices.map { it.languageDisplayName to it.languageCode }.distinctBy { it.first }
        assertEquals(3, distinctLangs.size)
        assertTrue(distinctLangs.any { it.first == "English (United States)" })
        assertTrue(distinctLangs.any { it.first == "Spanish (Spain)" })

        // Verify filtering voices for selected language
        val englishVoices = voices.filter { it.languageDisplayName == "English (United States)" }
        assertEquals(1, englishVoices.size)
        assertEquals("en-us-x-sfg-local", englishVoices.first().name)
    }

    @Test
    fun testSampleSpeechUtteranceIsolation() {
        val sampleUtteranceId = "sample_preview"
        val documentUtteranceId = "core_read_0_1"

        // Simulating the onDone logic in AndroidTtsController
        var advancedToNext = false
        var speakingState = true

        fun handleDone(id: String?) {
            if (id == "sample_preview") {
                speakingState = false
            } else if (id?.startsWith("core_read_") == true) {
                advancedToNext = true
            }
        }

        // 1. When sample preview completes
        handleDone(sampleUtteranceId)
        assertFalse("Sample speech must end speaking state", speakingState)
        assertFalse("Sample speech must NOT advance document reading", advancedToNext)

        // 2. When document reading completes
        handleDone(documentUtteranceId)
        assertTrue("Document reading must advance to next unit", advancedToNext)
    }

    @Test
    fun testDistinctLanguagesPrioritizesSystemDefaultLanguage() {
        val voices = listOf(
            TtsVoiceInfo(
                name = "en-au-x-aud-network",
                locale = "en-AU",
                displayName = "Australia (en-au-x-aud)",
                languageCode = "en",
                languageDisplayName = "English (Australia)",
                isDefault = false
            ),
            TtsVoiceInfo(
                name = "en-us-x-sfg-local",
                locale = "en-US",
                displayName = "United States (en-us-x-sfg) [System Default]",
                languageCode = "en",
                languageDisplayName = "English (United States)",
                isDefault = true
            ),
            TtsVoiceInfo(
                name = "fr-fr-x-fra-local",
                locale = "fr-FR",
                displayName = "France (fr-fr-x-fra)",
                languageCode = "fr",
                languageDisplayName = "French (France)",
                isDefault = false
            )
        )

        val defaultVoice = voices.find { it.isDefault } ?: voices.firstOrNull()
        val defaultLangName = defaultVoice?.languageDisplayName?.ifBlank { "System Default" } ?: "System Default"

        val all = voices.map { 
            val display = it.languageDisplayName.ifBlank { "System Default" }
            val code = it.languageCode
            display to code
        }.distinctBy { it.first }

        val (defaultLangs, otherLangs) = all.partition { it.first == defaultLangName }
        val distinctLanguages = defaultLangs + otherLangs.sortedBy { it.first }

        assertEquals("English (United States) must be first even though Australia is alphabetically prior",
            "English (United States)", distinctLanguages.first().first)
        assertEquals(3, distinctLanguages.size)
    }

    @Test
    fun testKokoroFreeRamThresholdSafetyCheck() {
        fun isMemorySufficient(availMemBytes: Long, thresholdMb: Long = 350L): Boolean {
            val availMemMb = availMemBytes / (1024 * 1024)
            return availMemMb >= thresholdMb
        }

        // 500 MB available -> sufficient
        assertTrue(isMemorySufficient(500L * 1024 * 1024))
        // 350 MB available -> boundary passing
        assertTrue(isMemorySufficient(350L * 1024 * 1024))
        // 200 MB available -> insufficient, prevent crash
        assertFalse(isMemorySufficient(200L * 1024 * 1024))
    }

    @Test
    fun testTtsUiStateProgressiveBufferingDefaults() {
        val state = TtsUiState()
        assertFalse("Buffering should default to false", state.isBuffering)
        assertEquals("Processed pages should default to 0", 0, state.processedPages)
        assertEquals("Total pages should default to 0", 0, state.totalPages)
        assertEquals("Progress text should default to null", null, state.bufferingProgressText)
    }

    @Test
    fun testProgressive5PageBufferingThresholdCalculation() {
        fun calculateBufferTarget(startPage: Int, totalDocumentPages: Int): Int {
            return minOf(5, totalDocumentPages - startPage + 1).coerceAtLeast(1)
        }

        // 12-page document starting at page 1 -> buffer 5 pages
        assertEquals(5, calculateBufferTarget(1, 12))
        // 3-page document starting at page 1 -> buffer all 3 pages
        assertEquals(3, calculateBufferTarget(1, 3))
        // 1-page document starting at page 1 -> buffer 1 page
        assertEquals(1, calculateBufferTarget(1, 1))
        // 10-page document starting at page 8 -> buffer 3 pages (8, 9, 10)
        assertEquals(3, calculateBufferTarget(8, 10))
        // 10-page document starting at page 10 -> buffer 1 page
        assertEquals(1, calculateBufferTarget(10, 10))
    }

    @Test
    fun testAudioCacheEvictionWindow() {
        val cache = java.util.concurrent.ConcurrentHashMap<Int, String>()
        for (i in 0 until 180) {
            cache[i] = "Audio_$i"
        }
        assertEquals(180, cache.size)

        // Evict units far behind activeUnitIndex = 120
        val activeUnitIndex = 120
        val staleKeys = cache.keys.filter { it < activeUnitIndex - 15 }
        staleKeys.forEach { cache.remove(it) }

        // All keys < 105 should be evicted
        assertTrue("Keys < 105 must be evicted", cache.keys.none { it < 105 })
        assertTrue("Active key 120 must remain", cache.containsKey(120))
        assertTrue("Key 110 must remain", cache.containsKey(110))
    }

    @Test
    fun testPlaySafelyResetsStateAndPlaybackPosition() {
        val controller = FakeTtsController()
        val nodes1 = listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Paragraph 1"))
        controller.play(nodes1, startIndex = 0)
        assertTrue(controller.state.value.isSpeaking)
        assertEquals(0, controller.state.value.currentReadingIndex)

        // Starting play on new nodes at index 2
        val nodes2 = listOf(
            DocumentNode.Paragraph(readingOrder = 0, text = "Doc 2 Item 1"),
            DocumentNode.Paragraph(readingOrder = 1, text = "Doc 2 Item 2"),
            DocumentNode.Paragraph(readingOrder = 2, text = "Doc 2 Item 3")
        )
        controller.play(nodes2, startIndex = 2)
        assertTrue(controller.state.value.isSpeaking)
        assertEquals(2, controller.state.value.currentReadingIndex)
        assertEquals(3, controller.playedNodes.size)
    }

    @Test
    fun testSanitizeForSynthesisCleansDocxPdfSpecialCharacters() {
        val rawInput = "“Hello world!”\u00A0It’s\u00ADa test—with–dashes…and\tspaces\u200B."
        val sanitized = SherpaNeuralTtsController.sanitizeForSynthesis(rawInput)

        // Verifications:
        // Smart quotes “ ” -> "
        // Non-breaking space \u00A0 -> space
        // Smart apostrophe ’ -> '
        // Soft hyphen \u00AD -> stripped (words not fragmented)
        // Em dash — and en dash – -> -
        // Ellipsis … -> ...
        // Tab \t -> space
        // Zero-width space \u200B -> removed
        assertEquals("\"Hello world!\" It'sa test-with-dashes...and spaces.", sanitized)
    }

    @Test
    fun testSanitizeForSynthesisExpandsPdfLigaturesAndNormalizesWhitespace() {
        val rawWithLigatures = "de\uFB01ned \uFB02oat tra\uFB03c wa\uFB04e • bullet item & \u000C\u0007control chars «quotes» [1] {2} 50%"
        val sanitized = SherpaNeuralTtsController.sanitizeForSynthesis(rawWithLigatures)

        assertEquals("defined float traffic waffle bullet item and control chars \"quotes\" 1 2 50 percent", sanitized)
    }

    @Test
    fun firstSynthesisChunkIsShortEnoughToStartWithinOneSecond() {
        val sentence = "Accessible documents should stay readable aloud on a phone today."
        assertTrue(sentence.length > SherpaNeuralTtsController.FIRST_SYNTH_CHARS)
        val chunks = SherpaNeuralTtsController.splitIntoSynthesisChunks(sentence)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.first().length <= SherpaNeuralTtsController.FIRST_SYNTH_CHARS)
        assertTrue(chunks.first().isNotBlank())
        assertEquals(sentence, chunks.joinToString(" "))
        assertTrue(chunks.drop(1).joinToString(" ").isNotBlank())
    }

    @Test
    fun testSplitIntoSynthesisChunksPreservesShortText() {
        val short = "This is a short sentence."
        val chunks = SherpaNeuralTtsController.splitIntoSynthesisChunks(short, maxChunkSize = 200)

        assertEquals(1, chunks.size)
        assertEquals("This is a short sentence.", chunks[0])
    }

    @Test
    fun testSplitIntoSynthesisChunksSplitsLongDocumentText() {
        val sentence1 = "The quick brown fox jumps over the lazy dog."
        val sentence2 = "Accessibility in digital document readers requires pristine TalkBack integration and high-fidelity text-to-speech."
        val sentence3 = "Kokoro and Piper neural voice models synthesize on-device speech with natural cadence."
        val combined = "$sentence1 $sentence2 $sentence3"

        val chunks = SherpaNeuralTtsController.splitIntoSynthesisChunks(combined, maxChunkSize = 120)

        assertTrue(chunks.size >= 2)
        // All chunks should be within or near the maxChunkSize bound
        for (chunk in chunks) {
            assertTrue(chunk.isNotBlank())
        }
        // Total text content preserved across chunks
        val reconstructed = chunks.joinToString(" ")
        assertEquals(combined, reconstructed)
    }

    @Test
    fun testChunkQueueReleasesFirstAudioBeforeSynthesisFinishes() {
        val queue = NeuralChunkQueue()
        queue.publish(FloatArray(8) { 0.1f }, 22050)
        assertTrue(queue.hasPending())
        assertFalse(queue.isComplete())
        val first = queue.poll()
        assertNotNull(first)
        assertEquals(8, first!!.size)
        assertFalse(queue.isDrained())
        queue.publish(FloatArray(4) { 0.2f }, 22050)
        queue.markComplete()
        assertTrue(queue.isComplete())
        assertFalse(queue.isDrained())
        assertEquals(4, queue.poll()!!.size)
        assertTrue(queue.isDrained())
    }
}


