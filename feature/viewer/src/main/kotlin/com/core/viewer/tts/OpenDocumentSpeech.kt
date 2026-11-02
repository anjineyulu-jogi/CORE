package com.core.viewer.tts

import com.core.model.DocumentNode

/**
 * Speech text bound to the document that is open now.
 * Units are reused only for that same document. A different document, or an
 * explicit document change, drops queued text and invalidates utterance ids
 * from the previous document.
 */
internal class OpenDocumentSpeech {
    private var boundNodes: List<DocumentNode> = emptyList()
    private var units: List<Pair<Int, String>> = emptyList()

    var generation: Long = 0L
        private set

    fun onDocumentChanged() {
        generation += 1L
        boundNodes = emptyList()
        units = emptyList()
    }

    fun unitsFor(
        nodes: List<DocumentNode>,
        rebuild: (List<DocumentNode>) -> List<Pair<Int, String>>
    ): List<Pair<Int, String>> {
        val sameDocument = boundNodes.isNotEmpty() &&
            (boundNodes === nodes || boundNodes == nodes) &&
            units.isNotEmpty()
        if (!sameDocument) {
            boundNodes = nodes
            units = rebuild(nodes)
        }
        return units
    }

    /**
     * Rebuilds speech for the same open document, such as after a structure-announcement change.
     * Does not invalidate utterance ids.
     */
    fun rebind(
        nodes: List<DocumentNode>,
        rebuild: (List<DocumentNode>) -> List<Pair<Int, String>>
    ): List<Pair<Int, String>> {
        boundNodes = emptyList()
        units = emptyList()
        return unitsFor(nodes, rebuild)
    }

    fun utteranceId(unitIndex: Int, nodeIndex: Int): String =
        "$UTTERANCE_PREFIX${generation}_${unitIndex}_$nodeIndex"

    fun acceptsUtterance(utteranceId: String?): Boolean {
        if (utteranceId == null || !utteranceId.startsWith(UTTERANCE_PREFIX)) return false
        val utteranceGeneration = utteranceId.removePrefix(UTTERANCE_PREFIX)
            .substringBefore('_')
            .toLongOrNull()
            ?: return false
        return utteranceGeneration == generation
    }

    fun unitIndexFromUtterance(utteranceId: String): Int? {
        if (!acceptsUtterance(utteranceId)) return null
        return utteranceId.removePrefix(UTTERANCE_PREFIX).split('_').getOrNull(1)?.toIntOrNull()
    }

    companion object {
        const val UTTERANCE_PREFIX = "core_speech_unit_"
    }
}
