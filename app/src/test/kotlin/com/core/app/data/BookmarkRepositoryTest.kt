package com.core.app.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class BookmarkRepositoryTest {

    private lateinit var tempDir: File
    private lateinit var repository: BookmarkRepository

    @Before
    fun setup() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "bookmarks_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        repository = BookmarkRepository(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testInitiallyEmpty() {
        assertTrue(repository.bookmarks.value.isEmpty())
    }

    @Test
    fun testAddBookmarkAndDeduplication() = runBlocking {
        repository.addBookmark(
            documentId = "doc_1",
            documentName = "Sample.docx",
            nodeIndex = 5,
            snippet = "Introduction section text"
        )

        var list = repository.bookmarks.value
        assertEquals(1, list.size)
        assertEquals("Sample.docx", list[0].documentName)
        assertEquals(5, list[0].nodeIndex)
        assertEquals("Introduction section text", list[0].snippet)

        // Adding exact same document and nodeIndex should update snippet and timestamp without duplicating
        repository.addBookmark(
            documentId = "doc_1",
            documentName = "Sample.docx",
            nodeIndex = 5,
            snippet = "Updated snippet text"
        )

        list = repository.bookmarks.value
        assertEquals(1, list.size)
        assertEquals("Updated snippet text", list[0].snippet)

        // Adding a different nodeIndex should create a second bookmark
        repository.addBookmark(
            documentId = "doc_1",
            documentName = "Sample.docx",
            nodeIndex = 12,
            snippet = "Conclusion paragraph"
        )

        list = repository.bookmarks.value
        assertEquals(2, list.size)
    }

    @Test
    fun testPersistenceAcrossReload() = runBlocking {
        repository.addBookmark(
            documentId = "doc_abc",
            documentName = "Paper.pdf",
            nodeIndex = 20,
            snippet = "Methods & Materials"
        )

        // Reload from disk
        val reloaded = BookmarkRepository(tempDir)
        val list = reloaded.bookmarks.value
        assertEquals(1, list.size)
        assertEquals("Paper.pdf", list[0].documentName)
        assertEquals(20, list[0].nodeIndex)
        assertEquals("Methods & Materials", list[0].snippet)
        assertEquals("doc_abc", list[0].documentId)
    }

    @Test
    fun testRemoveBookmark() = runBlocking {
        val item1 = repository.addBookmark("doc_1", "Doc1.docx", 2, "Snippet 1")
        val item2 = repository.addBookmark("doc_2", "Doc2.docx", 4, "Snippet 2")

        assertEquals(2, repository.bookmarks.value.size)

        repository.removeBookmark(item1.id)
        val remaining = repository.bookmarks.value
        assertEquals(1, remaining.size)
        assertEquals(item2.id, remaining[0].id)
    }

    @Test
    fun testGetBookmarksForDocument() = runBlocking {
        repository.addBookmark("doc_A", "DocA.docx", 1, "Snippet A1")
        repository.addBookmark("doc_A", "DocA.docx", 8, "Snippet A2")
        repository.addBookmark("doc_B", "DocB.docx", 3, "Snippet B1")

        val docABookmarks = repository.getBookmarksForDocument("doc_A")
        assertEquals(2, docABookmarks.size)
        assertTrue(docABookmarks.all { it.documentId == "doc_A" })

        val docBBookmarks = repository.getBookmarksForDocument("doc_B")
        assertEquals(1, docBBookmarks.size)
        assertEquals("doc_B", docBBookmarks[0].documentId)
    }
}
