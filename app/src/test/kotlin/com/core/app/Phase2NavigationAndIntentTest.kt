package com.core.app

import com.core.app.data.DocumentRecord
import com.core.app.ui.navigation.findActiveRecord
import com.core.app.ui.navigation.isBookmarkForOpenDocument
import com.core.app.ui.navigation.resolveBookmarkTargetRecord
import com.core.app.ui.navigation.shouldAutoSwitchToReader
import com.core.model.DocumentMeta
import com.core.model.DocumentNode
import com.core.viewer.BookmarkItem
import com.core.viewer.DocumentUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2NavigationAndIntentTest {

    @Test
    fun `intent recreation guard processes onCreate only when savedInstanceState is null`() {
        assertTrue(
            IntentDispatchGuard.shouldHandleOnCreate(
                hasSavedInstanceState = false,
                alreadyHandledInSession = false
            )
        )
        assertFalse(
            IntentDispatchGuard.shouldHandleOnCreate(
                hasSavedInstanceState = true,
                alreadyHandledInSession = false
            )
        )
        assertFalse(
            IntentDispatchGuard.shouldHandleOnCreate(
                hasSavedInstanceState = false,
                alreadyHandledInSession = true
            )
        )
    }

    @Test
    fun `autoSwitchToReader triggers for new generation from any screen and never on rotation or Error`() {
        val loadingGen2 = DocumentUiState.Loading("Doc.pdf", documentGeneration = 2L)
        val successGen2 = DocumentUiState.Success(
            meta = DocumentMeta("Doc.pdf", "application/pdf", documentId = "uri://1"),
            nodes = listOf(DocumentNode.Paragraph(0, "Hello")),
            documentGeneration = 2L
        )
        val errorState = DocumentUiState.Error("Failed")

        // New generation switches to READER even from Settings or Bookmarks
        assertTrue(shouldAutoSwitchToReader(loadingGen2, lastAutoSwitchedGeneration = 1L))
        assertTrue(shouldAutoSwitchToReader(successGen2, lastAutoSwitchedGeneration = 1L))

        // Same generation after rotation does NOT switch
        assertFalse(shouldAutoSwitchToReader(successGen2, lastAutoSwitchedGeneration = 2L))
        assertFalse(shouldAutoSwitchToReader(loadingGen2, lastAutoSwitchedGeneration = 2L))

        // Error state never auto-switches
        assertFalse(shouldAutoSwitchToReader(errorState, lastAutoSwitchedGeneration = 1L))
    }

    @Test
    fun `findActiveRecord matches by documentId before displayName`() {
        val rec1 = DocumentRecord(
            id = "content://provider/doc/1",
            displayName = "Report.pdf",
            mimeType = "application/pdf",
            sizeBytes = 100L,
            lastOpenedTimestamp = 10L
        )
        val rec2 = DocumentRecord(
            id = "content://provider/doc/2",
            displayName = "Report.pdf",
            mimeType = "application/pdf",
            sizeBytes = 200L,
            lastOpenedTimestamp = 20L
        )

        val matched = findActiveRecord(
            records = listOf(rec1, rec2),
            meta = DocumentMeta("Report.pdf", "application/pdf", documentId = "content://provider/doc/2")
        )
        assertEquals(rec2.id, matched?.id)

        val fallback = findActiveRecord(
            records = listOf(rec1, rec2),
            meta = DocumentMeta("Report.pdf", "application/pdf", documentId = null)
        )
        assertEquals(rec1.id, fallback?.id)
    }

    @Test
    fun `bookmark target resolution distinguishes documents with identical names`() {
        val recA = DocumentRecord("content://a/notes.pdf", "notes.pdf", "application/pdf", 10L, 1L)
        val recB = DocumentRecord("content://b/notes.pdf", "notes.pdf", "application/pdf", 20L, 2L)
        val bookmarkB = BookmarkItem(
            documentId = "content://b/notes.pdf",
            documentName = "notes.pdf",
            nodeIndex = 42,
            snippet = "Section B"
        )

        val openMetaA = DocumentMeta("notes.pdf", "application/pdf", documentId = "content://a/notes.pdf")
        assertFalse(isBookmarkForOpenDocument(bookmarkB, openMetaA))
        assertEquals(recB, resolveBookmarkTargetRecord(bookmarkB, listOf(recA, recB)))

        val openMetaB = DocumentMeta("notes.pdf", "application/pdf", documentId = "content://b/notes.pdf")
        assertTrue(isBookmarkForOpenDocument(bookmarkB, openMetaB))
        assertNull(resolveBookmarkTargetRecord(bookmarkB.copy(documentId = "missing", documentName = "none.pdf"), listOf(recA)))
    }
}
