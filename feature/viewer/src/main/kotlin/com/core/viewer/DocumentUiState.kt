package com.core.viewer

import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.parser.api.DocumentSessionTocEntry

/**
 * Origin of the latest [ReadingCursorState] update.
 */
enum class CursorSource {
    INITIAL,
    SCROLL,
    TALKBACK_FOCUS,
    TAP,
    TTS,
    JUMP
}

/**
 * Unified reading cursor linking visual viewport, TalkBack focus, bookmarks, and TTS playback.
 */
data class ReadingCursorState(
    val nodeIndex: Int = 0,
    val pageNumber: Int = 1,
    val source: CursorSource = CursorSource.INITIAL
)

/**
 * State representation for the document viewer screen.
 */
sealed interface DocumentUiState {
    /**
     * Initial idle state waiting for document selection.
     */
    data object Idle : DocumentUiState

    /**
     * Parsing in progress on background thread.
     */
    data class Loading(
        val documentName: String,
        val documentGeneration: Long = 0L
    ) : DocumentUiState

    /**
     * Extraction complete. Nodes are ready for lazy rendering.
     */
    data class Success(
        val meta: DocumentMeta,
        val nodes: List<DocumentNode>,
        val totalPages: Int = (nodes.filterIsInstance<DocumentNode.PageBreak>().maxOfOrNull { it.totalPages.coerceAtLeast(it.pageNumber) } ?: 1),
        val loadedPages: Set<Int> = emptySet(),
        val sessionTocOutline: List<DocumentSessionTocEntry> = emptyList(),
        val documentGeneration: Long = 0L
    ) : DocumentUiState

    /**
     * Parsing error encountered.
     */
    data class Error(
        val message: String,
        val cause: Throwable? = null
    ) : DocumentUiState
}
