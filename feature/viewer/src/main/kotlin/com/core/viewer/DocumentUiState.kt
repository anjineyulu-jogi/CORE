package com.core.viewer

import com.core.model.DocumentMeta
import com.core.model.DocumentNode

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
        val documentName: String
    ) : DocumentUiState

    /**
     * Extraction complete. Nodes are ready for lazy rendering.
     */
    data class Success(
        val meta: DocumentMeta,
        val nodes: List<DocumentNode>
    ) : DocumentUiState

    /**
     * Parsing error encountered.
     */
    data class Error(
        val message: String,
        val cause: Throwable? = null
    ) : DocumentUiState
}
