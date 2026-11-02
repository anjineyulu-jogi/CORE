package com.core.viewer.tts

import com.core.model.DocumentNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Playback has to follow the document that is open. A new document must not
 * speak text, or accept a queued utterance, from the document that was closed.
 */
class OpenDocumentSpeechTest {

    @Test
    fun `a new document cannot speak the previous document text`() {
        val speech = OpenDocumentSpeech()
        val documentX = listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Sentence from document X"))
        val documentY = listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Sentence from document Y"))

        val spokenX = speech.unitsFor(documentX) { AndroidTtsController.buildReadableUnits(it) }
        assertTrue(spokenX.any { it.second.contains("document X") })
        val queuedWhileXWasOpen = speech.utteranceId(unitIndex = 0, nodeIndex = 0)

        speech.onDocumentChanged()
        val spokenY = speech.unitsFor(documentY) { AndroidTtsController.buildReadableUnits(it) }

        assertTrue(spokenY.any { it.second.contains("document Y") })
        assertTrue(spokenY.none { it.second.contains("document X") })
        assertFalse(speech.acceptsUtterance(queuedWhileXWasOpen))
        assertTrue(speech.acceptsUtterance(speech.utteranceId(unitIndex = 0, nodeIndex = 0)))
    }

    @Test
    fun `play on a different document replaces queued text from the previous document`() {
        val speech = OpenDocumentSpeech()
        val documentX = listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Sentence from document X"))
        val documentY = listOf(DocumentNode.Paragraph(readingOrder = 0, text = "Sentence from document Y"))

        speech.unitsFor(documentX) { AndroidTtsController.buildReadableUnits(it) }
        val spokenY = speech.unitsFor(documentY) { AndroidTtsController.buildReadableUnits(it) }

        assertTrue(spokenY.any { it.second.contains("document Y") })
        assertTrue(spokenY.none { it.second.contains("document X") })
    }
}
