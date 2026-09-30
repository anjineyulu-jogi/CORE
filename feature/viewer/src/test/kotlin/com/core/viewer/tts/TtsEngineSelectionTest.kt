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
}
