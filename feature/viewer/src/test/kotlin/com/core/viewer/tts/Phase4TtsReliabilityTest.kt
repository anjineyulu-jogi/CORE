package com.core.viewer.tts

import com.core.model.DocumentNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4TtsReliabilityTest {

    @Test
    fun splitUtteranceChunksKeepsShortTextSingleChunk() {
        val text = "Accessible readers keep every paragraph clear."
        val chunks = AndroidTtsController.splitUtteranceChunks(text, maxChars = 3500)
        assertEquals(listOf(text), chunks)
    }

    @Test
    fun splitUtteranceChunksSplitsUltraLongParagraphOnSentenceAndWhitespaceBoundaries() {
        val sentence = "This is a clear accessible sentence for continuous document reading. "
        val longText = buildString {
            repeat(130) {
                append(sentence)
                if (it % 20 == 19) append('\n')
            }
        }
        assertTrue(longText.length > AndroidTtsController.MAX_UTTERANCE_CHARS)

        val chunks = AndroidTtsController.splitUtteranceChunks(
            text = longText,
            maxChars = AndroidTtsController.MAX_UTTERANCE_CHARS
        )

        assertTrue("Expected at least 3 chunks for >8000 char text", chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue("Chunk must be non-blank", chunk.isNotBlank())
            assertTrue(
                "Chunk length ${chunk.length} exceeded limit ${AndroidTtsController.MAX_UTTERANCE_CHARS}",
                chunk.length <= AndroidTtsController.MAX_UTTERANCE_CHARS
            )
        }
        val normalizedOriginal = longText.replace(Regex("\\s+"), " ").trim()
        val normalizedReconstructed = chunks.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        assertEquals(normalizedOriginal, normalizedReconstructed)
    }

    @Test
    fun splitUtteranceChunksHardSplitsUnbrokenTokenWithoutDataLoss() {
        val unbroken = "a".repeat(250)
        val chunks = AndroidTtsController.splitUtteranceChunks(unbroken, maxChars = 100)
        assertEquals(listOf("a".repeat(100), "a".repeat(100), "a".repeat(50)), chunks)
    }

    @Test
    fun multiChunkUtteranceIdsRemainCompatibleWithOpenDocumentSpeechAndNodeTracking() {
        val speech = OpenDocumentSpeech()
        val units = speech.unitsFor(
            listOf(
                DocumentNode.Heading(readingOrder = 0, text = "Title", level = 1),
                DocumentNode.Paragraph(readingOrder = 1, text = "Body paragraph")
            )
        ) { AndroidTtsController.buildReadableUnits(it) }
        assertEquals(2, units.size)

        val baseId = speech.utteranceId(unitIndex = 1, nodeIndex = 7)
        val chunk0 = AndroidTtsController.chunkUtteranceId(baseId, chunkIndex = 0, totalChunks = 3)
        val chunk2 = AndroidTtsController.chunkUtteranceId(baseId, chunkIndex = 2, totalChunks = 3)

        assertTrue(speech.acceptsUtterance(chunk0))
        assertTrue(speech.acceptsUtterance(chunk2))
        assertEquals(1, speech.unitIndexFromUtterance(chunk0))
        assertEquals(1, speech.unitIndexFromUtterance(chunk2))
        assertEquals(7, AndroidTtsController.nodeIndexFromUtterance(chunk0))
        assertEquals(7, AndroidTtsController.nodeIndexFromUtterance(chunk2))
        assertEquals(0 to 3, AndroidTtsController.chunkInfoFromUtterance(chunk0))
        assertEquals(2 to 3, AndroidTtsController.chunkInfoFromUtterance(chunk2))

        speech.onDocumentChanged()
        assertFalse(speech.acceptsUtterance(chunk0))
    }

    @Test
    fun singleChunkUtteranceIdDefaultsChunkInfoToZeroOfOne() {
        val speech = OpenDocumentSpeech()
        val baseId = speech.utteranceId(unitIndex = 2, nodeIndex = 9)
        val id = AndroidTtsController.chunkUtteranceId(baseId, chunkIndex = 0, totalChunks = 1)
        assertEquals(baseId, id)
        assertEquals(0 to 1, AndroidTtsController.chunkInfoFromUtterance(id))
        assertEquals(9, AndroidTtsController.nodeIndexFromUtterance(id))
    }
}
